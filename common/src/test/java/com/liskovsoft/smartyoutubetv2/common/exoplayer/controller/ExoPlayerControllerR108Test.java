package com.liskovsoft.smartyoutubetv2.common.exoplayer.controller;

import android.content.Context;

import com.google.android.exoplayer2.ExoPlayerFactory;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

@RunWith(RobolectricTestRunner.class)
public class ExoPlayerControllerR108Test {

    @Test
    public void openMediaSource_storesCurrentMediaSource_andLiveDurationHandlesNullVideo() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        PlayerEventListener listener = (PlayerEventListener) Proxy.newProxyInstance(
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
        ExoPlayerController controller = new ExoPlayerController(context, listener);
        SimpleExoPlayer player = ExoPlayerFactory.newSimpleInstance(context);
        try {
            Field playerField = ExoPlayerController.class.getDeclaredField("mPlayer");
            playerField.setAccessible(true);
            playerField.set(controller, player);

            MediaSource mockSource = (MediaSource) Proxy.newProxyInstance(
                    MediaSource.class.getClassLoader(),
                    new Class<?>[]{MediaSource.class},
                    (proxy, method, args) -> null
            );
            Method openMethod = ExoPlayerController.class.getDeclaredMethod("openMediaSource", MediaSource.class);
            openMethod.setAccessible(true);
            openMethod.invoke(controller, mockSource);

            Field currentSourceField = ExoPlayerController.class.getDeclaredField("mCurrentMediaSource");
            currentSourceField.setAccessible(true);
            Object stored = currentSourceField.get(controller);
            assertSame("openMediaSource must store mCurrentMediaSource for stall/live recovery", mockSource, stored);

            // Verify getLiveDurationMs() does not throw NPE when mSabrLiveManifest != null and getVideo() == null
            SabrManifest manifest = new SabrManifest(
                    0L, 60_000L, 1_000L, true, 1_000L, 30_000L, 0L, 0L,
                    Collections.emptyList(), null, null, null, null, null
            );
            Field manifestField = ExoPlayerController.class.getDeclaredField("mSabrLiveManifest");
            manifestField.setAccessible(true);
            manifestField.set(controller, manifest);

            assertEquals(-1L, controller.getLiveDurationMs());
        } finally {
            player.release();
        }
    }
}
