package com.liskovsoft.smartyoutubetv2.tv.vot;

import android.content.Context;

import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.VideoMenuPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.VoxSubscriptionStateContract;
import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;

import java.util.concurrent.TimeUnit;

import io.reactivex.Completable;
import io.reactivex.Single;

/**
 * Debug-only synthetic subscription provider & Browse long-OK menu launcher.
 * Zero real MediaItemService calls and zero real account writes.
 */
public final class VoxDebugSubscriptionDemo {
    private static final String TAG = "VoxSubDemo";
    private static volatile VoxSubscriptionStateContract.State sCurrentState = VoxSubscriptionStateContract.State.NOT_SUBSCRIBED;
    private static volatile boolean sFailNextMutation = false;
    private static volatile boolean sFailNextLookup = false;
    private static volatile long sDelayMs = 800L;

    private VoxDebugSubscriptionDemo() {
    }

    public static void setMode(String mode) {
        if (!BuildConfig.DEBUG || mode == null) {
            return;
        }
        if ("SUBSCRIBED".equalsIgnoreCase(mode)) {
            sCurrentState = VoxSubscriptionStateContract.State.SUBSCRIBED;
            sFailNextMutation = false;
            sFailNextLookup = false;
        } else if ("NOT_SUBSCRIBED".equalsIgnoreCase(mode)) {
            sCurrentState = VoxSubscriptionStateContract.State.NOT_SUBSCRIBED;
            sFailNextMutation = false;
            sFailNextLookup = false;
        } else if ("FAIL_NEXT_MUTATION".equalsIgnoreCase(mode)) {
            sFailNextMutation = true;
        } else if ("FAIL_NEXT_LOOKUP".equalsIgnoreCase(mode)) {
            sFailNextLookup = true;
        } else if ("RESET".equalsIgnoreCase(mode)) {
            sCurrentState = VoxSubscriptionStateContract.State.NOT_SUBSCRIBED;
            sFailNextMutation = false;
            sFailNextLookup = false;
            sDelayMs = 800L;
            VideoMenuPresenter.instance(null).setSyntheticSignedInAccountForTest(null);
            VideoMenuPresenter.instance(null).setSubscriptionStateSourceForTest(null);
        }
        Log.i(TAG, "SYNTHETIC_SUB_MODE: state=" + sCurrentState + ", failMut=" + sFailNextMutation + ", failLookup=" + sFailNextLookup);
    }

    public static void prepareSyntheticTileInBrowse(Context context, String initialState) {
        if (!BuildConfig.DEBUG || context == null) {
            return;
        }
        if (initialState != null && !initialState.isEmpty()) {
            setMode(initialState);
        }
        com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannelManager.instance(context)
                .setSeenBetaPrivacyNotice(true);
        VideoMenuPresenter presenter = VideoMenuPresenter.instance(context);
        presenter.setSyntheticSignedInAccountForTest(createSyntheticAccount());
        presenter.setSubscriptionStateSourceForTest(createSyntheticSource());

        Video syntheticTile = Video.from("vox_r209_demo_vid");
        syntheticTile.title = "VOX R209 Subscription Demo";
        syntheticTile.author = "VOX Demo Channel";
        syntheticTile.channelId = "UC_VOX_R209_DEMO";

        Log.i(TAG, "SYNTHETIC_SUB_TILE_READY: initialState=" + sCurrentState);
        BrowsePresenter.instance(context).showDebugSyntheticTile(syntheticTile);
    }

    public static void openSyntheticContextMenu(Context context, String initialState) {
        if (!BuildConfig.DEBUG || context == null) {
            return;
        }
        if (initialState != null && !initialState.isEmpty()) {
            setMode(initialState);
        }
        VideoMenuPresenter presenter = VideoMenuPresenter.instance(context);
        presenter.setSyntheticSignedInAccountForTest(createSyntheticAccount());
        presenter.setSubscriptionStateSourceForTest(createSyntheticSource());

        Video syntheticTile = Video.from("vox_r208_demo_vid");
        syntheticTile.title = "VOX R208 Subscription Demo";
        syntheticTile.author = "VOX Demo Channel";
        syntheticTile.channelId = "UC_VOX_R208_DEMO";

        Log.i(TAG, "SYNTHETIC_SUB_MENU_OPEN: initialState=" + sCurrentState);
        BrowsePresenter.instance(context).onVideoItemLongClicked(syntheticTile);
    }

    private static Account createSyntheticAccount() {
        return new Account() {
            @Override
            public int getId() { return 9901; }
            @Override
            public String getName() { return "QA Synthetic User"; }
            @Override
            public String getEmail() { return "qa_synthetic@example.invalid"; }
            @Override
            public String getAvatarImageUrl() { return null; }
            @Override
            public boolean isSelected() { return true; }
            @Override
            public boolean isEmpty() { return false; }
        };
    }

    private static VoxSubscriptionStateContract.Source createSyntheticSource() {
        return new VoxSubscriptionStateContract.Source() {
            @Override
            public Single<VoxSubscriptionStateContract.LookupResult> lookupSubscriptionState(Account account, Video video) {
                return Single.timer(sDelayMs, TimeUnit.MILLISECONDS)
                        .map(ignored -> {
                            if (sFailNextLookup) {
                                sFailNextLookup = false;
                                return new VoxSubscriptionStateContract.LookupResult(
                                        VoxSubscriptionStateContract.State.UNKNOWN_ERROR,
                                        video.channelId, video.author);
                            }
                            return new VoxSubscriptionStateContract.LookupResult(
                                    sCurrentState, video.channelId, video.author);
                        });
            }

            @Override
            public Completable subscribe(Account account, Video video) {
                return Completable.timer(sDelayMs, TimeUnit.MILLISECONDS)
                        .andThen(Completable.defer(() -> {
                            if (sFailNextMutation) {
                                sFailNextMutation = false;
                                return Completable.error(new RuntimeException("Synthetic subscribe failure"));
                            }
                            sCurrentState = VoxSubscriptionStateContract.State.SUBSCRIBED;
                            return Completable.complete();
                        }));
            }

            @Override
            public Completable unsubscribe(Account account, Video video) {
                return Completable.timer(sDelayMs, TimeUnit.MILLISECONDS)
                        .andThen(Completable.defer(() -> {
                            if (sFailNextMutation) {
                                sFailNextMutation = false;
                                return Completable.error(new RuntimeException("Synthetic unsubscribe failure"));
                            }
                            sCurrentState = VoxSubscriptionStateContract.State.NOT_SUBSCRIBED;
                            return Completable.complete();
                        }));
            }
        };
    }
}
