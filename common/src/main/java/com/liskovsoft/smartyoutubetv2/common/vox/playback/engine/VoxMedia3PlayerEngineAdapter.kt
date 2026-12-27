package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Sanitized player error snapshot exposing only error type, numeric code, and constant code name.
 * Raw messages, causes, URLs, query parameters, and tokens are intentionally omitted.
 */
class VoxSanitizedMedia3Exception(
    val errorType: String,
    val errorCode: Int,
    val errorCodeName: String
) : RuntimeException("$errorType(errorCode=$errorCode, errorCodeName=$errorCodeName)")

/**
 * Host-verified Media3 [VoxPlayerEngineAdapter] contract implementation backed by
 * `androidx.media3:1.2.1` ([ExoPlayer], [Player], [Player.Listener], [MediaItem],
 * [PlaybackException], [C]).
 *
 * Guarantees:
 * - Source-scoped listener / origin token binding (stale callbacks from prior sources are ignored).
 * - Owner-thread affinity enforcement aligned with [Player.getApplicationLooper].
 * - Fail-closed [release] that detaches listeners first, tracks [releaseConfirmed], and does NOT
 *   swallow `player.release()` exceptions.
 * - Strict seek serialization + coalescing (`inFlightSeek` + `queuedNextSeek`) with fail-closed
 *   rejection of `C.TIME_UNSET` / negative discontinuity positions.
 * - Provenance limitation: Media3 `Player.Listener.onPositionDiscontinuity(oldPosition, newPosition,
 *   reason)` `PositionInfo` carries no caller seek-generation or request token, so single-in-flight
 *   serialization + coalescing is required to avoid `A -> B -> A` callback attribution ambiguity.
 * - Test doubles verify adapter/coordinator/router state-machine contracts only and do NOT prove
 *   real `Surface`, `AudioTrack`, or `MediaCodec` hardware lifecycle.
 * - Sanitized [getLastError] exposing only type and errorCode/errorCodeName (no raw URLs/tokens).
 * - Strict [EngineState.PLAYING] check (`STATE_READY && playWhenReady && isPlaying`).
 * - Safe negative seek clamping and [C.TIME_UNSET] duration handling.
 * - Single-authority VOT ducking routed exclusively through [VoxEngineLifecycleCoordinator].
 */
