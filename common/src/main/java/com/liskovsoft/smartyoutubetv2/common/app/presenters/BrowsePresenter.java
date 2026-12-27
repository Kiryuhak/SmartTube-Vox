package com.liskovsoft.smartyoutubetv2.common.app.presenters;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.text.TextUtils;
import android.util.Pair;

import androidx.annotation.Nullable;

import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroup;
import com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager;
import com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxFilteredMediaGroup;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaGroup;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.locale.LocaleUtility;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.SettingsGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.SettingsItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.errors.CategoryEmptyError;
import com.liskovsoft.smartyoutubetv2.common.app.models.errors.ErrorFragmentData;
import com.liskovsoft.smartyoutubetv2.common.app.models.errors.PasswordError;
import com.liskovsoft.smartyoutubetv2.common.app.models.errors.SignInError;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService.State;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.base.BasePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.VideoActionPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.ChannelUploadsMenuPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.SectionMenuPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.VideoMenuPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.VideoMenuPresenter.VideoMenuCallback;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.providers.channelgroup.ChannelGroupServiceWrapper;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.interfaces.SectionPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.interfaces.VideoGroupPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.BrowseView;
import com.liskovsoft.smartyoutubetv2.common.misc.AppDataSourceManager;
import com.liskovsoft.smartyoutubetv2.common.misc.BrowseProcessorManager;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager.AccountChangeListener;
import com.liskovsoft.smartyoutubetv2.common.prefs.AccountsData;
import com.liskovsoft.smartyoutubetv2.common.prefs.BlockedChannelData;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.smartyoutubetv2.common.utils.VotOnboardingHelper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.Observable;
import io.reactivex.disposables.Disposable;

public class BrowsePresenter extends BasePresenter<BrowseView> implements SectionPresenter, VideoGroupPresenter, AccountChangeListener, VoxChannelGroupManager.OnGroupsChangedListener {
    private static final String TAG = BrowsePresenter.class.getSimpleName();
    public static final int TYPE_DOWNLOADED = 23;
    @SuppressLint("StaticFieldLeak")
    private static BrowsePresenter sInstance;
    private final List<BrowseSection> mSections;
    private final List<BrowseSection> mErrorSections;
    private final Map<Integer, Observable<MediaGroup>> mGridMapping;
    private final Map<Integer, Observable<List<MediaGroup>>> mRowMapping;
    private final Map<Integer, Callable<List<SettingsItem>>> mSettingsGridMapping;
    private final Map<Integer, Callable<List<Video>>> mLocalGridMappings;
    private final Map<Integer, BrowseSection> mSectionsMapping;
    private final AppDataSourceManager mDataSourcePresenter;
    private final BrowseProcessorManager mBrowseProcessor;
    private final List<Disposable> mActions;
    private final Runnable mRefreshSection = this::refresh;
    private BrowseSection mCurrentSection;
    private Video mCurrentVideo;
    private long mLastUpdateTimeMs = -1;
    private int mBootSectionIndex;
    private int mBootstrapSectionId = -1;

    private BrowsePresenter(Context context) {
        super(context);
        mDataSourcePresenter = AppDataSourceManager.instance();
        mSections = new ArrayList<>();
        mErrorSections = new ArrayList<>();
        mGridMapping = new HashMap<>();
        mRowMapping = new HashMap<>();
        mSettingsGridMapping = new HashMap<>();
        mLocalGridMappings = new HashMap<>();
        mSectionsMapping = new HashMap<>();
        MediaServiceManager.instance().addAccountListener(this);

        mBrowseProcessor = new BrowseProcessorManager(getContext(), this::syncItem);
        mActions = new ArrayList<>();

        initSectionMappings();
        updateChannelSorting();
        updatePlaylistsStyle();
    }

    public static BrowsePresenter instance(Context context) {
        if (sInstance == null) {
            sInstance = new BrowsePresenter(context);
        }

        sInstance.setContext(context);

        return sInstance;
    }

    public static void unhold() {
        sInstance = null;
    }

    @Override
    public void onViewInitialized() {
        super.onViewInitialized();

        if (getView() == null) {
            return;
        }

        updateSections();

        // Move default focus
        int selectedSectionIndex = findSectionIndex(mCurrentSection != null ? mCurrentSection.getId() : mBootstrapSectionId);
        mBootstrapSectionId = -1;
        boolean isFreshStartup = selectedSectionIndex == -1;
        boolean focusOnContent = !isFreshStartup
                || getGeneralData().getStartupFocusTarget() != com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData.STARTUP_FOCUS_SIDEBAR;
        getView().selectSection(isFreshStartup ? mBootSectionIndex : selectedSectionIndex, focusOnContent);

        checkYandexOnboarding();

        try {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxHeartbeatManager.getInstance(getContext()).notifyUserActivity();
        } catch (Exception ignored) {}

        try {
            VoxChannelGroupManager.instance(getContext()).addListener(this);
        } catch (Exception ignored) {}
    }

    @Override
    public void onViewPaused() {
        super.onViewPaused();

        saveSelectedItems();
    }

    @Override
    public void onViewResumed() {
        super.onViewResumed();

        refreshIfNeeded();

        checkYandexOnboarding();
    }

    private void refreshIfNeeded() {
        if (getView() == null || !isHomeSection() || mLastUpdateTimeMs == -1 || System.currentTimeMillis() - mLastUpdateTimeMs < 3 * 60 * 60 * 1_000) {
            return;
        }

        Utils.testUrl("https://www.youtube.com", () -> refresh(false));
    }

    private void saveSelectedItems() {
        // Fix position reset when jumping between sections
        if (mCurrentVideo != null && mCurrentVideo.getPositionInsideGroup() == 0 && (System.currentTimeMillis() - mCurrentVideo.timestamp) < 10_000) {
            return;
        }

        if ((isSubscriptionsSection() && getGeneralData().isRememberSubscriptionsPositionEnabled()) ||
                (isPinnedSection() && getGeneralData().isRememberPinnedPositionEnabled())) {
            getGeneralData().setSelectedItem(mCurrentSection.getId(), mCurrentVideo);
        }
    }

    private void restoreSelectedItems() {
        if (getView() == null) {
            return;
        }

        if ((isSubscriptionsSection() && getGeneralData().isRememberSubscriptionsPositionEnabled()) ||
                (isPinnedSection() && getGeneralData().isRememberPinnedPositionEnabled())) {
            getView().selectSectionItem(getGeneralData().getSelectedItem(mCurrentSection.getId()));
        }
    }

    private void initSectionMappings() {
        initSectionMapping();

        initRowAndGridMapping();

        initSettingsGridMapping();
        initLocalGridMapping();
    }

