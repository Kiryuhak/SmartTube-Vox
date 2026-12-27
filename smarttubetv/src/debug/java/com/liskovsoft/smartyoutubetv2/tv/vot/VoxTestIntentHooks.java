package com.liskovsoft.smartyoutubetv2.tv.vot;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;

import androidx.core.content.ContextCompat;

import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VoiceTranslateController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.smartyoutubetv2.common.vot.VotProgressOverlay;
import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;

import java.io.File;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Debug-only implementation of SplashActivity and PlaybackActivity test intent hooks.
 */
public final class VoxTestIntentHooks {
    private static final String ACTION_TEST_VOT_BADGE = "com.liskovsoft.smartyoutubetv2.TEST_VOT_BADGE";
    private static final Map<Activity, BroadcastReceiver> sPlaybackReceivers = new WeakHashMap<>();
    private static volatile File sPendingOfflineQaFixture;
    private static volatile boolean sLastSplashForwardAccepted = false;

    private VoxTestIntentHooks() {
    }

    public static void forwardSplashTestIntent(Context context, Intent intent) {
        sLastSplashForwardAccepted = false;
        if (!BuildConfig.DEBUG || context == null || intent == null) {
            return;
        }
        String actionExtra = intent.getStringExtra("action");
        if (YandexVotTestReceiver.ACTION_OPEN_QA_SAMPLE_PLAYBACK.equalsIgnoreCase(actionExtra) ||
                YandexVotTestReceiver.ACTION_CLASSIFY_LOCAL_EXIT_DEBUG.equalsIgnoreCase(actionExtra) ||
                "showDebugInfoCardDemo".equalsIgnoreCase(actionExtra) ||
                "focusDebugInfoCardDemo".equalsIgnoreCase(actionExtra) ||
                "hideDebugInfoCardDemo".equalsIgnoreCase(actionExtra) ||
                "setDebugInfoCardEnabled".equalsIgnoreCase(actionExtra) ||
                "prepareSyntheticSubscriptionTile".equalsIgnoreCase(actionExtra) ||
                "openSyntheticSubscriptionMenu".equalsIgnoreCase(actionExtra) ||
                "setSyntheticSubscriptionMode".equalsIgnoreCase(actionExtra) ||
                "runFastStartPilot".equalsIgnoreCase(actionExtra) ||
                "cleanupFastStartPilot".equalsIgnoreCase(actionExtra) ||
                "setStartupFocusTarget".equalsIgnoreCase(actionExtra)) {
            // Never forward DUMP-protected R205/R206 QA actions from exported SplashActivity.
            return;
        }
        if (ACTION_TEST_VOT_BADGE.equals(intent.getAction())) {
            sLastSplashForwardAccepted = true;
            Intent bcast = new Intent(intent);
            context.sendBroadcast(bcast);
        } else if (YandexVotTestReceiver.ACTION_TEST_YANDEX_VOT.equals(intent.getAction()) ||
                YandexVotTestReceiver.ACTION_TEST_OTA.equals(intent.getAction())) {
            sLastSplashForwardAccepted = true;
            new YandexVotTestReceiver().onReceive(context, intent);
        }
    }

    static void setPendingOfflineQaFixture(File verifiedFile) {
        sPendingOfflineQaFixture = verifiedFile;
    }

    static void clearPendingOfflineQaFixture() {
        sPendingOfflineQaFixture = null;
    }

    static File peekPendingOfflineQaFixture() {
        return sPendingOfflineQaFixture;
    }

    static boolean wasLastSplashForwardAccepted() {
        return sLastSplashForwardAccepted;
    }

    static Video buildOfflineLocalVideo(File verifiedFile) {
        Video v = Video.from("qa_sample_long");
        v.title = "QA Sample";
        v.isLocal = true;
        v.mediaUrl = Uri.fromFile(verifiedFile).toString();
        return v;
    }

