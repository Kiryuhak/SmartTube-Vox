package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.media.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util

/**
 * Immutable debug-only snapshot of player-side renderer/decoder telemetry.
 * Unsupported or uninitialized metrics use -1 / "NOT_MEASURED" sentinels (never 0 as observed).
 */
data class VoxRendererMetricsSnapshot(
    val generation: Long = 0L,
    val backend: String = NOT_MEASURED_STR,
    val firstFrameRendered: Boolean = false,
    val firstFrameMonoMs: Long = NOT_MEASURED_LONG,
    val videoInputWidth: Int = NOT_MEASURED_INT,
    val videoInputHeight: Int = NOT_MEASURED_INT,
    val videoInputFps: Float = NOT_MEASURED_FLOAT,
    val videoInputMime: String = NOT_MEASURED_STR,
    val rendererVideoWidth: Int = NOT_MEASURED_INT,
    val rendererVideoHeight: Int = NOT_MEASURED_INT,
    val rendererPixelWidthHeightRatio: Float = NOT_MEASURED_FLOAT,
    val videoSizeOrigin: String = NOT_MEASURED_STR,
    val surfaceWidth: Int = NOT_MEASURED_INT,
    val surfaceHeight: Int = NOT_MEASURED_INT,
    val videoDecoderName: String = NOT_MEASURED_STR,
    val audioDecoderName: String = NOT_MEASURED_STR,
    val videoRenderedFrames: Long = NOT_MEASURED_LONG,
    val videoDroppedFrames: Long = NOT_MEASURED_LONG,
    val videoSkippedFrames: Long = NOT_MEASURED_LONG,
    val counterResetDetected: Boolean = false,
    val audioTrackInitialized: Boolean = false,
    val audioSessionId: Int = NOT_MEASURED_INT,
    val audioOutputOrigin: String = NOT_MEASURED_STR,
    val audioOutputSampleRateHz: Int = NOT_MEASURED_INT,
    val audioOutputChannelCount: Int = NOT_MEASURED_INT,
    val audioInputSampleRateHz: Int = NOT_MEASURED_INT,
    val audioInputChannelCount: Int = NOT_MEASURED_INT,
    val audioInputMime: String = NOT_MEASURED_STR
) {
    fun toLogFields(): String {
        val safeMime = videoInputMime.replace(' ', '_')
        val safeAudioMime = audioInputMime.replace(' ', '_')
        val safeVDec = videoDecoderName.replace(' ', '_')
        val safeADec = audioDecoderName.replace(' ', '_')
        return "obsGen=$generation" +
            " obsBackend=$backend" +
            " obsFirstFrame=$firstFrameRendered" +
            " obsFirstFrameMonoMs=$firstFrameMonoMs" +
            " obsInputW=$videoInputWidth" +
            " obsInputH=$videoInputHeight" +
            " obsInputFps=$videoInputFps" +
            " obsInputMime=$safeMime" +
            " obsRendererW=$rendererVideoWidth" +
            " obsRendererH=$rendererVideoHeight" +
            " obsRendererPar=$rendererPixelWidthHeightRatio" +
            " obsVideoSizeOrigin=$videoSizeOrigin" +
            " obsSurfaceW=$surfaceWidth" +
            " obsSurfaceH=$surfaceHeight" +
            " obsVideoDecoder=$safeVDec" +
            " obsAudioDecoder=$safeADec" +
            " obsRenderedFrames=$videoRenderedFrames" +
            " obsDroppedFrames=$videoDroppedFrames" +
            " obsSkippedFrames=$videoSkippedFrames" +
            " obsCounterReset=$counterResetDetected" +
            " obsAudioInit=$audioTrackInitialized" +
            " obsAudioSessionId=$audioSessionId" +
            " obsAudioOutOrigin=$audioOutputOrigin" +
            " obsAudioOutRateHz=$audioOutputSampleRateHz" +
            " obsAudioOutCh=$audioOutputChannelCount" +
            " obsAudioInRateHz=$audioInputSampleRateHz" +
            " obsAudioInCh=$audioInputChannelCount" +
            " obsAudioInMime=$safeAudioMime"
    }

    companion object {
        const val NOT_MEASURED_INT = -1
        const val NOT_MEASURED_LONG = -1L
        const val NOT_MEASURED_FLOAT = -1f
        const val NOT_MEASURED_STR = "NOT_MEASURED"
        const val ORIGIN_RENDERER_VIDEO_SIZE = "RENDERER_VIDEO_SIZE"
        const val ORIGIN_AUDIO_SINK_INITIALIZED = "AUDIO_SINK_INITIALIZED"

        @JvmField
        val NOT_MEASURED = VoxRendererMetricsSnapshot()

        /**
         * Maps Android/Media3 positional output channel mask to channel count only for known
         * linear PCM encodings. Passthrough/compressed/invalid/unknown configs return [NOT_MEASURED_INT].
         */
        @UnstableApi
        @JvmStatic
        fun mapPcmChannelMaskToCount(encoding: Int, channelConfig: Int): Int {
            if (!Util.isEncodingLinearPcm(encoding)) {
                return NOT_MEASURED_INT
            }
            return when (channelConfig) {
                AudioFormat.CHANNEL_OUT_MONO -> 1
                AudioFormat.CHANNEL_OUT_STEREO -> 2
                AudioFormat.CHANNEL_OUT_QUAD,
                AudioFormat.CHANNEL_OUT_SURROUND -> 4
                AudioFormat.CHANNEL_OUT_5POINT1 -> 6
                AudioFormat.CHANNEL_OUT_7POINT1_SURROUND -> 8
                else -> NOT_MEASURED_INT
            }
        }
    }
}

