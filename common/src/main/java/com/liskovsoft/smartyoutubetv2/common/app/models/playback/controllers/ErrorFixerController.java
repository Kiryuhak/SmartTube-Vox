package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.annotation.SuppressLint;

import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrBackoffError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrPoTokenError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrReloadPlayerError;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.misc.BufferingDetector;
import com.liskovsoft.smartyoutubetv2.common.misc.BufferingDetector.OnLongBuffering;
import com.liskovsoft.smartyoutubetv2.common.misc.NetworkEngineRecoveryPolicy;
import com.liskovsoft.smartyoutubetv2.common.misc.PlayerCacheRecoveryPolicy;
import com.liskovsoft.smartyoutubetv2.common.misc.YouTubePlayerCacheManager;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory;
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode;
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerTracker;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerRecoveryController;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerRecoveryPolicy;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerRecoveryState;

public class ErrorFixerController extends BasePlayerController implements OnLongBuffering {
    private static final String TAG = ErrorFixerController.class.getSimpleName();
    private static final long STREAM_END_THRESHOLD_MS = 180_000;
    private static final long VIDEO_END_THRESHOLD_MS = 3_000;
    private static final int MAX_SABR_ERROR_FIX_ATTEMPTS = 1;
    private final BufferingDetector mBufferingDetector = new BufferingDetector(this);
    private final NetworkEngineRecoveryPolicy mNetworkRecoveryPolicy = new NetworkEngineRecoveryPolicy();
    private final PlayerCacheRecoveryPolicy mPlayerCacheRecoveryPolicy = new PlayerCacheRecoveryPolicy();
    private VideoLoaderController mVideoLoaderController;
    private int mOomRecoveryAttempts = 0;
    private int mLiveBufferingRecoveryCount = 0;
    private VoxPlayerRecoveryController mRecoveryController;

    private final VoxPlayerRecoveryController.PlayerRecoveryActionHandler mRecoveryActionHandler = new VoxPlayerRecoveryController.PlayerRecoveryActionHandler() {
        @Override
        public void onSourceRefreshRequested(long targetPositionMs, boolean playWhenReady, long gen) {
            Log.w(TAG, "Recovery: refreshing source at targetPosMs=" + targetPositionMs);
            if (mVideoLoaderController != null && mVideoLoaderController.canFallbackToSabr()) {
                Log.w(TAG, "Recovery: DASH transport stalled at startup. Executing DASH -> SABR fallback.");
                Map<String, String> ctx = new HashMap<>();
                ctx.put("posMs", String.valueOf(targetPositionMs));
                ctx.put("gen", String.valueOf(gen));
                VoxSafeLogger.warn(
                    VoxLogCategory.PLAYER,
                    VoxLogCode.SABR_FALLBACK,
                    "DASH transport stall, fallback to SABR with preserved position",
                    ctx
                );
                mVideoLoaderController.activateSabrFallback();
                Video video = getVideo();
                if (video != null && targetPositionMs >= 0) {
                    video.pendingPosMs = targetPositionMs;
                }
                if (getPlayer() != null) {
                    getPlayer().setPlayWhenReady(playWhenReady);
                }
                mVideoLoaderController.reloadVideo();
                return;
            }

            if (mVideoLoaderController != null && mVideoLoaderController.isSabrPlaying()) {
                mVideoLoaderController.activateSabrCooldown();
            }

            YouTubePlayerCacheManager.invalidatePlayerCache(getContext());
            YouTubeServiceManager.instance().switchNextClientNow();
            Video video = getVideo();
            if (video != null && targetPositionMs >= 0) {
                video.pendingPosMs = targetPositionMs;
            }
            if (getPlayer() != null) {
                getPlayer().setPlayWhenReady(playWhenReady);
            }
            if (mVideoLoaderController != null) {
                mVideoLoaderController.reloadVideo();
            }
        }

        @Override
        public void onEngineSwitchRequested(int nextEngine, long targetPositionMs, boolean playWhenReady, long gen) {
            Log.w(TAG, "Recovery: switching engine to " + nextEngine + " at targetPosMs=" + targetPositionMs);
            if (mVideoLoaderController != null && mVideoLoaderController.isSabrPlaying()) {
                mVideoLoaderController.activateSabrCooldown();
            }
            getPlayerTweaksData().setRuntimeFallbackEngine(nextEngine);
            YouTubePlayerCacheManager.invalidatePlayerCache(getContext());
            Video video = getVideo();
            if (video != null && targetPositionMs >= 0) {
                video.pendingPosMs = targetPositionMs;
            }
            if (getPlayer() != null) {
                getPlayer().setPlayWhenReady(playWhenReady);
            }
            if (mVideoLoaderController != null) {
                mVideoLoaderController.restartEngine();
            }
        }

        @Override
        public boolean onQualityFallbackRequested(long targetPositionMs, boolean playWhenReady, long gen) {
            Log.w(TAG, "Recovery: quality fallback requested at targetPosMs=" + targetPositionMs);
            return handleQualityFallback(targetPositionMs, playWhenReady);
        }

        @Override
        public void onRecoverySucceeded(long gen) {
            Log.i(TAG, "Recovery: succeeded for generation " + gen);
        }

        @Override
        public void onRecoveryFailed(long gen, Runnable onRetry) {
            onRecoveryFailed(gen, "UNKNOWN", onRetry);
        }

        @Override
        public void onRecoveryFailed(long gen, String failureReason, Runnable onRetry) {
            Log.e(TAG, "Recovery: failed for generation " + gen + ", reason: " + failureReason);
            String r = failureReason != null ? failureReason.toUpperCase() : "";
            boolean isDns = r.contains("DNS") || r.contains("UNKNOWN_HOST");
            boolean isProvenNetwork = r.contains("CONNECT") || r.contains("HTTP") || r.contains("NETWORK") ||
                    r.contains("SOCKET") || r.contains("TIMEOUT") || r.contains("SSL");
            int messageResId;
            if (isDns) {
                messageResId = R.string.vox_player_dns_error_message;
            } else if (isProvenNetwork) {
                messageResId = R.string.vox_player_recovery_exhausted_message;
            } else {
                messageResId = R.string.vox_player_recovery_playback_exhausted_message;
            }
            String message = getContext().getString(messageResId);

            if (getPlayer() != null) {
                getPlayer().showProgressBar(false);
                getPlayer().setTitle(message);
                getPlayer().setPlayWhenReady(false);
            }
            AppDialogPresenter dialog = getAppDialogPresenter();
            if (dialog != null) {
                List<OptionItem> options = new ArrayList<>();
                options.add(UiOptionItem.from(getContext().getString(R.string.vox_player_recovery_retry), item -> {
                    dialog.closeDialog();
                    onRetry.run();
                }));
                options.add(UiOptionItem.from(getContext().getString(R.string.vox_player_recovery_back), item -> {
                    dialog.closeDialog();
                    if (getPlayer() != null) {
                        getPlayer().finish();
                    }
                }));
                dialog.appendStringsCategory(message, options);
                dialog.showDialog(message);
            }
        }

        @Override
        public void showRecoveryOverlay(int messageResId) {
            MessageHelpers.showLongMessage(getContext(), messageResId);
        }

        @Override
        public void hideRecoveryOverlay() {
        }

        @Override
        public void hideBufferingSpinner() {
            if (getPlayer() != null) {
                getPlayer().showProgressBar(false);
            }
        }
    };

