/*
 * Adapted from NewTube :sabr-media3 SabrMediaSource.TrackStream & MediaLoad (MIT, commit 6f96a1b42bb9272935360d7e5aec34d35f2753f0)
 * backported to AndroidX Media3 1.2.1 / Java 8 / minSdk 21 with bounded transient retries,
 * immutable MediaLoad host switching, sample queue ownership rollback, injectable Clock deadlines,
 * non-blocking async transport closer, and strict worker liveness guards.
 */
package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.SampleQueue;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.chunk.BundledChunkExtractor;
import androidx.media3.exoplayer.source.chunk.ChunkExtractor;
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Loader;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.DummyTrackOutput;
import androidx.media3.extractor.TrackOutput;

import com.newtube.sabr.SabrException;
import com.newtube.sabr.SabrProtocol;
import com.newtube.sabr.SabrStreamInfo;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.TimeZone;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Real Media3 {@link SampleStream} backed by {@link SampleQueue}, {@link BundledChunkExtractor},
 * and {@link Loader}, enforcing track isolation, seek-generation resets, immutable per-attempt
 * {@link MediaLoad} routing, injectable {@link Clock} open/read/cumulative watchdogs,
 * non-blocking async transport close dispatch, worker liveness gating, and {@link SampleQueue}
 * rollback ownership.
 *
 * <p>Native {@code HttpURLConnection} cancellation limit: DNS resolution and blocking {@code connect()}
 * syscalls cannot be interrupted reliably by {@link Thread#interrupt()}, and {@code disconnect()}
 * from another thread can contend or block until {@code connectTimeoutMs} expires. Therefore
 * {@code close()} is never invoked synchronously on the owner/watchdog {@code HandlerWrapper} thread;
 * it is dispatched at-most-once to a bounded daemon closer thread and guarded by {@code workerAlive}
 * and {@code closeTimedOut} so stuck workers fail closed without overlapping retries.
 */
public final class VoxMedia3SabrSampleStream implements SampleStream, Loader.Callback<VoxMedia3SabrSampleStream.MediaLoad> {
    static final int IDLE_DELAY_MS = 250;
    static final int MAX_IDLE_DELAY_MS = 4000;
    static final int MAX_STARVED_IDLE_LOADS = 3;
    static final int MAX_RATE_LIMIT_RETRIES = 1;
    static final long RATE_LIMIT_MIN_BACKOFF_MS = 500L;
    static final long CLOSE_WAIT_TIMEOUT_MS = 100L;

    private static final Map<String, String> SABR_REQUEST_HEADERS;
    static {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/x-protobuf");
        headers.put("Accept", "application/vnd.yt-ump");
        SABR_REQUEST_HEADERS = Collections.unmodifiableMap(headers);
    }

    final VoxMedia3SabrMediaPeriod period;
    final Loader loader = new Loader("VoxSabrVOD");
    final SampleQueue queue;
    final Set<String> visitedRedirectHosts = new HashSet<>();
    final List<String> sanitizedHostTrace = new ArrayList<>();
    final List<MediaLoad> aliveWorkers = new CopyOnWriteArrayList<>();
    final ExecutorService closerExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "VoxSabrCloser");
            thread.setDaemon(true);
            return thread;
        }
    });

    ExoTrackSelection selection;
    SabrProtocol.State state;
    @Nullable SabrStreamInfo.Track track;
    @Nullable ChunkExtractor extractor;
    Uri activeEndpoint;
    long generation;
    long nextLoadUs;
    long resetPositionUs;
    long notBeforeMs;
    long cumulativeWindowStartMs = -1L;
    int idleLoads;
    int starvedIdleLoads;
    int transientRetries;
    int rateLimitRetries;
    int redirectHops;
    boolean pendingReset;
    boolean finished;
    boolean released;
    @Nullable MediaLoad activeLoad;
    @Nullable volatile Throwable lastCloseException;
    volatile boolean lastCloseTimedOut;

    VoxMedia3SabrSampleStream(VoxMedia3SabrMediaPeriod period, ExoTrackSelection selection, long positionUs) {
        this.period = period;
        this.selection = selection;
        this.queue = SampleQueue.createWithoutDrm(period.allocator);
        this.nextLoadUs = this.resetPositionUs = positionUs;
        this.state = new SabrProtocol.State(positionUs, period.info.durationUs);
        this.activeEndpoint = period.info.endpoint;
        seedRedirectHost(this.activeEndpoint);
        this.queue.setStartTimeUs(positionUs);
    }

    private void seedRedirectHost(@Nullable Uri endpoint) {
        if (endpoint != null && endpoint.getHost() != null) {
            visitedRedirectHosts.add(endpoint.getHost().toLowerCase(Locale.ROOT));
        }
    }

    private void recordHostTrace(@Nullable Uri endpoint) {
        String host = endpoint != null ? endpoint.getHost() : null;
        if (host != null && !host.isEmpty()) {
            sanitizedHostTrace.add(host.toLowerCase(Locale.ROOT));
        }
    }

    boolean hasAliveWorker() {
        for (MediaLoad worker : aliveWorkers) {
            if (worker.workerAlive.get()) {
                return true;
            }
        }
        return false;
    }

    boolean hasOtherAliveWorker(MediaLoad current) {
        for (MediaLoad worker : aliveWorkers) {
            if (worker != current && worker.workerAlive.get()) {
                return true;
            }
        }
        return false;
    }

    public List<String> getSanitizedHostTrace() {
        return Collections.unmodifiableList(new ArrayList<>(sanitizedHostTrace));
    }

    public long getNextLoadPositionUs() {
        return nextLoadUs;
    }

    public long getGeneration() {
        return generation;
    }

    public int getTransientRetryCount() {
        return transientRetries;
    }

    public int getRateLimitRetryCount() {
        return rateLimitRetries;
    }

    public int getRedirectHopCount() {
        return redirectHops;
    }

    @Nullable
    public Throwable getLastCloseException() {
        return lastCloseException;
    }

    public boolean isLastCloseTimedOut() {
        return lastCloseTimedOut;
    }

    @Override
    public boolean isReady() {
        return !pendingReset && period.fatal == null && queue.isReady(finished);
    }

    @Override
    public void maybeThrowError() throws IOException {
        if (period.fatal != null) {
            throw period.fatal;
        }
        loader.maybeThrowError();
    }

    @Override
    public int readData(FormatHolder holder, DecoderInputBuffer buffer, int flags) {
        if (pendingReset || period.fatal != null) {
            return C.RESULT_NOTHING_READ;
        }
        return queue.read(holder, buffer, flags, finished);
    }

    @Override
    public int skipData(long positionUs) {
        if (pendingReset || period.fatal != null) {
            return 0;
        }
        int count = queue.getSkipCount(positionUs, finished);
        queue.skip(count);
        return count;
    }

    long bufferedPositionUs() {
        return pendingReset ? resetPositionUs : Math.max(nextLoadUs, queue.getLargestQueuedTimestampUs());
    }

    boolean start(LoadingInfo loadingInfo) {
        if (released || finished || loader.isLoading() || period.fatal != null) {
            return false;
        }
        if (hasAliveWorker()) {
            period.fail(new SabrException("non_cooperative_worker_alive"), this);
            return false;
        }
        if (lastCloseTimedOut) {
            period.fail(new SabrException("transport_close_blocked"), this);
            return false;
        }
        long nowMs = period.clock.elapsedRealtime();
        if (nowMs < notBeforeMs) {
            return false;
        }
        if (pendingReset) {
            completeReset();
        }
        if (nextLoadUs >= period.info.durationUs) {
            finished = true;
            return true;
        }
        if (cumulativeWindowStartMs < 0L) {
            cumulativeWindowStartMs = nowMs;
        }
        long cumulativeDeadlineMs = cumulativeWindowStartMs + period.info.cumulativeBudgetMs;
        if (nowMs >= cumulativeDeadlineMs) {
            period.fail(new SabrException("cumulative_timeout"), this);
            return false;
        }

        MediaChunkIterator[] iterators = new MediaChunkIterator[selection.length()];
        Arrays.fill(iterators, MediaChunkIterator.EMPTY);
        selection.updateSelectedTrack(
                period.playbackPositionUs,
                Math.max(0L, bufferedPositionUs() - period.playbackPositionUs),
                C.TIME_UNSET,
                Collections.emptyList(),
                iterators);
        SabrStreamInfo.Track chosen = period.selectedTrack(selection);
        if (track != chosen || extractor == null) {
            track = chosen;
            if (extractor != null) {
                extractor.release();
            }
            extractor = new BundledChunkExtractor.Factory().createProgressiveMediaExtractor(
                    track.type,
                    track.format,
                    false,
                    Collections.emptyList(),
                    null,
                    period.playerId);
            if (extractor == null) {
                period.fail(new SabrException("unsupported_extractor"), this);
                return false;
            }
            state = state.copy();
            state.resetExtractorBinding();
            state.knownDurationUs = period.info.durationUs;
        }

        int writeIndexBeforeLoad = queue.getWriteIndex();
        MediaLoad load = new MediaLoad(
                this,
                generation,
                period.requestNumbers.incrementAndGet(),
                loadingInfo.playbackSpeed,
                activeEndpoint,
                writeIndexBeforeLoad,
                nowMs,
                cumulativeDeadlineMs);
        activeLoad = load;
        recordHostTrace(activeEndpoint);
        long started = loader.startLoading(load, this, 0);
        scheduleWatchdog(load);
        period.events.loadStarted(
                load.event(started, 0L),
                C.DATA_TYPE_MEDIA,
                track.type,
                track.format,
                selection.getSelectionReason(),
                null,
                nextLoadUs,
                C.TIME_UNSET);
        return true;
    }

    private void scheduleWatchdog(final MediaLoad load) {
        long nowMs = period.clock.elapsedRealtime();
        long deadlineMs = Math.min(load.phaseDeadlineMs, load.cumulativeDeadlineMs);
        long delayMs = Math.max(1L, deadlineMs - nowMs);
        period.clockHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                onWatchdogTick(load, this);
            }
        }, delayMs);
    }

    private void onWatchdogTick(MediaLoad load, Runnable self) {
        if (released || period.fatal != null || load != activeLoad || load.generation != generation
                || load.phase == MediaLoad.PHASE_DONE) {
            return;
        }
        long nowMs = period.clock.elapsedRealtime();
        if (nowMs >= load.cumulativeDeadlineMs) {
            load.cancelByTimeout("cumulative_timeout");
            return;
        }
        long phaseDeadline = load.phaseDeadlineMs;
        if (nowMs >= phaseDeadline) {
            String reason = load.phase == MediaLoad.PHASE_OPENING ? "connect_timeout" : "read_timeout";
            load.cancelByTimeout(reason);
            return;
        }
        long nextDeadlineMs = Math.min(phaseDeadline, load.cumulativeDeadlineMs);
        period.clockHandler.postDelayed(self, Math.max(1L, nextDeadlineMs - nowMs));
    }

    void cancelTimersAndWatchdog() {
        MediaLoad current = activeLoad;
        activeLoad = null;
        if (current != null) {
            current.cancelLoad();
        }
    }

    private void scheduleContinuation(long delayMs) {
        final long expectedGeneration = generation;
        Runnable continuation = new Runnable() {
            @Override
            public void run() {
                if (!released && expectedGeneration == generation && period.fatal == null) {
                    period.requestContinue();
                }
            }
        };
        if (delayMs <= 0L) {
            period.clockHandler.post(continuation);
        } else {
            period.clockHandler.postDelayed(continuation, delayMs);
        }
    }

    void reset(long positionUs) {
        generation++;
        resetPositionUs = nextLoadUs = positionUs;
        finished = false;
        pendingReset = true;
        notBeforeMs = 0L;
        cumulativeWindowStartMs = -1L;
        transientRetries = 0;
        rateLimitRetries = 0;
        visitedRedirectHosts.clear();
        seedRedirectHost(activeEndpoint);
        activeLoad = null;
        if (loader.isLoading()) {
            loader.cancelLoading();
        } else {
            completeReset();
        }
    }

    private void completeReset() {
        idleLoads = 0;
        starvedIdleLoads = 0;
        queue.reset(true);
        queue.setStartTimeUs(resetPositionUs);
        if (extractor != null) {
            extractor.release();
        }
        extractor = null;
        track = null;
        state = new SabrProtocol.State(resetPositionUs, period.info.durationUs);
        pendingReset = false;
    }

    private void releaseExtractorForReset() {
        if (extractor != null) {
            extractor.release();
            extractor = null;
        }
        track = null;
        state = state.copy();
        state.resetExtractorBinding();
    }

    void release() {
        if (released) {
            return;
        }
        released = true;
        generation++;
        cancelTimersAndWatchdog();
        queue.preRelease();
        loader.release(new Loader.ReleaseCallback() {
            @Override
            public void onLoaderReleased() {
                if (extractor != null) {
                    extractor.release();
                    extractor = null;
                }
                queue.release();
                closerExecutor.shutdown();
            }
        });
    }

    @Override
    public void onLoadCompleted(MediaLoad load, long elapsedMs, long durationMs) {
        if (activeLoad == load) {
            activeLoad = null;
        }
        period.events.loadCompleted(
                load.event(elapsedMs, durationMs),
                C.DATA_TYPE_MEDIA,
                load.track.type,
                load.track.format,
                selection.getSelectionReason(),
                null,
                load.startUs,
                load.response == null ? C.TIME_UNSET : load.response.result.endUs);
        if (released || load.generation != generation || period.fatal != null) {
            return;
        }
        if (load.closeTimedOut) {
            period.fail(new SabrException("transport_close_blocked"), this, load.event(elapsedMs, durationMs));
            return;
        }
        if (load.closeException != null) {
            period.fail(new SabrException("transport_close_failed"), this, load.event(elapsedMs, durationMs));
            return;
        }
        if (hasOtherAliveWorker(load)) {
            period.fail(new SabrException("non_cooperative_worker_alive"), this, load.event(elapsedMs, durationMs));
            return;
        }
        state = load.response.result;
        if (state.isLive) {
            period.onLiveMetadataUpdated(state);
        }
        if (state.pendingServerSeekUs != C.TIME_UNSET) {
            long targetUs = state.pendingServerSeekUs;
            state.pendingServerSeekUs = C.TIME_UNSET;
            period.onServerSeekRequested(targetUs);
            period.requestContinue();
            return;
        }
        long nowMs = period.clock.elapsedRealtime();
        if (load.idle) {
            if (nextLoadUs <= period.playbackPositionUs && ++starvedIdleLoads >= MAX_STARVED_IDLE_LOADS) {
                period.fail(new SabrException("no_media_progress"), this, load.event(elapsedMs, durationMs));
                return;
            }
            long delay = Math.max(state.backoffMs, Math.min(MAX_IDLE_DELAY_MS,
                    IDLE_DELAY_MS << Math.min(4, idleLoads++)));
            if (cumulativeWindowStartMs >= 0L && (nowMs + delay - cumulativeWindowStartMs) >= period.info.cumulativeBudgetMs) {
                period.fail(new SabrException("cumulative_timeout"), this, load.event(elapsedMs, durationMs));
                return;
            }
            notBeforeMs = nowMs + delay;
            scheduleContinuation(delay);
            return;
        }
        idleLoads = 0;
        starvedIdleLoads = 0;
        if (load.response.completedSegments > 0) {
            transientRetries = 0;
            rateLimitRetries = 0;
            cumulativeWindowStartMs = -1L;
        }
        nextLoadUs = state.endUs;
        finished = load.response.completedSegments > 0 && nextLoadUs >= state.knownDurationUs;
        notBeforeMs = nowMs + state.backoffMs;
        if (state.backoffMs > 0) {
            scheduleContinuation(state.backoffMs);
        } else {
            period.requestContinue();
        }
    }

    @Override
    public void onLoadCanceled(MediaLoad load, long elapsedMs, long durationMs, boolean wasReleased) {
        if (activeLoad == load) {
            activeLoad = null;
        }
        period.events.loadCanceled(load.event(elapsedMs, durationMs), C.DATA_TYPE_MEDIA);
        if (released || wasReleased) {
            return;
        }
        if (load.closeTimedOut) {
            period.fail(new SabrException("transport_close_blocked"), this, load.event(elapsedMs, durationMs));
            return;
        }
        if (load.closeException != null) {
            period.fail(new SabrException("transport_close_failed"), this, load.event(elapsedMs, durationMs));
            return;
        }
        if (hasOtherAliveWorker(load)) {
            period.fail(new SabrException("non_cooperative_worker_alive"), this, load.event(elapsedMs, durationMs));
            return;
        }
        if (pendingReset && load.generation == generation) {
            completeReset();
        } else if (pendingReset) {
            completeReset();
        }
        period.requestContinue();
    }

    @Override
    public Loader.LoadErrorAction onLoadError(
            MediaLoad load,
            long elapsedMs,
            long durationMs,
            IOException error,
            int errorCount) {
        if (activeLoad == load) {
            activeLoad = null;
        }
        if (released || load.generation != generation || period.fatal != null) {
            if (!released && period.fatal != null) {
                period.recordSuppressedRepeatError();
            }
            return Loader.DONT_RETRY;
        }

        boolean rolledBackPartialSamples = false;
        if (load.wrotePartialSamples(queue.getWriteIndex())) {
            if (queue.getReadIndex() > load.writeIndexBeforeLoad) {
                SabrException consumedErr = new SabrException("partial_samples_consumed");
                releaseExtractorForReset();
                period.fail(consumedErr, this, load.event(elapsedMs, durationMs));
                return Loader.DONT_RETRY_FATAL;
            }
            queue.discardUpstreamSamples(load.writeIndexBeforeLoad);
            releaseExtractorForReset();
            rolledBackPartialSamples = true;
        }

        if (load.closeTimedOut) {
            period.fail(new SabrException("transport_close_blocked"), this, load.event(elapsedMs, durationMs));
            return Loader.DONT_RETRY_FATAL;
        }
        if (load.closeException != null) {
            period.fail(new SabrException("transport_close_failed"), this, load.event(elapsedMs, durationMs));
            return Loader.DONT_RETRY_FATAL;
        }
        if (hasOtherAliveWorker(load)) {
            period.fail(new SabrException("non_cooperative_worker_alive"), this, load.event(elapsedMs, durationMs));
            return Loader.DONT_RETRY_FATAL;
        }

        SabrException safe = classifyError(load, error);
        long nowMs = period.clock.elapsedRealtime();

        if ("cumulative_timeout".equals(safe.reason)
                || (cumulativeWindowStartMs >= 0L && (nowMs - cumulativeWindowStartMs) >= period.info.cumulativeBudgetMs)) {
            period.fail(new SabrException("cumulative_timeout"), this, load.event(elapsedMs, durationMs));
            return Loader.DONT_RETRY_FATAL;
        }

        if (safe instanceof SabrException.Redirect) {
            Uri target = ((SabrException.Redirect) safe).redirectUri;
            String targetHost = target.getHost() != null ? target.getHost().toLowerCase(Locale.ROOT) : "";
            if (visitedRedirectHosts.contains(targetHost)) {
                period.fail(new SabrException("redirect_loop"), this, load.event(elapsedMs, durationMs));
                return Loader.DONT_RETRY_FATAL;
            }
            if (redirectHops < period.info.maxRedirectHops) {
                redirectHops++;
                visitedRedirectHosts.add(targetHost);
                activeEndpoint = target;
                notBeforeMs = nowMs;
                // Schedule a brand-new immutable MediaLoad targeting the validated redirect endpoint.
                scheduleContinuation(0L);
                return Loader.DONT_RETRY;
            }
            period.fail(safe, this, load.event(elapsedMs, durationMs));
            return Loader.DONT_RETRY_FATAL;
        }

        if (safe.httpStatus == 429) {
            if (period.info.maxTransientRetries <= 0
                    || rateLimitRetries >= MAX_RATE_LIMIT_RETRIES
                    || safe.retryAfterMs > 30_000L) {
                SabrException terminal = safe.retryAfterMs > 30_000L
                        ? new SabrException("retry_after_exceeded", safe.httpStatus, safe.retryAfterMs)
                        : safe;
                period.fail(terminal, this, load.event(elapsedMs, durationMs));
                return Loader.DONT_RETRY_FATAL;
            }
            long backoffMs = safe.retryAfterMs > 0L
                    ? Math.max(RATE_LIMIT_MIN_BACKOFF_MS, safe.retryAfterMs)
                    : RATE_LIMIT_MIN_BACKOFF_MS;
            if (cumulativeWindowStartMs >= 0L
                    && (nowMs + backoffMs - cumulativeWindowStartMs) >= period.info.cumulativeBudgetMs) {
                period.fail(new SabrException("cumulative_timeout"), this, load.event(elapsedMs, durationMs));
                return Loader.DONT_RETRY_FATAL;
            }
            rateLimitRetries++;
            transientRetries++;
            advanceCdnEndpoint(load.endpoint);
            notBeforeMs = nowMs + backoffMs;
            scheduleContinuation(backoffMs);
            return Loader.DONT_RETRY;
        }

        if (safe.httpStatus == 503 && safe.retryAfterMs > 30_000L) {
            period.fail(
                    new SabrException("retry_after_exceeded", safe.httpStatus, safe.retryAfterMs),
                    this,
                    load.event(elapsedMs, durationMs));
            return Loader.DONT_RETRY_FATAL;
        }

        if (isRetryableTransient(safe, rolledBackPartialSamples) && transientRetries < period.info.maxTransientRetries) {
            long baseDelayMs = Math.min(500L, 25L * (1L << Math.min(4, transientRetries)));
            long delayMs = (safe.httpStatus == 503 && safe.retryAfterMs > 0L)
                    ? Math.max(baseDelayMs, safe.retryAfterMs)
                    : baseDelayMs;
            if (cumulativeWindowStartMs >= 0L
                    && (nowMs + delayMs - cumulativeWindowStartMs) >= period.info.cumulativeBudgetMs) {
                period.fail(new SabrException("cumulative_timeout"), this, load.event(elapsedMs, durationMs));
                return Loader.DONT_RETRY_FATAL;
            }
            transientRetries++;
            advanceCdnEndpoint(load.endpoint);
            notBeforeMs = nowMs + delayMs;
            // NEVER use Loader.createRetryAction (which reuses the stale MediaLoad endpoint/DataSpec).
            scheduleContinuation(delayMs);
            return Loader.DONT_RETRY;
        }

        period.fail(safe, this, load.event(elapsedMs, durationMs));
        return Loader.DONT_RETRY_FATAL;
    }

    private static final long MAX_RETRY_AFTER_MS = 30_000L;
    private static final String[] HTTP_DATE_PATTERNS = {
            "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
            "EEEE, dd-MMM-yy HH:mm:ss 'GMT'",
            "EEE MMM d HH:mm:ss yyyy"
    };

    private static boolean isAllDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static long parseHttpDateUtcMs(String value) {
        TimeZone gmt = TimeZone.getTimeZone("GMT");
        for (String pattern : HTTP_DATE_PATTERNS) {
            SimpleDateFormat fmt = new SimpleDateFormat(pattern, Locale.US);
            fmt.setTimeZone(gmt);
            fmt.setLenient(false);
            ParsePosition pos = new ParsePosition(0);
            Date parsed = fmt.parse(value, pos);
            if (parsed != null && pos.getIndex() == value.length()) {
                return parsed.getTime();
            }
        }
        return -1L;
    }

    static long parseRetryAfterMs(@Nullable Map<String, List<String>> headers) {
        return parseRetryAfterMs(headers, System.currentTimeMillis());
    }

    static long parseRetryAfterMs(@Nullable Map<String, List<String>> headers, long nowMs) {
        if (headers == null || headers.isEmpty()) {
            return -1L;
        }
        long maxValidMs = -1L;
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() == null || !"retry-after".equalsIgnoreCase(entry.getKey().trim())) {
                continue;
            }
            List<String> values = entry.getValue();
            if (values == null) {
                continue;
            }
            for (String raw : values) {
                if (raw == null) {
                    continue;
                }
                String trimmed = raw.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (isAllDigits(trimmed)) {
                    try {
                        long seconds = Long.parseLong(trimmed);
                        if (seconds > MAX_RETRY_AFTER_MS / 1000L) {
                            return Long.MAX_VALUE;
                        }
                        maxValidMs = Math.max(maxValidMs, seconds * 1000L);
                    } catch (NumberFormatException overflow) {
                        return Long.MAX_VALUE;
                    }
                } else {
                    long dateMs = parseHttpDateUtcMs(trimmed);
                    if (dateMs >= 0L) {
                        long deltaMs = dateMs > nowMs ? (dateMs - nowMs) : 0L;
                        if (deltaMs > MAX_RETRY_AFTER_MS) {
                            return Long.MAX_VALUE;
                        }
                        maxValidMs = Math.max(maxValidMs, deltaMs);
                    }
                }
            }
        }
        return maxValidMs;
    }

    private void advanceCdnEndpoint(Uri failedEndpoint) {
        period.cdnSelector.maybeAdvance(failedEndpoint.toString());
        String nextCdn = period.cdnSelector.getCurrentUrl();
        if (nextCdn != null) {
            activeEndpoint = SabrStreamInfo.validateEndpoint(nextCdn);
        }
    }

    private static SabrException classifyError(MediaLoad load, IOException error) {
        if (load.timedOutReason != null) {
            return new SabrException(load.timedOutReason);
        }
        if (error instanceof SabrException) {
            return (SabrException) error;
        }
        return new SabrException("io_or_container_" + error.getClass().getSimpleName());
    }

    private static boolean isRetryableTransient(SabrException sabr, boolean rolledBackPartialSamples) {
        if (sabr.httpStatus == 403 || sabr.httpStatus == 401 || sabr.httpStatus == 404 || sabr.httpStatus == 410) {
            return false;
        }
        if (sabr.httpStatus >= 500 && sabr.httpStatus <= 599) {
            return true;
        }
        if ("connect_timeout".equals(sabr.reason)
                || "read_timeout".equals(sabr.reason)
                || "response_timeout".equals(sabr.reason)) {
            return true;
        }
        if (rolledBackPartialSamples && "extractor_ended_early".equals(sabr.reason)) {
            return true;
        }
        return sabr.reason != null && sabr.reason.startsWith("io_or_container_IOException");
    }

    static final class MediaLoad implements Loader.Loadable {
        static final int PHASE_IDLE = 0;
        static final int PHASE_OPENING = 1;
        static final int PHASE_READING = 2;
        static final int PHASE_DONE = 3;

        static final int TRANSPORT_PENDING_OPEN = 0;
        static final int TRANSPORT_OPENING = 1;
        static final int TRANSPORT_OPEN = 2;
        static final int TRANSPORT_CLOSING = 3;
        static final int TRANSPORT_CLOSED = 4;

        final VoxMedia3SabrSampleStream owner;
        final long generation;
        final long taskId = LoadEventInfo.getNewId();
        final long startUs;
        final Uri endpoint;
        final SabrStreamInfo.Track track;
        final SabrProtocol.State before;
        final DataSpec request;
        final DataSpec safeEventSpec;
        final ChunkExtractor extractor;
        final int writeIndexBeforeLoad;
        final Clock clock;
        final long connectTimeoutMs;
        final long readTimeoutMs;
        final long cumulativeDeadlineMs;
        final Object lifecycleLock = new Object();
        final AtomicBoolean closeDispatched = new AtomicBoolean(false);
        final AtomicBoolean workerAlive = new AtomicBoolean(false);
        final CountDownLatch closeLatch = new CountDownLatch(1);

        @Nullable SabrProtocol.ResponseInput response;
        boolean idle;
        volatile boolean canceled;
        volatile boolean wroteToTrackOutput;
        volatile int phase;
        volatile int transportState = TRANSPORT_PENDING_OPEN;
        volatile long cancelGeneration;
        volatile long phaseDeadlineMs;
        @Nullable volatile String timedOutReason;
        @Nullable volatile DataSource activeTransport;
        @Nullable volatile Throwable closeException;
        volatile boolean closeTimedOut;
        volatile boolean closeCompleted;
        boolean livenessCheckScheduled;

        MediaLoad(
                VoxMedia3SabrSampleStream owner,
                long generation,
                long requestNumber,
                float speed,
                Uri endpoint,
                int writeIndexBeforeLoad,
                long startClockMs,
                long cumulativeDeadlineMs) {
            this.owner = owner;
            this.generation = generation;
            this.startUs = owner.nextLoadUs;
            this.endpoint = endpoint;
            this.track = owner.track;
            this.before = owner.state.copy();
            this.extractor = owner.extractor;
            this.writeIndexBeforeLoad = writeIndexBeforeLoad;
            this.clock = owner.period.clock;
            this.connectTimeoutMs = owner.period.info.connectTimeoutMs;
            this.readTimeoutMs = owner.period.info.readTimeoutMs;
            this.cumulativeDeadlineMs = cumulativeDeadlineMs;
            this.phase = PHASE_OPENING;
            this.phaseDeadlineMs = Math.min(cumulativeDeadlineMs, startClockMs + connectTimeoutMs);

            byte[] payload = SabrProtocol.request(
                    owner.period.info,
                    track,
                    track.type == C.TRACK_TYPE_VIDEO ? owner.period.selectedAudioTrack() : null,
                    before,
                    owner.period.playbackPositionUs,
                    owner.period.bandwidth.getBitrateEstimate(),
                    speed);
            this.request = new DataSpec.Builder()
                    .setUri(VoxMedia3SabrMediaSource.numberedUri(endpoint, requestNumber))
                    .setHttpMethod(DataSpec.HTTP_METHOD_POST)
                    .setHttpBody(payload)
                    .setHttpRequestHeaders(SABR_REQUEST_HEADERS)
                    .build();
            String schemePath = owner.period.info.isLive ? "sabr://live/" : "sabr://vod/";
            this.safeEventSpec = new DataSpec.Builder()
                    .setUri(schemePath + owner.period.info.videoId + "/" + track.format.id)
                    .build();
        }

        boolean wrotePartialSamples(int currentWriteIndex) {
            return wroteToTrackOutput || currentWriteIndex > writeIndexBeforeLoad;
        }

        void cancelByTimeout(String reason) {
            synchronized (lifecycleLock) {
                if (phase == PHASE_DONE || timedOutReason != null) {
                    return;
                }
                timedOutReason = reason;
                canceled = true;
                cancelGeneration++;
                if (transportState == TRANSPORT_PENDING_OPEN) {
                    transportState = TRANSPORT_CLOSED;
                    closeCompleted = true;
                    closeLatch.countDown();
                } else if (transportState == TRANSPORT_OPENING || transportState == TRANSPORT_OPEN) {
                    transportState = TRANSPORT_CLOSING;
                }
            }
            dispatchCloseAsync();
            schedulePostCancelLivenessCheck();
        }

        @Override
        public void cancelLoad() {
            synchronized (lifecycleLock) {
                canceled = true;
                cancelGeneration++;
                if (transportState == TRANSPORT_PENDING_OPEN) {
                    transportState = TRANSPORT_CLOSED;
                    closeCompleted = true;
                    closeLatch.countDown();
                } else if (transportState == TRANSPORT_OPENING || transportState == TRANSPORT_OPEN) {
                    transportState = TRANSPORT_CLOSING;
                }
            }
            dispatchCloseAsync();
        }

        private void schedulePostCancelLivenessCheck() {
            synchronized (lifecycleLock) {
                if (livenessCheckScheduled) {
                    return;
                }
                livenessCheckScheduled = true;
            }
            owner.period.clockHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    onPostCancelLivenessCheck();
                }
            }, CLOSE_WAIT_TIMEOUT_MS);
        }

        private void onPostCancelLivenessCheck() {
            if (owner.released || owner.period.fatal != null || generation != owner.generation) {
                return;
            }
            if (!closeCompleted) {
                closeTimedOut = true;
                owner.lastCloseTimedOut = true;
                owner.period.fail(new SabrException("transport_close_blocked"), owner, event(0L, 0L));
                return;
            }
            if (workerAlive.get()) {
                owner.period.fail(new SabrException("non_cooperative_worker_alive"), owner, event(0L, 0L));
            }
        }

        private void dispatchCloseAsync() {
            if (!closeDispatched.compareAndSet(false, true)) {
                return;
            }
            final DataSource source;
            synchronized (lifecycleLock) {
                source = activeTransport;
                if (source == null) {
                    transportState = TRANSPORT_CLOSED;
                    closeCompleted = true;
                    closeLatch.countDown();
                    return;
                }
                if (transportState != TRANSPORT_CLOSED) {
                    transportState = TRANSPORT_CLOSING;
                }
            }
            try {
                owner.closerExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            source.close();
                        } catch (Throwable t) {
                            closeException = t;
                            owner.lastCloseException = t;
                        } finally {
                            synchronized (lifecycleLock) {
                                transportState = TRANSPORT_CLOSED;
                                activeTransport = null;
                            }
                            closeCompleted = true;
                            closeLatch.countDown();
                        }
                    }
                });
            } catch (RejectedExecutionException rejected) {
                closeException = rejected;
                owner.lastCloseException = rejected;
                synchronized (lifecycleLock) {
                    transportState = TRANSPORT_CLOSED;
                    activeTransport = null;
                }
                closeCompleted = true;
                closeLatch.countDown();
            }
        }

        @Override
        public void load() throws IOException {
            workerAlive.set(true);
            owner.aliveWorkers.add(this);
            try {
                final long entryCancelGen;
                synchronized (lifecycleLock) {
                    if (timedOutReason != null) {
                        transportState = TRANSPORT_CLOSED;
                        closeCompleted = true;
                        closeLatch.countDown();
                        throw new SabrException(timedOutReason);
                    }
                    if (canceled || transportState != TRANSPORT_PENDING_OPEN) {
                        transportState = TRANSPORT_CLOSED;
                        closeCompleted = true;
                        closeLatch.countDown();
                        return;
                    }
                    entryCancelGen = cancelGeneration;
                }

                final DataSource source = owner.period.transport.createDataSource();
                synchronized (lifecycleLock) {
                    if (timedOutReason != null) {
                        transportState = TRANSPORT_CLOSED;
                        closeCompleted = true;
                        closeLatch.countDown();
                        throw new SabrException(timedOutReason);
                    }
                    if (canceled || cancelGeneration != entryCancelGen || transportState != TRANSPORT_PENDING_OPEN) {
                        transportState = TRANSPORT_CLOSED;
                        closeCompleted = true;
                        closeLatch.countDown();
                        return;
                    }
                    long openNowMs = clock.elapsedRealtime();
                    if (timedOutReason != null) {
                        transportState = TRANSPORT_CLOSED;
                        closeCompleted = true;
                        closeLatch.countDown();
                        throw new SabrException(timedOutReason);
                    }
                    if (canceled || cancelGeneration != entryCancelGen || transportState != TRANSPORT_PENDING_OPEN) {
                        transportState = TRANSPORT_CLOSED;
                        closeCompleted = true;
                        closeLatch.countDown();
                        return;
                    }
                    if (openNowMs >= cumulativeDeadlineMs) {
                        timedOutReason = "cumulative_timeout";
                        transportState = TRANSPORT_CLOSED;
                        closeCompleted = true;
                        closeLatch.countDown();
                        throw new SabrException("cumulative_timeout");
                    }
                    activeTransport = source;
                    transportState = TRANSPORT_OPENING;
                    phase = PHASE_OPENING;
                    phaseDeadlineMs = Math.min(cumulativeDeadlineMs, openNowMs + connectTimeoutMs);
                }

                source.open(request);

                synchronized (lifecycleLock) {
                    if (timedOutReason != null) {
                        if (transportState != TRANSPORT_CLOSED) {
                            transportState = TRANSPORT_CLOSING;
                        }
                        throw new SabrException(timedOutReason);
                    }
                    if (canceled || cancelGeneration != entryCancelGen || transportState != TRANSPORT_OPENING) {
                        if (transportState != TRANSPORT_CLOSED) {
                            transportState = TRANSPORT_CLOSING;
                        }
                        throw new SabrException("canceled");
                    }
                    long readStartMs = clock.elapsedRealtime();
                    if (timedOutReason != null) {
                        if (transportState != TRANSPORT_CLOSED) {
                            transportState = TRANSPORT_CLOSING;
                        }
                        throw new SabrException(timedOutReason);
                    }
                    if (canceled || cancelGeneration != entryCancelGen || transportState != TRANSPORT_OPENING) {
                        if (transportState != TRANSPORT_CLOSED) {
                            transportState = TRANSPORT_CLOSING;
                        }
                        throw new SabrException("canceled");
                    }
                    if (readStartMs >= cumulativeDeadlineMs) {
                        timedOutReason = "cumulative_timeout";
                        transportState = TRANSPORT_CLOSING;
                        throw new SabrException("cumulative_timeout");
                    }
                    if (readStartMs >= phaseDeadlineMs) {
                        timedOutReason = "connect_timeout";
                        transportState = TRANSPORT_CLOSING;
                        throw new SabrException("connect_timeout");
                    }
                    transportState = TRANSPORT_OPEN;
                    phase = PHASE_READING;
                    phaseDeadlineMs = Math.min(cumulativeDeadlineMs, readStartMs + readTimeoutMs);
                }

                InputStream input = new InputStream() {
                    final byte[] one = new byte[1];

                    @Override
                    public int read() throws IOException {
                        int count = read(one, 0, 1);
                        return count == -1 ? -1 : one[0] & 255;
                    }

                    @Override
                    public int read(byte[] data, int offset, int length) throws IOException {
                        synchronized (lifecycleLock) {
                            if (timedOutReason != null) {
                                throw new SabrException(timedOutReason);
                            }
                            if (canceled || cancelGeneration != entryCancelGen || transportState != TRANSPORT_OPEN) {
                                throw new SabrException("canceled");
                            }
                            long nowMs = clock.elapsedRealtime();
                            if (timedOutReason != null) {
                                throw new SabrException(timedOutReason);
                            }
                            if (canceled || cancelGeneration != entryCancelGen || transportState != TRANSPORT_OPEN) {
                                throw new SabrException("canceled");
                            }
                            if (nowMs >= cumulativeDeadlineMs) {
                                timedOutReason = "cumulative_timeout";
                                throw new SabrException("cumulative_timeout");
                            }
                            if (nowMs >= phaseDeadlineMs) {
                                timedOutReason = "read_timeout";
                                throw new SabrException("read_timeout");
                            }
                        }
                        int n = source.read(data, offset, length);
                        if (timedOutReason != null) {
                            throw new SabrException(timedOutReason);
                        }
                        return n;
                    }
                };
                response = new SabrProtocol.ResponseInput(input, owner.period.info, track, before);
                DefaultExtractorInput container = new DefaultExtractorInput(response::read, 0L, C.LENGTH_UNSET);
                final TrackOutput trackedOutput = new TrackingTrackOutput(owner.queue, this);
                extractor.init(new ChunkExtractor.TrackOutputProvider() {
                    @Override
                    public TrackOutput track(int id, int typeId) {
                        return typeId == track.type ? trackedOutput : new DummyTrackOutput();
                    }
                }, startUs, owner.period.info.durationUs);
                while (!canceled && extractor.read(container)) {
                }
                if (timedOutReason != null) {
                    throw new SabrException(timedOutReason);
                }
                if (canceled) {
                    return;
                }
                if (response.read() != -1 || !response.cleanEof) {
                    throw new SabrException("extractor_ended_early");
                }
                boolean newInit = !before.declared && response.result.declared
                        || !before.initialized && response.result.initialized;
                idle = response.completedSegments == 0 && !newInit
                        && response.result.pendingServerSeekUs == C.TIME_UNSET;
                if (response.completedSegments > 0 && response.result.endUs <= before.endUs) {
                    throw new SabrException("repeated_media");
                }
            } catch (HttpDataSource.InvalidResponseCodeException failure) {
                if (timedOutReason != null) {
                    throw new SabrException(timedOutReason);
                }
                throw new SabrException(
                        "http_error",
                        failure.responseCode,
                        parseRetryAfterMs(failure.headerFields, owner.period.clock.currentTimeMillis()));
            } catch (HttpDataSource.HttpDataSourceException failure) {
                if (timedOutReason != null) {
                    throw new SabrException(timedOutReason);
                }
                if (failure.getCause() instanceof SabrException) {
                    throw (SabrException) failure.getCause();
                }
                if (failure.getCause() instanceof SocketTimeoutException) {
                    String reason = phase == PHASE_OPENING ? "connect_timeout" : "read_timeout";
                    throw new SabrException(reason);
                }
                throw new SabrException("io_or_container_" + failure.getClass().getSimpleName());
            } catch (SocketTimeoutException timeoutFailure) {
                if (timedOutReason != null) {
                    throw new SabrException(timedOutReason);
                }
                String reason = phase == PHASE_OPENING ? "connect_timeout" : "read_timeout";
                throw new SabrException(reason);
            } catch (SabrException failure) {
                if (timedOutReason != null) {
                    throw new SabrException(timedOutReason);
                }
                throw failure;
            } catch (IOException | RuntimeException failure) {
                if (timedOutReason != null) {
                    throw new SabrException(timedOutReason);
                }
                throw new SabrException("io_or_container_" + failure.getClass().getSimpleName());
            } finally {
                synchronized (lifecycleLock) {
                    phase = PHASE_DONE;
                    if (transportState != TRANSPORT_CLOSED && activeTransport != null) {
                        transportState = TRANSPORT_CLOSING;
                    }
                }
                if (activeTransport != null || closeDispatched.get()) {
                    dispatchCloseAsync();
                    try {
                        if (!closeLatch.await(CLOSE_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                            closeTimedOut = true;
                            owner.lastCloseTimedOut = true;
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                } else {
                    synchronized (lifecycleLock) {
                        transportState = TRANSPORT_CLOSED;
                    }
                    closeCompleted = true;
                    closeLatch.countDown();
                }
                workerAlive.set(false);
                owner.aliveWorkers.remove(this);
            }
        }

        LoadEventInfo event(long elapsedMs, long durationMs) {
            return new LoadEventInfo(
                    taskId,
                    safeEventSpec,
                    safeEventSpec.uri,
                    Collections.emptyMap(),
                    elapsedMs,
                    durationMs,
                    response == null ? 0L : response.wireBytes);
        }
    }

    private static final class TrackingTrackOutput implements TrackOutput {
        private final TrackOutput delegate;
        private final MediaLoad load;

        TrackingTrackOutput(TrackOutput delegate, MediaLoad load) {
            this.delegate = delegate;
            this.load = load;
        }

        @Override
        public void format(Format format) {
            delegate.format(format);
        }

        @Override
        public int sampleData(DataReader input, int length, boolean allowEndOfInput, int sampleDataPart)
                throws IOException {
            int bytes = delegate.sampleData(input, length, allowEndOfInput, sampleDataPart);
            if (bytes > 0) {
                load.wroteToTrackOutput = true;
            }
            return bytes;
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            if (length > 0) {
                load.wroteToTrackOutput = true;
            }
            delegate.sampleData(data, length, sampleDataPart);
        }

        @Override
        public void sampleMetadata(
                long timeUs,
                int flags,
                int size,
                int offset,
                @Nullable CryptoData cryptoData) {
            load.wroteToTrackOutput = true;
            delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData);
        }
    }
}
