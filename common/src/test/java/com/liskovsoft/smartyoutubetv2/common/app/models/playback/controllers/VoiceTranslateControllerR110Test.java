package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class VoiceTranslateControllerR110Test {

    private static FormatItem createAudioTrack(String language) {
        return (FormatItem) Proxy.newProxyInstance(
                FormatItem.class.getClassLoader(),
                new Class<?>[]{FormatItem.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getType":
                            return FormatItem.TYPE_AUDIO;
                        case "getLanguage":
                            return language;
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

    private static VoiceTranslateController createController(Context context, Video video) {
        PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    if ("getVideo".equals(method.getName())) return video;
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) return false;
                    if (ret == int.class) return 0;
                    if (ret == long.class) return 0L;
                    if (ret == float.class) return 0f;
                    return null;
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
    public void onTrackChanged_toRussianWhileActiveInIdleSwitchState_disarmsVot() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Video video = new Video();
        video.videoId = "vot_r110_vid";
        VoiceTranslateController controller = createController(context, video);

        Field stateField = VoiceTranslateController.class.getDeclaredField("mState");
        stateField.setAccessible(true);
        stateField.setInt(controller, 2); // STATE_ACTIVE

        FormatItem russianTrack = createAudioTrack("ru (original)");
        controller.onTrackChanged(russianTrack);

        assertEquals("Switching to Russian track while VOT is active in IDLE switch state must disarm VOT to STATE_OFF (0)",
                0, stateField.getInt(controller));
        Field manualField = VoiceTranslateController.class.getDeclaredField("mUserManuallyChangedTrack");
        manualField.setAccessible(true);
        assertTrue(manualField.getBoolean(controller));
    }

    @Test
    public void onTrackChanged_programmaticReloadAndSameFormatReemission_doNotFalseDisarmVot() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Video video = new Video();
        video.videoId = "vot_r111_vid";
        VoiceTranslateController controller = createController(context, video);

        Field currentVideoField = VoiceTranslateController.class.getDeclaredField("mCurrentVideoId");
        currentVideoField.setAccessible(true);
        currentVideoField.set(controller, "vot_r111_vid");

        Field stateField = VoiceTranslateController.class.getDeclaredField("mState");
        stateField.setAccessible(true);
        stateField.setInt(controller, 2); // STATE_ACTIVE

        // 1. Same-video engine recreation -> resetTrackSwitch() sets IDLE, but programmatic reload flag must protect first onTrackChanged
        controller.onNewVideo(video);
        FormatItem russianTrack = createAudioTrack("ru (original)");
        controller.onTrackChanged(russianTrack);

        assertEquals("Programmatic same-video reload must NOT disarm active VOT", 2, stateField.getInt(controller));
        Field manualField = VoiceTranslateController.class.getDeclaredField("mUserManuallyChangedTrack");
        manualField.setAccessible(true);
        assertFalse(manualField.getBoolean(controller));

        // 2. Subsequent re-emission of the same audio track (e.g. subtitle/video setFormat) must NOT disarm active VOT
        controller.onTrackChanged(russianTrack);
        assertEquals("Re-emission of identical audio track must NOT disarm active VOT", 2, stateField.getInt(controller));
        assertFalse(manualField.getBoolean(controller));
    }

    @Test
    public void onPlay_clearsProgrammaticFlag_soSubsequentManualRussianSwitchDisarmsVot() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Video video = new Video();
        video.videoId = "vot_r112_vid";
        VoiceTranslateController controller = createController(context, video);

        Field currentVideoField = VoiceTranslateController.class.getDeclaredField("mCurrentVideoId");
        currentVideoField.setAccessible(true);
        currentVideoField.set(controller, "vot_r112_vid");

        Field stateField = VoiceTranslateController.class.getDeclaredField("mState");
        stateField.setAccessible(true);
        stateField.setInt(controller, 2); // STATE_ACTIVE

        // Same-video reload sets mIgnoreNextProgrammaticTrackChange=true, then playback starts without onTrackChanged
        controller.onNewVideo(video);
        controller.onPlay();

        FormatItem russianTrack = createAudioTrack("ru (original)");
        controller.onTrackChanged(russianTrack);

        assertEquals("Manual Russian track switch after onPlay() must disarm VOT even if no programmatic onTrackChanged fired",
                0, stateField.getInt(controller));
        Field manualField = VoiceTranslateController.class.getDeclaredField("mUserManuallyChangedTrack");
        manualField.setAccessible(true);
        assertTrue(manualField.getBoolean(controller));
    }
}
