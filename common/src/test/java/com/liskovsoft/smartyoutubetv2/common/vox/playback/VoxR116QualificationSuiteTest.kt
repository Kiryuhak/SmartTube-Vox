package com.liskovsoft.smartyoutubetv2.common.vox.playback

import com.google.android.exoplayer2.C
import com.liskovsoft.smartyoutubetv2.common.vox.audio.VoxAudioLevelProcessor
import com.liskovsoft.smartyoutubetv2.common.vox.audio.VoxSmartDuckingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
class VoxR116QualificationSuiteTest {

    @Test
    fun g1_upstream11210_duckingConstants_andStrengthSweep_matchParity() {
        assertEquals(50L, VoxSmartDuckingPolicy.TICK_MS)
        assertEquals(0.012f, VoxSmartDuckingPolicy.THRESHOLD_ON_RMS, 0.0001f)
        assertEquals(0.009f, VoxSmartDuckingPolicy.THRESHOLD_OFF_RMS, 0.0001f)
        assertEquals(60L, VoxSmartDuckingPolicy.RMS_ATTACK_TAU_MS)
        assertEquals(240L, VoxSmartDuckingPolicy.RMS_RELEASE_TAU_MS)
        assertEquals(520L, VoxSmartDuckingPolicy.HOLD_MS)
        assertEquals(110L, VoxSmartDuckingPolicy.ATTACK_TAU_MS)
        assertEquals(600L, VoxSmartDuckingPolicy.RELEASE_TAU_MS)
        assertEquals(3.5f, VoxSmartDuckingPolicy.MAX_DOWN_PER_SEC, 0.0001f)
        assertEquals(0.9f, VoxSmartDuckingPolicy.MAX_UP_PER_SEC, 0.0001f)
        assertEquals(200L, VoxSmartDuckingPolicy.RMS_MISSING_GRACE_MS)

        val policy = VoxSmartDuckingPolicy()
        val baselines = floatArrayOf(0.25f, 0.8f, 1.0f)
        val strengths = floatArrayOf(0.0f, 0.25f, 0.50f, 0.80f, 1.0f)

        for (base in baselines) {
            for (strength in strengths) {
                var state = policy.initState(base)
                var currentVol = base
                var now = 1000L
                for (i in 0 until 80) {
                    val decision = policy.evaluateStep(
                        VoxSmartDuckingPolicy.Input(
                            nowMs = now,
                            translationActive = true,
                            autoVolumeEnabled = true,
                            smartDuckingEnabled = true,
                            audioIsPlaying = true,
                            hostVideoActive = true,
                            currentVideoVolume = currentVol,
                            volumeOnStart = base,
                            duckingTarget01 = 0.15f,
                            rms = 0.35f,
                            hasRms = true,
                            duckingStrength01 = strength
                        ),
                        state
                    )
                    state = decision.newState
                    if (decision is VoxSmartDuckingPolicy.Decision.Apply) {
                        currentVol = decision.targetVolume
                    }
                    now += 50L
                }
                val expected = (base * (1.0f - strength)).coerceIn(0f, 1f)
                assertTrue(
                    "base=$base strength=$strength expected=$expected actual=$currentVol",
                    abs(expected - currentVol) <= 0.02f
                )
            }
        }
    }

