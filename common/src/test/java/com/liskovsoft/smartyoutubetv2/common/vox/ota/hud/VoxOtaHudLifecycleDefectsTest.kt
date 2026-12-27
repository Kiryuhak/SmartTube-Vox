package com.liskovsoft.smartyoutubetv2.common.vox.ota.hud

import android.app.Activity
import android.content.Context
import android.content.pm.PackageInfo
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.app.models.data.BrowseSection
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter
import com.liskovsoft.smartyoutubetv2.common.app.models.errors.ErrorFragmentData
import com.liskovsoft.smartyoutubetv2.common.app.views.BrowseView
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseAsset
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
class VoxOtaHudLifecycleDefectsTest {

    private lateinit var context: Context
    private lateinit var newerRelease: VoxReleaseInfo
    private lateinit var newerAsset: VoxReleaseAsset

    open class TestBrowseActivityView : Activity(), BrowseView {
        val removedSections = mutableListOf<BrowseSection>()
        val addedSections = mutableListOf<BrowseSection>()
        override fun addSection(index: Int, section: BrowseSection?) { if (section != null) addedSections.add(section) }
        override fun removeSection(category: BrowseSection?) {
            if (category != null) {
                removedSections.add(category)
                addedSections.removeAll { it.id == category.id && it.title == category.title }
            }
        }
        override fun removeAllSections() { removedSections.addAll(addedSections); addedSections.clear() }
        override fun selectSection(index: Int, focusOnContent: Boolean) {}
        override fun updateSection(group: com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup?) {}
        override fun updateSection(group: com.liskovsoft.smartyoutubetv2.common.app.models.data.SettingsGroup?) {}
        override fun clearSection(section: BrowseSection?) {}
        override fun selectSectionItem(index: Int) {}
        override fun selectSectionItem(item: com.liskovsoft.smartyoutubetv2.common.app.models.data.Video?) {}
        override fun showError(data: ErrorFragmentData?) {}
        override fun showProgressBar(show: Boolean) {}
        override fun isProgressBarShowing(): Boolean = false
        override fun focusOnContent() {}
        override fun isEmpty(): Boolean = false
        override fun updateBadge() {}
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        VoxOtaHudPresenter.resetForTesting()
        BrowsePresenter.unhold()
        val pm = shadowOf(context.packageManager)
        val info = PackageInfo().apply {
            packageName = context.packageName
            versionName = "32.83-vox.12-beta.19"
            @Suppress("DEPRECATION")
            versionCode = 2483019
        }
        pm.installPackage(info)
        newerAsset = VoxReleaseAsset(
            name = "SmartTube_vot_32.83-vox.12-beta.20_universal.apk",
            downloadUrl = "http://127.0.0.1:1/never_called.apk",
            sizeBytes = 66383180L,
            sha256 = "0".repeat(64)
        )
        newerRelease = VoxReleaseInfo(
            tagName = "v32.83-vox.12-beta.20",
            versionName = "32.83-vox.12-beta.20",
            changelog = listOf("Newer beta.20"),
            assets = listOf(newerAsset),
            versionCode = 2483020L
        )
    }

    @After
    fun tearDown() {
        VoxOtaHudPresenter.resetForTesting()
        BrowsePresenter.unhold()
    }