    private void initSectionMapping() {
        String country = LocaleUtility.getCurrentLocale(getContext()).getCountry();
        int uploadsType = getMainUIData().isUploadsOldLookEnabled() ? BrowseSection.TYPE_GRID : BrowseSection.TYPE_MULTI_GRID;

        mSectionsMapping.put(MediaGroup.TYPE_HOME, new BrowseSection(MediaGroup.TYPE_HOME, getContext().getString(R.string.header_home), BrowseSection.TYPE_ROW, R.drawable.icon_home, false));
        mSectionsMapping.put(MediaGroup.TYPE_SHORTS, new BrowseSection(MediaGroup.TYPE_SHORTS, getContext().getString(R.string.header_shorts), BrowseSection.TYPE_SHORTS_GRID, R.drawable.icon_shorts));
        mSectionsMapping.put(MediaGroup.TYPE_TRENDING, new BrowseSection(MediaGroup.TYPE_TRENDING, getContext().getString(R.string.header_trending), BrowseSection.TYPE_ROW, R.drawable.icon_trending));
        mSectionsMapping.put(MediaGroup.TYPE_KIDS_HOME, new BrowseSection(MediaGroup.TYPE_KIDS_HOME, getContext().getString(R.string.header_kids_home), BrowseSection.TYPE_ROW, R.drawable.icon_kids_home));
        mSectionsMapping.put(MediaGroup.TYPE_SPORTS, new BrowseSection(MediaGroup.TYPE_SPORTS, getContext().getString(R.string.header_sports), BrowseSection.TYPE_ROW, R.drawable.icon_sports));
        mSectionsMapping.put(MediaGroup.TYPE_LIVE, new BrowseSection(MediaGroup.TYPE_LIVE, getContext().getString(R.string.badge_live), BrowseSection.TYPE_ROW, R.drawable.icon_live));
        mSectionsMapping.put(MediaGroup.TYPE_MY_VIDEOS, new BrowseSection(MediaGroup.TYPE_MY_VIDEOS, getContext().getString(R.string.my_videos), BrowseSection.TYPE_GRID, R.drawable.icon_playlist));
        mSectionsMapping.put(MediaGroup.TYPE_GAMING, new BrowseSection(MediaGroup.TYPE_GAMING, getContext().getString(R.string.header_gaming), BrowseSection.TYPE_ROW, R.drawable.icon_gaming));
        if (!Helpers.equalsAny(country, "RU", "BY")) {
            mSectionsMapping.put(MediaGroup.TYPE_NEWS, new BrowseSection(MediaGroup.TYPE_NEWS, getContext().getString(R.string.header_news), BrowseSection.TYPE_ROW, R.drawable.icon_news));
        }
        mSectionsMapping.put(MediaGroup.TYPE_MUSIC, new BrowseSection(MediaGroup.TYPE_MUSIC, getContext().getString(R.string.header_music), BrowseSection.TYPE_ROW, R.drawable.icon_music));
        mSectionsMapping.put(MediaGroup.TYPE_CHANNEL_UPLOADS, new BrowseSection(MediaGroup.TYPE_CHANNEL_UPLOADS, getContext().getString(R.string.header_channels), uploadsType, R.drawable.icon_channels, false));
        mSectionsMapping.put(MediaGroup.TYPE_SUBSCRIPTIONS, new BrowseSection(MediaGroup.TYPE_SUBSCRIPTIONS, getContext().getString(R.string.header_subscriptions), BrowseSection.TYPE_GRID, R.drawable.icon_subscriptions, false));
        mSectionsMapping.put(MediaGroup.TYPE_HISTORY, new BrowseSection(MediaGroup.TYPE_HISTORY, getContext().getString(R.string.header_history), BrowseSection.TYPE_GRID, R.drawable.icon_history, true));
        if (VotOnboardingHelper.isStvot(getContext())) {
            mSectionsMapping.put(TYPE_DOWNLOADED, new BrowseSection(TYPE_DOWNLOADED, getContext().getString(R.string.header_downloaded_videos), BrowseSection.TYPE_GRID, R.drawable.icon_download, false));
        }
        mSectionsMapping.put(MediaGroup.TYPE_BLOCKED_CHANNELS,
                new BrowseSection(MediaGroup.TYPE_BLOCKED_CHANNELS, getContext().getString(R.string.header_blocked_channels), BrowseSection.TYPE_GRID, R.drawable.icon_blocked_channels, false));
        mSectionsMapping.put(MediaGroup.TYPE_USER_PLAYLISTS, new BrowseSection(MediaGroup.TYPE_USER_PLAYLISTS, getContext().getString(R.string.header_playlists), BrowseSection.TYPE_ROW, R.drawable.icon_playlist, false));
        mSectionsMapping.put(MediaGroup.TYPE_NOTIFICATIONS, new BrowseSection(MediaGroup.TYPE_NOTIFICATIONS, getContext().getString(R.string.header_notifications), BrowseSection.TYPE_GRID, R.drawable.icon_notification, false));
        mSectionsMapping.put(MediaGroup.TYPE_PLAYBACK_QUEUE, new BrowseSection(MediaGroup.TYPE_PLAYBACK_QUEUE, getContext().getString(R.string.playback_queue_category_title), BrowseSection.TYPE_GRID, R.drawable.icon_queue, false));

        if (getSidebarService().isSettingsSectionEnabled()) {
            mSectionsMapping.put(MediaGroup.TYPE_SETTINGS, new BrowseSection(MediaGroup.TYPE_SETTINGS, getContext().getString(R.string.header_settings), BrowseSection.TYPE_SETTINGS_GRID, R.drawable.icon_settings));
        }
    }

    private void initRowAndGridMapping() {
        mRowMapping.put(MediaGroup.TYPE_HOME, getContentService().getHomeObserve());
        mRowMapping.put(MediaGroup.TYPE_TRENDING, getContentService().getTrendingObserve());
        mRowMapping.put(MediaGroup.TYPE_KIDS_HOME, getContentService().getKidsHomeObserve());
        mRowMapping.put(MediaGroup.TYPE_SPORTS, getContentService().getSportsObserve());
        mRowMapping.put(MediaGroup.TYPE_LIVE, getContentService().getLiveObserve());
        mRowMapping.put(MediaGroup.TYPE_NEWS, getContentService().getNewsObserve());
        mRowMapping.put(MediaGroup.TYPE_MUSIC, getContentService().getMusicObserve());
        mRowMapping.put(MediaGroup.TYPE_GAMING, getContentService().getGamingObserve());
        mRowMapping.put(MediaGroup.TYPE_USER_PLAYLISTS, getContentService().getPlaylistRowsObserve());

        mGridMapping.put(MediaGroup.TYPE_SHORTS, getContentService().getShortsObserve());
        mGridMapping.put(MediaGroup.TYPE_SUBSCRIPTIONS, getContentService().getSubscriptionsObserve());
        mGridMapping.put(MediaGroup.TYPE_HISTORY, getContentService().getHistoryObserve());
        updateChannelSorting();
        mGridMapping.put(MediaGroup.TYPE_NOTIFICATIONS, getNotificationsService().getNotificationItemsObserve());
        mGridMapping.put(MediaGroup.TYPE_MY_VIDEOS, getContentService().getMyVideosObserve());
    }

    private void initPinnedSections() {
        mSections.clear();

        Collection<Video> pinnedItems = getSidebarService().getPinnedItems();

        for (Video item : pinnedItems) {
            if (item != null) {
                if (item.sectionId == -1) { // pinned channel or playlist
                    BrowseSection section = createPinnedSection(item);
                    mSections.add(section);
                } else {
                    BrowseSection section = mSectionsMapping.get(item.sectionId);

                    if (section != null) {
                        mSections.add(section);
                    }
                }
            }
        }
    }

    private void initPinnedCallbacks() {
        Collection<Video> pinnedItems = getSidebarService().getPinnedItems();

        for (Video item : pinnedItems) {
            if (item != null && item.sectionId == -1) {
                createPinnedMapping(item);
            }
        }
    }

    private void initSettingsGridMapping() {
        mSettingsGridMapping.put(MediaGroup.TYPE_SETTINGS, () -> mDataSourcePresenter.getSettingItems(getContext()));
    }

    private void initLocalGridMapping() {
        mLocalGridMappings.put(MediaGroup.TYPE_PLAYBACK_QUEUE, () -> Playlist.instance().getAllReversed());
        mLocalGridMappings.put(MediaGroup.TYPE_BLOCKED_CHANNELS, this::getBlockedChannels);
        if (VotOnboardingHelper.isStvot(getContext())) {
            mLocalGridMappings.put(TYPE_DOWNLOADED, this::getDownloadedVideos);
        }
    }

