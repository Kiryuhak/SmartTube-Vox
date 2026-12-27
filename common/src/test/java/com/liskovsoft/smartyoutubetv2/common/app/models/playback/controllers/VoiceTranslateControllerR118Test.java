package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * R118 #129: Real VoiceTranslateController verification for dual-audio / dub->original switch,
 * user disarm suppressing dub restore, and duplicate format-flap suppression.
 */
@RunWith(RobolectricTestRunner.class)
public class VoiceTranslateControllerR118Test {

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

    private static FormatItem createAudioTrack(String language, String id) {
        return (FormatItem) Proxy.newProxyInstance(
                FormatItem.class.getClassLoader(),
                new Class<?>[]{FormatItem.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getType":
                            return FormatItem.TYPE_AUDIO;
                        case "getLanguage":
                            return language;
                        case "getId":
                            return id;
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
    public void dualAudio_dubToOriginalSwitch_disarmsAndSuppressesDubRestore() throws Exception {
        Video video = new Video();
        video.videoId = "vot_r118_dual_1";
        VoiceTranslateController controller = createController(mContext, video);

        Field currentVideoField = VoiceTranslateController.class.getDeclaredField("mCurrentVideoId");
        currentVideoField.setAccessible(true);
        currentVideoField.set(controller, "vot_r118_dual_1");

        Field stateField = VoiceTranslateController.class.getDeclaredField("mState");
        stateField.setAccessible(true);
        stateField.setInt(controller, 2); // STATE_ACTIVE

        Field switchStateField = VoiceTranslateController.class.getDeclaredField("mTrackSwitchState");
        switchStateField.setAccessible(true);
        @SuppressWarnings("rawtypes")
        Class<?> switchEnum = switchStateField.getType();
        @SuppressWarnings("unchecked")
        Object votActiveEnum = Enum.valueOf((Class<Enum>) switchEnum, "VOT_ACTIVE");
        switchStateField.set(controller, votActiveEnum);

        FormatItem enOriginal = createAudioTrack("en (original)", "140");
        Field pendingField = VoiceTranslateController.class.getDeclaredField("mPendingOriginalFormat");
        pendingField.setAccessible(true);
        pendingField.set(controller, enOriginal);

        FormatItem ruTrack = createAudioTrack("ru (dubbed)", "141");
        Field restorableField = VoiceTranslateController.class.getDeclaredField("mRestorableDubFormat");
        restorableField.setAccessible(true);
        restorableField.set(controller, ruTrack);

        // User manually switches from original to Russian dub while VOT is active -> disarms and clears restorable dub
        controller.onTrackChanged(ruTrack);

        assertEquals("User switch while VOT_ACTIVE to Russian track must disarm VOT", 0, stateField.getInt(controller));
        Field manualField = VoiceTranslateController.class.getDeclaredField("mUserManuallyChangedTrack");
        manualField.setAccessible(true);
        assertTrue("Manual track change flag must remain armed to suppress auto dub restore", manualField.getBoolean(controller));
        assertEquals(null, restorableField.get(controller));

        // Duplicate same-format re-emission must keep disarmed state
        controller.onTrackChanged(ruTrack);
        assertEquals(0, stateField.getInt(controller));
    }

    @Test
    public void newVideo_resetsManualTrackChangeSuppression() throws Exception {
        Video v1 = new Video();
        v1.videoId = "vot_r118_v1";
        VoiceTranslateController controller = createController(mContext, v1);

        Field manualField = VoiceTranslateController.class.getDeclaredField("mUserManuallyChangedTrack");
        manualField.setAccessible(true);
        manualField.setBoolean(controller, true);

        Video v2 = new Video();
        v2.videoId = "vot_r118_v2";
        controller.onNewVideo(v2);

        assertFalse("New video must clear manual track change flag", manualField.getBoolean(controller));
    }
}