    @Test
    fun g1_audioLevelProcessor_flushClearsStaleRms_andHandles900msGapAndNaN() {
        var nowMs = 10_000L
        val processor = VoxAudioLevelProcessor { nowMs }
        processor.configure(44100, 1, C.ENCODING_PCM_16BIT)

        val pcm16 = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        pcm16.putShort(16000)
        pcm16.putShort(-16000)
        pcm16.putShort(16000)
        pcm16.putShort(-16000)
        pcm16.flip()
        processor.queueInput(pcm16)

        assertNotNull(processor.getLatestRms(900L))
        nowMs += 750L
        assertNotNull("750ms AudioTrack drain must remain valid under 900ms window", processor.getLatestRms(900L))
        nowMs += 200L
        assertNull("950ms > 900ms must expire", processor.getLatestRms(900L))

        // Flush on seek must immediately clear stale RMS
        val pcm16b = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        pcm16b.putShort(16000)
        pcm16b.putShort(16000)
        pcm16b.flip()
        processor.queueInput(pcm16b)
        assertNotNull(processor.getLatestRms(900L))
        processor.flush()
        assertNull("flush() on seek must clear stale RMS", processor.getLatestRms(900L))

        // Float NaN & unaligned buffer guard
        processor.configure(44100, 1, C.ENCODING_PCM_FLOAT)
        val pcmFloat = ByteBuffer.allocateDirect(10).order(ByteOrder.LITTLE_ENDIAN)
        pcmFloat.putFloat(Float.NaN)
        pcmFloat.putFloat(0.5f)
        pcmFloat.put(0x01)
        pcmFloat.put(0x02)
        pcmFloat.flip()
        processor.queueInput(pcmFloat)
        val floatRms = processor.getLatestRms(900L)
        assertNotNull(floatRms)
        assertTrue(floatRms!!.isFinite())
    }

    @Test
    fun g2_p0b_seekAndDecoderCounterReset_andIntentionalBlackFramesNegativeControl() {
        var fakeNow = 1_000L
        VoxPlayerRecoveryTestHooks.mockCurrentTimeMs = fakeNow
        val refreshCount = AtomicInteger(0)
        try {
            val controller = VoxPlayerRecoveryController(
                actionHandler = object : VoxPlayerRecoveryController.PlayerRecoveryActionHandler {
                    override fun onSourceRefreshRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {
                        refreshCount.incrementAndGet()
                    }
                    override fun onEngineSwitchRequested(nextEngine: Int, targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {}
                    override fun onQualityFallbackRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long): Boolean = false
                    override fun onRecoverySucceeded(gen: Long) {}
                    override fun onRecoveryFailed(gen: Long, onRetry: Runnable) {}
                    override fun showRecoveryOverlay(messageResId: Int) {}
                    override fun hideRecoveryOverlay() {}
                    override fun hideBufferingSpinner() {}
                }
            )
            controller.onPlaybackStart(1L, false, 1, "vid_g2")

            // Intentional black frames: renderedVideoFrames advances -> zero recovery
            for (step in 1..10) {
                fakeNow += 1_000L
                VoxPlayerRecoveryTestHooks.mockCurrentTimeMs = fakeNow
                controller.onPlaybackCheck(step * 1_000L, step * 1_000L + 5000L, true, true, step * 24L, true)
            }
            assertEquals(0, refreshCount.get())

            // Seek reset: must not immediately fire stall after >4s gap
            controller.onSeekRequested(20_000L)
            fakeNow += 6_000L
            VoxPlayerRecoveryTestHooks.mockCurrentTimeMs = fakeNow
            controller.onSeekProcessed(20_000L, 25_000L)
            controller.onPlaybackCheck(20_500L, 25_000L, true, true, 240L, true)
            assertEquals(0, refreshCount.get())

            // Decoder counter reset after reload (240 -> 0): must reset baseline without false stall
            fakeNow += 5_000L
            VoxPlayerRecoveryTestHooks.mockCurrentTimeMs = fakeNow
            controller.onPlaybackCheck(21_000L, 26_000L, true, true, 0L, true)
            assertEquals(0, refreshCount.get())

            // Actual video stall with audio advancing for >= 4s -> triggers single recovery
            fakeNow += 4_500L
            VoxPlayerRecoveryTestHooks.mockCurrentTimeMs = fakeNow
            controller.onPlaybackCheck(25_500L, 30_000L, true, true, 0L, true)
            assertEquals(1, refreshCount.get())
            assertFalse(controller.isTerminalFailed())
        } finally {
            VoxPlayerRecoveryTestHooks.reset()
        }
    }
}