    private static void consumePendingOfflineQaFixture(Activity activity, int attempt) {
        if (!BuildConfig.DEBUG || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        File fixture = sPendingOfflineQaFixture;
        if (fixture == null) {
            return;
        }
        PlaybackPresenter presenter = PlaybackPresenter.instance(activity);
        if (presenter == null || presenter.getPlayer() == null || !presenter.getPlayer().isEngineInitialized()) {
            if (attempt < 20) {
                Utils.postDelayed(() -> consumePendingOfflineQaFixture(activity, attempt + 1), 250L);
            }
            return;
        }
        sPendingOfflineQaFixture = null;
        Video localVideo = buildOfflineLocalVideo(fixture);
        presenter.onNewVideo(localVideo);
        presenter.getPlayer().setPlayWhenReady(true);
        Log.i("VoxQaOffline", "R205_OFFLINE_PLAYBACK_STARTED: isLocal=" + localVideo.isLocal);
    }

    public static void registerPlaybackTestReceiver(Activity activity) {
        if (!BuildConfig.DEBUG || activity == null) {
            return;
        }
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    handlePlaybackTestIntent(activity, intent);
                }
            };
            sPlaybackReceivers.put(activity, receiver);
            ContextCompat.registerReceiver(
                    activity,
                    receiver,
                    new IntentFilter(ACTION_TEST_VOT_BADGE),
                    ContextCompat.RECEIVER_EXPORTED
            );
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    public static void unregisterPlaybackTestReceiver(Activity activity) {
        if (activity == null) {
            return;
        }
        VoxDebugInfoCardController.detach(activity);
        BroadcastReceiver receiver = sPlaybackReceivers.remove(activity);
        if (receiver != null) {
            try {
                activity.unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void handlePlaybackTestIntent(Activity activity, Intent intent) {
        if (!BuildConfig.DEBUG || activity == null) {
            return;
        }
        if (sPendingOfflineQaFixture != null) {
            Utils.postDelayed(() -> consumePendingOfflineQaFixture(activity, 0), 250L);
        }
        if (intent == null) {
            return;
        }
        String action = intent.getStringExtra("action");
        if (action == null) {
            action = intent.getAction();
        }
        if ("setDebugInfoCardEnabled".equalsIgnoreCase(action)) {
            VoxDebugInfoCardController.setEnabled(intent.getBooleanExtra("enabled", true));
            return;
        } else if ("showDebugInfoCardDemo".equalsIgnoreCase(action)) {
            VoxDebugInfoCardController.Instance inst = VoxDebugInfoCardController.getOrAttach(activity);
            if (inst != null) {
                inst.showSyntheticDemoCard(intent.getBooleanExtra("focus", false));
            }
            return;
        } else if ("focusDebugInfoCardDemo".equalsIgnoreCase(action)) {
            VoxDebugInfoCardController.Instance inst = VoxDebugInfoCardController.getOrAttach(activity);
            if (inst != null) {
                inst.focusCard();
            }
            return;
        } else if ("hideDebugInfoCardDemo".equalsIgnoreCase(action)) {
            VoxDebugInfoCardController.Instance inst = VoxDebugInfoCardController.getOrAttach(activity);
            if (inst != null) {
                inst.dismissAndRestoreClocks();
            }
            return;
        }
        if ("startTranslationDemo".equalsIgnoreCase(action) ||
                intent.getBooleanExtra("startTranslationDemo", false)) {
            VoiceTranslateController controller = VoiceTranslateController.instance();
            VotProgressOverlay overlay =
                    (controller != null && controller.getProgressOverlay() != null)
                            ? controller.getProgressOverlay()
                            : new VotProgressOverlay(activity);
            Utils.postDelayed(() -> overlay.runDemoSequence(activity, null), 500L);
        } else if ("startTranslation".equalsIgnoreCase(action)) {
            VoiceTranslateController controller = VoiceTranslateController.instance();
            if (controller != null) {
                Utils.postDelayed(() -> controller.onButtonClicked(
                        R.id.action_voice_translate,
                        VoiceTranslateController.BTN_OFF
                ), 500L);
            }
        } else if ("showChapterNotification".equalsIgnoreCase(action)) {
            AppDialogPresenter dialogPresenter = AppDialogPresenter.instance(activity);
            String title = intent.getStringExtra("title");
            if (title == null || title.isEmpty()) {
                title = "Следующий эпизод";
            }
            OptionItem acceptOption = UiOptionItem.from(
                    title,
                    option -> dialogPresenter.closeDialog()
            );
            dialogPresenter.appendSingleButton(acceptOption);
            dialogPresenter.enableTransparent(true);
            dialogPresenter.enableOverlay(true);
            dialogPresenter.enableExpandable(false);
            dialogPresenter.setId(565); // CHAPTER_NOTIFICATION_Id
            dialogPresenter.showDialog();
        } else if ("setTestPlayerConfig".equalsIgnoreCase(action)) {
            if (intent.hasExtra("backgroundMode")) {
                PlayerData.instance(activity)
                        .setBackgroundMode(intent.getIntExtra("backgroundMode", 0));
            }
            if (intent.hasExtra("chapterNotification")) {
                PlayerTweaksData.instance(activity)
                        .setChapterNotificationEnabled(intent.getBooleanExtra("chapterNotification", false));
            }
        } else if ("testSpeedE2E".equalsIgnoreCase(action)) {
            String step = intent.getStringExtra("step");
            float speed = intent.getFloatExtra("speed", 1.0f);
            String channelId = intent.getStringExtra("channelId");
            String videoId = intent.getStringExtra("videoId");
            String mode = intent.getStringExtra("mode");
            PlayerData pd = PlayerData.instance(activity);
            PlaybackPresenter presenter = PlaybackPresenter.instance(activity);
            if ("setMode".equalsIgnoreCase(step)) {
                if ("ALL".equalsIgnoreCase(mode)) pd.setAllSpeedEnabled(true);
                else if ("PER_CHANNEL".equalsIgnoreCase(mode)) pd.setSpeedPerChannelEnabled(true);
                else if ("PER_VIDEO".equalsIgnoreCase(mode)) pd.setSpeedPerVideoEnabled(true);
                else if ("NONE".equalsIgnoreCase(mode)) {
                    pd.setAllSpeedEnabled(false);
                    pd.setSpeedPerChannelEnabled(false);
                    pd.setSpeedPerVideoEnabled(false);
                }
            } else if ("setUserSpeed".equalsIgnoreCase(step)) {
                if (presenter != null && presenter.getPlayer() != null) {
                    presenter.getPlayer().setSpeed(speed);
                }
            } else if ("openVideoFixture".equalsIgnoreCase(step)) {
                if (presenter != null) {
                    Video v = Video.from(videoId != null ? videoId : "sample_vid_1");
                    v.channelId = channelId;
                    v.title = "Sample Video " + (videoId != null ? videoId : "1");
                    presenter.onNewVideo(v);
                    if (presenter.getPlayer() != null) {
                        presenter.getPlayer().setVideo(v);
                        presenter.getPlayer().openUrlList(Collections.singletonList("file:///sdcard/sample.mp4"));
                        presenter.getPlayer().setPlayWhenReady(true);
                    }
                    presenter.onVideoLoaded(v);
                }
            }
            float actualExo = (presenter != null && presenter.getPlayer() != null) ? presenter.getPlayer().getSpeed() : -1f;
            long posMs = (presenter != null && presenter.getPlayer() != null) ? presenter.getPlayer().getPositionMs() : -1;
            Log.d("VoxSpeedE2E", "TEST_SPEED_RESULT: step=" + step + ", mode=" + mode + ", targetSpeed=" + speed + ", actualExoSpeed=" + actualExo + ", posMs=" + posMs + ", pdSpeed=" + pd.getSpeed(channelId) + ", migrated=" + pd.isSpeedLegacyMigrated());
        }
    }
}
