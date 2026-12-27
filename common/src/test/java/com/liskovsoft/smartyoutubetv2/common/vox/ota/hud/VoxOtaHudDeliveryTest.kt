package com.liskovsoft.smartyoutubetv2.common.vox.ota.hud

import android.app.Activity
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
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class VoxOtaHudDeliveryTest {

    private lateinit var release: VoxReleaseInfo
    private lateinit var asset: VoxReleaseAsset

    @Before
    fun setUp() {
        VoxOtaHudPresenter.resetForTesting()
        asset = VoxReleaseAsset(
            name = "SmartTube_otaqa_32.83-vox.9.2-otaqa.2_universal.apk",
            downloadUrl = "http://127.0.0.1:18080/gen2.apk",
            sizeBytes = 34398940L,
            sha256 = "37d73eee3e937a53d39268c083e7586e424a142e4ce07011cf8c68aee1d681b0",
            certificateSha256 = "9618f506aa5c2452280f6d23fd431cbba04fa9b418ecfc480e854688c3a696ee",
            abi = "universal"
        )
        release = VoxReleaseInfo(
            tagName = "v32.83-vox.9.2-otaqa.2",
            schemaVersion = 1,
            channel = "qa",
            versionName = "32.83-vox.9.2-otaqa.2",
            versionCode = 2473092L,
            packageName = "io.github.kiryuhak.smarttubevot.otaqa",
            minSdk = 21,
            releaseStatus = "published",
            changelog = listOf("QA OTA gen2 update"),
            assets = listOf(asset)
        )
    }

    @After
    fun tearDown() {
        VoxOtaHudPresenter.resetForTesting()
    }

    @Test
    fun manualCheckFromAbout_attachesHudToResumedAboutHostNotBrowseHost() {
        val browseActivity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        val aboutActivity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(browseActivity)
        VoxOtaHudPresenter.onHostPaused(browseActivity)
        VoxOtaHudPresenter.onHostResumed(aboutActivity)

        val attemptId = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.showUpdateAvailable(browseActivity, release, asset, attemptId, true)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertTrue(VoxOtaHudPresenter.isDialogShowingForTesting())
        assertSame(aboutActivity, VoxOtaHudPresenter.getDialogHostForTesting())
        assertNull(VoxOtaHudPresenter.getPendingOfferForTesting())
    }

    @Test
    fun pausedHost_holdsPendingOfferAndDrainsOnceOnResume() {
        val aboutActivity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(aboutActivity)
        VoxOtaHudPresenter.onHostPaused(aboutActivity)

        val attemptId = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.showUpdateAvailable(aboutActivity.applicationContext, release, asset, attemptId, true)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertFalse(VoxOtaHudPresenter.isDialogShowingForTesting())
        assertNotNull(VoxOtaHudPresenter.getPendingOfferForTesting())

        val homeActivity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(homeActivity)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertTrue(VoxOtaHudPresenter.isDialogShowingForTesting())
        assertSame(homeActivity, VoxOtaHudPresenter.getDialogHostForTesting())
        assertNull(VoxOtaHudPresenter.getPendingOfferForTesting())
    }

    @Test
    fun staleAttemptAndCancel_dropOfferWithoutShowingHud() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(activity)

        val staleAttempt = VoxOtaHudPresenter.nextAttemptId()
        val newerAttempt = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.showUpdateAvailable(activity, release, asset, staleAttempt, true)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertFalse(VoxOtaHudPresenter.isDialogShowingForTesting())

        VoxOtaHudPresenter.onHostPaused(activity)
        VoxOtaHudPresenter.showUpdateAvailable(activity.applicationContext, release, asset, newerAttempt, true)
        assertNotNull(VoxOtaHudPresenter.getPendingOfferForTesting())

        // Stale cancel must NOT cancel newerAttempt
        VoxOtaHudPresenter.cancelPendingOffers(staleAttempt)
        assertNotNull(VoxOtaHudPresenter.getPendingOfferForTesting())

        // Matching cancel clears newerAttempt
        VoxOtaHudPresenter.cancelPendingOffers(newerAttempt)
        assertNull(VoxOtaHudPresenter.getPendingOfferForTesting())

        VoxOtaHudPresenter.onHostResumed(activity)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertFalse(VoxOtaHudPresenter.isDialogShowingForTesting())
    }

    @Test
    fun hostDestroyed_dismissesOldDialogAndAutoReattachesOnNewHostResume() {
        val oldHost = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(oldHost)
        val attemptId = VoxOtaHudPresenter.nextAttemptId()
        VoxOtaHudPresenter.showUpdateAvailable(oldHost, release, asset, attemptId, true)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(VoxOtaHudPresenter.isDialogShowingForTesting())

        VoxOtaHudPresenter.onHostDestroyed(oldHost)
        assertFalse(VoxOtaHudPresenter.isDialogShowingForTesting())
        assertNull(VoxOtaHudPresenter.getDialogHostForTesting())
        assertNotNull(VoxOtaHudPresenter.getPendingOfferForTesting())

        // Resuming newHost drains pendingOffer once without manually reissuing showUpdateAvailable
        val newHost = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        VoxOtaHudPresenter.onHostResumed(newHost)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(VoxOtaHudPresenter.isDialogShowingForTesting())
        assertSame(newHost, VoxOtaHudPresenter.getDialogHostForTesting())
        assertNull(VoxOtaHudPresenter.getPendingOfferForTesting())
        assertEquals("32.83-vox.9.2-otaqa.2", (VoxOtaHudPresenter.currentState as VoxOtaHudState.Offer).release.versionName)
    }
}
