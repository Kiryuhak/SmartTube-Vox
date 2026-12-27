/*
 * Adapted from NewTube :sabr-media3 (MIT, commit 6f96a1b42bb9272935360d7e5aec34d35f2753f0).
 */
package com.newtube.sabr;

import android.net.Uri;
import android.util.Base64;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

import com.google.protobuf.ByteString;
import com.newtube.sabr.proto.misc.FormatId;
import com.newtube.sabr.proto.videostreaming.StreamerContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Immutable metadata for one already-permitted SABR stream. Contains no account/token-minting API. */
public final class SabrStreamInfo {
    public static final long DEFAULT_CONNECT_TIMEOUT_MS = 10_000L;
    public static final long DEFAULT_READ_TIMEOUT_MS = 15_000L;
    public static final long DEFAULT_CUMULATIVE_BUDGET_MS = 45_000L;
    private static final String GOOGLEVIDEO_SUFFIX = ".googlevideo.com";

    public final String videoId;
    public final long durationUs;
    public final List<Track> tracks;
    public final Uri endpoint;
    public final ByteString config;
    public final StreamerContext.ClientInfo client;
    @Nullable public final ByteString poToken;
    public final boolean isLive;
    public final int maxTransientRetries;
    public final int maxRedirectHops;
    public final long connectTimeoutMs;
    public final long readTimeoutMs;
    public final long cumulativeBudgetMs;

    @Nullable private final String encodedConfigForCopy;
    private final String clientNameForCopy;
    private final String clientVersionForCopy;
    @Nullable private final String osNameForCopy;
    @Nullable private final String osVersionForCopy;

    public SabrStreamInfo(String videoId, long durationUs, String endpoint, String encodedConfig,
            String clientName, String clientVersion, @Nullable String osName, @Nullable String osVersion,
            List<Track> tracks) {
        this(videoId, durationUs, endpoint, encodedConfig, clientName, clientVersion,
                osName, osVersion, tracks, null, false, 0, 0);
    }

    public SabrStreamInfo(String videoId, long durationUs, String endpoint, String encodedConfig,
            String clientName, String clientVersion, @Nullable String osName, @Nullable String osVersion,
            List<Track> tracks, @Nullable ByteString poToken, boolean isLive,
            int maxTransientRetries, int maxRedirectHops) {
        this(videoId, durationUs, endpoint, encodedConfig, clientName, clientVersion,
                osName, osVersion, tracks, poToken, isLive, maxTransientRetries, maxRedirectHops,
                DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS, DEFAULT_CUMULATIVE_BUDGET_MS);
    }

    public SabrStreamInfo(String videoId, long durationUs, String endpoint, String encodedConfig,
            String clientName, String clientVersion, @Nullable String osName, @Nullable String osVersion,
            List<Track> tracks, @Nullable ByteString poToken, boolean isLive,
            int maxTransientRetries, int maxRedirectHops,
            long connectTimeoutMs, long readTimeoutMs, long cumulativeBudgetMs) {
        if (videoId == null || !videoId.matches("[A-Za-z0-9_-]{11}") || durationUs <= 0
                || durationUs > 7L * 24 * 60 * 60 * 1_000_000L) {
            throw new IllegalArgumentException("Invalid SABR VOD identity/duration");
        }
        Uri uri = validateEndpoint(endpoint);
        if (encodedConfig == null || encodedConfig.isEmpty() || encodedConfig.length() > 1024 * 1024
                || !encodedConfig.matches("[A-Za-z0-9_-]+={0,2}")
                || clientName == null || clientVersion == null || clientVersion.isEmpty()) {
            throw new IllegalArgumentException("Missing SABR configuration/client");
        }
        try {
            config = ByteString.copyFrom(Base64.decode(encodedConfig, Base64.URL_SAFE | Base64.NO_WRAP));
            StreamerContext.ClientInfo.Builder builder = StreamerContext.ClientInfo.newBuilder()
                    .setClientName(StreamerContext.ClientName.valueOf(clientName.toUpperCase(Locale.ROOT)))
                    .setClientVersion(clientVersion);
            if (osName != null) builder.setOsName(osName);
            if (osVersion != null) builder.setOsVersion(osVersion);
            client = builder.build();
        } catch (IllegalArgumentException failure) {
            // Base64/enum exception text can reproduce input. Do not propagate it.
            throw new IllegalArgumentException("Invalid SABR configuration/client");
        }
        if (config.isEmpty() || tracks == null || tracks.isEmpty() || tracks.size() > 256) {
            throw new IllegalArgumentException("Missing or excessive SABR tracks");
        }
        Set<FormatId> identities = new HashSet<>();
        for (Track track : tracks) {
            if (track == null || !identities.add(track.identity)) {
                throw new IllegalArgumentException("Ambiguous SABR track identity");
            }
        }
        if (maxTransientRetries < 0 || maxTransientRetries > 3) {
            throw new IllegalArgumentException("Invalid transient retry bound");
        }
        if (maxRedirectHops < 0 || maxRedirectHops > 2) {
            throw new IllegalArgumentException("Invalid redirect hop bound");
        }
        if (connectTimeoutMs <= 0 || connectTimeoutMs > 120_000L
                || readTimeoutMs <= 0 || readTimeoutMs > 120_000L
                || cumulativeBudgetMs < Math.max(connectTimeoutMs, readTimeoutMs)
                || cumulativeBudgetMs > 600_000L) {
            throw new IllegalArgumentException("Invalid SABR timeout bounds");
        }
        this.videoId = videoId;
        this.durationUs = durationUs;
        this.endpoint = uri;
        this.tracks = Collections.unmodifiableList(new ArrayList<>(tracks));
        this.poToken = poToken != null && !poToken.isEmpty() ? poToken : null;
        this.isLive = isLive;
        this.maxTransientRetries = maxTransientRetries;
        this.maxRedirectHops = maxRedirectHops;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.cumulativeBudgetMs = cumulativeBudgetMs;
        this.encodedConfigForCopy = encodedConfig;
        this.clientNameForCopy = clientName;
        this.clientVersionForCopy = clientVersion;
        this.osNameForCopy = osName;
        this.osVersionForCopy = osVersion;
    }

