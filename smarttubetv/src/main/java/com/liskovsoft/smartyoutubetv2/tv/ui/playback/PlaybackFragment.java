package com.liskovsoft.smartyoutubetv2.tv.ui.playback;

import android.media.session.PlaybackState;
import android.os.Build.VERSION;
import android.os.Bundle;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.leanback.app.RowsSupportFragment;
import androidx.leanback.media.PlayerAdapter;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.ClassPresenterSelector;
import androidx.leanback.widget.HeaderItem;
import androidx.leanback.widget.ListRow;
import androidx.leanback.widget.ListRowPresenter;
import androidx.leanback.widget.ObjectAdapter;
import androidx.leanback.widget.OnItemViewSelectedListener;
import androidx.leanback.widget.Presenter;
import androidx.leanback.widget.Row;
import androidx.leanback.widget.RowPresenter;
import androidx.leanback.widget.RowPresenter.ViewHolder;
import androidx.leanback.widget.VerticalGridView;

import com.github.vkay94.dtpv.DoubleTapPlayerAdapter;
import com.github.vkay94.dtpv.DoubleTapPlayerView;
import com.github.vkay94.dtpv.youtube.YouTubeOverlay;
import com.github.vkay94.dtpv.youtube.YouTubeOverlay.PerformListener;
import com.google.android.exoplayer2.ControlDispatcher;
import com.google.android.exoplayer2.DefaultControlDispatcher;
import com.google.android.exoplayer2.DefaultRenderersFactory;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.ext.leanback.LeanbackPlayerAdapter;
import com.google.android.exoplayer2.ext.mediasession.MediaSessionConnector;
import com.google.android.exoplayer2.trackselection.AdaptiveTrackSelection;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.google.android.exoplayer2.util.Util;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerUI;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.ChatReceiver;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.SeekBarSegment;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.other.DebugInfoManager;
import android.view.SurfaceView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.other.ExoPlayerInitializer;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineLifecycleCoordinator;
import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.other.SubtitleManager;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.renderer.CustomOverridesRenderersFactory;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.selector.RestoreTrackSelector;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.common.prefs.TopRightTimeMode;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.adapter.VideoGroupObjectAdapter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.CustomListRowPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.ShortsCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.VideoCardPresenter;
import com.liskovsoft.smartyoutubetv2.tv.presenter.base.OnItemLongPressedListener;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.video.GridFragmentHelper;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.LeanbackActivity;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.UriBackgroundManager;
import com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.misc.ProgressBarManager;
import com.liskovsoft.smartyoutubetv2.tv.ui.mod.leanback.playerglue.tweaks.PlaybackTransportRowPresenter;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.mod.SeekModePlaybackFragment;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.mod.surface.SurfacePlaybackFragmentGlueHost;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.other.BackboneQueueNavigator;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.other.VideoPlayerGlue;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.other.VideoPlayerGlue.OnActionClickedListener;
import com.liskovsoft.smartyoutubetv2.tv.ui.playback.previewtimebar.StoryboardSeekDataProvider;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.chat.LiveChatView;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.time.DateTimeView;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.time.EndingTimeView;
import com.liskovsoft.googlecommon.common.helpers.YouTubeHelper;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Plays selected video, loads playlist and related videos, and delegates playback to
 * {@link VideoPlayerGlue}.
 */
public class PlaybackFragment extends SeekModePlaybackFragment implements PlaybackView {
    private static final String TAG = PlaybackFragment.class.getSimpleName();
    private static final String SELECTED_VIDEO_ID = "SelectedVideoId";
    private static final int UPDATE_DELAY_MS = 100;
    private static final int SUGGESTIONS_START_INDEX = 1;
    private VideoPlayerGlue mPlayerGlue;
    private SimpleExoPlayer mPlayer;
    private PlaybackPresenter mPlaybackPresenter;
    private ArrayObjectAdapter mRowsAdapter;
    private ListRowPresenter mRowPresenter;
    private VideoCardPresenter mCardPresenter;
    private ShortsCardPresenter mShortsPresenter;
    private Map<Integer, VideoGroupObjectAdapter> mVideoGroupAdapters;
    private ExoPlayerController mExoPlayerController;
    private VoxAppMedia3SessionBridge mMedia3SessionBridge;
    private MediaItemFormatInfo mLastSabrFormatInfo;
    private boolean mLegacyReleasedForMedia3 = false;
    private ExoPlayerInitializer mPlayerInitializer;
    private SubtitleManager mSubtitleManager;
    private DebugInfoManager mDebugInfoManager;
    private UriBackgroundManager mBackgroundManager;
    private RowsSupportFragment mRowsSupportFragment;
    private boolean mIsUIAnimationsEnabled = false;
    private String mMediaSessionReleaseReason = "PLAYER_RELEASE";

    public void setMediaSessionReleaseReason(String reason) {
        mMediaSessionReleaseReason = reason;
    }

    @androidx.annotation.VisibleForTesting
    public VoxAppMedia3SessionBridge getMedia3SessionBridgeForTesting() {
        return mMedia3SessionBridge;
    }

