package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.misc.BufferingDetector;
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
public class ErrorFixerControllerR110Test {

    private static PlaybackView createPlayerProxy(
            AtomicInteger setPositionCalls,
            boolean playWhenReady,
            boolean isPlaying,
            long posMs
    ) {
        return (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "setPositionMs":
                            setPositionCalls.incrementAndGet();
                            return null;
                        case "getPlayWhenReady":
                            return playWhenReady;
                        case "isPlaying":
                            return isPlaying;
                        case "getPositionMs":
                            return posMs;
                        case "getBufferedPositionMs":
                            return posMs;
                        case "getDurationMs":
                            return 300_000L;
                        case "isEmbed":
                            return false;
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
    }

    @Test
    public void sourceRefreshAndEngineSwitch_doNotCallSetPositionMsOrResetRecoveryCounters() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicInteger setPosCalls = new AtomicInteger(0);
        AtomicInteger reloadCalls = new AtomicInteger(0);
        AtomicInteger restartCalls = new AtomicInteger(0);
        Video video = new Video();
        video.videoId = "r110_vid";

        PlaybackView player = createPlayerProxy(setPosCalls, true, false, 42_000L);
        ErrorFixerController controller = new ErrorFixerController() {
            @Override
            public Context getContext() {
                return context;
            }

            @Override
            public PlaybackView getPlayer() {
                return player;
            }

            @Override
            public Video getVideo() {
                return video;
            }
        };

        VideoLoaderController loader = new VideoLoaderController() {
            @Override
            public void reloadVideo() {
                reloadCalls.incrementAndGet();
            }

            @Override
            public void restartEngine() {
                restartCalls.incrementAndGet();
            }
        };
        Field loaderField = ErrorFixerController.class.getDeclaredField("mVideoLoaderController");
        loaderField.setAccessible(true);
        loaderField.set(controller, loader);

        Field handlerField = ErrorFixerController.class.getDeclaredField("mRecoveryActionHandler");
        handlerField.setAccessible(true);
        VoxPlayerRecoveryController.PlayerRecoveryActionHandler handler =
                (VoxPlayerRecoveryController.PlayerRecoveryActionHandler) handlerField.get(controller);

        handler.onSourceRefreshRequested(42_000L, true, 1L);
        assertEquals(0, setPosCalls.get());
        assertEquals(42_000L, video.pendingPosMs);
        assertEquals(1, reloadCalls.get());

        handler.onEngineSwitchRequested(2, 43_000L, true, 1L);
        assertEquals(0, setPosCalls.get());
        assertEquals(43_000L, video.pendingPosMs);
        assertEquals(1, restartCalls.get());
    }

    @Test
    public void pausedBufferingAndSeekEnd_doNotArmBufferingDetectorOrMarkPlayable() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicInteger setPosCalls = new AtomicInteger(0);
        AtomicBoolean longBufferingFired = new AtomicBoolean(false);
        PlaybackView pausedPlayer = createPlayerProxy(setPosCalls, false, false, 10_000L);

        ErrorFixerController controller = new ErrorFixerController() {
            @Override
            public Context getContext() {
                return context;
            }

            @Override
            public PlaybackView getPlayer() {
                return pausedPlayer;
            }

            @Override
            public void onLongBuffering() {
                longBufferingFired.set(true);
                super.onLongBuffering();
            }
        };

        controller.onNewVideo(new Video());
        controller.onBuffering();
        controller.onSeekEnd();
        controller.onPause();

        Field detectorField = ErrorFixerController.class.getDeclaredField("mBufferingDetector");
        detectorField.setAccessible(true);
        BufferingDetector detector = (BufferingDetector) detectorField.get(controller);
        assertFalse("onPause before onPlay must not mark BufferingDetector playable", detector.isPlayable());

        ShadowLooper.idleMainLooper(21, TimeUnit.SECONDS);
        assertFalse("Paused player must not fire onLongBuffering", longBufferingFired.get());
    }

    @Test
    public void runEngineErrorAction_skipsSabrFallbackWhenRecoveryIsFailed() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicInteger setPosCalls = new AtomicInteger(0);
        AtomicInteger reloadCalls = new AtomicInteger(0);
        PlaybackView player = createPlayerProxy(setPosCalls, true, false, 15_000L);

        Video video = new Video();
        video.videoId = "r110_sabr_failed";
        ErrorFixerController controller = new ErrorFixerController() {
            @Override
            public Context getContext() {
                return context;
            }

            @Override
            public PlaybackView getPlayer() {
                return player;
            }

            @Override
            public Video getVideo() {
                return video;
            }
        };

        VideoLoaderController sabrLoader = new VideoLoaderController() {
            @Override
            public boolean isSabrPlaying() {
                return true;
            }

            @Override
            public void reloadVideo() {
                reloadCalls.incrementAndGet();
            }
        };
        Field loaderField = ErrorFixerController.class.getDeclaredField("mVideoLoaderController");
        loaderField.setAccessible(true);
        loaderField.set(controller, sabrLoader);

        controller.onInit();
        Field recField = ErrorFixerController.class.getDeclaredField("mRecoveryController");
        recField.setAccessible(true);
        VoxPlayerRecoveryController rec = (VoxPlayerRecoveryController) recField.get(controller);
        Field stateField = VoxPlayerRecoveryController.class.getDeclaredField("currentState");
        stateField.setAccessible(true);
        stateField.set(rec, VoxPlayerRecoveryState.FAILED);

        Method runErr = ErrorFixerController.class.getDeclaredMethod(
                "runEngineErrorAction", int.class, int.class, Throwable.class);
        runErr.setAccessible(true);
        runErr.invoke(controller, PlayerEventListener.ERROR_TYPE_SOURCE, PlayerEventListener.RENDERER_INDEX_UNKNOWN,
                new RuntimeException("HTTP 403"));

        assertEquals("Terminal FAILED state must block SABR fallback reload", 0, reloadCalls.get());
    }
}
