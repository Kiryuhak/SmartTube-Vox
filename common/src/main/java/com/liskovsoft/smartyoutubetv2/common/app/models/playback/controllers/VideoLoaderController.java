package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.os.Build.VERSION;

import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.ServiceManager;
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.SimpleMediaItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.VideoActionPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import io.reactivex.disposables.Disposable;
import com.liskovsoft.smartyoutubetv2.common.vox.shorts.VoxShortsAutoNextController;
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory;
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode;
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;

public class VideoLoaderController extends BasePlayerController {
    private static final String TAG = VideoLoaderController.class.getSimpleName();
    private static final int MIN_SHUFFLE_SIZE = 30;
    private final Playlist mPlaylist;
    private Video mPendingVideo;
    private SuggestionsController mSuggestionsController;
    private ErrorFixerController mErrorFixerController;
    private boolean mSabrCooldownActive = false;
    private boolean mForceSabrFallback = false;
    private boolean mIsSabrPlaying = false;
    private boolean mIsDashPlaying = false;
    private int mEmptyFormatRetryCount = 0;
    private String mLastVideoId;
    private Disposable mFormatInfoAction;
    private MediaItemFormatInfo mFormatInfo;
    private int mMetadataSyncRetryCount;
    private final Runnable mReloadVideo = () -> {
        getMainController().onNewVideo(getVideo());
    };
    private final Runnable mLoadNext = this::loadNext;
    private final Runnable mMetadataSync = () -> {
        if (getPlayer() != null) {
            waitMetadataSync(getVideo(), false);
        }
    };
    private final Runnable mRestartEngine = () -> {
        if (getPlayer() != null) {
            getPlayer().restartEngine(); // properly save position of the current track
        }
    };
    private final Runnable mOnApplyPlaybackMode = () -> {
        if (getPlayer() != null && getPlayer().getPositionMs() >= getPlayer().getDurationMs()) {
            applyPlaybackMode(getPlaybackMode());
        }
    };
    private final Runnable mShowProgressBar = () -> {
        if (getPlayer() != null) {
            getPlayer().showProgressBar(true);
        }
    };

    public VideoLoaderController() {
        mPlaylist = Playlist.instance();
    }

