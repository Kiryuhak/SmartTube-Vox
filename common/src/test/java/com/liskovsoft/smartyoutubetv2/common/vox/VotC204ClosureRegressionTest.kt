package com.liskovsoft.smartyoutubetv2.common.vox

import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter
import com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.PlayerSettingsPresenter
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData
import com.liskovsoft.smartyoutubetv2.common.utils.Utils
import com.liskovsoft.smartyoutubetv2.common.vot.VotAudioTrackHelper
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguageCache
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguagePipeline
import com.liskovsoft.smartyoutubetv2.common.vox.voice.VoxVoiceSelectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Isolated Track B regression tests for:
 * - B1 (#122): PlayerSettingsPresenter Original language chooser flow + unknown/und lively guard
 * - B2 (#121): Auto-translation language pipeline & skip/trigger decisions
 * - B3 (#118): Safe portable VOT preference export/import allowlist (no token/proxy/cache leakage)
 */
@RunWith(RobolectricTestRunner::class)
class VotC204ClosureRegressionTest {

    private lateinit var ctx: Context
    private lateinit var votData: VotData

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        votData = VotData.instance(ctx)
        votData.setSourceLanguage(VoxLanguagePolicy.LANG_AUTO)
        votData.setTargetLanguage("ru")
        votData.setAutoTranslateEnabled(false)
        votData.setPreferYoutubeAutoDub(false)
    }

    private fun clearDialog(dialogPresenter: AppDialogPresenter) {
        val clearMethod = AppDialogPresenter::class.java.getDeclaredMethod("clear")
        clearMethod.isAccessible = true
        clearMethod.invoke(dialogPresenter)
    }

    @Suppress("UNCHECKED_CAST")
    private fun collectDialogItems(dialogPresenter: AppDialogPresenter): List<OptionItem> {
        val catField = AppDialogPresenter::class.java.getDeclaredField("mCategories").apply { isAccessible = true }
        val backupField = AppDialogPresenter::class.java.getDeclaredField("mBackupCategories").apply { isAccessible = true }
        val cats = (catField.get(dialogPresenter) as? List<com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory>)
            ?.takeIf { it.isNotEmpty() }
            ?: (backupField.get(dialogPresenter) as? List<com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory>)
            ?: emptyList()
        return cats.flatMap { cat -> cat.options ?: emptyList() }
    }

    @Test
    fun `B1 issue 122 presenter opens original language chooser and persists selection`() {
        val dialogPresenter = AppDialogPresenter.instance(ctx)
        clearDialog(dialogPresenter)
        val settingsPresenter = PlayerSettingsPresenter.instance(ctx)
        val method = PlayerSettingsPresenter::class.java.getDeclaredMethod("showVotSettingsDialog")
        method.isAccessible = true
        method.invoke(settingsPresenter)

        val origTitle = ctx.getString(R.string.vot_original_language_title)
        val allItems = collectDialogItems(dialogPresenter)
        val origButton: OptionItem = allItems.first { opt -> opt.title == origTitle }

        clearDialog(dialogPresenter)
        origButton.onSelect(true)

        val langItems = collectDialogItems(dialogPresenter)
        assertTrue(langItems.size >= VoxLanguagePolicy.AVAILABLE_LANGS.size)
        val enItem: OptionItem = langItems.first { opt -> opt.title?.toString()?.contains("(en)") == true }
        enItem.onSelect(true)

        assertEquals("en", votData.sourceLanguage)
        assertTrue(origButton.description?.toString()?.contains("(en)") == true)

        // Restore auto
        val autoItem: OptionItem = langItems.first { opt ->
            val label = opt.title?.toString() ?: ""
            label.contains("Auto") || label.contains("Авто")
        }
        autoItem.onSelect(true)
        assertEquals(VoxLanguagePolicy.LANG_AUTO, votData.sourceLanguage)
    }

    @Test
    fun `B1 issue 122 und and unknown request langs normalize to auto and disallow lively voice`() {
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("und", "ru", true))
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("unknown", "ru", true))
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("auto", "ru", true))
        assertTrue(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("en", "ru", true))
        assertEquals("auto", VoxVoiceSelectionPolicy.getRequestLangForTranslation("und", "ru"))
        assertEquals("auto", VoxVoiceSelectionPolicy.getRequestLangForTranslation("unknown", "ru"))
    }

    @Test
    fun `B2 issue 121 pipeline and auto translate skip policy cover foreign track ru skip and unknown`() {
        val pipeline = VoxVideoLanguagePipeline(VoxVideoLanguageCache.getInstance(ctx))
        // Single foreign track with Unicode hyphen normalizes to en
        assertEquals("en", VoxLanguagePolicy.normalizeToRequestLang("en\u2010us"))
        val resEn = pipeline.resolveLanguage("vid_en_1", "https://youtu.be/vid_en_1", "Tech talk", "en\u2010us", emptyList(), false)
        assertTrue(resEn.isResolved)
        assertEquals("en", resEn.language)
        assertFalse(VoxLanguagePolicy.shouldSkipAutoTranslate("en", "ru", emptySet()))

        // Known ru -> skip auto translate to ru
        assertTrue(VoxLanguagePolicy.shouldSkipAutoTranslate("ru", "ru", emptySet()))

        // Unknown source -> unresolved ("auto"), no forced en/ru
        val resUnk = pipeline.resolveLanguage("vid_unk_1", "https://youtu.be/vid_unk_1", "Speech", "und", emptyList(), false)
        assertFalse(resUnk.isResolved)
        assertEquals(VoxLanguagePolicy.LANG_AUTO, resUnk.language)

        // Dual track Russian dub detection
        val dummyFormats = listOf(FormatItem.AUDIO_HQ_MP4A)
        assertTrue(VotAudioTrackHelper.isRussianDubbedTrack(VotAudioTrackHelper.TrackInfo(null, "Russian (dubbed)", "ru", "dubbed"), dummyFormats))
        assertFalse(VotAudioTrackHelper.isRussianDubbedTrack(VotAudioTrackHelper.TrackInfo(null, "English (original)", "en", "original"), dummyFormats))
    }

    @Test
    fun `B3 issue 118 backup excludes vot_data xml and portable allowlist strips secrets and malformed keys`() {
        val prefs = Utils.BACKUP_PREFS.toSet()
        assertFalse("vot_data.xml must NOT be in BACKUP_PREFS (contains OAuth/proxy creds)", prefs.contains("vot_data.xml"))
        assertFalse("vox_video_language_cache.xml must NOT be in BACKUP_PREFS", prefs.contains("vox_video_language_cache.xml"))

        // Populate portable + sensitive fields
        votData.setSourceLanguage("fr")
        votData.setAutoTranslateEnabled(true)
        votData.setOAuthToken("secret_oauth_should_not_export")
        ctx.getSharedPreferences("vot_data", Context.MODE_PRIVATE).edit()
            .putString("vox_proxy_host", "10.0.0.2")
            .putString("vox_proxy_password", "secret_proxy_pw")
            .commit()

        val exported = votData.exportPortablePreferences()
        assertEquals("fr", exported["source_language"])
        assertEquals(true, exported["auto_translate_enabled"])
        assertNull(exported["yandex_oauth_token"])
        assertNull(exported["vox_proxy_host"])
        assertNull(exported["vox_proxy_password"])

        // Import valid + malformed/unknown keys
        val applied = votData.importPortablePreferences(
            mapOf(
                "source_language" to "de",
                "auto_translate_enabled" to "NOT_A_BOOL",
                "original_volume_percent" to 250,
                "unknown_bad_key" to "evil",
                "yandex_oauth_token" to "injected_token",
            )
        )
        assertEquals(2, applied)
        assertEquals("de", votData.sourceLanguage)
        assertEquals(100, votData.originalVolumePercent)
        assertEquals("secret_oauth_should_not_export", votData.oAuthToken)
    }
}
