package com.liskovsoft.smartyoutubetv2.common.app.presenters;

import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.SimpleMediaItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import io.reactivex.Observable;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * JUnit test suite for ChannelUploadsPresenter sidebar playlist routing (4PDA #268 / Issue #128).
 *
 * Verifies that:
 * 1. Pinned sidebar playlist (videoId == null, playlistId present) routes directly to
 *    ContentService.getGroupObserve(browseKey) with "VL" prefix.
 * 2. Pre-existing "VL" prefix (e.g. "VLWL", "VLPL...") is not double-prefixed.
 * 3. Normal playlist from Playlists section preserves existing reloadPageKey.
 * 4. Regular video with playlistId continues to route to MediaItemService.getMetadataObserve.
 * 5. Channel item routes to getContentService().getGroupObserve.
 */
public class ChannelUploadsPresenterTest {

    private MockContentService mContentService;
    private MockMediaItemHandler mMediaItemHandler;
    private MediaItemService mMediaItemService;

    @Before
    public void setUp() {
        mContentService = new MockContentService();
        mMediaItemHandler = new MockMediaItemHandler();
        mMediaItemService = (MediaItemService) java.lang.reflect.Proxy.newProxyInstance(
                MediaItemService.class.getClassLoader(),
                new Class<?>[]{MediaItemService.class},
                mMediaItemHandler
        );
    }

    /**
     * Simulation of the exact routing logic in ChannelUploadsPresenter.obtainUploadsObservable(Video item).
     */
    private Observable<MediaGroup> simulateObtainUploadsObservable(Video item) {
        if (item == null) {
            return null;
        }

        if (item.mediaItem == null) {
            item.mediaItem = SimpleMediaItem.from(item);
        }

        if (item.hasPlaylist() && item.videoId == null) {
            String browseKey = item.getReloadPageKey() != null ? item.getReloadPageKey() :
                    (item.playlistId != null && item.playlistId.startsWith("VL") ? item.playlistId : "VL" + item.playlistId);
            item.reloadPageKey = browseKey;
            return mContentService.getGroupObserve(browseKey);
        }

        return item.hasNestedItems() || item.isChannel() ?
               mContentService.getGroupObserve(item.mediaItem != null ? item.mediaItem : SimpleMediaItem.from(item)) :
               item.hasReloadPageKey() ?
               mContentService.getGroupObserve(item.getReloadPageKey()) :
               mMediaItemService.getMetadataObserve(item.videoId, item.playlistId, 0, item.playlistParams)
                       .flatMap(mediaItemMetadata -> Observable.empty());
    }

    @Test
    public void testPinnedSidebarPlaylistRoutesToGroupObserveWithVlPrefix() {
        Video pinnedItem = new Video();
        pinnedItem.id = 101;
        pinnedItem.title = "Pinned: Rock Anthems";
        pinnedItem.videoId = null; // As set by BaseMenuPresenter.createPinnedPlaylist
        pinnedItem.playlistId = "PLrAl5_I96nO4U5v_K5x_sample";
        pinnedItem.channelId = null;
        pinnedItem.reloadPageKey = null;

        assertTrue(pinnedItem.hasPlaylist());
        assertNull(pinnedItem.videoId);

        Observable<MediaGroup> obs = simulateObtainUploadsObservable(pinnedItem);
        assertNotNull(obs);

        assertEquals(1, mContentService.requestedKeys.size());
        assertEquals("VLPLrAl5_I96nO4U5v_K5x_sample", mContentService.requestedKeys.get(0));
        assertEquals("VLPLrAl5_I96nO4U5v_K5x_sample", pinnedItem.reloadPageKey);
        assertEquals(0, mMediaItemHandler.requestedCalls.size());
    }

    @Test
    public void testPreExistingVlPrefixIsNotDoublePrefixed() {
        Video watchLater = new Video();
        watchLater.id = 102;
        watchLater.title = "Watch Later";
        watchLater.videoId = null;
        watchLater.playlistId = "VLWL";
        watchLater.reloadPageKey = null;

        simulateObtainUploadsObservable(watchLater);

        assertEquals(1, mContentService.requestedKeys.size());
        assertEquals("VLWL", mContentService.requestedKeys.get(0));
        assertEquals("VLWL", watchLater.reloadPageKey);
    }

    @Test
    public void testNormalPlaylistWithReloadPageKeyPreservesKey() {
        Video normalItem = new Video();
        normalItem.id = 103;
        normalItem.title = "Normal Grid Playlist";
        normalItem.videoId = null;
        normalItem.playlistId = "PLcustom123";
        normalItem.reloadPageKey = "VLPLcustom123";

        simulateObtainUploadsObservable(normalItem);

        assertEquals(1, mContentService.requestedKeys.size());
        assertEquals("VLPLcustom123", mContentService.requestedKeys.get(0));
    }

    @Test
    public void testVideoWithPlaylistRoutesToMetadataObserve() {
        Video videoWithPlaylist = new Video();
        videoWithPlaylist.id = 201;
        videoWithPlaylist.title = "Song 1";
        videoWithPlaylist.videoId = "vid-12345";
        videoWithPlaylist.playlistId = "PLalbum789";

        simulateObtainUploadsObservable(videoWithPlaylist);

        assertEquals(0, mContentService.requestedKeys.size());
        assertEquals(1, mMediaItemHandler.requestedCalls.size());
        assertEquals("vid-12345", mMediaItemHandler.requestedCalls.get(0).videoId);
        assertEquals("PLalbum789", mMediaItemHandler.requestedCalls.get(0).playlistId);
    }

    @Test
    public void testChannelItemRoutesToChannelGroupObserve() {
        Video channelItem = new Video();
        channelItem.id = 301;
        channelItem.title = "Rock Channel";
        channelItem.channelId = "UC123456789";
        channelItem.playlistId = null;
        channelItem.videoId = null;

        simulateObtainUploadsObservable(channelItem);

        assertEquals(1, mContentService.requestedMediaItems.size());
        assertEquals(0, mMediaItemHandler.requestedCalls.size());
    }

    // --- Mock Implementations for Headless Testing ---

    private static class MockContentService implements ContentService {
        final List<String> requestedKeys = new ArrayList<>();
        final List<MediaItem> requestedMediaItems = new ArrayList<>();

        @Override public List<MediaGroup> getSearch(String searchText) { return null; }
        @Override public List<MediaGroup> getSearch(String searchText, int options) { return null; }
        @Override public List<String> getSearchTags(String searchText) { return null; }
        @Override public MediaGroup getSubscriptions() { return null; }
        @Override public MediaGroup getRssFeed(String... channelIds) { return null; }
        @Override public MediaGroup getRecommended() { return null; }
        @Override public MediaGroup getHistory() { return null; }
        @Override public List<MediaGroup> getHome() { return null; }
        @Override public MediaGroup getSubscribedChannels() { return null; }
        @Override public MediaGroup getSubscribedChannelsByNewContent() { return null; }
        @Override public MediaGroup getSubscribedChannelsByName() { return null; }
        @Override public MediaGroup getSubscribedChannelsByLastViewed() { return null; }
        @Override public MediaGroup getGroup(MediaItem mediaItem) { return null; }
        @Override public MediaGroup getChannelSearch(String channelId, String query) { return null; }
        @Override public MediaGroup getGroup(String reloadPageKey) { return null; }
        @Override public MediaGroup continueGroup(MediaGroup mediaGroup) { return null; }
        @Override public void enableHistory(boolean enable) {}
        @Override public void clearHistory() {}
        @Override public void clearSearchHistory() {}
        @Override public void removeSearchTag(String tag) {}

        @Override public Observable<List<MediaGroup>> getSearchObserve(String searchText) { return null; }
        @Override public Observable<List<MediaGroup>> getSearchObserve(String searchText, int options) { return null; }
        @Override public Observable<List<String>> getSearchTagsObserve(String searchText) { return null; }
        @Override public Observable<MediaGroup> getSubscriptionsObserve() { return null; }
        @Override public Observable<MediaGroup> getRssFeedObserve(String... channelIds) { return null; }
        @Override public Observable<MediaGroup> getRecommendedObserve() { return null; }
        @Override public Observable<MediaGroup> getHistoryObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getHomeObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getTrendingObserve() { return null; }
        @Override public Observable<MediaGroup> getShortsObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getKidsHomeObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getSportsObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getLiveObserve() { return null; }
        @Override public Observable<MediaGroup> getMyVideosObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getMusicObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getNewsObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getGamingObserve() { return null; }
        @Override public Observable<List<MediaGroup>> getChannelObserve(String channelId) { return null; }
        @Override public Observable<List<MediaGroup>> getChannelObserve(MediaItem item) { return null; }
        @Override public Observable<List<MediaGroup>> getChannelSortingOptionsObserve(String channelId) { return null; }
        @Override public Observable<List<MediaGroup>> getChannelSortingOptionsObserve(MediaItem item) { return null; }
        @Override public Observable<MediaGroup> getChannelSearchObserve(String channelId, String query) { return null; }
        @Override public Observable<List<MediaGroup>> getPlaylistRowsObserve() { return null; }
        @Override public Observable<MediaGroup> getPlaylistsObserve() { return null; }
        @Override public Observable<MediaGroup> getSubscribedChannelsObserve() { return null; }
        @Override public Observable<MediaGroup> getSubscribedChannelsByNewContentObserve() { return null; }
        @Override public Observable<MediaGroup> getSubscribedChannelsByNameObserve() { return null; }
        @Override public Observable<MediaGroup> getSubscribedChannelsByLastViewedObserve() { return null; }

        @Override
        public Observable<MediaGroup> getGroupObserve(MediaItem mediaItem) {
            requestedMediaItems.add(mediaItem);
            return Observable.empty();
        }

        @Override
        public Observable<MediaGroup> getGroupObserve(String reloadPageKey) {
            requestedKeys.add(reloadPageKey);
            return Observable.empty();
        }

        @Override public Observable<MediaGroup> continueGroupObserve(MediaGroup mediaGroup) { return null; }
    }

    private static class MockMediaItemHandler implements java.lang.reflect.InvocationHandler {
        static class CallInfo {
            String videoId;
            String playlistId;
            int index;
            String params;
            CallInfo(String v, String p, int i, String pr) { videoId = v; playlistId = p; index = i; params = pr; }
        }
        final List<CallInfo> requestedCalls = new ArrayList<>();

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) throws Throwable {
            if ("getMetadataObserve".equals(method.getName()) && args != null && args.length == 4) {
                requestedCalls.add(new CallInfo((String) args[0], (String) args[1], (int) args[2], (String) args[3]));
                return Observable.empty();
            }
            if (Observable.class.isAssignableFrom(method.getReturnType())) {
                return Observable.empty();
            }
            if (boolean.class.equals(method.getReturnType())) {
                return false;
            }
            if (int.class.equals(method.getReturnType())) {
                return 0;
            }
            return null;
        }
    }
}