    @Override
    public void onInit() {
        mSuggestionsController = getController(SuggestionsController.class);
        mErrorFixerController = getController(ErrorFixerController.class);
        VoxShortsAutoNextController.getINSTANCE().setOnEnsureFocus(() -> {
            if (getPlayer() != null) {
                getPlayer().ensureFocus();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    @Override
    public void onNewVideo(Video item) {
        if (item == null) {
            return;
        }

        boolean isSameVideo = mLastVideoId != null && mLastVideoId.equals(item.videoId);
        mLastVideoId = item.videoId;

        mMetadataSyncRetryCount = 0;
        if (!isSameVideo) {
            mSabrCooldownActive = false;
            mForceSabrFallback = false;
            mEmptyFormatRetryCount = 0;
        }
        mIsSabrPlaying = false;
        mIsDashPlaying = false;
        if (VoxShortsAutoNextController.getINSTANCE().isShort(item)) {
            VoxShortsAutoNextController.getINSTANCE().onNewShort(item);
        }

        item.isShuffled = false;

        if (!item.fromQueue && !item.belongsToPlaybackQueue()) {
            mPlaylist.add(item);
        } else {
            item.fromQueue = false;
        }

        if (getPlayer() != null && getPlayer().isEngineInitialized()) { // player is initialized
            // Fix improperly resized video after exit from PIP (Device Formuler Z8 Pro)
            loadVideo(item); // force play immediately even the same video
            getPlayer().ensureFocus();
        } else {
            mPendingVideo = item;
        }
    }

    @Override
    public void onEngineInitialized() {
        if (getPlayer() == null) {
            return;
        }

        loadVideo(Helpers.firstNonNull(mPendingVideo, getVideo()));
        getPlayer().setButtonState(R.id.action_repeat, getPlayerData().getPlaybackMode());
        mPendingVideo = null;
    }

    @Override
    public void onEngineReleased() {
        disposeActions();
    }

    @Override
    public void onPause() {
        Utils.removeCallbacks(mReloadVideo, mLoadNext, mRestartEngine);
    }

    @Override
    public void onFinish() {
        disposeActions();
    }

    @Override
    public void onVideoLoaded(Video video) {
        if (getPlayer() == null) {
            return;
        }

        getPlayer().setButtonState(R.id.action_repeat, video.finishOnEnded ? PlayerConstants.PLAYBACK_MODE_CLOSE : getPlayerData().getPlaybackMode());
        // Can't set title at this point
        //checkSleepTimer();
    }

    @Override
    public boolean onPreviousClicked() {
        if (VoxShortsAutoNextController.getINSTANCE().isShort(getVideo())) {
            VoxShortsAutoNextController.getINSTANCE().onManualPrevious(getVideo(), () -> {
                loadPrevious();
                return kotlin.Unit.INSTANCE;
            });
            return true;
        }

        loadPrevious();

        return true;
    }

    @Override
    public boolean onNextClicked() {
        if (getGeneralData().isChildModeEnabled()) {
            onPlayEnd();
        } else if (VoxShortsAutoNextController.getINSTANCE().isShort(getVideo())) {
            VoxShortsAutoNextController.getINSTANCE().onManualNext(getVideo(), () -> {
                loadNext();
                return kotlin.Unit.INSTANCE;
            });
        } else {
            loadNext();
        }

        return true;
    }

    public void loadPrevious() {
        if (getPlayer() == null) {
            return;
        }

        openVideoInt(mSuggestionsController.getPrevious());

        if (getPlayerTweaksData().isPlayerUiOnNextEnabled()) {
            getPlayer().showOverlay(true);
        }
    }

    public void loadNext() {
        if (getPlayer() == null || getVideo() == null) {
            return;
        }

        Video next = mSuggestionsController.getNext();

        if (next != null) {
            if (VoxShortsAutoNextController.getINSTANCE().isShort(getVideo())) {
                VoxShortsAutoNextController.getINSTANCE().onNextResolved(next, VoxShortsAutoNextController.getINSTANCE().getCurrentGeneration());
            }
            openVideoInt(next);
        } else {
            waitMetadataSync(getVideo(), true);
        }

        if (getPlayerTweaksData().isPlayerUiOnNextEnabled()) {
            getPlayer().showOverlay(true);
        }
    }

    @Override
    public void onPlayEnd() {
        if (getPlayer() == null) {
            return;
        }

        if (getVideo() != null && getVideo().isLocal) {
            checkOfferDeleteWatched(getVideo());
        }

        Video video = getVideo();
        if (VoxShortsAutoNextController.getINSTANCE().isShort(video) && !getPlayerTweaksData().isLoopShortsEnabled()) {
            long gen = VoxShortsAutoNextController.getINSTANCE().getCurrentGeneration();
            boolean accepted = VoxShortsAutoNextController.getINSTANCE().onShortEnded(video, gen, () -> {
                loadNext();
                return kotlin.Unit.INSTANCE;
            });
            if (!accepted) {
                return;
            }
            return;
        }

        // Stop the playback if the user is browsing options or reading comments
        int playbackMode = getPlaybackMode();
        if (getAppDialogPresenter().isDialogShown() && !getAppDialogPresenter().isOverlay() && playbackMode != PlayerConstants.PLAYBACK_MODE_ONE) {
            getAppDialogPresenter().setOnFinish(mOnApplyPlaybackMode);
        } else {
            applyPlaybackMode(playbackMode);
        }
    }

    @Override
    public void onSuggestionItemClicked(Video item) {
        openVideoInt(item);

        if (getPlayer() != null)
            getPlayer().showControls(false);
    }

    @Override
    public boolean onKeyDown(int keyCode) {
        Utils.removeCallbacks(mRestartEngine);

        return false;
    }

    /**
     * Force load and play!
     */
    private void loadVideo(Video item) {
        if (getPlayer() != null && item != null) {
            mPlaylist.setCurrent(item);
            getPlayer().setVideo(item);
            getPlayer().resetPlayerState();
            loadFormatInfo(item);
        }
    }

    /**
     * Force load suggestions.
     */
    private void loadSuggestions(Video item) {
        if (getPlayer() == null) {
            return;
        }

        if (item != null) {
            mPlaylist.setCurrent(item);
            getPlayer().setVideo(item);
            mSuggestionsController.loadSuggestions(item);
        }
    }

    private void waitMetadataSync(Video current, boolean showLoadingMsg) {
        if (current == null) {
            return;
        }

        Video next = mSuggestionsController.getNext();
        if (next != null) {
            if (VoxShortsAutoNextController.getINSTANCE().isShort(current)) {
                VoxShortsAutoNextController.getINSTANCE().onNextResolved(next, VoxShortsAutoNextController.getINSTANCE().getCurrentGeneration());
            }
            mMetadataSyncRetryCount = 0;
            openVideoInt(next);
            return;
        }

        if (current.nextMediaItem != null) {
            mMetadataSyncRetryCount = 0;
            openVideoInt(Video.from(current.nextMediaItem));
        } else if (!current.isSynced || VoxShortsAutoNextController.getINSTANCE().isShort(current)) {
            if (mMetadataSyncRetryCount < VoxShortsAutoNextController.MAX_RETRY) {
                mMetadataSyncRetryCount++;
                if (showLoadingMsg) {
                    MessageHelpers.showMessage(getContext(), R.string.wait_data_loading);
                }
                boolean isEnded = getPlayer() != null && Math.abs(getPlayer().getDurationMs() - getPlayer().getPositionMs()) < 500;
                if (isEnded) {
                    Utils.postDelayed(mMetadataSync, 500);
                }
            } else {
                mMetadataSyncRetryCount = 0;
                if (VoxShortsAutoNextController.getINSTANCE().isShort(current)) {
                    VoxShortsAutoNextController.getINSTANCE().onFeedEnd(VoxShortsAutoNextController.getINSTANCE().getCurrentGeneration(), () -> {
                        if (getPlayer() != null) {
                            getPlayer().showProgressBar(false);
                        }
                        return kotlin.Unit.INSTANCE;
                    });
                }
            }
        }
    }

    private boolean isValidLocalPlayback(Video video) {
        if (video == null || !video.isLocal || video.mediaUrl == null) {
            return false;
        }
        String url = video.mediaUrl.trim();
        return url.startsWith("content://") || url.startsWith("file://") || url.startsWith("/");
    }

    private void handleLocalPlaybackError(Video video, String reason) {
        if (getPlayer() != null) {
            getPlayer().showProgressBar(false);
        }
        Map<String, String> ctx = new HashMap<>();
        ctx.put("reason", reason);
        ctx.put("sourceType", "LOCAL_FILE");
        ctx.put("isDownloadedItem", "true");
        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.error(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.PLAYER,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.PLAYER_LOCAL_SOURCE_ERROR,
                "Локальный файл не найден или повреждён",
                ctx,
                null
        );
        MessageHelpers.showMessage(getContext(), "Локальный файл не найден или повреждён");
    }

    private void loadFormatInfo(Video video) {
        if (getPlayer() == null) {
            return;
        }

        // Fix no progress on next video (the engine may still buffering a bit)
        //getPlayer().showProgressBar(true);
        if (video != null && video.isLocal) {
            if (isValidLocalPlayback(video)) {
                String mediaUrl = video.mediaUrl.trim();
                if (mediaUrl.startsWith("/")) {
                    mediaUrl = android.net.Uri.fromFile(new java.io.File(mediaUrl)).toString();
                    video.mediaUrl = mediaUrl;
                }
                if (mediaUrl.startsWith("file://")) {
                    android.net.Uri u = android.net.Uri.parse(mediaUrl);
                    java.io.File f = u.getPath() != null ? new java.io.File(u.getPath()) : null;
                    if (f == null || !f.exists() || f.length() <= 0) {
                        handleLocalPlaybackError(video, "Local file not found or empty");
                        return;
                    }
                }
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.info(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.PLAYER,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.OFFLINE_PLAYBACK_OPENED,
                        "Offline playback opened"
                );
                mIsSabrPlaying = false;
        mIsDashPlaying = false;
                getPlayer().openUrlList(java.util.Collections.singletonList(mediaUrl));
                getPlayer().setTitle(video.getTitle());
                getPlayer().showProgressBar(false);
                getPlayer().showBackground(null);
                return;
            } else {
                handleLocalPlaybackError(video, "Invalid local playback source");
                return;
            }
        }

        Utils.post(mShowProgressBar);
        disposeActions();

        ServiceManager service = YouTubeServiceManager.instance();
        service.allowRestrictedVideos(!getGeneralData().isChildModeEnabled());
        MediaItemService mediaItemManager = service.getMediaItemService();
        com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver resolver =
                com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver.instance();
        com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver.ScopeKey scope =
                resolver.resolveScope(getContext(), video.videoId);
        mFormatInfoAction = resolver
                .resolveFormatInfoObserve(scope, () -> mediaItemManager.getFormatInfoObserve(video.videoId))
                .subscribe(this::processFormatInfo,
                           error -> {
                               getPlayer().showProgressBar(false);
                               mErrorFixerController.runFormatErrorAction(error);
                           });
    }

    private void processFormatInfo(MediaItemFormatInfo formatInfo) {
        mFormatInfo = formatInfo;
        PlaybackView player = getPlayer();

        if (player == null || getVideo() == null) {
            return;
        }

        com.liskovsoft.smartyoutubetv2.common.vox.badge.VoxFeedQualityResolver.get(getContext()).remember(
                getVideo().videoId,
                com.liskovsoft.smartyoutubetv2.common.vox.badge.VoxFeedQualityResolver.heightOf(formatInfo),
                com.liskovsoft.smartyoutubetv2.common.vox.badge.VoxFeedQualityResolver.Source.PLAYBACK);

        String bgImageUrl = null;

        getVideo().sync(formatInfo);
        if (getPlayer() != null) {
            getPlayer().setVideo(getVideo());
        }

        // Fix stretched video for a couple milliseconds (before the onVideoSizeChanged gets called)
        applyAspectRatio(formatInfo);

        if (formatInfo.getPaidContentText() != null && getSponsorBlockData().isPaidContentNotificationEnabled()) {
            MessageHelpers.showMessage(getContext(), formatInfo.getPaidContentText());
        }

        if (formatInfo.isUnplayable()) {
            if (isEmbedPlayer()) {
                player.finish();
                return;
            }

            player.setTitle(formatInfo.getPlayabilityReason());
            player.showProgressBar(false);
            mSuggestionsController.loadSuggestions(getVideo());
            bgImageUrl = getVideo().getBackgroundUrl();

            // 18+ video or the video is hidden/removed
            player.showOverlay(true);
            loadNextVideo(5_000);

            //if (formatInfo.isUnknownError()) { // the bot error or the video not available
            //    scheduleRebootAppTimer(5_000);
            //} else { // 18+ video or the video is hidden/removed
            //    scheduleNextVideoTimer(5_000);
            //}
        } else {
            boolean isLiveOrDvr = formatInfo.isLive() || formatInfo.isLiveContent() || (getVideo() != null && getVideo().isLive) || isPlayerLiveOrDynamic();
            boolean sabrEligible = acceptAdaptiveFormats(formatInfo) && formatInfo.containsSabrFormats() && !isLiveOrDvr;
            if (sabrEligible) {
                VoxSafeLogger.info(VoxLogCategory.PLAYER, VoxLogCode.SABR_ELIGIBLE, "SABR VOD format eligible");
            }
            int transportPref = getPlayerTweaksData().getVideoTransportPreference();
            boolean autoFallbackToSabr = (transportPref == PlayerTweaksData.VIDEO_TRANSPORT_AUTO && mForceSabrFallback);
            boolean shouldPlaySabr = (transportPref == PlayerTweaksData.VIDEO_TRANSPORT_SABR || autoFallbackToSabr)
                    && sabrEligible && !mSabrCooldownActive;
            String diagRoute = shouldPlaySabr ? "SABR"
                    : (acceptAdaptiveFormats(formatInfo) && formatInfo.containsDashFormats() && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_SABR && !autoFallbackToSabr) ? "DASH_OR_MERGED"
                    : (sabrEligible && !mSabrCooldownActive && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_DASH) ? "SABR_FALLBACK"
                    : (acceptAdaptiveFormats(formatInfo) && formatInfo.containsDashFormats() && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_SABR) ? "DASH_FALLBACK"
                    : (acceptDashLive(formatInfo) && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_SABR) ? "LIVE_DASH"
                    : (formatInfo.isLive() && formatInfo.containsHlsUrl()) ? "LIVE_HLS"
                    : formatInfo.containsUrlFormats() ? "URL_LIST" : "EMPTY";
            VoxSafeLogger.info(
                    VoxLogCategory.PLAYER,
                    VoxLogCode.SABR_ELIGIBLE,
                    "route=" + diagRoute
                            + " transportPref=" + transportPref
                            + " media3OptIn=" + getPlayerTweaksData().isMedia3ExperimentalSelected()
                            + " sabrEligible=" + sabrEligible
                            + " containsSabr=" + formatInfo.containsSabrFormats()
                            + " containsDash=" + formatInfo.containsDashFormats()
                            + " containsUrl=" + formatInfo.containsUrlFormats()
                            + " isLiveOrDvr=" + isLiveOrDvr
                            + " cooldown=" + mSabrCooldownActive
            );

            if (shouldPlaySabr) {
                Log.d(TAG, "Loading video in sabr format (" + (autoFallbackToSabr ? "automatic DASH fallback" : "user preference") + ")...");
                VoxSafeLogger.info(VoxLogCategory.PLAYER, VoxLogCode.SABR_SELECTED,
                        autoFallbackToSabr ? "Selecting SABR transport (automatic DASH stall fallback)" : "Selecting SABR transport (user preference)");
                mIsSabrPlaying = true;
                mIsDashPlaying = false;
                player.openSabr(formatInfo);
            } else if (acceptAdaptiveFormats(formatInfo) && formatInfo.containsDashFormats() && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_SABR && !autoFallbackToSabr) {
                Log.d(TAG, "Loading regular video in dash format...");
                mIsSabrPlaying = false;

                if (getPlayerTweaksData().isHighBitrateFormatsEnabled() && formatInfo.hasExtendedHlsFormats() && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_DASH) {
                    mIsDashPlaying = false;
                    player.openMerged(formatInfo, formatInfo.getHlsManifestUrl());
                } else {
                    mIsDashPlaying = true;
                    player.openDash(formatInfo);
                }
            } else if (sabrEligible && !mSabrCooldownActive && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_DASH) {
                Log.d(TAG, "Loading video in sabr format (fallback from DASH)...");
                VoxSafeLogger.info(VoxLogCategory.PLAYER, VoxLogCode.SABR_SELECTED, "Selecting SABR transport (DASH unavailable or fallback)");
                mIsSabrPlaying = true;
                mIsDashPlaying = false;
                player.openSabr(formatInfo);
            } else if (acceptAdaptiveFormats(formatInfo) && formatInfo.containsDashFormats() && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_SABR) {
                Log.d(TAG, "Loading regular video in dash format (fallback from SABR)...");
                mIsSabrPlaying = false;

                if (getPlayerTweaksData().isHighBitrateFormatsEnabled() && formatInfo.hasExtendedHlsFormats() && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_DASH) {
                    mIsDashPlaying = false;
                    player.openMerged(formatInfo, formatInfo.getHlsManifestUrl());
                } else {
                    mIsDashPlaying = true;
                    player.openDash(formatInfo);
                }
            } else if (acceptDashLive(formatInfo) && transportPref != PlayerTweaksData.VIDEO_TRANSPORT_SABR) {
                Log.d(TAG, "Loading live video (current or past live stream) in dash format...");
                mIsSabrPlaying = false;
        mIsDashPlaying = false;
                player.openDashUrl(formatInfo.getDashManifestUrl());
            } else if (formatInfo.isLive() && formatInfo.containsHlsUrl()) {
                Log.d(TAG, "Loading live video (current or past live stream) in hls format...");
                mIsSabrPlaying = false;
        mIsDashPlaying = false;
                player.openHlsUrl(formatInfo.getHlsManifestUrl());
            } else if (formatInfo.containsUrlFormats()) {
                Log.d(TAG, "Loading url list video. This is always LQ...");
                mIsSabrPlaying = false;
        mIsDashPlaying = false;
                player.openUrlList(formatInfo.createUrlList());
            } else {
                mIsSabrPlaying = false;
        mIsDashPlaying = false;
                Log.d(TAG, "Empty or unsupported format info received.");
                if (formatInfo.isLive() || formatInfo.isLiveContent() || (getVideo() != null && getVideo().isLive)) {
                    Log.d(TAG, "Seems future live translation. Scheduling 30s reload.");
                    player.setTitle(formatInfo.getPlayabilityReason());
                    player.showProgressBar(false);
                    mSuggestionsController.loadSuggestions(getVideo());
                    bgImageUrl = getVideo().getBackgroundUrl();
                    player.showOverlay(true);
                    reloadVideo(30 * 1_000);
                } else if (mEmptyFormatRetryCount < 2) {
                    mEmptyFormatRetryCount++;
                    Log.w(TAG, "No playable formats for VOD. Attempting client switch & reload (attempt " + mEmptyFormatRetryCount + "/2)...");
                    YouTubeServiceManager.instance().invalidateCache();
                    YouTubeServiceManager.instance().switchNextClientNow();
                    reloadVideo(1_000);
                } else {
                    Log.e(TAG, "Playable formats exhausted for VOD after retries. Stopping reload loop.");
                    String reason = formatInfo.getPlayabilityReason();
                    if (reason == null || reason.isEmpty()) {
                        reason = getContext() != null ? getContext().getString(R.string.vox_player_recovery_exhausted_message) : "Format unavailable";
                    }
                    player.setTitle(reason);
                    player.showProgressBar(false);
                    player.setPlayWhenReady(false);
                    mSuggestionsController.loadSuggestions(getVideo());
                    bgImageUrl = getVideo().getBackgroundUrl();
                    player.showOverlay(true);
                }
            }
        }

        player.showBackground(bgImageUrl); // remove bg (if video playing) or set another bg
    }

    private void reloadVideo(int delayMs) {
        if (getPlayer() == null) {
            return;
        }

        if (getPlayer().isEngineInitialized()) {
            Log.d(TAG, "Reloading the video...");
            Utils.removeCallbacks(mReloadVideo);
            Utils.postDelayed(mReloadVideo, delayMs);
        }
    }

    private void loadNextVideo(int delayMs) {
        if (getPlayer() == null) {
            return;
        }

        if (getPlayer().isEngineInitialized()) {
            Log.d(TAG, "Starting the next video...");
            Utils.postDelayed(mLoadNext, delayMs);
        }
    }

    private void restartEngine(int delayMs) {
        if (getPlayer() != null) {
            Log.d(TAG, "Restarting the engine...");
            // Coalesce watchdog and source-error recovery requests. Otherwise two
            // delayed callbacks can release a freshly created player generation.
            Utils.removeCallbacks(mRestartEngine);
            Utils.postDelayed(mRestartEngine, delayMs);
        }
    }

    private void openVideoInt(Video item) {
        if (item == null) {
            return;
        }

        disposeActions();

        if (item.hasVideo()) {
            // NOTE: Next clicked: instant playback even a mix
            // NOTE: Bypass PIP fullscreen on next caused by startView
            getMainController().onNewVideo(item);
            //getPlayer().showOverlay(true);
        } else {
            VideoActionPresenter.instance(getContext()).apply(item);
        }
    }

    private boolean isActionsRunning() {
        return RxHelper.isAnyActionRunning(mFormatInfoAction);
    }

    private void disposeActions() {
        MediaServiceManager.instance().disposeActions();
        RxHelper.disposeActions(mFormatInfoAction);
        mFormatInfo = null;
        Utils.removeCallbacks(mReloadVideo, mLoadNext, mRestartEngine, mMetadataSync);
    }

    public boolean isSabrPlaying() {
        return mIsSabrPlaying;
    }

    public void activateSabrCooldown() {
        mSabrCooldownActive = true;
    }

    public boolean canFallbackToSabr() {
        if (mFormatInfo == null || mFormatInfo.isUnplayable()) {
            return false;
        }

        if (getContext() == null || getPlayerTweaksData() == null) {
            return false;
        }
        int transportPref = getPlayerTweaksData().getVideoTransportPreference();
        if (transportPref != PlayerTweaksData.VIDEO_TRANSPORT_AUTO) {
            return false;
        }

        if (!mIsDashPlaying || mIsSabrPlaying || mSabrCooldownActive) {
            return false;
        }

        boolean isLive = mFormatInfo.isLive()
                || mFormatInfo.isLiveContent()
                || (getVideo() != null && getVideo().isLive)
                || isPlayerLiveOrDynamic();
        if (isLive) {
            return false;
        }

        if (!mFormatInfo.containsDashFormats() || !mFormatInfo.containsSabrFormats()) {
            return false;
        }

        return acceptAdaptiveFormats(mFormatInfo);
    }

    public void activateSabrFallback() {
        Log.w(TAG, "Activating automatic DASH -> SABR transport fallback for current video");
        mForceSabrFallback = true;
    }

    public boolean isSabrFallbackActive() {
        return mForceSabrFallback;
    }

    public boolean isDashPlaying() {
        return mIsDashPlaying;
    }

    private boolean isPlayerLiveOrDynamic() {
        if (getPlayer() instanceof com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController) {
            return ((com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController) getPlayer()).isLiveOrDynamic();
        }
        return false;
    }

    public MediaItemFormatInfo getFormatInfo() {
        return mFormatInfo;
    }

    public void restartEngine() {
        restartEngine(1_000);
    }

    public void reloadVideo() {
        reloadVideo(1_000);
    }

    private void applyPlaybackMode(int playbackMode) {
        if (getPlayer() == null) {
            return;
        }

        Video video = getVideo();
        // Fix simultaneous videos loading (e.g. when playback ends and user opens new video)
        if (video == null || isActionsRunning()) {
            return;
        }

        if (isEmbedPlayer()) {
            playbackMode = PlayerConstants.PLAYBACK_MODE_CLOSE;
        }

        switch (playbackMode) {
            case PlayerConstants.PLAYBACK_MODE_REVERSE_LIST:
                if (video.hasPlaylist() || video.belongsToChannelUploads() || video.belongsToChannel()) {
                    VideoGroup group = video.getGroup();
                    if (group != null && group.indexOf(video) != 0) { // stop after first
                        onPreviousClicked();
                    }
                    break;
                }
            case PlayerConstants.PLAYBACK_MODE_ALL:
            case PlayerConstants.PLAYBACK_MODE_SHUFFLE:
                loadNext();
                break;
            case PlayerConstants.PLAYBACK_MODE_ONE:
                if (VERSION.SDK_INT <= 19) {
                    // Fix frozen image on Android 4
                    restartEngine();
                } else {
                    getPlayer().setPositionMs(0);
                }
                break;
            case PlayerConstants.PLAYBACK_MODE_CLOSE:
                // Close player if suggestions not shown
                // Except when playing from queue
                if (mPlaylist.getNext() != null && !getPlayerTweaksData().isQueueRespectsPlaybackMode()) {
                    loadNext();
                } else {
                    AppDialogPresenter dialog = getAppDialogPresenter();
                    if (!getPlayer().isSuggestionsShown() && (!dialog.isDialogShown() || dialog.isOverlay())) {
                        dialog.closeDialog();
                        getPlayer().finishReally();
                    }
                }
                break;
            case PlayerConstants.PLAYBACK_MODE_PAUSE:
                // Stop player after each video.
                // Except when playing from queue
                if (mPlaylist.getNext() != null && !getPlayerTweaksData().isQueueRespectsPlaybackMode()) {
                    loadNext();
                } else {
                    stopPlayback();
                }
                break;
            case PlayerConstants.PLAYBACK_MODE_LIST:
                // if video has a playlist load next or restart playlist
                if (video.hasNextPlaylist() || mPlaylist.getNext() != null) {
                    loadNext();
                } else {
                    //restartPlaylistIfNeeded();
                    stopPlayback();
                }
                break;
            default:
                Log.e(TAG, "Undetected repeat mode " + playbackMode);
                break;
        }
    }

    private void stopPlayback() {
        if (getPlayer() == null) {
            return;
        }

        getPlayer().setPositionMs(getPlayer().getDurationMs());
        getPlayer().setPlayWhenReady(false);
        getPlayer().showSuggestions(true);
    }

    private void restartPlaylistIfNeeded() {
        if (getPlayer() == null || getVideo() == null) {
            return;
        }

        VideoGroup group = getVideo().getGroup(); // Get the VideoGroup (playlist)

        if (group != null && !group.isEmpty() && getVideo().belongsToSamePlaylistGroup()) {
            openVideoInt(group.get(0));
        } else {
            Log.e(TAG, "VideoGroup is null or empty. Can't restart playlist.");
            stopPlayback();
        }
    }

    private boolean acceptAdaptiveFormats(MediaItemFormatInfo formatInfo) {
        if (getPlayerData().isLegacyCodecsForced() && formatInfo.containsUrlFormats()) {
            return false;
        }

        if (getPlayerTweaksData().isHlsStreamsForced() && formatInfo.isLive() && formatInfo.containsHlsUrl()) {
            return false;
        }

        // Live dash url doesn't work with None buffer
        //if (formatInfo.isLive() && (getPlayerTweaksData().isDashUrlStreamsForced() || getPlayerData().getVideoBufferType() == PlayerData.BUFFER_NONE)) {
        if (formatInfo.isLive() && getPlayerTweaksData().isDashUrlStreamsForced() && formatInfo.containsDashUrl()) {
            return false;
        }

        if (formatInfo.isLive() && getPlayerTweaksData().isHlsStreamsForced() && formatInfo.containsHlsUrl()) {
            return false;
        }

        return true;
    }

    private boolean preferSabrLive(MediaItemFormatInfo formatInfo) {
        return getMediaServiceData().isSabrLiveEnabled() && formatInfo.isLive() && formatInfo.containsSabrFormats();
    }

    private boolean acceptDashLive(MediaItemFormatInfo formatInfo) {
        if (getPlayerTweaksData().isHlsStreamsForced() && formatInfo.isLive() && formatInfo.containsHlsUrl()) {
            return false;
        }

        return formatInfo.isLive() && formatInfo.containsDashUrl();
    }

    @Override
    public void onMetadata(MediaItemMetadata metadata) {
        initRandomNext();
    }

    private void initRandomNext() {
        MediaServiceManager.instance().disposeActions();

        PlaybackView player = getPlayer();
        PlayerData playerData = getPlayerData();
        Video current = getVideo();

        if (player == null || playerData == null || current == null || current.playlistInfo == null ||
                playerData.getPlaybackMode() != PlayerConstants.PLAYBACK_MODE_SHUFFLE) {
            return;
        }

        // NOTE: Shuffle only user created playlists (size != -1)
        if (current.playlistInfo.getSize() > MIN_SHUFFLE_SIZE) {
            Video video = new Video();
            video.playlistId = current.playlistId;
            video.playlistIndex = Utils.getRandomIndex(current.playlistInfo.getCurrentIndex(), current.playlistInfo.getSize());
            MediaServiceManager.instance().loadMetadata(video, randomMetadata -> {
                if (randomMetadata.getNextVideo() == null) {
                    return;
                }

                current.nextMediaItem = SimpleMediaItem.from(randomMetadata);
                current.isShuffled = true;
                player.setNextTitle(Video.from(current.nextMediaItem));
            });
        }
        //else {
        //    VideoGroup topRow = player.getSuggestionsByIndex(0); // the playlist row
        //
        //    if (topRow != null && topRow.isChapters()) {
        //        topRow = player.getSuggestionsByIndex(1);
        //    }
        //
        //    if (topRow != null) {
        //        int currentIdx = topRow.indexOf(current);
        //        int randomIndex = Utils.getRandomIndex(currentIdx, topRow.getSize());
        //
        //        if (randomIndex != -1) {
        //            Video nextVideo = topRow.get(randomIndex);
        //            current.nextMediaItem = SimpleMediaItem.from(nextVideo);
        //            current.isShuffled = true;
        //            player.setNextTitle(nextVideo);
        //        }
        //    }
        //}
    }

    private int getPlaybackMode() {
        int playbackMode = getPlayerData().getPlaybackMode();

        Video video = getVideo();
        if (video != null && video.finishOnEnded) {
            playbackMode = PlayerConstants.PLAYBACK_MODE_CLOSE;
        } else if (video != null && video.belongsToShortsGroup() && getPlayerTweaksData().isLoopShortsEnabled()) {
            playbackMode = PlayerConstants.PLAYBACK_MODE_ONE;
        }
        return playbackMode;
    }

    /**
     * Fix stretched video for a couple milliseconds (before the onVideoSizeChanged gets called)
     */
    private void applyAspectRatio(MediaItemFormatInfo formatInfo) {
        if (getPlayer() == null) {
            return;
        }

        // Fix stretched video for a couple milliseconds (before the onVideoSizeChanged gets called)
        if (formatInfo.containsDashFormats()) {
            MediaFormat format = formatInfo.getAdaptiveFormats().get(0);
            int width = format.getWidth();
            int height = format.getHeight();
            boolean isShorts = width < height;
            if (width > 0 && height > 0 && (getPlayerData().getAspectRatio() == PlayerData.ASPECT_RATIO_DEFAULT || isShorts)) {
                getPlayer().setAspectRatio((float) width / height);
            } else {
                getPlayer().setAspectRatio(getPlayerData().getAspectRatio());
            }
        }
    }

    private void preloadNextVideoIfNeeded() {
        if (isEmbedPlayer() || getPlayer() == null || getVideo() == null || getVideo().isLive) {
            return;
        }

        if (getPlayer().getDurationMs() - getPlayer().getPositionMs() < 50_000) {
            MediaServiceManager.instance().loadFormatInfo(mSuggestionsController.getNext(), formatInfo -> {});
        }
    }

    private void checkOfferDeleteWatched(Video video) {
        if (getContext() == null || video == null || video.videoId == null || !video.isLocal) {
            return;
        }

        if (!com.liskovsoft.smartyoutubetv2.common.utils.VotOnboardingHelper.isStvot(getContext()) ||
                !com.liskovsoft.smartyoutubetv2.common.prefs.VotData.instance(getContext()).isDeleteAfterWatchingEnabled()) {
            return;
        }

        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(getContext());
        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job = coordinator.findCompletedJob(video.videoId);
        if (job == null) {
            return;
        }

        long fileSize = coordinator.getStorage().getPublishedFileSize(job.getPublishedUri());
        String sizeStr = com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadUiMapper.INSTANCE.formatSize(fileSize);
        String prompt = getContext().getString(R.string.vox_download_post_watch_prompt, sizeStr);

        List<OptionItem> options = new ArrayList<>();
        options.add(UiOptionItem.from(getContext().getString(R.string.vox_download_post_watch_delete), optionItem -> {
            coordinator.deleteDownload(job.getDownloadId());
            getAppDialogPresenter().closeDialog();
        }));
        options.add(UiOptionItem.from(getContext().getString(R.string.vox_download_post_watch_keep), optionItem -> {
            getAppDialogPresenter().closeDialog();
        }));

        getAppDialogPresenter().appendStringsCategory(prompt, options);
        getAppDialogPresenter().showDialog(prompt);
    }
}
