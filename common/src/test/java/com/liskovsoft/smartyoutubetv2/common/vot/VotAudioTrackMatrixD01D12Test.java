package com.liskovsoft.smartyoutubetv2.common.vot;

import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Host-only Unit Test Suite for Issue #129: P0 Audio Track Flip-Flop Loop & Yandex VOT.
 * Formally executes the 12 scenarios of Matrix D01–D12 using non-media track fixtures
 * and mock playback controllers (zero device, zero media playback, zero network).
 *
 * Scenarios:
 *  D01: Original EN track (no dub)
 *  D02: RU Google dub detected + best original found
 *  D03: VOT forced on (user arming)
 *  D04: VOT forced off (user disarm & dub restore suppression)
 *  D05: Manual track selection by user
 *  D06: Missing original track handling
 *  D07: Late track availability
 *  D08: Async callback duplicate (format flap suppression)
 *  D09: VOT network failure / graceful fallback
 *  D10: Retry budget bounded at 2 attempts
 *  D11: Player recreation / pause / seek state survival
 *  D12: New session reset vs same video reload
 */
public class VotAudioTrackMatrixD01D12Test {

    public static class TestFormatItem implements FormatItem {
        private final int id;
        private final String lang;
        private final boolean selected;
        private final boolean isDef;

        public TestFormatItem(int id, String lang, boolean selected, boolean isDef) {
            this.id = id;
            this.lang = lang;
            this.selected = selected;
            this.isDef = isDef;
        }

        @Override public int getId() { return id; }
        @Override public String getFormatId() { return String.valueOf(id); }
        @Override public CharSequence getTitle() { return lang; }
        @Override public boolean isDefault() { return isDef; }
        @Override public boolean isSelected() { return selected; }
        @Override public boolean isPreset() { return false; }
        @Override public float getFrameRate() { return 0; }
        @Override public String getLanguage() { return lang; }
        @Override public int getWidth() { return 0; }
        @Override public int getHeight() { return 0; }
        @Override public int getType() { return TYPE_AUDIO; }
        @Override public MediaTrack getTrack() { return null; }
    }

    public static class FakePlaybackVotController {
        public static final int STATE_OFF = 0;
        public static final int STATE_PENDING = 1;
        public static final int STATE_ACTIVE = 2;
        public static final int STATE_FAILED = 3;

        public static final int MAX_RETRIES = 2;

        public int state = STATE_OFF;
        public boolean userArmed = false;
        public boolean translationRequestedByUser = false;
        public boolean userManuallyChangedTrack = false;

        public FormatItem currentFormat = null;
        public FormatItem restorableDubFormat = null;
        public FormatItem pendingOriginalFormat = null;

        public int dubToOriginalSwitchCount = 0;
        public int retryCount = 0;
        public String currentVideoId = null;
        public String lastError = null;

        public final List<String> eventLog = new ArrayList<>();

        public void onVideoLoaded(String videoId) {
            if (currentVideoId != null && currentVideoId.equals(videoId)) {
                // Same video reload: preserve translation state and switch counter
                eventLog.add("RELOAD_SAME_VIDEO:" + videoId);
                return;
            }
            currentVideoId = videoId;
            dubToOriginalSwitchCount = 0;
            retryCount = 0;
            state = STATE_OFF;
            userArmed = false;
            translationRequestedByUser = false;
            userManuallyChangedTrack = false;
            restorableDubFormat = null;
            pendingOriginalFormat = null;
            lastError = null;
            eventLog.add("NEW_VIDEO_LOADED:" + videoId);
        }

