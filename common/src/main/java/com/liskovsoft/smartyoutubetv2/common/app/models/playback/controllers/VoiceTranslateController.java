package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;
import android.os.SystemClock;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData;
import com.liskovsoft.smartyoutubetv2.common.utils.AppDialogUtil;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.smartyoutubetv2.common.vot.TranslationAudioPlayer;
import com.liskovsoft.smartyoutubetv2.common.vot.VotAudioTrackHelper;
import com.liskovsoft.smartyoutubetv2.common.vot.VotAudioTrackHelper.TrackInfo;
import androidx.annotation.Nullable;
import com.liskovsoft.mediaserviceinterfaces.ServiceManager;
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.smartyoutubetv2.common.vot.VotClient;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import com.liskovsoft.smartyoutubetv2.common.vot.VotMediaFormatSelector;
import com.liskovsoft.smartyoutubetv2.common.vot.VotYouTubeAudioSource;
import com.liskovsoft.smartyoutubetv2.common.vot.VotErrorCategory;
import com.liskovsoft.smartyoutubetv2.common.vot.VotProgress;
import com.liskovsoft.smartyoutubetv2.common.vot.VotBackendProgressEstimator;
import com.liskovsoft.smartyoutubetv2.common.vot.VotProgressOverlay;
import com.liskovsoft.smartyoutubetv2.common.vot.VotProgressTimer;
import com.liskovsoft.smartyoutubetv2.common.vot.VotRequestGuard;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.SmartTubeYandexVotAudioSourceProvider;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApi;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotAudioUploadTransport;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotOrchestrator;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotPlaybackAdapter;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotLog;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotShadowController;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState;
import com.liskovsoft.smartyoutubetv2.common.vox.audio.VoxAdaptiveVolumeController;
import com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationServerFirstPipeline;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerUI;

import androidx.annotation.NonNull;
import android.os.Looper;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApiClient;
import com.liskovsoft.smartyoutubetv2.common.vot.VotHttpException;

import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;

/**
 * Yandex voice-over translation (EN→RU) alongside the main player.
 */
public class VoiceTranslateController extends BasePlayerController {
    private static final String TAG = "SmartTubeVOT";
    private static final int ACTION_VOICE_TRANSLATE = R.id.action_voice_translate;

    public static final int BTN_OFF = 0;
    public static final int BTN_PENDING = 1;
    public static final int BTN_ON = 2;
    public static final int BTN_ERROR = 3;

    public static final int BTN_STAGE_IDLE = 0;
    public static final int BTN_STAGE_PREPARING = 1;
    public static final int BTN_STAGE_REAL_PROGRESS = 2;
    public static final int BTN_STAGE_ATTACHING = 3;
    public static final int BTN_STAGE_ACTIVE = 4;
    public static final int BTN_STAGE_ERROR = 5;

    private static final int STATE_OFF = 0;
    private static final int STATE_PENDING = 1;
    private static final int STATE_ACTIVE = 2;
    private static final int STATE_READY = 3;

    private static final long SYNC_INTERVAL_MS = 1500L;
    private static final long SYNC_THRESHOLD_MS = 1800L;
    private static final long SYNC_SEEK_COOLDOWN_MS = 3500L;
    private static final long INITIAL_SYNC_GRACE_PERIOD_MS = 3000L;
    private static final long AUTO_TRANSLATE_RETRY_MS = 1000L;
    private static final int AUTO_TRANSLATE_MAX_RETRIES = 20;
    private static final long MAX_TOTAL_WAIT_MS = 25 * 60 * 1000L;
    private static final long PENDING_HEARTBEAT_TIMEOUT_MS = 180 * 1000L;
    private static final long PROGRESS_TICK_INTERVAL_MS = 1000L;
    public static final int MAX_TRANSLATION_RETRIES = 3;
    private static final int[] RETRY_BACKOFF_SEC = {5, 10, 15};

    private static final long MAX_REWIND_START_POSITION_MS = 15000L;
    private static final long MIN_REWIND_ELAPSED_DELTA_MS = 3000L;

    public enum TrackSwitchState {
        IDLE,
        WAITING_CONFIRMATION,
        SWITCHING_TO_ORIGINAL,
        STARTING_VOT,
        VOT_ACTIVE,
        RESTORING_PREVIOUS_TRACK
    }

    private TrackSwitchState mTrackSwitchState = TrackSwitchState.IDLE;
    private FormatItem mPendingOriginalFormat;
    private FormatItem mRestorableDubFormat;
    private String mTrackSwitchVideoId;
    private boolean mUserManuallyChangedTrack;
    private int mDubToOriginalSwitchCount = 0;

    private VotData mVotData;
    private com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguagePipeline mLanguagePipeline;
    private VotClient mVotClient;
    private TranslationAudioPlayer mTranslationPlayer;
    private Disposable mTranslationDisposable;
    private VotProgressOverlay mProgressOverlay;
    private final VotProgressTimer mProgressTimer = new VotProgressTimer();
    private final VotBackendProgressEstimator mOverlayProgress = new VotBackendProgressEstimator();
    private float mSavedMainVolume = 1f;
    private boolean mIsAudioDucked;
    private final VoxAdaptiveVolumeController mOldAdaptiveVolumeController = new VoxAdaptiveVolumeController(
            new VoxAdaptiveVolumeController.Bridge() {
                @Override
                public void setOriginalVideoVolume(float volume01) {
                    if (getPlayer() != null) {
                        getPlayer().setVolume(volume01);
                    }
                }

                @Override
                public float getOriginalVideoVolume() {
                    return getPlayer() != null ? getPlayer().getVolume() : 1.0f;
                }

                @Override
                public boolean isOriginalVideoMuted() {
                    return getPlayer() != null && getPlayer().getVolume() <= 0.001f;
                }

                @Override
                public void setOriginalVideoMuted(boolean muted) {
                    if (getPlayer() != null && muted) {
                        getPlayer().setVolume(0f);
                    }
                }

                @Override
                public boolean isTranslationPlaying() {
                    return mTranslationPlayer != null && mTranslationPlayer.isPlaying();
                }

                @Override
                public boolean isMainVideoPlaying() {
                    return getPlayer() != null && (getPlayer().isPlaying()
                            || (mPausedByTranslationPreparation && !mUserManuallyPaused));
                }
            }
    );
    private FormatItem mSavedAudioFormat;
    private boolean mUserArmed;
    private boolean mArmed;
    private boolean mTranslationRequestedByUser;
    private boolean mUserExplicitlySelectedOriginal;
    private String mPendingReadyAudioUrl;
    private YandexVotState mPendingReadyNewState;
    private io.reactivex.disposables.Disposable mSignedUrlRefreshDisposable;
    private int mState = STATE_OFF;
    private int mPendingEtaSec;
    private boolean mPendingToastShown;
    private boolean mDelayedWaitingShown;
    private String mPendingVideoUrl;
    private String mCurrentVideoId;
    private int mAutoTranslateRetryCount;
    private int mTranslationRetryCount;
    private int mRetrySecondsRemaining;
    private int mTranslationSessionId;
    private long mLastSyncSeekTimestamp;
    private long mRequestStartPositionMs;
    private boolean mRequestWasAutoTranslate;
    private boolean mUserSeekedDuringPreparation;
    private boolean mPausedByTranslationPreparation;
    private boolean mUserManuallyPaused;
    private boolean mIsMainPlayerBuffering;
    private final com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine mStateMachine =
            new com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine();

    private static volatile boolean sUseNewYandexBackend = true;
    private static volatile VoiceTranslateController sInstance;

    public static boolean isNewYandexBackendEnabled() {
        return sUseNewYandexBackend;
    }

    public static void setNewYandexBackendEnabled(boolean enabled) {
        YandexVotLog.i(TAG, "Feature flag USE_NEW_YANDEX_VOT_BACKEND set to: " + enabled);
        sUseNewYandexBackend = enabled;
    }

    public static void resetDefaultBackend() {
        sUseNewYandexBackend = true;
    }

    public static boolean isUserFlowActive() {
        VoiceTranslateController instance = sInstance;
        return instance != null && instance.mState != STATE_OFF;
    }

    public static VoiceTranslateController instance() {
        return sInstance;
    }

    public Map<String, Object> getTranslationDiagnosticsSummary() {
        return mStateMachine.getDiagnosticsSummary();
    }

    public boolean isPausedByTranslationPreparation() {
        return mPausedByTranslationPreparation;
    }

    public void setPausedByTranslationPreparation(boolean paused) {
        mPausedByTranslationPreparation = paused;
    }

    public boolean isUserManuallyPaused() {
        return mUserManuallyPaused;
    }

    public void setUserManuallyPaused(boolean paused) {
        mUserManuallyPaused = paused;
    }

    private YandexVotOrchestrator mYandexOrchestrator;
    private YandexVotPlaybackAdapter mYandexPlaybackAdapter;
    private boolean mIsNewBackendActive = false;
    private long mNewBackendGenerationId = 0;
    private boolean mNewBackendPlaybackStarted = false;
    private boolean mFallbackTriggered = false;
    private boolean mCachedUrlRefreshAttempted = false;
    private boolean mIgnoreNextProgrammaticTrackChange = false;
    private FormatItem mLastActiveAudioFormat;

    private void runOnMainThread(Runnable action) {
        try {
            if (Looper.getMainLooper() != null && Looper.myLooper() == Looper.getMainLooper()) {
                action.run();
                return;
            }
        } catch (Throwable ignored) {
            action.run();
            return;
        }
        Utils.post(action);
    }

    private final YandexVotOrchestrator.Listener mNewBackendOrchestratorListener = new YandexVotOrchestrator.Listener() {
        @Override
        public void onStateChanged(@NonNull YandexVotState state) {
            runOnMainThread(() -> onNewBackendStateChanged(state));
        }
    };

