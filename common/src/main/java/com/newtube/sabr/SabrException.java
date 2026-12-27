/*
 * Adapted from NewTube :sabr-media3 (MIT, commit 6f96a1b42bb9272935360d7e5aec34d35f2753f0).
 */
package com.newtube.sabr;

import android.net.Uri;

import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxStreamProtectionStatus;

import java.io.IOException;
import java.util.Locale;

/** Terminal, deliberately sanitized source failure: never retain a URL/token/SID/body-bearing cause. */
public class SabrException extends IOException {
    public final String reason;
    public final int httpStatus;
    public final long retryAfterMs;

    public SabrException(String reason) { this(reason, -1, -1L); }

    public SabrException(String reason, int httpStatus) { this(reason, httpStatus, -1L); }

    public SabrException(String reason, int httpStatus, long retryAfterMs) {
        super("SABR stopped: " + sanitizeReason(reason) + (httpStatus > 0 ? " (HTTP " + httpStatus + ")" : ""));
        this.reason = sanitizeReason(reason);
        this.httpStatus = httpStatus;
        this.retryAfterMs = retryAfterMs;
    }

    public static String sanitizeReason(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "unknown";
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("://") || lower.contains("?") || lower.contains("token=")
                || lower.contains("pot=") || lower.contains("sid=") || lower.contains("cookie")) {
            return "sanitized_error";
        }
        return raw;
    }

    /** ReloadPlayerResponse opaque token held separately from sanitized getMessage(). */
    public static final class ReloadRequired extends SabrException {
        @Nullable public final String reloadToken;

        public ReloadRequired(@Nullable String reloadToken) {
            super("response_reload_required");
            this.reloadToken = reloadToken;
        }
    }

    /** Validated SabrRedirect target held separately from sanitized getMessage(). */
    public static final class Redirect extends SabrException {
        public final Uri redirectUri;

        public Redirect(Uri redirectUri) {
            super("server_redirect");
            this.redirectUri = redirectUri;
        }
    }

    /** Typed SabrError without raw URL/token leakage. */
    public static final class ServerError extends SabrException {
        public final int action;
        public final int sabrStatusCode;

        public ServerError(int action, int sabrStatusCode) {
            super("server_error", sabrStatusCode > 0 ? sabrStatusCode : -1);
            this.action = action;
            this.sabrStatusCode = sabrStatusCode;
        }
    }

    /** Typed StreamProtectionStatus demand. */
    public static final class StreamProtection extends SabrException {
        public final VoxStreamProtectionStatus protectionStatus;

        public StreamProtection(VoxStreamProtectionStatus protectionStatus) {
            super("stream_protection");
            this.protectionStatus = protectionStatus;
        }
    }
}