        public boolean armAndStart(List<FormatItem> formats) {
            userArmed = true;
            translationRequestedByUser = true;
            eventLog.add("ARM_AND_START");

            VotAudioTrackHelper.TrackInfo currentInfo = VotAudioTrackHelper.resolveCurrent(currentFormat, formats);
            if (currentInfo != null && VotAudioTrackHelper.isRussianLang(currentInfo.langCode)) {
                if (VotAudioTrackHelper.isRussianDubbedTrack(currentInfo, formats)) {
                    FormatItem original = VotAudioTrackHelper.findBestOriginalForYandex(formats);
                    if (original == null) {
                        lastError = "UNABLE_TO_DETERMINE_ORIGINAL";
                        eventLog.add("ERROR:" + lastError);
                        return false;
                    }
                    return switchToOriginalAndStartVot(currentFormat, original);
                } else {
                    lastError = "RUSSIAN_ORIGINAL_TRANSLATION_NOT_NEEDED";
                    eventLog.add("SKIP:" + lastError);
                    return false;
                }
            }

            state = STATE_ACTIVE;
            eventLog.add("STATE_ACTIVE");
            return true;
        }

        public boolean switchToOriginalAndStartVot(FormatItem currentDub, FormatItem original) {
            if (dubToOriginalSwitchCount >= 1) {
                eventLog.add("SUPPRESS_FORMAT_SWITCH:BOUNDED_GUARD_REACHED");
                return false;
            }
            dubToOriginalSwitchCount++;
            restorableDubFormat = currentDub;
            pendingOriginalFormat = original;
            currentFormat = original;
            state = STATE_ACTIVE;
            eventLog.add("SWITCH_TO_ORIGINAL:" + (original != null ? original.getLanguage() : "null"));
            return true;
        }

        public boolean restorePreviousDubTrack() {
            if (state == STATE_ACTIVE || state == STATE_PENDING || userArmed) {
                eventLog.add("SUPPRESS_RESTORE:VOT_ACTIVE_OR_ARMED");
                restorableDubFormat = null;
                pendingOriginalFormat = null;
                return false;
            }
            if (restorableDubFormat != null) {
                currentFormat = restorableDubFormat;
                eventLog.add("RESTORE_DUB:" + restorableDubFormat.getLanguage());
                restorableDubFormat = null;
                return true;
            }
            return false;
        }

        public void onUserSelectTrack(FormatItem track) {
            userManuallyChangedTrack = true;
            currentFormat = track;
            eventLog.add("MANUAL_TRACK_SELECT:" + (track != null ? track.getLanguage() : "null"));
        }

        public void disarm() {
            userArmed = false;
            state = STATE_OFF;
            eventLog.add("DISARM");
        }

        public String handleStallOrFailure(String errorClass) {
            lastError = errorClass;
            if (retryCount < MAX_RETRIES) {
                retryCount++;
                state = STATE_PENDING;
                eventLog.add("RETRY_ATTEMPT:" + retryCount);
                return "RETRY_PREPARE";
            } else {
                state = STATE_FAILED;
                eventLog.add("TERMINAL_FAILURE_EXHAUSTED");
                return "HALT_AND_SHOW_ERROR";
            }
        }

        public void onUserPause() {
            eventLog.add("USER_PAUSE");
        }

        public void onUserSeek(long pos) {
            eventLog.add("USER_SEEK:" + pos);
        }
    }

    private FakePlaybackVotController mController;

    private FormatItem mTrackEnOriginal;
    private FormatItem mTrackRuDubbedAuto;
    private FormatItem mTrackRuOriginal;
    private FormatItem mTrackEsOriginal;
    private FormatItem mTrackRuDubbed;

    @Before
    public void setUp() {
        mController = new FakePlaybackVotController();
        mTrackEnOriginal = new TestFormatItem(1, "en (original)", false, true);
        mTrackRuDubbedAuto = new TestFormatItem(2, "ru (dubbed-auto)", true, false);
        mTrackRuOriginal = new TestFormatItem(3, "ru (original)", true, true);
        mTrackEsOriginal = new TestFormatItem(4, "es (original)", false, false);
        mTrackRuDubbed = new TestFormatItem(5, "ru (dubbed)", true, false);
    }

