package com.liskovsoft.smartyoutubetv2.common.vox;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VoiceTranslateController;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApi;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApiClient;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotOrchestrator;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotPlaybackAdapter;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState;
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy;
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguageCache;
import com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationCoordinator;
import com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationServerFirstPipeline;
import com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * B2 (#121): Controller trigger & async boundary tests for VoiceTranslateController
 * using PlaybackView dynamic Proxy and injected spy YandexVotOrchestrator with zero real network calls.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VotB2ControllerTriggerTest {

    private Context mContext;
    private ScheduledExecutorService mNoopScheduler;

    private static final VoxTranslationServerFirstPipeline.ServerDatabaseService ZERO_NET_SERVER_DB =
            new VoxTranslationServerFirstPipeline.ServerDatabaseService() {
                @NonNull
                @Override
                public VoxTranslationServerFirstPipeline.ServerLookupResponse queryExistingTranslation(
                        @NonNull String videoId,
                        @NonNull String sourceLang,
                        @NonNull String targetLang
                ) {
                    return VoxTranslationServerFirstPipeline.ServerLookupResponse.NotFound.INSTANCE;
                }

                @NonNull
                @Override
                public VoxTranslationServerFirstPipeline.ServerLookupResponse queryExistingTranslation(
                        @NonNull String videoId,
                        @NonNull String sourceLang,
                        @NonNull String targetLang,
                        boolean useLiveVoices
                ) {
                    return VoxTranslationServerFirstPipeline.ServerLookupResponse.NotFound.INSTANCE;
                }

                @NonNull
                @Override
                public VoxTranslationServerFirstPipeline.ServerCreateResponse createTranslationJob(
                        @NonNull String videoId,
                        @NonNull String sourceLang,
                        @NonNull String targetLang
                ) {
                    return new VoxTranslationServerFirstPipeline.ServerCreateResponse("synth_" + videoId, "PROCESSING");
                }

                @NonNull
                @Override
                public VoxTranslationServerFirstPipeline.ServerCreateResponse createTranslationJob(
                        @NonNull String videoId,
                        @NonNull String sourceLang,
                        @NonNull String targetLang,
                        boolean useLiveVoices
                ) {
                    return new VoxTranslationServerFirstPipeline.ServerCreateResponse("synth_" + videoId, "PROCESSING");
                }

                @NonNull
                @Override
                public VoxTranslationServerFirstPipeline.ServerRefreshResponse refreshSignedUrl(
                        @NonNull String videoId,
                        @NonNull String expiredAudioUrl
                ) {
                    return new VoxTranslationServerFirstPipeline.ServerRefreshResponse(false, null);
                }
            };

    private static final YandexVotApi FAIL_IF_CALLED_API = (videoUrl, duration, sourceLang, targetLang, videoTitle, useLiveVoices, oauthToken, firstRequest) -> {
        throw new AssertionError("Real YandexVotApi network call must never happen in VotB2ControllerTriggerTest");
    };

    private static class SpyYandexVotOrchestrator extends YandexVotOrchestrator {
        final List<RequestParams> startedRequests = new ArrayList<>();
        final List<RequestParams> attachedRequests = new ArrayList<>();
        int cancelCount = 0;
        long genCounter = 0;
        Listener spyListener;
        YandexVotState spyState = YandexVotState.idle();

        SpyYandexVotOrchestrator(ScheduledExecutorService scheduler) {
            super(FAIL_IF_CALLED_API, null, null, scheduler);
        }

        @Override
        public void setListener(@Nullable Listener listener) {
            this.spyListener = listener;
            super.setListener(listener);
        }

        @Override
        public long startTranslation(@NonNull RequestParams params) {
            startedRequests.add(params);
            long gen = ++genCounter;
            spyState = YandexVotState.requesting(gen, params.getVideoId(), params.getVideoUrl(), params.isUseLiveVoices());
            if (spyListener != null) {
                spyListener.onStateChanged(spyState);
            }
            return gen;
        }

        @Override
        public long attachToExistingJob(@NonNull RequestParams params, @Nullable String translationId, int remainingSec) {
            attachedRequests.add(params);
            long gen = ++genCounter;
            spyState = YandexVotState.waiting(gen, params.getVideoId(), params.getVideoUrl(), translationId, remainingSec, params.isUseLiveVoices());
            if (spyListener != null) {
                spyListener.onStateChanged(spyState);
            }
            return gen;
        }

        @Override
        public void cancel() {
            cancelCount++;
            long gen = ++genCounter;
            spyState = YandexVotState.cancelled(gen, spyState.getVideoId(), spyState.getVideoUrl());
        }

        @NonNull
        @Override
        public YandexVotState getCurrentState() {
            return spyState;
        }

        @Override
        public long getCurrentGenerationId() {
            return genCounter;
        }

        @Override
        public void ensureGenerationAtLeast(long minGen) {
            if (minGen > genCounter) {
                genCounter = minGen;
            }
        }

        void emitAsyncState(YandexVotState state) {
            if (spyListener != null) {
                spyListener.onStateChanged(state);
            }
        }
    }

    private static class SpyPlaybackAdapter extends YandexVotPlaybackAdapter {
        final List<YandexVotState> readyStatesReceived = new ArrayList<>();

        SpyPlaybackAdapter() {
            super(
                    () -> new AudioPlayer() {
                        @Override public void prepare(int sessionId, @NonNull String url, float speed, @Nullable Callback callback) {}
                        @Override public void startPlayback(float volume) {}
                        @Override public void setVolume(float volume) {}
                        @Override public void setPlaybackSpeed(float speed) {}
                        @Override public void seekTo(long positionMs) {}
                        @Override public long getPositionMs() { return 0; }
                        @Override public void pause() {}
                        @Override public void resume() {}
                        @Override public void release() {}
                        @Override public boolean isReady() { return false; }
                        @Override public boolean isPlaying() { return false; }
                    },
                    new AudioDuckingBridge() {
                        @Override public void duckOriginalAudio() {}
                        @Override public void restoreOriginalAudio() {}
                        @Override public float getTranslationVolume() { return 1.0f; }
                        @Override public long getCurrentVideoPositionMs() { return 0; }
                        @Override public boolean isMainVideoPlaying() { return true; }
                    }
            );
        }

        @Override
        public void onStateChanged(@NonNull YandexVotState state) {
            if (state.getStatus() == YandexVotState.Status.READY) {
                readyStatesReceived.add(state);
            }
        }

        @Override
        public void stop() {
            // no-op for unit test spy
        }

        @Override
        public void release() {
            // no-op for unit test spy
        }
    }

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        mNoopScheduler = Executors.newSingleThreadScheduledExecutor();
        resetAllCaches();

        VoxTranslationServerFirstPipeline.setServerDatabaseForTesting(ZERO_NET_SERVER_DB);

        VotData votData = VotData.instance(mContext);
        votData.setAutoTranslateEnabled(true);
        votData.setAutoActivateReadyTranslation(true);
        votData.setPreferYoutubeAutoDub(false);
        votData.setSourceLanguage(VoxLanguagePolicy.LANG_AUTO);
        votData.setTargetLanguage("ru");
    }

    @After
    public void tearDown() {
        VoxTranslationServerFirstPipeline.setServerDatabaseForTesting(null);
        resetAllCaches();
        if (mNoopScheduler != null) {
            mNoopScheduler.shutdownNow();
        }
    }

    private void resetAllCaches() {
        VoxVideoLanguageCache.getInstance(mContext).clear();
        VotData.resetForTesting();
        AppPrefs.unhold();
        VoxTranslationSessionCache.init(mContext);
        VoxTranslationSessionCache.clear();
        VoxTranslationSessionCache.resetStats();
        VoxTranslationCoordinator.INSTANCE.clear();
        YandexVotApiClient.clearCache();
        YandexVotApiClient.clearTokenValidationCache();
        VoiceTranslateController.resetDefaultBackend();
    }

    private static FormatItem createFormat(int type, String language, String id) {
        return (FormatItem) Proxy.newProxyInstance(
                FormatItem.class.getClassLoader(),
                new Class<?>[]{FormatItem.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getType":
                            return type;
                        case "getLanguage":
                            return language;
                        case "getFormatId":
                            return id;
                        case "getId":
                            return id != null ? id.hashCode() : 0;
                        case "isSelected":
                            return true;
                        case "equals":
                            return args != null && args.length == 1 && proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "toString":
                            return "Format(" + language + "," + id + ")";
                        default:
                            Class<?> ret = method.getReturnType();
                            if (ret == boolean.class) return false;
                            if (ret == int.class) return 0;
                            if (ret == long.class) return 0L;
                            if (ret == float.class) return 0f;
                            return null;
                    }
                }
        );
    }

    private VoiceTranslateController createController(
            AtomicReference<Video> videoRef,
            AtomicReference<FormatItem> audioRef,
            AtomicReference<List<FormatItem>> audioListRef,
            AtomicReference<List<FormatItem>> subListRef,
            AtomicReference<FormatItem> switchedFormatRef,
            SpyYandexVotOrchestrator spyOrchestrator,
            SpyPlaybackAdapter spyAdapter
    ) {
        PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getVideo":
                            return videoRef.get();
                        case "getAudioFormat":
                            return audioRef.get();
                        case "getAudioFormats":
                            return audioListRef.get();
                        case "getSubtitleFormats":
                            return subListRef.get();
                        case "setFormat":
                            if (args != null && args.length == 1 && args[0] instanceof FormatItem) {
                                FormatItem f = (FormatItem) args[0];
                                switchedFormatRef.set(f);
                                if (f.getType() == FormatItem.TYPE_AUDIO) {
                                    audioRef.set(f);
                                }
                            }
                            return null;
                        case "getDurationMs":
                            return 300_000L;
                        case "getPositionMs":
                            return 0L;
                        case "getSpeed":
                            return 1.0f;
                        case "getVolume":
                            return 1.0f;
                        case "containsMedia":
                        case "getPlayWhenReady":
                        case "isPlaying":
                            return true;
                        default:
                            Class<?> ret = method.getReturnType();
                            if (ret == boolean.class) return false;
                            if (ret == int.class) return 0;
                            if (ret == long.class) return 0L;
                            if (ret == float.class) return 0f;
                            return null;
                    }
                }
        );

        VoiceTranslateController controller = new VoiceTranslateController() {
            @Override
            public Context getContext() {
                return mContext;
            }

            @Override
            public PlaybackView getPlayer() {
                return player;
            }
        };
        controller.setYandexOrchestrator(spyOrchestrator);
        controller.setYandexPlaybackAdapter(spyAdapter);
        return controller;
    }

    private static Video makeVideo(String id, String title) {
        Video v = new Video();
        v.videoId = id;
        v.title = title;
        return v;
    }

    @Test
    public void scenario1_singleEnTrack_autoOn_triggersOneRequestEnToRu() {
        FormatItem enAudio = createFormat(FormatItem.TYPE_AUDIO, "en", "140");
        SpyYandexVotOrchestrator spy = new SpyYandexVotOrchestrator(mNoopScheduler);
        SpyPlaybackAdapter adapter = new SpyPlaybackAdapter();
        VoiceTranslateController controller = createController(
                new AtomicReference<>(makeVideo("vid_s1", "English Talk")),
                new AtomicReference<>(enAudio),
                new AtomicReference<>(Collections.singletonList(enAudio)),
                new AtomicReference<>(Collections.emptyList()),
                new AtomicReference<>(),
                spy,
                adapter
        );

        controller.onVideoLoaded(controller.getPlayer().getVideo());
        ShadowLooper.idleMainLooper();

        assertEquals(1, spy.startedRequests.size());
        assertEquals("en", spy.startedRequests.get(0).getSourceLang());
        assertEquals("ru", spy.startedRequests.get(0).getTargetLang());
        controller.onFinish();
    }

    @Test
    public void scenario2_autoOff_triggersZeroRequests() {
        VotData.instance(mContext).setAutoTranslateEnabled(false);
        FormatItem enAudio = createFormat(FormatItem.TYPE_AUDIO, "en", "140");
        SpyYandexVotOrchestrator spy = new SpyYandexVotOrchestrator(mNoopScheduler);
        VoiceTranslateController controller = createController(
                new AtomicReference<>(makeVideo("vid_s2", "English Talk")),
                new AtomicReference<>(enAudio),
                new AtomicReference<>(Collections.singletonList(enAudio)),
                new AtomicReference<>(Collections.emptyList()),
                new AtomicReference<>(),
                spy,
                new SpyPlaybackAdapter()
        );

        controller.onVideoLoaded(controller.getPlayer().getVideo());
        ShadowLooper.idleMainLooper();

        assertEquals(0, spy.startedRequests.size());
        controller.onFinish();
    }

    @Test
    public void scenario3_knownRu_triggersZeroRequests() {
        FormatItem ruAudio = createFormat(FormatItem.TYPE_AUDIO, "ru", "140");
        SpyYandexVotOrchestrator spy = new SpyYandexVotOrchestrator(mNoopScheduler);
        VoiceTranslateController controller = createController(
                new AtomicReference<>(makeVideo("vid_s3", "Russian Talk")),
                new AtomicReference<>(ruAudio),
                new AtomicReference<>(Collections.singletonList(ruAudio)),
                new AtomicReference<>(Collections.emptyList()),
                new AtomicReference<>(),
                spy,
                new SpyPlaybackAdapter()
        );

        controller.onVideoLoaded(controller.getPlayer().getVideo());
        ShadowLooper.idleMainLooper();

        assertEquals(0, spy.startedRequests.size());
        controller.onFinish();
    }

    @Test
    public void scenario4_unknownUnd_autoOn_triggersZeroRequests() {
        FormatItem undAudio = createFormat(FormatItem.TYPE_AUDIO, "und", "140");
        SpyYandexVotOrchestrator spy = new SpyYandexVotOrchestrator(mNoopScheduler);
        VoiceTranslateController controller = createController(
                new AtomicReference<>(makeVideo("vid_s4", "Unknown Audio")),
                new AtomicReference<>(undAudio),
                new AtomicReference<>(Collections.singletonList(undAudio)),
                new AtomicReference<>(Collections.emptyList()),
                new AtomicReference<>(),
                spy,
                new SpyPlaybackAdapter()
        );

        controller.onVideoLoaded(controller.getPlayer().getVideo());
        ShadowLooper.idleMainLooper();

        assertEquals(0, spy.startedRequests.size());
        controller.onFinish();
    }

    @Test
    public void scenario5_unknownUnd_manualEnOverride_triggersRequestWithEn() {
        VotData.instance(mContext).setSourceLanguage("en");
        FormatItem undAudio = createFormat(FormatItem.TYPE_AUDIO, "und", "140");
        SpyYandexVotOrchestrator spy = new SpyYandexVotOrchestrator(mNoopScheduler);
        VoiceTranslateController controller = createController(
                new AtomicReference<>(makeVideo("vid_s5", "Unknown With Manual Override")),
                new AtomicReference<>(undAudio),
                new AtomicReference<>(Collections.singletonList(undAudio)),
                new AtomicReference<>(Collections.emptyList()),
                new AtomicReference<>(),
                spy,
                new SpyPlaybackAdapter()
        );

        controller.onVideoLoaded(controller.getPlayer().getVideo());
        ShadowLooper.idleMainLooper();

        assertEquals(1, spy.startedRequests.size());
        assertEquals("en", spy.startedRequests.get(0).getSourceLang());
        assertEquals("ru", spy.startedRequests.get(0).getTargetLang());
        controller.onFinish();
    }

    @Test
    public void scenario6_dualTrackRuDubbedAndEnOriginal_preferYoutubeAutoDubTrueVsFalse() {
        FormatItem ruDub = createFormat(FormatItem.TYPE_AUDIO, "ru (dubbed-auto)", "140-drc");
        FormatItem enOrig = createFormat(FormatItem.TYPE_AUDIO, "en (original)", "140-orig");

        // Case A: preferYoutubeAutoDub = true -> keep YouTube dub, 0 Yandex requests
        VotData.instance(mContext).setPreferYoutubeAutoDub(true);
        SpyYandexVotOrchestrator spyTrue = new SpyYandexVotOrchestrator(mNoopScheduler);
        AtomicReference<FormatItem> switchedTrue = new AtomicReference<>();
        VoiceTranslateController ctrlTrue = createController(
                new AtomicReference<>(makeVideo("vid_s6a", "Dual Track Prefer Dub")),
                new AtomicReference<>(ruDub),
                new AtomicReference<>(Arrays.asList(ruDub, enOrig)),
                new AtomicReference<>(Collections.emptyList()),
                switchedTrue,
                spyTrue,
                new SpyPlaybackAdapter()
        );

        ctrlTrue.onVideoLoaded(ctrlTrue.getPlayer().getVideo());
        ShadowLooper.idleMainLooper();

        assertEquals(0, spyTrue.startedRequests.size());
        assertSame(ruDub, switchedTrue.get());
        ctrlTrue.onFinish();

        // Case B: preferYoutubeAutoDub = false -> switch to EN original & 1 Yandex request (en -> ru)
        resetAllCaches();
        VoxTranslationServerFirstPipeline.setServerDatabaseForTesting(ZERO_NET_SERVER_DB);
        VotData votData = VotData.instance(mContext);
        votData.setAutoTranslateEnabled(true);
        votData.setPreferYoutubeAutoDub(false);
        votData.setSourceLanguage(VoxLanguagePolicy.LANG_AUTO);
        votData.setTargetLanguage("ru");

        SpyYandexVotOrchestrator spyFalse = new SpyYandexVotOrchestrator(mNoopScheduler);
        AtomicReference<FormatItem> switchedFalse = new AtomicReference<>();
        VoiceTranslateController ctrlFalse = createController(
                new AtomicReference<>(makeVideo("vid_s6b", "Dual Track Prefer Yandex")),
                new AtomicReference<>(ruDub),
                new AtomicReference<>(Arrays.asList(ruDub, enOrig)),
                new AtomicReference<>(Collections.emptyList()),
                switchedFalse,
                spyFalse,
                new SpyPlaybackAdapter()
        );

        ctrlFalse.onVideoLoaded(ctrlFalse.getPlayer().getVideo());
        ShadowLooper.idleMainLooper();

        assertSame(enOrig, switchedFalse.get());
        assertEquals(1, spyFalse.startedRequests.size());
        assertEquals("en", spyFalse.startedRequests.get(0).getSourceLang());
        assertEquals("ru", spyFalse.startedRequests.get(0).getTargetLang());
        ctrlFalse.onFinish();
    }

    @Test
    public void scenario7_absentOAuthToken_fallsBackSafelyToStandardVoice() {
        VotData votData = VotData.instance(mContext);
        votData.clearOAuthToken();
        assertFalse(votData.hasOAuthToken());
        assertFalse(votData.isLivelyVoiceEnabled());

        FormatItem enAudio = createFormat(FormatItem.TYPE_AUDIO, "en", "140");
        SpyYandexVotOrchestrator spy = new SpyYandexVotOrchestrator(mNoopScheduler);
        VoiceTranslateController controller = createController(
                new AtomicReference<>(makeVideo("vid_s7", "No OAuth Video")),
                new AtomicReference<>(enAudio),
                new AtomicReference<>(Collections.singletonList(enAudio)),
                new AtomicReference<>(Collections.emptyList()),
                new AtomicReference<>(),
                spy,
                new SpyPlaybackAdapter()
        );

        controller.onVideoLoaded(controller.getPlayer().getVideo());
        ShadowLooper.idleMainLooper();

        assertEquals(1, spy.startedRequests.size());
        assertFalse(spy.startedRequests.get(0).isUseLiveVoices());
        assertNull(spy.startedRequests.get(0).getOauthToken());
        assertEquals("en", spy.startedRequests.get(0).getSourceLang());
        controller.onFinish();
    }

    @Test
    public void scenario8_staleAsyncCallbackAfterSwitchingToVideo2_isIgnored() {
        FormatItem enAudio1 = createFormat(FormatItem.TYPE_AUDIO, "en", "140");
        FormatItem enAudio2 = createFormat(FormatItem.TYPE_AUDIO, "en", "140");
        Video video1 = makeVideo("vid_s8_1", "First Video");
        Video video2 = makeVideo("vid_s8_2", "Second Video");

        AtomicReference<Video> videoRef = new AtomicReference<>(video1);
        AtomicReference<FormatItem> audioRef = new AtomicReference<>(enAudio1);
        SpyYandexVotOrchestrator spy = new SpyYandexVotOrchestrator(mNoopScheduler);
        SpyPlaybackAdapter adapter = new SpyPlaybackAdapter();

        VoiceTranslateController controller = createController(
                videoRef,
                audioRef,
                new AtomicReference<>(Collections.singletonList(enAudio1)),
                new AtomicReference<>(Collections.emptyList()),
                new AtomicReference<>(),
                spy,
                adapter
        );

        controller.onVideoLoaded(video1);
        ShadowLooper.idleMainLooper();
        assertEquals(1, spy.startedRequests.size());
        long gen1 = controller.getNewBackendGenerationId();
        assertTrue(gen1 > 0);

        // Switch to video2 (starts gen2)
        videoRef.set(video2);
        audioRef.set(enAudio2);
        controller.onNewVideo(video2);
        controller.onVideoLoaded(video2);
        ShadowLooper.idleMainLooper();
        assertEquals(2, spy.startedRequests.size());
        long gen2 = controller.getNewBackendGenerationId();
        assertTrue(gen2 > gen1);

        // Late/stale READY and ERROR callbacks from gen1 (video1) must be completely ignored
        spy.emitAsyncState(YandexVotState.ready(
                gen1,
                "vid_s8_1",
                "https://youtu.be/vid_s8_1",
                "tx1",
                "https://vtrans.s3-private.mds.yandex.net/tts/prod/stale.mp3",
                false,
                false
        ));
        spy.emitAsyncState(YandexVotState.error(
                gen1,
                "vid_s8_1",
                "https://youtu.be/vid_s8_1",
                "stale_error",
                "network",
                false
        ));
        ShadowLooper.idleMainLooper();

        assertEquals("Current generation must remain gen2", gen2, controller.getNewBackendGenerationId());
        assertTrue("Stale READY callback must not reach playback adapter", adapter.readyStatesReceived.isEmpty());
        assertFalse(
                "Stale READY callback must not store a ready Hit in session cache for video1",
                VoxTranslationSessionCache.lookup("vid_s8_1", "https://youtu.be/vid_s8_1", "en", "ru", false)
                        instanceof VoxTranslationSessionCache.LookupResult.Hit
        );
        assertTrue("Controller must stay active on video2 after stale error for video1", controller.isNewBackendActive());
        controller.onFinish();
    }

    @Test
    public void scenario9_repeatedTriggerAndCancel_doesNotDuplicateOrLoop() {
        FormatItem enAudio = createFormat(FormatItem.TYPE_AUDIO, "en", "140");
        Video video = makeVideo("vid_s9", "Repeated Trigger Video");
        SpyYandexVotOrchestrator spy = new SpyYandexVotOrchestrator(mNoopScheduler);
        SpyPlaybackAdapter adapter = new SpyPlaybackAdapter();

        VoiceTranslateController controller = createController(
                new AtomicReference<>(video),
                new AtomicReference<>(enAudio),
                new AtomicReference<>(Collections.singletonList(enAudio)),
                new AtomicReference<>(Collections.emptyList()),
                new AtomicReference<>(),
                spy,
                adapter
        );

        // Repeated lifecycle triggers while request is in flight must not duplicate
        controller.onVideoLoaded(video);
        controller.onMetadata(null);
        controller.onTrackChanged(enAudio);
        controller.onVideoLoaded(video);
        ShadowLooper.idleMainLooper();

        assertEquals("Repeated triggers while pending must only start 1 request", 1, spy.startedRequests.size());

        // Cancel via user button toggle / session cancel must not loop or re-trigger
        controller.onButtonClicked(R.id.action_voice_translate, VoiceTranslateController.BTN_PENDING);
        ShadowLooper.idleMainLooper();

        assertTrue("Cancel must invoke orchestrator.cancel()", spy.cancelCount >= 1);
        assertFalse("Controller must leave new backend active state after cancel", controller.isNewBackendActive());
        assertEquals("Cancel must not re-trigger translation loop", 1, spy.startedRequests.size());
        controller.onFinish();
    }
}