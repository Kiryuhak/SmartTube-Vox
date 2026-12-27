package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.source.MediaSource
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates player engine lifecycle, monotonic seek generations, single-active VOT audio ducking,
 * live/DVR window offset tracking, terminal active-playback error teardown, and fail-closed
 * pre-active fallback to the legacy player backend.
 *
 * Host-only isolated seam: experimental flag [media3AdapterSeamEnabled] defaults to OFF (false).
 */
class VoxEngineLifecycleCoordinator @JvmOverloads constructor(
    private var activeAdapter: VoxPlayerEngineAdapter,
    private val legacyFallbackFactory: () -> VoxPlayerEngineAdapter,
    private val votDuckingBridge: VotDuckingBridge? = null,
    initialUsingLegacy: Boolean = false
) {

    companion object {
        /**
         * Experimental default-OFF flag for the future Media3 player engine adapter seam.
         */
        @JvmField
        @Volatile
        var media3AdapterSeamEnabled: Boolean = false
    }

    private val seekGenerationCounter = AtomicLong(0L)

    @Volatile
    private var released: Boolean = false

    @Volatile
    private var terminalError: Boolean = false

    @Volatile
    private var releaseAttempted: Boolean = false

    @Volatile
    private var releaseConfirmed: Boolean = false

    @Volatile
    private var hasEnteredActivePlayback: Boolean = false

    @Volatile
    private var fallbackAttempted: Boolean = initialUsingLegacy

    @Volatile
    private var usingLegacyFallback: Boolean = initialUsingLegacy

    @Volatile
    private var lastCoordinatorError: Throwable? = null

    @Volatile
    var isVotDucked: Boolean = false
        private set

    private var votTranslationActive: Boolean = false
    private var isLive: Boolean = false
    private var liveWindowStartMs: Long = 0L
    private var liveWindowDurationMs: Long = 0L
    private var liveEdgePositionMs: Long = 0L

    val seekGeneration: Long
        get() = seekGenerationCounter.get()

    fun isReleased(): Boolean = released

    fun isReleaseConfirmed(): Boolean = releaseConfirmed

    fun hasReleaseFailed(): Boolean = releaseAttempted && !releaseConfirmed

    fun isTerminalError(): Boolean = terminalError

    fun isUsingLegacyFallback(): Boolean = usingLegacyFallback

    @Synchronized
    fun hasEnteredActivePlayback(): Boolean {
        syncActivePlaybackFlag()
        return hasEnteredActivePlayback
    }

    @Synchronized
    fun prepare(mediaUri: String, startPositionMs: Long = 0L) {
        if (released || terminalError) return
        seekGenerationCounter.incrementAndGet()
        hasEnteredActivePlayback = false
        restoreDuckIfNeeded("prepare")
        activeAdapter.prepare(mediaUri, startPositionMs.coerceAtLeast(0L))
    }

    @Synchronized
    fun prepareMediaSource(mediaUri: String, mediaSource: MediaSource, startPositionMs: Long = 0L) {
        if (released || terminalError) return
        seekGenerationCounter.incrementAndGet()
        hasEnteredActivePlayback = false
        restoreDuckIfNeeded("prepare")
        val media3Adapter = activeAdapter as? VoxMedia3PlayerEngineAdapter
            ?: throw IllegalStateException("prepareMediaSource requires VoxMedia3PlayerEngineAdapter")
        media3Adapter.prepareMediaSource(mediaUri, mediaSource, startPositionMs.coerceAtLeast(0L))
    }

    @Synchronized
    fun setVotTranslationActive(active: Boolean) {
        if (released || terminalError) return
        votTranslationActive = active
        syncActivePlaybackFlag()
        if (!active) {
            restoreDuckIfNeeded("vot_inactive")
        } else if (activeAdapter.getState() == EngineState.PLAYING) {
            requestDuckIfNeeded("vot_active_while_playing")
        }
    }

    @Synchronized
    fun play() {
        if (released || terminalError) return
        activeAdapter.play()
        syncActivePlaybackFlag()
        if (votTranslationActive) {
            requestDuckIfNeeded("play")
        }
    }

    @Synchronized
    fun pause() {
        if (released || terminalError) return
        syncActivePlaybackFlag()
        activeAdapter.pause()
        restoreDuckIfNeeded("pause")
    }

    @Synchronized
    fun seekTo(positionMs: Long): Long {
        if (released || terminalError) return -1L
        syncActivePlaybackFlag()
        val targetMs = clampSeekPositionForWindow(positionMs)
        val gen = seekGenerationCounter.incrementAndGet()
        restoreDuckIfNeeded("seek_start")
        activeAdapter.seekTo(targetMs)
        return gen
    }

    @Synchronized
    fun onSeekCompleted(generation: Long): Boolean {
        if (released || terminalError) return false
        if (generation <= 0L || generation != seekGenerationCounter.get()) {
            return false
        }
        syncActivePlaybackFlag()
        if (votTranslationActive && activeAdapter.getState() == EngineState.PLAYING) {
            requestDuckIfNeeded("seek_completed")
        }
        return true
    }

    @Synchronized
    fun onAdapterPlayingResumed() {
        if (released || terminalError) return
        syncActivePlaybackFlag()
        if (votTranslationActive && activeAdapter.getState() == EngineState.PLAYING) {
            requestDuckIfNeeded("playing_resumed")
        }
    }

    @Synchronized
    @JvmOverloads
    fun tryHandleErrorWithFallback(
        error: Throwable,
        mediaUri: String,
        resumePositionMs: Long = getPositionMs()
    ): Boolean {
        if (released || terminalError) {
            restoreDuckIfNeeded("fallback_terminal_or_released")
            return false
        }
        syncActivePlaybackFlag()
        lastCoordinatorError = sanitizeThrowableIfRaw(error)
        seekGenerationCounter.incrementAndGet()
        restoreDuckIfNeeded("adapter_error")

        // Any error during ACTIVE_PLAYBACK is TERMINAL for the current session:
        // teardown active adapter, mark terminal ERROR, NEVER swap/fallback implicitly mid-session.
        if (hasEnteredActivePlayback) {
            releaseActiveAdapterFailClosed()
            terminalError = true
            released = true
            return false
        }

        // Only a pre-active (PREPARE_FAILURE) error on Media3 may fall back AT MOST ONCE.
        if (usingLegacyFallback || fallbackAttempted || mediaUri.isBlank()) {
            releaseActiveAdapterFailClosed()
            terminalError = true
            released = true
            return false
        }

        fallbackAttempted = true
        if (!releaseActiveAdapterFailClosed()) {
            // Release threw or was not confirmed -> FAIL CLOSED (zero second engine).
            terminalError = true
            released = true
            return false
        }

        val legacyAdapter = try {
            legacyFallbackFactory()
        } catch (t: Throwable) {
            lastCoordinatorError = sanitizeThrowableIfRaw(t)
            terminalError = true
            released = true
            return false
        }

        activeAdapter = legacyAdapter
        usingLegacyFallback = true
        releaseAttempted = false
        releaseConfirmed = false
        hasEnteredActivePlayback = false

        return try {
            legacyAdapter.prepare(mediaUri, resumePositionMs.coerceAtLeast(0L))
            true
        } catch (t: Throwable) {
            lastCoordinatorError = sanitizeThrowableIfRaw(t)
            releaseActiveAdapterFailClosed()
            terminalError = true
            released = true
            false
        }
    }

    @Synchronized
    fun updateLiveWindow(
        isLive: Boolean,
        windowStartMs: Long,
        windowDurationMs: Long,
        liveEdgePositionMs: Long
    ) {
        if (released || terminalError) return
        this.isLive = isLive
        this.liveWindowStartMs = windowStartMs.coerceAtLeast(0L)
        this.liveWindowDurationMs = windowDurationMs.coerceAtLeast(0L)
        this.liveEdgePositionMs = liveEdgePositionMs.coerceAtLeast(this.liveWindowStartMs)
    }

    @Synchronized
    fun getLiveWindowOffsetMs(): Long {
        if (released || terminalError || !isLive) return 0L
        val currentPos = activeAdapter.getPositionMs().coerceAtLeast(0L)
        return (liveEdgePositionMs - currentPos).coerceAtLeast(0L)
    }

    @Synchronized
    fun clampSeekPositionForWindow(requestedPositionMs: Long): Long {
        if (!isLive || liveWindowDurationMs <= 0L) {
            return requestedPositionMs.coerceAtLeast(0L)
        }
        val windowEndMs = liveWindowStartMs + liveWindowDurationMs
        return requestedPositionMs.coerceIn(liveWindowStartMs, windowEndMs)
    }

    @Synchronized
    fun getState(): EngineState {
        if (terminalError) {
            return EngineState.ERROR
        }
        if (released) {
            return if (releaseConfirmed) EngineState.RELEASED else EngineState.ERROR
        }
        val state = activeAdapter.getState()
        if (state == EngineState.PLAYING || state == EngineState.PAUSED) {
            hasEnteredActivePlayback = true
        }
        return state
    }

    @Synchronized
    fun getPositionMs(): Long {
        return if (released || terminalError) 0L else activeAdapter.getPositionMs()
    }

    @Synchronized
    fun getLastError(): Throwable? {
        return lastCoordinatorError ?: activeAdapter.getLastError()
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        votTranslationActive = false
        seekGenerationCounter.incrementAndGet()
        restoreDuckIfNeeded("release")
        if (!releaseAttempted) {
            if (!releaseActiveAdapterFailClosed()) {
                terminalError = true
            }
        }
    }

    private fun syncActivePlaybackFlag() {
        if (released || terminalError) return
        val state = try {
            activeAdapter.getState()
        } catch (_: Throwable) {
            null
        }
        if (state == EngineState.PLAYING || state == EngineState.PAUSED) {
            hasEnteredActivePlayback = true
        } else if (!usingLegacyFallback &&
            (activeAdapter as? VoxMedia3PlayerEngineAdapter)?.hasEnteredActivePlayback() == true
        ) {
            hasEnteredActivePlayback = true
        }
    }

    private fun releaseActiveAdapterFailClosed(): Boolean {
        if (releaseAttempted) {
            return releaseConfirmed
        }
        releaseAttempted = true
        return try {
            activeAdapter.release()
            val confirmed = activeAdapter.isReleaseConfirmed()
            releaseConfirmed = confirmed
            confirmed
        } catch (t: Throwable) {
            releaseConfirmed = false
            lastCoordinatorError = sanitizeThrowableIfRaw(t)
            false
        }
    }

    private fun sanitizeThrowableIfRaw(t: Throwable): Throwable {
        if (t is VoxSanitizedMedia3Exception) return t
        return VoxSanitizedMedia3Exception(
            errorType = t.javaClass.simpleName.ifBlank { "Throwable" },
            errorCode = PlaybackException.ERROR_CODE_UNSPECIFIED,
            errorCodeName = "ERROR_CODE_COORDINATOR_FAILURE"
        )
    }

    private fun requestDuckIfNeeded(reason: String) {
        if (isVotDucked) return
        isVotDucked = true
        votDuckingBridge?.onDuckRequested(reason)
    }

    private fun restoreDuckIfNeeded(reason: String) {
        if (!isVotDucked) return
        isVotDucked = false
        votDuckingBridge?.onRestoreRequested(reason)
    }
}
