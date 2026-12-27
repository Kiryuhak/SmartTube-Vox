package com.liskovsoft.smartyoutubetv2.common.vox.translation

import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VotR173P0HardeningTest {

    @Test
    fun `unsupported source language ar is not eligible for auto translate (#121 #289)`() {
        assertFalse(VoxLanguagePolicy.isSupportedTranslationSource("ar"))
        assertTrue(VoxLanguagePolicy.isSupportedTranslationSource("en"))
        assertTrue(VoxLanguagePolicy.isSupportedTranslationSource("ja"))
        assertFalse(VoxLanguagePolicy.shouldSkipAutoTranslate("und", "ru", emptySet()))
    }

    @Test
    fun `backend READY does not mark audio PLAYING until first audible frame advances (#289)`() {
        val sm = VoxTranslationStateMachine()
        sm.markAudioPending()
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.AUDIO_PENDING, sm.audioReadinessState)
        assertEquals(0L, sm.firstAudibleAtMs)

        // Seek jump > 3s or paused sample must NOT latch PLAYING
        sm.onAudioProgressCheck(5000L, 6000L, 10000L, isActivelyPlaying = true)
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.AUDIO_PENDING, sm.audioReadinessState)
        sm.onAudioProgressCheck(20000L, 22000L, 10500L, isActivelyPlaying = true) // forward seek jump
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.AUDIO_PENDING, sm.audioReadinessState)
        sm.onAudioProgressCheck(20300L, 22000L, 11000L, isActivelyPlaying = false) // paused
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.AUDIO_PENDING, sm.audioReadinessState)

        // Backward seek re-anchors and subsequent advancing frame latches PLAYING
        sm.onAudioProgressCheck(3000L, 5000L, 11500L, isActivelyPlaying = true)
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.AUDIO_PENDING, sm.audioReadinessState)
        sm.onAudioProgressCheck(3300L, 5000L, 12345L, isActivelyPlaying = true)
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.PLAYING, sm.audioReadinessState)
        assertEquals(12345L, sm.firstAudibleAtMs)

        // reset() clears lastObservedAudioPosMs so 3600ms (within 3s of old 3300ms) still only anchors
        sm.reset()
        sm.markAudioPending()
        sm.onAudioProgressCheck(3600L, 6000L, 20000L, isActivelyPlaying = true)
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.AUDIO_PENDING, sm.audioReadinessState)
    }

    @Test
    fun `mid-stream discontinuity recovery is bounded to one attempt (#290)`() {
        val sm = VoxTranslationStateMachine()
        sm.markAudioAudible(1000L)
        assertTrue(sm.requestBoundedDiscontinuityRecovery())
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.DISCONTINUITY_RECOVERY, sm.audioReadinessState)
        assertEquals(1, sm.discontinuityRecoveryCount)

        assertFalse(sm.requestBoundedDiscontinuityRecovery())
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.AUDIO_UNAVAILABLE, sm.audioReadinessState)
        assertEquals("DISCONTINUITY_RECOVERY_EXHAUSTED", sm.primaryFailureReason)

        // reset() clears audio readiness, firstAudibleAtMs, and discontinuityRecoveryCount across sessions
        sm.reset()
        assertEquals(VoxTranslationStateMachine.AudioReadinessState.IDLE, sm.audioReadinessState)
        assertEquals(0L, sm.firstAudibleAtMs)
        assertEquals(0, sm.discontinuityRecoveryCount)
        assertTrue(sm.requestBoundedDiscontinuityRecovery())
    }
}