    @androidx.annotation.VisibleForTesting
    public com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRendererMetricsSnapshot getRendererMetricsSnapshotForTesting() {
        if (!com.liskovsoft.smartyoutubetv2.common.BuildConfig.DEBUG) {
            return com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRendererMetricsSnapshot.NOT_MEASURED;
        }
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            return mMedia3SessionBridge.getRendererMetricsSnapshotForTesting();
        }
        if (mExoPlayerController != null) {
            return mExoPlayerController.getRendererMetricsSnapshotForTesting();
        }
        return com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRendererMetricsSnapshot.NOT_MEASURED;
    }
    private boolean mIsEngineBlocked;
    private MediaSessionCompat mMediaSession;
    private MediaSessionConnector mMediaSessionConnector;
    private DoubleTapPlayerAdapter mDoubleTapPlayerAdapter;
    private YouTubeOverlay mYouTubeOverlay;
    private Boolean mIsControlsShownPreviously;
    private Video mPendingFocus;
    private String mSelectedVideoId;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(null); // trying to fix bug with presets

        if (getContext() == null) {
            throw new IllegalStateException("Can't create PlaybackFragment: the context is null");
        }

        mSelectedVideoId = savedInstanceState != null ? savedInstanceState.getString(SELECTED_VIDEO_ID, null) : null;
        mVideoGroupAdapters = new HashMap<>();
        mBackgroundManager = getLeanbackActivity().getBackgroundManager();
        mBackgroundManager.setBackgroundColor(ContextCompat.getColor(getContext(), R.color.player_background));
        mPlayerInitializer = new ExoPlayerInitializer(getContext());

        mPlaybackPresenter = PlaybackPresenter.instance(getContext());
        mPlaybackPresenter.setView(this);
        mExoPlayerController = new ExoPlayerController(getContext(), mPlaybackPresenter);
        if (BuildConfig.DEBUG) {
            mMedia3SessionBridge = new VoxAppMedia3SessionBridge(
                getContext(),
                BuildConfig.DEBUG,
                mExoPlayerController
            );
        }

        // Fix open previous video
        if (mPlaybackPresenter.getVideo() != null) {
            mSelectedVideoId = null;
        }

        initPresenters();
        setupEventListeners();
    }

    @Override
    public void onActivityCreated(@Nullable Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);

        mPlaybackPresenter.onViewInitialized();

        if (mSelectedVideoId != null) {
            mPlaybackPresenter.openVideo(mSelectedVideoId);
        }
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View root = super.onCreateView(inflater, container, savedInstanceState);

        // We should use internal progress manager because it's used in many places like Exo engine etc.
        // ProgressBar.setRootView already called at this moment.
        ProgressBarManager.setup(getProgressBarManager(), (ViewGroup) root);

        return root;
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);

        // Store position in case activity is crashed
        outState.putString(SELECTED_VIDEO_ID, getVideo() != null ? getVideo().videoId : null);
    }

    /**
     * Update background depending what's shown: controls or suggestions
     */
    private void updatePlayerBackground() {
        if (isOverlayShown()) {
            setBackgroundResource(isSuggestionsShown() ? R.drawable.player_background_suggestions : R.drawable.player_background_controls);
        }
    }

    // NOTE: depending of SDK version Start/Stop may be called with delay (SDK_INT > 23) or not called at all (PIP/Dialogs)!

    /**
     * Not called when using PIP or Dialogs on API >= 24
     */
    @Override
    public void onStart() {
        super.onStart();

        // Fix controls pop-up on Activity start/resume.
        // Should be called on earlier stage.
        hideControlsOverlay(true);

        if (Util.SDK_INT > 23) {
            initializePlayer();
        }
    }

    /**
     * Not called when using PIP or Dialogs on API >= 24
     */
    @Override
    public void onStop() {
        super.onStop();

        if (Util.SDK_INT > 23) {
            maybeReleasePlayer();
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        if ((Util.SDK_INT <= 23 || mPlayer == null)) {
            initializePlayer();
        }

        mIsControlsShownPreviously = false;
        ensureFocus();

        // NOTE: don't move this into another place! Multiple components rely on it.
        mPlaybackPresenter.onViewResumed();

        showHideWidgets(true); // PIP mode fix
        blockEngine(false); // reset bg mode
        //ExoPlayerInitializer.enableAudioFocus(mPlayer, true); // Restore focus after PIP
    }

    @Override
    public void onPause() {
        super.onPause();

        // NOTE: don't move this into another place! Multiple components rely on it.
        mPlaybackPresenter.onViewPaused();

        if (Util.SDK_INT <= 23) {
            maybeReleasePlayer();
        }

        showHideWidgets(false); // PIP mode fix
        //ExoPlayerInitializer.enableAudioFocus(mPlayer, false); // Disable focus in PIP
    }

    public void ensureFocus() {
        View root = getView();
        if (root != null && getActivity() != null) {
            VerticalGridView gridView = getVerticalGridView();
            if (gridView != null) {
                if (!gridView.hasFocus()) {
                    gridView.setFocusable(true);
                    gridView.requestFocus();
                    com.liskovsoft.smartyoutubetv2.common.vox.ui.VoxUiStateTracer.onFocusRestored("VerticalGridView", "PlaybackFragment", "GRID_NOT_FOCUSED");
                }
            } else {
                View currentFocus = getActivity().getCurrentFocus();
                if (currentFocus == null || !root.hasFocus()) {
                    root.requestFocus();
                    com.liskovsoft.smartyoutubetv2.common.vox.ui.VoxUiStateTracer.onFocusRestored("PlaybackRootView", "PlaybackFragment", "ROOT_NOT_FOCUSED");
                }
            }
        }
    }

    public boolean handleFallbackKeyEvent(KeyEvent event) {
        if (event == null || event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }
        int keyCode = event.getKeyCode();
        if (mPlaybackPresenter != null) {
            return mPlaybackPresenter.onKeyDown(keyCode);
        }
        return false;
    }

    public void onDispatchKeyEvent(KeyEvent event) {
        View root = getView();
        if (root != null && getActivity() != null) {
            View currentFocus = getActivity().getCurrentFocus();
            if (currentFocus == null || !root.hasFocus()) {
                ensureFocus();
            }
        }
    }

    public void onDispatchTouchEvent(MotionEvent event) {
        if (mDoubleTapPlayerAdapter != null && !isOverlayShown()) {
            boolean handled = mDoubleTapPlayerAdapter.onTouchEvent(event);

            if (handled)
                return;
        }

        applyTickle(event);
    }

    public void onDispatchGenericMotionEvent(MotionEvent event) {
        applyTickle(event);
    }

    private void applyTickle(MotionEvent event) {
        if (getView() != null && !isOverlayShown()) {
            getView().requestFocus(); // fix mouse DPAD emulation on API 28+
        }

        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            tickle(); // show Player UI
        }

        mPlaybackPresenter.onKeyDown(-1); // reset ui timer
    }

    public void onFinish() {
        if (Util.SDK_INT > 23) {
            maybeReleasePlayer();
        }

        try {
            mPlaybackPresenter.onFinish();
        } catch (Exception e) {
            Log.e(TAG, "onFinish: error on presenter onFinish: " + e.getMessage());
        }
    }

    public void onPIPChanged(boolean isInPIP) {
        if (!isInPIP) {
            // Fix partially disappeared buttons after exit from PIP???
            notifyPlaybackRowChanged();
        }
    }

    @Override
    protected void onSeekPositionChanged(long positionMs) {
        mPlaybackPresenter.onSeekPositionChanged(positionMs);
    }

    public void skipToNext() {
        if (mPlayerGlue != null) {
            mPlayerGlue.next();
        }
    }

    public void skipToPrevious() {
        if (mPlayerGlue != null) {
            mPlayerGlue.previous();
        }
    }

    public void rewind() {
        if (mPlayerGlue != null) {
            mPlayerGlue.rewind();
        }
    }

    public void fastForward() {
        if (mPlayerGlue != null) {
            mPlayerGlue.fastForward();
        }
    }

    private int getPlayerRowIndex() {
        int selectedPosition = 0;

        if (mRowsSupportFragment != null && mRowsSupportFragment.getVerticalGridView() != null) {
            selectedPosition = mRowsSupportFragment.getVerticalGridView().getSelectedPosition();
        }

        return selectedPosition;
    }

    private void setPlayerRowIndex(int index) {
        if (mRowsSupportFragment != null && mRowsSupportFragment.getVerticalGridView() != null) {
            mRowsSupportFragment.getVerticalGridView().setSelectedPosition(index);
        }
    }

    @Override
    public void restartEngine() {
        if (isDetached() || getContext() == null) {
            Log.e(TAG, "Can't restart engine. Seems that player activity is being destroyed.");
            return;
        }

        releasePlayer();
        // Improve memory usage??? Player may hangs on a second after close
        //Runtime.getRuntime().gc();
        initializePlayer();
    }

    @Override
    public void reloadPlayback() {
        if (mPlayer != null) {
            mPlaybackPresenter.onEngineReleased();
            mPlaybackPresenter.onEngineInitialized();
        }
    }

    /**
     * Internal method. Intended for enclosed Activity.
     */
    public void maybeReleasePlayer() {
        if (isEngineBlocked()) {
            Log.d(TAG, "releasePlayer: Playback activity is blocked. Exiting...");
            return;
        }

        releasePlayer();
    }

    private void releasePlayer() {
        boolean media3Released = true;
        if (mMedia3SessionBridge != null) {
            mMedia3SessionBridge.retireSession();
            media3Released = mMedia3SessionBridge.isReleaseConfirmed();
        }
        mLastSabrFormatInfo = null;
        if (mPlayer != null) {
            Log.d(TAG, "releasePlayer: Start releasing player engine...");
            mPlaybackPresenter.onEngineReleased();
            destroyPlayerObjects();
        }
        if (media3Released) {
            mLegacyReleasedForMedia3 = false;
        }
    }

    private void initializePlayer() {
        if (mMedia3SessionBridge != null && !mMedia3SessionBridge.isReleaseConfirmed() && mMedia3SessionBridge.isMedia3Active()) {
            Log.e(TAG, "initializePlayer blocked: prior Media3 release not confirmed");
            return;
        }
        if (BuildConfig.DEBUG && mMedia3SessionBridge == null && mExoPlayerController != null && getContext() != null) {
            mMedia3SessionBridge = new VoxAppMedia3SessionBridge(
                getContext(),
                BuildConfig.DEBUG,
                mExoPlayerController
            );
        }
        if (mPlayer != null) {
            Log.d(TAG, "Skip player initialization.");
            return;
        }

        createPlayerObjects();

        mPlaybackPresenter.setView(this); // replaced by the embed player?
        mPlaybackPresenter.onEngineInitialized();
    }

    private void destroyPlayerObjects() {
        setAdapter(null); // PlayerGlue->LeanbackPlayerAdapter->Context memory leak fix
        if (mRowsAdapter != null) {
            mRowsAdapter.clear();
            mRowsAdapter = null;
        }
        // pollution exo SegmentBase.SegmentTimelineElement 3 million allocation and grown after the player reinstantiation
        setPlaybackRow(null);
        setOnPlaybackItemViewClickedListener(null);
        setHostCallback(null);
        setPlaybackSeekUiClient(null);
        setPlaybackRowPresenter(null);
        setOnKeyInterceptListener(null);
        if (mRowsSupportFragment != null) {
            mRowsSupportFragment.setAdapter(null);
        }
        if (mMediaSessionConnector != null) {
            mMediaSessionConnector.setPlayer(null);
            mMediaSessionConnector.setControlDispatcher(null);
            mMediaSessionConnector.setMediaMetadataProvider(null);
            mMediaSessionConnector.setQueueNavigator(null);
            mMediaSessionConnector = null;
        }
        if (mMediaSession != null) {
            mMediaSession.setActive(false);
            mMediaSession.release();
            mMediaSession = null;
            Map<String, String> ctx = new HashMap<>();
            ctx.put("reason", mMediaSessionReleaseReason != null ? mMediaSessionReleaseReason : "PLAYER_RELEASE");
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.info(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.BACKGROUND,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.BACKGROUND_MEDIASESSION_RELEASED,
                    "MediaSession освобождена",
                    ctx
            );
            mMediaSessionReleaseReason = "PLAYER_RELEASE";
        }
        if (mPlayerGlue != null) {
            if (mPlayerGlue.getPlaybackRowPresenter() instanceof PlaybackTransportRowPresenter) {
                PlaybackTransportRowPresenter rowPresenter = (PlaybackTransportRowPresenter) mPlayerGlue.getPlaybackRowPresenter();
                rowPresenter.setOnActionLongClickedListener(null);
                rowPresenter.setOnActionClickedListener(null);
            }
            if (mPlayerGlue.getPlayerAdapter() != null) {
                mPlayerGlue.getPlayerAdapter().onDetachedFromHost();
            }
            mPlayerGlue.setHost(null);
            mPlayerGlue = null;
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.info(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.UI,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.HUD_CONTROLS_DETACHED,
                    "VideoPlayerGlue отвязан от хоста и освобождён"
            );
        }
        mIsControlsShownPreviously = null;
        if (mDebugInfoManager != null) {
            mDebugInfoManager.show(false);
            mDebugInfoManager = null;
        }
        mPlayerInitializer.release();
        // Fix access calls when player isn't initialized
        mExoPlayerController.release();
        mPlayer = null;
        mSubtitleManager = null;
        if (mYouTubeOverlay != null) {
            mYouTubeOverlay
                    .player(null)
                    .playerView(null)
                    .performListener(null);
        }
        mDoubleTapPlayerAdapter = null;
    }

    private void createPlayerObjects() {
        // NOTE: position matters!

        createPlayer();

        createPlayerGlue();

        //createSubtitleManager();

        //createDebugManager();

        createMediaSession();

        initializePlayerRows();

        initializeGlobalClock();

        initializeGlobalEndingTime();

        initializePixelRatio();

        initializeDoubleTapHandler();
    }

    private void createPlayer() {
        // Use default or pass your bandwidthMeter here: bandwidthMeter = new DefaultBandwidthMeter.Builder(getContext()).build()
        DefaultTrackSelector trackSelector = new RestoreTrackSelector(new AdaptiveTrackSelection.Factory());
        mExoPlayerController.setTrackSelector(trackSelector);

        DefaultRenderersFactory renderersFactory = new CustomOverridesRenderersFactory(getContext());
        mPlayer = mPlayerInitializer.createPlayer(getContext(), renderersFactory, trackSelector);

        mExoPlayerController.setPlayer(mPlayer);
    }

    private void createPlayerGlue() {
        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.info(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.UI,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.HUD_CONTROLS_ATTACH_STARTED,
                "Инициализация и привязка VideoPlayerGlue"
        );
        final LeanbackPlayerAdapter legacyAdapter = new LeanbackPlayerAdapter(getContext(), mPlayer, UPDATE_DELAY_MS); // NOTE: possible context memory leak
        mMedia3PlayerAdapter = new HybridMedia3PlayerAdapter(legacyAdapter, UPDATE_DELAY_MS);
        PlayerAdapter playerAdapter = mMedia3PlayerAdapter;
        attachMedia3UiSyncListener();

        OnActionClickedListener playerActionListener = new PlayerActionListener();
        mPlayerGlue = new VideoPlayerGlue(getContext(), playerAdapter, playerActionListener) {
            @Override
            protected void onUpdateProgress() {
                super.onUpdateProgress();
                updateTopRightRemainingTime();
            }
        }; // NOTE: possible context memory leak
        mPlayerGlue.setHost(new SurfacePlaybackFragmentGlueHost(this));
        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.info(
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.UI,
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.HUD_CONTROLS_ATTACHED,
                "VideoPlayerGlue успешно привязан к хосту"
        );
        mPlayerGlue.setSeekEnabled(true);
        // Static sabr timeline doesn't know the live stream state. Ask the controller when needed (like dash does)
        mPlayerGlue.setLiveStateProvider(mExoPlayerController);
        mPlayerGlue.setControlsOverlayAutoHideEnabled(false); // don't show controls on some player events like play/pause/end
        StoryboardSeekDataProvider.setSeekProvider(mPlayerGlue);
        hideControlsOverlay(true); // fix player ui not synced correctly

        mIsUIAnimationsEnabled = getPlayerTweaksData().isUIAnimationsEnabled();

        mExoPlayerController.setPlayerView(mPlayerGlue);

        Video currentVideo = mExoPlayerController.getVideo();
        if (currentVideo != null) {
            mPlayerGlue.setTitle(currentVideo.getTitleFull() != null ? currentVideo.getTitleFull() : "...");
            mPlayerGlue.setSubtitle(currentVideo.getSecondTitleFull() != null ? createSubtitle(currentVideo) : "...");
            mPlayerGlue.setVideo(currentVideo);
        }
    }

    private void createSubtitleManager() {
        if (getView() == null || mPlayer == null) {
            return;
        }

        if (mSubtitleManager == null) {
            mSubtitleManager = new SubtitleManager(getView().findViewById(R.id.leanback_subtitles));

            // subs renderer
            if (mPlayer.getTextComponent() != null) {
                mPlayer.getTextComponent().addTextOutput(mSubtitleManager);
            }
        }
    }

    private void createDebugManager() {
        if (getView() == null) {
            return;
        }

        if (mDebugInfoManager == null) {
            mDebugInfoManager = new DebugInfoManager(getView().findViewById(R.id.debug_view_group), mPlayer, mPlayerInitializer);
        }
    }

    private void initializeGlobalClock() {
        if (getView() == null) {
            return;
        }

        DateTimeView clock = getView().findViewById(R.id.global_time);
        clock.showDate(false);
        clock.setVisibility(getPlayerData().getTopRightTimeMode().showClock ? View.VISIBLE : View.GONE);
    }

    private void initializeGlobalEndingTime() {
        if (getView() == null) {
            return;
        }

        EndingTimeView endingTime = getView().findViewById(R.id.global_ending_time);
        endingTime.setVisibility(getPlayerData().getTopRightTimeMode().showSecondTime ? View.VISIBLE : View.GONE);
        endingTime.update();
    }

    private void updateTopRightRemainingTime() {
        if (getView() != null && getPlayerData().getTopRightTimeMode().showRemaining) {
            EndingTimeView time = getView().findViewById(R.id.global_ending_time);
            time.update();
        }
    }

    private void initializePixelRatio() {
        setPixelRatio(getPlayerTweaksData().getPixelRatio());
    }

    private void initializeDoubleTapHandler() {
        if (getContext() == null || getView() == null || !Helpers.isTouchSupported(getContext())) {
            return;
        }

        if (mYouTubeOverlay == null) {
            ViewStub youTubeOverlayStub = getView().findViewById(R.id.youtube_overlay_stub);
            if (youTubeOverlayStub != null) {
                mYouTubeOverlay = (YouTubeOverlay) youTubeOverlayStub.inflate();
            } else {
                mYouTubeOverlay = getView().findViewById(R.id.youtube_overlay);
            }
        }

        mDoubleTapPlayerAdapter = new DoubleTapPlayerAdapter(getView());
        mDoubleTapPlayerAdapter.onSingleTap(this::applyTickle);
        mDoubleTapPlayerAdapter.controller(mYouTubeOverlay);
        mYouTubeOverlay
                .player(mPlayer)
                .playerView(mDoubleTapPlayerAdapter)
                .seekSeconds(getPlayerData().getSeekIncrementMs() / 1_000)
                .performListener(new PerformListener() {
            @Override
            public void onAnimationStart() {
                mYouTubeOverlay.setVisibility(View.VISIBLE);
            }

            @Override
            public void onAnimationEnd() {
                mYouTubeOverlay.setVisibility(View.GONE);
            }

            @Override
            public Boolean shouldForward(@NonNull Player player, @NonNull DoubleTapPlayerView playerView, float posX) {
                if (player.getPlaybackState() == PlaybackState.STATE_ERROR ||
                        player.getPlaybackState() == PlaybackState.STATE_NONE ||
                        player.getPlaybackState() == PlaybackState.STATE_STOPPED) {

                    playerView.cancelInDoubleTapMode();
                    return false;
                }

                if (player.getCurrentPosition() > 500 && posX < playerView.getPlayerWidth() * 0.35)
                    return false;

                if (player.getCurrentPosition() < player.getDuration() && posX > playerView.getPlayerWidth() * 0.65)
                    return true;

                return false;
            }
        });
    }

    private void createMediaSession() {
        if (VERSION.SDK_INT <= 19 || getContext() == null) {
            // Fix Android 4.4 bug: java.lang.IllegalArgumentException: MediaButtonReceiver component may not be null
            return;
        }

        // NOTE: No way to disable only a notifications. We need to disable the media session instead.
        boolean disableNotifications = getPlayerTweaksData().isPlaybackNotificationsDisabled();
        mMediaSession = new MediaSessionCompat(getContext().getApplicationContext(), getContext().getPackageName()); // NOTE: mem leak fix (SegmentTimelineElement)
        mMediaSession.setActive(!disableNotifications);
        if (!disableNotifications) {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.info(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.BACKGROUND,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.BACKGROUND_MEDIASESSION_ACTIVE,
                    "MediaSession активирована"
            );
        }
        mMediaSessionConnector = new MediaSessionConnector(mMediaSession);

        try {
            mMediaSessionConnector.setPlayer(mPlayer);
        } catch (NoSuchMethodError e) {
            // Android 9, Sony
            // No virtual method setState(IJFJ)Landroid/media/session/PlaybackState$Builder;
            // in class Landroid/media/session/PlaybackState$Builder;
            return;
        }

        // NOTE: Don't set to null. This won't disable a notifications but makes them empty.
        mMediaSessionConnector.setMediaMetadataProvider(player -> {
            if (getVideo() == null) {
                return null;
            }

            MediaMetadataCompat.Builder metadataBuilder = new MediaMetadataCompat.Builder();

            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, getVideo().videoId);
            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_TITLE, getVideo().getTitleFull());
            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, getVideo().getTitleFull());
            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_ARTIST, getVideo().getAuthor());
            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, Helpers.toString(getVideo().getSecondTitleFull()));
            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, getVideo().getCardImageUrl());
            metadataBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, getDurationMs());

            return metadataBuilder.build();
        });

        mMediaSessionConnector.setQueueNavigator(new BackboneQueueNavigator() {
            @Override
            public long getSupportedQueueNavigatorActions(Player player) {
                return PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS | PlaybackStateCompat.ACTION_SKIP_TO_NEXT;
            }

            @Override
            public void onSkipToPrevious(Player player, ControlDispatcher controlDispatcher) {
                mPlaybackPresenter.onPreviousClicked();
            }

            @Override
            public void onSkipToNext(Player player, ControlDispatcher controlDispatcher) {
                mPlaybackPresenter.onNextClicked();
            }
        });

        // Fix exoplayer pause when switching AFR. The code seems buggy.
        mMediaSessionConnector.setControlDispatcher(new DefaultControlDispatcher() {
            @Override
            public boolean dispatchSetPlayWhenReady(Player player, boolean playWhenReady) {
                // Fix exoplayer pause after activity is resumed (AFR switching).
                // It's tied to activity state transitioning because window has different mode.
                // NOTE: may be a problems with background playback or bluetooth button events
                if (System.currentTimeMillis() - getPlayerData().getAfrSwitchTimeMs() < 5_000) {
                    return false;
                }

                return super.dispatchSetPlayWhenReady(player, playWhenReady);
            }
        });
    }

    private void initializePlayerRows() {
        mRowsSupportFragment = (RowsSupportFragment) getChildFragmentManager().findFragmentById(
                R.id.playback_controls_dock);

        /*
         * To add a new row to the mPlayerAdapter and not lose the controls row that is provided by the
         * glue, we need to compose a new row with the controls row and our related videos row.
         *
         * We start by creating a new {@link ClassPresenterSelector}. Then add the controls row from
         * the media player glue, then add the related videos row.
         */
        ClassPresenterSelector presenterSelector = new ClassPresenterSelector();
        presenterSelector.addClassPresenter(
                mPlayerGlue.getControlsRow().getClass(), mPlayerGlue.getPlaybackRowPresenter());
        presenterSelector.addClassPresenter(ListRow.class, mRowPresenter);

        mRowsAdapter = new ArrayObjectAdapter(presenterSelector);

        // player controls row
        mRowsAdapter.add(mPlayerGlue.getControlsRow());

        setAdapter(mRowsAdapter);
    }

    private void initPresenters() {
        mRowPresenter = new CustomListRowPresenter() {
            @Override
            protected void onBindRowViewHolder(RowPresenter.ViewHolder holder, Object item) {
                super.onBindRowViewHolder(holder, item);

                focusPendingSuggestedItem(holder);
            }

            @Override
            protected void onRowViewSelected(RowPresenter.ViewHolder holder, boolean selected) {
                super.onRowViewSelected(holder, selected);

                updatePlayerBackground();

                // Don't select the pending item here because multiple items will be focused.
                //if (selected) {
                //    focusPendingSuggestedItem();
                //}
            }
        };
        mRowPresenter.enableChildRoundedCorners(getMainUIData().isUiTweakEnabled(MainUIData.UI_TWEAK_ROUNDED_CORNERS));

        mCardPresenter = new VideoCardPresenter();
        mShortsPresenter = new ShortsCardPresenter();
    }

    private void setupEventListeners() {
        setOnItemViewClickedListener(new ItemViewClickedListener());
        setOnItemViewSelectedListener(new ItemViewSelectedListener());
        mCardPresenter.setOnItemViewLongPressedListener(new ItemViewLongPressedListener());
        mShortsPresenter.setOnItemViewLongPressedListener(new ItemViewLongPressedListener());
    }

    private final class ItemViewLongPressedListener implements OnItemLongPressedListener {
        @Override
        public void onItemLongPressed(
                Presenter.ViewHolder itemViewHolder,
                Object item) {

            if (item instanceof Video) {
                mPlaybackPresenter.onSuggestionItemLongClicked((Video) item);
            }
        }
    }

    private final class ItemViewClickedListener implements androidx.leanback.widget.OnItemViewClickedListener {
        @Override
        public void onItemClicked(
                Presenter.ViewHolder itemViewHolder,
                Object item,
                RowPresenter.ViewHolder rowViewHolder,
                Row row) {

            if (item instanceof Video) {
                mPlaybackPresenter.onSuggestionItemClicked((Video) item);
            }
        }
    }

    private final class ItemViewSelectedListener implements OnItemViewSelectedListener {
        @Override
        public void onItemSelected(Presenter.ViewHolder itemViewHolder, Object item,
                                   RowPresenter.ViewHolder rowViewHolder, Row row) {
            if (item instanceof Video) {
                mBackgroundManager.setBackgroundFrom((Video) item);

                checkScrollEnd((Video)item);
            }
        }

        private void checkScrollEnd(Video item) {
            for (VideoGroupObjectAdapter adapter : mVideoGroupAdapters.values()) {
                int index = adapter.indexOf(item);

                if (index != -1) {
                    int size = adapter.size();
                    if (index > (size - 4)) {
                        mPlaybackPresenter.onScrollEnd(item);
                    }
                    break;
                }
            }
        }
    }

    private class PlayerActionListener implements VideoPlayerGlue.OnActionClickedListener {
        @Override
        public void onPrevious() {
            mPlaybackPresenter.onPreviousClicked();
        }

        @Override
        public void onNext() {
            mPlaybackPresenter.onNextClicked();
        }

        @Override
        public void onPlay() {
            mPlaybackPresenter.onPlayClicked();
        }

        @Override
        public void onPause() {
            mPlaybackPresenter.onPauseClicked();
        }

        @Override
        public void onAction(int actionId, int actionIndex) {
            mPlaybackPresenter.onButtonClicked(actionId, actionIndex);
        }

        @Override
        public void onLongAction(int actionId, int actionIndex) {
            mPlaybackPresenter.onButtonLongClicked(actionId, actionIndex);
        }

        @Override
        public void onTopEdgeFocused() {
            showOverlay(false);
        }

        @Override
        public boolean onKeyDown(int keyCode) {
            return mPlaybackPresenter.onKeyDown(keyCode);
        }
    }

    // Begin Ui events

    @Override
    public void setVideo(Video video) {
        mIsControlsShownPreviously = null;
        mExoPlayerController.setVideo(video);

        if (mPlayerGlue != null && video != null) {
            // Preserve player formatting
            mPlayerGlue.setTitle(video.getTitleFull() != null ? video.getTitleFull() : "...");
            mPlayerGlue.setSubtitle(video.getSecondTitleFull() != null ? createSubtitle(video) : "...");
            mPlayerGlue.setVideo(video);
        }
    }

    @Override
    public void showBackground(String url) {
        mBackgroundManager.showBackground(url);
    }

    @Override
    public void showBackgroundColor(int colorResId) {
        mBackgroundManager.showBackgroundColor(colorResId);
    }

    private CharSequence createSubtitle(Video video) {
        CharSequence result = video.getSecondTitleFull();

        if (getContext() != null && video.isLive) {
            result = TextUtils.concat( result, " ", Video.TERTIARY_TEXT_DELIM, " ", Utils.color(getContext().getString(R.string.badge_live), ContextCompat.getColor(getContext(), R.color.red)));
        }

        if (getContext() != null && video.likeCount != null) {
            result = TextUtils.concat(result, " ", Video.TERTIARY_TEXT_DELIM, " ", video.likeCount, Helpers.NON_BREAKING_SPACE, Helpers.THUMB_UP); // color of thumb cannot be changed
        }

        if (getContext() != null && video.dislikeCount != null) {
            result = TextUtils.concat(result, " ", Video.TERTIARY_TEXT_DELIM, " ", video.dislikeCount, Helpers.NON_BREAKING_SPACE, Helpers.THUMB_DOWN); // color of thumb cannot be changed
        }

        if (getContext() != null && video.subscriberCount != null) {
            result = TextUtils.concat(result, " ", Video.TERTIARY_TEXT_DELIM, " ", video.subscriberCount.replace(" ", Helpers.NON_BREAKING_SPACE));
        }

        return result;
    }

    private CharSequence createNextTitle(Video video) {
        CharSequence result = null;

        if (video != null) {
            result = YouTubeHelper.createInfo(video.getTitle(), video.getAuthor());
        }

        return result;
    }

    @Override
    public void loadStoryboard() {
        if (mPlayerGlue.getSeekProvider() instanceof StoryboardSeekDataProvider) {
            ((StoryboardSeekDataProvider) mPlayerGlue.getSeekProvider()).init(getVideo(), mExoPlayerController.getDurationMs());
        }
    }

    @Override
    public void setTitle(String title) {
        mPlayerGlue.setTitle(title);
    }

    @Override
    public void showProgressBar(boolean show) {
        if (getProgressBarManager() == null) {
            return;
        }

        if (!show) {
            // Always allow hiding the spinner even if ExoPlayer.isLoading() is true (background chunk loading).
            getProgressBarManager().hide();
            return;
        }

        // Fix interrupted progress (by suggestions, etc) when player is already buffering.
        if (mExoPlayerController != null && mExoPlayerController.isBuffering()) {
            return;
        }

        getProgressBarManager().show();
    }

    @Override
    public void setSeekBarSegments(List<SeekBarSegment> segments) {
        if (mPlayerGlue != null) {
            mPlayerGlue.setSeekBarSegments(segments);
        }
    }

    @Override
    public void updateEndingTime() {
        if (getView() != null) {
            EndingTimeView endingTime = getView().findViewById(R.id.global_ending_time);
            endingTime.update();
        }
    }

    @Override
    public void setChatReceiver(ChatReceiver chatReceiver) {
        if (getView() != null) {
            LiveChatView liveChat = getView().findViewById(R.id.live_chat);
            liveChat.setChatReceiver(chatReceiver);
        }
    }

    // End Ui events

    // Begin Engine Events

    private boolean ensureLegacyReadyForPlayback(String reason) {
        if (mMedia3SessionBridge != null) {
            com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult guard =
                    mMedia3SessionBridge.ensureLegacySelectedChecked(reason);
            if (!"recoverable_media3_sabr_fallback".equals(reason)
                    && !"restore_after_blocked_media3_prepare".equals(reason)) {
                mMedia3SessionBridge.recordDirectLegacyRoute(reason);
            }
            if (guard == com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult.BLOCKED_RELEASE_FAILED) {
                Log.e(TAG, "Aborting Legacy route (" + reason + "): prior Media3 release failed");
                return false;
            }
        }
        if (mLegacyReleasedForMedia3 && mExoPlayerController != null && getContext() != null) {
            createPlayer();
            if (mPlayerGlue != null) {
                if (mPlayerGlue.getPlayerAdapter() instanceof HybridMedia3PlayerAdapter) {
                    ((HybridMedia3PlayerAdapter) mPlayerGlue.getPlayerAdapter())
                            .rebindLegacy(new LeanbackPlayerAdapter(getContext(), mPlayer, UPDATE_DELAY_MS));
                }
                mExoPlayerController.setPlayerView(mPlayerGlue);
            }
            if (mMediaSessionConnector != null) {
                mMediaSessionConnector.setPlayer(mPlayer);
            }
            mLegacyReleasedForMedia3 = false;
        }
        return true;
    }

    @Override
    public void openSabr(MediaItemFormatInfo formatInfo) {
        if (mMedia3SessionBridge != null) {
            long startPositionMs = mExoPlayerController != null
                    ? Math.max(0L, mExoPlayerController.getPositionMs())
                    : 0L;
            String channelId = getVideo() != null && getVideo().channelId != null
                    ? getVideo().channelId
                    : (formatInfo != null ? formatInfo.getChannelId() : null);
            com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult res =
                    mMedia3SessionBridge.prepareSabrFormatInfoFromAppStateChecked(
                            formatInfo,
                            getSurfaceView() instanceof SurfaceView ? (SurfaceView) getSurfaceView() : null,
                            startPositionMs,
                            () -> {
                                if (ensureLegacyReadyForPlayback("recoverable_media3_sabr_fallback")) {
                                    mExoPlayerController.openSabr(formatInfo);
                                }
                            },
                            channelId
                    );
            if (mMedia3SessionBridge.consumeLegacyReleased()) {
                mLegacyReleasedForMedia3 = true;
            }
            if (res == com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult.MEDIA3_HANDLED) {
                mLastSabrFormatInfo = formatInfo;
                mLegacyReleasedForMedia3 = true;
                attachMedia3UiSyncListener();
                if (mMedia3PlayerAdapter != null) {
                    mMedia3PlayerAdapter.syncFromMedia3State(mMedia3SessionBridge.isPlaying());
                }
                if (mMedia3SessionBridge.getFirstFrameRendered() || !mMedia3SessionBridge.isBuffering()) {
                    showProgressBar(false);
                    notifyMedia3VideoLoadedIfNeeded();
                }
                return;
            }
            if (res == com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
                    || res == com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult.BLOCKED_POLICY_DENIED) {
                Log.e(TAG, "Aborting openSabr: " + res);
                if (mLegacyReleasedForMedia3) {
                    ensureLegacyReadyForPlayback("restore_after_blocked_media3_prepare");
                }
                showProgressBar(false);
                return;
            }
        }
        if (!ensureLegacyReadyForPlayback("sabr_requires_legacy")) {
            return;
        }
        mExoPlayerController.openSabr(formatInfo);
    }

    @Override
    public void openDash(MediaItemFormatInfo formatInfo) {
        if (!ensureLegacyReadyForPlayback("dash_requires_legacy")) {
            return;
        }
        mExoPlayerController.openDash(formatInfo);
    }

    @Override
    public void openDash(InputStream dashManifest) {
        if (!ensureLegacyReadyForPlayback("dash_stream_requires_legacy")) {
            return;
        }
        mExoPlayerController.openDash(dashManifest);
    }

    @Override
    public void openDashUrl(String dashManifestUrl) {
        if (!ensureLegacyReadyForPlayback("dash_url_requires_legacy")) {
            return;
        }
        mExoPlayerController.openDashUrl(dashManifestUrl);
    }

    @Override
    public void openHlsUrl(String hlsPlaylistUrl) {
        if (!ensureLegacyReadyForPlayback("hls_requires_legacy")) {
            return;
        }
        mExoPlayerController.openHlsUrl(hlsPlaylistUrl);
    }

    @Override
    public void openUrlList(List<String> urlList) {
        if (mMedia3SessionBridge != null) {
            com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult res =
                    mMedia3SessionBridge.prepareUrlListChecked(
                            urlList,
                            getSurfaceView() instanceof SurfaceView ? (SurfaceView) getSurfaceView() : null,
                            0L
                    );
            if (mMedia3SessionBridge.consumeLegacyReleased()) {
                mLegacyReleasedForMedia3 = true;
            }
            if (res == com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult.MEDIA3_HANDLED) {
                mLastSabrFormatInfo = null;
                mLegacyReleasedForMedia3 = true;
                attachMedia3UiSyncListener();
                if (mMedia3PlayerAdapter != null) {
                    mMedia3PlayerAdapter.syncFromMedia3State(mMedia3SessionBridge.isPlaying());
                }
                if (mMedia3SessionBridge.getFirstFrameRendered() || !mMedia3SessionBridge.isBuffering()) {
                    showProgressBar(false);
                    notifyMedia3VideoLoadedIfNeeded();
                }
                return;
            }
            if (res == com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult.BLOCKED_RELEASE_FAILED) {
                Log.e(TAG, "Aborting openUrlList: prior Media3 release failed");
                return;
            }
        }
        if (!ensureLegacyReadyForPlayback("url_list_requires_legacy")) {
            return;
        }
        mExoPlayerController.openUrlList(urlList);
    }

    @Override
    public void openMerged(MediaItemFormatInfo formatInfo, String hlsPlaylistUrl) {
        if (!ensureLegacyReadyForPlayback("merged_requires_legacy")) {
            return;
        }
        mExoPlayerController.openMerged(formatInfo, hlsPlaylistUrl);
    }

    @Override
    public void openMerged(InputStream dashManifest, String hlsPlaylistUrl) {
        if (!ensureLegacyReadyForPlayback("merged_stream_requires_legacy")) {
            return;
        }
        mExoPlayerController.openMerged(dashManifest, hlsPlaylistUrl);
    }

    @Override
    public long getBufferedPositionMs() {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            return mMedia3SessionBridge.getBufferedPositionMs();
        }
        return mExoPlayerController != null ? mExoPlayerController.getBufferedPositionMs() : 0L;
    }

    public long getPositionMs() {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            return mMedia3SessionBridge.getPositionMs();
        }
        return mExoPlayerController.getPositionMs();
    }

    @Override
    public void setPositionMs(long positionMs) {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            mMedia3SessionBridge.setPositionMs(positionMs);
            return;
        }
        mExoPlayerController.setPositionMs(positionMs);
    }

    @Override
    public long getDurationMs() {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            return mMedia3SessionBridge.getDurationMs();
        }
        return mExoPlayerController.getDurationMs();
    }

    @Override
    public void setPlayWhenReady(boolean play) {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            mMedia3SessionBridge.setPlayWhenReady(play);
            return;
        }
        mExoPlayerController.setPlayWhenReady(play);
    }

    @Override
    public boolean getPlayWhenReady() {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            return mMedia3SessionBridge.getPlayWhenReady();
        }
        return mExoPlayerController.getPlayWhenReady();
    }

    @Override
    public boolean isPlaying() {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            return mMedia3SessionBridge.isPlaying();
        }
        return mExoPlayerController.isPlaying();
    }

    private HybridMedia3PlayerAdapter mMedia3PlayerAdapter;
    private long mLastMedia3VideoLoadedGen = -1L;

    private void notifyMedia3VideoLoadedIfNeeded() {
        if (mMedia3SessionBridge == null || !mMedia3SessionBridge.isMedia3Active() || mPlaybackPresenter == null) {
            return;
        }
        long gen = mMedia3SessionBridge.getActiveGeneration();
        if (gen <= 0L || gen == mLastMedia3VideoLoadedGen) {
            return;
        }
        Video activeVideo = getVideo();
        if (activeVideo == null) {
            return;
        }
        mLastMedia3VideoLoadedGen = gen;
        mPlaybackPresenter.onVideoLoaded(activeVideo);
    }

    private void attachMedia3UiSyncListener() {
        if (mMedia3SessionBridge != null) {
            mMedia3SessionBridge.setUiSyncListener(new com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.Media3UiSyncListener() {
                @Override
                public void onMedia3UiStateChanged(boolean isPlaying, boolean isBuffering, long durationMs) {
                    showProgressBar(isBuffering);
                    if (mMedia3PlayerAdapter != null) {
                        mMedia3PlayerAdapter.syncFromMedia3State(isPlaying);
                    }
                    if (!isBuffering || durationMs > 0L || isPlaying) {
                        notifyMedia3VideoLoadedIfNeeded();
                    }
                }

                @Override
                public void onMedia3FirstFrameRendered() {
                    showProgressBar(false);
                    if (mMedia3PlayerAdapter != null) {
                        mMedia3PlayerAdapter.syncFromMedia3State(isPlaying());
                    }
                    notifyMedia3VideoLoadedIfNeeded();
                }
            });
        }
    }

    @Override
    public boolean isLoading() {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            return mMedia3SessionBridge.isBuffering();
        }
        return mExoPlayerController.isLoading();
    }

    @Override
    public List<FormatItem> getVideoFormats() {
        return mExoPlayerController.getVideoFormats();
    }

    @Override
    public List<FormatItem> getAudioFormats() {
        return mExoPlayerController.getAudioFormats();
    }

    @Override
    public List<FormatItem> getSubtitleFormats() {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active() && mLastSabrFormatInfo != null) {
            return buildMedia3SubtitleFormats(mLastSabrFormatInfo);
        }
        return mExoPlayerController.getSubtitleFormats();
    }

    private List<FormatItem> buildMedia3SubtitleFormats(MediaItemFormatInfo formatInfo) {
        List<com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle> subs =
                formatInfo != null ? formatInfo.getSubtitles() : null;
        if (subs == null || subs.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        FormatItem activeSub = getContext() != null
                ? com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData.instance(getContext()).getLastSubtitleFormat()
                : FormatItem.SUBTITLE_NONE;
        boolean anySelected = false;
        List<FormatItem> items = new java.util.ArrayList<>(subs.size() + 1);
        items.add(com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem.fromMediaSubtitle(null, false));
        for (com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle sub : subs) {
            if (sub == null || sub.getLanguageCode() == null) {
                continue;
            }
            FormatItem candidate = com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem.fromMediaSubtitle(sub, false);
            boolean sel = activeSub != null && !activeSub.isDefault() && activeSub.equals(candidate);
            if (sel) {
                anySelected = true;
            }
            items.add(com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem.fromMediaSubtitle(sub, sel));
        }
        if (!anySelected && !items.isEmpty()) {
            items.set(0, com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem.fromMediaSubtitle(null, true));
        }
        return items;
    }

    @Override
    public void setFormat(FormatItem formatItem) {
        if (mMedia3SessionBridge != null
                && mMedia3SessionBridge.isMedia3Active()
                && formatItem != null
                && formatItem.getType() == FormatItem.TYPE_SUBTITLE
                && !formatItem.isDefault()) {
            MediaItemFormatInfo sabrInfo = mLastSabrFormatInfo;
            long resumePosMs = mMedia3SessionBridge.getPositionMs();
            if (getContext() != null) {
                com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData.instance(getContext()).setFormat(formatItem);
            }
            if (sabrInfo != null && ensureLegacyReadyForPlayback("subtitles_require_legacy")) {
                mLastSabrFormatInfo = null;
                mExoPlayerController.openSabr(sabrInfo);
                if (resumePosMs > 0L) {
                    mExoPlayerController.setPositionMs(resumePosMs);
                }
                mExoPlayerController.selectFormat(formatItem);
            }
            return;
        }
        // Android 4.4 fix for format selection dialog (player destroyed when dialog is focused)
        mExoPlayerController.selectFormat(formatItem);
    }

    @Override
    public FormatItem getVideoFormat() {
        return mExoPlayerController.getVideoFormat();
    }

    @Override
    public FormatItem getAudioFormat() {
        return mExoPlayerController.getAudioFormat();
    }

    @Override
    public FormatItem getSubtitleFormat() {
        return mExoPlayerController.getSubtitleFormat();
    }

    @Override
    public boolean isEngineInitialized() {
        return mPlayer != null;
    }

    @Override
    public void blockEngine(boolean block) {
        mIsEngineBlocked = block;
    }

    @Override
    public boolean isEngineBlocked() {
        return mIsEngineBlocked;
    }

    public void setVideoTrackEnabled(boolean enabled) {
        if (mExoPlayerController != null) {
            mExoPlayerController.setVideoTrackEnabled(enabled);
        }
    }

    @Override
    public boolean isInPIPMode() {
        PlaybackActivity playbackActivity = (PlaybackActivity) getActivity();

        if (playbackActivity == null) {
            return false;
        }

        // Old api fix
        return playbackActivity.isInPipMode();
    }

    @Override
    public boolean containsMedia() {
        return mExoPlayerController.containsMedia();
    }

    @Override
    public float getSpeed() {
        return mExoPlayerController.getSpeed();
    }

    @Override
    public void setSpeed(float speed) {
        mExoPlayerController.setSpeed(speed);
        // NOTE: Real speed isn't changed immediately, so use supplied speed data
        setButtonState(R.id.action_video_speed, speed != 1.0f ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);
    }

    @Override
    public float getPitch() {
        return mExoPlayerController.getPitch();
    }

    @Override
    public void setPitch(float pitch) {
        mExoPlayerController.setPitch(pitch);
    }

    @Override
    public float getVolume() {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            return mMedia3SessionBridge.getVolume();
        }
        return mExoPlayerController.getVolume();
    }

    @Override
    public void setVolume(float volume) {
        if (mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active()) {
            mMedia3SessionBridge.setVolume(volume);
            return;
        }
        mExoPlayerController.setVolume(volume);
    }

    @Override
    public void setVolumeBoosterSuppressed(boolean suppressed) {
        if (mPlayerInitializer != null) {
            mPlayerInitializer.setVolumeBoosterSuppressed(suppressed);
        }
        if (mExoPlayerController != null) {
            mExoPlayerController.setVolumeBoosterSuppressed(suppressed);
        }
    }

    @Override
    public int getResizeMode() {
        return getResize();
    }

    @Override
    public void setResizeMode(int mode) {
        setResize(mode);
    }

    @Override
    public void setZoomPercents(int percents) {
        setZoom(percents);
    }

    @Override
    public void setAspectRatio(float ratio) {
        setAspect(ratio);
    }

    @Override
    public void setRotationAngle(int angle) {
        setRotation(angle);
    }

    @Override
    public void setVideoFlipEnabled(boolean enabled) {
        setFlipEnabled(enabled);
    }

    @Override
    public void setVideoGravity(int gravity) {
        setGravity(gravity);
    }

    @Override
    public Throwable getUnthrownError() {
        return mExoPlayerController.getUnthrownError();
    }

    @Override
    public long getRenderedVideoFramesCount() {
        return mExoPlayerController != null ? mExoPlayerController.getRenderedVideoFramesCount() : -1L;
    }

    // End Engine Events

    @Override
    public void onDestroy() {
        super.onDestroy();

        Log.d(TAG, "Destroying PlaybackFragment...");

        // Fix situations when engine didn't properly destroyed.
        // E.g. after closing dialogs.
        releasePlayer();
        if (mMedia3SessionBridge == null || mMedia3SessionBridge.isReleaseConfirmed()) {
            mMedia3SessionBridge = null;
        }

        if (mPlaybackPresenter.getView() == this) {
            mPlaybackPresenter.onViewDestroyed();
        }
    }

    @Override
    public Video getVideo() {
        if (mExoPlayerController == null) {
            return null;
        }

        return mExoPlayerController.getVideo();
    }

    @Override
    public void finish() {
        LeanbackActivity activity = getLeanbackActivity();

        if (activity != null) {
            activity.finish();
        }
    }

    @Override
    public void enterBackgroundAudioOnly() {
        LeanbackActivity activity = getLeanbackActivity();

        if (activity instanceof PlaybackActivity) {
            ((PlaybackActivity) activity).enterBackgroundAudioOnly();
        }
    }

    /**
     * Force finish (PIP etc)
     */
    @Override
    public void finishReally() {
        LeanbackActivity activity = getLeanbackActivity();

        if (activity != null) {
            activity.finishReally();
        }
    }

    @Override
    public boolean isOverlayShown() {
        return isControlsOverlayVisible();
    }

    @Override
    public boolean isSuggestionsShown() {
        return isControlsOverlayVisible() && getPlayerRowIndex() != 0;
    }

    @Override
    public boolean isControlsShown() {
        return isControlsOverlayVisible() && getPlayerRowIndex() == 0;
    }

    @Override
    public void showControlsOverlay(boolean runAnimation) {
        super.showControlsOverlay(mIsUIAnimationsEnabled);

        boolean leanbackVisible = isControlsOverlayVisible();
        // Do throttle only if both our state and Leanback indicate it's already visible
        if (mIsControlsShownPreviously != null && mIsControlsShownPreviously && leanbackVisible) {
            return;
        }

        if (mIsControlsShownPreviously != null && mIsControlsShownPreviously && !leanbackVisible) {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.warn(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.UI,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.HUD_STATE_INCONSISTENT,
                    "Рассинхронизация состояния HUD: mIsControlsShownPreviously=true, но Leanback скрыт. Сброс состояния."
            );
            if (getContext() != null) {
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxDiagnosticsScheduler.instance(getContext())
                        .triggerIncident(
                                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.HUD_STATE_INCONSISTENT,
                                mPlaybackPresenter != null && mPlaybackPresenter.getVideo() != null ? mPlaybackPresenter.getVideo().videoId : null,
                                "hud_" + System.identityHashCode(this),
                                false
                        );
            }
        }

        updatePlayerBackground();

        if (mPlayerGlue != null) {
            mPlayerGlue.setControlsVisibility(true);
        }

        if (mPlaybackPresenter != null) {
            mPlaybackPresenter.onControlsShown(true);
        }

        mIsControlsShownPreviously = true;
    }

    @Override
    public void hideControlsOverlay(boolean runAnimation) {
        super.hideControlsOverlay(mIsUIAnimationsEnabled);

        boolean leanbackVisible = isControlsOverlayVisible();
        // Do throttle only if both our state and Leanback indicate it's already hidden
        if (mIsControlsShownPreviously != null && !mIsControlsShownPreviously && !leanbackVisible) {
            return;
        }

        if (mPlayerGlue != null) {
            mPlayerGlue.setControlsVisibility(false);
        }

        if (mPlaybackPresenter != null) {
            mPlaybackPresenter.onControlsShown(false);
        }

        mIsControlsShownPreviously = false;
    }

    /**
     * Show controls or suggestions: depending what has been shown last.
     */
    @Override
    public void showOverlay(boolean show) {
        if (forbidShowOverlay(show)) {
            return;
        }

        if (show) {
            showControlsOverlay(true);
        } else {
            hideControlsOverlay(true);
        }
    }

    @Override
    public void showSuggestions(boolean show) {
        if (forbidShowOverlay(show)) {
            return;
        }

        showOverlay(show);

        if (show && !isSuggestionsShown() && !isSuggestionsEmpty()) {
            setPlayerRowIndex(1);
        }
    }

    /**
     * The same as {@link #showOverlay(boolean)} but scrolls from suggestions to controls if needed.
     */
    @Override
    public void showControls(boolean show) {
        if (forbidShowOverlay(show)) {
            return;
        }

        showOverlay(show);

        setPlayerRowIndex(0);
    }

    @Override
    public int getButtonState(int buttonId) {
        if (mPlayerGlue == null) {
            return -1;
        }

        return mPlayerGlue.getButtonState(buttonId);
    }

    @Override
    public void setButtonState(int buttonId, int buttonState) {
        if (mPlayerGlue != null) {
            mPlayerGlue.setButtonState(buttonId, buttonState);
        }
    }

    @Override
    public void updateVoiceTranslatePendingEta(int remainingTimeSec) {
        if (mPlayerGlue != null) {
            mPlayerGlue.updateVoiceTranslatePendingEta(remainingTimeSec);
        }
    }

    @Override
    public void updateVoiceTranslateProgress(int progressPercent, int stage) {
        if (mPlayerGlue != null) {
            mPlayerGlue.updateVoiceTranslateProgress(progressPercent, stage);
        }
    }

    @Override
    public void updateDownloadProgress(int buttonState, String progressText) {
        if (mPlayerGlue != null) {
            mPlayerGlue.updateDownloadProgress(buttonState, progressText);
        }
    }

    @Override
    public void setChannelIcon(String iconUrl) {
        if (mPlayerGlue != null) {
            mPlayerGlue.setChannelIcon(iconUrl);
        }
    }

    @Override
    public void setSeekPreviewTitle(String title) {
        if (mPlayerGlue != null) {
            mPlayerGlue.setSeekPreviewTitle(title); // seeking ui
            // NOTE: setBody re-renders ui on change
            //mPlayerGlue.setBody(title); // full ui
        }
    }

    @Override
    public void setNextTitle(Video nextVideo) {
        if (mPlayerGlue != null) {
            mPlayerGlue.setNextTitle(createNextTitle(nextVideo));
        }
    }

    @Override
    public void showDebugInfo(boolean show) {
        createDebugManager();
        if (mDebugInfoManager != null) {
            mDebugInfoManager.show(show);
        }
    }

    @Override
    public void showSubtitles(boolean show) {
        createSubtitleManager();
        if (mSubtitleManager != null) {
            mSubtitleManager.show(show);
        }
    }

    public boolean isDebugInfoShown() {
        createDebugManager();
        return mDebugInfoManager != null && mDebugInfoManager.isShown();
    }

    @Override
    public void updateSuggestions(VideoGroup group) {
        if (mRowsAdapter == null) {
            Log.e(TAG, "Related videos row not initialized yet.");
            return;
        }

        if (group == null || group.isEmpty()) {
            Log.e(TAG, "Suggestions row is empty!");
            return;
        }

        if (group.getAction() == VideoGroup.ACTION_SYNC) {
            VideoGroupObjectAdapter adapter = mVideoGroupAdapters.get(group.getId());
            if (adapter != null) {
                adapter.sync(group);
            }
            return;
        } else if (group.getAction() == VideoGroup.ACTION_REPLACE) {
            VideoGroupObjectAdapter adapter = mVideoGroupAdapters.get(group.getId());
            if (adapter != null) {
                adapter.clear();
                adapter.add(group);
                return;
            }
        }

        VideoGroupObjectAdapter existingAdapter = GridFragmentHelper.findRelatedAdapter(mVideoGroupAdapters, group, this::freeze);

        if (existingAdapter == null) {
            HeaderItem rowHeader = new HeaderItem(group.getTitle());
            int videoGroupId = group.getId(); // Create unique int from category.

            VideoGroupObjectAdapter videoGroupAdapter = new VideoGroupObjectAdapter(group, group.isShorts() ? mShortsPresenter : mCardPresenter);

            mVideoGroupAdapters.put(videoGroupId, videoGroupAdapter);

            ListRow row = new ListRow(rowHeader, videoGroupAdapter);

            int newPosition = group.getPosition() + SUGGESTIONS_START_INDEX;
            if (group.getPosition() == -1 || newPosition > mRowsAdapter.size()) {
                mRowsAdapter.add(row);
            } else {
                mRowsAdapter.add(newPosition, row);
            }
        } else {
            Log.d(TAG, "Continue row %s %s", group.getTitle(), System.currentTimeMillis());

            freeze(true);

            existingAdapter.add(group); // continue

            freeze(false);
        }
    }

    @Override
    public void removeSuggestions(VideoGroup group) {
        if (group == null) {
            return;
        }

        VideoGroupObjectAdapter adapter = mVideoGroupAdapters.get(group.getId());

        if (adapter != null) {
            adapter.remove(group);

            if (adapter.isEmpty()) {
                int position = getSuggestionsIndex(group);
                if (position != -1) {
                    mVideoGroupAdapters.remove(group.getId());
                    mRowsAdapter.removeItems(position + SUGGESTIONS_START_INDEX, 1);
                }
            }
        }
    }

    @Override
    public int getSuggestionsIndex(VideoGroup group) {
        if (mRowsAdapter == null) {
            Log.e(TAG, "Related videos row not initialized yet.");
            return -1;
        }

        VideoGroupObjectAdapter existingAdapter = mVideoGroupAdapters.get(group.getId());

        int index = getRowAdapterIndex(existingAdapter);

        return index != -1 ? index - SUGGESTIONS_START_INDEX : -1;
    }

    private int getRowAdapterIndex(VideoGroupObjectAdapter adapter) {
        int index = -1;

        for (int i = 0; i < mRowsAdapter.size(); i++) {
            Object row = mRowsAdapter.get(i);

            if (row instanceof ListRow) {
                ObjectAdapter current = ((ListRow) row).getAdapter();

                if (current == adapter) {
                    index = mRowsAdapter.indexOf(row);
                    break;
                }
            }
        }

        return index;
    }

    @Override
    public VideoGroup getSuggestionsByIndex(int rowIndex) {
        if (getVideo() == null || !getVideo().hasVideo()) {
            return null;
        }

        // NOTE: skip first row. It's PlaybackControlsRow
        int realIndex = rowIndex + SUGGESTIONS_START_INDEX;
        Object row = mRowsAdapter != null && mRowsAdapter.size() > realIndex ? mRowsAdapter.get(realIndex) : null;

        VideoGroup result = null;

        if (row instanceof ListRow) {
            VideoGroupObjectAdapter adapter = (VideoGroupObjectAdapter) ((ListRow) row).getAdapter();
            result = VideoGroup.from(adapter.getAll());
        }

        return result;
    }

    @Override
    public void focusSuggestedItem(int index) {
        if (mRowsSupportFragment != null) {
            ViewHolder vh = mRowsSupportFragment.getRowViewHolder(SUGGESTIONS_START_INDEX);
            // Skip PlaybackRowPresenter.ViewHolder
            if (vh instanceof ListRowPresenter.ViewHolder) {
                ((ListRowPresenter.ViewHolder) vh).getGridView().setSelectedPosition(index);
            }
        }
    }

    @Override
    public void focusSuggestedItem(Video video) {
        if (mPendingFocus != null || video == null || video.getGroup() == null) {
            return;
        }

        mPendingFocus = video;

        focusPendingSuggestedItem(null);
    }

    private void focusPendingSuggestedItem(ViewHolder holder) {
        if (mPendingFocus == null || mPendingFocus.getGroup() == null || mRowsSupportFragment == null) {
            return;
        }

        VideoGroupObjectAdapter existingAdapter = mVideoGroupAdapters.get(mPendingFocus.getGroup().getId());

        if (existingAdapter == null) {
            mPendingFocus = null; // probably a leftover from the previous player instance
            return;
        }

        ViewHolder rowViewHolder;

        if (holder != null && holder.getRow() instanceof ListRow && ((ListRow) holder.getRow()).getAdapter() == existingAdapter) {
            rowViewHolder = holder;
        } else {
            int rowIndex = getRowAdapterIndex(existingAdapter);
            rowViewHolder = mRowsSupportFragment.getRowViewHolder(rowIndex);
        }

        // Skip PlaybackRowPresenter.ViewHolder
        if (rowViewHolder instanceof ListRowPresenter.ViewHolder) {
            int index = existingAdapter.indexOf(mPendingFocus);
            ((ListRowPresenter.ViewHolder) rowViewHolder).getGridView().setSelectedPosition(index);
            mPendingFocus = null;
        }
    }

    @Override
    public void resetSuggestedPosition() {
        setPlayerRowIndex(0);
    }

    @Override
    public void clearSuggestions() {
        if (mRowsAdapter != null && mRowsAdapter.size() > 1) {
            mRowsAdapter.removeItems(SUGGESTIONS_START_INDEX, mRowsAdapter.size() - 1);
        }

        mVideoGroupAdapters.clear();
        mPendingFocus = null;
    }

    @Override
    public boolean isSuggestionsEmpty() {
        // Ignore first row. It's player controls row.
        return mRowsAdapter == null || mRowsAdapter.size() <= SUGGESTIONS_START_INDEX;
    }

    /**
     * Disable scrolling on partially updated rows. This prevent controls from misbehaving.
     */
    private void freeze(boolean freeze) {
        // Disable scrolling on partially updated rows. This prevent controls from misbehaving.
        if (mRowPresenter != null && mRowsSupportFragment != null) {
            ViewHolder vh = mRowsSupportFragment.getRowViewHolder(mRowsSupportFragment.getSelectedPosition());
            // Skip PlaybackRowPresenter.ViewHolder
            if (vh instanceof ListRowPresenter.ViewHolder) {
                mRowPresenter.freeze(vh, freeze);
            }
        }
    }

    /* End PlayerController */

    private LeanbackActivity getLeanbackActivity() {
        return (LeanbackActivity) getActivity();
    }

    /**
     * Simply recreates exoplayer objects (silently) if prev track (current from this perspective) isn't empty<br/>
     * Fixes video artifacts when switching to the next video.<br/>
     * Also could help with memory leaks(??)<br/>
     * Without this also you'll have problems with track quality switching(??).
     */
    @Override
    public void resetPlayerState() {
        mExoPlayerController.resetPlayerState();
        // Hide last frame of the previous video
        showBackgroundColor(R.color.player_background);
        setChatReceiver(null);
        setSeekBarSegments(null);
        setSeekPreviewTitle(null);
    }

    @Override
    public boolean isEmbed() {
        return false;
    }

    /**
     * PIP mode fix
     */
    private void showHideWidgets(boolean show) {
        View root = getView();

        if (root != null) {
            View overlay = root.findViewById(R.id.player_overlay_wrapper);

            if (overlay != null) {
                overlay.setVisibility(show ? View.VISIBLE : View.GONE);
            }

            View liveChat = root.findViewById(R.id.live_chat_wrapper);

            if (liveChat != null) {
                liveChat.setVisibility(show ? View.VISIBLE : View.GONE);
            }
        }
    }

    /**
     * UI couldn't be properly displayed in PIP mode<br/>
     * Also UI may auto hide if user holds seek (< or > buttons).
     */
    private boolean forbidShowOverlay(boolean show) {
        boolean showUiInPip = show && isInPIPMode();
        boolean hideUiSeeking = !show && mPlayerGlue != null && mPlayerGlue.isSeeking();
        return showUiInPip || hideUiSeeking;
    }

    private MainUIData getMainUIData() {
        return MainUIData.instance(getContext());
    }

    private PlayerData getPlayerData() {
        return PlayerData.instance(getContext());
    }

    private PlayerTweaksData getPlayerTweaksData() {
        return PlayerTweaksData.instance(getContext());
    }

    private final class HybridMedia3PlayerAdapter extends PlayerAdapter implements Runnable {
        private LeanbackPlayerAdapter mLegacy;
        private final android.os.Handler mTickHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        private final int mUpdateDelayMs;
        private boolean mAttached;
        private boolean mLegacyDetached;
        private boolean mProgressUpdatingEnabled = true;
        private boolean mLastPrepared;
        private boolean mLastPlaying;
        private androidx.leanback.media.PlaybackGlueHost mAttachedHost;
        private PlayerAdapter.Callback mLegacyCallback;

        HybridMedia3PlayerAdapter(LeanbackPlayerAdapter legacy, int updateDelayMs) {
            mLegacy = legacy;
            mUpdateDelayMs = updateDelayMs;
        }

        void rebindLegacy(LeanbackPlayerAdapter newLegacy) {
            if (newLegacy == null) {
                return;
            }
            if (mLegacy != null) {
                if (!mLegacyDetached) {
                    mLegacyDetached = true;
                    mLegacy.onDetachedFromHost();
                }
                mLegacy.setCallback(null);
            }
            mLegacy = newLegacy;
            if (mLegacyCallback != null) {
                mLegacy.setCallback(mLegacyCallback);
            }
            if (mAttached && mAttachedHost != null) {
                mLegacyDetached = false;
                mLegacy.onAttachedToHost(mAttachedHost);
            }
        }

        private boolean isMedia3() {
            return mMedia3SessionBridge != null && mMedia3SessionBridge.isMedia3Active();
        }

        @Override
        public void onAttachedToHost(androidx.leanback.media.PlaybackGlueHost host) {
            mAttached = true;
            mAttachedHost = host;
            mLegacyDetached = false;
            mLegacyCallback = new PlayerAdapter.Callback() {
                @Override
                public void onPlayStateChanged(PlayerAdapter adapter) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onPlayStateChanged(HybridMedia3PlayerAdapter.this);
                    }
                }

                @Override
                public void onPreparedStateChanged(PlayerAdapter adapter) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onPreparedStateChanged(HybridMedia3PlayerAdapter.this);
                    }
                }

                @Override
                public void onPlayCompleted(PlayerAdapter adapter) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onPlayCompleted(HybridMedia3PlayerAdapter.this);
                    }
                }

                @Override
                public void onCurrentPositionChanged(PlayerAdapter adapter) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onCurrentPositionChanged(HybridMedia3PlayerAdapter.this);
                    }
                }

                @Override
                public void onBufferedPositionChanged(PlayerAdapter adapter) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onBufferedPositionChanged(HybridMedia3PlayerAdapter.this);
                    }
                }

                @Override
                public void onDurationChanged(PlayerAdapter adapter) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onDurationChanged(HybridMedia3PlayerAdapter.this);
                    }
                }

                @Override
                public void onVideoSizeChanged(PlayerAdapter adapter, int width, int height) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onVideoSizeChanged(HybridMedia3PlayerAdapter.this, width, height);
                    }
                }

                @Override
                public void onError(PlayerAdapter adapter, int errorCode, String errorMessage) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onError(HybridMedia3PlayerAdapter.this, errorCode, errorMessage);
                    }
                }

                @Override
                public void onMetadataChanged(PlayerAdapter adapter) {
                    if (mAttached && !isMedia3() && HybridMedia3PlayerAdapter.this.getCallback() != null) {
                        HybridMedia3PlayerAdapter.this.getCallback().onMetadataChanged(HybridMedia3PlayerAdapter.this);
                    }
                }
            };
            mLegacy.setCallback(mLegacyCallback);
            mLegacy.onAttachedToHost(host);
            mTickHandler.removeCallbacks(this);
            if (mProgressUpdatingEnabled) {
                mTickHandler.post(this);
            }
        }

        @Override
        public void onDetachedFromHost() {
            mAttached = false;
            mTickHandler.removeCallbacks(this);
            if (!mLegacyDetached) {
                mLegacyDetached = true;
                mLegacy.onDetachedFromHost();
            }
        }

        @Override
        public void setProgressUpdatingEnabled(boolean enable) {
            mProgressUpdatingEnabled = enable;
            mLegacy.setProgressUpdatingEnabled(enable);
            mTickHandler.removeCallbacks(this);
            if (mAttached && enable) {
                mTickHandler.post(this);
            }
        }

        @Override
        public boolean isPrepared() {
            return isMedia3() ? (getDurationMs() > 0L || mMedia3SessionBridge.isMedia3Active()) : mLegacy.isPrepared();
        }

        @Override
        public void play() {
            if (isMedia3()) {
                setPlayWhenReady(true);
                if (getCallback() != null) {
                    getCallback().onPlayStateChanged(this);
                }
            } else {
                mLegacy.play();
            }
        }

        @Override
        public void pause() {
            if (isMedia3()) {
                setPlayWhenReady(false);
                if (getCallback() != null) {
                    getCallback().onPlayStateChanged(this);
                }
            } else {
                mLegacy.pause();
            }
        }

        @Override
        public void seekTo(long positionMs) {
            if (isMedia3()) {
                long dur = getDurationMs();
                long clamped = dur > 0L ? Math.max(0L, Math.min(positionMs, dur)) : Math.max(0L, positionMs);
                setPositionMs(clamped);
                if (getCallback() != null) {
                    getCallback().onCurrentPositionChanged(this);
                }
            } else {
                mLegacy.seekTo(positionMs);
            }
        }

        @Override
        public boolean isPlaying() {
            return isMedia3() ? PlaybackFragment.this.isPlaying() : mLegacy.isPlaying();
        }

        @Override
        public long getDuration() {
            return isMedia3() ? getDurationMs() : mLegacy.getDuration();
        }

        @Override
        public long getCurrentPosition() {
            return isMedia3() ? getPositionMs() : mLegacy.getCurrentPosition();
        }

        @Override
        public long getBufferedPosition() {
            return isMedia3() ? getBufferedPositionMs() : mLegacy.getBufferedPosition();
        }

        @Override
        public long getSupportedActions() {
            return mLegacy.getSupportedActions();
        }

        void syncFromMedia3State(boolean isPlaying) {
            if (!mAttached || !isMedia3()) {
                return;
            }
            if (mProgressUpdatingEnabled != isPlaying) {
                setProgressUpdatingEnabled(isPlaying);
            }
            if (getCallback() != null) {
                boolean prep = isPrepared();
                if (prep != mLastPrepared) {
                    mLastPrepared = prep;
                    getCallback().onPreparedStateChanged(this);
                }
                if (isPlaying != mLastPlaying) {
                    mLastPlaying = isPlaying;
                    getCallback().onPlayStateChanged(this);
                }
                getCallback().onDurationChanged(this);
                getCallback().onCurrentPositionChanged(this);
                getCallback().onBufferedPositionChanged(this);
            }
        }

        @Override
        public void run() {
            if (!mAttached) {
                return;
            }
            if (isMedia3() && getCallback() != null) {
                boolean prep = isPrepared();
                boolean play = isPlaying();
                if (prep != mLastPrepared) {
                    mLastPrepared = prep;
                    getCallback().onPreparedStateChanged(this);
                }
                if (play != mLastPlaying) {
                    mLastPlaying = play;
                    getCallback().onPlayStateChanged(this);
                }
                getCallback().onDurationChanged(this);
                getCallback().onCurrentPositionChanged(this);
                getCallback().onBufferedPositionChanged(this);
            }
            mTickHandler.postDelayed(this, mUpdateDelayMs);
        }
    }

    public String getDebugLiveDvrSnapshot() {
        if (!com.liskovsoft.smartyoutubetv2.tv.BuildConfig.DEBUG || mExoPlayerController == null) {
            return "debug_disabled";
        }
        return mExoPlayerController.getDebugLiveDvrSnapshot();
    }
}