class VoxMedia3PlayerEngineAdapter @JvmOverloads constructor(
    private val player: Player,
    initialCoordinator: VoxEngineLifecycleCoordinator? = null
) : VoxPlayerEngineAdapter {

    companion object {
        fun create(
            context: Context,
            coordinator: VoxEngineLifecycleCoordinator? = null
        ): VoxMedia3PlayerEngineAdapter {
            val exoPlayer = ExoPlayer.Builder(context).build()
            return VoxMedia3PlayerEngineAdapter(exoPlayer, coordinator)
        }
    }

    private val ownerLooper: Looper = player.applicationLooper
    private val ownerThread: Thread = ownerLooper.thread

    private val releaseAttempted = AtomicBoolean(false)
    private val originTokenCounter = AtomicLong(0L)

    @Volatile
    private var releaseConfirmed: Boolean = false

    @Volatile
    private var activeOriginToken: Long = 0L

    @Volatile
    private var coordinator: VoxEngineLifecycleCoordinator? = initialCoordinator

    @Volatile
    private var activeListener: SourceScopedListener? = null

    @Volatile
    private var preparing: Boolean = false

    @Volatile
    private var hasEnteredActivePlayback: Boolean = false

    @Volatile
    private var lastPreparedUri: String? = null

    @Volatile
    private var lastError: Throwable? = null

    private data class SeekRequest(
        val generation: Long,
        val originToken: Long,
        val targetPositionMs: Long,
        var superseded: Boolean = false
    )

    @Volatile
    private var inFlightSeek: SeekRequest? = null

    @Volatile
    private var queuedNextSeek: SeekRequest? = null

    @Volatile
    private var lastCompletedSeekPositionMs: Long = C.TIME_UNSET

    @Volatile
    private var lastSeekPositionDeltaMs: Long = 0L

    private inner class SourceScopedListener(
        private val originToken: Long
    ) : Player.Listener {

        private fun isCurrentAndActive(): Boolean {
            return !releaseAttempted.get() && originToken == activeOriginToken
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!isCurrentAndActive()) return
            when (playbackState) {
                Player.STATE_READY -> {
                    preparing = false
                    if (player.playWhenReady && player.isPlaying) {
                        hasEnteredActivePlayback = true
                    }
                }
                Player.STATE_ENDED -> {
                    preparing = false
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!isCurrentAndActive()) return
            if (playWhenReady && player.playbackState == Player.STATE_READY && player.isPlaying) {
                hasEnteredActivePlayback = true
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isCurrentAndActive()) return
            if (isPlaying) {
                preparing = false
                hasEnteredActivePlayback = true
                if (inFlightSeek == null && queuedNextSeek == null) {
                    coordinator?.onAdapterPlayingResumed()
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!isCurrentAndActive()) return
            val sanitized = sanitizePlaybackException(error)
            lastError = sanitized
            preparing = false
            clearSeekState()
            val uri = lastPreparedUri ?: return
            coordinator?.tryHandleErrorWithFallback(sanitized, uri, safeCurrentPositionMs())
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (!isCurrentAndActive()) return
            if (reason != Player.DISCONTINUITY_REASON_SEEK) return

            val activeInFlight = inFlightSeek ?: return
            if (activeInFlight.originToken != originToken || activeInFlight.originToken != activeOriginToken) {
                return
            }

            // Fail closed on C.TIME_UNSET or negative discontinuity positions.
            val newPosMs = newPosition.positionMs
            if (newPosMs == C.TIME_UNSET || newPosMs < 0L) {
                return
            }

            if (activeInFlight.superseded) {
                // Superseded seek settled: consume without notifying coordinator, then promote queuedNextSeek.
                inFlightSeek = null
                val nextSeek = queuedNextSeek
                queuedNextSeek = null
                if (nextSeek != null &&
                    nextSeek.originToken == activeOriginToken &&
                    !releaseAttempted.get()
                ) {
                    inFlightSeek = nextSeek
                    player.seekTo(nextSeek.targetPositionMs)
                }
                return
            }

            lastCompletedSeekPositionMs = newPosMs
            lastSeekPositionDeltaMs = newPosMs - activeInFlight.targetPositionMs
            inFlightSeek = null
            if (activeInFlight.generation > 0L) {
                coordinator?.onSeekCompleted(activeInFlight.generation)
            }
        }
    }

    fun attachCoordinator(coordinator: VoxEngineLifecycleCoordinator?) {
        assertOwnerThread("attachCoordinator")
        this.coordinator = coordinator
    }

    fun hasEnteredActivePlayback(): Boolean {
        assertOwnerThread("hasEnteredActivePlayback")
        return hasEnteredActivePlayback
    }

    override fun isReleaseConfirmed(): Boolean = releaseConfirmed

    override fun prepare(mediaUri: String, startPositionMs: Long) {
        assertOwnerThread("prepare")
        if (releaseAttempted.get()) {
            return
        }
        val newToken = originTokenCounter.incrementAndGet()
        activeOriginToken = newToken
        clearSeekState()
        lastCompletedSeekPositionMs = C.TIME_UNSET
        lastSeekPositionDeltaMs = 0L
        hasEnteredActivePlayback = false

        if (mediaUri.isBlank()) {
            // Stop and clear any active source BEFORE detaching the active listener so
            // old audio cannot keep playing silently with a detached listener.
            preparing = false
            lastPreparedUri = null
            try {
                player.stop()
                player.clearMediaItems()
            } finally {
                detachActiveListener()
            }
            lastError = VoxSanitizedMedia3Exception(
                errorType = "IllegalArgumentException",
                errorCode = PlaybackException.ERROR_CODE_UNSPECIFIED,
                errorCodeName = "ERROR_CODE_INVALID_MEDIA_URI"
            )
            return
        }

        detachActiveListener()
        lastError = null
        lastPreparedUri = mediaUri
        preparing = true

        val listener = SourceScopedListener(newToken)
        activeListener = listener
        player.addListener(listener)

        val clampedStartMs = startPositionMs.coerceAtLeast(0L)
        val mediaItem = MediaItem.Builder()
            .setUri(mediaUri)
            .build()
        player.setMediaItem(mediaItem, clampedStartMs)
        player.prepare()
    }

    @JvmOverloads
    fun prepareMediaSource(mediaUri: String, mediaSource: MediaSource, startPositionMs: Long = 0L) {
        assertOwnerThread("prepareMediaSource")
        if (releaseAttempted.get()) {
            return
        }
        val newToken = originTokenCounter.incrementAndGet()
        activeOriginToken = newToken
        clearSeekState()
        lastCompletedSeekPositionMs = C.TIME_UNSET
        lastSeekPositionDeltaMs = 0L
        hasEnteredActivePlayback = false

        if (mediaUri.isBlank()) {
            preparing = false
            lastPreparedUri = null
            try {
                player.stop()
                player.clearMediaItems()
            } finally {
                detachActiveListener()
            }
            lastError = VoxSanitizedMedia3Exception(
                errorType = "IllegalArgumentException",
                errorCode = PlaybackException.ERROR_CODE_UNSPECIFIED,
                errorCodeName = "ERROR_CODE_INVALID_MEDIA_URI"
            )
            return
        }

        val exo = player as? ExoPlayer
            ?: throw IllegalStateException("prepareMediaSource requires an ExoPlayer instance")

        detachActiveListener()
        lastError = null
        lastPreparedUri = mediaUri
        preparing = true

        val listener = SourceScopedListener(newToken)
        activeListener = listener
        player.addListener(listener)

        val clampedStartMs = startPositionMs.coerceAtLeast(0L)
        exo.setMediaSource(mediaSource, clampedStartMs)
        exo.prepare()
    }

    override fun play() {
        assertOwnerThread("play")
        if (releaseAttempted.get()) {
            return
        }
        player.play()
        if (player.playbackState == Player.STATE_READY && player.isPlaying) {
            hasEnteredActivePlayback = true
        }
    }

    override fun pause() {
        assertOwnerThread("pause")
        if (releaseAttempted.get()) {
            return
        }
        if (player.playbackState == Player.STATE_READY &&
            (player.isPlaying || player.playWhenReady || hasEnteredActivePlayback)
        ) {
            hasEnteredActivePlayback = true
        }
        player.pause()
    }

    override fun seekTo(positionMs: Long) {
        assertOwnerThread("seekTo")
        if (releaseAttempted.get()) {
            return
        }
        val clampedTargetMs = clampSeekTargetMs(positionMs)
        val currentGen = coordinator?.seekGeneration ?: 0L
        val currentOriginToken = activeOriginToken
        if (currentGen <= 0L || currentOriginToken <= 0L) {
            player.seekTo(clampedTargetMs)
            return
        }
        val activeInFlight = inFlightSeek
        if (activeInFlight != null && activeInFlight.originToken == currentOriginToken) {
            activeInFlight.superseded = true
            queuedNextSeek = SeekRequest(
                generation = currentGen,
                originToken = currentOriginToken,
                targetPositionMs = clampedTargetMs
            )
            return
        }
        val request = SeekRequest(
            generation = currentGen,
            originToken = currentOriginToken,
            targetPositionMs = clampedTargetMs
        )
        inFlightSeek = request
        queuedNextSeek = null
        player.seekTo(clampedTargetMs)
    }

    @JvmOverloads
    fun notifySeekCompleted(
        generation: Long,
        expectedOriginToken: Long = activeOriginToken
    ): Boolean {
        assertOwnerThread("notifySeekCompleted")
        if (releaseAttempted.get()) {
            return false
        }
        val activeInFlight = inFlightSeek ?: return false
        if (activeInFlight.superseded || queuedNextSeek != null) {
            return false
        }
        if (expectedOriginToken <= 0L ||
            expectedOriginToken != activeOriginToken ||
            activeInFlight.originToken != activeOriginToken ||
            activeInFlight.generation != generation
        ) {
            return false
        }
        inFlightSeek = null
        return coordinator?.onSeekCompleted(generation) ?: false
    }

    override fun release() {
        assertOwnerThread("release")
        if (releaseConfirmed) {
            return
        }
        val firstAttempt = releaseAttempted.compareAndSet(false, true)
        if (!firstAttempt) {
            // Prior release() failed: stay fail-closed without mutating releaseConfirmed.
            return
        }
        activeOriginToken = originTokenCounter.incrementAndGet()
        preparing = false
        hasEnteredActivePlayback = false
        clearSeekState()
        lastCompletedSeekPositionMs = C.TIME_UNSET
        lastSeekPositionDeltaMs = 0L
        detachActiveListener()
        try {
            player.release()
            releaseConfirmed = true
        } catch (t: Throwable) {
            releaseConfirmed = false
            lastError = sanitizeReleaseThrowable(t)
            throw t
        }
    }

    fun isPlayerActuallyPlaying(): Boolean {
        return player.isPlaying
    }

    override fun getState(): EngineState {
        assertOwnerThread("getState")
        if (releaseConfirmed) {
            return EngineState.RELEASED
        }
        if (releaseAttempted.get()) {
            return EngineState.ERROR
        }
        if (lastError != null || player.playerError != null) {
            return EngineState.ERROR
        }
        return when (player.playbackState) {
            Player.STATE_IDLE -> if (preparing) EngineState.PREPARING else EngineState.IDLE
            Player.STATE_BUFFERING -> EngineState.BUFFERING
            Player.STATE_READY -> when {
                player.playWhenReady && player.isPlaying -> EngineState.PLAYING
                hasEnteredActivePlayback -> EngineState.PAUSED
                else -> EngineState.READY
            }
            Player.STATE_ENDED -> EngineState.ENDED
            else -> EngineState.IDLE
        }
    }

    override fun getPositionMs(): Long {
        assertOwnerThread("getPositionMs")
        if (releaseAttempted.get()) {
            return 0L
        }
        return safeCurrentPositionMs()
    }

    fun getDurationMs(): Long {
        assertOwnerThread("getDurationMs")
        if (releaseAttempted.get()) {
            return C.TIME_UNSET
        }
        val durationMs = player.duration
        return if (durationMs == C.TIME_UNSET || durationMs < 0L) {
            C.TIME_UNSET
        } else {
            durationMs
        }
    }

    override fun getLastError(): Throwable? {
        lastError?.let { return it }
        if (!releaseAttempted.get() && Thread.currentThread() === ownerThread) {
            player.playerError?.let { rawError ->
                val sanitized = sanitizePlaybackException(rawError)
                lastError = sanitized
                return sanitized
            }
        }
        return null
    }

    internal fun getRegisteredListenerForTesting(): Player.Listener? = activeListener

    internal fun getActiveOriginTokenForTesting(): Long = activeOriginToken

    internal fun getPendingSeekGenerationForTesting(): Long =
        queuedNextSeek?.generation ?: inFlightSeek?.generation ?: 0L

    internal fun getPendingSeekOriginTokenForTesting(): Long =
        queuedNextSeek?.originToken ?: inFlightSeek?.originToken ?: 0L

    internal fun getInFlightSeekGenerationForTesting(): Long = inFlightSeek?.generation ?: 0L

    internal fun getQueuedNextSeekGenerationForTesting(): Long = queuedNextSeek?.generation ?: 0L

    internal fun getLastCompletedSeekPositionMsForTesting(): Long = lastCompletedSeekPositionMs

    internal fun getLastSeekPositionDeltaMsForTesting(): Long = lastSeekPositionDeltaMs

    internal fun isPreparingForTesting(): Boolean = preparing

    private fun clearSeekState() {
        inFlightSeek = null
        queuedNextSeek = null
    }

    private fun detachActiveListener() {
        val previous = activeListener
        activeListener = null
        if (previous != null) {
            try {
                player.removeListener(previous)
            } catch (_: Throwable) {
            }
        }
    }

    private fun clampSeekTargetMs(requestedPositionMs: Long): Long {
        val nonNegativeMs = requestedPositionMs.coerceAtLeast(0L)
        val durationMs = player.duration
        if (durationMs == C.TIME_UNSET || durationMs < 0L) {
            return nonNegativeMs
        }
        return nonNegativeMs.coerceAtMost(durationMs)
    }

    private fun safeCurrentPositionMs(): Long {
        val pos = player.currentPosition
        return if (pos == C.TIME_UNSET || pos < 0L) 0L else pos
    }

    private fun sanitizeReleaseThrowable(t: Throwable): VoxSanitizedMedia3Exception {
        return VoxSanitizedMedia3Exception(
            errorType = t.javaClass.simpleName.ifBlank { "Throwable" },
            errorCode = PlaybackException.ERROR_CODE_UNSPECIFIED,
            errorCodeName = "ERROR_CODE_RELEASE_FAILED"
        )
    }

    private fun sanitizePlaybackException(error: PlaybackException): VoxSanitizedMedia3Exception {
        val errorType = if (error is ExoPlaybackException) {
            when (error.type) {
                ExoPlaybackException.TYPE_SOURCE -> "ExoPlaybackException.TYPE_SOURCE"
                ExoPlaybackException.TYPE_RENDERER -> "ExoPlaybackException.TYPE_RENDERER"
                ExoPlaybackException.TYPE_UNEXPECTED -> "ExoPlaybackException.TYPE_UNEXPECTED"
                ExoPlaybackException.TYPE_REMOTE -> "ExoPlaybackException.TYPE_REMOTE"
                else -> "ExoPlaybackException"
            }
        } else {
            "PlaybackException"
        }
        val rawCodeName = error.errorCodeName
        val safeCodeName = if (
            rawCodeName.isNotBlank() &&
            !rawCodeName.contains("://") &&
            !rawCodeName.contains("?") &&
            !rawCodeName.contains("token", ignoreCase = true)
        ) {
            rawCodeName
        } else {
            "ERROR_CODE_${error.errorCode}"
        }
        return VoxSanitizedMedia3Exception(
            errorType = errorType,
            errorCode = error.errorCode,
            errorCodeName = safeCodeName
        )
    }

    fun attachSurface(surface: Surface) {
        assertOwnerThread("attachSurface")
        if (releaseAttempted.get()) {
            throw IllegalStateException("Cannot attach Surface after release")
        }
        player.setVideoSurface(surface)
    }

    fun detachSurface(surface: Surface? = null) {
        assertOwnerThread("detachSurface")
        if (surface == null) {
            player.clearVideoSurface()
        } else {
            player.clearVideoSurface(surface)
        }
    }

    fun attachSurfaceHolder(holder: SurfaceHolder) {
        assertOwnerThread("attachSurfaceHolder")
        if (releaseAttempted.get()) {
            throw IllegalStateException("Cannot attach SurfaceHolder after release")
        }
        player.setVideoSurfaceHolder(holder)
    }

    fun detachSurfaceHolder(holder: SurfaceHolder? = null) {
        assertOwnerThread("detachSurfaceHolder")
        if (holder == null) {
            player.clearVideoSurfaceHolder(null)
        } else {
            player.clearVideoSurfaceHolder(holder)
        }
    }

    fun addAnalyticsListener(listener: AnalyticsListener) {
        assertOwnerThread("addAnalyticsListener")
        if (!releaseAttempted.get()) {
            (player as? ExoPlayer)?.addAnalyticsListener(listener)
        }
    }

    fun removeAnalyticsListener(listener: AnalyticsListener) {
        assertOwnerThread("removeAnalyticsListener")
        (player as? ExoPlayer)?.removeAnalyticsListener(listener)
    }

    private fun assertOwnerThread(operation: String) {
        val currentThread = Thread.currentThread()
        val currentLooper = Looper.myLooper()
        if (currentThread !== ownerThread || (currentLooper != null && currentLooper !== ownerLooper)) {
            throw IllegalStateException(
                "VoxMedia3PlayerEngineAdapter.$operation must run on owner thread '${ownerThread.name}', was '${currentThread.name}'"
            )
        }
    }
}
