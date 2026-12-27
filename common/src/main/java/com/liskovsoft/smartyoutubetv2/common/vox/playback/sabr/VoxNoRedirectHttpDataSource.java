/*
 * Copyright (C) SmartTube-VOX (Apache-2.0).
 */
package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;

import com.newtube.sabr.SabrException;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Audited per-instance {@link HttpDataSource} for SABR POST transport that strictly disables
 * HTTP auto-redirects per {@link HttpURLConnection} instance ({@code setInstanceFollowRedirects(false)},
 * never mutating static global {@code HttpURLConnection.setFollowRedirects}), validates canonical
 * endpoints and strips ambient credentials before {@code connect()}, and fails closed on any
 * {@code 300..399} response code before any follow-up outbound request can be issued.
 *
 * <p>Native {@code HttpURLConnection} cancellation limit: DNS resolution ({@code InetAddress.getByName})
 * and blocking native {@code connect()} syscalls inside {@link HttpURLConnection} cannot be reliably
 * unblocked by {@link Thread#interrupt()}, and {@link HttpURLConnection#disconnect()} from a watchdog
 * thread may contend or fail to abort an in-flight DNS/SYN connect until {@code connectTimeoutMs}
 * expires. Consequently, every connection enforces bounded {@code connectTimeoutMs}/{@code readTimeoutMs}
 * and relies on {@link VoxMedia3SabrSampleStream}'s asynchronous closer and {@code workerAlive} liveness
 * guard so owner/watchdog threads never block and overlapping workers are never spawned.
 */
public final class VoxNoRedirectHttpDataSource extends BaseDataSource implements HttpDataSource {
    public static final int DEFAULT_CONNECT_TIMEOUT_MILLIS = 8_000;
    public static final int DEFAULT_READ_TIMEOUT_MILLIS = 8_000;

    public static final class Factory implements HttpDataSource.Factory, VoxRedirectSafeTransportFactory {
        private final RequestProperties defaultRequestProperties = new RequestProperties();
        private final VoxSabrTransportPolicy.Mode mode;
        private int connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MILLIS;
        private int readTimeoutMs = DEFAULT_READ_TIMEOUT_MILLIS;
        @Nullable private String userAgent;
        @Nullable private TransferListener transferListener;

        public Factory() {
            this(VoxSabrTransportPolicy.Mode.GOOGLEVIDEO_HTTPS_ONLY);
        }

        public Factory(VoxSabrTransportPolicy.Mode mode) {
            if (mode == null) {
                throw new IllegalArgumentException("mode is required");
            }
            this.mode = mode;
        }

        @Override
        public VoxSabrTransportPolicy.Mode getMode() {
            return mode;
        }

        public Factory setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = Math.max(1, connectTimeoutMs);
            return this;
        }

        public Factory setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = Math.max(1, readTimeoutMs);
            return this;
        }

        public Factory setUserAgent(@Nullable String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        public Factory setTransferListener(@Nullable TransferListener transferListener) {
            this.transferListener = transferListener;
            return this;
        }

        @Override
        public Factory setDefaultRequestProperties(Map<String, String> defaultRequestProperties) {
            if (defaultRequestProperties != null) {
                for (String key : defaultRequestProperties.keySet()) {
                    if (isForbiddenAmbientHeader(key)) {
                        throw new IllegalArgumentException("Ambient credential headers are forbidden");
                    }
                }
            }
            this.defaultRequestProperties.clearAndSet(defaultRequestProperties);
            return this;
        }

        @Override
        public VoxNoRedirectHttpDataSource createDataSource() {
            VoxNoRedirectHttpDataSource dataSource = new VoxNoRedirectHttpDataSource(
                    mode, userAgent, connectTimeoutMs, readTimeoutMs, defaultRequestProperties);
            if (transferListener != null) {
                dataSource.addTransferListener(transferListener);
            }
            return dataSource;
        }
    }

    private final VoxSabrTransportPolicy.Mode mode;
    @Nullable private final String userAgent;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    @Nullable private final RequestProperties defaultRequestProperties;
    private final RequestProperties requestProperties = new RequestProperties();

    @Nullable private DataSpec dataSpec;
    @Nullable private HttpURLConnection connection;
    @Nullable private InputStream inputStream;
    private boolean opened;
    private int responseCode = -1;
    private Map<String, List<String>> responseHeaders = Collections.emptyMap();
    private long bytesToRead;
    private long bytesRead;

    private VoxNoRedirectHttpDataSource(
            VoxSabrTransportPolicy.Mode mode,
            @Nullable String userAgent,
            int connectTimeoutMs,
            int readTimeoutMs,
            @Nullable RequestProperties defaultRequestProperties) {
        super(/* isNetwork= */ true);
        this.mode = mode;
        this.userAgent = userAgent;
        this.connectTimeoutMs = Math.max(1, connectTimeoutMs);
        this.readTimeoutMs = Math.max(1, readTimeoutMs);
        this.defaultRequestProperties = defaultRequestProperties;
    }

    private static boolean isForbiddenAmbientHeader(@Nullable String key) {
        return key != null && ("authorization".equalsIgnoreCase(key) || "cookie".equalsIgnoreCase(key));
    }

    @Override
    public void setRequestProperty(String name, String value) {
        if (name == null || value == null) {
            throw new IllegalArgumentException("Header name and value are required");
        }
        if (isForbiddenAmbientHeader(name)) {
            throw new IllegalArgumentException("Ambient credential headers are forbidden");
        }
        requestProperties.set(name, value);
    }

    @Override
    public void clearRequestProperty(String name) {
        if (name != null) {
            requestProperties.remove(name);
        }
    }

    @Override
    public void clearAllRequestProperties() {
        requestProperties.clear();
    }

    @Override
    public int getResponseCode() {
        return opened || responseCode > 0 ? responseCode : -1;
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return responseHeaders;
    }

    @Override
    @Nullable
    public Uri getUri() {
        if (connection != null && connection.getURL() != null) {
            return Uri.parse(connection.getURL().toString());
        }
        return dataSpec != null ? dataSpec.uri : null;
    }

    @Override
    public long open(DataSpec dataSpec) throws HttpDataSourceException {
        if (dataSpec == null) {
            throw new HttpDataSourceException(
                    new SabrException("invalid_request_contract"),
                    new DataSpec(Uri.EMPTY),
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSourceException.TYPE_OPEN);
        }
        this.dataSpec = dataSpec;
        this.bytesRead = 0L;
        this.bytesToRead = 0L;
        this.responseCode = -1;
        this.responseHeaders = Collections.emptyMap();

        // Validate canonical endpoint, POST contract, and absence of ambient credentials BEFORE connect().
        try {
            VoxSabrTransportPolicy.validateRequestContract(dataSpec, mode);
            rejectAmbientHeaders(defaultRequestProperties);
            rejectAmbientHeaders(requestProperties);
        } catch (SabrException contractFailure) {
            throw wrapSabr(contractFailure, dataSpec, HttpDataSourceException.TYPE_OPEN);
        }

        transferInitializing(dataSpec);

        HttpURLConnection conn;
        try {
            URL url = new URL(dataSpec.uri.toString());
            conn = (HttpURLConnection) url.openConnection();
            // Per-instance redirect disable: NEVER mutate global HttpURLConnection.setFollowRedirects().
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setUseCaches(false);

            Map<String, String> mergedHeaders = new HashMap<>();
            if (defaultRequestProperties != null) {
                mergedHeaders.putAll(defaultRequestProperties.getSnapshot());
            }
            mergedHeaders.putAll(requestProperties.getSnapshot());
            mergedHeaders.putAll(dataSpec.httpRequestHeaders);
            for (Map.Entry<String, String> entry : mergedHeaders.entrySet()) {
                if (isForbiddenAmbientHeader(entry.getKey())) {
                    conn.disconnect();
                    throw wrapSabr(new SabrException("forbidden_ambient_credential_header"),
                            dataSpec, HttpDataSourceException.TYPE_OPEN);
                }
                conn.setRequestProperty(entry.getKey(), entry.getValue());
            }
            if (!mergedHeaders.containsKey("User-Agent") && !TextUtils.isEmpty(userAgent)) {
                conn.setRequestProperty("User-Agent", userAgent);
            }
            if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
                conn.setRequestProperty("Accept-Encoding", "identity");
            }

            conn.setRequestMethod("POST");
            conn.setDoInput(true);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(dataSpec.httpBody.length);

            this.connection = conn;
            conn.connect();
            try (OutputStream out = conn.getOutputStream()) {
                out.write(dataSpec.httpBody);
                out.flush();
            }

            int code = conn.getResponseCode();
            String message = conn.getResponseMessage();
            Map<String, List<String>> safeHeaders = filterNullKeyHeaders(conn.getHeaderFields());
            this.responseCode = code;
            this.responseHeaders = safeHeaders;

            // Fail closed on ANY 3xx redirect BEFORE any follow-up request or body read.
            if (code >= 300 && code <= 399) {
                closeConnectionQuietly();
                throw wrapSabr(new SabrException("http_redirect_blocked", code),
                        dataSpec, HttpDataSourceException.TYPE_OPEN);
            }

            URL resolvedUrl = conn.getURL();
            if (resolvedUrl != null) {
                Uri actualUri = Uri.parse(resolvedUrl.toString());
                if (!VoxSabrTransportPolicy.isSameOrigin(dataSpec.uri, actualUri)) {
                    closeConnectionQuietly();
                    throw wrapSabr(new SabrException("cross_origin_redirect_blocked", code),
                            dataSpec, HttpDataSourceException.TYPE_OPEN);
                }
                try {
                    VoxSabrTransportPolicy.validateUriForMode(actualUri, mode);
                } catch (SabrException uriFailure) {
                    closeConnectionQuietly();
                    throw wrapSabr(uriFailure, dataSpec, HttpDataSourceException.TYPE_OPEN);
                }
            }

            if (hasLocationHeader(safeHeaders)) {
                closeConnectionQuietly();
                throw wrapSabr(new SabrException("http_redirect_blocked", code),
                        dataSpec, HttpDataSourceException.TYPE_OPEN);
            }

            if (code < 200 || code > 299) {
                closeConnectionQuietly();
                throw new InvalidResponseCodeException(
                        code,
                        message,
                        null,
                        safeHeaders,
                        dataSpec,
                        Util.EMPTY_BYTE_ARRAY);
            }

            long contentLength = parseContentLength(safeHeaders);
            if (dataSpec.length != C.LENGTH_UNSET) {
                bytesToRead = dataSpec.length;
            } else if (contentLength >= 0L) {
                bytesToRead = contentLength;
            } else {
                bytesToRead = C.LENGTH_UNSET;
            }

            this.inputStream = conn.getInputStream();
            this.opened = true;
            transferStarted(dataSpec);
            return bytesToRead;
        } catch (HttpDataSourceException explicitFailure) {
            closeConnectionQuietly();
            throw explicitFailure;
        } catch (IOException ioFailure) {
            closeConnectionQuietly();
            throw HttpDataSourceException.createForIOException(
                    ioFailure, dataSpec, HttpDataSourceException.TYPE_OPEN);
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws HttpDataSourceException {
        if (length == 0) {
            return 0;
        }
        InputStream stream = this.inputStream;
        DataSpec spec = this.dataSpec != null ? this.dataSpec : new DataSpec(Uri.EMPTY);
        if (stream == null) {
            throw wrapSabr(new SabrException("transport_not_open"), spec, HttpDataSourceException.TYPE_READ);
        }
        if (bytesToRead != C.LENGTH_UNSET) {
            long remaining = bytesToRead - bytesRead;
            if (remaining <= 0L) {
                return C.RESULT_END_OF_INPUT;
            }
            length = (int) Math.min(length, remaining);
        }
        try {
            int read = stream.read(buffer, offset, length);
            if (read == -1) {
                if (bytesToRead != C.LENGTH_UNSET && bytesRead < bytesToRead) {
                    throw new EOFException("Premature EOF before Content-Length");
                }
                return C.RESULT_END_OF_INPUT;
            }
            bytesRead += read;
            bytesTransferred(read);
            return read;
        } catch (IOException ioFailure) {
            throw HttpDataSourceException.createForIOException(
                    ioFailure, spec, HttpDataSourceException.TYPE_READ);
        }
    }

    @Override
    public void close() throws HttpDataSourceException {
        IOException streamError = null;
        try {
            if (inputStream != null) {
                try {
                    inputStream.close();
                } catch (IOException e) {
                    streamError = e;
                }
            }
        } finally {
            inputStream = null;
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (RuntimeException ignored) {
                }
                connection = null;
            }
            if (opened) {
                opened = false;
                transferEnded();
            }
        }
        if (streamError != null) {
            throw new HttpDataSourceException(
                    streamError,
                    dataSpec != null ? dataSpec : new DataSpec(Uri.EMPTY),
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSourceException.TYPE_CLOSE);
        }
    }

    private static HttpDataSourceException wrapSabr(
            SabrException sabr,
            DataSpec spec,
            @HttpDataSourceException.Type int type) {
        return new HttpDataSourceException(
                sabr.getMessage(),
                sabr,
                spec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                type);
    }

    private void closeConnectionQuietly() {
        if (inputStream != null) {
            try {
                inputStream.close();
            } catch (IOException | RuntimeException ignored) {
            }
            inputStream = null;
        }
        if (connection != null) {
            try {
                connection.disconnect();
            } catch (RuntimeException ignored) {
            }
            connection = null;
        }
        opened = false;
    }

    private static void rejectAmbientHeaders(@Nullable RequestProperties props) throws SabrException {
        if (props == null) {
            return;
        }
        for (String key : props.getSnapshot().keySet()) {
            if (isForbiddenAmbientHeader(key)) {
                throw new SabrException("forbidden_ambient_credential_header");
            }
        }
    }

    private static boolean hasLocationHeader(Map<String, List<String>> headers) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            String key = entry.getKey();
            if (key != null && "location".equalsIgnoreCase(key)
                    && entry.getValue() != null && !entry.getValue().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, List<String>> filterNullKeyHeaders(@Nullable Map<String, List<String>> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> filtered = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : raw.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                filtered.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(filtered);
    }

    private static long parseContentLength(Map<String, List<String>> headers) {
        String contentEncoding = firstHeaderValue(headers, "content-encoding");
        if (contentEncoding != null && !"identity".equalsIgnoreCase(contentEncoding.trim())) {
            return C.LENGTH_UNSET;
        }
        String rawLen = firstHeaderValue(headers, "content-length");
        if (rawLen == null || rawLen.trim().isEmpty()) {
            return C.LENGTH_UNSET;
        }
        try {
            long parsed = Long.parseLong(rawLen.trim());
            return parsed >= 0L ? parsed : C.LENGTH_UNSET;
        } catch (NumberFormatException ignored) {
            return C.LENGTH_UNSET;
        }
    }

    @Nullable
    private static String firstHeaderValue(Map<String, List<String>> headers, String targetLower) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            String key = entry.getKey();
            if (key != null && targetLower.equals(key.toLowerCase(Locale.ROOT))
                    && entry.getValue() != null && !entry.getValue().isEmpty()) {
                return entry.getValue().get(0);
            }
        }
        return null;
    }
}
