package com.liskovsoft.smartyoutubetv2.tv.ui.playback;

import android.content.Intent;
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

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PlaybackActivityLifecycleR203Test {

    public static class TestPlaybackActivity extends PlaybackActivity {
        int finishReallyCount = 0;
        boolean simulateReentrantFinishDuringParentView = false;

        @Override
        public void finishReally() {
            finishReallyCount++;
            super.finishReally();
        }
    }

    private ActivityController<TestPlaybackActivity> controller;
    private TestPlaybackActivity activity;
    private ShadowActivity shadowActivity;

    @Before
    public void setUp() {
        controller = Robolectric.buildActivity(TestPlaybackActivity.class).create().start().resume();
        activity = controller.get();
        shadowActivity = Shadows.shadowOf(activity);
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
    public void testDoNotDestroyRetainedBranchAllowsSubsequentFinishBeforeAndAfterResume() throws Exception {
        PlaybackFragment stubFragment = new PlaybackFragment() {
            private boolean blocked = true;

            @Override
            public void blockEngine(boolean block) {
                blocked = block;
            }

            @Override
            public boolean isEngineBlocked() {
                return blocked;
            }
        };
        setPlaybackFragment(stubFragment);

        // 1st finish() enters doNotDestroy() && !skipPip()
        activity.finish();
        Intent firstNav = shadowActivity.getNextStartedActivity();
        assertNotNull("First finish() in doNotDestroy branch must navigate to parent view", firstNav);
        assertFalse("mIsFinishingPlayback must be reset after doNotDestroy() branch", getIsFinishingPlayback());

        // 2nd finish() without onResume() must NOT be silently dropped
        activity.finish();
        Intent secondNav = shadowActivity.getNextStartedActivity();
        assertNotNull("Second finish() in doNotDestroy branch must not be blocked by sticky mIsFinishingPlayback", secondNav);
        assertFalse(getIsFinishingPlayback());

        // 3rd finish() after onResume() must also succeed
        controller.resume();
        activity.finish();
        Intent thirdNav = shadowActivity.getNextStartedActivity();
        assertNotNull("finish() after onResume() must navigate to parent view", thirdNav);
        assertEquals(0, activity.finishReallyCount);
    }

    @Test
    public void testKeepFinishedActivityBranchAllowsSubsequentFinishBeforeAndAfterResume() throws Exception {
        PlayerTweaksData.instance(activity).setKeepFinishedActivityEnabled(true);
        final AtomicInteger releaseCalls = new AtomicInteger(0);
        PlaybackFragment stubFragment = new PlaybackFragment() {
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
                releaseCalls.incrementAndGet();
            }
        };
        setPlaybackFragment(stubFragment);

        // 1st finish() enters isKeepFinishedActivityEnabled()
        activity.finish();
        assertNotNull("First finish() in keepFinishedActivity branch must navigate to parent view",
                shadowActivity.getNextStartedActivity());
        assertEquals(1, releaseCalls.get());
        assertFalse("mIsFinishingPlayback must be reset after keepFinishedActivity branch", getIsFinishingPlayback());

        // 2nd finish() without onResume() must also execute
        activity.finish();
        assertNotNull("Second finish() in keepFinishedActivity branch must not be blocked by sticky flag",
                shadowActivity.getNextStartedActivity());
        assertEquals(2, releaseCalls.get());
        assertFalse(getIsFinishingPlayback());

        // 3rd finish() after onResume()
        controller.resume();
        activity.finish();
        assertNotNull(shadowActivity.getNextStartedActivity());
        assertEquals(3, releaseCalls.get());
        assertEquals(0, activity.finishReallyCount);
    }

    @Test
    public void testReentrantFinishDuringCleanupIsSuppressed() throws Exception {
        PlayerTweaksData.instance(activity).setKeepFinishedActivityEnabled(true);
        final AtomicInteger releaseCalls = new AtomicInteger(0);
        PlaybackFragment reentrantFragment = new PlaybackFragment() {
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
                releaseCalls.incrementAndGet();
                // Simulate reentrant finish() while cleanup is still in progress:
                activity.finish();
            }
        };
        setPlaybackFragment(reentrantFragment);

        activity.finish();
        assertEquals("Reentrant finish() during maybeReleasePlayer() must be suppressed", 1, releaseCalls.get());
        assertFalse("Flag must be reset once outer finishPlaybackInternal() completes", getIsFinishingPlayback());
    }

    @Test
    public void testNormalFinishCallsFinishReallyAndKeepsGuard() throws Exception {
        PlayerTweaksData.instance(activity).setKeepFinishedActivityEnabled(false);
        setPlaybackFragment(null);

        activity.finish();
        assertEquals(1, activity.finishReallyCount);
        assertTrue("Normal finishReally() keeps mIsFinishingPlayback set", getIsFinishingPlayback());

        // Subsequent finish() must be skipped
        activity.finish();
        assertEquals(1, activity.finishReallyCount);
    }

    @Test
    public void testSoundAndUnsupportedPipFallbackResetsFlag() throws Exception {
        PlayerData.instance(activity).setBackgroundMode(PlayerData.BACKGROUND_MODE_SOUND);
        setPlaybackFragment(null);

        activity.finish();
        assertNotNull(shadowActivity.getNextStartedActivity());
        assertFalse(getIsFinishingPlayback());
        assertEquals(0, activity.finishReallyCount);
    }
}
