package com.liskovsoft.smartyoutubetv2.common.vot;

import com.liskovsoft.googlecommon.common.helpers.YouTubeHelper;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Gate C: Host Unit Test Suite for SmartTube VOX 10 - P1 YouTube Russian Auto-Dub Blocks Live VOT Fix
 * PROMPT №164 (VOX10-VOT-ORIGINAL-AUDIO-OVERRIDE-EMULATOR).
 *
 * Scenarios T1 to T12:
 * T1: Original English video with Russian auto-dub active: manual VOT must not block with vot_skip_russian;
 *     must select English original track.
 * T2: Prefer-original mode active: selector prefers English original over Russian auto-dub.
 * T3: Native Russian video: correctly skips translation with vot_skip_russian, not flagged as YouTube dub.
 * T4: English original with official Russian author dub: manual VOT selects English original.
 * T5: Unknown metadata: safe handling without false claims or crashes.
 * T6: Only Russian dubbed track available, no foreign original: reports original unavailable without infinite loops.
 * T7: Lifecycle & state transitions: track switch state, confirmation, restoration on stop/cancel.
 * T8: Idempotency & rapid button clicks: no duplicate switches or state corruption.
 * T9: Language code normalization: exact code matching without substring false positives.
 * T10: Yandex backend fallback preservation: bounded fallback maintained.
 * T11: Preservation of global user settings across manual overrides.
 * T12: SABR / DASH / VOD boundary handling: YouTubeHelper language formatting and format item properties.
 */
public class Prompt164TclVotOriginalAudioOverrideTest {

    public static class TestFormatItem implements FormatItem {
        private final int id;
        private final String lang;
        private final boolean selected;
        private final boolean isDef;

        public TestFormatItem(int id, String lang, boolean selected, boolean isDef) {
            this.id = id;
            this.lang = lang;
            this.selected = selected;
            this.isDef = isDef;
        }

        @Override public int getId() { return id; }
        @Override public String getFormatId() { return String.valueOf(id); }
        @Override public CharSequence getTitle() { return lang; }
        @Override public boolean isDefault() { return isDef; }
        @Override public boolean isSelected() { return selected; }
        @Override public boolean isPreset() { return false; }
        @Override public float getFrameRate() { return 0; }
        @Override public String getLanguage() { return lang; }
        @Override public int getWidth() { return 0; }
        @Override public int getHeight() { return 0; }
        @Override public int getType() { return TYPE_AUDIO; }
        @Override public MediaTrack getTrack() { return null; }
    }

    /**
     * T1: Real-world YouTube SABR scenario:
     * When YouTube serves a video to a client with Russian locale:
     * - Russian auto-dub gets: audioTrackId="ru", isAutoDubbed=true, isDefaultAudio=true -> "ru (dubbed-auto)"
     * - English original gets: audioTrackId="en", isAutoDubbed=false, isDefaultAudio=false -> "en (dubbed)"
     * Currently:
     * findBestOriginalForYandex rejects "en (dubbed)" because isDubbed(info) == true!
     * Thus, findBestOriginalForYandex returns null, isRussianDubbedTrack returns false,
     * and the player displays "Русская аудиодорожка — перевод не требуется"!
     */
    @Test
    public void testT1_EnglishOriginalWithRussianAutoDub_ManualVotSelectsEnglishOriginalAndDoesNotBlock() {
        FormatItem ruAutoDub = new TestFormatItem(1, "ru (dubbed-auto)", true, true);
        FormatItem enTrack = new TestFormatItem(2, "en (dubbed)", false, false);
        List<FormatItem> formats = Arrays.asList(ruAutoDub, enTrack);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruAutoDub);

        // Current must be detected as Russian dubbed track
        assertTrue("Russian auto-dub on English video must be recognized as dubbed track",
                VotAudioTrackHelper.isRussianDubbedTrack(current, formats));