    private final YandexVotPlaybackAdapter.PlaybackStateListener mNewBackendPlaybackListener = new YandexVotPlaybackAdapter.PlaybackStateListener() {
        @Override
        public void onPlaybackActive(long generationId) {
            runOnMainThread(() -> {
                if (!isCurrentNewBackendSession(generationId)) return;
                Utils.removeCallbacks(mPostProcessWatchdogRunnable);
                if (mUserExplicitlySelectedOriginal) {
                    YandexVotLog.w(TAG, "Ignoring playback active because user explicitly selected original");
                    if (mYandexPlaybackAdapter != null) mYandexPlaybackAdapter.stop();
                    return;
                }
                mNewBackendPlaybackStarted = true;
                mOverlayProgress.onAudioAttachedAndSelected();
                long nowMs = android.os.SystemClock.elapsedRealtime();
                mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.READY, nowMs);
                mStateMachine.onAudioProgressCheck(
                        mYandexPlaybackAdapter != null ? mYandexPlaybackAdapter.getPositionMs() : 0L,
                        mYandexPlaybackAdapter != null ? mYandexPlaybackAdapter.getBufferedPositionMs() : 0L,
                        nowMs,
                        false
                );
                YandexVotLog.i(TAG, "VOT NEW backend: audible playback active, ducking original audio");
                logBackendTelemetrySnapshot("AUDIBLE_ACTIVE_NEW");
                duckMainAudio();
                setState(STATE_ACTIVE);
                Utils.removeCallbacks(mTrackSwitchTimeoutRunnable);
                if (mTrackSwitchState == TrackSwitchState.STARTING_VOT || mTrackSwitchState == TrackSwitchState.SWITCHING_TO_ORIGINAL) {
                    mTrackSwitchState = TrackSwitchState.VOT_ACTIVE;
                }
                if (mPausedByTranslationPreparation) {
                    mPausedByTranslationPreparation = false;
                    if (!mUserManuallyPaused && getPlayer() != null && !getPlayer().getPlayWhenReady()) {
                        getPlayer().setPlayWhenReady(true);
                    }
                }
                Map<String, String> activeCtx = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.createSafeDiagnosticsContext(
                        Math.max(0L, SystemClock.elapsedRealtime() - mRequestStartTimestamp),
                        "existing",
                        true,
                        votData().isLivelyVoiceEnabled() ? "live_voice" : "standard"
                );
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_ACTIVATED,
                        "Translation playback activated",
                        activeCtx
                );
                if (mTrackSwitchState == TrackSwitchState.STARTING_VOT) {
                    mTrackSwitchState = TrackSwitchState.VOT_ACTIVE;
                }
                if (mUserArmed && progressOverlay() != null) {
                    progressOverlay().showActivated(getActivity());
                }
                Utils.removeCallbacks(mSyncRunnable);
                Utils.postDelayed(mSyncRunnable, INITIAL_SYNC_GRACE_PERIOD_MS);
            });
        }

        @Override
        public void onPlaybackPaused(long generationId) {
            runOnMainThread(() -> {
                if (!isCurrentNewBackendSession(generationId)) return;
                YandexVotLog.i(TAG, "VOT NEW backend: playback paused");
                if (!mNewBackendPlaybackStarted) {
                    Utils.removeCallbacks(mPostProcessWatchdogRunnable);
                    if (mUserExplicitlySelectedOriginal) {
                        if (mYandexPlaybackAdapter != null) mYandexPlaybackAdapter.stop();
                        return;
                    }
                    mNewBackendPlaybackStarted = true;
                    mOverlayProgress.onAudioAttachedAndSelected();
                    mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.READY, android.os.SystemClock.elapsedRealtime());
                    setState(STATE_ACTIVE);
                    if (mTrackSwitchState == TrackSwitchState.STARTING_VOT) {
                        mTrackSwitchState = TrackSwitchState.VOT_ACTIVE;
                    }
                    if (mUserArmed && progressOverlay() != null) {
                        progressOverlay().showActivated(getActivity());
                    }
                    Utils.removeCallbacks(mSyncRunnable);
                    Utils.postDelayed(mSyncRunnable, INITIAL_SYNC_GRACE_PERIOD_MS);
                }
            });
        }

        @Override
        public void onPlaybackStopped(long generationId) {
            runOnMainThread(() -> {
                if (!isCurrentNewBackendSession(generationId)) return;
                YandexVotLog.i(TAG, "VOT NEW backend: playback stopped");
                restoreMainVolume();
            });
        }

        @Override
        public void onPlaybackError(long generationId, @NonNull String category) {
            runOnMainThread(() -> {
                if (!isCurrentNewBackendSession(generationId)) return;
                Utils.removeCallbacks(mPostProcessWatchdogRunnable);
                YandexVotLog.e(TAG, "VOT NEW backend: playback error category=" + category);
                restoreMainVolume();
                handleNewBackendError(generationId, "playback_error_" + category, true);
            });
        }

        @Override
        public void onRouteFallbackAttempted(long generationId, @NonNull String fallbackUrl) {
            runOnMainThread(() -> {
                if (!isCurrentNewBackendSession(generationId)) return;
                YandexVotLog.i(TAG, "VOT NEW backend: route fallback attempted: " + fallbackUrl);
                Utils.removeCallbacks(mPostProcessWatchdogRunnable);
                Utils.postDelayed(mPostProcessWatchdogRunnable, TRANSLATION_POSTPROCESS_TIMEOUT_MS);
            });
        }
    };

    private final Runnable mTrackSwitchTimeoutRunnable = () -> {
        if (mTrackSwitchState == TrackSwitchState.SWITCHING_TO_ORIGINAL
                || mTrackSwitchState == TrackSwitchState.STARTING_VOT) {
            if (mState == STATE_ACTIVE) {
                Log.i(TAG, "VOT manual: track switch timed out but translation is already active, keeping translation");
                mTrackSwitchState = TrackSwitchState.VOT_ACTIVE;
                return;
            }
            Log.e(TAG, "VOT manual: switch to original track timed out");
            MessageHelpers.showMessage(getContext(), R.string.vot_unable_to_switch_original);
            restorePreviousDubTrack();
            resetTrackSwitch();
            if (mProgressOverlay != null) {
                mProgressOverlay.dismissImmediately();
            }
        }
    };

    private long mRequestStartTimestamp;
    private long mLastBackendPendingTimestamp;
    private long mLastRealStageProgressTimestamp;
    private int mWatchdogSessionId;

    public static final long TRANSLATION_WATCHDOG_TIMEOUT_MS = 45000L;
    public static final long TRANSLATION_STAGE_STALL_TIMEOUT_MS = 90000L;
    public static final long TRANSLATION_POSTPROCESS_TIMEOUT_MS = 30000L;
    public static final long TRANSLATION_AUDIO_NO_PROGRESS_TIMEOUT_MS = 12000L;

    private void onWatchdogTick() {
        if (mState == STATE_PENDING && mWatchdogSessionId == mTranslationSessionId) {
            long now = android.os.SystemClock.elapsedRealtime();
            long timeSinceLastHeartbeat = mLastBackendPendingTimestamp > 0 ? (now - mLastBackendPendingTimestamp) : TRANSLATION_WATCHDOG_TIMEOUT_MS;
            long timeSinceLastRealProgress = mLastRealStageProgressTimestamp > 0 ? (now - mLastRealStageProgressTimestamp) : timeSinceLastHeartbeat;

            boolean heartbeatTimedOut = timeSinceLastHeartbeat >= TRANSLATION_WATCHDOG_TIMEOUT_MS;
            boolean stageStalled = timeSinceLastRealProgress >= TRANSLATION_STAGE_STALL_TIMEOUT_MS;

            if (!heartbeatTimedOut && !stageStalled) {
                // Провайдер активен и стадия не зависла бесконечно на пустых heartbeat.
                long remainingHeartbeatMs = Math.max(1000L, TRANSLATION_WATCHDOG_TIMEOUT_MS - timeSinceLastHeartbeat);
                long remainingStageMs = Math.max(1000L, TRANSLATION_STAGE_STALL_TIMEOUT_MS - timeSinceLastRealProgress);
                Utils.postDelayed(mTranslationWatchdogRunnable, Math.min(remainingHeartbeatMs, remainingStageMs));
                return;
            }

            logBackendTelemetrySnapshot("WATCHDOG_TIMEOUT");
            Log.w(TAG, "VOT Watchdog: Translation state stuck in PREPARING for video=%s (heartbeatIdle=%dms, stageStall=%dms)",
                    mCurrentVideoId, timeSinceLastHeartbeat, timeSinceLastRealProgress);
            Map<String, String> stuckCtx = new HashMap<>();
            stuckCtx.put("videoId", mCurrentVideoId != null ? mCurrentVideoId : "unknown");
            stuckCtx.put("timeoutMs", String.valueOf(stageStalled ? TRANSLATION_STAGE_STALL_TIMEOUT_MS : TRANSLATION_WATCHDOG_TIMEOUT_MS));
            stuckCtx.put("inactivityMs", String.valueOf(timeSinceLastHeartbeat));
            stuckCtx.put("stageStallMs", String.valueOf(timeSinceLastRealProgress));
            stuckCtx.put("reason", stageStalled ? "STAGE_STALL_HEARTBEAT_ONLY" : "HEARTBEAT_INACTIVITY");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_STUCK_DETECTED,
                    "Translation state stuck detected by watchdog",
                    stuckCtx
            );
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_WATCHDOG_TIMEOUT,
                    "Translation watchdog timeout reached",
                    stuckCtx
            );
            onTranslationTimeout();
        }
    }

    private final Runnable mTranslationWatchdogRunnable = this::onWatchdogTick;

    private void onPostProcessTimeout() {
        if (mState == STATE_ACTIVE || mState == STATE_OFF) {
            return;
        }
        if (mIsNewBackendActive && mYandexPlaybackAdapter != null && mYandexPlaybackAdapter.isPlaying()) {
            Log.i(TAG, "VOT Post-process Watchdog: audio is already playing, disarming watchdog for video=%s", mCurrentVideoId);
            Utils.removeCallbacks(mPostProcessWatchdogRunnable);
            setState(STATE_ACTIVE);
            return;
        }
        if (mUserExplicitlySelectedOriginal) {
            Log.i(TAG, "VOT Post-process Watchdog: Ignoring timeout because user explicitly selected original for video=%s", mCurrentVideoId);
            return;
        }
        logBackendTelemetrySnapshot("POSTPROCESS_TIMEOUT");
        Log.w(TAG, "VOT Post-process Watchdog: Audio attach timed out after READY/100%% for video=%s", mCurrentVideoId);
        long nowMs = android.os.SystemClock.elapsedRealtime();
        mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.TIMEOUT, nowMs);
        Map<String, String> attachCtx = new HashMap<>(mStateMachine.toDiagnosticsContext());
        attachCtx.put("videoId", mCurrentVideoId != null ? mCurrentVideoId : "unknown");
        attachCtx.put("timeoutMs", String.valueOf(TRANSLATION_POSTPROCESS_TIMEOUT_MS));
        attachCtx.put("attachLatencyMs", String.valueOf(mStateMachine.getAudioAttachElapsedMs()));
        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_POSTPROCESS_TIMEOUT,
                "Translation post-processing / audio attach timed out after 100%",
                attachCtx
        );
        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_AUDIO_ATTACH_FAILED,
                "Failed to attach and start translated audio track within bounded timeout",
                attachCtx
        );
        boolean wasUserArmed = mUserArmed;
        boolean overlayHandled = false;
        if (wasUserArmed && progressOverlay() != null) {
            progressOverlay().showError(getActivity(), "Не удалось подключить перевод");
            overlayHandled = true;
        }
        disarmQuiet();
        if (wasUserArmed) {
            showBriefErrorButtonState();
            if (!overlayHandled) {
                MessageHelpers.showMessage(getContext(), R.string.vot_error_playback);
            }
        }
    }

    private void logBackendTelemetrySnapshot(String trigger) {
        logBackendTelemetrySnapshot(trigger, null);
    }

    private void logBackendTelemetrySnapshot(String trigger, String audioUrl) {
        long meaningfulProgressAgeMs = mLastRealStageProgressTimestamp > 0 ?
                Math.max(0, SystemClock.elapsedRealtime() - mLastRealStageProgressTimestamp) : -1;
        long heartbeatAgeMs = mLastBackendPendingTimestamp > 0 ?
                Math.max(0, SystemClock.elapsedRealtime() - mLastBackendPendingTimestamp) : -1;
        String currentUrl = audioUrl != null ? audioUrl : mPendingReadyAudioUrl;
        boolean hasAudioUrl = currentUrl != null && !currentUrl.isEmpty();
        long validityRemainingSec = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxAudioValidator.getUrlValidityRemainingSec(currentUrl);

        Log.i(TAG, "VOT_TELEMETRY [" + trigger + "]: translationSessionId=" + mTranslationSessionId +
                ", generation=" + mNewBackendGenerationId +
                ", stage=" + mStateMachine.getCurrentState().name() +
                ", providerProgress=" + mStateMachine.getLastRealProgressPercent() +
                ", providerStatus=" + (mPendingReadyNewState != null ? mPendingReadyNewState.getStatus().name() : "NONE") +
                ", hasAudioUrl=" + hasAudioUrl +
                ", urlValidityRemainingSec=" + validityRemainingSec +
                ", attachState=" + (mStateMachine.getCurrentState() == com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.ATTACHING ? "ATTACHING" : (mState == STATE_ACTIVE ? "ACTIVE" : "IDLE")) +
                ", meaningfulProgressAgeMs=" + meaningfulProgressAgeMs +
                ", heartbeatAgeMs=" + heartbeatAgeMs
        );
    }

    private final Runnable mPostProcessWatchdogRunnable = this::onPostProcessTimeout;

    private final Runnable mSyncRunnable = new Runnable() {
        @Override
        public void run() {
            if (mState == STATE_ACTIVE) {
                long nowMs = android.os.SystemClock.elapsedRealtime();
                boolean mainPlaying = getPlayer() != null && getPlayer().isPlaying();
                if (mIsNewBackendActive && mYandexPlaybackAdapter != null && getPlayer() != null) {
                    long posMs = mYandexPlaybackAdapter.getPositionMs();
                    long bufMs = mYandexPlaybackAdapter.getBufferedPositionMs();
                    mStateMachine.onAudioProgressCheck(posMs, bufMs, nowMs, mainPlaying && mYandexPlaybackAdapter.isPlaying() && !mYandexPlaybackAdapter.isBuffering());
                    if (mainPlaying && mYandexPlaybackAdapter.isBuffering()
                            && mStateMachine.isAudioNoProgressTimedOut(nowMs, TRANSLATION_AUDIO_NO_PROGRESS_TIMEOUT_MS)) {
                        handleAudioNoProgressTimeout(posMs, bufMs);
                        return;
                    }
                    mYandexPlaybackAdapter.checkPeriodicSync(getPlayer().getPositionMs());
                } else {
                    if (mTranslationPlayer != null) {
                        long posMs = mTranslationPlayer.getPositionMs();
                        long bufMs = mTranslationPlayer.getBufferedPositionMs();
                        mStateMachine.onAudioProgressCheck(posMs, bufMs, nowMs, mainPlaying && mTranslationPlayer.isPlaying() && !mTranslationPlayer.isBuffering());
                        if (mainPlaying && mTranslationPlayer.isBuffering()
                                && mStateMachine.isAudioNoProgressTimedOut(nowMs, TRANSLATION_AUDIO_NO_PROGRESS_TIMEOUT_MS)) {
                            handleAudioNoProgressTimeout(posMs, bufMs);
                            return;
                        }
                    }
                    syncTranslationPositionIfNeeded();
                }
                Utils.postDelayed(mSyncRunnable, SYNC_INTERVAL_MS);
            }
        }
    };

    private void handleAudioNoProgressTimeout(long posMs, long bufMs) {
        if (mStateMachine.requestBoundedDiscontinuityRecovery()) {
            Log.w(TAG, "VOT Audio No-Progress Watchdog: attempting bounded discontinuity recovery (attempt=%d) at pos=%dms, buf=%dms",
                    mStateMachine.getDiscontinuityRecoveryCount(), posMs, bufMs);
            if (getPlayer() != null) {
                long mainPos = getPlayer().getPositionMs();
                if (mIsNewBackendActive && mYandexPlaybackAdapter != null) {
                    mYandexPlaybackAdapter.onSeek(mainPos);
                } else if (mTranslationPlayer != null) {
                    mTranslationPlayer.seekTo(mainPos);
                }
            }
            Utils.postDelayed(mSyncRunnable, SYNC_INTERVAL_MS);
            return;
        }
        Log.w(TAG, "VOT Audio No-Progress Watchdog: translated audio stuck buffering at pos=%dms, buf=%dms for video=%s",
                posMs, bufMs, mCurrentVideoId);
        Map<String, String> stallCtx = new HashMap<>();
        stallCtx.put("videoId", mCurrentVideoId != null ? mCurrentVideoId : "unknown");
        stallCtx.put("positionMs", String.valueOf(posMs));
        stallCtx.put("bufferedPositionMs", String.valueOf(bufMs));
        stallCtx.put("timeoutMs", String.valueOf(TRANSLATION_AUDIO_NO_PROGRESS_TIMEOUT_MS));
        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_AUDIO_NO_PROGRESS,
                "Translated audio playback made no progress while buffering",
                stallCtx
        );
        onTranslationPlaybackError(new IOException("Translated audio no-progress timeout"));
    }

    private final Runnable mAutoTranslateRetryRunnable = new Runnable() {
        @Override
        public void run() {
            tryApplyAutoTranslate(false);
        }
    };

    private final Runnable mResetErrorButtonRunnable = () -> {
        if (mState == STATE_OFF) {
            updateVoiceButton(BTN_OFF);
        }
    };

    private final Runnable mRetryCountdownRunnable = new Runnable() {
        @Override
        public void run() {
            if (mState != STATE_PENDING || !mUserArmed) {
                return;
            }
            mRetrySecondsRemaining--;
            if (mRetrySecondsRemaining > 0) {
                long now = SystemClock.elapsedRealtime();
                long remainingSec = mProgressTimer.getRemainingTimeSec(now);
                if (remainingSec <= 0 && progressOverlay() != null) {
                    progressOverlay().showRetryWait(getActivity(), mTranslationRetryCount, MAX_TRANSLATION_RETRIES, mRetrySecondsRemaining);
                }
                Utils.postDelayed(mRetryCountdownRunnable, 1000L);
            } else {
                executeTranslationRetry();
            }
        }
    };

    private void executeTranslationRetry() {
        if (mState != STATE_PENDING || !mUserArmed) {
            return;
        }
        Log.i(TAG, "VOT executing retry %d/%d for video=%s", mTranslationRetryCount, MAX_TRANSLATION_RETRIES, mCurrentVideoId);
        long now = SystemClock.elapsedRealtime();
        long remainingSec = mProgressTimer.getRemainingTimeSec(now);
        if (remainingSec <= 0 && progressOverlay() != null) {
            long elapsedAfterEtaSec = mProgressTimer.getElapsedAfterEtaSec(now);
            if (elapsedAfterEtaSec > 0) {
                progressOverlay().showStillWaiting(getActivity(), VotProgressTimer.formatMmSs(elapsedAfterEtaSec));
            } else {
                progressOverlay().showPreparing(getActivity());
            }
        }
        startYandexTranslation(false, true);
    }

    private final Runnable mProgressTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (mState != STATE_PENDING) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            long remainingSec = mProgressTimer.getRemainingTimeSec(now);
            if (mRetrySecondsRemaining > 0 && remainingSec <= 0) {
                return;
            }
            if (mProgressTimer.isHardTimeoutReached(now, MAX_TOTAL_WAIT_MS)) {
                Log.w(TAG, "VOT timeout: exceeded absolute maximum wait (%d ms) for video=%s", MAX_TOTAL_WAIT_MS, mCurrentVideoId);
                onTranslationTimeout();
                return;
            }

            if (mLastBackendPendingTimestamp > 0 && (now - mLastBackendPendingTimestamp > PENDING_HEARTBEAT_TIMEOUT_MS)) {
                Log.w(TAG, "VOT timeout: backend unresponsive for %d ms (video=%s)", now - mLastBackendPendingTimestamp, mCurrentVideoId);
                onTranslationTimeout();
                return;
            }

            if (mUserArmed && progressOverlay() != null) {
                int countdownSec = (int) remainingSec;
                if (remainingSec > 0) {
                    countdownSec = mStateMachine.reconcileEtaSec((int) remainingSec, System.currentTimeMillis());
                    if (!mPendingToastShown) {
                        mPendingToastShown = true;
                        progressOverlay().showWaitingWithEta(getActivity(), VotProgressTimer.formatMmSs(countdownSec > 0 ? countdownSec : remainingSec));
                    }
                } else if (mProgressTimer.isEtaExpired(now)) {
                    long elapsedAfterEtaSec = mProgressTimer.getElapsedAfterEtaSec(now);
                    Log.d(TAG, "VOT ETA expired, polling continues: elapsed=%ds, video=%s", elapsedAfterEtaSec, mCurrentVideoId);
                    if (!mDelayedWaitingShown) {
                        mDelayedWaitingShown = true;
                        progressOverlay().showDelayedWaiting(getActivity());
                    }
                } else if (!mPendingToastShown) {
                    mPendingToastShown = true;
                    progressOverlay().showWaitingWithoutEta(getActivity());
                }
            }

            // Contract: HUD button must not render secondary progress or ETA labels.
            // The right-side VotProgressOverlay is the single source of truth for VOT progress.

            Utils.postDelayed(mProgressTickRunnable, PROGRESS_TICK_INTERVAL_MS);
        }
    };

    private VotProgressOverlay progressOverlay() {
        if (mProgressOverlay == null && getContext() != null) {
            mProgressOverlay = new VotProgressOverlay(getContext());
        }
        return mProgressOverlay;
    }

    public VoiceTranslateController() {
        sInstance = this;
    }

    private VotData votData() {
        if (mVotData == null) {
            mVotData = VotData.instance(getContext());
        }
        return mVotData;
    }

    private VotClient votClient() {
        if (mVotClient == null) {
            mVotClient = new VotClient(getContext());
        }
        return mVotClient;
    }

    private com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguagePipeline getLanguagePipeline() {
        if (mLanguagePipeline == null) {
            mLanguagePipeline = new com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguagePipeline(
                    com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguageCache.getInstance(getContext())
            );
        }
        return mLanguagePipeline;
    }

    @Override
    public void onNewVideo(Video item) {
        String newVideoId = item != null ? item.videoId : null;
        boolean isSameVideo = newVideoId != null && newVideoId.equals(mCurrentVideoId);
        if (isSameVideo) {
            Log.d(TAG, "VOT: same video reloaded (%s), preserving translation state", newVideoId);
            mIsMainPlayerBuffering = false;
            mUserManuallyPaused = false;
            mIgnoreNextProgrammaticTrackChange = true;
            resetTrackSwitch();
            if (mYandexPlaybackAdapter != null) {
                mYandexPlaybackAdapter.onPause();
            } else if (mTranslationPlayer != null) {
                mTranslationPlayer.pause();
            }
            return;
        }

        Log.d(TAG, "VOT reset reason: new video (%s)", item != null ? item.videoId : "null");
        mIgnoreNextProgrammaticTrackChange = false;
        mLastActiveAudioFormat = null;
        mDubToOriginalSwitchCount = 0;
        mIsMainPlayerBuffering = false;
        mOverlayProgress.reset();
        mTranslationSessionId++;
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.onVideoChanged();
        }
        stopNewYandexBackend();
        mIsNewBackendActive = false;
        mFallbackTriggered = false;
        mNewBackendPlaybackStarted = false;
        mPendingReadyAudioUrl = null;
        mPendingReadyNewState = null;
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = false;
        resetTrackSwitch();
        if (mState == STATE_PENDING) {
            Map<String, String> cancelCtx = new HashMap<>();
            cancelCtx.put("previousVideoId", mCurrentVideoId != null ? mCurrentVideoId : "unknown");
            cancelCtx.put("newVideoId", item != null ? item.videoId : "null");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_SESSION_CANCELLED,
                    "Translation session cancelled due to video change",
                    cancelCtx
            );
        }
        Utils.removeCallbacks(mTranslationWatchdogRunnable);
        Utils.removeCallbacks(mAutoTranslateRetryRunnable);
        Utils.removeCallbacks(mProgressTickRunnable);
        Utils.removeCallbacks(mRetryCountdownRunnable);
        Utils.removeCallbacks(mSyncRunnable);
        mProgressTimer.clear();
        mAutoTranslateRetryCount = 0;
        mTranslationRetryCount = 0;
        mRetrySecondsRemaining = 0;
        cancelTranslationJob();
        releaseTranslationPlayer();
        restoreMainVolume();
        mOldAdaptiveVolumeController.onVideoChanged();
        mSavedMainVolume = getUserVolume();
        mSavedAudioFormat = null;
        if (mProgressOverlay != null) {
            mProgressOverlay.dismissImmediately();
        }
        mPendingToastShown = false;
        mPendingVideoUrl = null;
        mCurrentVideoId = item != null ? item.videoId : null;
        mRequestStartPositionMs = 0;
        mRequestWasAutoTranslate = false;
        mUserSeekedDuringPreparation = false;

        mArmed = false;
        mUserArmed = false;
        setState(STATE_OFF);
    }

    @Override
    public void onVideoLoaded(Video item) {
        tryApplyAutoTranslate(false);
        tryApplyAutoSubtitles(item);
        checkShowPlayerHint();
    }

    private void checkShowPlayerHint() {
        if (!com.liskovsoft.smartyoutubetv2.common.utils.VotOnboardingHelper.isStvot(getContext())
                || votData().isPlayerHintShown()) {
            return;
        }
        votData().setPlayerHintShown(true);
        Utils.postDelayed(() -> {
            Context ctx = getContext();
            if (ctx != null) {
                com.liskovsoft.sharedutils.helpers.MessageHelpers.showMessage(ctx, R.string.vot_player_hud_hint);
            }
        }, 2000);
    }

    @Override
    public void onMetadata(MediaItemMetadata metadata) {
        tryApplyAutoTranslate(false);
    }

    @Override
    public void onTrackChanged(FormatItem track) {
        if (track != null && track.getType() == FormatItem.TYPE_AUDIO) {
            if (mTrackSwitchState == TrackSwitchState.WAITING_CONFIRMATION) {
                // User changed track while replacement dialog is open — abort dialog flow.
                Log.i(TAG, "VOT manual: track changed during WAITING_CONFIRMATION, aborting");
                resetTrackSwitch();
                return;
            } else if (mTrackSwitchState == TrackSwitchState.SWITCHING_TO_ORIGINAL
                    || mTrackSwitchState == TrackSwitchState.STARTING_VOT) {
                String curVideoId = getPlayer() != null && getPlayer().getVideo() != null ? getPlayer().getVideo().videoId : null;
                if (!Helpers.equals(mTrackSwitchVideoId, curVideoId)) {
                    resetTrackSwitch();
                    return;
                }
                if (VotAudioTrackHelper.isSameFormat(track, mPendingOriginalFormat)
                        || (mPendingOriginalFormat != null && VotAudioTrackHelper.isSameLanguage(track.getLanguage(), mPendingOriginalFormat.getLanguage()))
                        || VotAudioTrackHelper.isOriginalTrack(VotAudioTrackHelper.from(track))) {
                    onOriginalTrackActivated(track);
                    return;
                }
                return;
            } else if (mTrackSwitchState == TrackSwitchState.VOT_ACTIVE) {
                if (mPendingOriginalFormat != null && !VotAudioTrackHelper.isSameFormat(track, mPendingOriginalFormat)) {
                    Log.i(TAG, "VOT manual: restore invalidated by user track change");
                    mUserManuallyChangedTrack = true;
                    mRestorableDubFormat = null;
                    mSavedAudioFormat = null;
                    if (VotAudioTrackHelper.isRussianLang(VotAudioTrackHelper.from(track).langCode)) {
                        disarmQuiet();
                        return;
                    }
                } else {
                    return;
                }
            } else if (mTrackSwitchState == TrackSwitchState.RESTORING_PREVIOUS_TRACK) {
                mTrackSwitchState = TrackSwitchState.IDLE;
                mLastActiveAudioFormat = track;
                return;
            } else if (mTrackSwitchState == TrackSwitchState.IDLE
                    && (mState == STATE_ACTIVE || mState == STATE_PENDING)) {
                boolean isProgrammaticReload = mIgnoreNextProgrammaticTrackChange;
                mIgnoreNextProgrammaticTrackChange = false;
                boolean isSameAsLastAudio = VotAudioTrackHelper.isSameFormat(track, mLastActiveAudioFormat);
                mLastActiveAudioFormat = track;
                if (isProgrammaticReload || isSameAsLastAudio) {
                    Log.d(TAG, "VOT: ignoring programmatic audio track re-emission (reload=%s, same=%s)",
                            isProgrammaticReload, isSameAsLastAudio);
                    return;
                }
                if (VotAudioTrackHelper.isRussianLang(VotAudioTrackHelper.from(track).langCode)) {
                    Log.i(TAG, "VOT manual: switched to Russian track in IDLE switch state, disarming VOT");
                    mUserManuallyChangedTrack = true;
                    mRestorableDubFormat = null;
                    mSavedAudioFormat = null;
                    disarmQuiet();
                    return;
                }
            }
            mIgnoreNextProgrammaticTrackChange = false;
            mLastActiveAudioFormat = track;
            tryApplyAutoTranslate(true);
        }
    }

    @Override
    public void onTrackSelected(FormatItem track) {
        if (track != null && track.getType() == FormatItem.TYPE_AUDIO) {
            mIgnoreNextProgrammaticTrackChange = false;
        }
    }

    @Override
    public void onPlay() {
        mIsMainPlayerBuffering = false;
        mUserManuallyPaused = false;
        mIgnoreNextProgrammaticTrackChange = false;
        long mainPos = getPlayer() != null ? getPlayer().getPositionMs() : 0;
        if (mIsNewBackendActive && mYandexPlaybackAdapter != null) {
            if (mainPos < 1500) {
                mLastSyncSeekTimestamp = System.currentTimeMillis();
                mYandexPlaybackAdapter.onSeek(mainPos);
            }
            mYandexPlaybackAdapter.onPlay();
            if (mState == STATE_ACTIVE && mNewBackendPlaybackStarted) {
                duckMainAudio();
            }
        } else if (mState == STATE_ACTIVE && mTranslationPlayer != null) {
            if (mainPos < 1500) {
                mLastSyncSeekTimestamp = System.currentTimeMillis();
                mTranslationPlayer.seekTo(mainPos);
            }
            mTranslationPlayer.resume();
            float preDuckVol = getPlayer() != null ? getPlayer().getVolume() : 1.0f;
            boolean preDuckMuted = preDuckVol <= 0.001f;
            duckMainAudio();
            if (votData().isAutoVolumeEnabled()) {
                mOldAdaptiveVolumeController.setDuckingStrength01(votData().getSmartDuckingStrength01());
                mOldAdaptiveVolumeController.start(preDuckVol, preDuckMuted);
            }
        }
    }

    @Override
    public void onPause() {
        mIsMainPlayerBuffering = false;
        if (!mPausedByTranslationPreparation && mTrackSwitchState == TrackSwitchState.IDLE) {
            mUserManuallyPaused = true;
        }
        if (mIsNewBackendActive && mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.onPause();
        } else if (mState == STATE_ACTIVE && mTranslationPlayer != null) {
            mTranslationPlayer.pause();
            mOldAdaptiveVolumeController.stop();
        }
    }

    @Override
    public void onBuffering() {
        mIsMainPlayerBuffering = true;
        if (mIsNewBackendActive && mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.onBuffering();
        } else if (mState == STATE_ACTIVE && mTranslationPlayer != null) {
            mTranslationPlayer.pause();
        }
    }

    @Override
    public void onPlayEnd() {
        mIsMainPlayerBuffering = false;
        if (mIsNewBackendActive && mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.onPause();
        } else if (mState == STATE_ACTIVE && mTranslationPlayer != null) {
            mTranslationPlayer.pause();
        }
    }

    @Override
    public void onSourceChanged(Video item) {
        if (item != null && mCurrentVideoId != null && !item.videoId.equals(mCurrentVideoId)) {
            Log.d(TAG, "VOT reset reason: source changed to %s", item.videoId);
            if (mYandexPlaybackAdapter != null) {
                mYandexPlaybackAdapter.onVideoChanged();
            }
            onNewVideo(item);
        }
    }

    @Override
    public void onSeekEnd() {
        mUserManuallyPaused = false;
        if (mState == STATE_PENDING) {
            mUserSeekedDuringPreparation = true;
            Log.i(TAG, "VOT user seeked during preparation, disabling auto-rewind on ready");
        }
        if (mIsNewBackendActive && mYandexPlaybackAdapter != null && getPlayer() != null) {
            long targetPos = getPlayer().getPositionMs();
            mLastSyncSeekTimestamp = System.currentTimeMillis();
            mYandexPlaybackAdapter.onSeek(targetPos);
        } else if (mTranslationPlayer != null && getPlayer() != null) {
            long targetPos = getPlayer().getPositionMs();
            mLastSyncSeekTimestamp = System.currentTimeMillis();
            mTranslationPlayer.seekTo(targetPos);
        }
    }

    @Override
    public void onSpeedChanged(float speed) {
        if (mIsNewBackendActive && mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.setPlaybackSpeed(speed);
        } else if (mTranslationPlayer != null) {
            mTranslationPlayer.setPlaybackSpeed(speed);
        }
    }

    @Override
    public void onEngineReleased() {
        Log.d(TAG, "VOT engine released: holding audio session during engine restart");
        Utils.removeCallbacks(mSyncRunnable);
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.onPause();
        } else if (mTranslationPlayer != null) {
            mTranslationPlayer.pause();
        }
    }

    @Override
    public void onFinish() {
        Log.d(TAG, "VOT reset reason: player finished");
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.release();
            mYandexPlaybackAdapter = null;
        }
        disarmQuiet();
        resetTrackSwitch();
        if (mProgressOverlay != null) {
            mProgressOverlay.destroy();
            mProgressOverlay = null;
        }
    }

    @Override
    public void onViewDestroyed() {
        Log.d(TAG, "VOT reset reason: view destroyed");
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.release();
            mYandexPlaybackAdapter = null;
        }
        disarmQuiet();
        resetTrackSwitch();
        if (mProgressOverlay != null) {
            mProgressOverlay.destroy();
            mProgressOverlay = null;
        }
    }

    @Override
    public void onButtonClicked(int buttonId, int buttonState) {
        if (buttonId != ACTION_VOICE_TRANSLATE) {
            return;
        }
        if (getPlayer() != null && getPlayer().getVideo() != null && (getPlayer().getVideo().isLocal || getPlayer().getVideo().isDownloadedTranslated())) {
            return;
        }
        if (mState == STATE_READY) {
            Log.i(TAG, "Trigger: manual activate from READY state");
            activateReadyTranslation();
        } else if (mState == STATE_PENDING) {
            Log.i(TAG, "Trigger: manual cancel during pending translation");
            mUserExplicitlySelectedOriginal = true;
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.i(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_CANCELLED,
                    "Translation cancelled by user via button tap while pending"
            );
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_CANCELLED,
                    "VOT cancelled by user",
                    null
            );
            disarm();
            MessageHelpers.showMessage(getContext(), R.string.vot_disabled);
        } else if (mState == STATE_ACTIVE) {
            Log.i(TAG, "Trigger: manual stop from active translation");
            mUserExplicitlySelectedOriginal = true;
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.i(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_STOPPED,
                    "Translation stopped by user via button tap while active"
            );
            disarm();
            MessageHelpers.showMessage(getContext(), R.string.vot_disabled);
        } else if (mState == STATE_OFF || buttonState == BTN_OFF || buttonState == BTN_ERROR) {
            Utils.removeCallbacks(mResetErrorButtonRunnable);
            mUserExplicitlySelectedOriginal = false;
            armAndStart();
        } else {
            Log.i(TAG, "Trigger: manual stop");
            mUserExplicitlySelectedOriginal = true;
            disarm();
            MessageHelpers.showMessage(getContext(), R.string.vot_disabled);
        }
    }

    private void activateReadyTranslation() {
        mUserArmed = true;
        mArmed = true;
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = true;
        if (mIsNewBackendActive && mPendingReadyNewState != null) {
            YandexVotState state = mPendingReadyNewState;
            mPendingReadyNewState = null;
            if (mYandexPlaybackAdapter != null) {
                if (state.getGenerationId() <= mYandexPlaybackAdapter.getCurrentGeneration()) {
                    long newGen = mYandexPlaybackAdapter.getCurrentGeneration() + 1;
                    mNewBackendGenerationId = newGen;
                    state = YandexVotState.ready(
                            newGen, state.getVideoId(), state.getVideoUrl(), state.getTranslationId(),
                            state.getAudioUrl(), state.isRequestedLively(), state.getReceivedVoiceType()
                    );
                }
                mYandexPlaybackAdapter.onStateChanged(state);
            }
        } else if (mPendingReadyAudioUrl != null) {
            String audioUrl = mPendingReadyAudioUrl;
            mPendingReadyAudioUrl = null;
            prepareAndStartTranslationAudio(audioUrl);
        } else {
            armAndStart();
        }
    }

    @Override
    public void onButtonLongClicked(int buttonId, int buttonState) {
         if (buttonId == ACTION_VOICE_TRANSLATE) {
            AppDialogUtil.showVotMixDialog(getContext(), this::applyCurrentMix);
        }
    }

    @Override
    public void onControlsShown(boolean shown) {
        super.onControlsShown(shown);
        if (mProgressOverlay != null) {
            mProgressOverlay.updateControlsVisibility(shown);
        }
    }

    private void armAndStart() {
        Log.i(TAG, "Trigger: manual start (Yandex authorized=" + votData().hasOAuthToken() + ")");
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = true;
        TrackInfo info = resolveAudioInfo();
        Log.i(TAG, "VOT manual: selected audio=" + (info != null ? info.rawLabel : "null"));
        if (info != null && VotAudioTrackHelper.isRussianLang(info.langCode)) {
            List<FormatItem> formats = getAudioFormats();
            if (VotAudioTrackHelper.isRussianDubbedTrack(info, formats)) {
                FormatItem original = VotAudioTrackHelper.findBestOriginalForYandex(formats);
                if (original == null) {
                    MessageHelpers.showMessage(getContext(), R.string.vot_unable_to_determine_original);
                    return;
                }
                TrackInfo origInfo = VotAudioTrackHelper.from(original);
                Log.i(TAG, "VOT manual: original audio=" + (origInfo != null ? origInfo.rawLabel : "null"));
                Log.i(TAG, "VOT manual: russian dubbed track detected");
                switchToOriginalAndStartVot(info.format != null ? info.format : (getPlayer() != null ? getPlayer().getAudioFormat() : null), original);
                return;
            } else if (VotAudioTrackHelper.isDubbed(info) || VotAudioTrackHelper.isYoutubeAutoDub(info)) {
                Log.w(TAG, "VOT manual: Russian dubbed track with no foreign original available");
                MessageHelpers.showMessage(getContext(), R.string.vot_unable_to_determine_original);
                return;
            } else {
                MessageHelpers.showMessage(getContext(), R.string.vot_skip_russian);
                return;
            }
        }
        if (info != null && VotAudioTrackHelper.isArabicLang(info.langCode)) {
            Map<String, String> errCtx = new HashMap<>();
            errCtx.put("sourceLang", info.langCode);
            errCtx.put("reason", "BLOCKED_EXTERNAL_BACKEND");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_UNSUPPORTED_SOURCE_LANGUAGE,
                    "Translation from Arabic source language is not supported by external backend",
                    errCtx
            );
            disarmWithMessage(R.string.vot_error_unsupported_language);
            return;
        }
        mUserArmed = true;
        mArmed = true;
        if (progressOverlay() != null) {
            progressOverlay().showPreparing(getActivity());
        }
        startYandexTranslation();
    }

    private void switchToOriginalAndStartVot(FormatItem currentDub, FormatItem original) {
        if (mDubToOriginalSwitchCount >= 1) {
            Log.w(TAG, "VOT: format switch limit reached for this session (bounded recovery guard), suppressing repeated format switch");
            return;
        }
        mDubToOriginalSwitchCount++;
        String videoId = getPlayer() != null && getPlayer().getVideo() != null ? getPlayer().getVideo().videoId : null;
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = true;
        mRestorableDubFormat = currentDub;
        mPendingOriginalFormat = original;
        mTrackSwitchVideoId = videoId;
        mUserManuallyChangedTrack = false;
        mTrackSwitchState = TrackSwitchState.STARTING_VOT;
        Log.i(TAG, "VOT manual: switching to original track and starting translation in parallel");
        Map<String, String> ctx = new HashMap<>();
        ctx.put("originalLang", original != null && original.getLanguage() != null ? original.getLanguage() : "unknown");
        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.i(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_AUDIO_SWITCHED_TO_ORIGINAL,
                "Auto switched from YouTube dub to original audio track for VOT",
                ctx
        );
        if (progressOverlay() != null) {
            progressOverlay().showPreparing(getActivity());
        }
        saveCurrentAudioFormatBeforeSwitch(original);
        if (getPlayer() != null) {
            getPlayer().setFormat(original);
            FormatItem active = getPlayer().getAudioFormat();
            if (VotAudioTrackHelper.isSameFormat(active, original)) {
                onOriginalTrackActivated(original);
            } else {
                mUserArmed = true;
                mArmed = true;
                Utils.removeCallbacks(mTrackSwitchTimeoutRunnable);
                Utils.postDelayed(mTrackSwitchTimeoutRunnable, 8000L);
                startYandexTranslation();
            }
        }
    }

    private void showReplaceDubDialog(FormatItem currentDub, FormatItem original) {
        mTrackSwitchState = TrackSwitchState.WAITING_CONFIRMATION;
        String videoId = getPlayer() != null && getPlayer().getVideo() != null ? getPlayer().getVideo().videoId : null;
        AppDialogUtil.showVotReplaceDubDialog(
                getContext(),
                () -> {
                    if (getPlayer() == null || getPlayer().getVideo() == null || !Helpers.equals(videoId, getPlayer().getVideo().videoId)) {
                        resetTrackSwitch();
                        return;
                    }
                    if (mDubToOriginalSwitchCount >= 1) {
                        Log.w(TAG, "VOT: format switch limit reached for this session (bounded recovery guard), suppressing repeated dialog switch");
                        return;
                    }
                    mDubToOriginalSwitchCount++;
                    mUserExplicitlySelectedOriginal = false;
                    mTranslationRequestedByUser = true;
                    mRestorableDubFormat = currentDub;
                    mPendingOriginalFormat = original;
                    mTrackSwitchVideoId = videoId;
                    mUserManuallyChangedTrack = false;
                    mTrackSwitchState = TrackSwitchState.STARTING_VOT;
                    Log.i(TAG, "VOT manual: switching to original track and starting translation in parallel");
                    if (progressOverlay() != null) {
                        progressOverlay().showPreparing(getActivity());
                    }
                    saveCurrentAudioFormatBeforeSwitch(original);
                    getPlayer().setFormat(original);
                    FormatItem active = getPlayer().getAudioFormat();
                    if (VotAudioTrackHelper.isSameFormat(active, original)) {
                        onOriginalTrackActivated(original);
                    } else {
                        mUserArmed = true;
                        mArmed = true;
                        Utils.removeCallbacks(mTrackSwitchTimeoutRunnable);
                        Utils.postDelayed(mTrackSwitchTimeoutRunnable, 8000L);
                        startYandexTranslation();
                    }
                },
                () -> {
                    Log.i(TAG, "VOT manual: replace dubbing cancelled by user");
                    resetTrackSwitch();
                    if (mProgressOverlay != null) {
                        mProgressOverlay.dismissImmediately();
                    }
                }
        );
    }

    private void onOriginalTrackActivated(FormatItem track) {
        Utils.removeCallbacks(mTrackSwitchTimeoutRunnable);
        Log.i(TAG, "VOT manual: original track active");
        mPendingOriginalFormat = track;
        mTrackSwitchState = TrackSwitchState.STARTING_VOT;
        VotAudioTrackHelper.TrackInfo info = VotAudioTrackHelper.from(track);
        Log.i(TAG, "VOT manual: starting Yandex VOT from=" + (info != null && info.langCode != null ? info.langCode : "unknown"));
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = true;
        mUserArmed = true;
        mArmed = true;
        if (progressOverlay() != null) {
            progressOverlay().showPreparing(getActivity());
        }
        if (mState == STATE_OFF) {
            startYandexTranslation();
        }
    }

    private void restorePreviousDubTrack() {
        if (mState == STATE_ACTIVE || mState == STATE_PENDING || mUserArmed) {
            Log.i(TAG, "VOT: suppressing dub track restore because translation is active/pending/armed");
            mRestorableDubFormat = null;
            mPendingOriginalFormat = null;
            mSavedAudioFormat = null;
            return;
        }
        if (!mUserManuallyChangedTrack && mRestorableDubFormat != null && getPlayer() != null) {
            Log.i(TAG, "VOT manual: restoring previous audio track");
            mTrackSwitchState = TrackSwitchState.RESTORING_PREVIOUS_TRACK;
            getPlayer().setFormat(mRestorableDubFormat);
        }
        mRestorableDubFormat = null;
        mPendingOriginalFormat = null;
        mSavedAudioFormat = null;
    }

    private void resetTrackSwitch() {
        Utils.removeCallbacks(mTrackSwitchTimeoutRunnable);
        mTrackSwitchState = TrackSwitchState.IDLE;
        mPendingOriginalFormat = null;
        mRestorableDubFormat = null;
        mTrackSwitchVideoId = null;
        mUserManuallyChangedTrack = false;
    }

    private void tryApplyAutoTranslate(boolean fromTrackChange) {
        if (getPlayer() == null || getPlayer().getVideo() == null || getPlayer().getVideo().isLocal || getPlayer().getVideo().isDownloadedTranslated()) {
            return;
        }
        String videoId = getPlayer().getVideo().videoId;
        if (videoId != null && !videoId.equals(mCurrentVideoId)) {
            mCurrentVideoId = videoId;
            mAutoTranslateRetryCount = 0;
        }

        boolean autoEnabled = votData().isAutoTranslateEnabled();
        if (!autoEnabled && !mUserArmed) {
            return;
        }

        if (mUserExplicitlySelectedOriginal && !mUserArmed) {
            return;
        }

        if (mState == STATE_ACTIVE || mState == STATE_PENDING) {
            return;
        }

        if (mTrackSwitchState != TrackSwitchState.IDLE) {
            return;
        }

        if (votData().isPreferYoutubeAutoDub()) {
            if (tryApplyYoutubeAutoDub(false)) {
                return;
            }
        }

        TrackInfo info = resolveAudioInfo();
        String langCode = info != null ? info.langCode : null;
        List<FormatItem> audioFormats = getAudioFormats();
        boolean isCurrentRuDub = info != null
                && VotAudioTrackHelper.isRussianLang(info.langCode)
                && VotAudioTrackHelper.isRussianDubbedTrack(info, audioFormats);
        String pipelineAudioLang = isCurrentRuDub ? null : langCode;

        String canonicalUrl = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.normalizeVideoUrl(videoId);
        String title = getPlayer().getVideo() != null ? getPlayer().getVideo().getTitle() : null;
        java.util.List<String> subLangs = extractNonTranslatedSubtitleLangs();
        com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguagePipeline.LanguageResult langResult =
                getLanguagePipeline().resolveLanguage(videoId, canonicalUrl, title, pipelineAudioLang, subLangs, false);
        if (langResult.isResolved()) {
            langCode = langResult.getLanguage();
        }
        String sourceOverride = votData().getSourceLanguage();
        boolean hasExplicitSourceOverride = com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.isResolvedLanguage(sourceOverride);
        if (hasExplicitSourceOverride) {
            langCode = sourceOverride;
        }

        if (!VotAudioTrackHelper.isKnownLanguage(langCode)) {
            if ((autoEnabled || mUserArmed) && mAutoTranslateRetryCount < AUTO_TRANSLATE_MAX_RETRIES) {
                mAutoTranslateRetryCount++;
                Utils.removeCallbacks(mAutoTranslateRetryRunnable);
                Utils.postDelayed(mAutoTranslateRetryRunnable, AUTO_TRANSLATE_RETRY_MS);
                return;
            }
            Utils.removeCallbacks(mAutoTranslateRetryRunnable);
            if (autoEnabled) {
                Log.d(TAG, "VOT auto: skip, audio language unknown (video=%s)", videoId);
            }
            return;
        }

        Utils.removeCallbacks(mAutoTranslateRetryRunnable);
        mAutoTranslateRetryCount = 0;

        java.util.Set<String> excludedLanguages = parseExcludedLanguages(votData().getDontTranslateLanguagesRaw());
        String targetLang = votData().getTargetLanguage();
        if (targetLang == null || targetLang.isEmpty()) {
            targetLang = "ru";
        }

        if (isCurrentRuDub) {
            if (votData().isPreferYoutubeAutoDub()) {
                Log.i(TAG, "VOT auto: prefer YouTube dub enabled, keeping Russian dub (video=" + videoId + ")");
                return;
            }
            FormatItem original = VotAudioTrackHelper.findBestOriginalForYandex(audioFormats);
            if (original != null) {
                TrackInfo origInfo = VotAudioTrackHelper.from(original);
                String effectiveOrigLang = hasExplicitSourceOverride
                        ? langCode
                        : (origInfo != null ? origInfo.langCode : null);
                if (!mUserArmed && origInfo != null && (!com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.isSupportedTranslationSource(effectiveOrigLang)
                        || com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.shouldSkipAutoTranslate(effectiveOrigLang, targetLang, excludedLanguages))) {
                    Log.i(TAG, "VOT auto: Yandex-First skip -> original audio language unsupported/excluded (" + effectiveOrigLang + "), keeping YouTube dub (video=" + videoId + ")");
                    return;
                }
                Log.i(TAG, "VOT auto: Yandex-First priority -> switching from YouTube dub to original audio (video=" + videoId + ")");
                switchToOriginalAndStartVot(info.format != null ? info.format : (getPlayer() != null ? getPlayer().getAudioFormat() : null), original);
                return;
            }
        }

        if (com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.shouldSkipAutoTranslate(langCode, targetLang, excludedLanguages)
                || (!mUserArmed && !com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.isSupportedTranslationSource(langCode))) {
            if (mUserArmed) {
                if (com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.langMatches(langCode, targetLang)) {
                    disarmWithMessage(R.string.vot_skip_russian);
                    mUserArmed = false;
                    return;
                }
                // Manual override: user explicitly asked to translate non-target language, even if in excludedLanguages list
            } else if (autoEnabled) {
                Map<String, String> skipCtx = new HashMap<>();
                skipCtx.put("videoId", videoId != null ? videoId : "");
                skipCtx.put("language", langCode != null ? langCode : "");
                skipCtx.put("targetLanguage", targetLang);
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.i(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_AUTO_TRANSLATE_SKIPPED_LANGUAGE_POLICY,
                        "VOT auto: skip by language policy, lang=" + langCode + " (video=" + videoId + ")",
                        skipCtx
                );
                if (mArmed || mState != STATE_OFF) {
                    disarmQuiet();
                }
                return;
            }
        }

        if (VotAudioTrackHelper.isRussianLang(langCode)) {
            if (mUserArmed) {
                disarmWithMessage(R.string.vot_skip_russian);
                mUserArmed = false;
            } else if (autoEnabled) {
                Log.i(TAG, "VOT auto: skip, current audio language=" + langCode + " (video=" + videoId + ")");
                if (mArmed || mState != STATE_OFF) {
                    disarmQuiet();
                }
            }
            return;
        }

        if (VotAudioTrackHelper.isExplicitNonRussian(info)
                || ((langResult.isResolved() || hasExplicitSourceOverride)
                && !com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.langMatches(langCode, targetLang))) {
            if (autoEnabled) {
                Log.i(TAG, "VOT auto: start, current audio language=" + langCode + " (video=" + videoId + ")");
            }
            if (!mArmed || (mState == STATE_OFF && mTranslationDisposable == null)) {
                mArmed = true;
                startYandexTranslation();
            }
            return;
        }

        if (autoEnabled) {
            Log.i(TAG, "VOT auto: skip, audio language=" + langCode + " (video=" + videoId + ")");
        }
    }

    private void tryApplyAutoSubtitles(Video item) {
        if (item == null || item.isLocal || item.isDownloadedTranslated()) {
            return;
        }
        if (!votData().isAutoSubtitlesEnabled()) {
            return;
        }
        if (getPlayer() == null) {
            return;
        }
        List<FormatItem> formats = getPlayer().getSubtitleFormats();
        if (formats == null || formats.isEmpty()) {
            return;
        }

        String preferredLang = votData().getPreferredSubtitleLanguage();
        TrackInfo audioInfo = resolveAudioInfo();
        String detectedLang = audioInfo != null ? audioInfo.langCode : null;
        String resolvedSubLang = com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.resolveSubtitlesLanguage(
                preferredLang,
                detectedLang,
                "ru"
        );

        if (resolvedSubLang == null || resolvedSubLang.isEmpty()) {
            return;
        }

        FormatItem selected = null;
        for (FormatItem format : formats) {
            if (format == null) continue;
            String fLang = format.getLanguage();
            if (com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.langMatches(fLang, resolvedSubLang)) {
                selected = format;
                break;
            }
        }

        if (selected != null) {
            getPlayer().setFormat(selected);
            getPlayer().showSubtitles(true);
            getPlayer().setButtonState(R.id.lb_control_closed_captioning, PlayerUI.BUTTON_ON);
            Map<String, String> ctx = new HashMap<>();
            ctx.put("videoId", item.videoId != null ? item.videoId : "");
            ctx.put("language", resolvedSubLang);
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_SUBTITLES_AUTO_ENABLED,
                    "VOT: Auto subtitles enabled for track " + resolvedSubLang,
                    ctx
            );
        }
    }

    private java.util.Set<String> parseExcludedLanguages(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return java.util.Collections.emptySet();
        }
        java.util.Set<String> set = new java.util.HashSet<>();
        for (String item : raw.split("[,;\\s]+")) {
            String trimmed = item.trim().toLowerCase(java.util.Locale.US);
            if (!trimmed.isEmpty()) {
                set.add(trimmed);
            }
        }
        return set;
    }

    /** @return true if YouTube dub was applied and Yandex should not run */
    private boolean tryApplyYoutubeAutoDub(boolean showToast) {
        if (mUserArmed || mTrackSwitchState != TrackSwitchState.IDLE) {
            return false;
        }
        FormatItem dub = VotAudioTrackHelper.findYoutubeRussianAutoDub(getAudioFormats());
        if (dub == null) {
            return false;
        }
        saveCurrentAudioFormatBeforeSwitch(dub);
        getPlayer().setFormat(dub);
        mArmed = false;
        mUserArmed = false;
        cancelTranslationJob();
        releaseTranslationPlayer();
        restoreMainVolume();
        setState(STATE_OFF);
        if (mProgressOverlay != null) {
            mProgressOverlay.dismissImmediately();
        }
        if (showToast) {
            MessageHelpers.showMessage(getContext(), R.string.vot_using_youtube_dub);
        }
        return true;
    }

    private void startYandexTranslation() {
        startYandexTranslation(true, false);
    }

    private void startYandexTranslation(boolean resetRetryCount) {
        startYandexTranslation(resetRetryCount, false);
    }

    private void startYandexTranslation(boolean resetRetryCount, boolean subsequent) {
        if (getPlayer() != null && getPlayer().getVideo() != null) {
            Video video = getPlayer().getVideo();
            if (video.isLocal && video.isDownloadedTranslated()) {
                Log.d(TAG, "Local video already contains offline translated audio, skipping network translation");
                return;
            }
        }
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = true;
        if (sUseNewYandexBackend) {
            YandexVotLog.i(TAG, "Starting Yandex translation: backend=NEW (default candidate)");
            startNewYandexBackend(resetRetryCount, subsequent);
            return;
        }
        YandexVotLog.i(TAG, "Starting Yandex translation: backend=OLD (forced/fallback)");
        startOldYandexBackend(resetRetryCount, subsequent);
    }

    private void startNewYandexBackend(boolean resetRetryCount, boolean subsequent) {
        if (getPlayer() == null || getPlayer().getVideo() == null) {
            MessageHelpers.showMessage(getContext(), R.string.vot_error_no_video);
            return;
        }

        if (getPlayer().getVideo().isLocal && getPlayer().getVideo().isDownloadedTranslated()) {
            Log.d(TAG, "Local video already contains offline translated audio, skipping network translation");
            return;
        }

        ensureOriginalAudioForYandex();

        TrackInfo info;
        if (mTrackSwitchState == TrackSwitchState.STARTING_VOT && mPendingOriginalFormat != null) {
            info = VotAudioTrackHelper.from(mPendingOriginalFormat);
        } else {
            info = resolveAudioInfo();
        }
        if (VotAudioTrackHelper.isRussianOriginal(info) && !VotAudioTrackHelper.isRussianDubbedTrack(info, getAudioFormats())) {
            disarmWithMessage(R.string.vot_skip_russian);
            return;
        }

        if (info != null && VotAudioTrackHelper.isArabicLang(info.langCode)) {
            Map<String, String> errCtx = new HashMap<>();
            errCtx.put("sourceLang", info.langCode);
            errCtx.put("reason", "BLOCKED_EXTERNAL_BACKEND");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_UNSUPPORTED_SOURCE_LANGUAGE,
                    "Translation from Arabic source language is not supported by external backend",
                    errCtx
            );
            disarmWithMessage(R.string.vot_error_unsupported_language);
            return;
        }

        String videoId = getPlayer().getVideo().videoId;
        if (videoId == null) {
            MessageHelpers.showMessage(getContext(), R.string.vot_error_no_video);
            return;
        }
        String videoUrl = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.normalizeVideoUrl(videoId);

        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_REQUEST_START,
                "VOT request started for " + videoId,
                null
        );

        boolean useLively = votData().isLivelyVoiceEnabled();
        if (mIsNewBackendActive && mState == STATE_PENDING && Objects.equals(mCurrentVideoId, videoId)) {
            Log.d(TAG, "Translation request already pending for current video, skipping duplicate");
            Map<String, String> dupCtx = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.createSafeDiagnosticsContext(
                    0L, "api", true, useLively ? "live_voice" : "standard"
            );
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_REQUEST_SKIPPED_DUPLICATE,
                    "Duplicate translation request skipped",
                    dupCtx
            );
            return;
        }

        // Double-start protection: cancel old backend if running
        cancelTranslationJob();
        releaseTranslationPlayer();

        // Mutual exclusion with shadow controller
        YandexVotShadowController shadow = YandexVotShadowController.instance();
        if (shadow != null && shadow.isEnabled()) {
            Log.w(TAG, "Stopping active shadow controller before starting new backend user flow");
            shadow.stopTranslation();
            shadow.setEnabled(false);
        }

        if (resetRetryCount) {
            mTranslationRetryCount = 0;
            mRetrySecondsRemaining = 0;
            mFallbackTriggered = false;
            mNewBackendPlaybackStarted = false;
            mCachedUrlRefreshAttempted = false;
            mOverlayProgress.reset();
        }

        mIsNewBackendActive = true;
        mPendingToastShown = false;
        mPendingVideoUrl = videoUrl;
        mCurrentVideoId = videoId;
        mRequestStartTimestamp = SystemClock.elapsedRealtime();
        mLastBackendPendingTimestamp = mRequestStartTimestamp;
        mLastRealStageProgressTimestamp = mRequestStartTimestamp;
        Utils.removeCallbacks(mPostProcessWatchdogRunnable);
        mProgressTimer.start(mRequestStartTimestamp);

        mRequestStartPositionMs = getPlayer() != null ? Math.max(0L, getPlayer().getPositionMs()) : 0L;
        mRequestWasAutoTranslate = !mUserArmed;
        mUserSeekedDuringPreparation = false;
        mUserManuallyPaused = false;
        if (votData().isPauseWhilePreparingTranslation() && getPlayer() != null && getPlayer().containsMedia() && getPlayer().getPlayWhenReady()) {
            mPausedByTranslationPreparation = true;
            getPlayer().setPlayWhenReady(false);
        } else {
            mPausedByTranslationPreparation = false;
        }

        setState(STATE_PENDING);

        Utils.removeCallbacks(mProgressTickRunnable);
        Utils.postDelayed(mProgressTickRunnable, PROGRESS_TICK_INTERVAL_MS);

        double durationSec = Math.max(1, getPlayer().getDurationMs() / 1000.0);
        String videoTitle = getPlayer().getVideo().getTitle();
        TrackInfo audioInfo = info;
        String sourceLang = audioInfo != null && audioInfo.langCode != null && !audioInfo.langCode.isEmpty() ? audioInfo.langCode : "";
        String targetLang = votData().getTargetLanguage();
        if (targetLang == null || targetLang.isEmpty()) targetLang = "ru";

        String canonicalUrl = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.normalizeVideoUrl(videoId);
        java.util.List<String> subLangs = extractNonTranslatedSubtitleLangs();
        com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguagePipeline.LanguageResult langResult =
                getLanguagePipeline().resolveLanguage(videoId, canonicalUrl, videoTitle, sourceLang, subLangs, false);
        if (langResult.isResolved()) {
            sourceLang = langResult.getLanguage();
        } else {
            String norm = com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.normalizeToRequestLang(sourceLang);
            sourceLang = (norm != null && !norm.isEmpty())
                    ? norm
                    : com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.LANG_AUTO;
        }
        String sourceOverride = votData().getSourceLanguage();
        if (!com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.LANG_AUTO.equals(sourceOverride)) {
            sourceLang = sourceOverride;
        }

        if (getContext() != null) {
            com.liskovsoft.smartyoutubetv2.common.vox.account.VoxAccountManager accountManager =
                    com.liskovsoft.smartyoutubetv2.common.vox.account.VoxAccountManager.instance(getContext());
            if (accountManager.checkTokenExpiration()) {
                useLively = false;
            }
        }

        boolean livelyAllowed = com.liskovsoft.smartyoutubetv2.common.vox.voice.VoxVoiceSelectionPolicy.isLivelyVoiceAllowed(sourceLang, targetLang, useLively);
        if (useLively && !livelyAllowed) {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_LIVELY_VOICE_UNAVAILABLE,
                    "Lively voice not supported for language pair " + sourceLang + " -> " + targetLang + ", using standard voice",
                    null
            );
            useLively = false;
        } else if (useLively) {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_LIVELY_VOICE_ENABLED,
                    "Lively voice enabled for translation",
                    null
            );
        }

        sourceLang = com.liskovsoft.smartyoutubetv2.common.vox.voice.VoxVoiceSelectionPolicy.getRequestLangForTranslation(sourceLang, targetLang, useLively);
        String oauthToken = (useLively || votData().hasOAuthToken()) ? votData().getOAuthToken() : null;

        VoxTranslationServerFirstPipeline serverFirstPipeline = new VoxTranslationServerFirstPipeline();
        VoxTranslationServerFirstPipeline.TranslationRequest pipelineReq =
                new VoxTranslationServerFirstPipeline.TranslationRequest(
                        videoId, videoUrl, sourceLang, targetLang, useLively
                );

        VoxTranslationServerFirstPipeline.PipelineResult eligibility =
                serverFirstPipeline.evaluateEligibility(pipelineReq);
        if (eligibility instanceof VoxTranslationServerFirstPipeline.PipelineResult.SkippedSameLanguage) {
            disarmWithMessage(R.string.vot_skip_russian);
            return;
        }

        if (VotAudioTrackHelper.isUkrainianLang(sourceLang)) {
            targetLang = "ru";
        }

        mStateMachine.reset();
        mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.LOOKUP, System.currentTimeMillis());
        if (getContext() != null) {
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.init(getContext());
        }

        VoxTranslationServerFirstPipeline.PipelineResult pipelineResult =
                serverFirstPipeline.execute(
                        pipelineReq,
                        VoxTranslationServerFirstPipeline.getDefaultLocalCache(),
                        VoxTranslationServerFirstPipeline.getDefaultServerDatabase(),
                        0
                );

        if (pipelineResult instanceof VoxTranslationServerFirstPipeline.PipelineResult.ImmediatePlayback) {
            VoxTranslationServerFirstPipeline.PipelineResult.ImmediatePlayback hit =
                    (VoxTranslationServerFirstPipeline.PipelineResult.ImmediatePlayback) pipelineResult;
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ReuseSource rSrc =
                    "L1_LOCAL_CACHE".equals(hit.getSource())
                            ? com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ReuseSource.MEMORY_CACHE
                            : com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ReuseSource.BACKEND_READY_LOOKUP;
            mStateMachine.markLookupReady(rSrc, System.currentTimeMillis());
            if (mUserArmed && progressOverlay() != null) {
                progressOverlay().showLookupReady(getActivity());
            }
            Map<String, String> reuseCtx = new HashMap<>();
            reuseCtx.put("source", hit.getSource());
            reuseCtx.put("finalPath", "CACHE");
            if ("L1_LOCAL_CACHE".equals(hit.getSource())) {
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_LOCAL_CACHE_HIT,
                        "L1 Local cache hit for " + videoId,
                        reuseCtx
                );
            } else {
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_SERVER_CACHE_HIT,
                        "L2 Server cache hit for " + videoId,
                        reuseCtx
                );
            }
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_EXISTING_READY,
                    "VOT existing ready translation found for " + videoId,
                    reuseCtx
            );
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_REUSED,
                    "Translation reused from " + hit.getSource(),
                    reuseCtx
            );
            if (sUseNewYandexBackend) {
                YandexVotState.VoiceType cachedVoice = YandexVotState.VoiceType.fromBoolean(hit.isLivelyVoice());
                startNewBackendWithReadyAudio(hit.getAudioUrl(), rSrc, videoId, videoUrl, useLively, cachedVoice);
            } else {
                prepareAndStartTranslationAudio(hit.getAudioUrl());
            }
            return;
        }

        if (pipelineResult instanceof VoxTranslationServerFirstPipeline.PipelineResult.AttachToJob) {
            VoxTranslationServerFirstPipeline.PipelineResult.AttachToJob attached =
                    (VoxTranslationServerFirstPipeline.PipelineResult.AttachToJob) pipelineResult;
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_EXISTING_PROCESSING,
                    "VOT existing processing job attached: " + attached.getJobId(),
                    null
            );
            mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.WAITING_PROVIDER, System.currentTimeMillis());
            if (mUserArmed && progressOverlay() != null) {
                progressOverlay().showDelayedWaiting(getActivity());
            }
            ensureNewBackendComponents();
            if (mYandexPlaybackAdapter != null) {
                mYandexPlaybackAdapter.stop();
            }
            if (mYandexPlaybackAdapter != null && mYandexOrchestrator != null) {
                mYandexOrchestrator.ensureGenerationAtLeast(mYandexPlaybackAdapter.getCurrentGeneration());
            }
            YandexVotOrchestrator.RequestParams params = new YandexVotOrchestrator.RequestParams(
                    videoId,
                    videoUrl,
                    durationSec,
                    sourceLang,
                    targetLang,
                    videoTitle,
                    useLively,
                    oauthToken
            );
            mNewBackendGenerationId = mYandexOrchestrator.attachToExistingJob(params, attached.getJobId(), attached.getRemainingSec());
            return;
        }

        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_NEW_JOB_CREATED,
                "VOT new job created for " + videoId,
                null
        );
        com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.incrementNewRequest();
        com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.registerPendingJob(
                videoId, videoUrl, sourceLang, targetLang, useLively
        );
        mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.REQUESTING, System.currentTimeMillis());

        boolean isCachedHit = (mYandexOrchestrator != null &&
                mYandexOrchestrator.getCurrentState().getStatus() == YandexVotState.Status.READY &&
                Objects.equals(mYandexOrchestrator.getCurrentState().getVideoUrl(), videoUrl)) ||
                YandexVotApiClient.hasValidCachedResult(videoUrl, sourceLang, targetLang, useLively);

        boolean sameVideo = Objects.equals(mCurrentVideoId, videoId);
        Map<String, String> diagCtx = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.createSafeDiagnosticsContext(
                0L,
                isCachedHit ? "cache" : "api",
                sameVideo,
                useLively ? "live_voice" : "standard"
        );

        if (isCachedHit) {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_CACHE_HIT,
                    "Translation cache hit",
                    diagCtx
            );
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_EXISTING_RESULT_FOUND,
                    "Existing translation result ready for immediate reuse",
                    diagCtx
            );
            com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApiClient.TranslationResult cachedRes =
                    YandexVotApiClient.getCachedResult(videoUrl, sourceLang, targetLang, useLively);
            if (cachedRes != null && cachedRes.getStatus() == YandexVotApiClient.STATUS_FINISHED && cachedRes.getAudioUrl() != null) {
                com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotVoiceObservability.emit(
                        useLively,
                        cachedRes.getIsLivelyVoice(),
                        com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotVoiceObservability.VoiceObservationPath.CACHE_L1
                );
                mStateMachine.markLookupReady(
                        com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ReuseSource.BACKEND_READY_LOOKUP,
                        System.currentTimeMillis()
                );
                if (mUserArmed && progressOverlay() != null) {
                    progressOverlay().showLookupReady(getActivity());
                }
                if (sUseNewYandexBackend) {
                    startNewBackendWithReadyAudio(cachedRes.getAudioUrl(),
                            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ReuseSource.BACKEND_READY_LOOKUP,
                            videoId, videoUrl, useLively,
                            YandexVotState.VoiceType.fromBoolean(cachedRes.getIsLivelyVoice()));
                } else {
                    prepareAndStartTranslationAudio(cachedRes.getAudioUrl());
                }
                return;
            }
        } else {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_CACHE_MISS,
                    "Translation cache miss, requesting from network",
                    diagCtx
            );
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_REQUEST_STARTED,
                    "Translation request started",
                    diagCtx
            );
            if (mUserArmed && progressOverlay() != null) {
                progressOverlay().showPreparing(getActivity());
            }
        }

        ensureNewBackendComponents();

        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.stop();
        }
        if (mYandexPlaybackAdapter != null && mYandexOrchestrator != null) {
            mYandexOrchestrator.ensureGenerationAtLeast(mYandexPlaybackAdapter.getCurrentGeneration());
        }

        if (!com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxAdaptiveWaitPolicy.isDurationSupported(durationSec)) {
            Log.w(TAG, "VOT video duration unsupported: %fs > 14400s", durationSec);
            handleTranslationError(VotErrorCategory.UNSUPPORTED_VIDEO);
            return;
        }

        YandexVotOrchestrator.RequestParams params = new YandexVotOrchestrator.RequestParams(
                videoId,
                videoUrl,
                durationSec,
                sourceLang,
                targetLang,
                videoTitle,
                useLively,
                oauthToken
        );

        YandexVotLog.i(TAG, "VOT request started: backend=NEW, videoId=" + videoId + ", duration=" + ((long) durationSec) + "s, useLively=" + useLively + ", cached=" + isCachedHit);

        mNewBackendGenerationId = 0;
        mNewBackendGenerationId = mYandexOrchestrator.startTranslation(params);
    }

    private void startOldYandexBackend(boolean resetRetryCount, boolean subsequent) {
        if (getPlayer() == null || getPlayer().getVideo() == null) {
            MessageHelpers.showMessage(getContext(), R.string.vot_error_no_video);
            return;
        }

        ensureOriginalAudioForYandex();

        TrackInfo info;
        if (mTrackSwitchState == TrackSwitchState.STARTING_VOT && mPendingOriginalFormat != null) {
            info = VotAudioTrackHelper.from(mPendingOriginalFormat);
        } else {
            info = resolveAudioInfo();
        }
        if (VotAudioTrackHelper.isRussianOriginal(info) && !VotAudioTrackHelper.isRussianDubbedTrack(info, getAudioFormats())) {
            disarmWithMessage(R.string.vot_skip_russian);
            return;
        }

        if (info != null && VotAudioTrackHelper.isArabicLang(info.langCode)) {
            Map<String, String> errCtx = new HashMap<>();
            errCtx.put("sourceLang", info.langCode);
            errCtx.put("reason", "BLOCKED_EXTERNAL_BACKEND");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_UNSUPPORTED_SOURCE_LANGUAGE,
                    "Translation from Arabic source language is not supported by external backend",
                    errCtx
            );
            disarmWithMessage(R.string.vot_error_unsupported_language);
            return;
        }

        String videoUrl = getPlayer().getVideo().videoId != null
                ? com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.normalizeVideoUrl(getPlayer().getVideo().videoId)
                : null;
        if (videoUrl == null) {
            MessageHelpers.showMessage(getContext(), R.string.vot_error_no_video);
            return;
        }

        if (mTranslationDisposable != null && !mTranslationDisposable.isDisposed()
                && videoUrl.equals(mPendingVideoUrl)) {
            return;
        }

        // Double-start protection: stop new backend if running
        stopNewYandexBackend();
        mIsNewBackendActive = false;

        // Mutual exclusion with shadow controller
        YandexVotShadowController shadow = YandexVotShadowController.instance();
        if (shadow != null && shadow.isEnabled()) {
            Log.w(TAG, "Stopping active shadow controller before starting old backend user flow");
            shadow.stopTranslation();
            shadow.setEnabled(false);
        }

        if (!subsequent) {
            cancelTranslationJob();
        } else {
            Utils.removeCallbacks(mRetryCountdownRunnable);
            mRetrySecondsRemaining = 0;
            if (mTranslationDisposable != null && !mTranslationDisposable.isDisposed()) {
                mTranslationDisposable.dispose();
                mTranslationDisposable = null;
            }
        }

        if (resetRetryCount) {
            mTranslationRetryCount = 0;
            mRetrySecondsRemaining = 0;
            Utils.removeCallbacks(mRetryCountdownRunnable);
            mOverlayProgress.reset();
        }
        final int requestSessionId = ++mTranslationSessionId;
        mPendingToastShown = false;
        mPendingVideoUrl = videoUrl;
        long now = SystemClock.elapsedRealtime();

        if (!subsequent) {
            mRequestStartTimestamp = now;
            mLastBackendPendingTimestamp = mRequestStartTimestamp;
            mLastRealStageProgressTimestamp = mRequestStartTimestamp;
            mProgressTimer.start(mRequestStartTimestamp);
            mRequestStartPositionMs = getPlayer() != null ? Math.max(0L, getPlayer().getPositionMs()) : 0L;
            mRequestWasAutoTranslate = !mUserArmed;
            mUserSeekedDuringPreparation = false;
            mUserManuallyPaused = false;
            if (votData().isPauseWhilePreparingTranslation() && getPlayer() != null && getPlayer().containsMedia() && getPlayer().getPlayWhenReady()) {
                mPausedByTranslationPreparation = true;
                getPlayer().setPlayWhenReady(false);
            } else if (!mFallbackTriggered || !mPausedByTranslationPreparation) {
                mPausedByTranslationPreparation = false;
            }
        } else {
            if (mRequestStartTimestamp == 0) {
                mRequestStartTimestamp = now;
            }
            if (mLastBackendPendingTimestamp == 0) {
                mLastBackendPendingTimestamp = now;
            }
            if (mLastRealStageProgressTimestamp == 0) {
                mLastRealStageProgressTimestamp = now;
            }
        }
        setState(STATE_PENDING);

        Utils.removeCallbacks(mProgressTickRunnable);
        Utils.postDelayed(mProgressTickRunnable, PROGRESS_TICK_INTERVAL_MS);

        long durationSec = Math.max(1, getPlayer().getDurationMs() / 1000);
        final boolean requestUsesOAuth = votData().isLivelyVoiceEnabled();
        Log.i(TAG, "VOT request started: backend=OLD, duration=" + durationSec + "s, userArmed=" + mUserArmed
                + ", retryCount=" + mTranslationRetryCount + ", subsequent=" + subsequent);
        mTranslationDisposable = votClient().observeTranslation(videoUrl, durationSec, subsequent, requestedUrl -> {
            if (!isCurrentTranslationRequest(requestSessionId, requestedUrl)) {
                Log.w(TAG, "VOT: audio source requested for stale session %d", requestSessionId);
                return null;
            }
            MediaItemFormatInfo formatInfo = getFormatInfo(null);
            if (formatInfo == null || formatInfo.getAdaptiveFormats() == null) {
                Log.w(TAG, "VOT: no MediaItemFormatInfo available for audio upload");
                return null;
            }
            MediaFormat best = VotMediaFormatSelector.selectBestAudioFormat(formatInfo.getAdaptiveFormats());
            if (best == null) {
                Log.w(TAG, "VOT: no compatible audio format found for upload");
                return null;
            }
            Log.i(TAG, "VOT: selected format for upload: %s",
                    VotMediaFormatSelector.safeFormatDescription(best));
            return VotYouTubeAudioSource.fromMediaFormat(best);
        })
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        progress -> onVotProgress(requestSessionId, videoUrl, progress),
                        error -> onVotError(requestSessionId, videoUrl, requestUsesOAuth, error)
                );
    }

    private void stopNewYandexBackend() {
        mNewBackendGenerationId = 0;
        if (mSignedUrlRefreshDisposable != null) {
            if (!mSignedUrlRefreshDisposable.isDisposed()) {
                mSignedUrlRefreshDisposable.dispose();
            }
            mSignedUrlRefreshDisposable = null;
        }
        Utils.removeCallbacks(mProgressTickRunnable);
        Utils.removeCallbacks(mPostProcessWatchdogRunnable);
        Utils.removeCallbacks(mTranslationWatchdogRunnable);
        mProgressTimer.clear();
        if (mYandexOrchestrator != null) {
            mYandexOrchestrator.cancel();
        }
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.stop();
        }
        restoreMainVolume();
        mIsNewBackendActive = false;
    }

    private void ensureNewBackendComponents() {
        Context context = getContext();
        if (mYandexPlaybackAdapter == null && context != null) {
            mYandexPlaybackAdapter = new YandexVotPlaybackAdapter(
                    YandexVotPlaybackAdapter.createDefaultPlayerFactory(context),
                    createNewBackendDuckingBridge()
            );
        }
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.setStateListener(mNewBackendPlaybackListener);
        }

        if (mYandexOrchestrator == null) {
            SmartTubeYandexVotAudioSourceProvider sourceProvider = new SmartTubeYandexVotAudioSourceProvider(
                    (vid, vurl) -> {
                        String currentVideoId = vid != null ? vid : (getVideo() != null ? getVideo().videoId : mCurrentVideoId);
                        return getFormatInfo(currentVideoId);
                    }
            );
            mYandexOrchestrator = new YandexVotOrchestrator(
                    YandexVotApi.DEFAULT,
                    sourceProvider,
                    YandexVotAudioUploadTransport.DEFAULT
            );
            mYandexOrchestrator.setListener(mNewBackendOrchestratorListener);
        }
    }

    private YandexVotPlaybackAdapter.AudioDuckingBridge createNewBackendDuckingBridge() {
        return new YandexVotPlaybackAdapter.AudioDuckingBridge() {
            @Override
            public void duckOriginalAudio() {
                duckMainAudio();
            }

            @Override
            public void restoreOriginalAudio() {
                restoreMainVolume();
            }

            @Override
            public float getTranslationVolume() {
                return votData().getTranslationVolumeMultiplier();
            }

            @Override
            public long getCurrentVideoPositionMs() {
                return getPlayer() != null ? getPlayer().getPositionMs() : 0L;
            }

            @Override
            public boolean isMainVideoPlaying() {
                return getPlayer() != null && (getPlayer().isPlaying()
                        || (mPausedByTranslationPreparation && !mUserManuallyPaused));
            }

            @Override
            public boolean isMainVideoBuffering() {
                return mIsMainPlayerBuffering && (getPlayer() == null || !getPlayer().isPlaying());
            }

            @Override
            public long getVideoDurationMs() {
                return getPlayer() != null ? getPlayer().getDurationMs() : Long.MAX_VALUE;
            }

            @Override
            public float getMainPlaybackSpeed() {
                return getPlayer() != null ? getPlayer().getSpeed() : 1.0f;
            }

            @Override
            public long determineInitialPlaybackPosition() {
                return VoiceTranslateController.this.determineInitialPlaybackPosition();
            }

            @Override
            public void setOriginalVideoVolume(float volume01) {
                if (getPlayer() != null) {
                    getPlayer().setVolume(volume01);
                }
            }

            @Override
            public float getOriginalVideoVolume() {
                return getPlayer() != null ? getPlayer().getVolume() : 1.0f;
            }

            @Override
            public boolean isOriginalVideoMuted() {
                return getPlayer() != null && getPlayer().getVolume() <= 0.001f;
            }

            @Override
            public void setOriginalVideoMuted(boolean muted) {
                if (getPlayer() != null && muted) {
                    getPlayer().setVolume(0f);
                }
            }

            @Override
            public boolean isAudioBoosterEnabled() {
                return votData().isAudioBoosterEnabled();
            }

            @Override
            public int getAudioBoosterPercent() {
                return votData().getAudioBoosterPercent();
            }

            @Override
            public boolean isAutoVolumeEnabled() {
                return votData().isAutoVolumeEnabled();
            }

            @Override
            public boolean isSmartDuckingEnabled() {
                return votData().isSmartDuckingEnabled();
            }

            @Override
            public boolean isSyncVolumeEnabled() {
                return votData().isSyncVolumeEnabled();
            }

            @Override
            public float getOriginalVolumeMultiplier() {
                return votData().getOriginalVolumeMultiplier();
            }

            @Override
            public Float getDuckingStrength01() {
                return votData().getSmartDuckingStrength01();
            }

            @Override
            public String getProxyWorkerHost() {
                return com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxAudioProxyFallback.DEFAULT_PROXY_WORKER_HOST;
            }
        };
    }

    private void onNewBackendStateChanged(YandexVotState state) {
        if (!mIsNewBackendActive) {
            return;
        }

        if (state.getStatus() == YandexVotState.Status.REQUESTING && state.getGenerationId() > mNewBackendGenerationId) {
            mNewBackendGenerationId = state.getGenerationId();
        }

        if (mNewBackendGenerationId != 0 && mNewBackendGenerationId != state.getGenerationId()) {
            YandexVotLog.w(TAG, "VOT NEW backend: ignoring stale state status=" + state.getStatus() + ", gen=" + state.getGenerationId() + ", currentGen=" + mNewBackendGenerationId);
            return;
        }

        YandexVotState.Status status = state.getStatus();
        YandexVotLog.i(TAG, "VOT NEW backend state: status=" + status + ", gen=" + state.getGenerationId());

        switch (status) {
            case REQUESTING:
                setState(STATE_PENDING);
                mOverlayProgress.onLookup();
                updateVoiceButtonProgress(-1, BTN_STAGE_PREPARING);
                break;
            case WAITING:
                setState(STATE_PENDING);
                int remainingSec = state.getRemainingSeconds();
                mPendingEtaSec = remainingSec;
                long nowElapsed = SystemClock.elapsedRealtime();
                mLastBackendPendingTimestamp = nowElapsed;
                if (mStateMachine.getCurrentState() != com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.WAITING_PROVIDER) {
                    mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.WAITING_PROVIDER, System.currentTimeMillis());
                    mLastRealStageProgressTimestamp = nowElapsed;
                    mPendingToastShown = false;
                }
                com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ProgressUpdateType pollType =
                        mStateMachine.onProgressPoll(-1, remainingSec, System.currentTimeMillis());
                if (pollType == com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ProgressUpdateType.REAL_PROGRESS) {
                    mLastRealStageProgressTimestamp = nowElapsed;
                }
                mProgressTimer.reconcileEta(remainingSec, mLastBackendPendingTimestamp);
                if (mUserArmed && progressOverlay() != null) {
                    progressOverlay().showProcessing(getActivity(), mOverlayProgress.onProcessingHeartbeat(remainingSec));
                }
                Utils.removeCallbacks(mProgressTickRunnable);
                mProgressTickRunnable.run();
                break;
            case AUDIO_REQUIRED:
                YandexVotLog.i(TAG, "VOT NEW backend: AUDIO_REQUIRED received (upload_part=" + (state.getCurrentPart() >= 0 ? (state.getCurrentPart() + 1) + "/" + state.getTotalParts() : "pending") + ")");
                setState(STATE_PENDING);
                mLastBackendPendingTimestamp = SystemClock.elapsedRealtime();
                mLastRealStageProgressTimestamp = mLastBackendPendingTimestamp;
                mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.PROCESSING, System.currentTimeMillis());
                updateVoiceButtonProgress(-1, BTN_STAGE_PREPARING);
                if (mUserArmed && progressOverlay() != null) {
                    progressOverlay().showProcessing(getActivity(), mOverlayProgress.onProcessingHeartbeat(-1));
                }
                break;
            case PREPARING_AUDIO:
                setState(STATE_PENDING);
                mLastBackendPendingTimestamp = SystemClock.elapsedRealtime();
                mLastRealStageProgressTimestamp = mLastBackendPendingTimestamp;
                mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.PROCESSING, System.currentTimeMillis());
                updateVoiceButtonProgress(-1, BTN_STAGE_PREPARING);
                Utils.removeCallbacks(mTranslationWatchdogRunnable);
                Utils.postDelayed(mTranslationWatchdogRunnable, TRANSLATION_WATCHDOG_TIMEOUT_MS);
                if (mUserArmed && progressOverlay() != null) {
                    progressOverlay().showProcessing(getActivity(), mOverlayProgress.onProcessingHeartbeat(-1));
                }
                break;
            case UPLOADING:
                setState(STATE_PENDING);
                mLastBackendPendingTimestamp = SystemClock.elapsedRealtime();
                mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.PROCESSING, System.currentTimeMillis());
                Utils.removeCallbacks(mTranslationWatchdogRunnable);
                Utils.postDelayed(mTranslationWatchdogRunnable, TRANSLATION_WATCHDOG_TIMEOUT_MS);
                if (state.getTotalParts() > 0 && state.getCurrentPart() >= 0) {
                    int percent = mOverlayProgress.onUploadPart(state.getCurrentPart(), state.getTotalParts());
                    if (mStateMachine.onProgressPoll(percent, -1, System.currentTimeMillis()) ==
                            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ProgressUpdateType.REAL_PROGRESS) {
                        mLastRealStageProgressTimestamp = mLastBackendPendingTimestamp;
                    }
                    updateVoiceButtonProgress(percent, BTN_STAGE_REAL_PROGRESS);
                    if (progressOverlay() != null) {
                        progressOverlay().updateRealProgress(percent);
                    }
                }
                break;
            case READY:
                YandexVotLog.i(TAG, "VOT NEW backend READY (audio_url_present=" + (state.getAudioUrl() != null) + ")");
                Utils.removeCallbacks(mProgressTickRunnable);
                Utils.removeCallbacks(mRetryCountdownRunnable);
                mTranslationRetryCount = 0;
                mRetrySecondsRemaining = 0;
                mProgressTimer.clear();
                if (mUserExplicitlySelectedOriginal) {
                    YandexVotLog.i(TAG, "User explicitly selected original audio; not activating ready translation");
                    break;
                }
                if (!com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.isValidAudioUrl(state.getAudioUrl())) {
                    YandexVotLog.w(TAG, "VOT NEW backend READY with invalid audio URL; failing cleanly");
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_INVALID_AUDIO_URL,
                            "Translation READY received with invalid audio URL"
                    );
                    handleNewBackendError(state.getGenerationId(), "invalid_audio_url", "invalid_audio_url", false);
                    break;
                }
                long elapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - mRequestStartTimestamp);
                YandexVotState.VoiceType receivedVoice = state.getReceivedVoiceType();
                boolean cacheAsLiveVoice = receivedVoice == YandexVotState.VoiceType.LIVELY
                        || (receivedVoice == YandexVotState.VoiceType.UNKNOWN && state.isRequestedLively());
                String diagVoiceMode = receivedVoice == YandexVotState.VoiceType.LIVELY
                        ? "live_voice"
                        : (receivedVoice == YandexVotState.VoiceType.STANDARD ? "standard" : "unknown");
                boolean isServerExisting = mStateMachine.getCurrentState() == com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.REQUESTING ||
                        mStateMachine.getCurrentState() == com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.LOOKUP;
                if (isServerExisting) {
                    mStateMachine.markLookupReady(
                            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ReuseSource.BACKEND_READY_LOOKUP,
                            System.currentTimeMillis()
                    );
                    Map<String, String> existCtx = new HashMap<>();
                    existCtx.put("source", "BACKEND_READY_LOOKUP");
                    existCtx.put("finalPath", "EXISTING_READY");
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_EXISTING_RESULT_FOUND,
                            "Server already had translation ready on first request (Server Existing)",
                            existCtx
                    );
                    com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.incrementServerExisting();
                }
                if (state.getAudioUrl() != null && !state.getAudioUrl().isEmpty()) {
                    TrackInfo audioInfo = resolveAudioInfo();
                    String srcLang = audioInfo != null && audioInfo.langCode != null ? audioInfo.langCode : "";
                    if (srcLang != null && !srcLang.isEmpty() && !"auto".equals(srcLang)) {
                        getLanguagePipeline().rememberResolvedLanguage(mCurrentVideoId, srcLang);
                    }
                    String tgtLang = votData().getTargetLanguage();
                    if (tgtLang == null || tgtLang.isEmpty()) tgtLang = "ru";
                    if (VotAudioTrackHelper.isRussianLang(srcLang) || VotAudioTrackHelper.isSameLanguage(srcLang, tgtLang)) {
                        srcLang = "auto";
                    } else if (VotAudioTrackHelper.isUkrainianLang(srcLang)) {
                        tgtLang = "ru";
                    }
                    double durSec = (getPlayer() != null && getPlayer().getDurationMs() > 0) ? (getPlayer().getDurationMs() / 1000.0) : 1.0;
                    com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.storeReadyTranslation(
                            state.getVideoId() != null ? state.getVideoId() : (mCurrentVideoId != null ? mCurrentVideoId : ""),
                            state.getVideoUrl() != null ? state.getVideoUrl() : (mPendingVideoUrl != null ? mPendingVideoUrl : ""),
                            srcLang,
                            tgtLang,
                            state.getAudioUrl(),
                            durSec,
                            cacheAsLiveVoice
                    );
                }
                Map<String, String> readyCtx = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.createSafeDiagnosticsContext(
                        elapsedMs,
                        isServerExisting ? "existing" : (elapsedMs < 500 ? "cache" : "api"),
                        true,
                        diagVoiceMode
                );
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_READY,
                        "Translation ready",
                        readyCtx
                );
                if (com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.isStartupSlow(elapsedMs, state.isRequestedLively())) {
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_STARTUP_SLOW,
                            "Translation startup took longer than threshold",
                            readyCtx
                    );
                }
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.debug(
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_REUSE_ACTIVE,
                        "Translation ready/active for video: " + state.getVideoId()
                );
                mOverlayProgress.onArtifactReady();
                updateVoiceButtonProgress(99, BTN_STAGE_ATTACHING);
                logBackendTelemetrySnapshot("ATTACHING_STAGE_99_NEW", state.getAudioUrl());
                mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.ATTACHING, android.os.SystemClock.elapsedRealtime());
        mStateMachine.markAudioPending();
                Utils.removeCallbacks(mPostProcessWatchdogRunnable);
                Utils.postDelayed(mPostProcessWatchdogRunnable, TRANSLATION_POSTPROCESS_TIMEOUT_MS);
                if (mUserArmed && progressOverlay() != null) {
                    progressOverlay().showAttaching(getActivity());
                }
                if (mYandexPlaybackAdapter != null) {
                    mYandexPlaybackAdapter.onStateChanged(state);
                }
                break;
            case ERROR:
                Utils.removeCallbacks(mProgressTickRunnable);
                mProgressTimer.clear();
                handleNewBackendError(state.getGenerationId(), state.getErrorMessage(), state.getErrorCategory(), false);
                break;
            case CANCELLED:
                Utils.removeCallbacks(mProgressTickRunnable);
                mProgressTimer.clear();
                stopNewYandexBackend();
                break;
            case IDLE:
                break;
        }
    }

    public static int extractHttpStatusCode(String errorMsg, String errorCategory) {
        if (errorMsg != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("HTTP\\s+(\\d{3})", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(errorMsg);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {}
            }
        }
        if ("rate_limited".equals(errorCategory)) return 429;
        if ("auth".equals(errorCategory)) return 401;
        if ("not_found".equals(errorCategory)) return 404;
        if ("http_server_error".equals(errorCategory)) return 500;
        return 0;
    }

    private void handleNewBackendError(long generationId, String errorMsg, boolean isPlaybackError) {
        handleNewBackendError(generationId, errorMsg, null, isPlaybackError);
    }

    private void handleNewBackendError(long generationId, String errorMsg, String errorCategory, boolean isPlaybackError) {
        if (!isCurrentNewBackendSession(generationId)) {
            YandexVotLog.w(TAG, "Ignoring stale error callback for generation=" + generationId);
            return;
        }

        int httpStatus = extractHttpStatusCode(errorMsg, errorCategory);
        if (httpStatus > 0) {
            mStateMachine.recordHttpStatus(httpStatus);
        }

        // Self-heal: if playback failed on a CACHED or expired translation URL (403/410/invalidated on server),
        // refresh signed URL from server without restarting translation from scratch.
        if (isPlaybackError && !mCachedUrlRefreshAttempted && mCurrentVideoId != null) {
            mCachedUrlRefreshAttempted = true;
            YandexVotLog.w(TAG, "Playback error on translation audio (" + errorMsg + "). Attempting signed URL refresh from server.");
            Map<String, String> expCtx = new HashMap<>();
            expCtx.put("videoId", mCurrentVideoId);
            expCtx.put("reuseSource", mStateMachine.getReuseSource().name());
            expCtx.put("error", errorMsg != null ? errorMsg : "unknown");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_CACHED_URL_EXPIRED,
                    "Translation audio URL failed playback, refreshing signed URL from server",
                    expCtx
            );
            long resumePos = getPlayer() != null ? getPlayer().getPositionMs() : 0L;
            float resumeSpeed = getPlayer() != null ? getPlayer().getSpeed() : 1.0f;
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.invalidate(mCurrentVideoId, mPendingVideoUrl);
            com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApiClient.invalidateCachedResult(mPendingVideoUrl);

            if (mSignedUrlRefreshDisposable != null && !mSignedUrlRefreshDisposable.isDisposed()) {
                mSignedUrlRefreshDisposable.dispose();
            }
            mSignedUrlRefreshDisposable = io.reactivex.Single.fromCallable(() -> {
                String videoUrl = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.normalizeVideoUrl(mCurrentVideoId);
                return com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApiClient.requestTranslation(
                        videoUrl, 0.0, "", "ru", "", false, null, true
                );
            })
            .subscribeOn(io.reactivex.schedulers.Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(res -> {
                if (!isCurrentNewBackendSession(generationId)) {
                    return;
                }
                if (res != null && res.isReady() && res.getAudioUrl() != null && mYandexPlaybackAdapter != null && mIsNewBackendActive) {
                    YandexVotLog.i(TAG, "Signed URL refreshed, updating adapter source to " + res.getAudioUrl() + " at pos " + resumePos);
                    mPendingReadyAudioUrl = res.getAudioUrl();
                    Utils.removeCallbacks(mPostProcessWatchdogRunnable);
                    Utils.postDelayed(mPostProcessWatchdogRunnable, TRANSLATION_POSTPROCESS_TIMEOUT_MS);
                    mYandexPlaybackAdapter.refreshSource(generationId, res.getAudioUrl(), resumePos, resumeSpeed);
                } else {
                    YandexVotLog.w(TAG, "Signed URL refresh did not produce ready audio URL, restarting normal translation");
                    mState = STATE_OFF;
                    startYandexTranslation(false, false);
                }
            }, err -> {
                if (!isCurrentNewBackendSession(generationId)) {
                    return;
                }
                YandexVotLog.w(TAG, "Signed URL refresh failed: " + err.getMessage() + ", restarting normal translation");
                mState = STATE_OFF;
                startYandexTranslation(false, false);
            });
            return;
        }

        boolean isPrePlayback = !mNewBackendPlaybackStarted;
        boolean isAuthError = "session_required".equals(errorMsg) || "token_expired".equals(errorMsg) ||
                "account_required".equals(errorMsg) || "auth_rejected".equals(errorMsg);
        if (isAuthError && getContext() != null) {
            com.liskovsoft.smartyoutubetv2.common.vox.account.VoxAccountManager accountMgr =
                    com.liskovsoft.smartyoutubetv2.common.vox.account.VoxAccountManager.instance(getContext());
            if (votData().hasOAuthToken()) {
                accountMgr.markTokenExpired();
            } else {
                accountMgr.markAccountRequired();
            }
        }

        if (isPrePlayback && !isAuthError && !mFallbackTriggered && mStateMachine.canAttemptFallback()) {
            YandexVotLog.w(TAG, "VOT NEW backend failed PRE-PLAYBACK (" + errorMsg + "). Falling back to OLD production backend once.");
            mFallbackTriggered = true;
            mStateMachine.recordFallbackAttempt(errorMsg != null ? errorMsg : "new_backend_error");
            long nowMs = System.currentTimeMillis();
            long nowElapsed = android.os.SystemClock.elapsedRealtime();
            mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.WAITING_PROVIDER, nowMs);
            mLastBackendPendingTimestamp = nowElapsed;
            mLastRealStageProgressTimestamp = nowElapsed;
            Map<String, String> fbCtx = new HashMap<>(mStateMachine.toDiagnosticsContext());
            fbCtx.put("primaryFailure", errorMsg != null ? errorMsg : "unknown");
            fbCtx.put("fallbackCount", mStateMachine.getFallbackAttempted() ? "1" : "0");
            if (httpStatus > 0) {
                fbCtx.put("httpStatus", String.valueOf(httpStatus));
                fbCtx.put("httpClass", mStateMachine.getLastHttpStatusClass());
            }
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_FALLBACK_ATTEMPT,
                    "Bounded fallback from NEW backend to OLD backend",
                    fbCtx
            );
            stopNewYandexBackend();
            startOldYandexBackend(false, false);
        } else {
            YandexVotLog.e(TAG, "VOT NEW backend failed POST-PLAYBACK or fallback already triggered (" + errorMsg + "). Stopping cleanly without fallback.");
            mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.FAILED, System.currentTimeMillis());
            boolean wasUserArmed = mUserArmed;
            stopNewYandexBackend();
            disarmQuiet();
            if (wasUserArmed) {
                showBriefErrorButtonState();
                if (progressOverlay() != null) {
                    VotErrorCategory category;
                    if ("session_required".equals(errorMsg)) {
                        category = votData().hasOAuthToken() ? VotErrorCategory.TOKEN_EXPIRED : VotErrorCategory.ACCOUNT_REQUIRED;
                    } else {
                        category = VotErrorCategory.fromMarker(errorMsg);
                    }
                    if (category == VotErrorCategory.TIMEOUT) {
                        progressOverlay().showTimeout(getActivity());
                    } else {
                        String msg = getContext() != null ? getContext().getString(category.getMessageResId()) : null;
                        progressOverlay().showError(getActivity(), msg);
                    }
                }
            }
        }
    }

    public void setVoiceType(String voiceId) {
        String effectiveId = "live".equalsIgnoreCase(voiceId) ? "live" : "standard";
        votData().setSelectedVoiceId(effectiveId);
        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.VOT_VOICE_SELECTED,
                "User selected translation voice: " + effectiveId,
                java.util.Collections.singletonMap("voiceId", effectiveId)
        );
        boolean wasArmed = mArmed || mUserArmed || mState == STATE_ACTIVE;
        stopNewYandexBackend();
        cancelTranslationJob();
        releaseTranslationPlayer();
        if (wasArmed) {
            startYandexTranslation(false, false);
        }
    }

    private boolean isCurrentNewBackendSession(long generationId) {
        boolean valid = mIsNewBackendActive && mNewBackendGenerationId != 0 && generationId == mNewBackendGenerationId;
        if (!valid && generationId != 0) {
            Map<String, String> staleCtx = new HashMap<>();
            staleCtx.put("staleGenerationId", String.valueOf(generationId));
            staleCtx.put("currentGenerationId", String.valueOf(mNewBackendGenerationId));
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.d(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_STALE_SESSION_DROPPED,
                    "Dropped stale translation session callback",
                    staleCtx
            );
        }
        return valid;
    }

    public void setYandexOrchestrator(@Nullable YandexVotOrchestrator orchestrator) {
        mYandexOrchestrator = orchestrator;
        if (mYandexOrchestrator != null) {
            mYandexOrchestrator.setListener(mNewBackendOrchestratorListener);
        }
    }

    public void setYandexPlaybackAdapter(@Nullable YandexVotPlaybackAdapter adapter) {
        mYandexPlaybackAdapter = adapter;
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.setStateListener(mNewBackendPlaybackListener);
        }
    }

    public boolean isNewBackendActive() {
        return mIsNewBackendActive;
    }

    public boolean isFallbackTriggered() {
        return mFallbackTriggered;
    }

    public boolean isNewBackendPlaybackStarted() {
        return mNewBackendPlaybackStarted;
    }

    public long getNewBackendGenerationId() {
        return mNewBackendGenerationId;
    }

    public YandexVotOrchestrator getYandexOrchestrator() {
        return mYandexOrchestrator;
    }

    public YandexVotPlaybackAdapter getYandexPlaybackAdapter() {
        return mYandexPlaybackAdapter;
    }

    private void ensureOriginalAudioForYandex() {
        if (getPlayer() == null) {
            return;
        }
        TrackInfo current = resolveAudioInfo();
        if (current != null && !VotAudioTrackHelper.isRussianLang(current.langCode)
                && VotAudioTrackHelper.isOriginalTrack(current)
                && !VotAudioTrackHelper.isYoutubeAutoDub(current)) {
            return;
        }
        FormatItem original = VotAudioTrackHelper.findBestOriginalForYandex(getAudioFormats());
        if (original == null) {
            return;
        }
        FormatItem active = getPlayer().getAudioFormat();
        if (!VotAudioTrackHelper.isSameFormat(active, original)) {
            saveCurrentAudioFormatBeforeSwitch(original);
            getPlayer().setFormat(original);
        }
    }

    private void saveCurrentAudioFormatBeforeSwitch(FormatItem target) {
        if (getPlayer() == null || target == null || mSavedAudioFormat != null) {
            return;
        }
        FormatItem current = getPlayer().getAudioFormat();
        if (current != null && !VotAudioTrackHelper.isSameFormat(current, target)) {
            mSavedAudioFormat = current;
        }
    }

    private void restoreSavedAudioFormat() {
        if (mState == STATE_ACTIVE || mState == STATE_PENDING || mUserArmed) {
            Log.i(TAG, "VOT: suppressing saved audio format restore because translation is active/pending/armed");
            mRestorableDubFormat = null;
            mPendingOriginalFormat = null;
            mSavedAudioFormat = null;
            return;
        }
        if (!mUserManuallyChangedTrack && mRestorableDubFormat != null && getPlayer() != null) {
            Log.d(TAG, "VOT manual: restoring previous audio track");
            mTrackSwitchState = TrackSwitchState.RESTORING_PREVIOUS_TRACK;
            Map<String, String> ctx = new HashMap<>();
            ctx.put("restoredDubLang", mRestorableDubFormat.getLanguage() != null ? mRestorableDubFormat.getLanguage() : "unknown");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.i(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_AUDIO_RESTORED_DUB,
                    "Restored previous YouTube audio track after VOT cancelled or stopped",
                    ctx
            );
            getPlayer().setFormat(mRestorableDubFormat);
            mRestorableDubFormat = null;
            mPendingOriginalFormat = null;
            mSavedAudioFormat = null;
            return;
        }
        if (mSavedAudioFormat != null && getPlayer() != null) {
            getPlayer().setFormat(mSavedAudioFormat);
            mSavedAudioFormat = null;
        }
        mRestorableDubFormat = null;
        mPendingOriginalFormat = null;
    }

    @Nullable
    private java.util.List<String> extractNonTranslatedSubtitleLangs() {
        List<FormatItem> subFormats = getPlayer() != null ? getPlayer().getSubtitleFormats() : null;
        if (subFormats == null || subFormats.isEmpty()) {
            return null;
        }
        java.util.LinkedHashSet<String> distinct = new java.util.LinkedHashSet<>();
        for (FormatItem item : subFormats) {
            if (item == null) {
                continue;
            }
            String rawLang = item.getLanguage();
            if (rawLang == null || rawLang.isEmpty()) {
                continue;
            }
            if (com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.SubtitleTrack.isAuto(rawLang)) {
                continue;
            }
            String normalized = com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.normalizeToRequestLang(rawLang);
            if (com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.isResolvedLanguage(normalized)) {
                distinct.add(normalized);
            }
        }
        if (distinct.size() == 1) {
            return java.util.Collections.singletonList(distinct.iterator().next());
        }
        return null;
    }

    private TrackInfo resolveAudioInfo() {
        if (getPlayer() == null) {
            return VotAudioTrackHelper.from(null);
        }
        return VotAudioTrackHelper.resolveCurrent(getPlayer().getAudioFormat(), getAudioFormats());
    }

    private List<FormatItem> getAudioFormats() {
        return getPlayer() != null ? getPlayer().getAudioFormats() : null;
    }

    @Nullable
    private MediaItemFormatInfo getFormatInfo() {
        return getFormatInfo(null);
    }

    @Nullable
    private MediaItemFormatInfo getFormatInfo(@Nullable String targetVideoId) {
        String currentVideoId = targetVideoId != null ? targetVideoId : (getVideo() != null ? getVideo().videoId : null);
        VideoLoaderController loader = getController(VideoLoaderController.class);
        if (loader != null && loader.getFormatInfo() != null) {
            MediaItemFormatInfo loaderFormat = loader.getFormatInfo();
            if (currentVideoId == null || loaderFormat.getVideoId() == null || currentVideoId.equals(loaderFormat.getVideoId())) {
                return loaderFormat;
            }
            Log.w(TAG, "VOT: cached VideoLoaderController formatInfo belongs to %s, current is %s",
                    loaderFormat.getVideoId(), currentVideoId);
        }
        if (currentVideoId != null) {
            ServiceManager service = YouTubeServiceManager.instance();
            if (service != null && service.getMediaItemService() != null) {
                try {
                    return service.getMediaItemService().getFormatInfo(currentVideoId);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private void onVotProgress(int requestSessionId, String requestVideoUrl, VotProgress progress) {
        if (!isCurrentTranslationRequest(requestSessionId, requestVideoUrl)) {
            Log.w(TAG, "Ignoring stale VOT progress callback for session=%d", requestSessionId);
            return;
        }

        long nowElapsed = SystemClock.elapsedRealtime();
        mLastBackendPendingTimestamp = nowElapsed;

        switch (progress.type) {
            case VotProgress.TYPE_LIVELY_FALLBACK:
                Log.i(TAG, "VOT: lively voice unavailable, falling back to standard voice");
                MessageHelpers.showMessage(getContext(), R.string.vot_lively_fallback_standard);
                break;
            case VotProgress.TYPE_WAITING:
                if (progress.remainingTimeSec > 0) {
                    mPendingEtaSec = progress.remainingTimeSec;
                }
                if (mStateMachine.getCurrentState() != com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.WAITING_PROVIDER) {
                    mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.WAITING_PROVIDER, System.currentTimeMillis());
                    mLastRealStageProgressTimestamp = nowElapsed;
                    mPendingToastShown = false;
                }
                if (progress.remainingTimeSec > 0) {
                    if (mStateMachine.onProgressPoll(-1, progress.remainingTimeSec, System.currentTimeMillis()) ==
                            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ProgressUpdateType.REAL_PROGRESS) {
                        mLastRealStageProgressTimestamp = nowElapsed;
                    }
                    mProgressTimer.reconcileEta(progress.remainingTimeSec, mLastBackendPendingTimestamp);
                }
                if (mUserArmed && progressOverlay() != null) {
                    progressOverlay().showProcessing(getActivity(),
                            mOverlayProgress.onProcessingHeartbeat(progress.remainingTimeSec));
                }
                if (progress.remainingTimeSec > 0) {
                    Log.d(TAG, "VOT ETA received: %ds, expected ready at +%ds", progress.remainingTimeSec, progress.remainingTimeSec);
                } else {
                    Log.d(TAG, "VOT pending (status=%d, remainingTime=%d)", progress.status, progress.remainingTimeSec);
                }
                setState(STATE_PENDING);
                mProgressTickRunnable.run();
                break;
            case VotProgress.TYPE_READY:
                Log.d(TAG, "VOT translation ready (audio URL received=%b)", progress.audioUrl != null);
                Utils.removeCallbacks(mProgressTickRunnable);
                Utils.removeCallbacks(mRetryCountdownRunnable);
                mTranslationRetryCount = 0;
                mRetrySecondsRemaining = 0;
                if (mUserExplicitlySelectedOriginal) {
                    Log.i(TAG, "User explicitly selected original audio; ignoring ready translation");
                    break;
                }
                if (!com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.isValidAudioUrl(progress.audioUrl)) {
                    Log.w(TAG, "VOT OLD backend READY with invalid audio URL; failing cleanly");
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_INVALID_AUDIO_URL,
                            "OLD backend READY received with invalid audio URL"
                    );
                    onTranslationFailed(VotErrorCategory.SERVER_UNAVAILABLE, -1);
                    break;
                }
                if (progress.audioUrl != null && !progress.audioUrl.isEmpty()) {
                    TrackInfo audioInfo = resolveAudioInfo();
                    String srcLang = audioInfo != null && audioInfo.langCode != null ? audioInfo.langCode : "";
                    if (srcLang != null && !srcLang.isEmpty() && !"auto".equals(srcLang)) {
                        getLanguagePipeline().rememberResolvedLanguage(mCurrentVideoId, srcLang);
                    }
                    String tgtLang = votData().getTargetLanguage();
                    if (tgtLang == null || tgtLang.isEmpty()) tgtLang = "ru";
                    double durSec = (getPlayer() != null && getPlayer().getDurationMs() > 0) ? (getPlayer().getDurationMs() / 1000.0) : 1.0;
                    boolean isLiveVoice = votData().isLivelyVoiceEnabled();
                    com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.storeReadyTranslation(
                            mCurrentVideoId != null ? mCurrentVideoId : "",
                            mPendingVideoUrl != null ? mPendingVideoUrl : "",
                            srcLang,
                            tgtLang,
                            progress.audioUrl,
                            durSec,
                            isLiveVoice
                    );
                }
                mOverlayProgress.onArtifactReady();
                updateVoiceButtonProgress(99, BTN_STAGE_ATTACHING);
                prepareAndStartTranslationAudio(progress.audioUrl);
                break;
            case VotProgress.TYPE_FAILED:
                Log.e(TAG, "VOT translation failed: %s", progress.message);
                VotErrorCategory category = VotErrorCategory.fromMarker(progress.message);
                onTranslationFailed(category, progress.retryAfterSec);
                break;
        }
    }

    private void onVotError(int requestSessionId, String requestVideoUrl,
                            boolean requestUsesOAuth, Throwable e) {
        if (!isCurrentTranslationRequest(requestSessionId, requestVideoUrl)) {
            Log.w(TAG, "Ignoring stale VOT error callback for session=%d", requestSessionId);
            return;
        }
        Log.e(TAG, "VOT error callback");
        VotErrorCategory errCategory;
        int retryAfterSec = -1;
        if (e instanceof VotHttpException) {
            VotHttpException httpEx = (VotHttpException) e;
            errCategory = VotErrorCategory.fromHttpCode(
                    httpEx.getStatusCode(), requestUsesOAuth);
            retryAfterSec = httpEx.getRetryAfterSec();
        } else {
            errCategory = VotErrorCategory.NETWORK_ERROR;
        }
        onTranslationFailed(errCategory, retryAfterSec);
    }

    private void onTranslationFailed(VotErrorCategory category, int retryAfterSec) {
        boolean isRetryable = category.isTransient() && mUserArmed;

        if (isRetryable && mTranslationRetryCount < MAX_TRANSLATION_RETRIES) {
            mTranslationRetryCount++;
            int delaySec = retryAfterSec > 0
                    ? Math.min(Math.max(3, retryAfterSec), 30)
                    : RETRY_BACKOFF_SEC[Math.min(mTranslationRetryCount - 1, RETRY_BACKOFF_SEC.length - 1)];

            Log.w(TAG, "VOT transient error (%s), scheduling retry %d/%d in %ds (video=%s)",
                    category, mTranslationRetryCount, MAX_TRANSLATION_RETRIES, delaySec, mCurrentVideoId);

            if (mTranslationDisposable != null && !mTranslationDisposable.isDisposed()) {
                mTranslationDisposable.dispose();
                mTranslationDisposable = null;
            }
            mRetrySecondsRemaining = delaySec;

            long now = SystemClock.elapsedRealtime();
            long remainingSec = mProgressTimer.getRemainingTimeSec(now);

            if (remainingSec > 0) {
                Log.d(TAG, "VOT retry %d/%d scheduled with ETA active (%ds remaining), preserving countdown",
                        mTranslationRetryCount, MAX_TRANSLATION_RETRIES, remainingSec);
            } else {
                Utils.removeCallbacks(mProgressTickRunnable);
                if (mUserArmed && progressOverlay() != null) {
                    progressOverlay().showRetryWait(getActivity(), mTranslationRetryCount, MAX_TRANSLATION_RETRIES, mRetrySecondsRemaining);
                }
            }
            setState(STATE_PENDING);

            Utils.removeCallbacks(mRetryCountdownRunnable);
            Utils.postDelayed(mRetryCountdownRunnable, 1000L);
            return;
        }

        Log.e(TAG, "VOT non-retryable error or retries exhausted (%s, attempt=%d/%d)",
                category, mTranslationRetryCount, MAX_TRANSLATION_RETRIES);
        mTranslationRetryCount = 0;
        mRetrySecondsRemaining = 0;
        Utils.removeCallbacks(mRetryCountdownRunnable);
        Utils.removeCallbacks(mProgressTickRunnable);

        boolean overlayHandled = false;
        if (mUserArmed && progressOverlay() != null) {
            if (category == VotErrorCategory.TIMEOUT) {
                progressOverlay().showTimeout(getActivity());
                overlayHandled = true;
            } else {
                String msg = getContext() != null ? getContext().getString(category.getMessageResId()) : null;
                progressOverlay().showError(getActivity(), msg);
                overlayHandled = true;
            }
        }
        handleTranslationError(category, overlayHandled);
    }

    private boolean isCurrentTranslationRequest(int requestSessionId, String requestVideoUrl) {
        if (!mArmed || getPlayer() == null || getPlayer().getVideo() == null) {
            return false;
        }
        String currentVideoUrl = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy.INSTANCE.normalizeVideoUrl(getPlayer().getVideo().videoId);
        return VotRequestGuard.isCurrent(
                requestSessionId,
                requestVideoUrl,
                mTranslationSessionId,
                mPendingVideoUrl,
                currentVideoUrl);
    }

    private void startNewBackendWithReadyAudio(String audioUrl,
                                               com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ReuseSource reuseSource,
                                               String videoId, String videoUrl, boolean useLively) {
        startNewBackendWithReadyAudio(audioUrl, reuseSource, videoId, videoUrl, useLively, YandexVotState.VoiceType.UNKNOWN);
    }

    private void startNewBackendWithReadyAudio(String audioUrl,
                                               com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.ReuseSource reuseSource,
                                               String videoId, String videoUrl, boolean useLively,
                                               @NonNull YandexVotState.VoiceType receivedVoiceType) {
        if (getPlayer() == null || getPlayer().getVideo() == null) {
            return;
        }
        if (!com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.isValidAudioUrl(audioUrl)) {
            Log.w(TAG, "startNewBackendWithReadyAudio called with invalid audioUrl");
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.invalidate(videoId, videoUrl);
            com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApiClient.invalidateCachedResult(videoUrl);
            onTranslationPlaybackError(new IOException("Invalid cached translation audio URL"));
            return;
        }
        ensureNewBackendComponents();
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.stop();
        }
        mIsNewBackendActive = true;
        mNewBackendPlaybackStarted = false;
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = true;
        long highestGen = Math.max(mNewBackendGenerationId, mYandexPlaybackAdapter != null ? mYandexPlaybackAdapter.getCurrentGeneration() : 0);
        if (mYandexOrchestrator != null) {
            highestGen = Math.max(highestGen, mYandexOrchestrator.getCurrentGenerationId());
        }
        final long gen = highestGen + 1;
        mNewBackendGenerationId = gen;
        mCurrentVideoId = videoId;
        mPendingVideoUrl = videoUrl;

        mStateMachine.markLookupReady(reuseSource, android.os.SystemClock.elapsedRealtime());
        mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.ATTACHING, android.os.SystemClock.elapsedRealtime());
        mStateMachine.markAudioPending();
        mStateMachine.markAudioPending();
        updateVoiceButtonProgress(99, BTN_STAGE_ATTACHING);
        logBackendTelemetrySnapshot("ATTACHING_STAGE_99_REUSE", audioUrl);
        Utils.removeCallbacks(mPostProcessWatchdogRunnable);
        Utils.postDelayed(mPostProcessWatchdogRunnable, TRANSLATION_POSTPROCESS_TIMEOUT_MS);

        if (mUserArmed && progressOverlay() != null) {
            progressOverlay().showAttaching(getActivity());
        }

        YandexVotState readyState = YandexVotState.ready(
                gen, videoId, videoUrl, null, audioUrl, useLively, receivedVoiceType
        );
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.onStateChanged(readyState);
        }
    }

    private void prepareAndStartTranslationAudio(String audioUrl) {
        if (getPlayer() == null || getPlayer().getVideo() == null) {
            return;
        }
        if (!com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.isValidAudioUrl(audioUrl)) {
            Log.w(TAG, "prepareAndStartTranslationAudio called with invalid audioUrl");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_INVALID_AUDIO_URL,
                    "Attempted to prepare translation audio with invalid URL"
            );
            onTranslationPlaybackError(new IOException("Invalid translation audio URL"));
            return;
        }
        final int sessionId = ++mTranslationSessionId;
        final String videoId = getPlayer().getVideo().videoId;
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = true;

        mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.ATTACHING, android.os.SystemClock.elapsedRealtime());
        mStateMachine.markAudioPending();
        updateVoiceButtonProgress(99, BTN_STAGE_ATTACHING);
        logBackendTelemetrySnapshot("ATTACHING_STAGE_99_OLD", audioUrl);
        Utils.removeCallbacks(mPostProcessWatchdogRunnable);
        Utils.postDelayed(mPostProcessWatchdogRunnable, TRANSLATION_POSTPROCESS_TIMEOUT_MS);

        if (mUserArmed && progressOverlay() != null) {
            progressOverlay().showAttaching(getActivity());
        }

        com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxAudioProxyFallback.BoundedRouteTracker routeTracker =
                new com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxAudioProxyFallback.BoundedRouteTracker(
                        audioUrl,
                        com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxAudioProxyFallback.DEFAULT_PROXY_WORKER_HOST
                );
        prepareOldBackendAudioPlayer(sessionId, videoId, audioUrl, routeTracker);
    }

    private void prepareOldBackendAudioPlayer(final int sessionId, final String videoId, final String audioUrl,
                                              final com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxAudioProxyFallback.BoundedRouteTracker routeTracker) {
        releaseTranslationPlayer();
        mTranslationPlayer = new TranslationAudioPlayer(getContext());

        float speed = getPlayer() != null ? getPlayer().getSpeed() : 1f;
        mTranslationPlayer.prepare(sessionId, audioUrl, speed > 0 ? speed : 1f, new TranslationAudioPlayer.PlaybackCallback() {
            @Override
            public void onPrepared() {
                if (sessionId != mTranslationSessionId || getPlayer() == null || getPlayer().getVideo() == null
                        || !Helpers.equals(videoId, getPlayer().getVideo().videoId)) {
                    Log.w(TAG, "VOT_AUDIO session=%d prepared but session/video changed, ignoring", sessionId);
                    return;
                }

                long targetPositionMs = determineInitialPlaybackPosition();
                Log.i(TAG, "VOT_AUDIO session=" + sessionId + " initial_seek_target target_position=" + targetPositionMs);

                if (targetPositionMs <= 200) {
                    onInitialSyncComplete(sessionId, videoId);
                } else {
                    mTranslationPlayer.seekTo(targetPositionMs);
                }
            }

            @Override
            public void onSeekProcessed() {
                if (sessionId != mTranslationSessionId || getPlayer() == null || getPlayer().getVideo() == null
                        || !Helpers.equals(videoId, getPlayer().getVideo().videoId)) {
                    Log.w(TAG, "VOT_AUDIO session=%d seek processed but session/video changed, ignoring", sessionId);
                    return;
                }

                if (mState != STATE_ACTIVE) {
                    onInitialSyncComplete(sessionId, videoId);
                }
            }

            @Override
            public void onError(Exception error) {
                if (sessionId == mTranslationSessionId) {
                    Utils.post(() -> {
                        if (sessionId != mTranslationSessionId) return;
                        if (routeTracker != null && routeTracker.canAttemptFallback()) {
                            String fallbackUrl = routeTracker.trySwitchToFallback();
                            if (fallbackUrl != null) {
                                Log.w(TAG, "Old backend translation player error (" + error.getMessage() + "), attempting route fallback to: " + fallbackUrl);
                                Utils.removeCallbacks(mPostProcessWatchdogRunnable);
                                Utils.postDelayed(mPostProcessWatchdogRunnable, TRANSLATION_POSTPROCESS_TIMEOUT_MS);
                                prepareOldBackendAudioPlayer(sessionId, videoId, fallbackUrl, routeTracker);
                                return;
                            }
                        }
                        onTranslationPlaybackError(error);
                    });
                }
            }
        });
    }
    private void onInitialSyncComplete(int sessionId, String videoId) {
        if (sessionId != mTranslationSessionId || getPlayer() == null || getPlayer().getVideo() == null
                || !Helpers.equals(videoId, getPlayer().getVideo().videoId) || mTranslationPlayer == null) {
            return;
        }

        Utils.removeCallbacks(mPostProcessWatchdogRunnable);
        mOverlayProgress.onAudioAttachedAndSelected();
        long nowMs = android.os.SystemClock.elapsedRealtime();
        mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.READY, nowMs);
        mStateMachine.onAudioProgressCheck(mTranslationPlayer.getPositionMs(), mTranslationPlayer.getBufferedPositionMs(), nowMs, false);

        if (mUserExplicitlySelectedOriginal) {
            Log.w(TAG, "Ignoring initial sync complete because user explicitly selected original");
            releaseTranslationPlayer();
            return;
        }

        if (mTranslationPlayer.isPlaying()) {
            Log.i(TAG, "VOT_AUDIO session=" + sessionId + " duplicate_play_ignored");
            return;
        }

        float preDuckVol = getPlayer() != null ? getPlayer().getVolume() : 1.0f;
        boolean preDuckMuted = preDuckVol <= 0.001f;

        if (mTranslationPlayer != null) {
            mOldAdaptiveVolumeController.setLevelProcessor(mTranslationPlayer.getAudioLevelProcessor());
        }
        VoxAdaptiveVolumeController.AutoVolumeMode mode = votData().isAutoVolumeEnabled()
                ? (votData().isSmartDuckingEnabled() ? VoxAdaptiveVolumeController.AutoVolumeMode.ADAPTIVE : VoxAdaptiveVolumeController.AutoVolumeMode.FIXED)
                : VoxAdaptiveVolumeController.AutoVolumeMode.OFF;
        mOldAdaptiveVolumeController.setMode(mode);
        mOldAdaptiveVolumeController.setFixedTarget(votData().getOriginalVolumeMultiplier());
        mOldAdaptiveVolumeController.setDuckingStrength01(votData().getSmartDuckingStrength01());
        mOldAdaptiveVolumeController.setSyncVolumeEnabled(votData().isSyncVolumeEnabled());
        mOldAdaptiveVolumeController.start(preDuckVol, preDuckMuted);
        duckMainAudio();

        float volume = votData().getTranslationVolumeMultiplier();
        boolean mainPlaying = getPlayer().isPlaying() || (mPausedByTranslationPreparation && !mUserManuallyPaused);

        mTranslationPlayer.startPlayback(volume);
        Log.i(TAG, "VOT OLD backend: audible playback active, ducking original audio");
        logBackendTelemetrySnapshot("AUDIBLE_ACTIVE_OLD");

        if (!mainPlaying) {
            mTranslationPlayer.pause();
            Log.i(TAG, "VOT_AUDIO session=" + sessionId + " main player paused, waiting for resume");
        }

        setState(STATE_ACTIVE);
        Utils.removeCallbacks(mTrackSwitchTimeoutRunnable);
        if (mTrackSwitchState == TrackSwitchState.STARTING_VOT || mTrackSwitchState == TrackSwitchState.SWITCHING_TO_ORIGINAL) {
            mTrackSwitchState = TrackSwitchState.VOT_ACTIVE;
        }
        if (mPausedByTranslationPreparation) {
            mPausedByTranslationPreparation = false;
            if (!mUserManuallyPaused && getPlayer() != null && !getPlayer().getPlayWhenReady()) {
                getPlayer().setPlayWhenReady(true);
            }
        }

        if (mUserArmed && progressOverlay() != null) {
            progressOverlay().showActivated(getActivity());
        }

        mLastSyncSeekTimestamp = System.currentTimeMillis();
        Utils.removeCallbacks(mSyncRunnable);
        mProgressTimer.clear();
        Utils.postDelayed(mSyncRunnable, INITIAL_SYNC_GRACE_PERIOD_MS);
    }

    private void syncTranslationPositionIfNeeded() {
        if (mTranslationPlayer == null || getPlayer() == null || !mTranslationPlayer.isReady()) {
            return;
        }

        if (getPlayer().isPlaying() && !mTranslationPlayer.isPlaying() && mState == STATE_ACTIVE) {
            long mainPos = getPlayer().getPositionMs();
            mTranslationPlayer.seekTo(mainPos);
            mTranslationPlayer.resume();
            return;
        }

        if (!mTranslationPlayer.isPlaying() || !getPlayer().isPlaying()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now - mLastSyncSeekTimestamp < SYNC_SEEK_COOLDOWN_MS) {
            return;
        }

        long mainPos = getPlayer().getPositionMs();
        long transPos = mTranslationPlayer.getPositionMs();
        mStateMachine.onAudioProgressCheck(transPos, mTranslationPlayer.getBufferedPositionMs(), android.os.SystemClock.elapsedRealtime());
        long delta = Math.abs(mainPos - transPos);

        Log.i(TAG, "VOT_AUDIO session=" + mTranslationSessionId + " sync video_pos=" + mainPos + " trans_pos=" + transPos + " delta=" + delta + " state=" + stateToString(mState));

        if (delta > SYNC_THRESHOLD_MS) {
            Log.i(TAG, "VOT_AUDIO session=" + mTranslationSessionId + " drift correction seek to " + mainPos + " (delta=" + delta + ")");
            mLastSyncSeekTimestamp = now;
            mTranslationPlayer.seekTo(mainPos);
        }
    }

	public void applyCurrentMix() {
		if (mTranslationPlayer != null) {
			mTranslationPlayer.setVolume(votData().getTranslationVolumeMultiplier());
            mTranslationPlayer.configureBooster(votData().isAudioBoosterEnabled(), votData().getAudioBoosterPercent());
        }
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.setVolume(votData().getTranslationVolumeMultiplier());
            mYandexPlaybackAdapter.configureBooster(votData().isAudioBoosterEnabled(), votData().getAudioBoosterPercent());
            mYandexPlaybackAdapter.syncMixLevels();
        }
        if (!mIsNewBackendActive) {
            syncOldAdaptiveVolumeMix();
        }
        if (!votData().isAutoVolumeEnabled()) {
            restoreMainVolume();
        }
    }

    private void syncOldAdaptiveVolumeMix() {
        VoxAdaptiveVolumeController.AutoVolumeMode mode = votData().isAutoVolumeEnabled()
                ? (votData().isSmartDuckingEnabled() ? VoxAdaptiveVolumeController.AutoVolumeMode.ADAPTIVE : VoxAdaptiveVolumeController.AutoVolumeMode.FIXED)
                : VoxAdaptiveVolumeController.AutoVolumeMode.OFF;
        mOldAdaptiveVolumeController.setMode(mode);
        mOldAdaptiveVolumeController.setFixedTarget(votData().getOriginalVolumeMultiplier());
        mOldAdaptiveVolumeController.setDuckingStrength01(votData().getSmartDuckingStrength01());
        mOldAdaptiveVolumeController.setSyncVolumeEnabled(votData().isSyncVolumeEnabled());
        if (mState == STATE_ACTIVE && votData().isAutoVolumeEnabled() && !mOldAdaptiveVolumeController.isActive() && getPlayer() != null) {
            float preDuckVol = getPlayer().getVolume();
            mOldAdaptiveVolumeController.start(preDuckVol, preDuckVol <= 0.001f);
            duckMainAudio();
        } else if ((!votData().isAutoVolumeEnabled() || mState != STATE_ACTIVE) && mOldAdaptiveVolumeController.isActive()) {
            mOldAdaptiveVolumeController.stop();
        }
    }

    private float getUserVolume() {
        if (getPlayerData() != null) {
            float userVol = getPlayerData().getPlayerVolume();
            if (userVol >= 0f) {
                return userVol;
            }
        }
        return mSavedMainVolume >= 0f ? mSavedMainVolume : 1.0f;
    }

    private void duckMainAudio() {
        if (getPlayer() == null || mIsAudioDucked) {
            return;
        }
        if (!votData().isAutoVolumeEnabled()) {
            return;
        }
        float currentVol = getPlayer().getVolume();
        float targetDuckedVol = votData().getOriginalVolumeMultiplier();
        if (Math.abs(currentVol - targetDuckedVol) > 0.02f) {
            mSavedMainVolume = currentVol;
        } else if (mSavedMainVolume < 0f) {
            mSavedMainVolume = getUserVolume();
        }
        mIsAudioDucked = true;
        // Suspend main-player LoudnessEnhancer (+15.56 dB VolumeBooster) while dual-track VOT is active
        // to prevent AudioFlinger summing clipping and AOSP DRC pumping during adaptive duck/release.
        getPlayer().setVolumeBoosterSuppressed(true);
        // Single gain authority: VoxAdaptiveVolumeController owns player.setVolume() when active (ADAPTIVE or FIXED).
        // Do NOT hard-snap player volume here, otherwise tick 1 overwrites baseline with the ducked gain.
        boolean controllerOwnsGain = (mIsNewBackendActive && mYandexPlaybackAdapter != null) || mOldAdaptiveVolumeController.isActive();
        if (!controllerOwnsGain) {
            getPlayer().setVolume(targetDuckedVol);
        }
        Log.i(TAG, "VOT main audio ducked (controllerOwnsGain=" + controllerOwnsGain + ", target=" + targetDuckedVol + ", savedUserVolume=" + mSavedMainVolume + ")");
    }

    private void restoreMainVolume() {
        if (getPlayer() != null) {
            getPlayer().setVolumeBoosterSuppressed(false);
            if (mIsAudioDucked) {
                float targetRestoreVol = mSavedMainVolume >= 0f ? mSavedMainVolume : getUserVolume();
                boolean controllerOwnsGain = (mIsNewBackendActive && mYandexPlaybackAdapter != null) || mOldAdaptiveVolumeController.isActive();
                if (!controllerOwnsGain) {
                    getPlayer().setVolume(targetRestoreVol);
                }
                mIsAudioDucked = false;
                Log.i(TAG, "VOT main audio restored to user volume=" + targetRestoreVol);
            }
        }
    }

    private void cancelTranslationJob() {
        Utils.removeCallbacks(mTranslationWatchdogRunnable);
        Utils.removeCallbacks(mPostProcessWatchdogRunnable);
        Utils.removeCallbacks(mProgressTickRunnable);
        Utils.removeCallbacks(mRetryCountdownRunnable);
        mRetrySecondsRemaining = 0;
        mProgressTimer.clear();
        if (mTranslationDisposable != null && !mTranslationDisposable.isDisposed()) {
            mTranslationDisposable.dispose();
        }
        mTranslationDisposable = null;
    }

    private void releaseTranslationPlayer() {
        Utils.removeCallbacks(mSyncRunnable);
        mOldAdaptiveVolumeController.stop();
        if (mTranslationPlayer != null) {
            mTranslationPlayer.release();
            mTranslationPlayer = null;
        }
    }

    public long determineInitialPlaybackPosition() {
        if (getPlayer() == null) {
            return 0L;
        }
        long currentMainPos = getPlayer().getPositionMs();
        boolean shouldRewind = !mUserSeekedDuringPreparation
                && (mRequestWasAutoTranslate || mRequestStartPositionMs <= MAX_REWIND_START_POSITION_MS);
        long deltaMs = currentMainPos - mRequestStartPositionMs;

        if (shouldRewind && deltaMs > MIN_REWIND_ELAPSED_DELTA_MS) {
            Log.i(TAG, "VOT late translation ready: rewinding main video to request start position ("
                    + mRequestStartPositionMs + "ms, was at " + currentMainPos + "ms, delta=" + deltaMs + "ms)");
            getPlayer().setPositionMs(mRequestStartPositionMs);
            return mRequestStartPositionMs;
        } else {
            Log.i(TAG, "VOT translation ready: starting at current position (" + currentMainPos + "ms)");
            return currentMainPos;
        }
    }

    private void disarm() {
        if (mProgressOverlay != null) {
            mProgressOverlay.dismissImmediately();
        }
        disarmQuiet();
    }

    private void disarmQuiet() {
        Log.d(TAG, "VOT reset reason: disarmQuiet");
        mTranslationSessionId++;
        stopNewYandexBackend();
        mIsNewBackendActive = false;
        mFallbackTriggered = false;
        mNewBackendPlaybackStarted = false;
        mPendingReadyAudioUrl = null;
        mPendingReadyNewState = null;
        mIgnoreNextProgrammaticTrackChange = false;
        mLastActiveAudioFormat = null;
        mTranslationRequestedByUser = false;
        mUserArmed = false;
        mArmed = false;
        mTranslationRetryCount = 0;
        mRetrySecondsRemaining = 0;
        Utils.removeCallbacks(mAutoTranslateRetryRunnable);
        Utils.removeCallbacks(mProgressTickRunnable);
        Utils.removeCallbacks(mPostProcessWatchdogRunnable);
        Utils.removeCallbacks(mRetryCountdownRunnable);
        Utils.removeCallbacks(mResetErrorButtonRunnable);
        Utils.removeCallbacks(mSyncRunnable);
        cancelTranslationJob();
        releaseTranslationPlayer();
        restoreMainVolume();
        setState(STATE_OFF);
        restoreSavedAudioFormat();
        if (mProgressOverlay != null
                && mProgressOverlay.getState() != VotProgressOverlay.STATE_ERROR
                && mProgressOverlay.getState() != VotProgressOverlay.STATE_TIMEOUT) {
            mProgressOverlay.dismissImmediately();
        }
        mRequestStartTimestamp = 0;
        mLastBackendPendingTimestamp = 0;
        mLastRealStageProgressTimestamp = 0;
        mPendingEtaSec = 0;
        mPendingToastShown = false;
        mDelayedWaitingShown = false;
        mPendingVideoUrl = null;
        mRequestStartPositionMs = 0;
        mRequestWasAutoTranslate = false;
        mUserSeekedDuringPreparation = false;
        if (mPausedByTranslationPreparation) {
            mPausedByTranslationPreparation = false;
            if (!mUserManuallyPaused && getPlayer() != null && !getPlayer().getPlayWhenReady()) {
                getPlayer().setPlayWhenReady(true);
            }
        }
    }

    private void disarmWithMessage(int msgResId) {
        disarm();
        MessageHelpers.showMessage(getContext(), msgResId);
    }

    private void showBriefErrorButtonState() {
        Utils.removeCallbacks(mResetErrorButtonRunnable);
        updateVoiceButton(BTN_ERROR);
        updateVoiceButtonProgress(-1, BTN_STAGE_ERROR);
        Utils.postDelayed(mResetErrorButtonRunnable, 3000L);
    }

    private void onTranslationPlaybackError(Exception e) {
        Log.e(TAG, "Translation playback error");
        if (mState == STATE_OFF) {
            return;
        }
        mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.FAILED, System.currentTimeMillis());
        boolean wasUserArmed = mUserArmed;
        boolean overlayHandled = false;
        if (wasUserArmed && progressOverlay() != null) {
            progressOverlay().showError(getActivity(), getContext() != null ? getContext().getString(R.string.vot_error_playback) : null);
            overlayHandled = true;
        }
        disarmQuiet();
        if (wasUserArmed) {
            showBriefErrorButtonState();
            if (!overlayHandled) {
                MessageHelpers.showMessage(getContext(), R.string.vot_error_playback);
            }
        }
    }

    private void onTranslationTimeout() {
        Log.w(TAG, "VOT translation timeout (video=%s)", mCurrentVideoId);
        Utils.removeCallbacks(mProgressTickRunnable);
        mStateMachine.transitionTo(com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.TIMEOUT, System.currentTimeMillis());
        boolean overlayHandled = false;
        if (mUserArmed && progressOverlay() != null) {
            progressOverlay().showTimeout(getActivity());
            overlayHandled = true;
        }
        boolean wasUserArmed = mUserArmed;
        disarmQuiet();
        if (wasUserArmed) {
            showBriefErrorButtonState();
            if (!overlayHandled) {
                MessageHelpers.showMessage(getContext(), R.string.vot_error_timeout);
            }
        }
    }

    /**
     * Обрабатывает ошибку перевода по типизированной категории.
     *
     * Правила:
     * - AUTH_REJECTED: токен уже помечен как REJECTED в VotData (в VotClient или onVotError).
     *   Lively выключается. Если активен mUserArmed, показывается сообщение об ошибке авторизации.
     *   Токен НЕ удаляется — пользователь может исправить его или авторизоваться снова.
     * - PROTOCOL_SESSION_REQUIRED: показывается общая ошибка сети (сессия восстанавливается
     *   автоматически в следующем цикле — этот путь достигается только если все ретраи исчерпаны).
     * - TIMEOUT: показывается строка vot_error_timeout.
     * - RATE_LIMITED / SERVER_UNAVAILABLE / NETWORK_ERROR: показывается vot_error_network.
     * - Остальные: vot_error_generic.
     */
    private void handleTranslationError(VotErrorCategory category) {
        handleTranslationError(category, false);
    }

    private void handleTranslationError(VotErrorCategory category, boolean overlayHandled) {
        Log.e(TAG, "Translation error category: %s, overlayHandled=%b", category, overlayHandled);
        Utils.removeCallbacks(mProgressTickRunnable);
        mStateMachine.transitionTo(
                category == VotErrorCategory.TIMEOUT
                        ? com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.TIMEOUT
                        : com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.State.FAILED,
                System.currentTimeMillis()
        );
        boolean wasUserArmed = mUserArmed;

        if (category == VotErrorCategory.AUTH_REJECTED) {
            Log.w(TAG, "Yandex OAuth rejected — Lively Voice disabled, token preserved for user review");
            // Токен помечен как REJECTED уже в VotClient или onVotError.
            // Выключаем Lively (он и так выключится через markOAuthRejected),
            // но НЕ удаляем токен из SharedPreferences.
            votData().setLivelyVoiceEnabled(false);
            votClient().resetSession();
            disarmQuiet();
            if (wasUserArmed) {
                showBriefErrorButtonState();
                if (!overlayHandled) {
                    MessageHelpers.showMessage(getContext(), category.getMessageResId());
                }
            }
            return;
        }

        disarmQuiet();
        if (wasUserArmed) {
            showBriefErrorButtonState();
            if (!overlayHandled) {
                MessageHelpers.showMessage(getContext(), category.getMessageResId());
            }
        }
    }
    private void setState(int state) {
        if (mState != state) {
            Log.d(TAG, "State transition: " + stateToString(mState) + " -> " + stateToString(state));
        }
        mState = state;
        if (state == STATE_PENDING) {
            mWatchdogSessionId = mTranslationSessionId;
            Utils.removeCallbacks(mTranslationWatchdogRunnable);
            Utils.postDelayed(mTranslationWatchdogRunnable, TRANSLATION_WATCHDOG_TIMEOUT_MS);
        } else {
            Utils.removeCallbacks(mTranslationWatchdogRunnable);
        }
        int btnIndex;
        switch (state) {
            case STATE_PENDING:
            case STATE_READY:
                btnIndex = BTN_PENDING;
                break;
            case STATE_ACTIVE:
                btnIndex = BTN_ON;
                break;
            default:
                btnIndex = BTN_OFF;
                break;
        }
        updateVoiceButton(btnIndex);
        if (state == STATE_ACTIVE) {
            updateVoiceButtonProgress(100, BTN_STAGE_ACTIVE);
        } else if (state == STATE_OFF) {
            updateVoiceButtonProgress(-1, BTN_STAGE_IDLE);
        }
    }

    private static String stateToString(int state) {
        switch (state) {
            case STATE_OFF:
                return "OFF";
            case STATE_PENDING:
                return "PENDING";
            case STATE_READY:
                return "READY";
            case STATE_ACTIVE:
                return "ACTIVE";
            default:
                return "UNKNOWN";
        }
    }

    private void updateVoiceButton(int index) {
        if (getPlayer() == null) {
            return;
        }
        getPlayer().setButtonState(ACTION_VOICE_TRANSLATE, index);
    }

    private void updateVoiceButtonProgress(int progressPercent, int stage) {
        // Contract: HUD button must not render secondary progress or ETA labels.
        // The right-side VotProgressOverlay is the single source of truth for VOT progress.
    }

    public int getTranslationRetryCount() {
        return mTranslationRetryCount;
    }

    public int getRetrySecondsRemaining() {
        return mRetrySecondsRemaining;
    }

    public VotProgressOverlay getProgressOverlay() {
        return progressOverlay();
    }

    /**
     * Debug-only offline VOT speech-sync seam for QA testing with pre-recorded WAVs.
     * Drives the real VoiceTranslateController -> YandexVotPlaybackAdapter -> TranslationAudioPlayer pipeline.
     */
    public boolean startDebugOfflineVotSpeechSync(String fileUri) {
        if (!com.liskovsoft.smartyoutubetv2.common.BuildConfig.DEBUG) {
            return false;
        }
        if (fileUri == null || !fileUri.startsWith("file://")) {
            return false;
        }
        if (getPlayer() == null || getPlayer().getVideo() == null) {
            return false;
        }
        String videoId = getPlayer().getVideo().videoId;
        String videoUrl = "https://www.youtube.com/watch?v=" + (videoId != null ? videoId : "qa_offline_vot");
        ensureNewBackendComponents();
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.stop();
        }
        mIsNewBackendActive = true;
        mNewBackendPlaybackStarted = false;
        mUserExplicitlySelectedOriginal = false;
        mTranslationRequestedByUser = true;
        mRequestStartPositionMs = getPlayer().getPositionMs();
        mRequestWasAutoTranslate = false;
        mUserSeekedDuringPreparation = false;
        mState = STATE_PENDING;
        long highestGen = Math.max(mNewBackendGenerationId, mYandexPlaybackAdapter != null ? mYandexPlaybackAdapter.getCurrentGeneration() : 0);
        long gen = highestGen + 1;
        mNewBackendGenerationId = gen;
        YandexVotState readyState = YandexVotState.ready(
                gen, videoId, videoUrl, null, fileUri, false, YandexVotState.VoiceType.UNKNOWN
        );
        if (mYandexPlaybackAdapter != null) {
            mYandexPlaybackAdapter.onStateChanged(readyState);
            return true;
        }
        return false;
    }

    public boolean stopDebugOfflineVotSpeechSync() {
        if (!com.liskovsoft.smartyoutubetv2.common.BuildConfig.DEBUG) {
            return false;
        }
        mUserExplicitlySelectedOriginal = true;
        disarm();
        return true;
    }

    public String getDebugVotSyncSnapshot() {
        if (!com.liskovsoft.smartyoutubetv2.common.BuildConfig.DEBUG) {
            return "debug_disabled";
        }
        long dubPosMs = mYandexPlaybackAdapter != null ? mYandexPlaybackAdapter.getPositionMs() : -1L;
        boolean dubPlaying = mYandexPlaybackAdapter != null && mYandexPlaybackAdapter.isPlaying();
        boolean dubPrepared = mYandexPlaybackAdapter != null && mYandexPlaybackAdapter.isPrepared();
        boolean dubDucked = mYandexPlaybackAdapter != null && mYandexPlaybackAdapter.isAudioDucked();
        long adapterGen = mYandexPlaybackAdapter != null ? mYandexPlaybackAdapter.getCurrentGeneration() : 0L;
        return "votState=" + stateToString(mState)
                + " newBackendActive=" + mIsNewBackendActive
                + " dubPosMs=" + dubPosMs
                + " dubPlaying=" + dubPlaying
                + " dubPrepared=" + dubPrepared
                + " dubDucked=" + dubDucked
                + " adapterGen=" + adapterGen;
    }
}
