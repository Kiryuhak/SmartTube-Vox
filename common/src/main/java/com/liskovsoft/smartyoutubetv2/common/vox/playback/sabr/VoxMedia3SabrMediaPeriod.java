/*
 * Adapted from NewTube :sabr-media3 SabrMediaSource.VodPeriod (MIT, commit 6f96a1b42bb9272935360d7e5aec34d35f2753f0)
 * backported to AndroidX Media3 1.2.1 / Java 8 / minSdk 21 with live/DVR and server-seek support.
 */
package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.datasource.DataSource;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.BandwidthMeter;

import com.newtube.sabr.SabrException;
import com.newtube.sabr.SabrProtocol;
import com.newtube.sabr.SabrStreamInfo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Real Media3 {@link MediaPeriod} managing isolated audio and video {@link VoxMedia3SabrSampleStream}s,
 * seek flush/reset, format switches, live window tracking, and bounded terminal sanitized failures.
 */
public final class VoxMedia3SabrMediaPeriod implements MediaPeriod {
    final SabrStreamInfo info;
    final DataSource.Factory transport;
    final BandwidthMeter bandwidth;
    final Allocator allocator;
    final MediaSourceEventListener.EventDispatcher events;
    final PlayerId playerId;
    @Nullable final VoxMedia3SabrMediaSource ownerSource;
    final Clock clock;
    final Handler handler;
    final HandlerWrapper clockHandler;
    final AtomicLong requestNumbers = new AtomicLong();
    final TrackGroupArray groups;
    final List<List<SabrStreamInfo.Track>> groupTracks = new ArrayList<>();
    final List<VoxMedia3SabrSampleStream> streams = new ArrayList<>();
    final VoxSabrCdnSelector cdnSelector;
    final AtomicInteger terminalErrorEmissionCount = new AtomicInteger();
    final AtomicInteger suppressedRepeatErrorCount = new AtomicInteger();

    @Nullable Callback callback;
    @Nullable volatile SabrException fatal;
    volatile boolean released;
    long playbackPositionUs;
    long liveMinSeekableMs = -1L;
    long liveMaxSeekableMs = -1L;
    long liveHeadSequenceTimeMs = -1L;
    long pendingDiscontinuityUs = C.TIME_UNSET;

    public VoxMedia3SabrMediaPeriod(
            SabrStreamInfo info,
            DataSource.Factory transport,
            BandwidthMeter bandwidth,
            Allocator allocator,
            MediaSourceEventListener.EventDispatcher events,
            PlayerId playerId,
            @Nullable VoxMedia3SabrMediaSource ownerSource) {
        this(info, transport, bandwidth, allocator, events, playerId, ownerSource, Clock.DEFAULT);
    }

    public VoxMedia3SabrMediaPeriod(
            SabrStreamInfo info,
            DataSource.Factory transport,
            BandwidthMeter bandwidth,
            Allocator allocator,
            MediaSourceEventListener.EventDispatcher events,
            PlayerId playerId,
            @Nullable VoxMedia3SabrMediaSource ownerSource,
            @Nullable Clock clock) {
        this.info = info;
        this.transport = VoxSabrTransportPolicy.wrap(transport);
        this.bandwidth = bandwidth;
        this.allocator = allocator;
        this.events = events;
        this.playerId = playerId;
        this.ownerSource = ownerSource;
        this.clock = clock != null ? clock : Clock.DEFAULT;
        Looper looper = Looper.myLooper();
        Looper targetLooper = looper != null ? looper : Looper.getMainLooper();
        this.handler = new Handler(targetLooper);
        this.clockHandler = this.clock.createHandler(targetLooper, null);
        this.cdnSelector = new VoxSabrCdnSelector(info.endpoint.toString());

        Map<String, List<SabrStreamInfo.Track>> grouped = new LinkedHashMap<>();
        for (SabrStreamInfo.Track track : info.tracks) {
            String key = track.groupKey();
            List<SabrStreamInfo.Track> bucket = grouped.get(key);
            if (bucket == null) {
                bucket = new ArrayList<>();
                grouped.put(key, bucket);
            }
            bucket.add(track);
        }
        List<TrackGroup> list = new ArrayList<>();
        for (Map.Entry<String, List<SabrStreamInfo.Track>> group : grouped.entrySet()) {
            groupTracks.add(group.getValue());
            Format[] formats = new Format[group.getValue().size()];
            for (int i = 0; i < formats.length; i++) {
                formats[i] = group.getValue().get(i).format.buildUpon().build();
            }
            list.add(new TrackGroup("sabr:" + group.getKey(), formats));
        }
        this.groups = new TrackGroupArray(list.toArray(new TrackGroup[0]));
    }

