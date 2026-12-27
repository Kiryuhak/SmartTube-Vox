package com.liskovsoft.smartyoutubetv2.common.vot;

import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class VotAudioTrackHelperTest {

    private static class TestFormatItem implements FormatItem {
        private final int id;
        private final String lang;
        private final boolean selected;
        private final boolean isDef;

        TestFormatItem(int id, String lang, boolean selected, boolean isDef) {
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

    @Test
    public void testNativeRussianVideoNotDubbed() {
        FormatItem ruOriginal = new TestFormatItem(1, "ru (original)", true, true);
        List<FormatItem> formats = Arrays.asList(ruOriginal);

        VotAudioTrackHelper.TrackInfo info = VotAudioTrackHelper.from(ruOriginal);
        assertTrue(VotAudioTrackHelper.isRussianLang(info.langCode));
        assertTrue(VotAudioTrackHelper.isRussianOriginal(info));
        assertFalse("Native Russian video must not be flagged as Russian dubbed track",
                VotAudioTrackHelper.isRussianDubbedTrack(info, formats));
    }

    @Test
    public void testNativeRussianWithoutExplicitTagNotDubbed() {
        FormatItem ruPlain = new TestFormatItem(1, "ru", true, true);
        List<FormatItem> formats = Arrays.asList(ruPlain);

        VotAudioTrackHelper.TrackInfo info = VotAudioTrackHelper.from(ruPlain);
        assertTrue(VotAudioTrackHelper.isRussianLang(info.langCode));
        assertFalse("Plain Russian single track must not be flagged as dubbed",
                VotAudioTrackHelper.isRussianDubbedTrack(info, formats));
    }

    @Test
    public void testNativeRussianWithEnglishDubNotDubbed() {
        FormatItem ruOriginal = new TestFormatItem(1, "ru (original)", true, true);
        FormatItem enDubbed = new TestFormatItem(2, "en (dubbed)", false, false);
        List<FormatItem> formats = Arrays.asList(ruOriginal, enDubbed);

        VotAudioTrackHelper.TrackInfo info = VotAudioTrackHelper.from(ruOriginal);
        assertFalse("Original Russian track on multi-audio must not be flagged as Russian dubbed track",
                VotAudioTrackHelper.isRussianDubbedTrack(info, formats));
    }

    @Test
    public void testEnglishVideoWithRussianDubbedIsDetected() {
        FormatItem enOriginal = new TestFormatItem(1, "en (original)", false, true);
        FormatItem ruDubbed = new TestFormatItem(2, "ru (dubbed)", true, false);
        List<FormatItem> formats = Arrays.asList(enOriginal, ruDubbed);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruDubbed);
        assertTrue("Russian dub track on English video must be detected",
                VotAudioTrackHelper.isRussianDubbedTrack(current, formats));

        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull(bestOriginal);
        assertEquals(1, bestOriginal.getId());
        assertEquals("en (original)", bestOriginal.getLanguage());
    }

    @Test
    public void testEnglishVideoWithRussianAutoDubIsDetected() {
        FormatItem enOriginal = new TestFormatItem(1, "en (original)", false, true);
        FormatItem ruAutoDub = new TestFormatItem(2, "ru (dubbed-auto)", true, false);
        List<FormatItem> formats = Arrays.asList(enOriginal, ruAutoDub);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruAutoDub);
        assertTrue("Russian auto-dub track on English video must be detected",
                VotAudioTrackHelper.isRussianDubbedTrack(current, formats));

        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull(bestOriginal);
        assertEquals("en (original)", bestOriginal.getLanguage());
    }

    @Test
    public void testSpanishVideoWithRussianDubIsDetected() {
        FormatItem esOriginal = new TestFormatItem(1, "es (original)", false, true);
        FormatItem ruDubbed = new TestFormatItem(2, "ru (dubbed)", true, false);
        List<FormatItem> formats = Arrays.asList(esOriginal, ruDubbed);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruDubbed);
        assertTrue(VotAudioTrackHelper.isRussianDubbedTrack(current, formats));

        FormatItem bestOriginal = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull(bestOriginal);
        assertEquals("es (original)", bestOriginal.getLanguage());
    }

    @Test
    public void testEnglishTrackSelectedNotRussianDub() {
        FormatItem enOriginal = new TestFormatItem(1, "en (original)", true, true);
        List<FormatItem> formats = Arrays.asList(enOriginal);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(enOriginal);
        assertFalse("English track must not be flagged as Russian dubbed",
                VotAudioTrackHelper.isRussianDubbedTrack(current, formats));
    }

    @Test
    public void testAutoTranslateLeavesRussianDubUntouched() {
        FormatItem enOriginal = new TestFormatItem(1, "en (original)", false, true);
        FormatItem ruDubbed = new TestFormatItem(2, "ru (dubbed)", true, false);
        List<FormatItem> formats = Arrays.asList(enOriginal, ruDubbed);

        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruDubbed);
        // shouldAutoStartLikeManual should return false when Russian track is active
        assertFalse("Auto VOT must not auto-start when Russian dub is selected",
                VotAudioTrackHelper.shouldAutoStartLikeManual(current, formats));
    }

    @Test
    public void testMultipleDubTracksPrefersEnglishOriginal() {
        FormatItem esDubbed = new TestFormatItem(1, "es (dubbed)", false, false);
        FormatItem ruDubbed = new TestFormatItem(2, "ru (dubbed)", true, false);
        FormatItem enOriginal = new TestFormatItem(3, "en (original)", false, true);
        FormatItem deDubbed = new TestFormatItem(4, "de (dubbed)", false, false);
        List<FormatItem> formats = Arrays.asList(esDubbed, ruDubbed, enOriginal, deDubbed);

        FormatItem best = VotAudioTrackHelper.findBestOriginalForYandex(formats);
        assertNotNull("Must find original track when multiple dubs exist", best);
        assertEquals(3, best.getId());
        assertEquals("en (original)", best.getLanguage());

        // And verify ruDubbed is recognized as dubbed
        VotAudioTrackHelper.TrackInfo current = VotAudioTrackHelper.from(ruDubbed);
        assertTrue("ru (dubbed) must be detected as Russian dubbed track",
                VotAudioTrackHelper.isRussianDubbedTrack(current, formats));
    }

    @Test
    public void testNoTitleParsingUsed() {
        // Track where format.getLanguage() is null, but title has Russian text
        FormatItem trackWithoutLang = new TestFormatItem(1, null, true, true) {
            @Override public CharSequence getTitle() { return "Русский перевод (dubbed)"; }
        };
        VotAudioTrackHelper.TrackInfo info = VotAudioTrackHelper.from(trackWithoutLang);
        assertNull("Language code must not be extracted from human-readable title", info.langCode);
        assertFalse("Must not be detected as Russian language without structured metadata",
                VotAudioTrackHelper.isRussianLang(info.langCode));
    }

    @Test
    public void testIsSameFormat_RussianAndEnglishSameItag251_ReturnsFalse() {
        FormatItem ruDubbed = new TestFormatItem(251, "ru (dubbed)", true, false);
        FormatItem enOriginal = new TestFormatItem(251, "en (original)", false, true);

        assertFalse("Russian dub and English original sharing ITAG 251 must not be considered the same format",
                VotAudioTrackHelper.isSameFormat(ruDubbed, enOriginal));
        assertFalse("Symmetric check must also return false",
                VotAudioTrackHelper.isSameFormat(enOriginal, ruDubbed));
    }

    @Test
    public void testIsSameFormat_SameRealAudioTrack_ReturnsTrue() {
        FormatItem ruDubbed1 = new TestFormatItem(251, "ru (dubbed)", true, false);
        FormatItem ruDubbed2 = new TestFormatItem(251, "ru (dubbed)", true, false);

        assertTrue("Identical audio tracks with same language and ITAG must return true",
                VotAudioTrackHelper.isSameFormat(ruDubbed1, ruDubbed2));
    }

    @Test
    public void testIsSameFormat_DifferentItags_ReturnsFalse() {
        FormatItem en251 = new TestFormatItem(251, "en (original)", true, false);
        FormatItem en140 = new TestFormatItem(140, "en (original)", false, false);

        assertFalse("Different ITAGs must return false even if language matches",
                VotAudioTrackHelper.isSameFormat(en251, en140));
    }

    @Test
    public void testIsSameFormat_SameLanguageDifferentContent_ReturnsFalse() {
        FormatItem enOriginal = new TestFormatItem(251, "en (original)", true, false);
        FormatItem enDubbed = new TestFormatItem(251, "en (dubbed)", false, false);

        assertFalse("Original vs dubbed of same language and ITAG must not match",
                VotAudioTrackHelper.isSameFormat(enOriginal, enDubbed));
    }

    @Test
    public void testIsSameFormat_NullHandling() {
        FormatItem item = new TestFormatItem(251, "en", true, false);
        assertFalse(VotAudioTrackHelper.isSameFormat(null, item));
        assertFalse(VotAudioTrackHelper.isSameFormat(item, null));
        assertFalse(VotAudioTrackHelper.isSameFormat(null, null));
        assertTrue(VotAudioTrackHelper.isSameFormat(item, item));
    }

    @Test
    public void testArabicAndUkrainianLanguageDetection() {
        assertTrue(VotAudioTrackHelper.isArabicLang("ar"));
        assertTrue(VotAudioTrackHelper.isArabicLang("ar-SA"));
        assertTrue(VotAudioTrackHelper.isArabicLang("ar-EG"));
        assertTrue(VotAudioTrackHelper.isArabicLang("ara"));
        assertTrue(VotAudioTrackHelper.isArabicLang("arabic"));
        assertFalse(VotAudioTrackHelper.isArabicLang("en"));
        assertFalse(VotAudioTrackHelper.isArabicLang("ru"));
        assertFalse(VotAudioTrackHelper.isArabicLang(null));

        assertTrue(VotAudioTrackHelper.isUkrainianLang("uk"));
        assertTrue(VotAudioTrackHelper.isUkrainianLang("uk-UA"));
        assertTrue(VotAudioTrackHelper.isUkrainianLang("ukr"));
        assertTrue(VotAudioTrackHelper.isUkrainianLang("ukrainian"));
        assertFalse(VotAudioTrackHelper.isUkrainianLang("ru"));
        assertFalse(VotAudioTrackHelper.isUkrainianLang("be"));
        assertFalse(VotAudioTrackHelper.isUkrainianLang(null));
    }

    @Test
    public void testBcp47RussianOriginalWithEnglishDubNotDubbed() {
        FormatItem ruOriginal = new TestFormatItem(1, "ru-RU (original)", true, true);
        FormatItem enDubbed = new TestFormatItem(2, "en-US (dubbed)", false, false);
        List<FormatItem> formats = Arrays.asList(ruOriginal, enDubbed);

        VotAudioTrackHelper.TrackInfo info = VotAudioTrackHelper.from(ruOriginal);
        assertFalse(VotAudioTrackHelper.isRussianDubbedTrack(info, formats));
    }

    @Test
    public void testMultiRussianTracksOriginalVsDubbed() {
        FormatItem ruOriginal = new TestFormatItem(1, "ru (original)", true, true);
        FormatItem ruDubbed = new TestFormatItem(2, "ru (dubbed)", false, false);
        FormatItem enDubbed = new TestFormatItem(3, "en (dubbed)", false, false);
        List<FormatItem> formats = Arrays.asList(ruOriginal, ruDubbed, enDubbed);

        assertFalse(VotAudioTrackHelper.isRussianDubbedTrack(VotAudioTrackHelper.from(ruOriginal), formats));
        assertTrue(VotAudioTrackHelper.isRussianDubbedTrack(VotAudioTrackHelper.from(ruDubbed), formats));
    }

    @Test
    public void testSpanishOriginalWithRussianAutoDubIsDetected() {
        FormatItem esOriginal = new TestFormatItem(1, "es (original)", false, true);
        FormatItem ruAutoDub = new TestFormatItem(2, "ru (dubbed-auto)", true, false);
        List<FormatItem> formats = Arrays.asList(esOriginal, ruAutoDub);

        assertTrue(VotAudioTrackHelper.isRussianDubbedTrack(VotAudioTrackHelper.from(ruAutoDub), formats));
    }

    @Test
    public void testIsRussianDubbedTrackNullAndEmptySafety() {
        FormatItem ruOriginal = new TestFormatItem(1, "ru (original)", true, true);
        assertFalse(VotAudioTrackHelper.isRussianDubbedTrack(null, Arrays.asList(ruOriginal)));
        assertFalse(VotAudioTrackHelper.isRussianDubbedTrack(VotAudioTrackHelper.from(ruOriginal), null));
        assertFalse(VotAudioTrackHelper.isRussianDubbedTrack(VotAudioTrackHelper.from(ruOriginal), Arrays.<FormatItem>asList()));
    }

    @Test
    public void testRussianOriginalWithUntaggedEnglishTrackNotDubbed() {
        FormatItem ruOriginal = new TestFormatItem(1, "ru (original)", true, true);
        FormatItem enUntagged = new TestFormatItem(2, "en", false, false);
        List<FormatItem> formats = Arrays.asList(ruOriginal, enUntagged);

        assertFalse(VotAudioTrackHelper.isRussianDubbedTrack(VotAudioTrackHelper.from(ruOriginal), formats));
    }
}