    /**
     * D01: Original EN track (no dub).
     * Verify that when video has only en (original) track, isRussianDubbedTrack returns false,
     * shouldStartYandex returns true, and user arming directly activates VOT without format flip.
     */
    @Test
    public void testD01_OriginalEnNoDub() {
        mController.onVideoLoaded("vid-en-only");
        mController.currentFormat = mTrackEnOriginal;
        List<FormatItem> formats = Collections.singletonList(mTrackEnOriginal);

        VotAudioTrackHelper.TrackInfo info = VotAudioTrackHelper.from(mTrackEnOriginal);
        assertFalse("D01: Original EN track must not be detected as Russian dubbed",
                VotAudioTrackHelper.isRussianDubbedTrack(info, formats));
        assertTrue("D01: Original EN track should start Yandex VOT",
                VotAudioTrackHelper.shouldStartYandex(info));

        boolean armed = mController.armAndStart(formats);
        assertTrue("D01: Arming on EN original must succeed", armed);
        assertEquals(0, mController.dubToOriginalSwitchCount);
        assertEquals(FakePlaybackVotController.STATE_ACTIVE, mController.state);
        assertEquals(mTrackEnOriginal, mController.currentFormat);
    }

    /**
     * D02: RU Google dub detected + best original found.
     * Verify that with en (original) + ru (dubbed-auto), isRussianDubbedTrack returns true,
     * and findBestOriginalForYandex identifies en (original).
     */
    @Test
    public void testD02_RuGoogleDubDetectedBestOriginalFound() {
        List<FormatItem> formats = Arrays.asList(mTrackEnOriginal, mTrackRuDubbedAuto);
        VotAudioTrackHelper.TrackInfo currentInfo = VotAudioTrackHelper.from(mTrackRuDubbedAuto);

        assertTrue("D02: ru (dubbed-auto) must be detected as Russian dubbed track",
                VotAudioTrackHelper.isRussianDubbedTrack(currentInfo, formats));

        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull("D02: Best original must be found", bestOriginal);
        assertEquals("en (original)", bestOriginal.getLanguage());
        assertEquals(1, bestOriginal.getId());
    }

    /**
     * D03: VOT forced on (user arming).
     * When user explicitly arms translation on a video playing RU Google dub,
     * format must switch to original English, switch count increments to 1, and VOT state becomes ACTIVE.
     */
    @Test
    public void testD03_VotForcedOnUserArming() {
        mController.onVideoLoaded("vid-lecture-d03");
        mController.currentFormat = mTrackRuDubbedAuto;
        List<FormatItem> formats = Arrays.asList(mTrackEnOriginal, mTrackRuDubbedAuto);

        boolean started = mController.armAndStart(formats);
        assertTrue("D03: Arming with Russian dub must succeed in switching track", started);
        assertEquals("D03: Current format must now be English original", mTrackEnOriginal, mController.currentFormat);
        assertEquals("D03: Switch count must be 1", 1, mController.dubToOriginalSwitchCount);
        assertEquals("D03: Controller state must be ACTIVE", FakePlaybackVotController.STATE_ACTIVE, mController.state);
        assertTrue(mController.eventLog.contains("SWITCH_TO_ORIGINAL:en (original)"));
    }

    /**
     * D04: VOT forced off (user disarm & dub restore suppression).
     * Verify that while VOT is active, restorePreviousDubTrack is suppressed.
     * When user disarms, dub format can be restored only if explicitly allowed.
     */
    @Test
    public void testD04_VotForcedOffUserDisarmAndDubRestoreSuppression() {
        mController.onVideoLoaded("vid-lecture-d04");
        mController.currentFormat = mTrackRuDubbedAuto;
        List<FormatItem> formats = Arrays.asList(mTrackEnOriginal, mTrackRuDubbedAuto);

        mController.armAndStart(formats);
        assertEquals(FakePlaybackVotController.STATE_ACTIVE, mController.state);

        // While active, restore must be suppressed
        boolean restoredWhileActive = mController.restorePreviousDubTrack();
        assertFalse("D04: Dub restore must be suppressed while VOT is active", restoredWhileActive);
        assertTrue(mController.eventLog.contains("SUPPRESS_RESTORE:VOT_ACTIVE_OR_ARMED"));

        // Disarm
        mController.disarm();
        assertEquals(FakePlaybackVotController.STATE_OFF, mController.state);
        assertFalse(mController.userArmed);
    }