    @Nullable
    public SabrException getFatalError() {
        return fatal;
    }

    public boolean isReleased() {
        return released;
    }

    public int getTerminalErrorEmissionCount() {
        return terminalErrorEmissionCount.get();
    }

    public int getSuppressedRepeatErrorCount() {
        return suppressedRepeatErrorCount.get();
    }

    public List<VoxMedia3SabrSampleStream> getActiveStreams() {
        return Collections.unmodifiableList(new ArrayList<>(streams));
    }

    public long getLiveMinSeekableMs() {
        return liveMinSeekableMs;
    }

    public long getLiveMaxSeekableMs() {
        return liveMaxSeekableMs;
    }

    public long getLiveHeadSequenceTimeMs() {
        return liveHeadSequenceTimeMs;
    }

    @Nullable
    SabrStreamInfo.Track selectedAudioTrack() {
        for (VoxMedia3SabrSampleStream stream : streams) {
            if (stream.track != null && stream.track.type == C.TRACK_TYPE_AUDIO) {
                return stream.track;
            }
        }
        return null;
    }

    SabrStreamInfo.Track selectedTrack(ExoTrackSelection selection) {
        int group = groups.indexOf(selection.getTrackGroup());
        if (group < 0) {
            throw new IllegalArgumentException("Unknown SABR track group");
        }
        return groupTracks.get(group).get(selection.getSelectedIndexInTrackGroup());
    }

    @Override
    public void prepare(Callback callback, long positionUs) {
        this.callback = callback;
        playbackPositionUs = clampPositionUs(positionUs);
        callback.onPrepared(this);
    }

    @Override
    public void maybeThrowPrepareError() throws IOException {
        if (fatal != null) {
            throw fatal;
        }
    }

    @Override
    public TrackGroupArray getTrackGroups() {
        return groups;
    }

    @Override
    public long selectTracks(
            ExoTrackSelection[] selections,
            boolean[] mayRetainStreamFlags,
            SampleStream[] streamsOut,
            boolean[] streamResetFlags,
            long positionUs) {
        playbackPositionUs = clampPositionUs(positionUs);
        for (int i = 0; i < selections.length; i++) {
            if (streamsOut[i] != null && (selections[i] == null || !mayRetainStreamFlags[i])) {
                VoxMedia3SabrSampleStream old = (VoxMedia3SabrSampleStream) streamsOut[i];
                streams.remove(old);
                old.release();
                streamsOut[i] = null;
            }
            if (selections[i] == null) {
                continue;
            }
            if (streamsOut[i] == null) {
                VoxMedia3SabrSampleStream stream = new VoxMedia3SabrSampleStream(this, selections[i], playbackPositionUs);
                streams.add(stream);
                streamsOut[i] = stream;
                streamResetFlags[i] = true;
            } else {
                ((VoxMedia3SabrSampleStream) streamsOut[i]).selection = selections[i];
            }
        }
        return playbackPositionUs;
    }

    @Override
    public void discardBuffer(long positionUs, boolean toKeyframe) {
        for (VoxMedia3SabrSampleStream stream : streams) {
            if (!stream.pendingReset) {
                stream.queue.discardTo(positionUs, toKeyframe, true);
            }
        }
    }

    @Override
    public long readDiscontinuity() {
        long result = pendingDiscontinuityUs;
        pendingDiscontinuityUs = C.TIME_UNSET;
        return result;
    }

    @Override
    public long seekToUs(long positionUs) {
        long clamped = clampPositionUs(positionUs);
        playbackPositionUs = clamped;
        for (VoxMedia3SabrSampleStream stream : streams) {
            stream.reset(clamped);
        }
        return clamped;
    }

    @Override
    public long getAdjustedSeekPositionUs(long positionUs, SeekParameters seekParameters) {
        return clampPositionUs(positionUs);
    }

    @Override
    public long getBufferedPositionUs() {
        if (streams.isEmpty()) {
            return playbackPositionUs;
        }
        long minimum = Long.MAX_VALUE;
        for (VoxMedia3SabrSampleStream stream : streams) {
            if (!stream.finished) {
                minimum = Math.min(minimum, stream.bufferedPositionUs());
            }
        }
        return minimum == Long.MAX_VALUE ? C.TIME_END_OF_SOURCE : minimum;
    }