    private List<Video> getDownloadedVideos() {
        if (!VotOnboardingHelper.isStvot(getContext())) {
            return Collections.emptyList();
        }

        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(getContext());
        List<com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob> jobs =
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadUiMapper.INSTANCE.sorted(coordinator.getAllJobs());

        List<Video> videos = new ArrayList<>();

        for (com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job : jobs) {
            boolean isMissing = job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.COMPLETED
                    && !coordinator.isPublishedFileAvailable(job);
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadListItem item =
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadUiMapper.INSTANCE.toItem(job, isMissing);

            Video video = new Video();
            video.id = job.getDownloadId().hashCode();
            video.videoId = job.getRequest().getVideoId();
            video.title = job.getRequest().getVideoTitle();
            video.cardImageUrl = "https://i.ytimg.com/vi/" + job.getRequest().getVideoId() + "/hqdefault.jpg";
            video.badge = item.getActualQuality() != null ? item.getActualQuality() : job.getRequest().getQualityPreference().getLabel();
            video.isLocal = true;
            video.mediaUrl = job.getPublishedUri();
            video.translationState = job.getTranslationState().name();
            video.setDurationMs(job.getDurationMs());

            String detail;
            if (isMissing) {
                detail = "Файл удалён";
                video.percentWatched = 0;
            } else if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.COMPLETED) {
                long fileSize = coordinator.getStorage().getPublishedFileSize(job.getPublishedUri());
                String sizeStr = com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadSizeFormatter.formatBytes(fileSize);
                boolean hasTranslation = job.getTranslationState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadTranslationState.DOWNLOADED_TRANSLATED;
                String transStr = hasTranslation ? "Перевод" : "Скачано";
                detail = sizeStr + " • " + transStr;
                video.percentWatched = 0;
            } else if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.FAILED) {
                String errorReason = com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadUiMapper.INSTANCE.error(job.getErrorCode());
                detail = "Ошибка загрузки · " + errorReason;
                video.percentWatched = 0;
            } else if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.CANCELLED) {
                detail = "Отменено";
                video.percentWatched = 0;
            } else if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.IDLE) {
                detail = "В очереди";
                video.percentWatched = 0;
            } else if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.MUXING ||
                    job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.READY_FOR_MUX ||
                    job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.MUXED ||
                    job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.PUBLISHING) {
                detail = item.getPercent() != null ? "Обработка… " + item.getPercent() + "%" : "Обработка…";
                video.percentWatched = item.getPercent() != null ? item.getPercent() : 99;
            } else if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.DOWNLOADING_VIDEO ||
                    job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.DOWNLOADING_ORIGINAL_AUDIO ||
                    job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.DOWNLOADING_TRANSLATED_AUDIO) {
                detail = com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadSizeFormatter.formatActiveProgress(
                        item.getDownloadedBytes(), item.getTotalBytes(), item.getPercent());
                video.percentWatched = item.getPercent() != null ? item.getPercent() : 1;
            } else if (item.getPercent() != null) {
                detail = item.getStage() + " · " + item.getPercent() + "%";
                video.percentWatched = item.getPercent();
            } else {
                detail = item.getStage();
                video.percentWatched = 1;
            }

            video.secondTitle = detail;
            video.author = detail;
            videos.add(video);
        }

        if (videos.isEmpty()) {
            Video empty = new Video();
            empty.id = -1001;
            empty.title = getContext().getString(R.string.vox_download_empty_title);
            empty.secondTitle = getContext().getString(R.string.vox_download_empty_hint);
            empty.isLocal = false;
            videos.add(empty);
        }

        return videos;
    }

    private List<Video> getBlockedChannels() {
        BlockedChannelData blockedChannelData = BlockedChannelData.instance(getContext());
        List<Video> videos = new ArrayList<>();

        for (Pair<String, String> entry : blockedChannelData.getChannelIdsWithNames()) {
            Video video = new Video();
            video.channelId = entry.first;
            video.title = entry.second;
            videos.add(video);
        }

        return videos;
    }

    public void updateSections() {
        if (getView() == null) {
            return;
        }

        initPinnedData();

        refreshSections();
    }

    private void refreshSections() {
        if (getView() == null) {
            return;
        }

        // clean up (profile changed etc)
        getView().removeAllSections();

        int bootSectionId = getSidebarService().getBootSectionId();

        // Empty Home on first run fix. Switch to something non-empty.
        if (!getSignInService().isSigned() && VideoStateService.instance(getContext()).isEmpty()) {
            bootSectionId = MediaGroup.TYPE_MUSIC;
        }

        int index = 0;

        for (BrowseSection section : mErrorSections) {
            getView().addSection(index++, section);
        }

        for (BrowseSection section : mSections) { // contains sections and pinned items!
            if (section.getId() == MediaGroup.TYPE_SETTINGS) {
                section.setEnabled(true);
            }

            if (section.isEnabled()) {
                if (section.getId() == bootSectionId) {
                    mBootSectionIndex = index;
                }
                getView().addSection(index++, section);
            } else {
                getView().removeSection(section);
            }
        }

        // Refresh and restore last focus
        int selectedSectionIndex = findSectionIndex(mCurrentSection != null ? mCurrentSection.getId() : -1);
        getView().selectSection(selectedSectionIndex != -1 ? selectedSectionIndex : mBootSectionIndex, false);
    }

    private void initPinnedData() {
        initPinnedSections();
        initPinnedCallbacks();
        initPasswordSection();
    }

    private void sortSections() {
        // NOTE: Comparator.comparingInt API >= 24
        Collections.sort(mSections, (o1, o2) -> {
            return getSidebarService().getSectionIndex(o1.getId()) - getSidebarService().getSectionIndex(o2.getId());
        });
    }

    public void updateChannelSorting() {
        int sortingType = getMainUIData().getChannelCategorySorting();

        Observable<MediaGroup> observable;
        switch (sortingType) {
            case MainUIData.CHANNEL_SORTING_NAME2:
            case MainUIData.CHANNEL_SORTING_NAME:
                observable = getContentService().getSubscribedChannelsByNameObserve();
                break;
            case MainUIData.CHANNEL_SORTING_NEW_CONTENT:
                observable = getContentService().getSubscribedChannelsByNewContentObserve();
                break;
            case MainUIData.CHANNEL_SORTING_LAST_VIEWED:
                observable = getContentService().getSubscribedChannelsByLastViewedObserve();
                break;
            case MainUIData.CHANNEL_SORTING_DEFAULT:
            default:
                observable = getContentService().getSubscribedChannelsObserve();
                break;
        }

        mGridMapping.put(MediaGroup.TYPE_CHANNEL_UPLOADS, wrapChannelGroupFilter(observable));
        updateChannelSectionTitle();
    }

    private Observable<MediaGroup> wrapChannelGroupFilter(Observable<MediaGroup> source) {
        if (source == null) {
            return null;
        }
        return source.map(this::filterChannelMediaGroup);
    }

    private MediaGroup filterChannelMediaGroup(MediaGroup group) {
        if (group == null || group.getMediaItems() == null) {
            return group;
        }
        VoxChannelGroupManager manager = VoxChannelGroupManager.instance(getContext());
        String selectedGroupId = manager.getSelectedGroupId();
        if (selectedGroupId == null) {
            return group;
        }

        List<String> orderedIds = manager.getOrderedChannelIdsInGroup(selectedGroupId);
        if (orderedIds == null || orderedIds.isEmpty()) {
            return new VoxFilteredMediaGroup(group, Collections.emptyList());
        }

        Set<String> channelIds = new java.util.HashSet<>(orderedIds);
        Map<String, Integer> orderIndexMap = new HashMap<>();
        for (int i = 0; i < orderedIds.size(); i++) {
            orderIndexMap.put(orderedIds.get(i), i);
        }

        List<MediaItem> filtered = new ArrayList<>();
        for (MediaItem item : group.getMediaItems()) {
            if (item == null) {
                continue;
            }
            String id = item.getChannelId();
            String title = item.getTitle();
            String author = item.getAuthor();
            if ((id != null && channelIds.contains(id)) ||
                (title != null && channelIds.contains(title)) ||
                (author != null && channelIds.contains(author))) {
                filtered.add(item);
            }
        }

        // Строго сохраняем заданный пользователем порядок каналов в группе
        Collections.sort(filtered, (a, b) -> {
            int idxA = getChannelOrderIndex(a, orderIndexMap);
            int idxB = getChannelOrderIndex(b, orderIndexMap);
            return Integer.compare(idxA, idxB);
        });

        return new VoxFilteredMediaGroup(group, filtered);
    }

    private int getChannelOrderIndex(MediaItem item, Map<String, Integer> orderIndexMap) {
        if (item == null) return Integer.MAX_VALUE;
        String id = item.getChannelId();
        if (id != null && orderIndexMap.containsKey(id)) {
            return orderIndexMap.get(id);
        }
        String title = item.getTitle();
        if (title != null && orderIndexMap.containsKey(title)) {
            return orderIndexMap.get(title);
        }
        String author = item.getAuthor();
        if (author != null && orderIndexMap.containsKey(author)) {
            return orderIndexMap.get(author);
        }
        return Integer.MAX_VALUE;
    }

    public void updateChannelSectionTitle() {
        BrowseSection section = findSectionById(MediaGroup.TYPE_CHANNEL_UPLOADS);
        if (section != null) {
            VoxChannelGroup group = VoxChannelGroupManager.instance(getContext()).getSelectedGroup();
            if (group != null) {
                section.setTitle(getContext().getString(R.string.header_channels) + " • " + group.getName());
            } else {
                section.setTitle(getContext().getString(R.string.header_channels));
            }
            BrowseSection mapped = mSectionsMapping.get(MediaGroup.TYPE_CHANNEL_UPLOADS);
            if (mapped != null) {
                mapped.setTitle(section.getTitle());
            }
        }
    }

    public void refreshCurrentSection() {
        updateCurrentSection();
    }

    public void updatePlaylistsStyle() {
        int playlistsStyle = getMainUIData().getPlaylistsStyle();

        switch (playlistsStyle) {
            case MainUIData.PLAYLISTS_STYLE_GRID:
                mRowMapping.remove(MediaGroup.TYPE_USER_PLAYLISTS);
                mGridMapping.put(MediaGroup.TYPE_USER_PLAYLISTS, getContentService().getPlaylistsObserve());
                updateCategoryType(MediaGroup.TYPE_USER_PLAYLISTS, BrowseSection.TYPE_GRID);
                break;
            case MainUIData.PLAYLISTS_STYLE_ROWS:
                mGridMapping.remove(MediaGroup.TYPE_USER_PLAYLISTS);
                mRowMapping.put(MediaGroup.TYPE_USER_PLAYLISTS, getContentService().getPlaylistRowsObserve());
                updateCategoryType(MediaGroup.TYPE_USER_PLAYLISTS, BrowseSection.TYPE_ROW);
                break;
        }
    }

    private void updateCategoryType(int categoryId, int categoryType) {
        if (categoryType == -1 || categoryId == -1 || mSections == null) {
            return;
        }

        BrowseSection section = mSectionsMapping.get(categoryId);

        if (section != null) {
            section.setType(categoryType);
        }

        for (BrowseSection category : mSections) {
            if (category.getId() == categoryId) {
                category.setType(categoryType);
                break;
            }
        }
    }

    @Override
    public void onViewDestroyed() {
        super.onViewDestroyed();
        disposeActions();
        saveSelectedItems();
        VotOnboardingHelper.dismiss();
        try {
            VoxChannelGroupManager.instance(getContext()).removeListener(this);
        } catch (Exception ignored) {}
    }

    @Override
    public void onGroupsChanged() {
        VoxChannelGroupManager manager = VoxChannelGroupManager.instance(getContext());
        if (manager.getSelectedGroupId() != null) {
            updateChannelSorting();
            refreshCurrentSection();
        }
    }

    @Override
    public void onVideoItemSelected(Video item) {
        if (getView() == null) {
            return;
        }

        if (belongsToChannelUploadsMultiGrid(item)) {
            if (getMainUIData().isUploadsAutoLoadEnabled()) {
                updateChannelUploadsMultiGrid(item);
            } else {
                updateChannelUploadsMultiGrid(null); // clear
            }
        }

        mCurrentVideo = item;
        if (!isDownloadedSection() && item != null && !item.isLocal && !item.isLive && item.videoId != null) {
            com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver
                    .instance().prefetchOnFocusDebounced(getContext(), item.videoId, 120L);
        } else {
            com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver
                    .instance().cancelPendingDebounce();
        }
    }

    @Override
    public void onVideoItemClicked(Video item) {
        if (getContext() == null) {
            return;
        }

        if (isDownloadedSection()) {
            com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver
                    .instance().cancelPendingDebounce();
            onDownloadedItemClicked(item);
            return;
        }

        if (item != null && !item.isLocal && !item.isLive && item.videoId != null) {
            com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver resolver =
                    com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver.instance();
            resolver.prefetchIfEnabled(resolver.resolveScope(getContext(), item.videoId));
        }

        // Check that channels new look enabled and we're on the first columnAdd commentMore actions
        if (belongsToChannelUploadsMultiGrid(item)) {
            if (getMainUIData().isUploadsAutoLoadEnabled()) {
                VideoActionPresenter.instance(getContext()).apply(item);
            } else {
                updateChannelUploadsMultiGrid(item);
            }
        } else {
            VideoActionPresenter.instance(getContext()).apply(item);
        }
    }

    @Override
    public void onVideoItemLongClicked(Video item) {
        if (getContext() == null) {
            return;
        }

        if (isDownloadedSection()) {
            showDownloadedItemActions(item);
            return;
        }

        if (belongsToChannelUploads(item)) { // We need to be sure we exactly on Channels section
            ChannelUploadsMenuPresenter.instance(getContext()).showMenu(item, (videoItem, action) -> {
                if (action == VideoMenuCallback.ACTION_UNSUBSCRIBE || action == VideoMenuCallback.ACTION_REMOVE_FROM_GROUP) { // works with any uploads section look
                    removeItem(item);
                }
            });
        } else {
            VideoMenuPresenter.instance(getContext()).showMenu(item, (videoItem, action) -> {
                if (action == VideoMenuCallback.ACTION_REMOVE ||
                    action == VideoMenuCallback.ACTION_REMOVE_FROM_PLAYLIST ||
                    (action == VideoMenuCallback.ACTION_REMOVE_FROM_QUEUE && isPlaybackQueueSection())) {
                    removeItem(videoItem);
                } else if (action == VideoMenuCallback.ACTION_UNSUBSCRIBE && isMultiGridChannelUploadsSection()) {
                    removeItem(mCurrentVideo);
                    VideoMenuPresenter.instance(getContext()).closeDialog();
                } else if (action == VideoMenuCallback.ACTION_UNSUBSCRIBE && isSubscriptionsSection()) {
                    removeItemAuthor(videoItem);
                    VideoMenuPresenter.instance(getContext()).closeDialog();
                } else if (action == VideoMenuCallback.ACTION_REMOVE_AUTHOR) {
                    removeItemAuthor(videoItem);
                }
            });
        }
    }

    public boolean isDownloadedSection() {
        return mCurrentSection != null && mCurrentSection.getId() == TYPE_DOWNLOADED;
    }

    private void onDownloadedItemClicked(Video item) {
        if (item == null || getContext() == null) {
            return;
        }

        if (item.getId() == -1001) {
            MessageHelpers.showMessage(getContext(), R.string.vox_download_empty_hint);
            return;
        }

        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(getContext());
        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job =
                item.videoId != null ? coordinator.findCompletedJob(item.videoId) : null;

        if (job != null && coordinator.isPublishedFileAvailable(job)) {
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxLocalPlayerHelper.playJob(getContext(), job);
        } else {
            showDownloadedItemActions(item);
        }
    }

    private void showDownloadedItemActions(Video item) {
        if (item == null || getContext() == null) {
            return;
        }

        if (item.getId() == -1001) {
            MessageHelpers.showMessage(getContext(), R.string.vox_download_empty_hint);
            return;
        }

        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(getContext());
        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job =
                item.videoId != null ? coordinator.findJobByVideoId(item.videoId) : null;

        if (job == null) {
            refresh(false);
            return;
        }

        com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter presenter =
                com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter.instance(getContext());
        List<com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem> options = new ArrayList<>();

        boolean isMissing = job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.COMPLETED
                && !coordinator.isPublishedFileAvailable(job);

        if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.COMPLETED && !isMissing) {
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_open_local),
                    opt -> {
                        presenter.closeDialog();
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxLocalPlayerHelper.playJob(getContext(), job);
                    }
            ));
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_redownload),
                    opt -> {
                        presenter.closeDialog();
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadDialogHelper.showDownloadOptionsDialog(getContext(), item);
                    }
            ));
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_delete),
                    opt -> confirmDeleteDownload(job.getDownloadId(), item.getTitle())
            ));
        } else if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.PAUSED) {
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_state_paused),
                    opt -> {
                        presenter.closeDialog();
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadService.resume(getContext(), job.getDownloadId());
                        refresh(false);
                    }
            ));
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_delete),
                    opt -> confirmDeleteDownload(job.getDownloadId(), item.getTitle())
            ));
        } else if (job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.FAILED
                || job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.CANCELLED) {
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_retry),
                    opt -> {
                        presenter.closeDialog();
                        coordinator.deleteDownload(job.getDownloadId());
                        String newId = coordinator.startDownload(new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadRequest(
                                java.util.UUID.randomUUID().toString(),
                                job.getRequest().getVideoId(),
                                job.getRequest().getVideoTitle(),
                                job.getRequest().getQualityPreference(),
                                job.getRequest().getTranslationMode(),
                                System.currentTimeMillis()
                        ));
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadService.start(getContext(), newId);
                        refresh(false);
                    }
            ));
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_delete),
                    opt -> {
                        coordinator.deleteDownload(job.getDownloadId());
                        presenter.closeDialog();
                        refresh(false);
                    }
            ));
        } else {
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_stage_resolving),
                    opt -> {
                        presenter.closeDialog();
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadDialogHelper.showProgressDialog(getContext(), job.getDownloadId());
                    }
            ));
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_cancel_job),
                    opt -> {
                        presenter.closeDialog();
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadService.cancel(getContext(), job.getDownloadId());
                        refresh(false);
                    }
            ));
        }

        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorageSummary stats =
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorageStats.INSTANCE.collect(
                        getContext().getApplicationContext(),
                        new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage(getContext().getApplicationContext()),
                        coordinator.getAllJobs()
                );
        String storageText = getContext().getString(R.string.vox_download_storage_summary,
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadUiMapper.INSTANCE.formatSize(stats.getUsedBytes()),
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadUiMapper.INSTANCE.formatSize(stats.getFreeBytes()));
        options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(storageText, opt -> {}));

        List<com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob> allJobs = coordinator.getAllJobs();
        if (allJobs.size() > 1) {
            options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                    getContext().getString(R.string.vox_download_delete_all),
                    opt -> confirmDeleteAllDownloads(allJobs.size(), stats.getUsedBytes())
            ));
        }

        presenter.appendStringsCategory(item.getTitle(), options);
        presenter.showDialog(item.getTitle());
    }

    private void confirmDeleteDownload(String downloadId, String title) {
        com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter presenter =
                com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter.instance(getContext());
        List<com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem> options = new ArrayList<>();
        options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                getContext().getString(R.string.vox_download_delete),
                opt -> {
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(getContext()).deleteDownload(downloadId);
                    presenter.closeDialog();
                    refresh(false);
                }
        ));
        options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                getContext().getString(R.string.cancel_dialog),
                opt -> presenter.closeDialog()
        ));
        String dialogTitle = getContext().getString(R.string.vox_download_delete_confirm_title);
        presenter.appendStringsCategory(dialogTitle, options);
        presenter.showDialog(dialogTitle);
    }

    private void confirmDeleteAllDownloads(int count, long usedBytes) {
        com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter presenter =
                com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter.instance(getContext());
        List<com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem> options = new ArrayList<>();
        String sizeStr = com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadUiMapper.INSTANCE.formatSize(usedBytes);
        options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                getContext().getString(R.string.vox_download_delete),
                opt -> {
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(getContext());
                    for (com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job : coordinator.getAllJobs()) {
                        coordinator.deleteDownload(job.getDownloadId());
                    }
                    presenter.closeDialog();
                    refresh(false);
                }
        ));
        options.add(com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem.from(
                getContext().getString(R.string.cancel_dialog),
                opt -> presenter.closeDialog()
        ));
        String dialogTitle = getContext().getString(R.string.vox_download_delete_all_confirm, count, sizeStr);
        presenter.appendStringsCategory(dialogTitle, options);
        presenter.showDialog(dialogTitle);
    }

    @Override
    public void onScrollEnd(Video item) {
        if (item == null) {
            Log.e(TAG, "Can't scroll. Video is null.");
            return;
        }

        VideoGroup group = item.getGroup();

        continueGroup(group);
    }

    @Override
    public void onSectionFocused(int sectionId) {
        saveSelectedItems(); // save previous state
        mCurrentSection = findSectionById(sectionId);
        mCurrentVideo = null; // fast scroll through the sections (fix empty selected item)
        updateCurrentSection();
        restoreSelectedItems(); // Don't place anywhere else
    }

    @Override
    public void onSectionLongPressed(int sectionId) {
        SectionMenuPresenter.instance(getContext()).showMenu(findSectionById(sectionId));
    }

    @Override
    public boolean hasPendingActions() {
        return RxHelper.isAnyActionRunning(mActions);
    }

    public boolean isItemPinned(Video item) {
        Collection<Video> items = getSidebarService().getPinnedItems();

        return items.contains(item);
    }

    public void moveSectionUp(BrowseSection section) {
        mCurrentSection = section; // move current focus
        getSidebarService().moveSectionUp(section.getId());
        updateSections();
    }

    public void moveSectionDown(BrowseSection section) {
        mCurrentSection = section; // move current focus
        getSidebarService().moveSectionDown(section.getId());
        updateSections();
    }

    public void renameSection(BrowseSection section) {
        mCurrentSection = section; // move current focus
        getSidebarService().renameSection(section.getId(), section.getTitle());
        updateSections();
    }

    public void renameSection(Video section) {
        getSidebarService().renameSection(section.getId(), section.getTitle());
        updateSections();
    }

    public void enableAllSections(boolean enable) {
        enableSection(MediaGroup.TYPE_HISTORY, enable);
        enableSection(MediaGroup.TYPE_USER_PLAYLISTS, enable);
        enableSection(MediaGroup.TYPE_SUBSCRIPTIONS, enable);
        enableSection(MediaGroup.TYPE_CHANNEL_UPLOADS, enable);
        enableSection(MediaGroup.TYPE_GAMING, enable);
        enableSection(MediaGroup.TYPE_MUSIC, enable);
        enableSection(MediaGroup.TYPE_NEWS, enable);
        enableSection(MediaGroup.TYPE_HOME, enable);
        enableSection(MediaGroup.TYPE_TRENDING, enable);
        enableSection(MediaGroup.TYPE_SHORTS, enable);
    }

    public void enableSection(int sectionId, boolean enable) {
        getSidebarService().enableSection(sectionId, enable);

        if (!enable && mCurrentSection != null && mCurrentSection.getId() == sectionId) {
            mCurrentSection = findNearestSection(sectionId);
        }

        updateSections();
    }

    public void pinItem(Video item) {
        if (getView() == null) {
            return;
        }

        int idx = getSidebarService().addPinnedItem(item);

        createPinnedMapping(item);

        BrowseSection newSection = createPinnedSection(item);
        if (!mSections.contains(newSection)) {
            if (idx != -1) {
                mSections.add(idx, newSection);
            } else {
                mSections.add(newSection);
            }
        }
        getView().addSection(idx, newSection);
    }

    public void pinItem(String title, int resId, ErrorFragmentData data) {
        if (getView() == null) {
            return;
        }

        BrowseSection newSection = new BrowseSection(title.hashCode(), title, BrowseSection.TYPE_ERROR, resId, false, data);
        Helpers.removeIf(mErrorSections, section -> title.equals(section.getTitle()) || (section.getTitle() == null && section.getId() == newSection.getId()));
        mErrorSections.add(newSection);
        getView().addSection(0, newSection);
    }

    private void appendToSections(String title, int resId, ErrorFragmentData data) {
        int id = title.hashCode();
        Helpers.removeIf(mSections, section -> title.equals(section.getTitle()) || (section.getTitle() == null && section.getId() == id));
        mSections.add(new BrowseSection(id, title, BrowseSection.TYPE_ERROR, resId, false, data));
    }

    public void unpinItem(String title) {
        if (title == null) {
            return;
        }

        int sectionId = title.hashCode();
        BrowseSection target;
        do {
            target = null;
            for (BrowseSection section : mErrorSections) {
                if (title.equals(section.getTitle()) || (section.getTitle() == null && section.getId() == sectionId)) {
                    target = section;
                    break;
                }
            }
            if (target != null) {
                mErrorSections.remove(target);
                if (getView() != null) {
                    getView().removeSection(target);
                }
            }
        } while (target != null);
    }

    public void unpinItem(Video item) {
        getSidebarService().removePinnedItem(item);
        getGeneralData().removeSelectedItem(item.getId());

        BrowseSection section = null;

        for (BrowseSection cat : mSections) {
            if (cat.getId() == item.getId()) {
                section = cat;
                break;
            }
        }

        mGridMapping.remove(item.getId());

        if (getView() != null) {
            getView().removeSection(section);
        }
    }

    public void refresh() {
        refresh(true);
    }

    public void refresh(boolean focusOnContent) {
        updateCurrentSection();
        if (focusOnContent && getView() != null) {
            getView().focusOnContent();
        }
    }

    private void updateRefreshTime() {
        mLastUpdateTimeMs = System.currentTimeMillis();
    }

    private void updateCurrentSection() {
        disposeActions();

        if (getView() == null || mCurrentSection == null) {
            return;
        }

        Log.d(TAG, "Update section %s", mCurrentSection.getTitle());
        updateSection(mCurrentSection);
    }

    private void updateSection(BrowseSection section) {
        switch (section.getType()) {
            case BrowseSection.TYPE_GRID:
            case BrowseSection.TYPE_SHORTS_GRID:
                if (mGridMapping.containsKey(section.getId())) {
                    Observable<MediaGroup> group = mGridMapping.get(section.getId());
                    updateVideoGrid(section, group, section.isAuthOnly());
                } else if (mLocalGridMappings.containsKey(section.getId())) {
                    Callable<List<Video>> localVideos = mLocalGridMappings.get(section.getId());
                    updateLocalGrid(section, localVideos);
                }
                break;
            case BrowseSection.TYPE_ROW:
                Observable<List<MediaGroup>> groups = mRowMapping.get(section.getId());
                updateVideoRows(section, groups, section.isAuthOnly());
                break;
            case BrowseSection.TYPE_SETTINGS_GRID:
                Callable<List<SettingsItem>> items = mSettingsGridMapping.get(section.getId());
                updateSettingsGrid(section, items);
                break;
            case BrowseSection.TYPE_MULTI_GRID:
                Observable<MediaGroup> group2 = mGridMapping.get(section.getId());
                updateVideoGrid(section, group2, 0, section.isAuthOnly());
                break;
            case BrowseSection.TYPE_ERROR:
                getView().showProgressBar(false);
                break;
        }

        updateRefreshTime();
    }

    private void updateSettingsGrid(BrowseSection section, Callable<List<SettingsItem>> items) {
        getView().updateSection(SettingsGroup.from(Helpers.get(items), section));
        getView().showProgressBar(false);
    }

    private void updateLocalGrid(BrowseSection section, Callable<List<Video>> items) {
        VideoGroup videoGroup = VideoGroup.from(Helpers.get(items), section);
        videoGroup.setAction(VideoGroup.ACTION_REPLACE);
        videoGroup.setId(videoGroup.hashCode());
        videoGroup.setTitle(section.getTitle());
        getView().updateSection(videoGroup);
        getView().showProgressBar(false);
    }

    public void showDebugSyntheticTile(Video tile) {
        if (tile == null || getView() == null) {
            return;
        }
        BrowseSection section = getCurrentSection();
        if (section == null) {
            section = new BrowseSection(0, "VOX QA", BrowseSection.TYPE_GRID, 0);
        }
        VideoGroup videoGroup = VideoGroup.from(Collections.singletonList(tile), section);
        videoGroup.setAction(VideoGroup.ACTION_REPLACE);
        videoGroup.setId(videoGroup.hashCode());
        videoGroup.setTitle(section.getTitle());
        getView().updateSection(videoGroup);
        getView().showProgressBar(false);
        getView().focusOnContent();
    }

    private void updateVideoRows(BrowseSection section, Observable<List<MediaGroup>> groups, boolean authCheck) {
        Log.d(TAG, "loadRowsHeader: Start loading section: " + section.getTitle());

        authCheck(authCheck, () -> updateVideoRows(section, groups));
    }

    private void updateVideoGrid(BrowseSection section, Observable<MediaGroup> group, boolean authCheck) {
        updateVideoGrid(section, group, -1, authCheck);
    }

    private void updateVideoGrid(BrowseSection section, Observable<MediaGroup> group, int column, boolean authCheck) {
        Log.d(TAG, "loadMultiGridHeader: Start loading section: " + section.getTitle());

        authCheck(authCheck, () -> updateVideoGrid(section, group, column));
    }

    private void updateVideoRows(BrowseSection section, Observable<List<MediaGroup>> groups) {
        Log.d(TAG, "updateRowsHeader: Start loading section: " + section.getTitle());

        disposeActions();

        if (getView() == null) {
            Log.e(TAG, "Browse view has been unloaded from the memory. Low RAM?");
            getViewManager().startView(BrowseView.class);
            return;
        }
        
        getView().showProgressBar(true);

        VideoGroup firstGroup = VideoGroup.from(section);
        firstGroup.setAction(VideoGroup.ACTION_REPLACE);
        getView().updateSection(firstGroup);

        if (groups == null) {
            // No group. Maybe just clear.
            getView().showProgressBar(false);
            return;
        }

        AtomicInteger groupIndex = new AtomicInteger(-1);

        Disposable updateAction = groups
                .subscribe(
                        mediaGroups -> {
                            getView().showProgressBar(false);

                            filterHomeIfNeeded(mediaGroups);

                            for (MediaGroup mediaGroup : mediaGroups) {
                                if (mediaGroup.isEmpty()) {
                                    Log.e(TAG, "loadRowsHeader: MediaGroup is empty. Group Name: " + mediaGroup.getTitle());
                                    continue;
                                }

                                VideoGroup videoGroup = VideoGroup.from(mediaGroup, section, groupIndex.incrementAndGet());

                                if (TextUtils.isEmpty(videoGroup.getTitle())) {
                                    videoGroup.setTitle(getContext().getString(R.string.suggestions));
                                }

                                getView().updateSection(videoGroup);
                                mBrowseProcessor.process(videoGroup);

                                continueGroupIfNeeded(videoGroup, false);
                            }
                        },
                        error -> {
                            Log.e(TAG, "updateRowsHeader error: %s", error.getMessage());
                            handleLoadError(error);
                        }, () -> handleLoadError(null));

        mActions.add(updateAction);
    }

    private void updateVideoGrid(BrowseSection section, Observable<MediaGroup> group, int column) {
        disposeActions();

        if (getView() == null) {
            Log.e(TAG, "Browse view has been unloaded from the memory. Low RAM?");
            getViewManager().startView(BrowseView.class);
            return;
        }

        Log.d(TAG, "updateGridHeader: Start loading section: " + section.getTitle());

        getView().showProgressBar(true);

        // Stay on the same group in case of multiple subscribe calls
        VideoGroup baseGroup = VideoGroup.from(section, column);
        baseGroup.setAction(VideoGroup.ACTION_REPLACE);
        getView().updateSection(baseGroup);

        if (group == null) {
            // No group. Maybe just clear.
            getView().showProgressBar(false);
            return;
        }

        Disposable updateAction = group
                .subscribe(
                        mediaGroup -> {
                            getView().showProgressBar(false);

                            if (getView() == null) {
                                Log.e(TAG, "Browse view has been unloaded from the memory. Low RAM?");
                                getViewManager().startView(BrowseView.class);
                                return;
                            }

                            VideoGroup videoGroup = VideoGroup.from(baseGroup, mediaGroup);
                            appendLocalHistory(videoGroup);
                            getView().updateSection(videoGroup);
                            mBrowseProcessor.process(videoGroup);

                            continueGroupIfNeeded(videoGroup);
                        },
                        error -> {
                            Log.e(TAG, "updateGridHeader error: %s", error.getMessage());
                            handleLoadError(error);
                        }, () -> handleLoadError(null));

        mActions.add(updateAction);
    }

    private void continueGroup(VideoGroup group) {
        continueGroup(group, true);
    }

    private void continueGroup(VideoGroup group, boolean showLoading) {
        if (getView() == null) {
            Log.e(TAG, "Can't continue group. The view is null.");
            return;
        }

        if (group == null) {
            Log.e(TAG, "Can't continue group. The group is null.");
            return;
        }

        if (getCurrentSection() != null && mLocalGridMappings.containsKey(getCurrentSection().getId())) {
            Log.d(TAG, "Local grid section doesn't assume a continuation...");
            return;
        }

        Log.d(TAG, "continueGroup: start continue group: " + group.getTitle());

        // Small amount of items == small load time. Loading bar are useless?
        if (showLoading) {
            getView().showProgressBar(true);
        }

        MediaGroup mediaGroup = group.getMediaGroup();

        Observable<MediaGroup> continuation;

        //if (mediaGroup.getType() == MediaGroup.TYPE_SUGGESTIONS) { // Pinned playlist
        //    continuation = mItemService.continueGroupObserve(mediaGroup);
        //} else {
        //    continuation = getContentService().continueGroupObserve(mediaGroup);
        //}

        continuation = getContentService().continueGroupObserve(mediaGroup);

        Disposable continueAction = continuation
                .subscribe(
                        continueGroup -> {
                            getView().showProgressBar(false);

                            VideoGroup videoGroup = VideoGroup.from(group, continueGroup);
                            getView().updateSection(videoGroup);
                            mBrowseProcessor.process(videoGroup);

                            continueGroupIfNeeded(videoGroup, showLoading);
                        },
                        error -> {
                            Log.e(TAG, "continueGroup error: %s", error.getMessage());
                            if (getView() != null) {
                                getView().showProgressBar(false);
                            }
                        },
                        () -> {
                            if (getView() != null) {
                                getView().showProgressBar(false);
                            }
                        }
                );

        mActions.add(continueAction);
    }

    private void authCheck(boolean check, Runnable callback) {
        if (!check) {
            callback.run();
            return;
        }

        getView().showProgressBar(true);

        if (getSignInService().isSigned()) {
            callback.run();
        } else if (getView() != null) {
            if (isHistorySection() && !VideoStateService.instance(getContext()).isEmpty()) {
                getView().showProgressBar(false);
                VideoGroup videoGroup = VideoGroup.from(getCurrentSection());
                appendLocalHistory(videoGroup);
                getView().updateSection(videoGroup);
            } else {
                getView().showProgressBar(false);
                getView().showError(new SignInError(getContext()));
            }
        }
    }

    /**
     * Most tiny ui has 8 cards in a row or 24 in grid.
     */
    private void continueGroupIfNeeded(VideoGroup group) {
        continueGroupIfNeeded(group, true);
    }

    /**
     * Most tiny ui has 8 cards in a row or 24 in grid.
     */
    private void continueGroupIfNeeded(VideoGroup group, boolean showLoading) {
        if (MediaServiceManager.instance().shouldContinueTheGroup(getContext(), group, isGridSection())) {
            continueGroup(group, showLoading);
        }
    }

    private void disposeActions() {
        RxHelper.disposeActions(mActions);
        Utils.removeCallbacks(mRefreshSection);
        mLastUpdateTimeMs = -1;
        mBrowseProcessor.dispose();
    }

    private void updateChannelUploadsMultiGrid(Video item) {
        if (mCurrentSection == null) {
            return;
        }

        updateVideoGrid(mCurrentSection, ChannelUploadsPresenter.instance(getContext()).obtainUploadsObservable(item), 1, false);
    }

    private boolean belongsToChannelUploadsMultiGrid(Video item) {
        return isMultiGridChannelUploadsSection() && belongsToChannelUploads(item);
    }

    private boolean belongsToChannelUploads(Video item) {
        return item.belongsToChannelUploads() && !item.hasVideo();
    }

    @Nullable
    public BrowseSection getCurrentSection() {
        return mCurrentSection;
    }

    private BrowseSection findSectionById(int sectionId) {
        for (BrowseSection section : mErrorSections) {
            if (section.getId() == sectionId) {
                return section;
            }
        }

        for (BrowseSection section : mSections) {
            if (section.getId() == sectionId) {
                return section;
            }
        }

        return null;
    }

    private int findSectionIndex(int sectionId) {
        if (sectionId == -1) {
            return -1;
        }

        int sectionIndex = -1;

        for (BrowseSection section : mErrorSections) {
            if (section.isEnabled()) {
                sectionIndex++;
                if (section.getId() == sectionId) {
                    return sectionIndex;
                }
            }
        }

        for (BrowseSection section : mSections) {
            if (section.isEnabled()) {
                sectionIndex++;
                if (section.getId() == sectionId) {
                    return sectionIndex;
                }
            }
        }

        return -1;
    }

    private BrowseSection findNearestSection(int sectionId) {
        BrowseSection result = findNearestSection(mErrorSections, sectionId);

        if (result == null) {
            result = findNearestSection(mSections, sectionId);
        }

        return result;
    }

    private BrowseSection findNearestSection(List<BrowseSection> sections, int sectionId) {
        BrowseSection result = null;
        BrowseSection previousSection = null;
        boolean found = false;
        for (BrowseSection section : sections) {
            if (section.getId() == sectionId) {
                found = true;
                continue;
            }
            if (section.isEnabled()) {
                if (found) {
                    result = section;
                    break;
                }
                previousSection = section;
            }
        }

        return result != null ? result : previousSection;
    }

    private void filterHomeIfNeeded(List<MediaGroup> mediaGroups) {
        if (mediaGroups == null || !isHomeSection()) {
            return;
        }

        Helpers.removeIf(mediaGroups, value -> Helpers.containsAny(
                value.getTitle(),
                "Primetime", // Free movies and shows row
                "News", // Top news
                "news", // Top news
                "NBA TV", // Sports
                "The Life of a Showgirl", // Taylor Swift ADS
                "FIFA", // Sports (FIFA World Cup 2026в„ў)
                "FORMULA 1" // Sports (FORMULA 1 BRITISH GRAND PRIX)
        ) || Helpers.equalsAny(
                value.getTitle(),
                //getContext().getString(R.string.news_row_name),
                getContext().getString(R.string.breaking_news_row_name),
                getContext().getString(R.string.covid_news_row_name)
        ));
    }

    private int moveToTopIfNeeded(MediaGroup mediaGroup) {
        if (mediaGroup == null) {
            return -1;
        }

        return Helpers.equalsAny(mediaGroup.getTitle(), getContext().getString(R.string.trending_row_name)) ? 0 : -1;
    }

    private Observable<MediaGroup> createPinnedGridAction(Video item) {
        if (item.channelGroupId != null) {
            String[] channelIds = ChannelGroupServiceWrapper.instance(getContext()).findChannelIdsForGroup(item.channelGroupId);
            if (channelIds == null || channelIds.length == 0) {
                List<String> voxIds = VoxChannelGroupManager.instance(getContext()).getOrderedChannelIdsInGroup(item.channelGroupId);
                if (voxIds != null && !voxIds.isEmpty()) {
                    channelIds = voxIds.toArray(new String[0]);
                }
            }

            if (channelIds == null || channelIds.length == 0) {
                YouTubeMediaGroup emptyGroup = new YouTubeMediaGroup(MediaGroup.TYPE_CHANNEL_UPLOADS);
                emptyGroup.setTitle(item.getTitle());
                emptyGroup.setMediaItems(new ArrayList<>());
                return Observable.just(emptyGroup);
            }

            return getContentService().getRssFeedObserve(channelIds);
        }

        return ChannelUploadsPresenter.instance(getContext()).obtainUploadsObservable(item);
    }

    private Observable<List<MediaGroup>> createPinnedRowAction(Video item) {
        String chId = item.channelId != null ? item.channelId : item.getChannelIdOrName();
        return ChannelPresenter.instance(getContext()).obtainChannelObservable(chId);
    }

    /**
     * Is Channels new look enabled?
     */
    public boolean isMultiGridChannelUploadsSection() {
        return mCurrentSection != null && mCurrentSection.getType() == BrowseSection.TYPE_MULTI_GRID && mCurrentSection.getId() == MediaGroup.TYPE_CHANNEL_UPLOADS;
    }

    public boolean isSettingsSection() {
        return isSection(MediaGroup.TYPE_SETTINGS);
    }

    public boolean isPlaylistsSection() {
        return isSection(MediaGroup.TYPE_USER_PLAYLISTS);
    }

    public boolean isHomeSection() {
        return isSection(MediaGroup.TYPE_HOME);
    }

    public boolean isHistorySection() {
        return isSection(MediaGroup.TYPE_HISTORY);
    }

    public boolean isSubscriptionsSection() {
        return isSection(MediaGroup.TYPE_SUBSCRIPTIONS);
    }
    
    public boolean isPlaybackQueueSection() {
        return isSection(MediaGroup.TYPE_PLAYBACK_QUEUE);
    }

    public boolean isPinnedSection() {
        return mCurrentSection != null && isPinnedId(mCurrentSection.getId());
    }

    private boolean isPinnedId(int id) {
        return id > 100;
    }

    private boolean isSection(int sectionId) {
        return mCurrentSection != null && mCurrentSection.getId() == sectionId;
    }

    public void selectSection(int sectionId) {
        getViewManager().startView(BrowseView.class); // focus view

        if (getView() == null) {
            mBootstrapSectionId = sectionId;
            return;
        }

        int sectionIndex = findSectionIndex(sectionId);

        if (sectionIndex == -1) {
            enableSection(sectionId, true);
            sectionIndex = findSectionIndex(sectionId);
            getSidebarService().enableSection(sectionId, false); // enable temporally (till restart)
        }

        if (sectionIndex != -1) {
            getView().selectSection(sectionIndex, true);
        }
    }

    public boolean inForeground() {
        return getViewManager().getTopView() == BrowseView.class;
    }

    private boolean isGridSection() {
        return mCurrentSection != null && mCurrentSection.getType() != BrowseSection.TYPE_ROW;
    }

    @Override
    public void onAccountChanged(Account account) {
        Log.d(TAG, "On account changed");

        if (getView() == null) {
            return;
        }

        initSectionMappings();
        updateChannelSorting();
        updatePlaylistsStyle();
        updateSections();

        checkYandexOnboarding();
    }

    public Video getCurrentVideo() {
        return mCurrentVideo;
    }

    private void initPasswordSection() {
        AccountsData accountsData = AccountsData.instance(getContext());
        if (accountsData.getAccountPassword() == null || accountsData.isPasswordAccepted()) {
            return;
        }

        mSections.clear();
        appendToSections(getContext().getString(R.string.header_notifications), R.drawable.icon_notification, new PasswordError(getContext()));
    }

    private void createPinnedMapping(Video item) {
        if (enableRows(item)) {
            mRowMapping.put(item.getId(), createPinnedRowAction(item));
        } else {
            mGridMapping.put(item.getId(), createPinnedGridAction(item));
        }
    }

    private BrowseSection createPinnedSection(Video item) {
        return new BrowseSection(
                item.getId(), item.getTitle(), enableRows(item) ? BrowseSection.TYPE_ROW : BrowseSection.TYPE_GRID, R.drawable.icon_pin, item.getCardImageUrl(), false, item);
    }

    private boolean enableRows(Video item) {
        return getMainUIData().isPinnedChannelRowsEnabled() && (item.hasChannel() || item.getChannelIdOrName() != null) && !item.isPlaylistAsChannel() && item.channelGroupId == null;
    }

    private void handleLoadError(Throwable error) {
        if (getView() == null) {
            return;
        }

        getView().showProgressBar(false);

        if (getView().isEmpty() || error != null) {
            ErrorFragmentData errorFragmentData;
            if (error != null && !Helpers.containsAny(error.getMessage(), "fromNullable result is null")) {
                errorFragmentData = new CategoryEmptyError(getContext(), error);
            } else if (getSignInService().isSigned()) {
                errorFragmentData = new CategoryEmptyError(getContext(), null);
            } else {
                errorFragmentData = new SignInError(getContext());
            }

            getView().showError(errorFragmentData);

            if (Utils.fixRetrofitErrors(getContext(), error)) {
                return;
            }

            Utils.postDelayed(mRefreshSection, 30_000);
        }
    }

    private void appendLocalHistory(VideoGroup videoGroup) {
        if (!isHistorySection()) {
            return;
        }

        VideoStateService stateService = VideoStateService.instance(getContext());

        if (stateService.isEmpty() || (!stateService.isHistoryBroken() && !videoGroup.isEmpty())) {
            return;
        }

        Video lastHistoryItem = videoGroup.isEmpty() ? null : videoGroup.get(0);
        State lastState = stateService.getLastState();

        if (lastState == null || Helpers.equals(lastHistoryItem, lastState.video)) {
            return;
        }

        for (State state : stateService.getStates()) {
            if (lastHistoryItem == null || state.timestamp > stateService.getSessionStartTimeMs()) {
                videoGroup.add(0, state.video);
            }
        }
    }

    private void checkYandexOnboarding() {
        if (getContext() instanceof Activity) {
            VotOnboardingHelper.checkOnboarding((Activity) getContext());
        }
    }
}