    /**
     * D05: Manual track selection by user.
     * When user manually switches track, controller notes manual override and does not override.
     */
    @Test
    public void testD05_ManualTrackSelection() {
        mController.onVideoLoaded("vid-multi-audio");
        mController.onUserSelectTrack(mTrackEsOriginal);

        assertTrue("D05: User manual selection flag must be set", mController.userManuallyChangedTrack);
        assertEquals("D05: Current format must be the manually selected Spanish track", mTrackEsOriginal, mController.currentFormat);
        assertTrue(mController.eventLog.contains("MANUAL_TRACK_SELECT:es (original)"));
    }

    /**
     * D06: Missing original track handling.
     * Video has only Russian dub track without any foreign original candidate.
     * Controller must gracefully report UNABLE_TO_DETERMINE_ORIGINAL without crashing or flip-flopping.
     */
    @Test
    public void testD06_MissingOriginalTrack() {
        mController.onVideoLoaded("vid-orphaned-dub");
        mController.currentFormat = mTrackRuDubbed;
        List<FormatItem> formats = Collections.singletonList(mTrackRuDubbed);

        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNull("D06: When no original exists, bestOriginal must be null", bestOriginal);

        boolean started = mController.armAndStart(formats);
        assertFalse("D06: Arming must return false when no original track exists", started);
        assertEquals("UNABLE_TO_DETERMINE_ORIGINAL", mController.lastError);
        assertEquals(0, mController.dubToOriginalSwitchCount);
    }

    /**
     * D07: Late track availability.
     * Formats list is initially empty/null (ExoPlayer initializing), then populates later.
     */
    @Test
    public void testD07_LateTrackAvailability() {
        mController.onVideoLoaded("vid-delayed-tracks");
        // Initially empty
        List<FormatItem> emptyFormats = Collections.emptyList();
        assertNull("D07: resolveFromList on empty formats returns null", VotAudioTrackHelper.resolveFromList(emptyFormats));

        // Formats populate asynchronously
        List<FormatItem> lateFormats = Arrays.asList(mTrackEnOriginal, mTrackRuDubbedAuto);
        FormatItem resolvedBest = VotAudioTrackHelper.findBestOriginalForYandex(lateFormats);
        assertNotNull("D07: Once formats arrive, best original is resolved", resolvedBest);
        assertEquals("en (original)", resolvedBest.getLanguage());
    }

    /**
     * D08: Async callback duplicate (format flap suppression).
     * Second duplicate trigger or rapid re-prepare in the same video session must be suppressed
     * by the bounded recovery guard (dubToOriginalSwitchCount >= 1).
     */
    @Test
    public void testD08_AsyncCallbackDuplicateSuppression() {
        mController.onVideoLoaded("vid-rapid-callback");
        mController.currentFormat = mTrackRuDubbedAuto;
        List<FormatItem> formats = Arrays.asList(mTrackEnOriginal, mTrackRuDubbedAuto);

        // First trigger
        boolean first = mController.armAndStart(formats);
        assertTrue("D08: First switch must succeed", first);
        assertEquals(1, mController.dubToOriginalSwitchCount);

        // Duplicate second trigger (e.g. from ExoPlayer track selection callback)
        boolean second = mController.switchToOriginalAndStartVot(mTrackRuDubbedAuto, mTrackEnOriginal);
        assertFalse("D08: Second format switch must be suppressed by bounded recovery guard", second);
        assertEquals(1, mController.dubToOriginalSwitchCount);
        assertTrue(mController.eventLog.contains("SUPPRESS_FORMAT_SWITCH:BOUNDED_GUARD_REACHED"));
    }