    private String mSabrErrorFixVideoId;
    private int mSabrErrorFixAttempts;

    @Override
    public void onInit() {
        mVideoLoaderController = getController(VideoLoaderController.class);
        mOomRecoveryAttempts = 0;
        mLiveBufferingRecoveryCount = 0;
        mRecoveryController = new VoxPlayerRecoveryController(mRecoveryActionHandler);
    }

    public VoxPlayerRecoveryController getRecoveryController() {
        return mRecoveryController;
    }

    @Override
    public void onEngineError(int type, int rendererIndex, Throwable error) {
        Log.e(TAG, "Player error occurred: %s. Trying to fix…", type);

        mBufferingDetector.reset();
        runEngineErrorAction(type, rendererIndex, error);
    }

    @Override
    public void onLongBuffering() {
        if (getPlayer() == null) {
            return;
        }

        if (getPlayer() != null && getPlayer().isPlaying()) {
            mBufferingDetector.onStopBuffering();
            return;
        }

        Log.w(TAG, "Stall recovery: reason=continuous_player_buffering, live=%s, engine=%s, positionMs=%s",
                getVideo() != null && getVideo().isLive,
                getPlayerTweaksData().getPlayerDataSource(),
                getPlayer() != null ? getPlayer().getPositionMs() : -1L);

        if (mRecoveryController != null && (mRecoveryController.getState() == VoxPlayerRecoveryState.FAILED
                || mRecoveryController.getState() == VoxPlayerRecoveryState.RECOVERY_EXHAUSTED
                || mRecoveryController.isRecovering())) {
            Log.w(TAG, "onLongBuffering: Recovery in state %s. Skipping ErrorFixer engine restart.", mRecoveryController.getState());
            return;
        }

        MediaItemFormatInfo formatInfo = mVideoLoaderController != null ? mVideoLoaderController.getFormatInfo() : null;
        boolean isLiveOrDvr = (getVideo() != null && getVideo().isLive)
                || isPlayerLiveOrDynamic()
                || (formatInfo != null && (formatInfo.isLive() || formatInfo.isLiveContent()));

        if (isLiveOrDvr) {
            Log.w(TAG, "onLongBuffering: Live/DVR stream buffering is managed by VoxLiveStallRecoveryController. Skipping ErrorFixer intervention.");
            return;
        }

        if (com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPendingSeekCoordinator.instance().hasActivePendingSeek()) {
            Log.w(TAG, "onLongBuffering: User seek is currently active and buffering. Skipping ErrorFixer reload to protect seek target.");
            return;
        }

        long currentPos = getPlayer() != null ? getPlayer().getPositionMs() : -1;
        Video currentVideo = getVideo();
        if (currentVideo != null && currentVideo.pendingPosMs <= 0 && currentPos > 0) {
            currentVideo.pendingPosMs = currentPos;
        }

        Throwable unthrownError = getPlayer() != null ? getPlayer().getUnthrownError() : null;
        if (unthrownError != null) {
            runEngineErrorAction(PlayerEventListener.ERROR_TYPE_UNEXPECTED, PlayerEventListener.RENDERER_INDEX_UNKNOWN, unthrownError);
            return;
        }
        if (isStreamEnded() || isVideoNearEnd()) {
            getMainController().onPlayEnd();
        } else if (isOfflineVideo() && isSubtitlesEnabled()) {
            // Long loading subtitles cause hangs
            if (mVideoLoaderController != null && mVideoLoaderController.isSabrPlaying()) {
                mVideoLoaderController.activateSabrCooldown();
            }
            disableSubtitles();
            mVideoLoaderController.reloadVideo();
        } else if (!mBufferingDetector.isPlayable()) {
            if (mVideoLoaderController != null && mVideoLoaderController.isSabrPlaying()) {
                mVideoLoaderController.activateSabrCooldown();
            }
            if (getPlayerTweaksData().getPlayerDataSource() != PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP
                && getPlayerTweaksData().getPreferredDnsType() != PlayerTweaksData.DNS_TYPE_SYSTEM
                && !getPlayerTweaksData().isNetworkErrorFixingDisabled()) {
                // Wrong DNS resolving could cause hanging at start
                // Do switch to only engine that respects custom DNS settings
                MessageHelpers.showLongMessage(getContext(), R.string.vox_fixing_connection);
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.NETWORK,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.DNS_RECOVERY_STARTED,
                        "DNS resolution recovery started: switching network engine to OKHTTP"
                );
                getPlayerTweaksData().setRuntimeFallbackEngine(PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP);
                mVideoLoaderController.restartEngine();
            } else {
                // Also, some clients like ANDROID_REEL may just hang at start
                MessageHelpers.showLongMessage(getContext(), R.string.vox_fixing_connection);
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.NETWORK,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.NETWORK_ERROR,
                        "Stalled client detected: switching next client"
                );
                if (mVideoLoaderController != null && mVideoLoaderController.canFallbackToSabr()) {
                    mVideoLoaderController.activateSabrFallback();
                } else {
                    if (mVideoLoaderController != null && mVideoLoaderController.isSabrPlaying()) {
                        mVideoLoaderController.activateSabrCooldown();
                    }
                    YouTubeServiceManager.instance().switchNextClientNow();
                }
                mVideoLoaderController.reloadVideo();
            }
        } else {
            if (mVideoLoaderController != null && mVideoLoaderController.isSabrPlaying()) {
                mVideoLoaderController.activateSabrCooldown();
            }
            // SABR may hang if the server issues a high backoffTime
            mVideoLoaderController.restartEngine();
        }
    }

    @Override
    public void onBuffering() {
        boolean shouldArmDetector = (getPlayer() == null || getPlayer().getPlayWhenReady())
                && (mRecoveryController == null || !mRecoveryController.isTerminalFailed());
        if (shouldArmDetector) {
            mBufferingDetector.onStartBuffering();
        }
        if (mRecoveryController != null && getPlayer() != null) {
            mRecoveryController.onBufferingStarted(
                getPlayer().getPositionMs(),
                getPlayer().getBufferedPositionMs(),
                getPlayer().getPlayWhenReady()
            );
        }
    }

    @Override
    public void onSeekPositionChanged(long positionMs) {
        if (mRecoveryController != null) {
            mRecoveryController.onSeekRequested(positionMs);
        }
    }

    @Override
    public void onSeekEnd() {
        mBufferingDetector.reset();
        if (mRecoveryController != null && getPlayer() != null) {
            mRecoveryController.onSeekProcessed(getPlayer().getPositionMs(), getPlayer().getBufferedPositionMs());
        }
        // Needed to detect additional buffering (e.g. hanged clients) when actively trying to play.
        if ((getPlayer() == null || getPlayer().getPlayWhenReady())
                && (mRecoveryController == null || !mRecoveryController.isTerminalFailed())) {
            mBufferingDetector.onStartBuffering();
        }
    }

    @Override
    public void onPlay() {
        mNetworkRecoveryPolicy.onPlaybackProgress();
        mPlayerCacheRecoveryPolicy.onPlaybackStarted();
        mLiveBufferingRecoveryCount = 0;
        mBufferingDetector.onStopBuffering();
        if (mRecoveryController != null && getPlayer() != null) {
            mRecoveryController.onPlaybackProgress(
                getPlayer().getPositionMs(),
                getPlayer().getBufferedPositionMs()
            );
        }
    }

    @Override
    public void onTickle() {
        super.onTickle();
        if (mRecoveryController != null && getPlayer() != null) {
            long posMs = getPlayer().getPositionMs();
            long bufMs = getPlayer().getBufferedPositionMs();
            boolean isPlaying = getPlayer().isPlaying();
            boolean playWhenReady = getPlayer().getPlayWhenReady();

            FormatItem format = getPlayer().getVideoFormat();
            if (format != null) {
                String codec = format.getFormatId();
                int height = format.getHeight();
                long bitrate = format.getTrack() != null && format.getTrack().format != null ? format.getTrack().format.bitrate : 0L;
                mRecoveryController.updateMediaTrackInfo(codec, height, bitrate);
            }

            long renderedFrames = getPlayer().getRenderedVideoFramesCount();
            boolean hasActiveVideo = format != null && !getPlayer().isEngineBlocked();
            mRecoveryController.onPlaybackCheck(posMs, bufMs, isPlaying, playWhenReady, renderedFrames, hasActiveVideo);

            if (isPlaying) {
                mBufferingDetector.onStopBuffering();
                mRecoveryController.onPlaybackProgress(posMs, bufMs);
            } else {
                mRecoveryController.onBufferProgress(bufMs, playWhenReady);
            }
        }

        Throwable unthrownError = getPlayer() != null ? getPlayer().getUnthrownError() : null;
        if (unthrownError != null) {
            if (mRecoveryController == null || (!mRecoveryController.isTerminalFailed() && !mRecoveryController.isRecovering())) {
                runEngineErrorAction(PlayerEventListener.ERROR_TYPE_SOURCE, PlayerEventListener.RENDERER_INDEX_UNKNOWN, unthrownError);
            }
            return;
        }

        mSabrErrorFixAttempts = 0;
    }

    @Override
    public void onPause() {
        mBufferingDetector.reset();
        if (mRecoveryController != null) {
            mRecoveryController.onPaused();
        }
    }

    @Override
    public void onNewVideo(Video item) {
        mNetworkRecoveryPolicy.reset();
        mPlayerCacheRecoveryPolicy.reset();
        mOomRecoveryAttempts = 0;
        mLiveBufferingRecoveryCount = 0;
        mBufferingDetector.start();
        if (mRecoveryController != null) {
            long sessionId = System.currentTimeMillis();
            boolean isLive = item != null && item.isLive;
            int engine = getPlayerTweaksData() != null ? getPlayerTweaksData().getEffectivePlayerDataSource() : PlayerTweaksData.PLAYER_DATA_SOURCE_DEFAULT;
            String videoId = item != null ? item.videoId : null;
            mRecoveryController.onPlaybackStart(sessionId, isLive, engine, videoId);
        }
    }

    @Override
    public void onFinish() {
        mBufferingDetector.reset();
        mPlayerCacheRecoveryPolicy.reset();
        if (mRecoveryController != null) {
            mRecoveryController.reset();
        }
    }

    @Override
    public void onEngineReleased() {
        mBufferingDetector.reset();
        mPlayerCacheRecoveryPolicy.reset();
        // Do not reset mRecoveryController here: engine release occurs during recovery restart.
    }

    private void runEngineErrorAction(int type, int rendererIndex, Throwable error) {
        // Hide begin errors in embed mode (e.g. wrong date/time: unable to connect to...)
        if (isEmbedPlayer() && getPlayer() != null && getPlayer().getPositionMs() == 0) {
            getPlayer().finish();
            return;
        }

        // Url no longer works (e.g. live stream ended) or error on the last segment of a regular video.
        if (isStreamEnded() || isVideoNearEnd()) {
            getMainController().onPlayEnd();
            return;
        }

        if (mRecoveryController != null && (mRecoveryController.getState() == VoxPlayerRecoveryState.FAILED
                || mRecoveryController.getState() == VoxPlayerRecoveryState.RECOVERY_EXHAUSTED
                || mRecoveryController.isRecovering())) {
            Log.w(TAG, "runEngineErrorAction: Recovery in state %s. Skipping fallback.", mRecoveryController.getState());
            return;
        }

        if (applySabrReloadPlayerAction(error)) {
            return;
        }

        if (applySabrBackoffAction(error)) {
            return;
        }

        if (mVideoLoaderController != null && mVideoLoaderController.isSabrPlaying()) {
            Log.w(TAG, "Playback error during SABR transport. Initiating safe fallback to DASH.");
            mVideoLoaderController.activateSabrCooldown();
            long posMs = getPlayer() != null ? getPlayer().getPositionMs() : 0L;
            Video video = getVideo();
            if (video != null && posMs > 0) {
                video.pendingPosMs = posMs;
            }
            if (getPlayer() != null) {
                getPlayer().setPositionMs(posMs);
            }
            Map<String, String> ctx = new HashMap<>();
            ctx.put("preservedPositionMs", String.valueOf(posMs));
            ctx.put("errorType", String.valueOf(type));
            VoxSafeLogger.warn(
                VoxLogCategory.PLAYER,
                VoxLogCode.SABR_FALLBACK,
                "SABR transport error, fallback to DASH with preserved position",
                ctx
            );
            MediaItemFormatInfo formatInfo = mVideoLoaderController.getFormatInfo();
            if (formatInfo != null && !formatInfo.containsDashFormats()) {
                Log.w(TAG, "SABR error and formatInfo has no DASH formats. Invalidating cache and switching client.");
                YouTubeServiceManager.instance().invalidateCache();
                YouTubeServiceManager.instance().switchNextClientNow();
            }
            mVideoLoaderController.reloadVideo();
            return;
        }

        long posMs = getPlayer() != null ? getPlayer().getPositionMs() : 0L;
        boolean playWhenReady = getPlayer() == null || getPlayer().getPlayWhenReady();
        if (mRecoveryController != null && mRecoveryController.handlePlayerError(error, posMs, playWhenReady)) {
            Log.w(TAG, "Player error handled by VoxPlayerRecoveryController: %s", error != null ? error.getMessage() : "unknown");
            return;
        }

        applyEngineErrorAction(type, rendererIndex, error);
    }

    private static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        Throwable curr = error;
        for (int depth = 0; curr != null && depth < 16; depth++) {
            if (type.isInstance(curr)) {
                return type.cast(curr);
            }
            Throwable next = curr.getCause();
            if (next == curr) {
                break;
            }
            curr = next;
        }
        return null;
    }

    /**
     * SABR server sent ReloadPlayerResponse. It won't send any media until the player response is re-fetched with the token.
     */
    private boolean applySabrReloadPlayerAction(Throwable error) {
        if (error == null) {
            return false;
        }
        SabrReloadPlayerError reloadError = findCause(error, SabrReloadPlayerError.class);
        Video video = getVideo();

        if (reloadError == null || video == null) {
            return false;
        }

        if (!Helpers.equals(video.videoId, mSabrErrorFixVideoId)) {
            mSabrErrorFixVideoId = video.videoId;
            mSabrErrorFixAttempts = 0;
        }

        // Reload doesn't help. Fallback to the common error handling (switch the client).
        if (++mSabrErrorFixAttempts > MAX_SABR_ERROR_FIX_ATTEMPTS) {
            return false;
        }

        MessageHelpers.showLongMessage(getContext(), "%s. Attempt: %s", reloadError.getMessage(), mSabrErrorFixAttempts);

        YouTubeServiceManager.instance().reloadPlayerResponse(video.videoId, reloadError.reloadPlaybackToken);
        mVideoLoaderController.reloadVideo();

        return true;
    }

    /**
     * The server told us to back off, honor it instead of re-requesting
     * immediately - otherwise we burn exactly the waiting period the server asked for.
     */
    private boolean applySabrBackoffAction(Throwable error) {
        if (error == null) {
            return false;
        }
        SabrBackoffError backoffError = findCause(error, SabrBackoffError.class);
        Video video = getVideo();

        if (backoffError == null || video == null) {
            return false;
        }

        if (!Helpers.equals(video.videoId, mSabrErrorFixVideoId)) {
            mSabrErrorFixVideoId = video.videoId;
            mSabrErrorFixAttempts = 0;
        }

        // Reload doesn't help. Fallback to the common error handling (switch the client).
        if (++mSabrErrorFixAttempts > MAX_SABR_ERROR_FIX_ATTEMPTS) {
            return false;
        }

        MessageHelpers.showLongMessage(getContext(), "%s. Attempt: %s", backoffError.getMessage(), mSabrErrorFixAttempts);

        // SABR may hang if the server issues a high backoffTime
        YouTubeServiceManager.instance().invalidateFormatCache();
        mVideoLoaderController.reloadVideo();

        return true;
    }

    private void applyEngineErrorAction(int type, int rendererIndex, Throwable error) {
        boolean restartEngine = true;
        boolean showMessage = true;
        String errorContent = error != null ? error.getMessage() : null;
        String errorTitle = getErrorTitle(type, rendererIndex);
        String errorMessage = errorTitle + "\n" + errorContent;

        if (Helpers.startsWithAny(errorContent, "Unable to connect to")) {
            // No internet connection or WRONG DATE on the device
            // Recently this message starting to show for other unknown reasons
            if (!getPlayerTweaksData().isNetworkErrorFixingDisabled()) {
                switchNextEngine();
            }
        } else if (isOutOfMemory(error)) {
            if (mOomRecoveryAttempts < 1) {
                mOomRecoveryAttempts++;
                Log.w(TAG, "Attempting bounded OutOfMemory recovery (attempt 1/1)");
                System.gc();
                VoxPlayerTracker.onPlayerRecreated();
                if (mVideoLoaderController != null) {
                    mVideoLoaderController.restartEngine();
                }
                return;
            } else {
                Log.e(TAG, "OutOfMemory recovery attempts exhausted");
                String oomMsg = getContext().getString(R.string.vox_player_oom_error);
                MessageHelpers.showLongMessage(getContext(), oomMsg);
                if (getPlayer() != null) {
                    getPlayer().setTitle(oomMsg);
                    getPlayer().setPlayWhenReady(false);
                }
                return;
            }
        } else if (Helpers.containsAny(errorContent, "Exception in CronetUrlRequest") && !getPlayerTweaksData().isNetworkErrorFixingDisabled()) {
            if (getVideo() != null && !getVideo().isLive) { // Finished live stream may provoke errors in Cronet
                getPlayerTweaksData().setRuntimeFallbackEngine(PlayerTweaksData.PLAYER_DATA_SOURCE_DEFAULT);
            } else {
                restartEngine = false;
            }
        } else if (type == PlayerEventListener.ERROR_TYPE_SOURCE && rendererIndex == PlayerEventListener.RENDERER_INDEX_UNKNOWN) {
            // NOTE: Starts with any (url deciphered incorrectly)
            // "Response code: 403" (poToken error, forbidden)
            // "Response code: 404" (not sure whether below helps)
            // "Response code: 503" (not sure whether below helps)
            // "Response code: 400" (not sure whether below helps)
            // "Response code: 429" (subtitle error, too many requests)
            // "Response code: 500" (subtitle error, generic server error)

            // NOTE: Fixing too many requests or network issues
            // NOTE: All these errors have unknown renderer (-1)
            // "Unable to connect to", "Invalid NAL length", "Response code: 421",
            // "Response code: 404", "Response code: 429", "Invalid integer size",
            // "Unexpected ArrayIndexOutOfBoundsException", "Unexpected IndexOutOfBoundsException"

            restartEngine = false;
            showMessage = false;

            boolean isGeneralError = Helpers.startsWithAny(errorContent, "Response code: 429", "Response code: 500");
            boolean is403Error = Helpers.containsAny(errorContent, "403") || Helpers.startsWithAny(errorContent, "Response code: 403");
            if (isGeneralError && isSubtitlesEnabled()) {
                disableSubtitles(); // Response code: 429
            } else if (isGeneralError && getPlayerTweaksData().isHighBitrateFormatsEnabled()) {
                getPlayerTweaksData().setHighBitrateFormatsEnabled(false); // Response code: 429
            } else if (is403Error) {
                PlayerCacheRecoveryPolicy.Error403Type errorType = mPlayerCacheRecoveryPolicy.evaluate403Error(mBufferingDetector.isPlayable());
                long positionMs = getPlayer() != null ? getPlayer().getPositionMs() : 0L;
                int retryCount = mPlayerCacheRecoveryPolicy.getSource403Count();
                String engine = getPlayerTweaksData() != null ? String.valueOf(getPlayerTweaksData().getPlayerDataSource()) : "unknown";

                if (errorType == PlayerCacheRecoveryPolicy.Error403Type.RECOVERABLE_403) {
                    Log.w(TAG, "Recoverable 403 error (count=%d). Invalidate stale player cache, switch client and refresh source.",
                            retryCount);

                    Map<String, String> ctx = new HashMap<>();
                    ctx.put("recoveryAttempt", "1");
                    ctx.put("recoveryEngine", engine);
                    ctx.put("recoveryResult", "RETRYING");
                    ctx.put("preservedPositionMs", String.valueOf(positionMs));
                    ctx.put("retryCount", String.valueOf(retryCount));
                    VoxSafeLogger.warn(
                            VoxLogCategory.PLAYER,
                            VoxLogCode.PLAYER_RECOVERABLE_403,
                            "Обнаружена восстановимая ошибка HTTP 403 источника. Сброс кэша и обновление ссылки.",
                            ctx
                    );

                    YouTubePlayerCacheManager.invalidatePlayerCache(getContext());
                    YouTubeServiceManager.instance().switchNextClientNow();
                    showMessage = false;
                    restartEngine = false; // reloadVideo() will reload the video at preserved playback position
                } else {
                    Log.e(TAG, "Terminal 403 error: recovery already attempted for this session, stopping retry loop.");

                    Map<String, String> ctx = new HashMap<>();
                    ctx.put("recoveryAttempt", "FINAL");
                    ctx.put("recoveryEngine", engine);
                    ctx.put("recoveryResult", "FAILED");
                    ctx.put("preservedPositionMs", String.valueOf(positionMs));
                    ctx.put("retryCount", String.valueOf(retryCount));
                    VoxSafeLogger.error(
                            VoxLogCategory.PLAYER,
                            VoxLogCode.PLAYER_FINAL_403,
                            "Неустранимая ошибка воспроизведения HTTP 403 (доступ запрещён сервером)",
                            ctx,
                            error
                    );

                    MessageHelpers.showLongMessage(getContext(), errorMessage);
                    if (getPlayer() != null) {
                        getPlayer().showProgressBar(false);
                        getPlayer().setTitle(errorContent);
                        getPlayer().setPlayWhenReady(false);
                    }
                    // Prevent infinite reload loop on permanently forbidden/blocked streams
                    return;
                }
            } else if (!mBufferingDetector.isPlayable()) {
                // The stream fails instantly if nParam isn't correct.
                // Note, nParam generation strictly tied to the client but some reported that OkHttp could help.
                YouTubeServiceManager.instance().switchNextClientNow();
                showMessage = true;
            } else {
                YouTubeServiceManager.instance().switchNextClient(); // Response code: other source errors
            }
        } else if (type == PlayerEventListener.ERROR_TYPE_RENDERER && rendererIndex == PlayerEventListener.RENDERER_INDEX_SUBTITLE) {
            // "Response code: 429" (subtitle error)
            // "Response code: 500" (subtitle error)
            disableSubtitles();
            restartEngine = false;
        } else if (type == PlayerEventListener.ERROR_TYPE_RENDERER && rendererIndex == PlayerEventListener.RENDERER_INDEX_VIDEO) {
            FormatItem savedVideoFormat = getPlayerData().getFormat(FormatItem.TYPE_VIDEO);
            FormatItem fallbackFormat = FormatItem.VIDEO_FHD_AVC_30;
            getPlayerData().setTempVideoFormat(fallbackFormat);
            if (getPlayer() != null) {
                getPlayer().setFormat(fallbackFormat);
            }
            Map<String, String> ctx = new HashMap<>();
            ctx.put("reason", "RENDERER_ERROR_VIDEO_DECODER");
            ctx.put("rendererIndex", String.valueOf(rendererIndex));
            ctx.put("originalPreference", savedVideoFormat != null && savedVideoFormat.getTitle() != null ? savedVideoFormat.getTitle().toString() : "default");
            ctx.put("appliedFallback", fallbackFormat.getTitle() != null ? fallbackFormat.getTitle().toString() : "FHD_AVC_30");
            ctx.put("scope", "SESSION_ONLY");
            ctx.put("videoId", getVideo() != null ? getVideo().videoId : "unknown");
            VoxSafeLogger.warn(
                    VoxLogCategory.PLAYER,
                    VoxLogCode.PLAYER_DECODER_FALLBACK,
                    "Сбой декодера видео: качество временно снижено до 1080p AVC только для текущего видео",
                    ctx
            );
            MessageHelpers.showMessage(getContext(), R.string.vox_decoder_fallback_session_toast);
            if (getPlayerTweaksData().isSWDecoderForced()) {
                getPlayerTweaksData().setSWDecoderForced(false);
            } else {
                restartEngine = false;
            }
        } else if (type == PlayerEventListener.ERROR_TYPE_RENDERER && rendererIndex == PlayerEventListener.RENDERER_INDEX_AUDIO) {
            FormatItem fallbackFormat = FormatItem.AUDIO_HQ_MP4A;
            getPlayerData().setTempAudioFormat(fallbackFormat);
            if (getPlayer() != null) {
                getPlayer().setFormat(fallbackFormat);
            }
            restartEngine = false;
        } else if (type == PlayerEventListener.ERROR_TYPE_UNEXPECTED) {
            if (error instanceof SabrPoTokenError) {
                YouTubeServiceManager.instance().switchNextClient();
            } else if (error instanceof NullPointerException) {
                // SABR extractor throws NPE on subtitle error
                // NOTE: the engine should be restarted
                disableSubtitles();
            } else if (Helpers.startsWithAny(errorContent,
                    "Buffer too small", "Invalid to call at Released state; only valid in executing state")) {
                // IllegalStateException: Buffer too small (5242880 < 7208383)
                // NOTE: The bug. Avoid calling reloadVideo() after lowering the quality.
                // This will change current format to 'Disabled'. Do restartEngine() instead.
                lowerVideoQuality(); // NOTE: restart engine required
            }
        }

        if (showMessage) {
            MessageHelpers.showLongMessage(getContext(), errorMessage);
            if (getPlayer() != null) {
                getPlayer().setTitle(errorContent);
            }
        }

        if (restartEngine) {
            mVideoLoaderController.restartEngine();
        } else {
            // Need at least to reload the video because the player becomes idle after error
            mVideoLoaderController.reloadVideo();
        }
    }

    @SuppressLint("StringFormatMatches")
    private String getErrorTitle(int type, int rendererIndex) {
        String errorTitle;
        int msgResId;

        switch (type) {
            // Some ciphered data could be outdated.
            // Might happen when the app wasn't used quite a long time.
            case PlayerEventListener.ERROR_TYPE_SOURCE:
                switch (rendererIndex) {
                    case PlayerEventListener.RENDERER_INDEX_VIDEO:
                        msgResId = R.string.msg_player_error_video_source;
                        break;
                    case PlayerEventListener.RENDERER_INDEX_AUDIO:
                        msgResId = R.string.msg_player_error_audio_source;
                        break;
                    case PlayerEventListener.RENDERER_INDEX_SUBTITLE:
                        msgResId = R.string.msg_player_error_subtitle_source;
                        break;
                    default:
                        msgResId = R.string.unknown_source_error;
                }
                errorTitle = getContext().getString(msgResId);
                break;
            case PlayerEventListener.ERROR_TYPE_RENDERER:
                switch (rendererIndex) {
                    case PlayerEventListener.RENDERER_INDEX_VIDEO:
                        msgResId = R.string.msg_player_error_video_renderer;
                        break;
                    case PlayerEventListener.RENDERER_INDEX_AUDIO:
                        msgResId = R.string.msg_player_error_audio_renderer;
                        break;
                    case PlayerEventListener.RENDERER_INDEX_SUBTITLE:
                        msgResId = R.string.msg_player_error_subtitle_renderer;
                        break;
                    default:
                        msgResId = R.string.unknown_renderer_error;
                }
                errorTitle = getContext().getString(msgResId);
                break;
            case PlayerEventListener.ERROR_TYPE_UNEXPECTED:
                errorTitle = getContext().getString(R.string.player_unexpected_error);
                break;
            default:
                errorTitle = getContext().getString(R.string.msg_player_error, type);
                break;
        }

        return errorTitle;
    }

    public void runFormatErrorAction(Throwable error) {
        if (getPlayer() == null) {
            return;
        }

        if (isEmbedPlayer()) {
            getPlayer().finish();
            return;
        }

        String message = error.getMessage();
        String className = error.getClass().getSimpleName();
        String fullMsg = String.format("loadFormatInfo error: %s: %s", className, Utils.getStackTraceAsString(error));
        Log.e(TAG, fullMsg);

        if (!Helpers.containsAny(message, "fromNullable result is null")) {
            MessageHelpers.showLongMessage(getContext(), fullMsg);
            if (getPlayer() != null) {
                getPlayer().setTitle(fullMsg);
            }
        }

        if (Utils.fixRetrofitErrors(getContext(), error)) {
            return;
        }

        if (Helpers.containsAny(message, "Unexpected token", "Syntax error", "invalid argument") || // temporal fix
                Helpers.equalsAny(className, "PoTokenException", "BadWebViewException")) {
            YouTubeServiceManager.instance().switchNextClient();
            mVideoLoaderController.reloadVideo();
        } else if (Helpers.containsAny(message, "is not defined")) {
            YouTubeServiceManager.instance().invalidateCache();
            mVideoLoaderController.reloadVideo();
        } else {
            Log.e(TAG, "Probably no internet connection");
            mVideoLoaderController.reloadVideo();
        }
    }

    /**
     * Bad idea. Faster source is different among devices
     */
    private void enableFasterDataSource() {
        if (isFasterDataSourceEnabled() || getPlayerTweaksData().isManualEngineSelected()) {
            return;
        }

        getPlayerTweaksData().setRuntimeFallbackEngine(Utils.getFasterDataSource());
    }

    /**
     * Bad idea. Faster source is different among devices
     */
    private boolean isFasterDataSourceEnabled() {
        int fasterDataSource = Utils.getFasterDataSource();
        return getPlayerTweaksData().getEffectivePlayerDataSource() == fasterDataSource;
    }

    private void switchNextEngine() {
        int currentEngine = getPlayerTweaksData().getEffectivePlayerDataSource();
        int[] engineList = Utils.skipCronet() ?
                new int[] { PlayerTweaksData.PLAYER_DATA_SOURCE_DEFAULT, PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP } :
                new int[] { PlayerTweaksData.PLAYER_DATA_SOURCE_CRONET, PlayerTweaksData.PLAYER_DATA_SOURCE_DEFAULT, PlayerTweaksData.PLAYER_DATA_SOURCE_OKHTTP };
        long nowMs = System.currentTimeMillis();
        int nextEngine = mNetworkRecoveryPolicy.selectNextEngine(currentEngine, engineList, nowMs);

        if (nextEngine == currentEngine) {
            Log.w(TAG, "Network recovery: reconnect same engine=%s, switches=%s, elapsedSinceSwitchMs=%s",
                    currentEngine, mNetworkRecoveryPolicy.getSwitchCount(nowMs),
                    mNetworkRecoveryPolicy.elapsedSinceLastSwitch(nowMs));
            return;
        }

        Log.w(TAG, "Network recovery: switch engine %s -> %s, switches=%s",
                currentEngine, nextEngine, mNetworkRecoveryPolicy.getSwitchCount(nowMs));
        getPlayerTweaksData().setRuntimeFallbackEngine(nextEngine);
    }

    private boolean isSubtitlesEnabled() {
        return getPlayer() != null && !FormatItem.SUBTITLE_NONE.equals(getPlayer().getSubtitleFormat());
    }

    private void disableSubtitles() {
        getPlayerData().setTempSubtitleFormat(FormatItem.SUBTITLE_NONE);
        if (getPlayer() != null) {
            getPlayer().setFormat(FormatItem.SUBTITLE_NONE);
        }
    }

    private boolean isStreamEnded() {
        if (getPlayer() == null || getVideo() == null || !getVideo().isLiveEnd) {
            return false;
        }

        long durationMs = getPlayer().getDurationMs();
        return durationMs > 0 && durationMs - getPlayer().getPositionMs() < STREAM_END_THRESHOLD_MS;
    }

    private boolean isVideoNearEnd() {
        if (getPlayer() == null || !isOfflineVideo()) {
            return false;
        }

        long durationMs = getPlayer().getDurationMs();
        return durationMs > 0 && durationMs - getPlayer().getPositionMs() < VIDEO_END_THRESHOLD_MS;
    }

    private boolean isOfflineVideo() {
        if (getPlayer() == null || getVideo() == null) {
            return false;
        }

        return !getVideo().isLive && !getVideo().isLiveEnd;
    }

    /**
     * NOTE: The bug. Avoid calling reloadVideo() after lowering the quality.<br/>
     * This will change current format to 'Disabled'. Do reloadEngine() instead.
     */
    private void lowerVideoQuality() {
        if (getPlayer() == null) {
            return;
        }

        List<FormatItem> videoFormats = getPlayer().getVideoFormats();

        if (videoFormats == null) {
            return;
        }

        FormatItem videoFormat = getPlayer().getVideoFormat();

        // Limit by 720p
        if (Math.max(videoFormat.getWidth(), videoFormat.getHeight()) <= 1280) {
            return;
        }

        int idx = videoFormats.indexOf(videoFormat);
        int nextIdx = idx + 1;

        if (videoFormats.size() > nextIdx) {
            FormatItem formatItem = videoFormats.get(nextIdx);
            // This helps to persist the format between engine restart
            getPlayerData().setTempVideoFormat(formatItem);
        }
    }

    private boolean handleQualityFallback(long targetPositionMs, boolean playWhenReady) {
        if (getPlayer() == null) {
            return false;
        }

        FormatItem savedFormat = getPlayerData().getFormat(FormatItem.TYPE_VIDEO);
        if (savedFormat != null && savedFormat.isPreset()) {
            Log.w(TAG, "Quality fallback skipped: user has explicitly chosen format preset: %s", savedFormat.getTitle());
            return false;
        }

        List<FormatItem> videoFormats = getPlayer().getVideoFormats();
        if (videoFormats == null || videoFormats.isEmpty()) {
            return false;
        }

        FormatItem currentFormat = getPlayer().getVideoFormat();
        if (currentFormat == null) {
            return false;
        }

        int currentRes = Math.max(currentFormat.getWidth(), currentFormat.getHeight());
        if (currentRes < 1440) {
            return false;
        }

        int idx = videoFormats.indexOf(currentFormat);
        int nextIdx = idx + 1;

        if (videoFormats.size() > nextIdx) {
            FormatItem fallbackItem = videoFormats.get(nextIdx);
            Log.w(TAG, "Recovery: falling back quality from %s to %s for high-resolution stability", currentFormat.getTitle(), fallbackItem.getTitle());
            getPlayer().setFormat(fallbackItem);
            getPlayerData().setTempVideoFormat(fallbackItem);
            Video video = getVideo();
            if (video != null && targetPositionMs >= 0) {
                video.pendingPosMs = targetPositionMs;
            }
            if (mVideoLoaderController != null && mVideoLoaderController.isSabrPlaying()) {
                mVideoLoaderController.activateSabrCooldown();
            }
            if (mVideoLoaderController != null) {
                mVideoLoaderController.restartEngine();
            }
            return true;
        }

        return false;
    }

    private boolean isOutOfMemory(Throwable error) {
        Throwable curr = error;
        while (curr != null) {
            if (curr instanceof OutOfMemoryError || (curr.getMessage() != null && curr.getMessage().contains("OutOfMemoryError"))) {
                return true;
            }
            curr = curr.getCause();
        }
        return false;
    }

    private boolean isPlayerLiveOrDynamic() {
        if (getPlayer() instanceof com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController) {
            return ((com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController) getPlayer()).isLiveOrDynamic();
        }
        return false;
    }
}