    @Override
    public long getNextLoadPositionUs() {
        if (streams.isEmpty()) {
            return playbackPositionUs;
        }
        long minimum = Long.MAX_VALUE;
        for (VoxMedia3SabrSampleStream stream : streams) {
            if (!stream.finished) {
                minimum = Math.min(minimum, stream.nextLoadUs);
            }
        }
        return minimum == Long.MAX_VALUE ? C.TIME_END_OF_SOURCE : minimum;
    }

    @Override
    public boolean continueLoading(LoadingInfo loadingInfo) {
        if (released || fatal != null) {
            return false;
        }
        playbackPositionUs = Math.max(0L, loadingInfo.playbackPositionUs);
        long minimum = getNextLoadPositionUs();
        if (minimum == C.TIME_END_OF_SOURCE) {
            return false;
        }
        boolean madeProgress = false;
        for (VoxMedia3SabrSampleStream stream : streams) {
            if (stream.nextLoadUs <= minimum + 10_000_000L) {
                madeProgress |= stream.start(loadingInfo);
            }
        }
        return madeProgress;
    }

    @Override
    public boolean isLoading() {
        for (VoxMedia3SabrSampleStream stream : streams) {
            if (stream.loader.isLoading()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void reevaluateBuffer(long positionUs) {
    }

    void requestContinue() {
        if (!released && fatal == null && callback != null) {
            callback.onContinueLoadingRequested(this);
        }
    }

    void onLiveMetadataUpdated(SabrProtocol.State state) {
        if (released || !state.isLive) {
            return;
        }
        if (state.liveMinSeekableMs >= 0L) {
            liveMinSeekableMs = state.liveMinSeekableMs;
        }
        if (state.liveMaxSeekableMs >= 0L) {
            liveMaxSeekableMs = state.liveMaxSeekableMs;
        }
        if (state.liveHeadSequenceTimeMs >= 0L) {
            liveHeadSequenceTimeMs = state.liveHeadSequenceTimeMs;
        }
        if (ownerSource != null && liveMaxSeekableMs > 0L) {
            long minMs = Math.max(0L, liveMinSeekableMs);
            long windowDurationUs = Math.max(1L, (liveMaxSeekableMs - minMs) * 1000L);
            long startMs = state.getLiveStartPositionMs();
            long defaultPosUs = startMs >= minMs ? (startMs - minMs) * 1000L : 0L;
            ownerSource.publishLiveWindow(minMs * 1000L, windowDurationUs, defaultPosUs);
        }
    }

    void onServerSeekRequested(long seekTargetUs) {
        if (released || fatal != null) {
            return;
        }
        long clamped = clampPositionUs(seekTargetUs);
        playbackPositionUs = clamped;
        pendingDiscontinuityUs = clamped;
        for (VoxMedia3SabrSampleStream stream : streams) {
            stream.reset(clamped);
        }
    }

    void recordSuppressedRepeatError() {
        suppressedRepeatErrorCount.incrementAndGet();
    }

    void fail(SabrException error, VoxMedia3SabrSampleStream source) {
        fail(error, source, null);
    }

    void fail(SabrException error, VoxMedia3SabrSampleStream source, @Nullable LoadEventInfo eventInfo) {
        if (released || fatal != null) {
            suppressedRepeatErrorCount.incrementAndGet();
            return;
        }
        fatal = error;
        terminalErrorEmissionCount.incrementAndGet();
        clockHandler.removeCallbacksAndMessages(null);
        handler.removeCallbacksAndMessages(null);
        for (VoxMedia3SabrSampleStream stream : streams) {
            stream.cancelTimersAndWatchdog();
            if (stream != source && stream.loader.isLoading()) {
                stream.loader.cancelLoading();
            }
        }
        if (eventInfo != null && source.track != null) {
            events.loadError(eventInfo, C.DATA_TYPE_MEDIA, error, true);
        }
        if (callback != null) {
            callback.onContinueLoadingRequested(this);
        }
    }

    public void release() {
        if (released) {
            return;
        }
        released = true;
        clockHandler.removeCallbacksAndMessages(null);
        handler.removeCallbacksAndMessages(null);
        for (VoxMedia3SabrSampleStream stream : streams) {
            stream.release();
        }
        streams.clear();
        callback = null;
    }

    private long clampPositionUs(long positionUs) {
        long clamped = Math.max(0L, Math.min(positionUs, info.durationUs));
        if (info.isLive && liveMinSeekableMs >= 0L && liveMaxSeekableMs >= liveMinSeekableMs) {
            long minUs = liveMinSeekableMs * 1000L;
            long maxUs = Math.min(info.durationUs, liveMaxSeekableMs * 1000L);
            clamped = Math.max(minUs, Math.min(clamped, maxUs));
        }
        return clamped;
    }
}
