package com.liskovsoft.smartyoutubetv2.common.vox.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * VOX12-R122 G1 Audio Comfort & Synthetic Mix Reproduction Tests.
 */
class Vox12AudioComfortR122Test {

    private data class MixMetrics(
        val peakAmplitude: Float,
        val rms: Float,
        val clippedSamples: Int,
        val totalSamples: Int
    )

    private fun simulateDualTrackMix(
        originalPercent: Int,
        translationPercent: Int,
        volumeBoosterEnabled: Boolean,
        sampleRate: Int = 16000,
        durationSec: Float = 2.0f
    ): MixMetrics {
        val totalSamples = (sampleRate * durationSec).toInt()
        val origTaper = VoxAudioTaper.toPerceptualOriginalVolumeMultiplier(originalPercent)
        val transGain = VoxAudioTaper.toPerceptualTranslationVolumeMultiplier(translationPercent)
        val boosterGain = if (volumeBoosterEnabled) 10.0.pow(15.56 / 20.0).toFloat() else 1.0f

        val policy = VoxSmartDuckingPolicy()
        var policyState = policy.initState(1.0f)
        val dtMs = 50L
        val samplesPerTick = (sampleRate * dtMs / 1000L).toInt()

        var peak = 0f
        var sumSq = 0.0
        var clipped = 0

        for (i in 0 until totalSamples) {
            val t = i.toFloat() / sampleRate
            val speechActive = (t < 0.7f) || (t >= 1.3f)
            if (i % samplesPerTick == 0) {
                val rms = if (speechActive) 0.25f else 0.0f
                val currentVol = policyState.lastApplied ?: 1.0f
                val decision = policy.evaluateStep(
                    VoxSmartDuckingPolicy.Input(
                        nowMs = 1000L + (i * 1000L) / sampleRate,
                        translationActive = true,
                        autoVolumeEnabled = true,
                        smartDuckingEnabled = true,
                        audioIsPlaying = true,
                        hostVideoActive = true,
                        currentVideoVolume = currentVol,
                        volumeOnStart = 1.0f,
                        duckingTarget01 = origTaper,
                        rms = rms,
                        hasRms = true,
                        duckingStrength01 = 1.0f - origTaper
                    ),
                    policyState
                )
                policyState = decision.newState
            }

            val origSample = 0.5f * sin(2.0 * Math.PI * 220.0 * t).toFloat()
            val transSample = if (speechActive) 0.5f * sin(2.0 * Math.PI * 440.0 * t).toFloat() else 0.0f

            val currentMainGain = policyState.lastApplied ?: 1.0f
            val mainOut = origSample * currentMainGain * boosterGain
            val transOut = transSample * transGain
            val mixed = mainOut + transOut

            val absMix = abs(mixed)
            if (absMix > peak) peak = absMix
            if (absMix > 1.0f) clipped++
            sumSq += mixed * mixed
        }

        return MixMetrics(
            peakAmplitude = peak,
            rms = sqrt(sumSq / totalSamples).toFloat(),
            clippedSamples = clipped,
            totalSamples = totalSamples
        )
    }

    @Test
    fun testTaperSweep_0_25_30_50_80_100() {
        val percents = listOf(0, 25, 30, 50, 80, 100)
        val orig = percents.map { VoxAudioTaper.toPerceptualOriginalVolumeMultiplier(it) }
        val trans = percents.map { VoxAudioTaper.toPerceptualTranslationVolumeMultiplier(it) }

        assertEquals(0.0f, orig.first(), 1e-6f)
        assertEquals(1.0f, orig.last(), 1e-5f)
        assertEquals(0.0f, trans.first(), 1e-6f)
        assertEquals(1.0f, trans.last(), 1e-6f)
        for (i in 1 until percents.size) {
            assertTrue("Original taper must increase monotonically", orig[i] > orig[i - 1])
            assertTrue("Translation taper must increase monotonically", trans[i] > trans[i - 1])
        }
        assertTrue(VoxAudioTaper.toPerceptualOriginalVolumeMultiplier(5) < 0.01f)
        assertTrue(VoxAudioTaper.toPerceptualOriginalVolumeMultiplier(30) in 0.05f..0.06f)
    }

    @Test
    fun testRedToGreen_volumeBoosterActiveClipsHeavily_suppressedEliminatesClipping() {
        val red = simulateDualTrackMix(originalPercent = 5, translationPercent = 100, volumeBoosterEnabled = true)
        assertTrue("VolumeBooster ON must cause severe AudioFlinger clipping (> 1.0)", red.clippedSamples > 1000)
        assertTrue("VolumeBooster ON peak must exceed 2.0", red.peakAmplitude > 2.0f)

        val green = simulateDualTrackMix(originalPercent = 5, translationPercent = 100, volumeBoosterEnabled = false)
        assertEquals("Suspending VolumeBooster must eliminate clipping completely", 0, green.clippedSamples)
        assertTrue("Peak amplitude must stay <= 1.0", green.peakAmplitude <= 1.0f)
    }

    @Test
    fun testSweepAcrossPercents_suppressedBoosterMaintainsZeroClippingAtDefaultAnd30() {
        for (orig in listOf(0, 5, 25, 30)) {
            val metrics = simulateDualTrackMix(originalPercent = orig, translationPercent = 100, volumeBoosterEnabled = false)
            assertEquals("Zero clipping expected for orig=$orig% with booster suppressed", 0, metrics.clippedSamples)
        }
    }

    @Test
    fun testPolicyInvariants_nonFiniteRms_classicFixedMode_and_baselinePreserved() {
        val policy = VoxSmartDuckingPolicy()
        val state = policy.initState(0.8f)

        val stepNaN = policy.evaluateStep(
            VoxSmartDuckingPolicy.Input(
                nowMs = 1100L,
                translationActive = true,
                autoVolumeEnabled = true,
                smartDuckingEnabled = true,
                audioIsPlaying = true,
                hostVideoActive = true,
                currentVideoVolume = 0.8f,
                volumeOnStart = 0.8f,
                duckingTarget01 = 0.05f,
                rms = Float.NaN,
                hasRms = true,
                duckingStrength01 = 0.95f
            ),
            state
        )
        assertFalse(stepNaN.newState.rmsEnvelope.isNaN())
        assertFalse((stepNaN.newState.lastApplied ?: 0f).isNaN())

        val stepFixed = policy.evaluateStep(
            VoxSmartDuckingPolicy.Input(
                nowMs = 1200L,
                translationActive = true,
                autoVolumeEnabled = true,
                smartDuckingEnabled = false,
                audioIsPlaying = true,
                hostVideoActive = true,
                currentVideoVolume = 0.8f,
                volumeOnStart = 0.8f,
                duckingTarget01 = 0.05f,
                rms = 0.0f,
                hasRms = false,
                duckingStrength01 = 0.95f
            ),
            state
        )
        assertTrue(stepFixed.newState.isDucked)
        assertEquals(0.8f, stepFixed.newState.baseline, 1e-6f)
    }
}