/**
 * Thread-safe, generation-guarded debug-only observer for renderer/decoder events.
 * Release builds (isDebugBuild=false) are strict no-ops returning [VoxRendererMetricsSnapshot.NOT_MEASURED].
 */
class VoxRendererMetricsObserver(
    private val isDebugBuild: Boolean
) {
    private val lock = Any()
    private var activeGeneration: Long = 0L
    private var active: Boolean = false
    private var state: VoxRendererMetricsSnapshot = VoxRendererMetricsSnapshot.NOT_MEASURED

    fun attachGeneration(generation: Long, backend: String) {
        if (!isDebugBuild) return
        synchronized(lock) {
            activeGeneration = generation
            active = true
            state = VoxRendererMetricsSnapshot(
                generation = generation,
                backend = backend
            )
        }
    }

    fun release() {
        if (!isDebugBuild) return
        synchronized(lock) {
            activeGeneration++
            active = false
            state = VoxRendererMetricsSnapshot.NOT_MEASURED
        }
    }

    fun onFirstFrameRendered(generation: Long, monoMs: Long) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration || state.firstFrameRendered) return
            state = state.copy(
                firstFrameRendered = true,
                firstFrameMonoMs = monoMs
            )
        }
    }

    fun onVideoInputFormat(generation: Long, width: Int, height: Int, fps: Float, mime: String?) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration) return
            state = state.copy(
                videoInputWidth = if (width > 0) width else VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
                videoInputHeight = if (height > 0) height else VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
                videoInputFps = if (fps > 0f) fps else VoxRendererMetricsSnapshot.NOT_MEASURED_FLOAT,
                videoInputMime = if (!mime.isNullOrBlank()) mime else VoxRendererMetricsSnapshot.NOT_MEASURED_STR
            )
        }
    }

    fun onAudioInputFormat(generation: Long, sampleRateHz: Int, channelCount: Int, mime: String?) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration) return
            state = state.copy(
                audioInputSampleRateHz = if (sampleRateHz > 0) sampleRateHz else VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
                audioInputChannelCount = if (channelCount > 0) channelCount else VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
                audioInputMime = if (!mime.isNullOrBlank()) mime else VoxRendererMetricsSnapshot.NOT_MEASURED_STR
            )
        }
    }

    fun onRendererVideoSize(generation: Long, width: Int, height: Int, pixelRatio: Float) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration) return
            if (width <= 0 || height <= 0) return
            state = state.copy(
                rendererVideoWidth = width,
                rendererVideoHeight = height,
                rendererPixelWidthHeightRatio = if (pixelRatio > 0f) pixelRatio else VoxRendererMetricsSnapshot.NOT_MEASURED_FLOAT,
                videoSizeOrigin = VoxRendererMetricsSnapshot.ORIGIN_RENDERER_VIDEO_SIZE
            )
        }
    }

    fun onSurfaceSize(generation: Long, width: Int, height: Int) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration) return
            state = state.copy(
                surfaceWidth = if (width > 0) width else VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
                surfaceHeight = if (height > 0) height else VoxRendererMetricsSnapshot.NOT_MEASURED_INT
            )
        }
    }

    fun onVideoDecoderInitialized(generation: Long, decoderName: String?) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration) return
            if (decoderName.isNullOrBlank()) return
            state = state.copy(videoDecoderName = decoderName)
        }
    }

    fun onAudioDecoderInitialized(generation: Long, decoderName: String?) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration) return
            if (decoderName.isNullOrBlank()) return
            state = state.copy(audioDecoderName = decoderName)
        }
    }

    fun onAudioTrackInitialized(
        generation: Long,
        sessionId: Int,
        sampleRateHz: Int,
        channelCount: Int,
        origin: String = VoxRendererMetricsSnapshot.ORIGIN_AUDIO_SINK_INITIALIZED
    ) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration) return
            val validRate = sampleRateHz > 0 && channelCount > 0
            state = state.copy(
                audioTrackInitialized = true,
                audioSessionId = if (sessionId > 0) sessionId else state.audioSessionId,
                audioOutputOrigin = if (validRate) origin else VoxRendererMetricsSnapshot.NOT_MEASURED_STR,
                audioOutputSampleRateHz = if (validRate) sampleRateHz else VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
                audioOutputChannelCount = if (validRate) channelCount else VoxRendererMetricsSnapshot.NOT_MEASURED_INT
            )
        }
    }

    fun onAudioSessionId(generation: Long, sessionId: Int) {
        if (!isDebugBuild) return
        synchronized(lock) {
            if (!active || generation != activeGeneration) return
            if (sessionId > 0) {
                state = state.copy(audioSessionId = sessionId)
            }
        }
    }

    fun snapshotWithCounters(
        generation: Long,
        renderedFrames: Long,
        droppedFrames: Long,
        skippedFrames: Long
    ): VoxRendererMetricsSnapshot {
        if (!isDebugBuild) return VoxRendererMetricsSnapshot.NOT_MEASURED
        synchronized(lock) {
            if (!active || generation != activeGeneration) return VoxRendererMetricsSnapshot.NOT_MEASURED
            val prevRendered = state.videoRenderedFrames
            val nonMonotonic = prevRendered >= 0L && renderedFrames >= 0L && renderedFrames < prevRendered
            if (nonMonotonic) {
                state = state.copy(
                    videoRenderedFrames = VoxRendererMetricsSnapshot.NOT_MEASURED_LONG,
                    videoDroppedFrames = VoxRendererMetricsSnapshot.NOT_MEASURED_LONG,
                    videoSkippedFrames = VoxRendererMetricsSnapshot.NOT_MEASURED_LONG,
                    counterResetDetected = true
                )
                return state
            }
            state = state.copy(
                videoRenderedFrames = if (renderedFrames >= 0L) renderedFrames else VoxRendererMetricsSnapshot.NOT_MEASURED_LONG,
                videoDroppedFrames = if (droppedFrames >= 0L) droppedFrames else VoxRendererMetricsSnapshot.NOT_MEASURED_LONG,
                videoSkippedFrames = if (skippedFrames >= 0L) skippedFrames else VoxRendererMetricsSnapshot.NOT_MEASURED_LONG
            )
            return state
        }
    }

    fun currentGeneration(): Long = synchronized(lock) { activeGeneration }
}
