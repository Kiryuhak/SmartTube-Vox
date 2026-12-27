/*
 * Copyright (C) SmartTube-VOX (Apache-2.0).
 */
package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;

import com.newtube.sabr.SabrException;
import com.newtube.sabr.SabrStreamInfo;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fail-closed SABR transport factory wrapper enforcing endpoint origin validation,
 * HTTP POST contract without ambient credentials, and strict rejection of automatic
 * cross-origin or HTTP 3xx redirects before and during {@link DataSource#open(DataSpec)}.
 */
public final class VoxSabrTransportPolicy implements VoxRedirectSafeTransportFactory {
    public enum Mode {
        /** Production SABR policy: strictly HTTPS .googlevideo.com /videoplayback only. */
        GOOGLEVIDEO_HTTPS_ONLY,
        /** Host-only adversarial testing mode: strictly loopback 127.0.0.1/localhost HTTP only. */
        LOCAL_LOOPBACK_TEST_ONLY
    }

    private final DataSource.Factory delegateFactory;
    private final Mode mode;
    private final boolean enforceUmpContentType;

    private VoxSabrTransportPolicy(
            DataSource.Factory delegateFactory,
            Mode mode,
            boolean enforceUmpContentType) {
        if (delegateFactory == null || mode == null) {
            throw new IllegalArgumentException("delegateFactory and mode are required");
        }
        this.delegateFactory = delegateFactory;
        this.mode = mode;
        this.enforceUmpContentType = enforceUmpContentType;
    }

    /**
     * Strict production wrapper: ONLY accepts an audited {@link VoxRedirectSafeTransportFactory}
     * configured for {@link Mode#GOOGLEVIDEO_HTTPS_ONLY} (rejecting arbitrary unvalidated
     * {@link DataSource.Factory}, raw {@code DefaultHttpDataSource.Factory}, and loopback test factories).
     */
    public static VoxSabrTransportPolicy wrapProduction(DataSource.Factory factory) {
        if (factory == null) {
            throw new IllegalArgumentException("Production SABR transport requires non-null VoxRedirectSafeTransportFactory");
        }
        if (factory instanceof VoxSabrTransportPolicy) {
            VoxSabrTransportPolicy policy = (VoxSabrTransportPolicy) factory;
            if (policy.mode != Mode.GOOGLEVIDEO_HTTPS_ONLY
                    || !(policy.delegateFactory instanceof VoxRedirectSafeTransportFactory)
                    || ((VoxRedirectSafeTransportFactory) policy.delegateFactory).getMode() != Mode.GOOGLEVIDEO_HTTPS_ONLY) {
                throw new IllegalArgumentException(
                        "Production SABR transport rejects non-production or unvalidated delegate factory");
            }
            return policy;
        }
        if (factory instanceof VoxRedirectSafeTransportFactory) {
            VoxRedirectSafeTransportFactory safe = (VoxRedirectSafeTransportFactory) factory;
            if (safe.getMode() != Mode.GOOGLEVIDEO_HTTPS_ONLY) {
                throw new IllegalArgumentException("Production SABR transport requires GOOGLEVIDEO_HTTPS_ONLY mode");
            }
            return new VoxSabrTransportPolicy(safe, Mode.GOOGLEVIDEO_HTTPS_ONLY, true);
        }
        throw new IllegalArgumentException(
                "Production SABR transport rejects arbitrary unvalidated DataSource.Factory");
    }

    /**
     * Wraps a {@link DataSource.Factory} for SABR stream execution while rejecting unvalidated
     * {@link HttpDataSource.Factory} instances (such as raw {@code DefaultHttpDataSource.Factory}).
     * Production call sites should prefer {@link #wrapProduction(DataSource.Factory)} or
     * {@link #createDefaultHttpFactory(int, int)}.
     */
    public static DataSource.Factory wrap(DataSource.Factory factory) {
        if (factory instanceof VoxSabrTransportPolicy) {
            return factory;
        }
        if (factory instanceof VoxRedirectSafeTransportFactory) {
            return wrapProduction(factory);
        }
        if (factory instanceof HttpDataSource.Factory) {
            throw new IllegalArgumentException(
                    "Unvalidated HttpDataSource.Factory is forbidden; use VoxNoRedirectHttpDataSource.Factory or VoxSabrTransportPolicy.createDefaultHttpFactory()");
        }
        return new VoxSabrTransportPolicy(factory, Mode.GOOGLEVIDEO_HTTPS_ONLY, true);
    }

    /** Creates an audited {@link VoxNoRedirectHttpDataSource.Factory} wrapped in {@link VoxSabrTransportPolicy}. */
    public static VoxSabrTransportPolicy createDefaultHttpFactory(int connectTimeoutMs, int readTimeoutMs) {
        VoxNoRedirectHttpDataSource.Factory http = new VoxNoRedirectHttpDataSource.Factory(Mode.GOOGLEVIDEO_HTTPS_ONLY)
                .setConnectTimeoutMs(Math.max(1, connectTimeoutMs))
                .setReadTimeoutMs(Math.max(1, readTimeoutMs));
        return new VoxSabrTransportPolicy(http, Mode.GOOGLEVIDEO_HTTPS_ONLY, true);
    }

    /** Creates a loopback-only audited {@link VoxNoRedirectHttpDataSource.Factory} for in-process adversarial tests. */
    public static VoxSabrTransportPolicy createLoopbackTestHttpFactory(int connectTimeoutMs, int readTimeoutMs) {
        VoxNoRedirectHttpDataSource.Factory http = new VoxNoRedirectHttpDataSource.Factory(Mode.LOCAL_LOOPBACK_TEST_ONLY)
                .setConnectTimeoutMs(Math.max(1, connectTimeoutMs))
                .setReadTimeoutMs(Math.max(1, readTimeoutMs));
        return new VoxSabrTransportPolicy(http, Mode.LOCAL_LOOPBACK_TEST_ONLY, true);
    }

    /** Wraps an arbitrary {@link DataSource.Factory} in loopback test mode strictly for in-process adversarial tests. */
    public static VoxSabrTransportPolicy wrapLoopbackForTest(DataSource.Factory factory) {
        return new VoxSabrTransportPolicy(factory, Mode.LOCAL_LOOPBACK_TEST_ONLY, true);
    }

    /** Wraps an in-process synthetic fixture {@link DataSource.Factory} strictly for unit/harness tests. */
    public static VoxSabrTransportPolicy wrapSyntheticForTest(DataSource.Factory factory) {
        if (factory instanceof VoxSabrTransportPolicy) {
            return (VoxSabrTransportPolicy) factory;
        }
        return new VoxSabrTransportPolicy(factory, Mode.GOOGLEVIDEO_HTTPS_ONLY, true);
    }

    @Override
    public Mode getMode() {
        return mode;
    }

    @Override
    public DataSource createDataSource() {
        return new EnforcingDataSource(delegateFactory.createDataSource(), mode, enforceUmpContentType);
    }

    public static void validateUriForMode(@Nullable Uri uri, Mode mode) throws SabrException {
        if (uri == null) {
            throw new SabrException("invalid_endpoint");
        }
        if (mode == Mode.GOOGLEVIDEO_HTTPS_ONLY) {
            try {
                SabrStreamInfo.validateEndpoint(uri.toString());
            } catch (IllegalArgumentException invalid) {
                throw new SabrException("invalid_endpoint");
            }
            return;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (!"http".equalsIgnoreCase(scheme)
                || host == null
                || (!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host))
                || uri.getUserInfo() != null
                || uri.getFragment() != null
                || uri.getPort() <= 0) {
            throw new SabrException("invalid_endpoint");
        }
    }

    public static void validateRequestContract(DataSpec spec, Mode mode) throws SabrException {
        if (spec == null || spec.uri == null) {
            throw new SabrException("invalid_request_contract");
        }
        validateUriForMode(spec.uri, mode);
        if (spec.httpMethod != DataSpec.HTTP_METHOD_POST
                || spec.position != 0L
                || spec.httpBody == null
                || spec.httpBody.length == 0) {
            throw new SabrException("invalid_request_contract");
        }
        for (String key : spec.httpRequestHeaders.keySet()) {
            if (key != null && ("authorization".equalsIgnoreCase(key) || "cookie".equalsIgnoreCase(key))) {
                throw new SabrException("forbidden_ambient_credential_header");
            }
        }
    }

    public static boolean isSameOrigin(@Nullable Uri expected, @Nullable Uri actual) {
        if (expected == null || actual == null) {
            return false;
        }
        String expectedScheme = expected.getScheme();
        String actualScheme = actual.getScheme();
        String expectedHost = expected.getHost();
        String actualHost = actual.getHost();
        if (expectedScheme == null || actualScheme == null
                || expectedHost == null || actualHost == null) {
            return false;
        }
        if (!expectedScheme.equalsIgnoreCase(actualScheme)
                || !expectedHost.equalsIgnoreCase(actualHost)) {
            return false;
        }
        return effectivePort(expectedScheme, expected.getPort())
                == effectivePort(actualScheme, actual.getPort());
    }

    private static int effectivePort(String scheme, int port) {
        if (port > 0) {
            return port;
        }
        if ("https".equalsIgnoreCase(scheme)) {
            return 443;
        }
        if ("http".equalsIgnoreCase(scheme)) {
            return 80;
        }
        return -1;
    }

    private static final class EnforcingDataSource implements DataSource {
        private final DataSource delegate;
        private final Mode mode;
        private final boolean enforceUmpContentType;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private boolean openedSafely;

        EnforcingDataSource(DataSource delegate, Mode mode, boolean enforceUmpContentType) {
            this.delegate = delegate;
            this.mode = mode;
            this.enforceUmpContentType = enforceUmpContentType;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            delegate.addTransferListener(transferListener);
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            openedSafely = false;
            closed.set(false);
            validateRequestContract(dataSpec, mode);
            final long length;
            try {
                length = delegate.open(dataSpec);
            } catch (HttpDataSource.InvalidResponseCodeException httpFailure) {
                closeQuietly();
                if (httpFailure.responseCode >= 300 && httpFailure.responseCode <= 399) {
                    throw new SabrException("http_redirect_blocked", httpFailure.responseCode);
                }
                throw httpFailure;
            } catch (HttpDataSource.HttpDataSourceException httpException) {
                closeQuietly();
                if (httpException.getCause() instanceof SabrException) {
                    throw (SabrException) httpException.getCause();
                }
                throw httpException;
            } catch (IOException | RuntimeException failure) {
                closeQuietly();
                throw failure;
            }

            try {
                Uri actualUri = delegate.getUri();
                if (actualUri != null) {
                    if (!isSameOrigin(dataSpec.uri, actualUri)) {
                        throw new SabrException("cross_origin_redirect_blocked");
                    }
                    validateUriForMode(actualUri, mode);
                }
                Map<String, List<String>> headers = delegate.getResponseHeaders();
                if (headers != null) {
                    String contentType = null;
                    for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                        String key = entry.getKey();
                        if (key == null) {
                            continue;
                        }
                        if ("location".equalsIgnoreCase(key) && entry.getValue() != null && !entry.getValue().isEmpty()) {
                            throw new SabrException("http_redirect_blocked");
                        }
                        if ("content-type".equalsIgnoreCase(key) && entry.getValue() != null && !entry.getValue().isEmpty()) {
                            contentType = entry.getValue().get(0);
                        }
                    }
                    if (enforceUmpContentType && (contentType == null
                            || !contentType.toLowerCase(Locale.ROOT).startsWith("application/vnd.yt-ump"))) {
                        throw new SabrException("unexpected_content_type");
                    }
                } else if (enforceUmpContentType) {
                    throw new SabrException("unexpected_content_type");
                }
                openedSafely = true;
                return length;
            } catch (IOException | RuntimeException failure) {
                closeQuietly();
                throw failure;
            }
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (!openedSafely) {
                throw new SabrException("transport_not_open");
            }
            return delegate.read(buffer, offset, length);
        }

        @Override
        @Nullable
        public Uri getUri() {
            return delegate.getUri();
        }

        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return delegate.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            openedSafely = false;
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            delegate.close();
        }

        private void closeQuietly() {
            openedSafely = false;
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                delegate.close();
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }
}
