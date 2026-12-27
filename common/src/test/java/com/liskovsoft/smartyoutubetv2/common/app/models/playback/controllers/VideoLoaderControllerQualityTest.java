package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
public class VideoLoaderControllerQualityTest {
    private Context mContext;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        PlayerTweaksData.instance(mContext).setVideoTransportPreference(PlayerTweaksData.VIDEO_TRANSPORT_AUTO);
        PlayerData.instance(mContext).setLegacyCodecsForced(false);
    }

    private MediaItemFormatInfo createFormatInfoProxy(
            boolean containsSabr,
            boolean containsDash,
            boolean containsUrlFormats,
            boolean isLive
    ) {
        return (MediaItemFormatInfo) Proxy.newProxyInstance(
                MediaItemFormatInfo.class.getClassLoader(),
                new Class<?>[]{MediaItemFormatInfo.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "containsSabrFormats":
                            return containsSabr;
                        case "containsDashFormats":
                            return containsDash;
                        case "containsUrlFormats":
                            return containsUrlFormats;
                        case "createUrlList":
                            return Collections.singletonList("https://example.com/360p.mp4");
                        case "isLive":
                        case "isLiveContent":
                        case "isLiveDvrEnabled":
                        case "isUnplayable":
                        case "isUnknownError":
                        case "containsDashUrl":
                        case "containsHlsUrl":
                        case "hasExtendedHlsFormats":
                        case "isLowLatencyStream":
                        case "isSynced":
                        case "isAuth":
                        case "isCacheActual":
                        case "isStreamSeekable":
                        case "isRent":
                            return false;
                        case "getAdaptiveFormats":
                            if (containsDash || containsSabr) {
                                MediaFormat fmt = (MediaFormat) Proxy.newProxyInstance(
                                        MediaFormat.class.getClassLoader(),
                                        new Class<?>[]{MediaFormat.class},
                                        (p, m, a) -> {
                                            if ("getHeight".equals(m.getName())) return 1080;
                                            if ("getWidth".equals(m.getName())) return 1920;
                                            if ("getMimeType".equals(m.getName())) return "video/mp4";
                                            if ("getFormatType".equals(m.getName())) return containsDash ? MediaFormat.FORMAT_TYPE_DASH : MediaFormat.FORMAT_TYPE_SABR;
                                            Class<?> r = m.getReturnType();
                                            if (r == boolean.class) return false;
                                            if (r == int.class) return 0;
                                            if (r == long.class) return 0L;
                                            if (r == float.class) return 0f;
                                            return null;
                                        }
                                );
                                return Collections.singletonList(fmt);
                            }
                            return Collections.emptyList();
                        case "getUrlFormats":
                        case "getSubtitles":
                            return Collections.emptyList();
                        case "getVolumeLevel":
                            return 1.0f;
                        case "getStartTimeMs":
                            return 0L;
                        case "getStartSegmentNum":
                        case "getSegmentDurationUs":
                            return 0;
                        default:
                            Class<?> ret = method.getReturnType();
                            if (ret == boolean.class) return false;
                            if (ret == int.class) return 0;
                            if (ret == long.class) return 0L;
                            if (ret == float.class) return 1.0f;
                            return null;
                    }
                }
        );
    }

    private static final class CallCounts {
        final AtomicInteger openSabr = new AtomicInteger(0);
        final AtomicInteger openDash = new AtomicInteger(0);
        final AtomicInteger openUrlList = new AtomicInteger(0);
    }

    private PlaybackView createPlaybackViewProxy(CallCounts counts) {
        return (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "openSabr":
                            counts.openSabr.incrementAndGet();
                            return null;
                        case "openDash":
                        case "openMerged":
                            counts.openDash.incrementAndGet();
                            return null;
                        case "openUrlList":
                            counts.openUrlList.incrementAndGet();
                            return null;
                        default:
                            Class<?> ret = method.getReturnType();
                            if (ret == boolean.class) return false;
                            if (ret == int.class) return 0;
                            if (ret == long.class) return 0L;
                            if (ret == float.class) return 1.0f;
                            return null;
                    }
                }
        );
    }

    private void invokeProcessFormatInfo(PlaybackView view, MediaItemFormatInfo formatInfo) throws Exception {
        Video video = new Video();
        video.videoId = "aqz-KE-bpKQ";
        video.title = "Big Buck Bunny";

        SuggestionsController suggestionsController = new SuggestionsController() {
            @Override
            public void loadSuggestions(Video v) {
            }
        };

        VideoLoaderController controller = new VideoLoaderController() {
            @Override public Context getContext() { return mContext; }
            @Override public PlaybackView getPlayer() { return view; }
            @Override public Video getVideo() { return video; }
            @Override public PlayerData getPlayerData() { return PlayerData.instance(mContext); }
            @Override public PlayerTweaksData getPlayerTweaksData() { return PlayerTweaksData.instance(mContext); }
            @Override public boolean isEmbedPlayer() { return false; }
        };

        Field suggestionsField = VideoLoaderController.class.getDeclaredField("mSuggestionsController");
        suggestionsField.setAccessible(true);
        suggestionsField.set(controller, suggestionsController);

        Method m = VideoLoaderController.class.getDeclaredMethod("processFormatInfo", MediaItemFormatInfo.class);
        m.setAccessible(true);
        m.invoke(controller, formatInfo);
    }

    @Test
    public void processFormatInfo_sabrOnlyVodInAutoMode_mustUseSabrNot360pUrlList() throws Exception {
        CallCounts counts = new CallCounts();
        PlaybackView view = createPlaybackViewProxy(counts);
        // YouTube SABR-only response: containsSabrFormats=true, containsDashFormats=false, 360p urlFormats=true
        MediaItemFormatInfo sabrOnlyInfo = createFormatInfoProxy(true, false, true, false);

        invokeProcessFormatInfo(view, sabrOnlyInfo);

        assertEquals("SABR-only VOD must NOT fall back to 360p openUrlList()", 0, counts.openUrlList.get());
        assertEquals("SABR-only VOD in AUTO mode must use openSabr()", 1, counts.openSabr.get());
        assertEquals(0, counts.openDash.get());
    }

    @Test
    public void processFormatInfo_sabrOnlyVodInSabrMode_mustUseSabrNot360pUrlList() throws Exception {
        PlayerTweaksData.instance(mContext).setVideoTransportPreference(PlayerTweaksData.VIDEO_TRANSPORT_SABR);
        CallCounts counts = new CallCounts();
        PlaybackView view = createPlaybackViewProxy(counts);
        MediaItemFormatInfo sabrOnlyInfo = createFormatInfoProxy(true, false, true, false);

        invokeProcessFormatInfo(view, sabrOnlyInfo);

        assertEquals("SABR-only VOD in SABR mode must NOT fall back to 360p openUrlList()", 0, counts.openUrlList.get());
        assertEquals("SABR-only VOD in SABR mode must use openSabr()", 1, counts.openSabr.get());
    }

    @Test
    public void processFormatInfo_dashAndSabrVodInAutoMode_prefersDash() throws Exception {
        CallCounts counts = new CallCounts();
        PlaybackView view = createPlaybackViewProxy(counts);
        MediaItemFormatInfo dualInfo = createFormatInfoProxy(true, true, true, false);

        invokeProcessFormatInfo(view, dualInfo);

        assertEquals("AUTO mode with DASH+SABR must prefer openDash()", 1, counts.openDash.get());
        assertEquals(0, counts.openSabr.get());
        assertEquals(0, counts.openUrlList.get());
    }
}
