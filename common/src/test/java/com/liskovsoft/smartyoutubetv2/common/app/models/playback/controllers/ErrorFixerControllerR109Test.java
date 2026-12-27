package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerRecoveryController;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerRecoveryState;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

@RunWith(RobolectricTestRunner.class)
public class ErrorFixerControllerR109Test {

    private PlaybackView createFakeView(AtomicBoolean isPlaying, long posMs) {
        return (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("isPlaying".equals(name) || "getPlayWhenReady".equals(name)) return isPlaying.get();
                    if ("getPositionMs".equals(name)) return posMs;
                    if ("getDurationMs".equals(name)) return 635_000L;
                    if ("getBufferedPositionMs".equals(name)) return 30_000L;
                    if ("getUnthrownError".equals(name)) return null;
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) return false;
                    if (ret == int.class) return 0;
                    if (ret == long.class) return 0L;
                    if (ret == float.class) return 1.0f;
                    return null;
                }
        );
    }

    @Test
    public void onSeekEnd_whilePlaying_doesNotTriggerRestartEngineAfter20s() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicBoolean isPlaying = new AtomicBoolean(true);
        AtomicInteger reloadCount = new AtomicInteger(0);
        AtomicInteger restartCount = new AtomicInteger(0);
        PlaybackView view = createFakeView(isPlaying, 19997L);

        VideoLoaderController fakeLoader = new VideoLoaderController() {
            @Override public void reloadVideo() { reloadCount.incrementAndGet(); }
            @Override public void restartEngine() { restartCount.incrementAndGet(); }
        };

        ErrorFixerController controller = new ErrorFixerController() {
            @Override public Context getContext() { return context; }
            @Override public PlaybackView getPlayer() { return view; }
            @Override public PlayerTweaksData getPlayerTweaksData() { return PlayerTweaksData.instance(context); }
            @Override public Video getVideo() {
                Video v = new Video();
                v.videoId = "aqz-KE-bpKQ";
                return v;
            }
        };

        Field vlcField = ErrorFixerController.class.getDeclaredField("mVideoLoaderController");
        vlcField.setAccessible(true);
        vlcField.set(controller, fakeLoader);

        controller.onInit();
        controller.onPlay();
        controller.onSeekEnd();
        controller.onTickle();

        ShadowLooper.idleMainLooper(21, TimeUnit.SECONDS);

        assertEquals("Healthy playing stream must NOT trigger restartEngine() after onSeekEnd()", 0, restartCount.get());
        assertEquals("Healthy playing stream must NOT trigger reloadVideo() after onSeekEnd()", 0, reloadCount.get());
    }

    @Test
    public void runEngineErrorAction_inTerminalFailedState_doesNotFallThroughToReloadOrRestart() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicInteger reloadCount = new AtomicInteger(0);
        AtomicInteger restartCount = new AtomicInteger(0);
        PlaybackView view = createFakeView(new AtomicBoolean(false), 5_000L);

        VideoLoaderController fakeLoader = new VideoLoaderController() {
            @Override public void reloadVideo() { reloadCount.incrementAndGet(); }
            @Override public void restartEngine() { restartCount.incrementAndGet(); }
        };

        ErrorFixerController controller = new ErrorFixerController() {
            @Override public Context getContext() { return context; }
            @Override public PlaybackView getPlayer() { return view; }
            @Override public PlayerTweaksData getPlayerTweaksData() { return PlayerTweaksData.instance(context); }
            @Override public Video getVideo() {
                Video v = new Video();
                v.videoId = "test_vid";
                return v;
            }
        };

        Field vlcField = ErrorFixerController.class.getDeclaredField("mVideoLoaderController");
        vlcField.setAccessible(true);
        vlcField.set(controller, fakeLoader);

        controller.onInit();

        Field rcField = ErrorFixerController.class.getDeclaredField("mRecoveryController");
        rcField.setAccessible(true);
        VoxPlayerRecoveryController rc = (VoxPlayerRecoveryController) rcField.get(controller);
        Field stateField = VoxPlayerRecoveryController.class.getDeclaredField("currentState");
        stateField.setAccessible(true);
        stateField.set(rc, VoxPlayerRecoveryState.FAILED);

        Method runErr = ErrorFixerController.class.getDeclaredMethod("runEngineErrorAction", int.class, int.class, Throwable.class);
        runErr.setAccessible(true);
        runErr.invoke(controller, PlayerEventListener.ERROR_TYPE_SOURCE, PlayerEventListener.RENDERER_INDEX_UNKNOWN,
                new java.io.IOException("Response code: 403"));

        assertEquals("Terminal FAILED state must not fall through to reloadVideo()", 0, reloadCount.get());
        assertEquals("Terminal FAILED state must not fall through to restartEngine()", 0, restartCount.get());
        assertFalse(rc.handlePlayerError(new java.io.IOException("Response code: 403"), 5_000L, true));
    }
}
