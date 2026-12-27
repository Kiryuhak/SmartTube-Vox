package com.liskovsoft.smartyoutubetv2.common.vot

import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter
import com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.PlayerSettingsPresenter
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy
import com.liskovsoft.smartyoutubetv2.common.vox.voice.VoxVoiceSelectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VotOriginalLanguageIssue122Test {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        VotData.resetForTesting()
    }

    @Test
    fun sourceLanguagePersistsAcrossRestartAndNormalizesSafely() {
        val votData = VotData.instance(context)
        assertEquals(VoxLanguagePolicy.LANG_AUTO, votData.sourceLanguage)

        votData.sourceLanguage = "en-US"
        assertEquals("en", votData.sourceLanguage)

        // Simulate cold restart
        VotData.resetForTesting()
        assertEquals("en", VotData.instance(context).sourceLanguage)

        // Unknown/unsupported never turns into fake "en"
        VotData.instance(context).sourceLanguage = "und"
        assertEquals(VoxLanguagePolicy.LANG_AUTO, VotData.instance(context).sourceLanguage)
        VotData.instance(context).sourceLanguage = "xx-invalid"
        assertEquals(VoxLanguagePolicy.LANG_AUTO, VotData.instance(context).sourceLanguage)
    }

    @Test
    fun livelyVoiceAllowanceHonorsExplicitSourceOverrideVsAuto() {
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("auto", "ru", true))
        assertTrue(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("en", "ru", true))
        assertTrue(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("ar", "ru", true))
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("en", "ru", false))
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("en", "kk", true))
    }

    @Suppress("UNCHECKED_CAST")
    private fun getDialogGroups(presenter: AppDialogPresenter): MutableList<OptionCategory> {
        val field = AppDialogPresenter::class.java.getDeclaredField("mBackupCategories")
        field.isAccessible = true
        return (field.get(presenter) as? MutableList<OptionCategory>) ?: mutableListOf()
    }

    @Test
    fun playerSettingsOriginalLanguageRowOpensSelectionDialogAndUpdatesPreference() {
        val dialogPresenter = AppDialogPresenter.instance(context)
        val settingsPresenter = PlayerSettingsPresenter.instance(context)
        val method = PlayerSettingsPresenter::class.java.getDeclaredMethod("showVotSettingsDialog")
        method.isAccessible = true
        method.invoke(settingsPresenter)

        val origTitle = context.getString(R.string.vot_original_language_title)
        val origItem = getDialogGroups(dialogPresenter)
            .flatMap { it.options }
            .firstOrNull { it.title == origTitle }
        assertNotNull("Original language row must exist in VOT settings", origItem)

        origItem!!.onSelect(true)

        val langGroup = getDialogGroups(dialogPresenter).firstOrNull { it.title == origTitle }
        assertNotNull("Clicking Original language must open language selector category", langGroup)
        assertEquals(VoxLanguagePolicy.AVAILABLE_LANGS.size, langGroup!!.options.size)

        val englishOpt = langGroup.options.first { (it.title ?: "").toString().contains("(en)") }
        englishOpt.onSelect(true)
        assertEquals("en", VotData.instance(context).sourceLanguage)
    }

    @Test
    fun originalLanguageParentRowSummaryUpdatesImmediatelyWhenOptionSelected() {
        val dialogPresenter = AppDialogPresenter.instance(context)
        val settingsPresenter = PlayerSettingsPresenter.instance(context)
        val method = PlayerSettingsPresenter::class.java.getDeclaredMethod("showVotSettingsDialog")
        method.isAccessible = true
        method.invoke(settingsPresenter)

        val origTitle = context.getString(R.string.vot_original_language_title)
        val origItem = getDialogGroups(dialogPresenter)
            .flatMap { it.options }
            .first { it.title == origTitle }
        assertEquals(context.getString(R.string.vot_original_language_auto), origItem.description)

        origItem.onSelect(true)
        val langGroup = getDialogGroups(dialogPresenter).first { it.title == origTitle }
        val englishOpt = langGroup.options.first { (it.title ?: "").toString().contains("(en)") }
        englishOpt.onSelect(true)

        assertEquals("en", VotData.instance(context).sourceLanguage)
        assertEquals("English (en)", origItem.description)
    }

    @Test
    fun originalLanguageParentRowSummaryUpdatesBackToAutoWhenAutoSelected() {
        VotData.instance(context).sourceLanguage = "en"
        val dialogPresenter = AppDialogPresenter.instance(context)
        val settingsPresenter = PlayerSettingsPresenter.instance(context)
        val method = PlayerSettingsPresenter::class.java.getDeclaredMethod("showVotSettingsDialog")
        method.isAccessible = true
        method.invoke(settingsPresenter)

        val origTitle = context.getString(R.string.vot_original_language_title)
        val origItem = getDialogGroups(dialogPresenter)
            .flatMap { it.options }
            .first { it.title == origTitle }
        assertEquals("English (en)", origItem.description)

        origItem.onSelect(true)
        val langGroup = getDialogGroups(dialogPresenter).first { it.title == origTitle }
        val autoLabel = context.getString(R.string.vot_original_language_auto)
        val autoOpt = langGroup.options.first { it.title == autoLabel }
        autoOpt.onSelect(true)

        assertEquals(VoxLanguagePolicy.LANG_AUTO, VotData.instance(context).sourceLanguage)
        assertEquals(autoLabel, origItem.description)
    }

    @Test
    fun originalLanguageParentRowSummaryUnchangedWhenBackWithoutSelection() {
        VotData.instance(context).sourceLanguage = "en"
        val dialogPresenter = AppDialogPresenter.instance(context)
        val settingsPresenter = PlayerSettingsPresenter.instance(context)
        val method = PlayerSettingsPresenter::class.java.getDeclaredMethod("showVotSettingsDialog")
        method.isAccessible = true
        method.invoke(settingsPresenter)

        val origTitle = context.getString(R.string.vot_original_language_title)
        val origItem = getDialogGroups(dialogPresenter)
            .flatMap { it.options }
            .first { it.title == origTitle }
        origItem.onSelect(true)

        // Simulate back without selecting any radio option
        assertEquals("en", VotData.instance(context).sourceLanguage)
        assertEquals("English (en)", origItem.description)
    }

    @Test
    fun originalLanguageSummaryPersistsAcrossPresenterRecreationAfterSelection() {
        val dialogPresenter = AppDialogPresenter.instance(context)
        val settingsPresenter = PlayerSettingsPresenter.instance(context)
        val method = PlayerSettingsPresenter::class.java.getDeclaredMethod("showVotSettingsDialog")
        method.isAccessible = true
        method.invoke(settingsPresenter)

        val origTitle = context.getString(R.string.vot_original_language_title)
        val origItem = getDialogGroups(dialogPresenter)
            .flatMap { it.options }
            .first { it.title == origTitle }
        origItem.onSelect(true)
        val langGroup = getDialogGroups(dialogPresenter).first { it.title == origTitle }
        langGroup.options.first { (it.title ?: "").toString().contains("(en)") }.onSelect(true)

        VotData.resetForTesting()
        method.invoke(PlayerSettingsPresenter.instance(context))
        val reloadedItem = getDialogGroups(AppDialogPresenter.instance(context))
            .flatMap { it.options }
            .first { it.title == origTitle }
        assertEquals("English (en)", reloadedItem.description)
    }
}
