package com.liskovsoft.smartyoutubetv2.common.exoplayer.controller;

import android.content.Context;

import com.google.android.exoplayer2.ExoPlayerFactory;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
public class ExoPlayerControllerLiveDvrTest {

    private static PlayerEventListener noopListener() {
        return (PlayerEventListener) Proxy.newProxyInstance(
                PlayerEventListener.class.getClassLoader(),
                new Class<?>[]{PlayerEventListener.class},
                (proxy, method, args) -> {
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) return false;
                    if (ret == int.class) return 0;
                    if (ret == long.class) return 0L;
                    if (ret == float.class) return 0f;
                    return null;
                }
        );
    }

    @Test
    public void setPositionMs_handlesNullPlayerAndUnknownDurationAndLiveVideoSafely() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        ExoPlayerController controller = new ExoPlayerController(context, noopListener());

        // Null player must be a safe no-op
        controller.setPositionMs(50_000L);

        SimpleExoPlayer player = ExoPlayerFactory.newSimpleInstance(context);
        try {
            Field playerField = ExoPlayerController.class.getDeclaredField("mPlayer");
            playerField.setAccessible(true);
            playerField.set(controller, player);

            // Live SabrManifest without Video -> unknown live duration (-1), setPositionMs must not NPE
            SabrManifest manifest = new SabrManifest(
                    0L, 60_000L, 1_000L, true, 1_000L, 30_000L, 0L, 0L,
                    Collections.emptyList(), null, null, null, null, null
            );
            Field manifestField = ExoPlayerController.class.getDeclaredField("mSabrLiveManifest");
            manifestField.setAccessible(true);
            manifestField.set(controller, manifest);

            assertEquals(-1L, controller.getLiveDurationMs());
            controller.setPositionMs(15_000L);

            // Live Video set -> setPositionMs handles clamping safely without double-seek crash
            Video liveVideo = new Video();
            liveVideo.videoId = "live_test_id";
            liveVideo.isLive = true;
            controller.setVideo(liveVideo);

            controller.setPositionMs(20_000L);
        } finally {
            player.release();
        }
    }
}
