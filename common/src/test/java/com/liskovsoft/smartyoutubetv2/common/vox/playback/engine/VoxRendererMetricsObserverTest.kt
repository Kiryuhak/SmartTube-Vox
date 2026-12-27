package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.media.AudioFormat
import androidx.media3.common.C
import com.google.android.exoplayer2.ExoPlayerFactory
import com.google.android.exoplayer2.SimpleExoPlayer
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector
import com.google.android.exoplayer2.video.VideoListener
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * R246 vNext.77: Integrity unit tests for [VoxRendererMetricsObserver],
 * [VoxRendererMetricsSnapshot], Media3 PCM channel mask mapping, and
 * wired Legacy [ExoPlayerController] epoch fencing.
 */
@RunWith(RobolectricTestRunner::class)
class VoxRendererMetricsObserverTest {

    @Test
    fun `media3 channel mask mapping handles mono stereo multichannel and rejects passthrough or invalid`() {
        assertEquals(1, VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(C.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_MONO))
        assertEquals(2, VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(C.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO))
        assertEquals(4, VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(C.ENCODING_PCM_FLOAT, AudioFormat.CHANNEL_OUT_QUAD))
        assertEquals(6, VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(C.ENCODING_PCM_24BIT, AudioFormat.CHANNEL_OUT_5POINT1))
        assertEquals(8, VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(C.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND))

        // Passthrough / invalid encoding / unknown mask => NOT_MEASURED_INT (-1)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
            VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(C.ENCODING_AC3, AudioFormat.CHANNEL_OUT_5POINT1))
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
            VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(C.ENCODING_INVALID, AudioFormat.CHANNEL_OUT_STEREO))
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_INT,
            VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(C.ENCODING_PCM_16BIT, 0x9999))
    }

    @Test
    fun `audio input format and session id do not fabricate audioTrackInitialized or output config`() {
        val observer = VoxRendererMetricsObserver(isDebugBuild = true)
        observer.attachGeneration(1L, "LEGACY")
        observer.onAudioInputFormat(1L, 48000, 2, "audio/mp4a-latm")
        observer.onAudioSessionId(1L, 105)

        val snap = observer.snapshotWithCounters(1L, 10L, 0L, 0L)
        assertFalse(snap.audioTrackInitialized)
        assertEquals(105, snap.audioSessionId)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_STR, snap.audioOutputOrigin)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_INT, snap.audioOutputSampleRateHz)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_INT, snap.audioOutputChannelCount)
        assertEquals(48000, snap.audioInputSampleRateHz)
        assertEquals(2, snap.audioInputChannelCount)
        assertEquals("audio/mp4a-latm", snap.audioInputMime)
    }

    @Test
    fun `wired Legacy ExoPlayerController fences retired VideoListener and same-player source epoch`() {
        val ctx = RuntimeEnvironment.getApplication()
        val controller = ExoPlayerController(ctx, null)
        val player: SimpleExoPlayer = ExoPlayerFactory.newSimpleInstance(ctx, DefaultTrackSelector())

        val listenerField: Field = ExoPlayerController::class.java.getDeclaredField("mDebugVideoListener")
        listenerField.isAccessible = true

        controller.setPlayer(player)
        val epoch1Listener = listenerField.get(controller) as? VideoListener
        assertNotNull("Expected mDebugVideoListener bound on setPlayer", epoch1Listener)

        epoch1Listener!!.onRenderedFirstFrame()
        epoch1Listener.onVideoSizeChanged(3840, 2160, 0, 1.0f)

        val snap1 = controller.rendererMetricsSnapshotForTesting
        assertTrue(snap1.firstFrameRendered)
        assertEquals(3840, snap1.rendererVideoWidth)
        assertEquals(VoxRendererMetricsSnapshot.ORIGIN_RENDERER_VIDEO_SIZE, snap1.videoSizeOrigin)
        assertFalse(snap1.audioTrackInitialized)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_INT, snap1.audioOutputChannelCount)
        // Before video decoder counters exist, counters stay NOT_MEASURED (-1)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_LONG, snap1.videoRenderedFrames)

        // Simulate same-player source change via bindDebugMetricsEpoch
        val rebindMethod: Method = ExoPlayerController::class.java.getDeclaredMethod("bindDebugMetricsEpoch", SimpleExoPlayer::class.java)
        rebindMethod.isAccessible = true
        rebindMethod.invoke(controller, player)
        val epoch2Listener = listenerField.get(controller) as? VideoListener
        assertNotNull(epoch2Listener)

        // Late retired epoch1 callback must be rejected on epoch2
        epoch1Listener.onRenderedFirstFrame()
        epoch1Listener.onVideoSizeChanged(1280, 720, 0, 1.0f)

        val snap2 = controller.rendererMetricsSnapshotForTesting
        assertEquals(2L, snap2.generation)
        assertFalse("Late retired callback must not set firstFrame on new epoch", snap2.firstFrameRendered)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_INT, snap2.rendererVideoWidth)

        controller.release()
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED, controller.rendererMetricsSnapshotForTesting)
    }

    @Test
    fun `observer enforces monotonic counters and flags decoder counter reset`() {
        val observer = VoxRendererMetricsObserver(isDebugBuild = true)
        observer.attachGeneration(1L, "MEDIA3")

        val s1 = observer.snapshotWithCounters(1L, 24L, 0L, 0L)
        assertEquals(24L, s1.videoRenderedFrames)
        assertFalse(s1.counterResetDetected)

        val s2 = observer.snapshotWithCounters(1L, 48L, 1L, 0L)
        assertEquals(48L, s2.videoRenderedFrames)
        assertEquals(1L, s2.videoDroppedFrames)
        assertFalse(s2.counterResetDetected)

        // Non-monotonic decoder counter reset must be flagged, never subtracted
        val sReset = observer.snapshotWithCounters(1L, 5L, 0L, 0L)
        assertTrue(sReset.counterResetDetected)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED_LONG, sReset.videoRenderedFrames)
    }

    @Test
    fun `release build flag disables observer completely`() {
        val observer = VoxRendererMetricsObserver(isDebugBuild = false)
        observer.attachGeneration(1L, "MEDIA3")
        observer.onFirstFrameRendered(1L, 1234L)
        observer.onVideoInputFormat(1L, 3840, 2160, 24.0f, "video/avc")
        val snap = observer.snapshotWithCounters(1L, 100L, 0L, 0L)
        assertEquals(VoxRendererMetricsSnapshot.NOT_MEASURED, snap)
    }
}
