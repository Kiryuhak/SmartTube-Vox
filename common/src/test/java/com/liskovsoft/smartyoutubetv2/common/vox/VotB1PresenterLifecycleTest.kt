package com.liskovsoft.smartyoutubetv2.common.vox

import android.app.Activity
import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter
import com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.PlayerSettingsPresenter
import com.liskovsoft.smartyoutubetv2.common.app.views.AppDialogView
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy
import com.liskovsoft.smartyoutubetv2.common.vox.voice.VoxVoiceSelectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * B1 (#122): Nested dialog & presenter lifecycle regression test for
 * PlayerSettingsPresenter.showVotSettingsDialog() -> showVotOriginalLanguageDialog() -> AppDialogPresenter.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VotB1PresenterLifecycleTest {

    data class RecordedDialogCall(
        val kind: String,
        val title: CharSequence?,
        val categories: List<OptionCategory>
    )

    open class FakeAppDialogActivity : Activity(), AppDialogView {
        val showCalls = mutableListOf<RecordedDialogCall>()
        val refreshCalls = mutableListOf<RecordedDialogCall>()
        var finishCount = 0
        var goBackCount = 0
        var shown = false

        override fun show(
            categories: List<OptionCategory>?,
            title: CharSequence?,
            isExpandable: Boolean,
            isTransparent: Boolean,
            isOverlay: Boolean,
            id: Int
        ) {
            shown = true
            showCalls.add(RecordedDialogCall("show", title, categories?.toList() ?: emptyList()))
        }

        override fun refresh(
            categories: List<OptionCategory>?,
            title: CharSequence?,
            isTransparent: Boolean,
            isOverlay: Boolean,
            id: Int
        ) {
            refreshCalls.add(RecordedDialogCall("refresh", title, categories?.toList() ?: emptyList()))
        }

        override fun finish() {
            shown = false
            finishCount++
        }

        override fun goBack() {
            goBackCount++
        }

        override fun clearBackstack() {}
        override fun canGoBack(): Boolean = showCalls.size > 1
        override fun isShown(): Boolean = shown
        override fun isTransparent(): Boolean = false
        override fun isOverlay(): Boolean = false
        override fun isPaused(): Boolean = false
        override fun getViewId(): Int = 0
    }

    private lateinit var ctx: Context
    private lateinit var fakeView: FakeAppDialogActivity
    private lateinit var dialogPresenter: AppDialogPresenter

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        AppPrefs.unhold()
        PlayerData.unhold()
        VotData.resetForTesting()
        resetAppDialogPresenterSingleton()

        val votData = VotData.instance(ctx)
        votData.setSourceLanguage(VoxLanguagePolicy.LANG_AUTO)
        votData.setTargetLanguage("ru")
        votData.setAutoTranslateEnabled(false)
        votData.setPreferYoutubeAutoDub(false)

        fakeView = Robolectric.buildActivity(FakeAppDialogActivity::class.java).setup().get()
        dialogPresenter = AppDialogPresenter.instance(ctx)
        dialogPresenter.setView(fakeView)
    }

    private fun resetAppDialogPresenterSingleton() {
        val field = AppDialogPresenter::class.java.getDeclaredField("sInstance")
        field.isAccessible = true
        val existing = field.get(null) as? AppDialogPresenter
        existing?.onFinish()
        field.set(null, null)
    }

    private fun invokeShowVotSettingsDialog(presenter: PlayerSettingsPresenter) {
        val method = PlayerSettingsPresenter::class.java.getDeclaredMethod("showVotSettingsDialog")
        method.isAccessible = true
        method.invoke(presenter)
    }

    private fun flattenOptions(categories: List<OptionCategory>): List<OptionItem> =
        categories.flatMap { it.options ?: emptyList() }

    @Test
    fun `nested original language dialog persists across cancel and presenter recreation and restores auto`() {
        val presenter1 = PlayerSettingsPresenter.instance(ctx)
        invokeShowVotSettingsDialog(presenter1)

        assertEquals(1, fakeView.showCalls.size)
        val settingsCall = fakeView.showCalls[0]
        val origTitle = ctx.getString(R.string.vot_original_language_title)
        val origButton = flattenOptions(settingsCall.categories).first { it.title == origTitle }

        // Clicking Original language button opens nested AppDialogView.show(...) with no artificial clearDialog()
        origButton.onSelect(true)
        assertEquals(2, fakeView.showCalls.size)

        val nestedCall = fakeView.showCalls[1]
        assertEquals(origTitle, nestedCall.title)
        val radioCategory = nestedCall.categories.first { it.type == OptionCategory.TYPE_RADIO_LIST }
        val langItems = radioCategory.options
        assertTrue(
            "Radio list must cover at least AVAILABLE_LANGS.size",
            langItems.size >= VoxLanguagePolicy.AVAILABLE_LANGS.size
        )

        // Select English (en)
        val enItem = langItems.first { it.title?.toString()?.contains("(en)") == true }
        enItem.onSelect(true)

        assertEquals("en", VotData.instance(ctx).sourceLanguage)
        assertTrue(
            "Parent Original language button description should include (en)",
            origButton.description?.toString()?.contains("(en)") == true
        )

        // Cancel/back without making any change leaves "en" intact
        dialogPresenter.goBack()
        dialogPresenter.onFinish()
        assertEquals(1, fakeView.goBackCount)
        assertEquals("en", VotData.instance(ctx).sourceLanguage)

        // Recreate PlayerSettingsPresenter (unhold cached prefs + new presenter instance) and reopen
        VotData.resetForTesting()
        PlayerData.unhold()
        val presenter2 = PlayerSettingsPresenter.instance(ctx)
        assertNotSame(presenter1, presenter2)

        dialogPresenter.setView(fakeView)
        invokeShowVotSettingsDialog(presenter2)
        assertEquals(3, fakeView.showCalls.size)

        val reopenedOrigButton = flattenOptions(fakeView.showCalls[2].categories).first { it.title == origTitle }
        assertTrue(
            "Reopened settings dialog must show (en) in description",
            reopenedOrigButton.description?.toString()?.contains("(en)") == true
        )

        reopenedOrigButton.onSelect(true)
        assertEquals(4, fakeView.showCalls.size)
        val reopenedLangItems = fakeView.showCalls[3].categories
            .first { it.type == OptionCategory.TYPE_RADIO_LIST }
            .options
        val reopenedEnItem = reopenedLangItems.first { it.title?.toString()?.contains("(en)") == true }
        assertEquals("English (en)", reopenedEnItem.title?.toString())
        assertTrue("English (en) must be marked selected when reopened", reopenedEnItem.isSelected)

        // Selecting Auto restores LANG_AUTO
        val autoLabel = ctx.getString(R.string.vot_original_language_auto)
        val autoItem = reopenedLangItems.first { it.title?.toString() == autoLabel }
        autoItem.onSelect(true)
        assertEquals(VoxLanguagePolicy.LANG_AUTO, VotData.instance(ctx).sourceLanguage)
        assertEquals(autoLabel, reopenedOrigButton.description?.toString())
    }

    @Test
    fun `lively voice policy rejects und unknown auto and allows en`() {
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("und", "ru", true))
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("unknown", "ru", true))
        assertFalse(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("auto", "ru", true))
        assertTrue(VoxVoiceSelectionPolicy.isLivelyVoiceAllowed("en", "ru", true))
    }
}