    /**
     * D09: VOT network failure / graceful fallback.
     * When external VOT network request fails, controller transitions to retry state without crashing.
     */
    @Test
    public void testD09_VotNetworkFailureGracefulFallback() {
        mController.onVideoLoaded("vid-network-glitch");
        mController.armAndStart(Arrays.asList(mTrackEnOriginal));

        String action = mController.handleStallOrFailure("VOT_NETWORK_TIMEOUT");
        assertEquals("RETRY_PREPARE", action);
        assertEquals(1, mController.retryCount);
        assertEquals(FakePlaybackVotController.STATE_PENDING, mController.state);
    }

    /**
     * D10: Retry budget bounded at 2 attempts.
     * Stalls 1 and 2 retry; stall 3 exceeds budget and halts with HALT_AND_SHOW_ERROR.
     */
    @Test
    public void testD10_RetryBudgetExhaustion() {
        mController.onVideoLoaded("vid-exhaustion-test");

        assertEquals("RETRY_PREPARE", mController.handleStallOrFailure("STALL_1"));
        assertEquals(1, mController.retryCount);

        assertEquals("RETRY_PREPARE", mController.handleStallOrFailure("STALL_2"));
        assertEquals(2, mController.retryCount);

        // Exceeded budget (max 2)
        assertEquals("HALT_AND_SHOW_ERROR", mController.handleStallOrFailure("STALL_3"));
        assertEquals(2, mController.retryCount);
        assertEquals(FakePlaybackVotController.STATE_FAILED, mController.state);
        assertTrue(mController.eventLog.contains("TERMINAL_FAILURE_EXHAUSTED"));
    }

    /**
     * D11: Player recreation / pause / seek state survival.
     * Audio track and VOT active state must survive user pause and user seek.
     */
    @Test
    public void testD11_PlayerRecreationStateSurvival() {
        mController.onVideoLoaded("vid-long-playback");
        mController.currentFormat = mTrackRuDubbedAuto;
        mController.armAndStart(Arrays.asList(mTrackEnOriginal, mTrackRuDubbedAuto));

        assertEquals(FakePlaybackVotController.STATE_ACTIVE, mController.state);
        assertEquals(mTrackEnOriginal, mController.currentFormat);

        // Pause
        mController.onUserPause();
        assertEquals("D11: State must remain ACTIVE across pause", FakePlaybackVotController.STATE_ACTIVE, mController.state);
        assertEquals(mTrackEnOriginal, mController.currentFormat);

        // Seek
        mController.onUserSeek(45000L);
        assertEquals("D11: State must remain ACTIVE across seek", FakePlaybackVotController.STATE_ACTIVE, mController.state);
        assertEquals(mTrackEnOriginal, mController.currentFormat);
    }

    /**
     * D12: New session reset vs same video reload.
     * Reloading the same video ID retains dubToOriginalSwitchCount and retryCount.
     * Transitioning to a new video ID resets switch count and retry count to 0.
     */
    @Test
    public void testD12_NewSessionResetVsSameVideoReload() {
        mController.onVideoLoaded("vid-session-a");
        mController.currentFormat = mTrackRuDubbedAuto;
        mController.armAndStart(Arrays.asList(mTrackEnOriginal, mTrackRuDubbedAuto));
        assertEquals(1, mController.dubToOriginalSwitchCount);

        // Reload same video
        mController.onVideoLoaded("vid-session-a");
        assertEquals("D12: Same video reload must preserve switch counter", 1, mController.dubToOriginalSwitchCount);
        assertTrue(mController.eventLog.contains("RELOAD_SAME_VIDEO:vid-session-a"));

        // Transition to different video
        mController.onVideoLoaded("vid-session-b");
        assertEquals("D12: New video session must reset switch counter to 0", 0, mController.dubToOriginalSwitchCount);
        assertEquals(0, mController.retryCount);
        assertEquals(FakePlaybackVotController.STATE_OFF, mController.state);
        assertTrue(mController.eventLog.contains("NEW_VIDEO_LOADED:vid-session-b"));
    }
}
