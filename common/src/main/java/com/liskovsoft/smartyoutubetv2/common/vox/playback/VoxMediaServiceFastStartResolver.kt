package com.liskovsoft.smartyoutubetv2.common.vox.playback

import android.content.Context
import com.liskovsoft.mediaserviceinterfaces.MediaItemService
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData
import com.liskovsoft.smartyoutubetv2.common.utils.Utils
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager
import io.reactivex.Observable
import io.reactivex.disposables.Disposable
import io.reactivex.subjects.SingleSubject
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded single-flight FastStart resolver for MediaItemFormatInfo prefetching.
 *
 * Default OFF (NoOp) to preserve exact Legacy startup parity unless explicitly enabled.
 */
class VoxMediaServiceFastStartResolver(
    private val clockMs: () -> Long = {
        try {
            val elapsed = android.os.SystemClock.elapsedRealtime()
            if (elapsed > 0L) elapsed else System.nanoTime() / 1_000_000L
        } catch (_: Throwable) {
            System.nanoTime() / 1_000_000L
        }
    },
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val ttlMs: Long = DEFAULT_TTL_MS
) {
    data class ScopeKey(
        val videoId: String,
        val childModeEnabled: Boolean = false,
        val transportPreference: Int = 0,
        val accountKey: String = DEFAULT_ACCOUNT_KEY
    )

    enum class CancelReason {
        SPECULATION_REPLACED,
        POLICY_INVALIDATED
    }

    class PolicyInvalidationException(message: String) : CancellationException(message)

    data class PrefetchEntry(
        val epoch: Long,
        val scope: ScopeKey,
        val dispatchSeq: Long,
        val createdAtMs: Long,
        @Volatile var formatInfo: MediaItemFormatInfo? = null,
        @Volatile var error: Throwable? = null,
        @Volatile var completed: Boolean = false,
        @Volatile var cancelled: Boolean = false,
        val subject: SingleSubject<MediaItemFormatInfo> = SingleSubject.create(),
        @Volatile var disposable: Disposable? = null
    )

    data class Stats(
        val hits: Long,
        val inFlightJoins: Long,
        val misses: Long,
        val dedupSkips: Long,
        val staleDrops: Long,
        val cancels: Long,
        val offNoOps: Long
    )

    @Volatile
    var isEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val lock = Any()
    private val epochCounter = AtomicLong(0L)
    private val dispatchSeqCounter = AtomicLong(0L)
    private val debounceSeq = AtomicLong(0L)

    @Volatile
    private var activeEntry: PrefetchEntry? = null
    @Volatile
    private var pendingDebounceRunnable: Runnable? = null

    @JvmField
    @Volatile
    var formatInfoFactoryForTest: ((String) -> Observable<MediaItemFormatInfo>)? = null

    private var hits: Long = 0L
    private var inFlightJoins: Long = 0L
    private var misses: Long = 0L
    private var dedupSkips: Long = 0L
    private var staleDrops: Long = 0L
    private var cancels: Long = 0L
    private var offNoOps: Long = 0L

    fun resolveScope(context: Context?, videoId: String): ScopeKey? {
        if (context == null || videoId.isBlank()) {
            return null
        }
        return try {
            val childMode = GeneralData.instance(context).isChildModeEnabled
            val transportPref = PlayerTweaksData.instance(context).videoTransportPreference
            val acc = YouTubeServiceManager.instance().signInService.selectedAccount
            val accountKey = acc?.name?.takeIf { it.isNotBlank() } ?: DEFAULT_ACCOUNT_KEY
            ScopeKey(
                videoId = videoId,
                childModeEnabled = childMode,
                transportPreference = transportPref,
                accountKey = accountKey
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun prefetchOnFocusDebounced(
        context: Context?,
        videoId: String?,
        debounceMs: Long = DEFAULT_FOCUS_DEBOUNCE_MS
    ) {
        if (!isEnabled || videoId.isNullOrBlank() || context == null) {
            cancelPendingDebounce()
            synchronized(lock) { offNoOps++ }
            return
        }
        cancelPendingDebounce()
        val token = debounceSeq.incrementAndGet()
        val runnable = Runnable {
            if (debounceSeq.get() != token) {
                return@Runnable
            }
            pendingDebounceRunnable = null
            if (isEnabled) {
                prefetchIfEnabled(resolveScope(context, videoId))
            }
        }
        pendingDebounceRunnable = runnable
        Utils.postDelayed(runnable, debounceMs.coerceAtLeast(0L))
    }

    fun cancelPendingDebounce() {
        debounceSeq.incrementAndGet()
        val pending = pendingDebounceRunnable ?: return
        pendingDebounceRunnable = null
        try {
            Utils.removeCallbacks(pending)
        } catch (_: Throwable) {
        }
    }

    fun prefetchIfEnabled(videoId: String?, sourceFactory: () -> Observable<MediaItemFormatInfo>) {
        if (videoId.isNullOrBlank()) {
            synchronized(lock) { offNoOps++ }
            return
        }
        prefetchIfEnabled(ScopeKey(videoId = videoId), sourceFactory)
    }

    fun prefetchIfEnabled(scope: ScopeKey, sourceFactory: () -> Observable<MediaItemFormatInfo>) {
        if (!isEnabled || scope.videoId.isBlank()) {
            synchronized(lock) { offNoOps++ }
            return
        }

        val now = clockMs()
        val entry: PrefetchEntry
        val toCancel: PrefetchEntry?
        synchronized(lock) {
            if (!isEnabled) {
                offNoOps++
                return
            }
            val current = activeEntry
            val age = if (current != null) now - current.createdAtMs else -1L
            if (current != null &&
                !current.cancelled &&
                current.scope == scope &&
                age in 0L..ttlMs &&
                (!current.completed || current.formatInfo != null)
            ) {
                dedupSkips++
                return
            }

            toCancel = prepareCancelLocked(current)
            val epoch = epochCounter.incrementAndGet()
            val seq = dispatchSeqCounter.incrementAndGet()
            entry = PrefetchEntry(
                epoch = epoch,
                scope = scope,
                dispatchSeq = seq,
                createdAtMs = now
            )
            // Publish activeEntry BEFORE subscribe() to eliminate immediate-OK synchronous emission race.
            activeEntry = entry
        }

        finishCancelOutsideLock(toCancel, CancelReason.SPECULATION_REPLACED)

        val obs = try {
            sourceFactory()
        } catch (t: Throwable) {
            onPrefetchError(entry, t)
            return
        }

        val d = obs
            .take(1)
            .singleOrError()
            .timeout(timeoutMs, TimeUnit.MILLISECONDS)
            .subscribe(
                { info -> onPrefetchSuccess(entry, info) },
                { err -> onPrefetchError(entry, err) }
            )

        var disposeNow = false
        synchronized(lock) {
            if (entry.cancelled || entry.completed || !isEnabled || activeEntry !== entry) {
                disposeNow = true
            } else {
                entry.disposable = d
            }
        }
        if (disposeNow && !d.isDisposed) {
            d.dispose()
        }
    }

    fun prefetchIfEnabled(videoId: String?) {
        if (!isEnabled || videoId.isNullOrBlank()) {
            synchronized(lock) { offNoOps++ }
            return
        }
        prefetchIfEnabled(ScopeKey(videoId = videoId))
    }

    fun prefetchIfEnabled(scope: ScopeKey?) {
        if (!isEnabled || scope == null || scope.videoId.isBlank()) {
            synchronized(lock) { offNoOps++ }
            return
        }
        cancelPendingDebounce()
        prefetchIfEnabled(scope) {
            val testFactory = formatInfoFactoryForTest
            if (testFactory != null) {
                testFactory.invoke(scope.videoId)
            } else {
                val service = YouTubeServiceManager.instance()
                val itemService: MediaItemService = service.mediaItemService
                itemService.getFormatInfoObserve(scope.videoId)
            }
        }
    }

    fun resolveFormatInfoObserve(
        videoId: String?,
        fallbackFactory: () -> Observable<MediaItemFormatInfo>
    ): Observable<MediaItemFormatInfo> {
        if (videoId.isNullOrBlank()) {
            synchronized(lock) { offNoOps++ }
            return fallbackFactory()
        }
        return resolveFormatInfoObserve(ScopeKey(videoId = videoId), fallbackFactory)
    }

    fun resolveFormatInfoObserve(
        scope: ScopeKey?,
        fallbackFactory: () -> Observable<MediaItemFormatInfo>
    ): Observable<MediaItemFormatInfo> {
        val effectiveFallback: () -> Observable<MediaItemFormatInfo> = {
            val testFactory = formatInfoFactoryForTest
            if (testFactory != null && scope != null) testFactory.invoke(scope.videoId) else fallbackFactory()
        }
        cancelPendingDebounce()
        if (!isEnabled || scope == null || scope.videoId.isBlank()) {
            synchronized(lock) { offNoOps++ }
            return effectiveFallback()
        }

        val now = clockMs()
        var isOff = false
        var toCancel: PrefetchEntry? = null
        var joinedEntry: PrefetchEntry? = null
        var hitInfo: MediaItemFormatInfo? = null

        synchronized(lock) {
            if (!isEnabled) {
                offNoOps++
                isOff = true
            } else {
                val current = activeEntry
                val age = if (current != null) now - current.createdAtMs else -1L
                if (current != null &&
                    !current.cancelled &&
                    current.scope == scope &&
                    age in 0L..ttlMs
                ) {
                    val cached = current.formatInfo
                    if (current.completed && cached != null && isValidFormatResult(scope.videoId, cached)) {
                        activeEntry = null
                        hits++
                        hitInfo = cached
                    } else if (!current.completed) {
                        inFlightJoins++
                        joinedEntry = current
                    } else {
                        toCancel = prepareCancelLocked(current)
                        activeEntry = null
                        misses++
                    }
                } else {
                    toCancel = prepareCancelLocked(current)
                    activeEntry = null
                    misses++
                }
            }
        }

        if (isOff) {
            return effectiveFallback()
        }

        finishCancelOutsideLock(toCancel, CancelReason.SPECULATION_REPLACED)

        hitInfo?.let {
            if (isEnabled) {
                return Observable.just(it)
            }
            return effectiveFallback()
        }

        val entry = joinedEntry
        if (entry != null) {
            return entry.subject
                .timeout(timeoutMs, TimeUnit.MILLISECONDS)
                .toObservable()
                .flatMap { info ->
                    if (isEnabled && !entry.cancelled && entry.epoch == epochCounter.get() && isValidFormatResult(scope.videoId, info)) {
                        Observable.just(info)
                    } else if (!isEnabled || entry.epoch != epochCounter.get()) {
                        Observable.error(PolicyInvalidationException("FastStart policy invalidated"))
                    } else {
                        effectiveFallback()
                    }
                }
                .onErrorResumeNext { err: Throwable ->
                    if (err is PolicyInvalidationException) {
                        effectiveFallback()
                    } else {
                        effectiveFallback()
                    }
                }
        }

        return effectiveFallback()
    }

    fun invalidate() {
        cancelPendingDebounce()
        val toCancel: PrefetchEntry?
        synchronized(lock) {
            epochCounter.incrementAndGet()
            toCancel = prepareCancelLocked(activeEntry)
            activeEntry = null
        }
        finishCancelOutsideLock(toCancel, CancelReason.POLICY_INVALIDATED)
    }

    fun getStats(): Stats = synchronized(lock) {
        Stats(
            hits = hits,
            inFlightJoins = inFlightJoins,
            misses = misses,
            dedupSkips = dedupSkips,
            staleDrops = staleDrops,
            cancels = cancels,
            offNoOps = offNoOps
        )
    }

    fun resetForTesting() {
        invalidate()
        synchronized(lock) {
            hits = 0L
            inFlightJoins = 0L
            misses = 0L
            dedupSkips = 0L
            staleDrops = 0L
            cancels = 0L
            offNoOps = 0L
            isEnabled = false
        }
    }

    private fun isValidFormatResult(expectedVideoId: String, info: MediaItemFormatInfo): Boolean {
        val actualId = try {
            info.videoId
        } catch (_: Throwable) {
            return false
        }
        return !actualId.isNullOrBlank() && actualId == expectedVideoId
    }

    private fun onPrefetchSuccess(entry: PrefetchEntry, info: MediaItemFormatInfo) {
        val validResult = isValidFormatResult(entry.scope.videoId, info)
        var shouldEmitSuccess = false
        var shouldEmitInvalidError = false
        synchronized(lock) {
            if (!isEnabled ||
                entry.cancelled ||
                entry.completed ||
                activeEntry !== entry ||
                entry.epoch != epochCounter.get() ||
                entry.dispatchSeq != dispatchSeqCounter.get()
            ) {
                staleDrops++
                return
            }
            if (!validResult) {
                staleDrops++
                entry.cancelled = true
                entry.completed = true
                activeEntry = null
                shouldEmitInvalidError = true
            } else {
                entry.formatInfo = info
                entry.completed = true
                shouldEmitSuccess = true
            }
        }
        if (shouldEmitInvalidError && !entry.subject.hasValue() && !entry.subject.hasThrowable()) {
            entry.subject.onError(IllegalStateException("Mismatched formatInfo videoId"))
            return
        }
        if (shouldEmitSuccess && !entry.subject.hasValue() && !entry.subject.hasThrowable()) {
            entry.subject.onSuccess(info)
        }
    }

    private fun onPrefetchError(entry: PrefetchEntry, err: Throwable) {
        var shouldEmitError = false
        synchronized(lock) {
            if (entry.cancelled ||
                entry.completed ||
                activeEntry !== entry ||
                entry.epoch != epochCounter.get() ||
                entry.dispatchSeq != dispatchSeqCounter.get()
            ) {
                staleDrops++
                return
            }
            entry.error = err
            entry.completed = true
            shouldEmitError = true
        }
        if (shouldEmitError && !entry.subject.hasValue() && !entry.subject.hasThrowable()) {
            entry.subject.onError(err)
        }
    }

    private fun prepareCancelLocked(entry: PrefetchEntry?): PrefetchEntry? {
        if (entry == null) return null
        if (!entry.cancelled && !entry.completed) {
            cancels++
        }
        entry.cancelled = true
        return entry
    }

    private fun finishCancelOutsideLock(entry: PrefetchEntry?, reason: CancelReason) {
        if (entry == null) return
        val d = entry.disposable
        entry.disposable = null
        if (d != null && !d.isDisposed) {
            try {
                d.dispose()
            } catch (_: Throwable) {
            }
        }
        if (!entry.subject.hasValue() && !entry.subject.hasThrowable()) {
            val ex = when (reason) {
                CancelReason.SPECULATION_REPLACED -> CancellationException("Speculation replaced")
                CancelReason.POLICY_INVALIDATED -> PolicyInvalidationException("FastStart policy invalidated")
            }
            entry.subject.onError(ex)
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 2000L
        const val DEFAULT_TTL_MS = 30_000L
        const val DEFAULT_FOCUS_DEBOUNCE_MS = 120L
        const val DEFAULT_ACCOUNT_KEY = "default"

        @Volatile
        private var sInstance: VoxMediaServiceFastStartResolver? = null

        @JvmStatic
        fun instance(): VoxMediaServiceFastStartResolver {
            return sInstance ?: synchronized(this) {
                sInstance ?: VoxMediaServiceFastStartResolver().also { sInstance = it }
            }
        }
    }
}
