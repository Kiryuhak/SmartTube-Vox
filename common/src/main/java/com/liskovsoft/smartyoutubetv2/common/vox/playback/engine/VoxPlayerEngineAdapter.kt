package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

/**
 * Player engine lifecycle states aligned with the R245 Media3 adapter spike contract.
 */
enum class EngineState {
    IDLE,
    PREPARING,
    READY,
    PLAYING,
    PAUSED,
    BUFFERING,
    ENDED,
    ERROR,
    RELEASED
}

/**
 * Host-only player engine adapter contract for future Media3 / legacy ExoPlayer unification.
 */
interface VoxPlayerEngineAdapter {
    fun prepare(mediaUri: String, startPositionMs: Long)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun release()
    fun getState(): EngineState
    fun getPositionMs(): Long
    fun getLastError(): Throwable?
    fun isReleaseConfirmed(): Boolean = getState() == EngineState.RELEASED
}

/**
 * Single-authority VOT audio ducking callback bridge driven by [VoxEngineLifecycleCoordinator].
 */
interface VotDuckingBridge {
    fun onDuckRequested(reason: String)
    fun onRestoreRequested(reason: String)
}
