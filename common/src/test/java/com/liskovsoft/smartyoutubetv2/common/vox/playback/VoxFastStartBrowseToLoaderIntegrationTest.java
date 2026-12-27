package com.liskovsoft.smartyoutubetv2.common.vox.playback;

import android.app.Activity;
import android.content.Context;

import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.ServiceManager;
import com.liskovsoft.mediaserviceinterfaces.SignInService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VideoLoaderController;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.BrowseView;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.Observable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VoxFastStartBrowseToLoaderIntegrationTest {

    private Context context;
    private VoxMediaServiceFastStartResolver resolver;
    private AtomicInteger upstreamCalls;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        resolver = VoxMediaServiceFastStartResolver.instance();
        resolver.invalidate();
        resolver.setEnabled(false);
        upstreamCalls = new AtomicInteger(0);
        resolver.formatInfoFactoryForTest = videoId -> {
            upstreamCalls.incrementAndGet();
            return Observable.just(stubFormatInfo(videoId));
        };
    }

    @After
    public void tearDown() {
        resolver.formatInfoFactoryForTest = null;
        resolver.invalidate();
        resolver.setEnabled(false);
        GeneralData.instance(context).setChildModeEnabled(false);
    }

    @Test
    public void browseFocusClickToVideoLoaderProcessFormatInfo_reusesSingleFetchAndRejectsStaleScope() throws Exception {
        resolver.setEnabled(true);
        FakeBrowseActivity fakeBrowseView = Robolectric.buildActivity(FakeBrowseActivity.class)
                .create().start().resume().get();
        BrowsePresenter browse = BrowsePresenter.instance(fakeBrowseView);
        browse.setView(fakeBrowseView);

        Video item = new Video();
        item.videoId = "faststart_e2e_1";
        item.title = "FastStart E2E";

        browse.onVideoItemSelected(item);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(200, java.util.concurrent.TimeUnit.MILLISECONDS);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals("upstreamCalls after debounce (stats=" + resolver.getStats()
                + ", isEnabled=" + resolver.isEnabled()
                + ", contextNull=" + (browse.getContext() == null)
                + ", viewNull=" + (browse.getView() == null) + ")", 1, upstreamCalls.get());

        // Click promotion must not launch a second upstream request
        resolver.prefetchIfEnabled(resolver.resolveScope(context, item.videoId));
        assertEquals(1, upstreamCalls.get());

        PlaybackView fakePlayer = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> defaultReturn(method.getReturnType())
        );
        VideoLoaderController loader = new VideoLoaderController() {
            @Override
            public PlaybackView getPlayer() {
                return fakePlayer;
            }

            @Override
            public Video getVideo() {
                return item;
            }

            @Override
            public Context getContext() {
                return context;
            }
        };

        Method loadMethod = VideoLoaderController.class.getDeclaredMethod("loadFormatInfo", Video.class);
        loadMethod.setAccessible(true);
        loadMethod.invoke(loader, item);

        Field formatInfoField = VideoLoaderController.class.getDeclaredField("mFormatInfo");
        formatInfoField.setAccessible(true);
        MediaItemFormatInfo consumed = (MediaItemFormatInfo) formatInfoField.get(loader);
        assertEquals("faststart_e2e_1", consumed.getVideoId());
        assertEquals(1, upstreamCalls.get());

        // Scope change (childModeEnabled=true) must NOT replay stale cached formatInfo
        GeneralData.instance(context).setChildModeEnabled(true);
        loadMethod.invoke(loader, item);
        assertEquals(2, upstreamCalls.get());
        MediaItemFormatInfo refreshed = (MediaItemFormatInfo) formatInfoField.get(loader);
        assertEquals("faststart_e2e_1", refreshed.getVideoId());
        if (consumed == refreshed) {
            throw new AssertionError("Expected fresh MediaItemFormatInfo after scope change");
        }
    }

    @Test
    public void browseGating_neverPrefetchesLocalOrLiveItems() {
        resolver.setEnabled(true);
        FakeBrowseActivity fakeBrowseView = Robolectric.buildActivity(FakeBrowseActivity.class)
                .create().start().resume().get();
        BrowsePresenter browse = BrowsePresenter.instance(fakeBrowseView);
        browse.setView(fakeBrowseView);

        Video local = new Video();
        local.videoId = "local_1";
        local.isLocal = true;
        browse.onVideoItemSelected(local);

        Video live = new Video();
        live.videoId = "live_1";
        live.isLive = true;
        browse.onVideoItemSelected(live);

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(0, upstreamCalls.get());
    }

    private static class FakeBrowseActivity extends Activity implements BrowseView {
        @Override public void addSection(int index, com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection section) {}
        @Override public void removeSection(com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection category) {}
        @Override public void removeAllSections() {}
        @Override public void selectSection(int index, boolean focusOnContent) {}
        @Override public void updateSection(com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup group) {}
        @Override public void updateSection(com.liskovsoft.smartyoutubetv2.common.app.models.data.SettingsGroup group) {}
        @Override public void clearSection(com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection section) {}
        @Override public void selectSectionItem(int index) {}
        @Override public void selectSectionItem(Video item) {}
        @Override public void showError(com.liskovsoft.smartyoutubetv2.common.app.models.errors.ErrorFragmentData data) {}
        @Override public void showProgressBar(boolean show) {}
        @Override public boolean isProgressBarShowing() { return false; }
        @Override public void focusOnContent() {}
        @Override public boolean isEmpty() { return false; }
        @Override public void updateBadge() {}
    }

    private static MediaItemFormatInfo stubFormatInfo(String id) {
        return (MediaItemFormatInfo) Proxy.newProxyInstance(
                MediaItemFormatInfo.class.getClassLoader(),
                new Class<?>[]{MediaItemFormatInfo.class},
                (proxy, method, args) -> {
                    if ("getVideoId".equals(method.getName())) {
                        return id;
                    }
                    if ("toString".equals(method.getName())) {
                        return "StubFormatInfo(" + id + ")";
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return false;
                    }
                    return defaultReturn(method.getReturnType());
                }
        );
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == Boolean.TYPE) return false;
        if (type == Integer.TYPE) return 0;
        if (type == Long.TYPE) return 0L;
        if (type == Float.TYPE) return 0f;
        if (type == Double.TYPE) return 0.0;
        return null;
    }
}