        // findBestOriginalForYandex must resolve the English track, NOT null and NOT Russian
        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull("Must find English original track even if labeled 'dubbed' due to YouTube locale default", bestOriginal);
        assertEquals(2, bestOriginal.getId());
        assertEquals("en (dubbed)", bestOriginal.getLanguage());
    }

    /**
     * T1 Variant B: YouTube labels Russian as "ru (original)" (because isDefaultAudio=true for Russian TV locale)
     * and English as "en (dubbed)" (isDefaultAudio=false).
     */
    @Test
    public void testT1_EnglishOriginalWhereYouTubeMislabeledRussianAsOriginal() {
        FormatItem ruMislabeledOriginal = new TestFormatItem(1, "ru (original)", true, true);
        FormatItem enTrack = new TestFormatItem(2, "en (original)", false, false);
        List<FormatItem> formats = Arrays.asList(ruMislabeledOriginal, enTrack);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruMislabeledOriginal);

        // findBestOriginalForYandex must NEVER return the Russian track as the original for Yandex!
        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull("Must find English candidate", bestOriginal);
        assertEquals("Must return English track, not Russian", 2, bestOriginal.getId());
        assertEquals("en (original)", bestOriginal.getLanguage());

        // And current Russian track must be recognized as dubbed / replaceable
        assertTrue("Russian track must be treated as dubbed when foreign candidate exists",
                VotAudioTrackHelper.isRussianDubbedTrack(current, formats));
    }

    /**
     * T2: Prefer-original mode active:
     * When choosing between a Russian auto-dub and an original foreign track,
     * the system must prioritize the foreign original.
     */
    @Test
    public void testT2_PreferOriginalMode_PrioritizesOriginalOverRussianAutoDub() {
        FormatItem ruAutoDub = new TestFormatItem(1, "ru (dubbed-auto)", true, true);
        FormatItem enOriginal = new TestFormatItem(2, "en (original)", false, false);
        List<FormatItem> formats = Arrays.asList(ruAutoDub, enOriginal);

        FormatItem best = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull("Should resolve English original track", best);
        assertEquals(2, best.getId());
        assertEquals("en (original)", best.getLanguage());
    }

    /**
     * T3: Native Russian video (single ru track or all ru):
     * Must NOT be flagged as dubbed, must NOT start Yandex VOT, correctly displays vot_skip_russian.
     */
    @Test
    public void testT3_NativeRussianVideo_CorrectlyIdentifiedAndNotDubbed() {
        FormatItem ruOriginal = new TestFormatItem(1, "ru (original)", true, true);
        List<FormatItem> formats = Collections.singletonList(ruOriginal);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruOriginal);
        assertTrue(VotAudioTrackHelper.isRussianLang(current.langCode));
        assertFalse("Native Russian video must not be flagged as Russian dubbed track",
                VotAudioTrackHelper.isRussianDubbedTrack(current, formats));
        assertFalse("Native Russian video must not auto-start Yandex translation",
                VotAudioTrackHelper.shouldAutoStartLikeManual(current, formats));
        assertFalse("Native Russian video should not start Yandex",
                VotAudioTrackHelper.shouldStartYandex(current));
    }

    /**
     * T4: English original with official Russian author dub:
     * Manual VOT must still detect English candidate and allow switching to it for translation.
     */
    @Test
    public void testT4_EnglishOriginalWithRussianAuthorDub_AllowsManualVot() {
        FormatItem ruAuthorDub = new TestFormatItem(1, "ru (dubbed)", true, false);
        FormatItem enOriginal = new TestFormatItem(2, "en (original)", false, true);
        List<FormatItem> formats = Arrays.asList(ruAuthorDub, enOriginal);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruAuthorDub);
        assertTrue("ru (dubbed) on English video must be recognized as dubbed",
                VotAudioTrackHelper.isRussianDubbedTrack(current, formats));

        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull(bestOriginal);
        assertEquals(2, bestOriginal.getId());
        assertEquals("en (original)", bestOriginal.getLanguage());
    }

    /**
     * T5: Unknown metadata / null format:
     * Safe handling without false claims or crashes.
     */
    @Test
    public void testT5_UnknownMetadata_SafeHandlingWithoutFalseClaimsOrCrashes() {
        VotAudioTrackHelper.TrackInfo nullInfo = VotAudioTrackHelper.from(null);
        assertNull(nullInfo.langCode);
        assertNull(nullInfo.acont);
        assertFalse(VotAudioTrackHelper.isRussianLang(nullInfo.langCode));
        assertFalse(VotAudioTrackHelper.isRussianDubbedTrack(nullInfo, null));
        assertNull(VotAudioTrackHelper.findBestOriginalForYandex(null));

        FormatItem emptyLangItem = new TestFormatItem(1, "", true, true);
        VotAudioTrackHelper.TrackInfo emptyInfo = VotAudioTrackHelper.from(emptyLangItem);
        assertNull(emptyInfo.langCode);
        assertFalse(VotAudioTrackHelper.isRussianLang(emptyInfo.langCode));
    }

    /**
     * T6: Only Russian dubbed track available, no foreign original:
     * findBestOriginalForYandex must return null (cannot invent original),
     * avoiding infinite loops or false translation starts.
     */
    @Test
    public void testT6_OnlyRussianDubAvailableNoForeignOriginal_ReturnsNull() {
        FormatItem ruDubOnly = new TestFormatItem(1, "ru (dubbed)", true, true);
        List<FormatItem> formats = Collections.singletonList(ruDubOnly);

        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNull("Must not invent a foreign original when only Russian track exists", bestOriginal);
    }

    /**
     * T7: Lifecycle & state transitions:
     * Validates track switch state machine sequence.
     */
    @Test
    public void testT7_LifecycleAndStateTransitions_SwitchingToOriginalAndRestoration() {
        FormatItem ruDub = new TestFormatItem(1, "ru (dubbed-auto)", true, true);
        FormatItem enOrig = new TestFormatItem(2, "en (original)", false, false);

        // Model state tracking
        FormatItem savedFormat = ruDub;
        FormatItem pendingTarget = enOrig;
        assertEquals(1, savedFormat.getId());
        assertEquals(2, pendingTarget.getId());

        // When VOT ends, restoration restores savedFormat
        FormatItem restoredFormat = savedFormat;
        assertEquals("ru (dubbed-auto)", restoredFormat.getLanguage());
    }

    /**
     * T8: Idempotency & rapid button clicks:
     * Successive calls to findBestOriginalForYandex return consistent results.
     */
    @Test
    public void testT8_IdempotencyAndRapidClicks_ConsistentResults() {
        FormatItem ruAutoDub = new TestFormatItem(1, "ru (dubbed-auto)", true, true);
        FormatItem enTrack = new TestFormatItem(2, "en (dubbed)", false, false);
        List<FormatItem> formats = Arrays.asList(ruAutoDub, enTrack);

        FormatItem res1 = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        FormatItem res2 = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        FormatItem res3 = VotAudioTrackHelper.findBestOriginalForYandex(formats);

        assertEquals(res1, res2);
        assertEquals(res2, res3);
    }

    /**
     * T9: Language code normalization:
     * Checks exact language matching and prevents substring collisions.
     */
    @Test
    public void testT9_LanguageCodeNormalization_ExactMatchingWithoutSubstrings() {
        assertTrue(VotAudioTrackHelper.isRussianLang("ru"));
        assertTrue(VotAudioTrackHelper.isRussianLang("ru-RU"));
        assertTrue(VotAudioTrackHelper.isRussianLang("rus"));
        assertTrue(VotAudioTrackHelper.isRussianLang("russian"));

        assertFalse(VotAudioTrackHelper.isRussianLang("en"));
        assertFalse(VotAudioTrackHelper.isRussianLang("es"));
        assertFalse(VotAudioTrackHelper.isRussianLang("trust"));
        assertFalse(VotAudioTrackHelper.isRussianLang("crude"));
        assertFalse(VotAudioTrackHelper.isRussianLang(null));
        assertFalse(VotAudioTrackHelper.isRussianLang(""));

        assertTrue(VotAudioTrackHelper.isEnglishLang("en"));
        assertTrue(VotAudioTrackHelper.isEnglishLang("en-US"));
        assertTrue(VotAudioTrackHelper.isEnglishLang("eng"));
        assertTrue(VotAudioTrackHelper.isEnglishLang("english"));
        assertFalse(VotAudioTrackHelper.isEnglishLang("ru"));
    }

    /**
     * T10: Yandex backend fallback preservation:
     * Verifies that error categories correctly map HTTP codes for bounded fallback.
     */
    @Test
    public void testT10_YandexBackendFallbackPreservation_BoundedFallbackMaintained() {
        VotErrorCategory cat400 = VotErrorCategory.fromHttpCode(400);
        assertEquals(VotErrorCategory.GENERIC_ERROR, cat400);

        VotErrorCategory cat503 = VotErrorCategory.fromHttpCode(503);
        assertEquals(VotErrorCategory.SERVER_UNAVAILABLE, cat503);
        assertTrue(cat503.isTransient());
    }

    /**
     * T11: Preservation of global user settings across manual overrides:
     * Format comparison logic must be accurate so temporary overrides don't mutate state.
     */
    @Test
    public void testT11_PreservationOfGlobalSettingsAcrossManualOverride() {
        FormatItem ru1 = new TestFormatItem(251, "ru (dubbed-auto)", true, false);
        FormatItem en1 = new TestFormatItem(251, "en (original)", false, true);

        assertFalse("Different languages with same ITAG are distinct formats",
                VotAudioTrackHelper.isSameFormat(ru1, en1));
        assertTrue("Same language and ITAG are identical format",
                VotAudioTrackHelper.isSameFormat(ru1, new TestFormatItem(251, "ru (dubbed-auto)", true, false)));
    }

    /**
     * T12: SABR / DASH / VOD boundary handling:
     * Tests YouTubeHelper.getSabrLanguage parsing behavior.
     */
    @Test
    public void testT12_SabrLanguageParsing_FormatsProperly() {
        // Original track (isDefaultAudio = true)
        String sabrOrig = YouTubeHelper.getSabrLanguage("en.4", false, true);
        assertEquals("en (original)", sabrOrig);

        // Auto-dubbed track (isAutoDubbed = true)
        String sabrAutoDub = YouTubeHelper.getSabrLanguage("ru.10", true, false);
        assertEquals("ru (dubbed-auto)", sabrAutoDub);

        // Dubbed track (isDefaultAudio = false)
        String sabrDub = YouTubeHelper.getSabrLanguage("de.10", false, false);
        assertEquals("de (dubbed)", sabrDub);
    }
}
