package com.liskovsoft.smartyoutubetv2.tv.ui.playback;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Looper;

import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowPackageManager;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PlaybackActivityLifecycleR204Test {

    public static class TestPlaybackActivity extends PlaybackActivity {
        int finishReallyCount = 0;
        boolean forceInPipMode = false;

        @Override
        public void finishReally() {
            finishReallyCount++;
            super.finishReally();
        }

        @Override
        public boolean isInPipMode() {
            return forceInPipMode || super.isInPipMode();
        }
    }

    private ActivityController<TestPlaybackActivity> controller;
    private TestPlaybackActivity activity;
    private ShadowActivity shadowActivity;
    private ShadowPackageManager shadowPackageManager;

    @Before
    public void setUp() {
        controller = Robolectric.buildActivity(TestPlaybackActivity.class).create().start().resume();
        activity = controller.get();
        shadowActivity = Shadows.shadowOf(activity);
        shadowPackageManager = Shadows.shadowOf(activity.getPackageManager());
        GeneralData.instance(activity).setPlayerExitShortcut(GeneralData.EXIT_SINGLE_BACK);
        PlayerData.instance(activity).setBackgroundMode(PlayerData.BACKGROUND_MODE_DEFAULT);
        PlayerTweaksData.instance(activity).setKeepFinishedActivityEnabled(false);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private boolean getIsFinishingPlayback() throws Exception {
        Field f = PlaybackActivity.class.getDeclaredField("mIsFinishingPlayback");
        f.setAccessible(true);
        AtomicBoolean flag = (AtomicBoolean) f.get(activity);
        return flag.get();
    }

    private void setPlaybackFragment(PlaybackFragment fragment) throws Exception {
        Field f = PlaybackActivity.class.getDeclaredField("mPlaybackFragment");
        f.setAccessible(true);
        f.set(activity, fragment);
    }

    @Test
    public void testDoubleBackTwoStepFinishLeavesLatchClearOnFirstPress() throws Exception {
        GeneralData.instance(activity).setPlayerExitShortcut(GeneralData.EXIT_DOUBLE_BACK);
        setPlaybackFragment(null);

        // 1st finish(): double-back arms exit without invoking finishPlaybackInternal()
        activity.finish();
        assertNull("1st double-back must not start parent view", shadowActivity.getNextStartedActivity());
        assertEquals(0, activity.finishReallyCount);
        assertFalse("1st double-back must not set mIsFinishingPlayback", getIsFinishingPlayback());

        // 2nd finish() within window executes finishPlaybackInternal() -> finishReally()
        activity.finish();
        assertEquals(1, activity.finishReallyCount);
        assertTrue(getIsFinishingPlayback());
    }

    @Test
    public void testUnsupportedPipEntersAudioOnlyAndResetsLatch() throws Exception {
        shadowPackageManager.setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, false);
        PlayerData.instance(activity).setBackgroundMode(PlayerData.BACKGROUND_MODE_PIP);

        final AtomicBoolean engineBlocked = new AtomicBoolean(false);
        final AtomicBoolean videoTrackEnabled = new AtomicBoolean(true);
        PlaybackFragment stubFragment = new PlaybackFragment() {
            @Override
            public void blockEngine(boolean block) {
                engineBlocked.set(block);
            }

            @Override
            public boolean isEngineBlocked() {
                return engineBlocked.get();
            }

            @Override
            public void setVideoTrackEnabled(boolean enabled) {
                videoTrackEnabled.set(enabled);
            }

            @Override
            public void setPlayWhenReady(boolean play) {
            }
        };
        setPlaybackFragment(stubFragment);

        activity.finish();
        assertTrue("Unsupported PiP must fall back to audio-only and block engine", engineBlocked.get());
        assertFalse("Unsupported PiP audio-only must disable video track", videoTrackEnabled.get());
        assertNotNull(shadowActivity.getNextStartedActivity());
        assertFalse("Unsupported PiP must reset mIsFinishingPlayback", getIsFinishingPlayback());
        assertEquals(0, activity.finishReallyCount);
    }

    @Test
    public void testSupportedPipEntersDoNotDestroyAndResetsLatch() throws Exception {
        shadowPackageManager.setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true);
        PlayerData.instance(activity).setBackgroundMode(PlayerData.BACKGROUND_MODE_PIP);

        final AtomicBoolean engineBlocked = new AtomicBoolean(false);
        final AtomicBoolean videoTrackDisabled = new AtomicBoolean(false);
        PlaybackFragment stubFragment = new PlaybackFragment() {
            @Override
            public void blockEngine(boolean block) {
                engineBlocked.set(block);
            }

            @Override
            public boolean isEngineBlocked() {
                return engineBlocked.get();
            }

            @Override
            public void setVideoTrackEnabled(boolean enabled) {
                if (!enabled) videoTrackDisabled.set(true);
            }
        };
        setPlaybackFragment(stubFragment);

        activity.finish();
        assertTrue("Supported PiP must enter doNotDestroy() and blockEngine(true)", engineBlocked.get());
        assertFalse("Supported PiP must NOT enter audio-only mode", videoTrackDisabled.get());
        assertNotNull(shadowActivity.getNextStartedActivity());
        assertFalse("Supported PiP must reset mIsFinishingPlayback", getIsFinishingPlayback());
        assertEquals(0, activity.finishReallyCount);

        // Subsequent finish() on same instance must also succeed
        activity.finish();
        assertNotNull(shadowActivity.getNextStartedActivity());
        assertFalse(getIsFinishingPlayback());
    }

    @Test
    public void testSkipPipBypassesBackgroundAndCallsFinishReally() throws Exception {
        GeneralData.instance(activity).setBackgroundPlaybackShortcut(GeneralData.BACKGROUND_PLAYBACK_SHORTCUT_HOME);
        PlayerData.instance(activity).setBackgroundMode(PlayerData.BACKGROUND_MODE_SOUND);
        setPlaybackFragment(null);

        Field backField = com.liskovsoft.smartyoutubetv2.common.misc.MotherActivity.class
                .getDeclaredField("mIsBackPressed");
        backField.setAccessible(true);
        backField.setBoolean(activity, true);

        activity.finish();
        assertEquals("skipPip() must bypass sound/doNotDestroy and call finishReally()", 1, activity.finishReallyCount);
        assertTrue(getIsFinishingPlayback());
    }

    @Test
    public void testOnResumeClearsLatchAfterCleanupException() throws Exception {
        PlayerTweaksData.instance(activity).setKeepFinishedActivityEnabled(true);
        final AtomicInteger releaseAttempts = new AtomicInteger(0);
        PlaybackFragment throwingThenHealthyFragment = new PlaybackFragment() {
            @Override
            public void blockEngine(boolean block) {
            }

            @Override
            public boolean isEngineBlocked() {
                return false;
            }

            @Override
            public void setMediaSessionReleaseReason(String reason) {
            }

            @Override
            public void maybeReleasePlayer() {
                if (releaseAttempts.incrementAndGet() == 1) {
                    throw new RuntimeException("Simulated cleanup failure");
                }
            }
        };
        setPlaybackFragment(throwingThenHealthyFragment);

        try {
            activity.finish();
        } catch (RuntimeException expected) {
            // Expected from first maybeReleasePlayer()
        }
        assertTrue("Without try/finally, latch remains true immediately after exception", getIsFinishingPlayback());

        // onResume() recovers the latch so subsequent finish() succeeds
        controller.resume();
        assertFalse("onResume() must clear stuck mIsFinishingPlayback", getIsFinishingPlayback());

        activity.finish();
        assertEquals(2, releaseAttempts.get());
        assertNotNull(shadowActivity.getNextStartedActivity());
        assertFalse(getIsFinishingPlayback());
    }
}
