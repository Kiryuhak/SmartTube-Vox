package com.liskovsoft.smartyoutubetv2.common.vox

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter
import com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.BackupSettingsPresenter
import com.liskovsoft.smartyoutubetv2.common.app.views.AppDialogView
import com.liskovsoft.smartyoutubetv2.common.misc.BackupAndRestoreManager
import com.liskovsoft.smartyoutubetv2.common.misc.GDriveBackupManager
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguageCache
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * B11: Verifies EN/RU resource wording for vox_restore_recovery_failed
 * and consistent failure vs complete UI branches in BackupSettingsPresenter and GDriveBackupManager.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VotB11RecoveryWordingTest {

    data class RecordedDialogCall(
        val title: CharSequence?,
        val categories: List<OptionCategory>
    )

    open class FakeAppDialogActivity : Activity(), AppDialogView {
        val showCalls = mutableListOf<RecordedDialogCall>()

        override fun show(
            categories: List<OptionCategory>?,
            title: CharSequence?,
            isExpandable: Boolean,
            isTransparent: Boolean,
            isOverlay: Boolean,
            id: Int
        ) {
            showCalls.add(RecordedDialogCall(title, categories?.toList() ?: emptyList()))
        }

        override fun refresh(
            categories: List<OptionCategory>?,
            title: CharSequence?,
            isTransparent: Boolean,
            isOverlay: Boolean,
            id: Int
        ) {
        }

        override fun finish() {}
        override fun goBack() {}
        override fun clearBackstack() {}
        override fun canGoBack(): Boolean = showCalls.size > 1
        override fun isShown(): Boolean = true
        override fun isTransparent(): Boolean = false
        override fun isOverlay(): Boolean = false
        override fun isPaused(): Boolean = false
        override fun getViewId(): Int = 0
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var ctx: Context
    private lateinit var sharedPrefsDir: File
    private lateinit var filesDir: File
    private lateinit var recoveryRoot: File
    private lateinit var fakeView: FakeAppDialogActivity

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        AppPrefs.unhold()
        BackupSettingsPresenter.unhold()
        GDriveBackupManager.unhold()
        VotData.resetForTesting()
        VoxVideoLanguageCache.getInstance(ctx).clear()
        resetAppDialogPresenterSingleton()
        sharedPrefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        sharedPrefsDir.mkdirs()
        filesDir = ctx.filesDir
        filesDir.mkdirs()
        recoveryRoot = File(filesDir, BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)
        cleanupTestDirs()
        ShadowToast.reset()
        fakeView = Robolectric.buildActivity(FakeAppDialogActivity::class.java).setup().get()
        AppDialogPresenter.instance(ctx).setView(fakeView)
    }

    @After
    fun tearDown() {
        ShadowToast.reset()
        BackupSettingsPresenter.unhold()
        GDriveBackupManager.unhold()
        resetAppDialogPresenterSingleton()
        cleanupTestDirs()
        VoxVideoLanguageCache.getInstance(ctx).clear()
        VotData.resetForTesting()
        AppPrefs.unhold()
    }

    private fun resetAppDialogPresenterSingleton() {
        val field = AppDialogPresenter::class.java.getDeclaredField("sInstance")
        field.isAccessible = true
        val existing = field.get(null) as? AppDialogPresenter
        existing?.onFinish()
        field.set(null, null)
    }

    private fun cleanupTestDirs() {
        ctx.getSharedPreferences("vot_data", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("vot_auth_secure", Context.MODE_PRIVATE).edit().clear().commit()
        if (recoveryRoot.isFile) {
            recoveryRoot.delete()
        }
        if (sharedPrefsDir.isFile) {
            sharedPrefsDir.delete()
        }
        sharedPrefsDir.mkdirs()
        sharedPrefsDir.listFiles()?.forEach { it.deleteRecursively() }
        if (filesDir.isFile) {
            filesDir.delete()
        }
        filesDir.mkdirs()
        filesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b.toInt() and 0xff))
        }
        return sb.toString()
    }

    private fun canonicalJson(value: Any?): String {
        return when (value) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> {
                val keys = ArrayList<String>()
                val it = value.keys()
                while (it.hasNext()) keys.add(it.next())
                keys.sort()
                val sb = StringBuilder("{")
                for (i in keys.indices) {
                    if (i > 0) sb.append(',')
                    val k = keys[i]
                    sb.append(JSONObject.quote(k)).append(':').append(canonicalJson(value.opt(k)))
                }
                sb.append('}')
                sb.toString()
            }
            is org.json.JSONArray -> {
                val sb = StringBuilder("[")
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    sb.append(canonicalJson(value.opt(i)))
                }
                sb.append(']')
                sb.toString()
            }
            is String -> JSONObject.quote(value)
            is Boolean -> value.toString()
            is Number -> JSONObject.numberToString(value)
            else -> JSONObject.quote(value.toString())
        }
    }

    private fun signJournalJson(payload: JSONObject): String {
        val copy = JSONObject(payload.toString())
        copy.remove("contentSha256")
        val canonical = canonicalJson(copy)
        val sha = sha256Hex(canonical.toByteArray(Charset.forName("UTF-8")))
        copy.put("contentSha256", sha)
        return copy.toString(2)
    }

    private fun writeValidSeqSnapDir(
        snapName: String,
        seq: Int,
        phase: String,
        sharedPrefsMap: Map<String, String> = emptyMap(),
        filesMap: Map<String, String> = emptyMap(),
        portableSnapshotJson: JSONObject = JSONObject().put(
            "source_language",
            JSONObject().put("present", true).put("type", "STRING").put("value", "fr")
        )
    ): File {
        recoveryRoot.mkdirs()
        val snapDir = File(recoveryRoot, snapName).apply { mkdirs() }
        val spHashes = JSONObject()
        if (sharedPrefsMap.isNotEmpty()) {
            val spDir = File(snapDir, "shared_prefs").apply { mkdirs() }
            for ((rel, text) in sharedPrefsMap) {
                val f = File(spDir, rel)
                f.parentFile?.mkdirs()
                val bytes = text.toByteArray(Charset.forName("UTF-8"))
                f.writeBytes(bytes)
                spHashes.put(rel, sha256Hex(bytes))
            }
        }
        val fHashes = JSONObject()
        if (filesMap.isNotEmpty()) {
            val fDir = File(snapDir, "files").apply { mkdirs() }
            for ((rel, text) in filesMap) {
                val f = File(fDir, rel)
                f.parentFile?.mkdirs()
                val bytes = text.toByteArray(Charset.forName("UTF-8"))
                f.writeBytes(bytes)
                fHashes.put(rel, sha256Hex(bytes))
            }
        }
        val journal = JSONObject()
            .put("schemaVersion", 1)
            .put("seq", seq)
            .put("txId", snapName.removePrefix("snap_"))
            .put("phase", phase)
            .put("timestampMs", System.currentTimeMillis())
            .put("hasSharedPrefs", sharedPrefsMap.isNotEmpty())
            .put("hasFiles", filesMap.isNotEmpty())
            .put("hasPortableVot", true)
            .put("sharedPrefsFileHashes", spHashes)
            .put("filesHashes", fHashes)
            .put("priorPortableSnapshot", portableSnapshotJson)
        val fileName = String.format(Locale.US, "journal_%03d_%s.json", seq, phase)
        File(snapDir, fileName).writeText(signJournalJson(journal), Charset.forName("UTF-8"))
        return snapDir
    }

    @Test
    @Config(sdk = [28], qualifiers = "en")
    fun `enRecoveryFailedResource_containsPlaceholder_advisesAgainstRetry_andOmitsUntouchedClaim`() {
        val resId = ctx.resources.getIdentifier("vox_restore_recovery_failed", "string", ctx.packageName)
        assertTrue("Missing EN string resource vox_restore_recovery_failed", resId != 0)

        val rawTemplate = ctx.getString(resId)
        assertTrue("EN vox_restore_recovery_failed must contain %s placeholder", rawTemplate.contains("%s"))
        assertEquals(
            "Automatic recovery did not complete (%s). Do not retry backup import until recovery succeeds.",
            rawTemplate
        )

        val failedOutcome = BackupAndRestoreManager.RestoreOutcome(
            BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED,
            false,
            false,
            false,
            false,
            false,
            false,
            null,
            "UNRESOLVED_RECOVERY_SNAPSHOT"
        )
        val formatted = BackupAndRestoreManager.formatRecoveryFailedMessage(ctx, failedOutcome)
        assertEquals(
            "Automatic recovery did not complete (UNRESOLVED_RECOVERY_SNAPSHOT). Do not retry backup import until recovery succeeds.",
            formatted
        )
        assertTrue(formatted.contains("Do not retry backup import until recovery succeeds"))
        assertFalse(formatted.contains("untouched", ignoreCase = true))
        assertFalse(formatted.contains("snapshot retained", ignoreCase = true))
    }

    @Test
    @Config(sdk = [28], qualifiers = "ru")
    fun `ruRecoveryFailedResource_underRuLocale_containsPlaceholder_advisesAgainstRetry_andOmitsUntouchedClaim`() {
        val resId = ctx.resources.getIdentifier("vox_restore_recovery_failed", "string", ctx.packageName)
        assertTrue("Missing RU string resource vox_restore_recovery_failed", resId != 0)

        val rawTemplate = ctx.getString(resId)
        assertTrue("RU vox_restore_recovery_failed must contain %s placeholder", rawTemplate.contains("%s"))

        val expectedTemplate = "Автоматическое " +
            "восстановление " +
            "не завершено (%s). " +
            "Не повторяйте " +
            "импорт резервной " +
            "копии до успешного " +
            "восстановления."
        assertEquals(expectedTemplate, rawTemplate)

        val ruConfig = Configuration(ctx.resources.configuration).apply { setLocale(Locale("ru")) }
        val ruContext = ctx.createConfigurationContext(ruConfig)
        val failedOutcome = BackupAndRestoreManager.RestoreOutcome(
            BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED,
            false,
            false,
            false,
            false,
            false,
            false,
            null,
            "UNRESOLVED_RECOVERY_SNAPSHOT"
        )
        val formattedFromRuConfig = BackupAndRestoreManager.formatRecoveryFailedMessage(ruContext, failedOutcome)
        val formattedFromQualifiedCtx = BackupAndRestoreManager.formatRecoveryFailedMessage(ctx, failedOutcome)
        assertEquals(formattedFromQualifiedCtx, formattedFromRuConfig)
        assertTrue(formattedFromRuConfig.contains("UNRESOLVED_RECOVERY_SNAPSHOT"))
        assertTrue(
            formattedFromRuConfig.contains(
                "Не повторяйте импорт"
            )
        )
        assertFalse(
            formattedFromRuConfig.contains("не изменены", ignoreCase = true)
        )
        assertFalse(
            formattedFromRuConfig.contains("не тронуты", ignoreCase = true)
        )
    }

    @Test
    fun `backupSettingsPresenter_failureVsCompleteRecoveryBranches_showExpectedToastAndScheduleExitOnlyOnComplete`() {
        val actionTitle = ctx.getString(R.string.vox_restore_recovery_action)

        // 1) Failure branch: ambiguous snapshots -> recovery fails closed, shows failed wording, does NOT schedule exit
        writeValidSeqSnapDir("snap_b11_fail1", 2, "APPLYING", mapOf("yt_service_prefs.xml" to "<map/>"))
        writeValidSeqSnapDir("snap_b11_fail2", 1, "PREPARED", mapOf("yt_service_prefs.xml" to "<map/>"))

        val exitCalls = AtomicInteger(0)
        val presenterFail = BackupSettingsPresenter.instance(ctx)
        presenterFail.setExitSchedulerForTesting(Runnable { exitCalls.incrementAndGet() })

        fakeView.showCalls.clear()
        presenterFail.show()
        val failTopOptions = fakeView.showCalls.last().categories.flatMap { it.options ?: emptyList() }
        assertEquals(actionTitle, failTopOptions[0].title)

        fakeView.showCalls.clear()
        ShadowToast.reset()
        failTopOptions[0].onSelect(true)
        val confirmFailBtn = fakeView.showCalls.last().categories.flatMap { it.options ?: emptyList() }
            .first { it.title == ctx.getString(R.string.btn_confirm) }
        confirmFailBtn.onSelect(true)

        val failOutcome = presenterFail.lastRecoveryOutcomeForTesting
        assertNotNull(failOutcome)
        assertFalse(failOutcome.isComplete)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, failOutcome.status)
        assertEquals(0, exitCalls.get())
        assertEquals(
            BackupAndRestoreManager.formatRecoveryFailedMessage(ctx, failOutcome),
            ShadowToast.getTextOfLatestToast()
        )
        assertTrue(ShadowToast.getTextOfLatestToast().contains("Do not retry backup import until recovery succeeds"))

        // 2) Complete branch: single valid snapshot -> recovery completes, shows restart toast, schedules exit once
        cleanupTestDirs()
        VotData.resetForTesting()
        BackupSettingsPresenter.unhold()
        resetAppDialogPresenterSingleton()
        AppDialogPresenter.instance(ctx).setView(fakeView)

        writeValidSeqSnapDir(
            "snap_b11_ok",
            2,
            "APPLYING",
            sharedPrefsMap = mapOf("yt_service_prefs.xml" to "<map><string name=\"k\">restored</string></map>")
        )

        val okExitCalls = AtomicInteger(0)
        val presenterOk = BackupSettingsPresenter.instance(ctx)
        presenterOk.setExitSchedulerForTesting(Runnable { okExitCalls.incrementAndGet() })

        fakeView.showCalls.clear()
        presenterOk.show()
        val okTopOptions = fakeView.showCalls.last().categories.flatMap { it.options ?: emptyList() }
        assertEquals(actionTitle, okTopOptions[0].title)

        fakeView.showCalls.clear()
        ShadowToast.reset()
        okTopOptions[0].onSelect(true)
        val confirmOkBtn = fakeView.showCalls.last().categories.flatMap { it.options ?: emptyList() }
            .first { it.title == ctx.getString(R.string.btn_confirm) }
        confirmOkBtn.onSelect(true)

        val okOutcome = presenterOk.lastRecoveryOutcomeForTesting
        assertNotNull(okOutcome)
        assertTrue(okOutcome.isComplete)
        assertEquals(1, okExitCalls.get())
        assertEquals(
            ctx.getString(R.string.vox_restore_recovery_complete_restart),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun `gDriveBackupManager_failureVsCompleteRecoveryBranches_showExpectedToastAndScheduleExitOnlyOnComplete`() {
        // 1) Failure branch: corrupt journal -> GDriveBackupManager.recoverPendingTransaction() shows failed wording, no exit
        recoveryRoot.mkdirs()
        val corruptSnap = File(recoveryRoot, "snap_b11_gdrive_corrupt").apply { mkdirs() }
        File(corruptSnap, "journal_001_PREPARED.json").writeText("{corrupt")

        val gdriveExits = AtomicInteger(0)
        val gdrive = GDriveBackupManager.instance(ctx)
        gdrive.setExitSchedulerForTesting(GDriveBackupManager.ExitScheduler { gdriveExits.incrementAndGet() })

        ShadowToast.reset()
        val failOutcome = gdrive.recoverPendingTransaction()
        assertNotNull(failOutcome)
        assertFalse(failOutcome.isComplete)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, failOutcome.status)
        assertEquals(0, gdriveExits.get())
        assertEquals(
            BackupAndRestoreManager.formatRecoveryFailedMessage(ctx, failOutcome),
            ShadowToast.getTextOfLatestToast()
        )

        // Subsequent restore via GDriveBackupManager remains blocked and does not execute import
        val blockedZip = File(tempFolder.root, "blocked_b11.zip")
        ZipOutputStream(FileOutputStream(blockedZip)).use { zos ->
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":1,"preferences":{"source_language":"es"}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        ShadowToast.reset()
        assertFalse(gdrive.applyDownloadedZipForTesting(blockedZip, null))
        assertEquals(0, gdriveExits.get())
        assertEquals(
            BackupAndRestoreManager.formatRecoveryBlockedMessage(ctx, gdrive.lastRestoreOutcome),
            ShadowToast.getTextOfLatestToast()
        )

        // 2) Complete branch: single valid snapshot -> GDriveBackupManager.recoverPendingTransaction() shows restart toast, schedules exit
        cleanupTestDirs()
        VotData.resetForTesting()
        GDriveBackupManager.unhold()

        writeValidSeqSnapDir(
            "snap_b11_gdrive_ok",
            2,
            "APPLYING",
            sharedPrefsMap = mapOf("yt_service_prefs.xml" to "<map><string name=\"k\">ok</string></map>")
        )

        val gdriveOkExits = AtomicInteger(0)
        val gdriveOk = GDriveBackupManager.instance(ctx)
        gdriveOk.setExitSchedulerForTesting(GDriveBackupManager.ExitScheduler { gdriveOkExits.incrementAndGet() })

        ShadowToast.reset()
        val okOutcome = gdriveOk.recoverPendingTransaction()
        assertNotNull(okOutcome)
        assertTrue(okOutcome.isComplete)
        assertEquals(1, gdriveOkExits.get())
        assertEquals(
            ctx.getString(R.string.vox_restore_recovery_complete_restart),
            ShadowToast.getTextOfLatestToast()
        )
    }
}