    @Test
    fun d1_staleStartDownloadCallback_doesNotDismissNewerOfferOrUnpinNewerCard() {
        val activity = Robolectric.buildActivity(TestBrowseActivityView::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(activity)
        val presenter = BrowsePresenter.instance(activity)
        presenter.setView(activity)

        val otaTitle = activity.getString(R.string.update_found)
        val dummyErr = object : ErrorFragmentData {
            override fun onAction() {}
            override fun getMessage(): String = "Update found"
            override fun getActionText(): String = "Update"
        }
        presenter.pinItem(otaTitle, R.drawable.action_info, dummyErr)
        assertTrue(activity.addedSections.any { it.title == otaTitle })

        // Attempt 1 starts stale download, then Attempt 2 supersedes it with a newer offer
        val staleAttempt = VoxOtaHudPresenter.nextAttemptId()
        val staleAsset = VoxReleaseAsset("old.apk", "http://127.0.0.1:1/old.apk", 100L)
        val staleRelease = VoxReleaseInfo("v1", "32.83-vox.12-beta.19", listOf("Old"), listOf(staleAsset), versionCode = 2483019L)

        val newAttempt = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.showUpdateAvailable(activity, newerRelease, newerAsset, newAttempt, true)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue("Newer offer dialog must be showing", VoxOtaHudPresenter.isDialogShowingForTesting())

        // Calling startDownload with staleAttempt must be rejected without dismissing newer offer or unpinning
        VoxOtaHudPresenter.startDownload(activity, staleRelease, staleAsset, staleAttempt)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertTrue("Newer offer dialog must survive stale startDownload", VoxOtaHudPresenter.isDialogShowingForTesting())
        assertTrue("Newer pinned card must survive stale startDownload", activity.addedSections.any { it.title == otaTitle })
    }

    @Test
    fun d2_completionWhilePaused_defersToPendingCompletionAndDrainsOnceOnFreshResume() {
        val pausedHost = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(pausedHost)
        val attemptId = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.onHostPaused(pausedHost)

        val fakeApk = File.createTempFile("vox_ota_complete_", ".apk", context.cacheDir).apply {
            writeBytes(ByteArray(128) { 1 })
        }
        try {
            VoxOtaHudPresenter.showDownloadComplete(pausedHost, newerRelease, newerAsset, fakeApk, attemptId)
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

            assertFalse("Completion dialog must not show on paused host", VoxOtaHudPresenter.isDialogShowingForTesting())
            assertNotNull("Pending completion must be queued for current attempt", VoxOtaHudPresenter.getPendingCompletionForTesting())

            val freshHost = Robolectric.buildActivity(Activity::class.java).create().resume().get()
            VoxOtaHudPresenter.onHostResumed(freshHost)
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

            assertTrue("Fresh resumed host must drain pending completion", VoxOtaHudPresenter.isDialogShowingForTesting())
            assertSame(freshHost, VoxOtaHudPresenter.getDialogHostForTesting())
            assertNull("Pending completion must drain once", VoxOtaHudPresenter.getPendingCompletionForTesting())
        } finally {
            fakeApk.delete()
        }
    }

    @Test
    fun d2_newAttemptBeforeResume_invalidatesPendingCompletion() {
        val host = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(host)
        val attempt1 = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.onHostPaused(host)

        val fakeApk = File.createTempFile("vox_ota_inv_", ".apk", context.cacheDir).apply {
            writeBytes(ByteArray(64) { 2 })
        }
        try {
            VoxOtaHudPresenter.showDownloadComplete(host, newerRelease, newerAsset, fakeApk, attempt1)
            assertNotNull(VoxOtaHudPresenter.getPendingCompletionForTesting())

            VoxOtaHudPresenter.nextAttemptId()
            val resumedHost = Robolectric.buildActivity(Activity::class.java).create().resume().get()
            VoxOtaHudPresenter.onHostResumed(resumedHost)
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

            assertFalse("Invalidated pending completion must not show", VoxOtaHudPresenter.isDialogShowingForTesting())
            assertNull(VoxOtaHudPresenter.getPendingCompletionForTesting())
        } finally {
            fakeApk.delete()
        }
    }

    @Test
    fun d3_noHostStartDownload_initializesProgressStateAndReattachesOnResume() {
        val attemptId = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.startDownload(context, newerRelease, newerAsset, attemptId)

        assertTrue("Progress state must be initialized even before host resumes", VoxOtaHudPresenter.currentState is VoxOtaHudState.Progress)
        assertFalse("No dialog may show before host resumes", VoxOtaHudPresenter.isDialogShowingForTesting())

        val host = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(host)

        assertTrue("Resumed host must reattach active progress dialog", VoxOtaHudPresenter.isDialogShowingForTesting())
        assertSame(host, VoxOtaHudPresenter.getDialogHostForTesting())
        assertEquals(VoxOtaHudState.Progress::class.java, VoxOtaHudPresenter.currentState::class.java)
        VoxOtaHudPresenter.cancelDownload(host)
    }

    @Test
    fun d2_staleCompletionPostedDismiss_doesNotDismissNewerOfferDialog() {
        val host = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(host)
        val attempt1 = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.onHostPaused(host)

        val fakeApk = File.createTempFile("vox_ota_fence_", ".apk", context.cacheDir).apply {
            writeBytes(ByteArray(64) { 3 })
        }
        try {
            VoxOtaHudPresenter.showDownloadComplete(host, newerRelease, newerAsset, fakeApk, attempt1)
            val attempt2 = VoxOtaHudPresenter.nextAttemptId()
            VoxOtaHudPresenter.onHostResumed(host)
            VoxOtaHudPresenter.showUpdateAvailable(host, newerRelease, newerAsset, attempt2, true)
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

            assertTrue("Newer offer dialog must survive stale completion posted dismiss", VoxOtaHudPresenter.isDialogShowingForTesting())
            assertTrue(VoxOtaHudPresenter.currentState is VoxOtaHudState.Offer)
        } finally {
            fakeApk.delete()
        }
    }
}
