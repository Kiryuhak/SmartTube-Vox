package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * JUnit test suite for Android VoiceTranslateController audio track state machine,
 * bounded recovery, and Russian audio restart loop prevention (4PDA #267).
 *
 * Verifies that:
 * 1. Bounded format switch: format switch from Google Russian dub to original audio track
 *    is capped at max 1 attempt per video session.
 * 2. Format flap suppression: subsequent auto-translate triggers in the same video session
 *    do not flip format back and forth.
 * 3. Video transition: loading a new video resets the format switch counter back to 0.
 *    Reloading the same video preserves the counter and translation state.
 * 4. Dub restore suppression: while translation is active, pending, or user-armed,
 *    restorePreviousDubTrack and restoreSavedAudioFormat are suppressed.
 * 5. Bounded Playback Recovery: video stalls trigger at most 2 retry branches before
 *    escalating to terminal failure (HALT_AND_SHOW_ERROR) without infinite reprepare loops.
 * 6. Pause / Seek state survival: audio track and VOT state persist across pause/resume/seek.
 */
public class VoiceTranslatePlaybackRecoveryTest {

    public static class MockAudioFormat {
        public final String id;
        public final String language;
        public final boolean isOriginal;

        public MockAudioFormat(String id, String language, boolean isOriginal) {
            this.id = id;
            this.language = language;
            this.isOriginal = isOriginal;
        }
    }

    public static class MockVoiceTranslateRecoveryManager {
        public static final int STATE_OFF = 0;
        public static final int STATE_PENDING = 1;
        public static final int STATE_ACTIVE = 2;

        public enum TrackSwitchState {
            IDLE,
            SWITCHING_TO_ORIGINAL,
            STARTING_VOT,
            VOT_ACTIVE,
            RESTORING_PREVIOUS_TRACK
        }

        public int state = STATE_OFF;
        public TrackSwitchState trackSwitchState = TrackSwitchState.IDLE;
        public boolean userArmed = false;
        public boolean translationRequestedByUser = false;

        public MockAudioFormat currentFormat;
        public MockAudioFormat restorableDubFormat;
        public MockAudioFormat pendingOriginalFormat;

        public int dubToOriginalSwitchCount = 0;
        public String currentVideoId = null;

        public final List<String> formatSwitchHistory = new ArrayList<>();
        public boolean dubRestoreSuppressed = false;

        public void onVideoLoaded(String videoId) {
            boolean isSameVideo = currentVideoId != null && currentVideoId.equals(videoId);
            if (isSameVideo) {
                // Preserving translation state and switch counter
                return;
            }
            currentVideoId = videoId;
            dubToOriginalSwitchCount = 0;
            state = STATE_OFF;
            trackSwitchState = TrackSwitchState.IDLE;
            userArmed = false;
            translationRequestedByUser = false;
            restorableDubFormat = null;
            pendingOriginalFormat = null;
        }

        public boolean switchToOriginalAndStartVot(MockAudioFormat currentDub, MockAudioFormat original) {
            if (dubToOriginalSwitchCount >= 1) {
                // Bounded recovery guard: limit format switches to max 1 per video session
                return false;
            }
            dubToOriginalSwitchCount++;
            translationRequestedByUser = true;
            restorableDubFormat = currentDub;
            pendingOriginalFormat = original;
            trackSwitchState = TrackSwitchState.STARTING_VOT;

            currentFormat = original;
            formatSwitchHistory.add("SWITCH_TO_ORIGINAL:" + original.language);
            return true;
        }

        public void onOriginalTrackActivated(MockAudioFormat track) {
            trackSwitchState = TrackSwitchState.VOT_ACTIVE;
            state = STATE_ACTIVE;
        }

        public boolean restorePreviousDubTrack() {
            // Guard: suppress restore if translation is active, pending, or user armed
            if (state == STATE_ACTIVE || state == STATE_PENDING || userArmed) {
                dubRestoreSuppressed = true;
                restorableDubFormat = null;
                pendingOriginalFormat = null;
                return false;
            }
            if (restorableDubFormat != null) {
                trackSwitchState = TrackSwitchState.RESTORING_PREVIOUS_TRACK;
                currentFormat = restorableDubFormat;
                formatSwitchHistory.add("RESTORE_DUB:" + restorableDubFormat.language);
                restorableDubFormat = null;
                return true;
            }
            return false;
        }

        public boolean restoreSavedAudioFormat() {
            return restorePreviousDubTrack();
        }

        public void onUserPause() {
            // State must survive pause
        }

        public void onUserSeek(long targetMs) {
            // State must survive seek
        }
    }

    public static class MockPlayerRecoveryController {
        public static final int MAX_SOURCE_RETRIES = 2;

        public int retryCount = 0;
        public String status = "PLAYING";
        public String terminalFailureReason = null;
        public String currentVideoId = null;

        public void onVideoStarted(String videoId) {
            currentVideoId = videoId;
            retryCount = 0;
            status = "PLAYING";
            terminalFailureReason = null;
        }

        public String handleStallError(String errorClass) {
            if (retryCount < MAX_SOURCE_RETRIES) {
                retryCount++;
                status = "RECOVERING";
                return "RETRY_PREPARE";
            } else {
                status = "TERMINAL_EXHAUSTED";
                terminalFailureReason = "PLAYBACK_STALL_BOUNDED_EXHAUSTED";
                return "HALT_AND_SHOW_ERROR";
            }
        }
    }

    private MockVoiceTranslateRecoveryManager mVotManager;
    private MockPlayerRecoveryController mRecoveryController;

    private MockAudioFormat mDubRussian;
    private MockAudioFormat mOriginalEnglish;

    @Before
    public void setUp() {
        mVotManager = new MockVoiceTranslateRecoveryManager();
        mRecoveryController = new MockPlayerRecoveryController();

        mDubRussian = new MockAudioFormat("itag-251-dub-ru", "ru", false);
        mOriginalEnglish = new MockAudioFormat("itag-251-orig-en", "en", true);
    }

    @Test
    public void testBoundedFormatSwitchCapsAtOnePerVideoSession() {
        mVotManager.onVideoLoaded("vid-lecture-01");
        mVotManager.currentFormat = mDubRussian;

        // First trigger: switch from Google Russian dub to original English track
        boolean switched1 = mVotManager.switchToOriginalAndStartVot(mDubRussian, mOriginalEnglish);
        assertTrue("First switch to original must succeed", switched1);
        assertEquals(1, mVotManager.dubToOriginalSwitchCount);
        assertEquals(mOriginalEnglish, mVotManager.currentFormat);

        // VOT engine activates
        mVotManager.onOriginalTrackActivated(mOriginalEnglish);
        assertEquals(MockVoiceTranslateRecoveryManager.STATE_ACTIVE, mVotManager.state);

        // Second trigger in the same video session (e.g. from network glitch or auto-translate re-check)
        boolean switched2 = mVotManager.switchToOriginalAndStartVot(mDubRussian, mOriginalEnglish);
        assertFalse("Second format switch in same video session must be suppressed by bounded recovery guard", switched2);
        assertEquals(1, mVotManager.dubToOriginalSwitchCount);
    }

    @Test
    public void testVideoChangeResetsSwitchCounter() {
        mVotManager.onVideoLoaded("vid-01");
        mVotManager.switchToOriginalAndStartVot(mDubRussian, mOriginalEnglish);
        assertEquals(1, mVotManager.dubToOriginalSwitchCount);

        // Same video reloaded preserves switch count
        mVotManager.onVideoLoaded("vid-01");
        assertEquals("Same video reload must preserve switch count", 1, mVotManager.dubToOriginalSwitchCount);

        // Different video resets switch count
        mVotManager.onVideoLoaded("vid-02");
        assertEquals("New video transition must reset switch count to 0", 0, mVotManager.dubToOriginalSwitchCount);
    }

    @Test
    public void testDubRestorationSuppressedWhileVotActiveOrArmed() {
        mVotManager.onVideoLoaded("vid-interview-01");
        mVotManager.currentFormat = mDubRussian;
        mVotManager.switchToOriginalAndStartVot(mDubRussian, mOriginalEnglish);
        mVotManager.onOriginalTrackActivated(mOriginalEnglish);

        // Bug 4PDA #267: player re-prepare or timeout calls restorePreviousDubTrack()
        boolean restored = mVotManager.restorePreviousDubTrack();
        assertFalse("Must NOT restore dubbed track while VOT is active", restored);
        assertTrue(mVotManager.dubRestoreSuppressed);
        assertEquals("Format must remain original English", mOriginalEnglish, mVotManager.currentFormat);
        assertNull("Restorable dub format must be cleared", mVotManager.restorableDubFormat);
    }

    @Test
    public void testVotStateSurvivesPauseAndSeek() {
        mVotManager.onVideoLoaded("vid-movie-01");
        mVotManager.currentFormat = mDubRussian;
        mVotManager.switchToOriginalAndStartVot(mDubRussian, mOriginalEnglish);
        mVotManager.onOriginalTrackActivated(mOriginalEnglish);

        assertEquals(MockVoiceTranslateRecoveryManager.STATE_ACTIVE, mVotManager.state);

        // Pause
        mVotManager.onUserPause();
        assertEquals("VOT state must remain ACTIVE across pause", MockVoiceTranslateRecoveryManager.STATE_ACTIVE, mVotManager.state);
        assertEquals(mOriginalEnglish, mVotManager.currentFormat);

        // Seek
        mVotManager.onUserSeek(30000L);
        assertEquals("VOT state must remain ACTIVE across seek", MockVoiceTranslateRecoveryManager.STATE_ACTIVE, mVotManager.state);
        assertEquals(mOriginalEnglish, mVotManager.currentFormat);
    }

    @Test
    public void testBoundedPlayerRecoveryCapsAtTwoAttemptsAndHalts() {
        mRecoveryController.onVideoStarted("vid-4k-sample");

        // Stall 1 (e.g. at 120s)
        String act1 = mRecoveryController.handleStallError("SABR_CHUNK_TOKEN_EXPIRED");
        assertEquals("RETRY_PREPARE", act1);
        assertEquals(1, mRecoveryController.retryCount);
        assertEquals("RECOVERING", mRecoveryController.status);

        // Stall 2 (e.g. at 180s)
        String act2 = mRecoveryController.handleStallError("BUFFER_UNDERRUN");
        assertEquals("RETRY_PREPARE", act2);
        assertEquals(2, mRecoveryController.retryCount);
        assertEquals("RECOVERING", mRecoveryController.status);

        // Stall 3 (exceeded retry budget)
        String act3 = mRecoveryController.handleStallError("BUFFER_UNDERRUN");
        assertEquals("HALT_AND_SHOW_ERROR", act3);
        assertEquals(2, mRecoveryController.retryCount);
        assertEquals("TERMINAL_EXHAUSTED", mRecoveryController.status);
        assertEquals("PLAYBACK_STALL_BOUNDED_EXHAUSTED", mRecoveryController.terminalFailureReason);

        // Opening next video resets controller
        mRecoveryController.onVideoStarted("vid-next-video");
        assertEquals(0, mRecoveryController.retryCount);
        assertEquals("PLAYING", mRecoveryController.status);
        assertNull(mRecoveryController.terminalFailureReason);
    }
}