    public SabrStreamInfo withTimeouts(long connectTimeoutMs, long readTimeoutMs, long cumulativeBudgetMs) {
        return new SabrStreamInfo(
                videoId, durationUs, endpoint.toString(), encodedConfigForCopy,
                clientNameForCopy, clientVersionForCopy, osNameForCopy, osVersionForCopy,
                tracks, poToken, isLive, maxTransientRetries, maxRedirectHops,
                connectTimeoutMs, readTimeoutMs, cumulativeBudgetMs);
    }

    public static Uri validateEndpoint(@Nullable String endpoint) {
        Uri uri = Uri.parse(endpoint == null ? "" : endpoint);
        String host = uri.getHost();
        String lowerHost = host == null ? null : host.toLowerCase(Locale.ROOT);
        if (!"https".equals(uri.getScheme())
                || lowerHost == null
                || lowerHost.length() <= GOOGLEVIDEO_SUFFIX.length()
                || lowerHost.startsWith(".")
                || lowerHost.contains("..")
                || !lowerHost.endsWith(GOOGLEVIDEO_SUFFIX)
                || uri.getUserInfo() != null
                || uri.getFragment() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)
                || !"/videoplayback".equals(uri.getPath())) {
            throw new IllegalArgumentException("Invalid SABR media endpoint");
        }
        return uri;
    }

    public static final class Track {
        public final Format format;
        public final int type;
        @Nullable public final String audioTrackId;
        public final boolean drc;
        public final FormatId identity;

        public Track(Format format, long lastModified, @Nullable String xtags, @Nullable String audioTrackId, boolean drc) {
            int itag;
            try { itag = Integer.parseInt(format.id); }
            catch (RuntimeException ignored) { throw new IllegalArgumentException("Missing SABR itag"); }
            int type = MimeTypes.getTrackType(format.sampleMimeType);
            if (itag <= 0 || lastModified <= 0 || xtags != null && xtags.length() > 4096
                    || type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_VIDEO
                    || !(MimeTypes.VIDEO_MP4.equals(format.containerMimeType)
                        || MimeTypes.AUDIO_MP4.equals(format.containerMimeType)
                        || MimeTypes.VIDEO_WEBM.equals(format.containerMimeType)
                        || MimeTypes.AUDIO_WEBM.equals(format.containerMimeType))) {
                throw new IllegalArgumentException("Unsupported or incomplete SABR track");
            }
            this.format = format;
            this.type = type;
            this.audioTrackId = audioTrackId;
            this.drc = drc;
            FormatId.Builder builder = FormatId.newBuilder().setItag(itag).setLastModified(lastModified);
            if (xtags != null && !xtags.isEmpty()) builder.setXtags(xtags);
            identity = builder.build();
        }

        public String groupKey() {
            return type + ":" + format.sampleMimeType + ":" + format.containerMimeType
                    + (type == C.TRACK_TYPE_AUDIO
                    ? ":" + format.language + ":" + audioTrackId + ":" + drc : "");
        }
    }
}
