/*
 * Adapted from NewTube :sabr-media3 SabrMediaSource (MIT, commit 6f96a1b42bb9272935360d7e5aec34d35f2753f0)
 * backported to AndroidX Media3 1.2.1 / Java 8 / minSdk 21 with VOX session extensions.
 */
package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.Clock;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.source.BaseMediaSource;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.BandwidthMeter;

import com.newtube.sabr.SabrStreamInfo;

/**
 * Real Media3 {@link BaseMediaSource} for SABR playback over a {@link VoxSabrTransportPolicy}-enforced
 * {@link DataSource.Factory}. Never exposes signed endpoints, query secrets, or tokens in
 * {@link MediaItem}, {@link Timeline}, or analytics specs.
 */
public final class VoxMedia3SabrMediaSource extends BaseMediaSource {
    private final SabrStreamInfo info;
    private final DataSource.Factory transport;
    private final BandwidthMeter bandwidth;
    private final Clock clock;
    private final MediaItem mediaItem;

    public VoxMedia3SabrMediaSource(
            SabrStreamInfo info,
            DataSource.Factory transport,
            BandwidthMeter bandwidth) {
        this(info, transport, bandwidth, Clock.DEFAULT);
    }

    public VoxMedia3SabrMediaSource(
            SabrStreamInfo info,
            DataSource.Factory transport,
            BandwidthMeter bandwidth,
            @Nullable Clock clock) {
        if (info == null || transport == null || bandwidth == null) {
            throw new IllegalArgumentException("SABR source requires info, transport, and bandwidth");
        }
        this.info = info;
        this.transport = VoxSabrTransportPolicy.wrap(transport);
        this.bandwidth = bandwidth;
        this.clock = clock != null ? clock : Clock.DEFAULT;
        String schemePath = info.isLive ? "sabr://live/" : "sabr://vod/";
        this.mediaItem = new MediaItem.Builder()
                .setMediaId(info.videoId)
                .setUri(schemePath + info.videoId)
                .build();
    }

    /** Creates a strict production {@link VoxMedia3SabrMediaSource} via {@link VoxSabrTransportPolicy#wrapProduction}. */
    public static VoxMedia3SabrMediaSource createProduction(
            SabrStreamInfo info,
            DataSource.Factory transport,
            BandwidthMeter bandwidth) {
        return createProduction(info, transport, bandwidth, Clock.DEFAULT);
    }

    /** Creates a strict production {@link VoxMedia3SabrMediaSource} via {@link VoxSabrTransportPolicy#wrapProduction}. */
    public static VoxMedia3SabrMediaSource createProduction(
            SabrStreamInfo info,
            DataSource.Factory transport,
            BandwidthMeter bandwidth,
            @Nullable Clock clock) {
        return new VoxMedia3SabrMediaSource(
                info,
                VoxSabrTransportPolicy.wrapProduction(transport),
                bandwidth,
                clock);
    }

    public SabrStreamInfo getStreamInfo() {
        return info;
    }

    @Override
    public MediaItem getMediaItem() {
        return mediaItem;
    }

    @Override
    protected void prepareSourceInternal(@Nullable TransferListener listener) {
        publishTimeline(info.durationUs, info.isLive, 0L);
    }

    @Override
    public void maybeThrowSourceInfoRefreshError() {
        // Period surfaces fatal stream/protocol errors via maybeThrowPrepareError / SampleStream.maybeThrowError.
    }

    @Override
    protected void releaseSourceInternal() {
    }

    @Override
    public MediaPeriod createPeriod(MediaPeriodId id, Allocator allocator, long startPositionUs) {
        return new VoxMedia3SabrMediaPeriod(
                info,
                transport,
                bandwidth,
                allocator,
                createEventDispatcher(id),
                getPlayerId(),
                this,
                clock);
    }

    @Override
    public void releasePeriod(MediaPeriod period) {
        ((VoxMedia3SabrMediaPeriod) period).release();
    }

    void publishLiveWindow(long windowStartUs, long windowDurationUs, long defaultStartUs) {
        long safeDuration = Math.max(1L, windowDurationUs);
        long safeStart = Math.max(0L, Math.min(defaultStartUs, safeDuration));
        publishTimeline(safeDuration, true, safeStart);
    }

    private void publishTimeline(long durationUs, boolean isLive, long defaultPositionUs) {
        Timeline timeline;
        if (isLive) {
            timeline = new SinglePeriodTimeline(
                    C.TIME_UNSET,
                    durationUs,
                    0L,
                    defaultPositionUs,
                    true,
                    true,
                    false,
                    null,
                    mediaItem);
        } else {
            timeline = new SinglePeriodTimeline(durationUs, true, false, false, null, mediaItem);
        }
        refreshSourceInfo(timeline);
    }

    /** Preserves signed query parameters while updating only {@code rn=<requestNumber>}. */
    public static Uri numberedUri(Uri endpoint, long number) {
        if (number <= 0) {
            throw new IllegalArgumentException("Invalid request number");
        }
        StringBuilder query = new StringBuilder();
        String encoded = endpoint.getEncodedQuery();
        if (encoded != null && !encoded.isEmpty()) {
            for (String parameter : encoded.split("&", -1)) {
                String key = parameter.split("=", 2)[0];
                if ("rn".equals(Uri.decode(key))) {
                    continue;
                }
                if (query.length() > 0) {
                    query.append('&');
                }
                query.append(parameter);
            }
        }
        if (query.length() > 0) {
            query.append('&');
        }
        return endpoint.buildUpon()
                .encodedQuery(query.append("rn=").append(number).toString())
                .build();
    }
}
