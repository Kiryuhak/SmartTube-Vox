package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.Context;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData;
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy;
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguageCache;
import com.liskovsoft.youtubeapi.videoinfo.models.TranslatedCaptionTrack;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * VOX14-R190 causal regression test for VOT auto-language resolution on single-track videos,
 * explicit Original language override in auto mode, translated-caption exclusion, and safe unknown.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class VoiceTranslateAutoLanguageR190Test {

    private Context mContext;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        AppPrefs.unhold();
        VotData.resetForTesting();
        VoxVideoLanguageCache.getInstance(mContext).clear();

        VotData votData = VotData.instance(mContext);
        votData.setAutoTranslateEnabled(true);
        votData.setAutoActivateReadyTranslation(true);
        votData.setPreferYoutubeAutoDub(false);
        votData.setSourceLanguage(VoxLanguagePolicy.LANG_AUTO);
        votData.setTargetLanguage("ru");
    }

    @After
    public void tearDown() {
        VoxVideoLanguageCache.getInstance(mContext).clear();
        VotData.resetForTesting();
        AppPrefs.unhold();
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
                        case "getId":
                            return id;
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

    private static VoiceTranslateController createController(
            Context context,
            Video video,
            AtomicReference<FormatItem> audioRef,
            AtomicReference<List<FormatItem>> audioListRef,
            AtomicReference<List<FormatItem>> subListRef) {
        PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getVideo":
                            return video;
                        case "getAudioFormat":
                            return audioRef.get();
                        case "getAudioFormats":
                            return audioListRef.get();
                        case "getSubtitleFormats":
                            return subListRef.get();
                        case "getDurationMs":
                            return 586_000L;
                        case "containsMedia":
                        case "getPlayWhenReady":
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

        return new VoiceTranslateController() {
            @Override
            public Context getContext() {
                return context;
            }

            @Override
            public PlaybackView getPlayer() {
                return player;
            }
        };
    }

    private static boolean isArmed(VoiceTranslateController controller) throws Exception {
        Field f = VoiceTranslateController.class.getDeclaredField("mArmed");
        f.setAccessible(true);
        return f.getBoolean(controller);
    }

    private static void invokeTryApplyAutoTranslate(VoiceTranslateController controller, boolean fromTrackChange) throws Exception {
        Method m = VoiceTranslateController.class.getDeclaredMethod("tryApplyAutoTranslate", boolean.class);
        m.setAccessible(true);
        m.invoke(controller, fromTrackChange);
    }

    @Test
    public void singleTrack_nullAudioLang_withEnglishSubtitles_armsAutoTranslation() throws Exception {
        Video video = new Video();
        video.videoId = "BHOw09O3ZsI";
        video.title = "Atomic Operations - Computerphile";

        FormatItem nullAudio = createFormat(FormatItem.TYPE_AUDIO, null, "140");
        FormatItem enSub = createFormat(FormatItem.TYPE_SUBTITLE, "English (auto-generated)", "a.en");

        VoiceTranslateController controller = createController(
                mContext,
                video,
                new AtomicReference<>(nullAudio),
                new AtomicReference<>(Collections.singletonList(nullAudio)),
                new AtomicReference<>(Collections.singletonList(enSub))
        );

        controller.onVideoLoaded(video);
        invokeTryApplyAutoTranslate(controller, false);

        assertTrue("Auto-translate must arm when single-track audio lang is null but non-translated English subtitle is present",
                isArmed(controller));
        assertEquals("en", VoxVideoLanguageCache.getInstance(mContext).getLanguage("BHOw09O3ZsI"));
        controller.onFinish();
    }

    @Test
    public void singleTrack_nullAudioLang_explicitEnglishOverride_armsAutoTranslation() throws Exception {
        VotData.instance(mContext).setSourceLanguage("en");

        Video video = new Video();
        video.videoId = "BHOw09O3ZsI";
        video.title = "Atomic Operations - Computerphile";

        FormatItem nullAudio = createFormat(FormatItem.TYPE_AUDIO, null, "140");

        VoiceTranslateController controller = createController(
                mContext,
                video,
                new AtomicReference<>(nullAudio),
                new AtomicReference<>(Collections.singletonList(nullAudio)),
                new AtomicReference<>(Collections.emptyList())
        );

        controller.onVideoLoaded(video);
        invokeTryApplyAutoTranslate(controller, false);

        assertTrue("Auto-translate must arm when user explicitly selected Original language = en even without track lang metadata",
                isArmed(controller));
        controller.onFinish();
    }

    @Test
    public void singleTrack_onlyTranslatedSubtitles_staysSafeUnknownAndUnarmed() throws Exception {
        Video video = new Video();
        video.videoId = "unknownVid01";
        video.title = "Technical Talk";

        FormatItem nullAudio = createFormat(FormatItem.TYPE_AUDIO, null, "140");
        FormatItem translatedSub = createFormat(FormatItem.TYPE_SUBTITLE, "ru" + TranslatedCaptionTrack.TRANSLATE_MARKER, "t.ru");

        VoiceTranslateController controller = createController(
                mContext,
                video,
                new AtomicReference<>(nullAudio),
                new AtomicReference<>(Collections.singletonList(nullAudio)),
                new AtomicReference<>(Collections.singletonList(translatedSub))
        );

        controller.onVideoLoaded(video);
        invokeTryApplyAutoTranslate(controller, false);

        assertFalse("Must NOT guess language or arm auto-translate from translated captions only",
                isArmed(controller));
        assertEquals(null, VoxVideoLanguageCache.getInstance(mContext).getLanguage("unknownVid01"));
        controller.onFinish();
    }

    @Test
    public void delayedSubtitleMetadata_onTrackChanged_armsAfterPreviousMiss() throws Exception {
        Video video = new Video();
        video.videoId = "delayedVid01";
        video.title = "Delayed Metadata Talk";

        FormatItem nullAudio = createFormat(FormatItem.TYPE_AUDIO, null, "140");
        AtomicReference<List<FormatItem>> subRef = new AtomicReference<>(Collections.emptyList());

        VoiceTranslateController controller = createController(
                mContext,
                video,
                new AtomicReference<>(nullAudio),
                new AtomicReference<>(Collections.singletonList(nullAudio)),
                subRef
        );

        controller.onVideoLoaded(video);
        invokeTryApplyAutoTranslate(controller, false);
        assertFalse("Must remain unarmed while metadata is missing", isArmed(controller));

        // Later track metadata arrives
        subRef.set(Arrays.asList(
                createFormat(FormatItem.TYPE_SUBTITLE, "ru" + TranslatedCaptionTrack.TRANSLATE_MARKER, "t.ru"),
                createFormat(FormatItem.TYPE_SUBTITLE, "en", "en")
        ));
        invokeTryApplyAutoTranslate(controller, true);

        assertTrue("Delayed non-translated subtitle metadata must arm auto-translate on track change",
                isArmed(controller));
        controller.onFinish();
    }

    @Test
    public void normalizeToRequestLang_handlesParentheticalAutoGeneratedLabels() {
        assertEquals("en", VoxLanguagePolicy.normalizeToRequestLang("English (auto-generated)"));
        assertEquals("en", VoxLanguagePolicy.normalizeToRequestLang("English (United Kingdom)"));
        assertEquals("en", VoxLanguagePolicy.normalizeToRequestLang("en-US"));
        assertEquals("auto", VoxLanguagePolicy.normalizeToRequestLang("und"));
    }

    @Test
    public void singleTrack_conflictingNonTranslatedSubtitles_staysSafeUnknownAndUnarmed() throws Exception {
        Video video = new Video();
        video.videoId = "conflictVid01";
        video.title = "Multilingual Captions Talk";

        FormatItem nullAudio = createFormat(FormatItem.TYPE_AUDIO, null, "140");
        List<FormatItem> conflictingSubs = Arrays.asList(
                createFormat(FormatItem.TYPE_SUBTITLE, "en", "en"),
                createFormat(FormatItem.TYPE_SUBTITLE, "es", "es")
        );

        VoiceTranslateController controller = createController(
                mContext,
                video,
                new AtomicReference<>(nullAudio),
                new AtomicReference<>(Collections.singletonList(nullAudio)),
                new AtomicReference<>(conflictingSubs)
        );

        controller.onVideoLoaded(video);
        invokeTryApplyAutoTranslate(controller, false);

        assertFalse("Must NOT guess language when multiple conflicting non-translated captions exist",
                isArmed(controller));
        assertEquals(null, VoxVideoLanguageCache.getInstance(mContext).getLanguage("conflictVid01"));
        controller.onFinish();
    }

    @Test
    public void russianDubSelected_withExplicitEnglishOverride_switchesToOriginalAndArmsVot() throws Exception {
        VotData.instance(mContext).setSourceLanguage("en");
        VotData.instance(mContext).setPreferYoutubeAutoDub(false);

        Video video = new Video();
        video.videoId = "dubOverride01";
        video.title = "English Video With Russian Dub";

        FormatItem ruDub = createFormat(FormatItem.TYPE_AUDIO, "ru (dubbed-auto)", "140-drc");
        FormatItem enOrig = createFormat(FormatItem.TYPE_AUDIO, "en (original)", "140-orig");
        AtomicReference<FormatItem> currentAudio = new AtomicReference<>(ruDub);
        AtomicReference<FormatItem> switchedTo = new AtomicReference<>();

        PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getVideo":
                            return video;
                        case "getAudioFormat":
                            return currentAudio.get();
                        case "getAudioFormats":
                            return Arrays.asList(ruDub, enOrig);
                        case "getSubtitleFormats":
                            return Collections.emptyList();
                        case "setFormat":
                            if (args != null && args.length == 1 && args[0] instanceof FormatItem) {
                                switchedTo.set((FormatItem) args[0]);
                                currentAudio.set((FormatItem) args[0]);
                            }
                            return null;
                        case "getDurationMs":
                            return 586_000L;
                        case "containsMedia":
                        case "getPlayWhenReady":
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

        controller.onVideoLoaded(video);
        invokeTryApplyAutoTranslate(controller, false);

        org.junit.Assert.assertSame("Selected Russian dub must switch to original track even with explicit en override",
                enOrig, switchedTo.get());
        controller.onFinish();
    }

    @Test
    public void russianDubSelected_undAndNullOriginal_withExplicitEnglishOverride_switchesToOriginalAndArmsVot() throws Exception {
        VotData.instance(mContext).setSourceLanguage("en");
        VotData.instance(mContext).setPreferYoutubeAutoDub(false);

        for (String origLabel : new String[]{"und (original)", " (original)"}) {
            Video video = new Video();
            video.videoId = "dubNullOrig01";
            video.title = "English Video With Russian Dub And Untagged Original";

            FormatItem ruDub = createFormat(FormatItem.TYPE_AUDIO, "ru (dubbed-auto)", "140-drc");
            FormatItem untaggedOrig = createFormat(FormatItem.TYPE_AUDIO, origLabel, "140-orig");
            AtomicReference<FormatItem> currentAudio = new AtomicReference<>(ruDub);
            AtomicReference<FormatItem> switchedTo = new AtomicReference<>();

            PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                    PlaybackView.class.getClassLoader(),
                    new Class<?>[]{PlaybackView.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getVideo":
                                return video;
                            case "getAudioFormat":
                                return currentAudio.get();
                            case "getAudioFormats":
                                return Arrays.asList(ruDub, untaggedOrig);
                            case "getSubtitleFormats":
                                return Collections.emptyList();
                            case "setFormat":
                                if (args != null && args.length == 1 && args[0] instanceof FormatItem) {
                                    switchedTo.set((FormatItem) args[0]);
                                    currentAudio.set((FormatItem) args[0]);
                                }
                                return null;
                            case "getDurationMs":
                                return 586_000L;
                            case "containsMedia":
                            case "getPlayWhenReady":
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

            controller.onVideoLoaded(video);
            invokeTryApplyAutoTranslate(controller, false);

            org.junit.Assert.assertSame("Selected Russian dub must switch to untagged original (" + origLabel + ") with explicit en override",
                    untaggedOrig, switchedTo.get());
            assertTrue("VOT must arm after switching to untagged original with explicit en override (" + origLabel + ")",
                    isArmed(controller));
            controller.onFinish();
        }
    }

    @Test
    public void russianDubSelected_undOriginal_withoutExplicitOverride_keepsYoutubeDub() throws Exception {
        VotData.instance(mContext).setSourceLanguage(VoxLanguagePolicy.LANG_AUTO);
        VotData.instance(mContext).setPreferYoutubeAutoDub(false);

        Video video = new Video();
        video.videoId = "dubUndAuto01";
        video.title = "Unknown Original Video With Russian Dub";

        FormatItem ruDub = createFormat(FormatItem.TYPE_AUDIO, "ru (dubbed-auto)", "140-drc");
        FormatItem undOrig = createFormat(FormatItem.TYPE_AUDIO, "und (original)", "140-orig");
        AtomicReference<FormatItem> switchedTo = new AtomicReference<>();

        PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getVideo":
                            return video;
                        case "getAudioFormat":
                            return ruDub;
                        case "getAudioFormats":
                            return Arrays.asList(ruDub, undOrig);
                        case "getSubtitleFormats":
                            return Collections.emptyList();
                        case "setFormat":
                            if (args != null && args.length == 1 && args[0] instanceof FormatItem) {
                                switchedTo.set((FormatItem) args[0]);
                            }
                            return null;
                        case "getDurationMs":
                            return 586_000L;
                        case "containsMedia":
                        case "getPlayWhenReady":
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

        controller.onVideoLoaded(video);
        invokeTryApplyAutoTranslate(controller, false);

        org.junit.Assert.assertNull("Without explicit override, und original must NOT switch off Russian dub",
                switchedTo.get());
        assertFalse("Without explicit override, und original must remain unarmed", isArmed(controller));
        controller.onFinish();
    }

    @Test
    public void randomNullTrackWithoutOriginalRole_notReturnedAsOriginal() {
        FormatItem ruDub = createFormat(FormatItem.TYPE_AUDIO, "ru (dubbed-auto)", "140-drc");
        FormatItem randomNull = createFormat(FormatItem.TYPE_AUDIO, null, "140-unk");
        FormatItem randomUnd = createFormat(FormatItem.TYPE_AUDIO, "und", "140-und");
        FormatItem explicitOrig = createFormat(FormatItem.TYPE_AUDIO, "(original)", "140-orig");

        org.junit.Assert.assertNull(
                "Random null/und track without explicit original role must not be picked as original",
                com.liskovsoft.smartyoutubetv2.common.vot.VotAudioTrackHelper.findBestOriginalForYandex(
                        Arrays.asList(ruDub, randomNull, randomUnd)
                )
        );
        org.junit.Assert.assertSame(
                "Explicit (original) track with null lang must be returned when no foreign lang track exists",
                explicitOrig,
                com.liskovsoft.smartyoutubetv2.common.vot.VotAudioTrackHelper.findBestOriginalForYandex(
                        Arrays.asList(ruDub, randomNull, explicitOrig)
                )
        );
    }

    @Test
    public void nativeRussianOriginal_withUndSecondaryTrackAndOverride_notMisclassifiedAsDubbed() {
        FormatItem ruOrig = createFormat(FormatItem.TYPE_AUDIO, "ru (original)", "140-ru");
        FormatItem undTrack = createFormat(FormatItem.TYPE_AUDIO, "und (original)", "140-und");

        assertFalse(
                "Native ru (original) must not be misclassified as dubbed due to und secondary track",
                com.liskovsoft.smartyoutubetv2.common.vot.VotAudioTrackHelper.isRussianDubbedTrack(
                        com.liskovsoft.smartyoutubetv2.common.vot.VotAudioTrackHelper.from(ruOrig),
                        Arrays.asList(ruOrig, undTrack)
                )
        );
    }

    @Test
    public void unicodeHyphenRegionalTag_enUs_armsAutoTranslationAndNormalizesToEn() throws Exception {
        assertEquals("en", VoxLanguagePolicy.normalizeToRequestLang("en\u2010us"));
        assertEquals("zh", VoxLanguagePolicy.normalizeToRequestLang("zh\u2011Hant_TW"));
        assertTrue(VoxLanguagePolicy.isSupportedTranslationSource("en\u2010us"));
        assertTrue(VoxLanguagePolicy.shouldSkipAutoTranslate("en\u2010US", "en", null));

        Video video = new Video();
        video.videoId = "aircAruvnKk";
        video.title = "But what is a neural network? | Deep learning chapter 1";

        FormatItem unicodeEnAudio = createFormat(FormatItem.TYPE_AUDIO, "en\u2010us", "140");

        VoiceTranslateController controller = createController(
                mContext,
                video,
                new AtomicReference<>(unicodeEnAudio),
                new AtomicReference<>(Collections.singletonList(unicodeEnAudio)),
                new AtomicReference<>(Collections.emptyList())
        );

        controller.onVideoLoaded(video);
        invokeTryApplyAutoTranslate(controller, false);

        assertTrue("Auto-translate must arm when audio track has Unicode hyphen tag en\\u2010us",
                isArmed(controller));
        assertEquals("en", VoxVideoLanguageCache.getInstance(mContext).getLanguage("aircAruvnKk"));
        controller.onFinish();
    }
}
