/*
 * Adapted from NewTube :sabr-media3 SabrSubtitleSourceFactory (Apache-2.0) and backported
 * from Media3 1.10.1 ProgressiveMediaSource.enableLazyLoadingWithSingleTrack to Media3 1.2.1
 * SingleSampleMediaSource.Factory.
 */
package androidx.media3.exoplayer.source;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;

import java.util.Collections;

/**
 * Media3 1.2.1 compatible sidecar subtitle source factory using {@link SingleSampleMediaSource.Factory}.
 */
public final class SabrSubtitleSourceFactory {
    private SabrSubtitleSourceFactory() {}

    public static MediaSource create(
            DataSource.Factory transport,
            Format format,
            Uri uri,
            @Nullable String visitorCookie) {
        // Sidecar subtitle route is intentionally disabled until per-request/per-host
        // cookie scoping and provider authorization are proved without mutating shared factories.
        throw new UnsupportedOperationException("sabr_subtitle_sidecar_unsupported");
    }
}
