package com.liskovsoft.smartyoutubetv2.common.vox.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * VOX12-R125 Deterministic Adaptive Audio Background Recovery Tests.
 *
 * Verifies:
 * 1. Lively Voice non-zero comfort noise floor (0.015f - 0.022f) during >=3s pauses
 *    recovers original background audio to >= 95% of baseline B within 3.0s.
 * 2. Clean zero silence (0.0f) recovers >= 95% of baseline B within 3.0s.
 * 3. Short pauses (< 520ms) hold without premature release.
 * 4. Sweep across p = 0, 5, 30, 50, 100% and B = 0, 0.35, 0.6, 1.0.
 * 5. Classic #272 mode stays ducked and restores cleanly on stop.
 */
class Vox12AdaptiveBackgroundR125Test {

    private fun runTimeline(
        baseline: Float,
        originalPercent: Int,
        pauseNoiseRms: Float,
        smartDuckingEnabled: Boolean = true,
        pauseDurationMs: Long = 4000L
    ): Pair<Float, Float> {
        val policy = VoxSmartDuckingPolicy()
        var state = policy.initState(baseline)
        val target01 = VoxAudioTaper.toPerceptualOriginalVolumeMultiplier(originalPercent)
        val strength01 = 1.0f - target01

        var now = 1000L
        var speechSettledVol = baseline
        var pauseRecoveredVol = 0f

        // Phase 1: 2000ms speech (0.25f)
        for (tick in 0 until 40) {
            val dec = policy.evaluateStep(
                VoxSmartDuckingPolicy.Input(
                    nowMs = now,
                    translationActive = true,
                    autoVolumeEnabled = true,
                    smartDuckingEnabled = smartDuckingEnabled,
                    audioIsPlaying = true,
                    hostVideoActive = true,
                    currentVideoVolume = state.lastApplied ?: baseline,
                    volumeOnStart = baseline,
                    duckingTarget01 = target01,
                    rms = 0.25f,
                    hasRms = true,
                    duckingStrength01 = strength01
                ),
                state
            )
            state = dec.newState
            speechSettledVol = state.lastApplied ?: baseline
            now += 50L
        }

        // Phase 2: pauseDurationMs pause with pauseNoiseRms
        val pauseTicks = (pauseDurationMs / 50L).toInt()
        for (tick in 0 until pauseTicks) {
            val dec = policy.evaluateStep(
                VoxSmartDuckingPolicy.Input(
                    nowMs = now,
                    translationActive = true,
                    autoVolumeEnabled = true,
                    smartDuckingEnabled = smartDuckingEnabled,
                    audioIsPlaying = true,
                    hostVideoActive = true,
                    currentVideoVolume = state.lastApplied ?: baseline,
                    volumeOnStart = baseline,
                    duckingTarget01 = target01,
                    rms = pauseNoiseRms,
                    hasRms = true,
                    duckingStrength01 = strength01
                ),
                state
            )
            state = dec.newState
            if (tick == (3000L / 50L).toInt() - 1 || tick == pauseTicks - 1) {
                pauseRecoveredVol = state.lastApplied ?: baseline
            }
            now += 50L
        }

        return speechSettledVol to pauseRecoveredVol
    }

    @Test
    fun testLivelyVoiceComfortNoise_0_018f_recoversBackgroundToAtLeast95PercentBy3s() {
        val (speechVol, pauseVolAt3s) = runTimeline(
            baseline = 1.0f,
            originalPercent = 5,
            pauseNoiseRms = 0.018f,
            pauseDurationMs = 3000L
        )
        assertTrue("During speech, original must duck near 0.0057f (was $speechVol)", speechVol < 0.02f)
        assertTrue(
            "During 3s pause with 0.018f Lively Voice noise floor, original must recover >= 0.95 (was $pauseVolAt3s)",
            pauseVolAt3s >= 0.95f
        )
    }

    @Test
    fun testCleanZeroSilence_recoversBackgroundToAtLeast95PercentBy3s() {
        val (speechVol, pauseVolAt3s) = runTimeline(
            baseline = 0.6f,
            originalPercent = 5,
            pauseNoiseRms = 0.0f,
            pauseDurationMs = 3000L
        )
        assertTrue("During speech at B=0.6, original must duck near 0.0034f (was $speechVol)", speechVol < 0.02f)
        assertTrue(
            "During 3s clean silence at B=0.6, original must recover >= 95% of 0.6 (was $pauseVolAt3s)",
            pauseVolAt3s >= 0.6f * 0.95f
        )
    }

    @Test
    fun testShortPause_400ms_holdsDuckedWithoutPrematureRelease() {
        val (_, pauseVol400ms) = runTimeline(
            baseline = 1.0f,
            originalPercent = 5,
            pauseNoiseRms = 0.0f,
            pauseDurationMs = 400L
        )
        assertTrue("Short 400ms pause must hold ducked (< 0.05f, was $pauseVol400ms)", pauseVol400ms < 0.05f)
    }

    @Test
    fun testSweep_p0_5_30_50_100_and_B0_35_60_100() {
        for (b in listOf(0.0f, 0.35f, 0.6f, 1.0f)) {
            for (p in listOf(0, 5, 30, 50, 100)) {
                val (speechVol, pauseVol) = runTimeline(
                    baseline = b,
                    originalPercent = p,
                    pauseNoiseRms = 0.015f,
                    pauseDurationMs = 3500L
                )
                if (b > 0f) {
                    assertTrue("Recovery for B=$b, p=$p must reach >= 95% B (was $pauseVol)", pauseVol >= b * 0.95f)
                    if (p < 100) {
                        assertTrue("Speech for B=$b, p=$p must duck below B (was $speechVol)", speechVol <= b)
                    }
                } else {
                    assertEquals(0.0f, pauseVol, 1e-6f)
                }
            }
        }
    }

    @Test
    fun testClassicFixedMode272_staysDuckedDuringPause_and_restoresOnStop() {
        val (speechVol, pauseVol) = runTimeline(
            baseline = 0.8f,
            originalPercent = 5,
            pauseNoiseRms = 0.0f,
            smartDuckingEnabled = false,
            pauseDurationMs = 3500L
        )
        assertTrue(speechVol < 0.02f)
        assertTrue("Classic #272 must remain ducked during pause (was $pauseVol)", pauseVol < 0.02f)

        val policy = VoxSmartDuckingPolicy()
        val state = policy.initState(0.8f).copy(isDucked = true, lastApplied = 0.0045f)
        val stop = policy.evaluateStep(
            VoxSmartDuckingPolicy.Input(
                nowMs = 5000L,
                translationActive = false,
                autoVolumeEnabled = true,
                smartDuckingEnabled = false,
                audioIsPlaying = false,
                hostVideoActive = true,
                currentVideoVolume = 0.0045f,
                volumeOnStart = 0.8f,
                duckingTarget01 = 0.005f,
                rms = 0f,
                hasRms = false
            ),
            state
        )
        assertTrue(stop is VoxSmartDuckingPolicy.Decision.Stop)
        assertEquals(0.8f, (stop as VoxSmartDuckingPolicy.Decision.Stop).restoreVolume, 1e-6f)
        assertFalse(stop.newState.isDucked)
    }
}
