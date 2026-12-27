package com.liskovsoft.smartyoutubetv2.tv.ui.playback;

import android.content.Intent;
import android.os.Looper;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineLifecycleCoordinator;
import com.liskovsoft.smartyoutubetv2.tv.vot.YandexVotTestReceiver;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VoxV161LiveDvrAndLegacySwitchTest {

    private ActivityController<PlaybackActivity> controller;
    private PlaybackActivity activity;
    private PlaybackFragment frag;

    @Before
    public void setUp() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = true;
        controller = Robolectric.buildActivity(PlaybackActivity.class).create().start().resume().visible();
        activity = controller.get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        frag = (PlaybackFragment) PlaybackPresenter.instance(activity).getView();
        assertNotNull(frag);
        Video v = new Video();
        v.videoId = "qa_test_id";
        v.channelId = "qa_channel_id";
        frag.setVideo(v);
        PlayerTweaksData tweaks = PlayerTweaksData.instance(activity);
        tweaks.setPlayerDataSource(PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP);
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3);
    }

    @After
    public void tearDown() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = false;
        if (activity != null) {
            PlayerTweaksData.instance(activity).setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_LEGACY);
        }
        if (controller != null) {
            try {
                controller.pause().stop().destroy();
            } catch (Throwable ignored) {
            }
        }
    }

    @Test
    public void openDashUrl_afterMedia3Active_routesToLegacyWithoutCrash() {
        frag.openUrlList(Collections.singletonList("file:///android_asset/sample_av_qa.mp4"));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(frag.getMedia3SessionBridgeForTesting().isMedia3Active());

        frag.openDashUrl("http://127.0.0.1:18080/live.mpd");
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertFalse(frag.getMedia3SessionBridgeForTesting().isMedia3Active());
        assertEquals("LEGACY", VoxAppMedia3SessionBridge.lastActiveBackendLabel);
        assertTrue(PlayerTweaksData.instance(activity).isMedia3ExperimentalSelected());
    }

    @Test
    public void switchToLegacyFragment_broadcast_switchesToLegacyEvenWhenMedia3OptInEnabled() {
        frag.openUrlList(Collections.singletonList("file:///android_asset/sample_av_qa.mp4"));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(frag.getMedia3SessionBridgeForTesting().isMedia3Active());

        Intent intent = new Intent("com.liskovsoft.smartyoutubetv2.TEST_OTA");
        intent.putExtra("action", "controlPlaybackBridge");
        intent.putExtra("switchToLegacyFragment", true);
        new YandexVotTestReceiver().onReceive(activity, intent);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertFalse(frag.getMedia3SessionBridgeForTesting().isMedia3Active());
        assertEquals("LEGACY", VoxAppMedia3SessionBridge.lastActiveBackendLabel);
    }
}
