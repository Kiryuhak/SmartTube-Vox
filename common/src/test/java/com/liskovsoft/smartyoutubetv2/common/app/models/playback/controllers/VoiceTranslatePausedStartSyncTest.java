package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;
import android.os.Looper;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotPlaybackAdapter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * R246 vNext.74: Verifies that initial paused activation schedules periodic sync
 * so Media3 seek-rebound dub sessions resume instead of stalling at 0ms.
 */
@RunWith(RobolectricTestRunner.class)
public class VoiceTranslatePausedStartSyncTest {

    private Context mContext;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        AppPrefs.unhold();
    }

    @After
    public void tearDown() {
        AppPrefs.unhold();
    }

    private static VoiceTranslateController createController(Context context, long positionMs, AtomicInteger setPositionCalls) {
        Video video = new Video();
        video.videoId = "qa_sync_test";
        PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getVideo":
                            return video;
                        case "getPositionMs":
                            return positionMs;
                        case "getDurationMs":
                            return 18000L;
                        case "setPositionMs":
                            setPositionCalls.incrementAndGet();
                            return null;
                        case "isPlaying":
                        case "getPlayWhenReady":
                            return true;
                        case "getVolume":
                        case "getSpeed":
                            return 1.0f;
                        default:
                            Class<?> ret = method.getReturnType();
                            if (ret == boolean.class) return false;
                            if (ret == int.class) return 0;
                            if (ret == long.class) return 0L;
                            if (ret == float.class) return 0f;
                            return null;
                    }
                }
        );

        return new VoiceTranslateController() {
            @Override
            public Context getContext() {
                return context;
            }

            @Override
            public PlaybackView getPlayer() {
                return player;
            }
        };
    }

    @Test
    public void pausedInitialActivation_schedulesPeriodicSyncRunnable() throws Exception {
        AtomicInteger setPositionCalls = new AtomicInteger(0);
        VoiceTranslateController controller = createController(mContext, 2000L, setPositionCalls);

        Field activeField = VoiceTranslateController.class.getDeclaredField("mIsNewBackendActive");
        activeField.setAccessible(true);
        activeField.setBoolean(controller, true);

        Field genField = VoiceTranslateController.class.getDeclaredField("mNewBackendGenerationId");
        genField.setAccessible(true);
        genField.setLong(controller, 2L);

        Field startedField = VoiceTranslateController.class.getDeclaredField("mNewBackendPlaybackStarted");
        startedField.setAccessible(true);
        startedField.setBoolean(controller, false);

        Field listenerField = VoiceTranslateController.class.getDeclaredField("mNewBackendPlaybackListener");
        listenerField.setAccessible(true);
        YandexVotPlaybackAdapter.PlaybackStateListener listener =
                (YandexVotPlaybackAdapter.PlaybackStateListener) listenerField.get(controller);

        Field syncField = VoiceTranslateController.class.getDeclaredField("mSyncRunnable");
        syncField.setAccessible(true);
        Runnable syncRunnable = (Runnable) syncField.get(controller);

        listener.onPlaybackPaused(2L);

        ShadowLooper shadowLooper = Shadows.shadowOf(Looper.getMainLooper());
        shadowLooper.idle();
        assertTrue("Expected mSyncRunnable to be scheduled after paused initial activation",
                !shadowLooper.getNextScheduledTaskTime().isZero());
        // Verify mState became STATE_ACTIVE (2)
        Field stateField = VoiceTranslateController.class.getDeclaredField("mState");
        stateField.setAccessible(true);
        assertEquals(2, stateField.getInt(controller));
    }

    @Test
    public void debugOfflineReactivation_preservesCurrentPositionAsRequestStart() throws Exception {
        AtomicInteger setPositionCalls = new AtomicInteger(0);
        VoiceTranslateController controller = createController(mContext, 5872L, setPositionCalls);

        // Simulate gen2 start after disarmQuiet() left mRequestStartPositionMs=0
        controller.startDebugOfflineVotSpeechSync("file:///tmp/nonexistent_dub.wav");
        long resolved = controller.determineInitialPlaybackPosition();

        assertEquals(5872L, resolved);
        assertEquals("Should not rewind main video to 0ms on gen2 reactivation", 0, setPositionCalls.get());
    }
}
