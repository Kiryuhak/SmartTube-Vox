package com.liskovsoft.smartyoutubetv2.common.vox

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.misc.BackupAndRestoreManager
import com.liskovsoft.smartyoutubetv2.common.misc.GDriveBackupManager
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguageCache
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * B7/B8: Transactional portable preference apply + durable verified restore rollback tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VotB7B8TransactionalRollbackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var ctx: Context
    private lateinit var sharedPrefsDir: File
    private lateinit var filesDir: File
    private lateinit var recoveryRoot: File

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        AppPrefs.unhold()
        GDriveBackupManager.unhold()
        VotData.resetForTesting()
        VoxVideoLanguageCache.getInstance(ctx).clear()
        sharedPrefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        sharedPrefsDir.mkdirs()
        filesDir = ctx.filesDir
        filesDir.mkdirs()
        recoveryRoot = File(filesDir, BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)
        cleanupTestDirs()
        ShadowToast.reset()
    }

    @After
    fun tearDown() {
        ShadowToast.reset()
        GDriveBackupManager.unhold()
        cleanupTestDirs()
        VoxVideoLanguageCache.getInstance(ctx).clear()
        VotData.resetForTesting()
        AppPrefs.unhold()
    }

    private fun cleanupTestDirs() {
        ctx.getSharedPreferences("vot_data", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("vot_auth_secure", Context.MODE_PRIVATE).edit().clear().commit()
        sharedPrefsDir.listFiles()?.forEach { it.deleteRecursively() }
        filesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private class CountingSharedPrefsWrapper(
        base: Context,
        private val failNextCommitCount: AtomicInteger = AtomicInteger(0)
    ) : ContextWrapper(base) {
        val commitCalls = AtomicInteger(0)
        val applyCalls = AtomicInteger(0)

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val delegate = super.getSharedPreferences(name, mode)
            if (name != "vot_data") {
                return delegate
            }
            return object : SharedPreferences by delegate {
                override fun edit(): SharedPreferences.Editor {
                    val edDelegate = delegate.edit()
                    return object : SharedPreferences.Editor by edDelegate {
                        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                            edDelegate.putString(key, value)
                            return this
                        }

                        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                            edDelegate.putStringSet(key, values)
                            return this
                        }

                        override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                            edDelegate.putInt(key, value)
                            return this
                        }

                        override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                            edDelegate.putLong(key, value)
                            return this
                        }

                        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                            edDelegate.putFloat(key, value)
                            return this
                        }

                        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                            edDelegate.putBoolean(key, value)
                            return this
                        }

                        override fun remove(key: String?): SharedPreferences.Editor {
                            edDelegate.remove(key)
                            return this
                        }

                        override fun clear(): SharedPreferences.Editor {
                            edDelegate.clear()
                            return this
                        }

                        override fun commit(): Boolean {
                            commitCalls.incrementAndGet()
                            if (failNextCommitCount.getAndDecrement() > 0) {
                                return false
                            }
                            return edDelegate.commit()
                        }

                        override fun apply() {
                            applyCalls.incrementAndGet()
                            edDelegate.apply()
                        }
                    }
                }
            }
        }
    }

    private fun copyRaw(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                }
                output.flush()
            }
        }
    }

    @Test
    fun `1_pendingRecoveryMarker_blocksSubsequentRestoreFailClosedWithoutMutation`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"keep\">original_value</string></map>")
        val votData = VotData.instance(ctx)
        votData.setSourceLanguage("fr")

        recoveryRoot.mkdirs()
        val pendingMarker = File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE)
        pendingMarker.writeText("""{"recoverySnapshotPath":"snap_existing","errorCode":"ROLLBACK_FAILED"}""")

        val backupDir = tempFolder.newFolder("backup_with_pending")
        File(backupDir, "shared_prefs").mkdirs()
        File(backupDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">overwritten_value</string></map>")
        File(backupDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"source_language":"de"}}""")

        val manager = BackupAndRestoreManager(ctx)
        val outcome = manager.restoreFromDirWithOutcome(backupDir)

        assertFalse("Pending recovery marker must block restore fail-closed", outcome.isComplete)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, outcome.status)
        assertEquals("PENDING_RECOVERY_PRESENT", outcome.errorCode)
        assertTrue("Live shared_prefs must not be mutated", localPref.readText().contains("original_value"))
        assertEquals("fr", votData.sourceLanguage)
        assertTrue("Pending recovery marker must remain retained", pendingMarker.isFile)
    }

    @Test
    fun `2_failedFilesApply_rollsBackSharedPrefsAndPreservesNonBackupFilesInFilesDir`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"keep\">original_value</string></map>")

        val appPrefsDir = File(filesDir, "app_prefs").apply { mkdirs() }
        val keepFile = File(appPrefsDir, "keep.txt").apply { writeText("orig_keep") }

        val keyBytes = ByteArray(32) { (it + 7).toByte() }
        val keyFile = File(filesDir, "vot_sec_key.bin").apply { writeBytes(keyBytes) }

        // Non-snap_* metadata dir inside recoveryRoot must be preserved (B9 blocks orphan snap_* dirs missing journal)
        val preexistingRecovery = File(recoveryRoot, "archive_preexisting").apply { mkdirs() }
        val preexistingManifest = File(preexistingRecovery, "recovery_manifest.json").apply { writeText("{\"keep\":true}") }

        val backupDir = tempFolder.newFolder("failed_files_apply")
        File(backupDir, "shared_prefs").mkdirs()
        File(backupDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">partial_new_value</string></map>")

        val backupAppPrefs = File(backupDir, "files/app_prefs").apply { mkdirs() }
        File(backupAppPrefs, "keep.txt").writeText("new_keep")
        File(backupAppPrefs, "extra_new.txt").writeText("extra_should_be_removed")

        val backupGlobalPrefs = File(backupDir, "files/global_prefs").apply { mkdirs() }
        val lockedFile = File(backupGlobalPrefs, "locked.bin").apply { writeText("locked_data") }

        val manager = BackupAndRestoreManager(ctx)
        var lockedCopyFailedOnce = false
        var destinationMutatedBeforeFailure = false
        var liveFilesWrites = 0
        manager.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
            override fun copyFile(src: File, dst: File) {
                val isLiveFilesDst = dst.absolutePath.startsWith(filesDir.absolutePath) &&
                    !dst.absolutePath.startsWith(recoveryRoot.absolutePath)
                if (isLiveFilesDst && liveFilesWrites >= 1 && !lockedCopyFailedOnce) {
                    lockedCopyFailedOnce = true
                    destinationMutatedBeforeFailure = localPref.isFile &&
                        localPref.readText().contains("partial_new_value") &&
                        (File(appPrefsDir, "extra_new.txt").exists() ||
                            File(appPrefsDir, "keep.txt").readText() == "new_keep" ||
                            File(filesDir, "global_prefs/locked.bin").exists())
                    throw java.io.IOException("Simulated deterministic mid-apply copy failure after live destination mutation")
                }
                val parent = dst.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                src.inputStream().use { input ->
                    dst.outputStream().use { output -> input.copyTo(output) }
                }
                if (isLiveFilesDst) {
                    liveFilesWrites += 1
                }
            }

            override fun deleteFile(target: File) {
                if (target.exists() && !target.delete()) {
                    throw java.io.IOException("Failed deleting ${target.absolutePath}")
                }
            }
        })
        try {
            val outcome = manager.restoreFromDirWithOutcome(backupDir)
            assertTrue("Expected mid-apply failure to fire once", lockedCopyFailedOnce)
            assertTrue("Expected destination mutation (extra_new.txt) before mid-apply failure", destinationMutatedBeforeFailure)
            assertFalse("Restore must fail when file copy fails", outcome.isComplete)
            assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, outcome.status)
            assertTrue(outcome.isRollbackAttempted)
            assertTrue(outcome.isRollbackSucceeded)
            assertTrue(outcome.isCleanupSucceeded)
            assertTrue("shared_prefs must be rolled back", localPref.isFile && localPref.readText().contains("original_value"))
            assertTrue("app_prefs/keep.txt must be rolled back", keepFile.isFile && keepFile.readText() == "orig_keep")
            assertFalse("Newly added extra_new.txt must be removed on rollback", File(appPrefsDir, "extra_new.txt").exists())
            assertTrue("Non-backup vot_sec_key.bin in filesDir must be preserved", keyFile.isFile)
            assertArrayEquals("vot_sec_key.bin contents must remain intact", keyBytes, keyFile.readBytes())
            assertTrue("Preexisting recovery dir must never be deleted", preexistingRecovery.isDirectory && preexistingManifest.isFile)
        } finally {
            manager.setRestoreIoOpsForTesting(null)
        }
    }

    @Test
    fun `2b_preStageInputReadFailure_noMutationPreservesOriginals`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"keep\">original_value</string></map>")

        val appPrefsDir = File(filesDir, "app_prefs").apply { mkdirs() }
        val keepFile = File(appPrefsDir, "keep.txt").apply { writeText("orig_keep") }

        val keyBytes = ByteArray(32) { (it + 11).toByte() }
        val keyFile = File(filesDir, "vot_sec_key.bin").apply { writeBytes(keyBytes) }

        val preexistingRecovery = File(recoveryRoot, "archive_preexisting").apply { mkdirs() }
        val preexistingManifest = File(preexistingRecovery, "recovery_manifest.json").apply { writeText("{\"keep\":true}") }

        val backupDir = tempFolder.newFolder("prestage_fail")
        File(backupDir, "shared_prefs").mkdirs()
        File(backupDir, "shared_prefs/yt_service_prefs.xml").writeText("<map><string name=\"keep\">new_val</string></map>")

        val manager = BackupAndRestoreManager(ctx)
        manager.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
            override fun copyFile(src: File, dst: File) {
                throw java.io.IOException("Simulated pre-stage input failure before destination write")
            }

            override fun deleteFile(target: File) {
                if (target.exists() && !target.delete()) {
                    throw java.io.IOException("Failed deleting ${target.absolutePath}")
                }
            }
        })
        try {
            val outcome = manager.restoreFromDirWithOutcome(backupDir)
            assertFalse(outcome.isComplete)
            assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, outcome.status)
            assertTrue("shared_prefs must remain byte-identical", localPref.isFile && localPref.readText().contains("original_value"))
            assertTrue("app_prefs/keep.txt must remain intact", keepFile.isFile && keepFile.readText() == "orig_keep")
            assertArrayEquals("vot_sec_key.bin must remain intact", keyBytes, keyFile.readBytes())
            assertTrue("Preexisting recovery dir must remain intact", preexistingRecovery.isDirectory && preexistingManifest.isFile)
        } finally {
            manager.setRestoreIoOpsForTesting(null)
        }
    }

    @Test
    fun `3_portableImport_usesSingleBatchCommitAndRejectsMixedInvalidMapAtomically`() {
        val wrapper = CountingSharedPrefsWrapper(ctx)
        val votData = VotData.instance(wrapper)
        val rawPrefs = wrapper.getSharedPreferences("vot_data", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()
        rawPrefs.edit().putInt("audio_booster_percent", 150).commit()
        wrapper.commitCalls.set(0)
        wrapper.applyCalls.set(0)

        val mixedOutcome = votData.applyPortablePreferencesTransactional(
            mapOf(
                "source_language" to "de",
                "audio_booster_percent" to "not_an_int"
            )
        )
        assertEquals(VotData.PortableApplyOutcome.Status.NO_MUTATION, mixedOutcome.status)
        assertFalse("Previously absent source_language must remain absent", rawPrefs.contains("source_language"))
        assertEquals(150, votData.audioBoosterPercent)
        assertEquals("Validation rejection must do 0 commits", 0, wrapper.commitCalls.get())

        wrapper.commitCalls.set(0)
        wrapper.applyCalls.set(0)
        val okRes = votData.importPortablePreferences(
            mapOf(
                "source_language" to "de",
                "audio_booster_percent" to 220,
                "auto_translate_enabled" to true,
                "unknown_future_key" to "ignored"
            )
        )
        assertEquals(3, okRes)
        assertEquals(VotData.PortableApplyOutcome.Status.COMPLETE, votData.lastPortableApplyOutcome.status)
        assertEquals("Batch import must perform exactly 1 synchronous commit()", 1, wrapper.commitCalls.get())
        assertEquals("Batch import must NOT use async apply()", 0, wrapper.applyCalls.get())
        assertEquals("de", votData.sourceLanguage)
        assertEquals(220, votData.audioBoosterPercent)
        assertTrue(votData.isAutoTranslateEnabled)
    }

    @Test
    fun `4_portableCommitFailure_rollsBackPresentAndPreviouslyAbsentKeys_and_reportsRecoveryRequiredIfRollbackFails`() {
        val failNext = AtomicInteger(0)
        val wrapper = CountingSharedPrefsWrapper(ctx, failNext)
        val votData = VotData.instance(wrapper)
        val rawPrefs = wrapper.getSharedPreferences("vot_data", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()
        rawPrefs.edit().putInt("audio_booster_percent", 180).commit()

        assertFalse(rawPrefs.contains("source_language"))
        assertFalse(rawPrefs.contains("auto_translate_enabled"))

        // Fail 1st commit (apply), allow 2nd commit (rollback) -> ROLLED_BACK
        failNext.set(1)
        val res = votData.importPortablePreferencesJson(
            """{"schemaVersion":1,"preferences":{"source_language":"de","audio_booster_percent":250,"auto_translate_enabled":true}}"""
        )

        assertTrue("Commit failure must return < 0", res < 0)
        val rolledBackOutcome = votData.lastPortableApplyOutcome
        assertEquals(VotData.PortableApplyOutcome.Status.ROLLED_BACK, rolledBackOutcome.status)
        assertTrue(rolledBackOutcome.isRollbackAttempted)
        assertTrue(rolledBackOutcome.isRollbackVerified)
        assertEquals(180, votData.audioBoosterPercent)
        assertFalse("Previously absent source_language must be removed on rollback", rawPrefs.contains("source_language"))
        assertFalse("Previously absent auto_translate_enabled must be removed on rollback", rawPrefs.contains("auto_translate_enabled"))

        // Now use BatchCommitter seam: mutate editor on apply commit before returning false, AND fail rollback commit -> RECOVERY_REQUIRED
        votData.setBatchCommitterForTesting(VotData.BatchCommitter { editor ->
            editor.commit() // writes live values then reports false
            false
        })
        val res2 = votData.importPortablePreferencesJson(
            """{"schemaVersion":1,"preferences":{"source_language":"es","audio_booster_percent":260}}"""
        )
        assertEquals(-1, res2)
        val recOutcome = votData.lastPortableApplyOutcome
        assertTrue(recOutcome.isRecoveryRequired)
        assertTrue(recOutcome.isRollbackAttempted)
        assertFalse(recOutcome.isRollbackVerified)
        assertEquals("PORTABLE_ROLLBACK_FAILED", recOutcome.errorCode)
    }

    @Test
    fun `5_applyAndRollbackBothFail_retainsSnapshotWritesPendingMarkerAndBlocksRetries`() {
        val votData = VotData.instance(ctx)
        votData.setOAuthToken("FAKE_OAUTH_NEVER_IN_MANIFEST")
        votData.setVoxProxyPassword("FAKE_PROXY_PW_NEVER_IN_MANIFEST")
        votData.setSourceLanguage("fr")

        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"keep\">original_value</string></map>")

        val appPrefsDir = File(filesDir, "app_prefs").apply { mkdirs() }
        File(appPrefsDir, "keep.txt").writeText("orig_file")

        val backupDir = tempFolder.newFolder("double_fail_backup")
        File(backupDir, "shared_prefs").mkdirs()
        File(backupDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">new_value</string></map>")
        File(backupDir, "files/app_prefs").mkdirs()
        File(backupDir, "files/app_prefs/fail_apply.txt").writeText("trigger_fail")

        val manager = BackupAndRestoreManager(ctx)
        manager.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
            override fun copyFile(src: File, dst: File) {
                if (src.name == "fail_apply.txt") {
                    throw IOException("Injected files apply failure")
                }
                if (dst.absolutePath.contains("shared_prefs") && src.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                    throw IOException("Injected shared_prefs rollback failure")
                }
                copyRaw(src, dst)
            }

            override fun deleteFile(target: File) {
                if (target.exists() && !target.delete()) {
                    throw IOException("Unable to delete " + target.name)
                }
            }
        })

        val outcome = manager.restoreFromDirWithOutcome(backupDir)

        assertFalse(outcome.isComplete)
        assertTrue(outcome.isRecoveryRequired)
        assertTrue(outcome.isRollbackAttempted)
        assertFalse(outcome.isRollbackSucceeded)
        assertFalse(outcome.isCleanupSucceeded)
        assertEquals("ROLLBACK_FAILED", outcome.errorCode)
        assertNotNull(outcome.recoverySnapshotPath)

        val retainedSnapshot = File(outcome.recoverySnapshotPath!!)
        assertTrue("Durable snapshot must be retained on rollback failure", retainedSnapshot.isDirectory)
        val manifestFile = File(retainedSnapshot, BackupAndRestoreManager.RECOVERY_MANIFEST_FILE)
        assertTrue("recovery_manifest.json must exist", manifestFile.isFile)
        val manifestText = manifestFile.readText()
        assertFalse("Manifest must not leak OAuth secret", manifestText.contains("FAKE_OAUTH_NEVER_IN_MANIFEST"))
        assertFalse("Manifest must not leak proxy password", manifestText.contains("FAKE_PROXY_PW_NEVER_IN_MANIFEST"))

        val pendingMarker = File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE)
        assertTrue("pending_recovery.json must be written", pendingMarker.isFile)
        val markerText = pendingMarker.readText()
        assertFalse(markerText.contains("FAKE_OAUTH_NEVER_IN_MANIFEST"))
        assertFalse(markerText.contains("FAKE_PROXY_PW_NEVER_IN_MANIFEST"))

        // Retry with clean RestoreIoOps must fail closed without mutation
        val retryManager = BackupAndRestoreManager(ctx)
        val retryOutcome = retryManager.restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, retryOutcome.status)
        assertEquals("PENDING_RECOVERY_PRESENT", retryOutcome.errorCode)
    }

    @Test
    fun `6_mixedRestorePortableFailure_rollsBackSharedPrefsAndFiles_and_tracksCleanupFailureSeparately`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"keep\">original_value</string></map>")
        val appPrefsDir = File(filesDir, "app_prefs").apply { mkdirs() }
        val keepFile = File(appPrefsDir, "keep.txt").apply { writeText("orig_file") }

        val votData = VotData.instance(ctx)
        votData.setSourceLanguage("fr")
        votData.setAudioBoosterPercent(130)

        val backupDir = tempFolder.newFolder("mixed_portable_fail")
        File(backupDir, "shared_prefs").mkdirs()
        File(backupDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">new_value</string></map>")
        File(backupDir, "files/app_prefs").mkdirs()
        File(backupDir, "files/app_prefs/keep.txt").writeText("new_file")
        File(backupDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"source_language":"de","audio_booster_percent":240}}""")

        // Fail portable batch commit (1st commit) while allowing rollback commit (2nd commit)
        val commits = AtomicInteger(0)
        votData.setBatchCommitterForTesting(VotData.BatchCommitter { editor ->
            if (commits.incrementAndGet() == 1) {
                false
            } else {
                editor.commit()
            }
        })

        // Also inject snapshot delete failure on cleanup to verify cleanupSucceeded=false is measured separately
        val manager = BackupAndRestoreManager(ctx)
        manager.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
            override fun copyFile(src: File, dst: File) {
                copyRaw(src, dst)
            }

            override fun deleteFile(target: File) {
                if (target.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                    throw IOException("Injected cleanup failure")
                }
                if (target.exists() && !target.delete()) {
                    throw IOException("Delete failed")
                }
            }
        })

        val outcome = manager.restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, outcome.status)
        assertTrue(outcome.isRollbackAttempted)
        assertTrue(outcome.isRollbackSucceeded)
        assertFalse("Cleanup failure must be recorded separately", outcome.isCleanupSucceeded)
        assertTrue(localPref.readText().contains("original_value"))
        assertEquals("orig_file", keepFile.readText())
        assertEquals("fr", votData.sourceLanguage)
        assertEquals(130, votData.audioBoosterPercent)
        assertNull("No pending_recovery.json should be written when rollback succeeded", File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE).takeIf { it.exists() })
    }

    @Test
    fun `7_backupToDir_excludesRecoveryRoot_and_gdriveAndZipHonorPendingRecovery`() {
        recoveryRoot.mkdirs()
        File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE).writeText("""{"status":"RECOVERY_REQUIRED"}""")
        File(recoveryRoot, "snap_1").mkdirs()
        File(recoveryRoot, "snap_1/recovery_manifest.json").writeText("""{"keys":[]}""")

        val backupOut = tempFolder.newFolder("backup_out_no_recovery")
        BackupAndRestoreManager(ctx).backupToDir(backupOut)
        assertFalse(
            "backupToDir must never copy .vox_restore_recovery",
            File(backupOut, "files/${BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME}").exists()
        )

        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"keep\">original_value</string></map>")

        val stagingDir = tempFolder.newFolder("gdrive_staging_pending")
        File(stagingDir, "shared_prefs").mkdirs()
        File(stagingDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">evil_overwrite</string></map>")

        val exits = AtomicInteger(0)
        val errors = AtomicInteger(0)
        val gdrive = GDriveBackupManager.instance(ctx)
        gdrive.setExitSchedulerForTesting(GDriveBackupManager.ExitScheduler { exits.incrementAndGet() })

        val okOld = gdrive.applyOldRestoreStagingForTesting(stagingDir) { errors.incrementAndGet() }
        assertFalse("GDrive old restore must fail closed when pending_recovery.json exists", okOld)
        assertEquals(0, exits.get())
        assertEquals(1, errors.get())
        assertEquals("PENDING_RECOVERY_PRESENT", gdrive.lastRestoreOutcome.errorCode)
        assertFalse(ShadowToast.showedToast(ctx.getString(R.string.msg_done)))
        assertTrue(localPref.readText().contains("original_value"))

        val zipFile = File(tempFolder.root, "gdrive_pending.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":1,"preferences":{"source_language":"de"}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        val okZip = gdrive.applyDownloadedZipForTesting(zipFile) { errors.incrementAndGet() }
        assertFalse("GDrive zip restore must fail closed when pending_recovery.json exists", okZip)
        assertEquals(0, exits.get())
        assertEquals(2, errors.get())
        assertTrue("Pending recovery marker must survive ZIP staging cleanup", File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE).isFile)
    }

    @Test
    fun `8_concurrentRestoreCalls_areSerializedAndConsistent`() {
        val backupA = tempFolder.newFolder("concurrent_a")
        File(backupA, "shared_prefs").mkdirs()
        File(backupA, "shared_prefs/yt_service_prefs.xml").writeText("<map><string name=\"src\">A</string></map>")
        File(backupA, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"source_language":"fr","audio_booster_percent":140}}""")

        val backupB = tempFolder.newFolder("concurrent_b")
        File(backupB, "shared_prefs").mkdirs()
        File(backupB, "shared_prefs/yt_service_prefs.xml").writeText("<map><string name=\"src\">B</string></map>")
        File(backupB, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"source_language":"de","audio_booster_percent":260}}""")

        val pool = Executors.newFixedThreadPool(2)
        val startGate = CountDownLatch(1)
        try {
            val f1 = pool.submit<BackupAndRestoreManager.RestoreOutcome> {
                startGate.await()
                BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupA)
            }
            val f2 = pool.submit<BackupAndRestoreManager.RestoreOutcome> {
                startGate.await()
                BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupB)
            }
            startGate.countDown()
            val o1 = f1.get(15, TimeUnit.SECONDS)
            val o2 = f2.get(15, TimeUnit.SECONDS)
            assertTrue(o1.isComplete)
            assertTrue(o2.isComplete)

            val finalPref = File(sharedPrefsDir, "yt_service_prefs.xml").readText()
            val votData = VotData.instance(ctx)
            val matchesA = finalPref.contains(">A<") && votData.sourceLanguage == "fr" && votData.audioBoosterPercent == 140
            val matchesB = finalPref.contains(">B<") && votData.sourceLanguage == "de" && votData.audioBoosterPercent == 260
            assertTrue("Final state must match either backup A or backup B atomically without cross-domain tearing", matchesA || matchesB)
        } finally {
            pool.shutdownNow()
        }
    }
}
