package com.liskovsoft.smartyoutubetv2.common.vox

import android.app.Activity
import android.content.Context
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
import org.junit.Assert.fail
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
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * B10: Recovery Usability, Sequence-Based Durable Journal, Strict Dir Readability,
 * Marker Delete Verification, and End-to-End BackupSettingsPresenter / GDriveBackupManager Tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VotB10UsabilityAndDurabilityTest {

    private class SimulatedCrashError(message: String) : Error(message)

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

    private fun createBasicBackup(name: String, prefVal: String, fileVal: String, srcLang: String): File {
        val backupDir = tempFolder.newFolder(name)
        File(backupDir, "shared_prefs").mkdirs()
        File(backupDir, "shared_prefs/yt_service_prefs.xml").writeText("<map><string name=\"k\">$prefVal</string></map>")
        File(backupDir, "files/app_prefs").mkdirs()
        File(backupDir, "files/app_prefs/state.txt").writeText(fileVal)
        File(backupDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"source_language":"$srcLang"}}""")
        return backupDir
    }

    private fun setRestoreIoOps(
        manager: BackupAndRestoreManager,
        onCopy: ((src: File, dst: File, defaultCopy: () -> Unit) -> Unit)? = null,
        onDelete: ((target: File, defaultDelete: () -> Unit) -> Unit)? = null,
        onListDir: ((dir: File, defaultList: () -> Array<File>?) -> Array<File>?)? = null
    ) {
        val iface = BackupAndRestoreManager.RestoreIoOps::class.java
        val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
            when (method.name) {
                "copyFile" -> {
                    val src = args[0] as File
                    val dst = args[1] as File
                    val defaultCopy = { copyRaw(src, dst) }
                    if (onCopy != null) onCopy(src, dst, defaultCopy) else defaultCopy()
                    null
                }
                "deleteFile" -> {
                    val target = args[0] as File
                    val defaultDelete = {
                        if (target.exists() && !target.delete()) {
                            throw IOException("Unable to delete: ${target.name}")
                        }
                    }
                    if (onDelete != null) onDelete(target, defaultDelete) else defaultDelete()
                    null
                }
                "listDir" -> {
                    val dir = args[0] as File
                    val defaultList = { dir.listFiles() }
                    if (onListDir != null) onListDir(dir, defaultList) else defaultList()
                }
                else -> null
            }
        } as BackupAndRestoreManager.RestoreIoOps
        manager.setRestoreIoOpsForTesting(proxy)
    }

    private fun setJournalIoOps(
        manager: BackupAndRestoreManager,
        onWriteJournal: ((targetFile: File, jsonContent: String, defaultWrite: () -> Unit) -> Unit)? = null,
        onFsync: ((fos: FileOutputStream, defaultFsync: () -> Unit) -> Unit)? = null,
        onListChildren: ((root: File, defaultList: () -> Array<File>?) -> Array<File>?)? = null
    ) {
        val iface = BackupAndRestoreManager.JournalIoOps::class.java
        val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
            when (method.name) {
                "writeJournalAtomically" -> {
                    val targetFile = args[0] as File
                    val content = args[1] as String
                    val defaultWrite = {
                        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp.test")
                        FileOutputStream(tmp).use { out ->
                            out.write(content.toByteArray(Charset.forName("UTF-8")))
                            out.flush()
                            val defaultFsync = { out.fd.sync() }
                            if (onFsync != null) onFsync(out, defaultFsync) else defaultFsync()
                        }
                        if (!tmp.renameTo(targetFile)) {
                            throw IOException("Rename failed in test helper")
                        }
                    }
                    if (onWriteJournal != null) onWriteJournal(targetFile, content, defaultWrite) else defaultWrite()
                    null
                }
                "fsync" -> {
                    val fos = args[0] as FileOutputStream
                    val defaultFsync = { fos.fd.sync() }
                    if (onFsync != null) onFsync(fos, defaultFsync) else defaultFsync()
                    null
                }
                "listRecoveryChildren" -> {
                    val root = args[0] as File
                    val defaultList = { root.listFiles() }
                    if (onListChildren != null) onListChildren(root, defaultList) else defaultList()
                }
                else -> null
            }
        } as BackupAndRestoreManager.JournalIoOps
        manager.setJournalIoOpsForTesting(proxy)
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
        val fileName = String.format(java.util.Locale.US, "journal_%03d_%s.json", seq, phase)
        File(snapDir, fileName).writeText(signJournalJson(journal), Charset.forName("UTF-8"))
        return snapDir
    }

    private fun invokeStrictCopyMethod(name: String, manager: BackupAndRestoreManager, src: File, dst: File) {
        val m = BackupAndRestoreManager::class.java.getDeclaredMethod(name, File::class.java, File::class.java)
        m.isAccessible = true
        try {
            m.invoke(manager, src, dst)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    private fun assertStrictCopyThrowsOnNonDirOrUnreadable(methodName: String) {
        val mgr = BackupAndRestoreManager(ctx)
        val regularFile = File(tempFolder.root, "not_a_dir_$methodName")
        regularFile.writeText("content")
        val dst = File(tempFolder.root, "dst_$methodName")

        var threwNonDir = false
        try {
            invokeStrictCopyMethod(methodName, mgr, regularFile, dst)
        } catch (_: IOException) {
            threwNonDir = true
        }
        assertTrue("$methodName must throw IOException when existing src is not a directory", threwNonDir)

        // Existing directory whose listDir() returns null (simulates unreadable directory)
        val unreadableDir = tempFolder.newFolder("unreadable_$methodName")
        setRestoreIoOps(mgr, onListDir = { dir, defaultList ->
            if (dir == unreadableDir) null else defaultList()
        })
        var threwNullList = false
        try {
            invokeStrictCopyMethod(methodName, mgr, unreadableDir, dst)
        } catch (_: IOException) {
            threwNullList = true
        }
        assertTrue("$methodName must throw IOException when listDir(existingDir) returns null", threwNullList)
    }

    @Test
    fun `a_unreadableOrNonDirectoryInStrictCopy_failsBeforeMutatingLiveState`() {
        // RestoreIoOps must expose testable listDir(File)
        val listDirMethod = try {
            BackupAndRestoreManager.RestoreIoOps::class.java.getMethod("listDir", File::class.java)
        } catch (e: NoSuchMethodException) {
            fail("RestoreIoOps must provide listDir(File): ${e.message}")
            return
        }
        assertNotNull(listDirMethod)

        assertStrictCopyThrowsOnNonDirOrUnreadable("copyNonSensitivePrefsDirStrict")
        assertStrictCopyThrowsOnNonDirOrUnreadable("copyAllowedFilesDirStrict")
        assertStrictCopyThrowsOnNonDirOrUnreadable("copyDirStrict")

        // End-to-end: unreadable live files/app_prefs during snapshot MUST abort BEFORE mutating live shared_prefs or VotData
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_a</string></map>")
        }
        val appPrefsSubdir = File(filesDir, "app_prefs").apply { mkdirs() }
        File(appPrefsSubdir, "state.txt").writeText("orig_file_a")
        VotData.instance(ctx).setSourceLanguage("fr")

        val backupDir = createBasicBackup("backup_a", "mutated_a", "mutated_file_a", "de")
        val mgr = BackupAndRestoreManager(ctx)
        setRestoreIoOps(mgr, onListDir = { dir, defaultList ->
            if (dir.canonicalPath == appPrefsSubdir.canonicalPath) null else defaultList()
        })

        val outcome = mgr.restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, outcome.status)
        assertTrue("Live shared_prefs must not be mutated when snapshot copy hits unreadable dir", localPref.readText().contains("orig_a"))
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)
    }

    @Test
    fun `b_absentDirectorySucceeds_and_fsyncErrorOnSnapshotOrLiveCopyPropagates`() {
        // 1) Absent mFilesDir (!srcDir.exists()) must succeed cleanly during portable/prefs restore
        if (filesDir.exists()) {
            filesDir.deleteRecursively()
        }
        assertFalse(filesDir.exists())
        VotData.instance(ctx).setSourceLanguage("fr")
        val backupPortable = tempFolder.newFolder("backup_b_absent")
        File(backupPortable, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"source_language":"es"}}""")
        val okAbsent = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupPortable)
        assertTrue("Absent mFilesDir must not fail restore", okAbsent.isComplete)
        assertEquals("es", VotData.instance(ctx).sourceLanguage)

        // 2) fsync error on snapshot file copy (before PREPARED) must propagate and prevent live mutation
        cleanupTestDirs()
        VotData.resetForTesting()
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_b</string></map>")
        }
        VotData.instance(ctx).setSourceLanguage("fr")
        val backupWithPrefs = createBasicBackup("backup_b_fsync", "new_b", "new_file_b", "de")

        val fsyncCallsBeforePrepared = AtomicInteger(0)
        val mgrFailSnapshotFsync = BackupAndRestoreManager(ctx)
        setJournalIoOps(mgrFailSnapshotFsync, onFsync = { _, defaultFsync ->
            if (fsyncCallsBeforePrepared.incrementAndGet() == 1) {
                throw IOException("Injected fsync failure on snapshot file copy")
            }
            defaultFsync()
        })

        val oSnapFail = mgrFailSnapshotFsync.restoreFromDirWithOutcome(backupWithPrefs)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, oSnapFail.status)
        assertTrue(localPref.readText().contains("orig_b"))
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)

        // 3) Count fsync calls during a full restore: must sync BOTH copied files (snapshot + live) AND journal files
        val totalFsyncCalls = AtomicInteger(0)
        val mgrCountFsync = BackupAndRestoreManager(ctx)
        setJournalIoOps(mgrCountFsync, onFsync = { _, defaultFsync ->
            totalFsyncCalls.incrementAndGet()
            defaultFsync()
        })
        val oCount = mgrCountFsync.restoreFromDirWithOutcome(backupWithPrefs)
        assertTrue(oCount.isComplete)
        // At least: 1 snapshot shared_prefs + 3 journals (PREPARED, APPLYING, COMMITTED) + 2 live copies (shared_prefs + files) = 6
        assertTrue(
            "Expected fsync on copied snapshot/live files plus 3 journal phases, got ${totalFsyncCalls.get()}",
            totalFsyncCalls.get() >= 6
        )
    }

    @Test
    fun `c_sequenceJournalCrashBoundary_zeroWindow_orphanTmpIgnored_orphanPrevUntrusted`() {
        // 1) Normal restore writes monotonic sequence journal files and NEVER creates .prev files
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_c</string></map>")
        }
        File(filesDir, "app_prefs").mkdirs()
        File(filesDir, "app_prefs/state.txt").writeText("orig_file_c")
        VotData.instance(ctx).setSourceLanguage("fr")

        val backupC1 = createBasicBackup("backup_c1", "new_c1", "new_file_c1", "de")
        val mgrRetain = BackupAndRestoreManager(ctx)
        setRestoreIoOps(mgrRetain, onDelete = { target, defaultDelete ->
            if (target.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                throw IOException("Retain snapshot to inspect sequence journal files")
            }
            defaultDelete()
        })
        val oC1 = mgrRetain.restoreFromDirWithOutcome(backupC1)
        assertTrue(oC1.isComplete)
        val retainedSnap = File(oC1.recoverySnapshotPath!!)
        val names = retainedSnap.list()?.toSet() ?: emptySet()
        assertTrue("Expected journal_001_PREPARED.json, got $names", names.contains("journal_001_PREPARED.json"))
        assertTrue("Expected journal_002_APPLYING.json, got $names", names.contains("journal_002_APPLYING.json"))
        assertTrue("Expected journal_003_COMMITTED.json, got $names", names.contains("journal_003_COMMITTED.json"))
        assertFalse("Legacy transaction_journal.json must not be written", names.contains("transaction_journal.json"))
        assertTrue("No .prev files may be created", names.none { it.contains(".prev") })
        retainedSnap.deleteRecursively()

        // 2) Fault between writing .tmp and renaming journal_002_APPLYING.json:
        //    journal_001_PREPARED.json stays intact (ZERO window with missing journal) + orphan .tmp is ignored
        cleanupTestDirs()
        VotData.resetForTesting()
        localPref.writeText("<map><string name=\"k\">orig_c2</string></map>")
        File(filesDir, "app_prefs").mkdirs()
        File(filesDir, "app_prefs/state.txt").writeText("orig_file_c2")
        VotData.instance(ctx).setSourceLanguage("fr")

        val backupC2 = createBasicBackup("backup_c2", "new_c2", "new_file_c2", "de")
        val mgrCrashBoundary = BackupAndRestoreManager(ctx)
        setJournalIoOps(mgrCrashBoundary, onWriteJournal = { targetFile, _, defaultWrite ->
            if (targetFile.name.contains("APPLYING")) {
                // Leave an orphan .tmp file behind as if crash occurred before renameTo(journal_002_APPLYING.json)
                File(targetFile.parentFile, "${targetFile.name}.tmp.orphan-crash").writeText("{partial_corrupt")
                throw SimulatedCrashError("Crash between staging .tmp and renameTo APPLYING")
            }
            defaultWrite()
        })
        try {
            mgrCrashBoundary.restoreFromDirWithOutcome(backupC2)
            fail("Expected SimulatedCrashError")
        } catch (_: SimulatedCrashError) {
        }

        val snapDirs = recoveryRoot.listFiles()?.filter { it.isDirectory && it.name.startsWith("snap_") } ?: emptyList()
        assertEquals(1, snapDirs.size)
        val crashSnap = snapDirs[0]
        assertTrue(File(crashSnap, "journal_001_PREPARED.json").isFile)
        assertTrue(File(crashSnap, "journal_002_APPLYING.json.tmp.orphan-crash").isFile)

        // Recovering must ignore orphan .tmp, trust valid journal_001_PREPARED.json, and complete cleanly
        val recC2 = BackupAndRestoreManager(ctx).recoverPendingTransaction()
        assertTrue("Recovery should ignore orphan .tmp and succeed using journal_001_PREPARED.json", recC2.isComplete)
        assertTrue(localPref.readText().contains("orig_c2"))
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)

        // 3) Corrupt journal_002_APPLYING.json alongside valid journal_001_PREPARED.json MUST fail closed (not silently use seq 1)
        cleanupTestDirs()
        VotData.resetForTesting()
        localPref.writeText("<map><string name=\"k\">orig_c3</string></map>")
        VotData.instance(ctx).setSourceLanguage("fr")
        val corruptSeqSnap = writeValidSeqSnapDir("snap_corrupt_seq2", 1, "PREPARED", mapOf("yt_service_prefs.xml" to "orig_c3"))
        File(corruptSeqSnap, "journal_002_APPLYING.json").writeText("{corrupt_seq_2")
        val recC3 = BackupAndRestoreManager(ctx).recoverPendingTransaction()
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, recC3.status)
        assertEquals("CORRUPT_TRANSACTION_JOURNAL", recC3.errorCode)

        // 4) Orphan .prev file without any valid journal_*.json or transaction_journal.json MUST NOT be trusted
        cleanupTestDirs()
        val prevOnlySnap = File(recoveryRoot, "snap_orphan_prev").apply { mkdirs() }
        File(prevOnlySnap, "transaction_journal.json.prev.1234").writeText("{}")
        val blockedPrev = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupC2)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, blockedPrev.status)
        val recPrev = BackupAndRestoreManager(ctx).recoverPendingTransaction()
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, recPrev.status)
    }

    @Test
    fun `d_pendingMarkerDeleteFailure_and_cleanupRemainders_keepRecoveryRequiredAndBlockRetry`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">mutated_d</string></map>")
        }
        File(filesDir, "app_prefs").mkdirs()
        File(filesDir, "app_prefs/state.txt").writeText("mutated_file_d")
        VotData.instance(ctx).setSourceLanguage("de")

        val snapDir = writeValidSeqSnapDir(
            "snap_marker_del",
            2,
            "APPLYING",
            sharedPrefsMap = mapOf("yt_service_prefs.xml" to "<map><string name=\"k\">orig_d</string></map>"),
            filesMap = mapOf("app_prefs/state.txt" to "orig_file_d")
        )
        val directPending = File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE)
        directPending.writeText("""{"errorCode":"ROLLBACK_FAILED"}""")
        val nestedPending = File(snapDir, BackupAndRestoreManager.PENDING_RECOVERY_FILE)
        nestedPending.writeText("""{"errorCode":"ROLLBACK_FAILED"}""")

        // Inject deleteFile failure on pending_recovery.json
        val mgr = BackupAndRestoreManager(ctx)
        setRestoreIoOps(mgr, onDelete = { target, defaultDelete ->
            if (target.name == BackupAndRestoreManager.PENDING_RECOVERY_FILE) {
                throw IOException("Injected pending marker delete failure")
            }
            defaultDelete()
        })

        val outcome = mgr.recoverPendingTransaction()
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, outcome.status)
        assertFalse(outcome.isComplete)
        assertFalse(outcome.isCleanupSucceeded)
        assertEquals("PENDING_MARKER_DELETE_FAILED", outcome.errorCode)
        assertTrue(directPending.exists() || nestedPending.exists())

        // Subsequent restore MUST remain safely blocked
        val nextBackup = createBasicBackup("backup_d_next", "evil_d", "evil_file_d", "es")
        val blocked = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(nextBackup)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, blocked.status)
        assertFalse(blocked.isComplete)
        assertTrue(localPref.readText().contains("orig_d"))

        // If pending marker delete succeeds on clean manager, recovery completes and unblocks
        val recClean = BackupAndRestoreManager(ctx).recoverPendingTransaction()
        assertTrue(recClean.isComplete)
        assertTrue(recClean.isCleanupSucceeded)
        assertFalse(directPending.exists())
        assertFalse(nestedPending.exists())

        // Truly orphan pending_recovery.json with NO snapshot MUST fail closed as ORPHAN_PENDING_MARKER
        recoveryRoot.mkdirs()
        val orphanMarker = File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE)
        orphanMarker.writeText("""{"errorCode":"ROLLBACK_FAILED"}""")
        val orphanOutcome = BackupAndRestoreManager(ctx).recoverPendingTransaction()
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, orphanOutcome.status)
        assertEquals("ORPHAN_PENDING_MARKER", orphanOutcome.errorCode)
        assertTrue(orphanMarker.exists())
        orphanMarker.delete()

        // Remainder file inside snapDir when deleteFile fails or no-ops -> cleanupSucceeded must be false
        val snapRemain = writeValidSeqSnapDir(
            "snap_remain_d",
            2,
            "APPLYING",
            sharedPrefsMap = mapOf("yt_service_prefs.xml" to "<map><string name=\"k\">orig_rem</string></map>")
        )
        val mgrRemain = BackupAndRestoreManager(ctx)
        setRestoreIoOps(mgrRemain, onDelete = { target, defaultDelete ->
            if (target.absolutePath.contains("snap_remain_d") && target.name.endsWith(".json")) {
                // Silent delete failure: file remains on disk
                return@setRestoreIoOps
            }
            defaultDelete()
        })
        val remainOutcome = mgrRemain.recoverPendingTransaction()
        assertTrue(remainOutcome.isComplete)
        assertFalse("deleteDirBestEffort must return false when any file remains", remainOutcome.isCleanupSucceeded)
        assertTrue(snapRemain.exists())
        snapRemain.deleteRecursively()
    }

    @Test
    fun `e_endToEndUiControllerRecovery_presenterAndGDrive_restoresAndUnblocksOnlyAfterVerifiedRecovery`() {
        val actionResId = ctx.resources.getIdentifier("vox_restore_recovery_action", "string", ctx.packageName)
        assertTrue("Missing localized string vox_restore_recovery_action", actionResId != 0)
        val actionTitle = ctx.getString(actionResId)

        // 1) Ambiguous / multiple snapshots -> BackupSettingsPresenter exposes recovery action, fails closed without auto-destructive deletion or retry
        writeValidSeqSnapDir("snap_multi_e1", 2, "APPLYING", mapOf("yt_service_prefs.xml" to "a"))
        writeValidSeqSnapDir("snap_multi_e2", 1, "PREPARED", mapOf("yt_service_prefs.xml" to "b"))

        val exitCalls = AtomicInteger(0)
        val presenter = BackupSettingsPresenter.instance(ctx)
        val setExitMethod = BackupSettingsPresenter::class.java.getMethod("setExitSchedulerForTesting", Runnable::class.java)
        setExitMethod.invoke(presenter, Runnable { exitCalls.incrementAndGet() })

        fakeView.showCalls.clear()
        presenter.show()
        assertTrue("BackupSettingsPresenter must show dialog", fakeView.showCalls.isNotEmpty())
        val firstCall = fakeView.showCalls.last()
        val topOptions = firstCall.categories.flatMap { it.options ?: emptyList() }
        assertTrue("Top item in BackupSettingsPresenter dialog must be recovery action", topOptions.isNotEmpty() && topOptions[0].title == actionTitle)

        // Invoke recovery action -> confirm dialog -> confirm
        fakeView.showCalls.clear()
        topOptions[0].onSelect(true)
        assertTrue("Recovery action should open confirmation dialog", fakeView.showCalls.isNotEmpty())
        val confirmOptions = fakeView.showCalls.last().categories.flatMap { it.options ?: emptyList() }
        val confirmBtn = confirmOptions.first { it.title == ctx.getString(R.string.btn_confirm) }
        confirmBtn.onSelect(true)

        assertEquals("Failed/ambiguous recovery must NOT schedule exit", 0, exitCalls.get())
        assertTrue("Multiple snapshots must NOT be auto-deleted on failed recovery", File(recoveryRoot, "snap_multi_e1").exists())
        assertTrue("Multiple snapshots must NOT be auto-deleted on failed recovery", File(recoveryRoot, "snap_multi_e2").exists())
        val lastOutcomeMethod = BackupSettingsPresenter::class.java.getMethod("getLastRecoveryOutcomeForTesting")
        val ambiguousOutcome = lastOutcomeMethod.invoke(presenter) as BackupAndRestoreManager.RestoreOutcome
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, ambiguousOutcome.status)

        // 2) Valid interrupted transaction (crash after all 3 domains applied, with absent keys + secrets preserved)
        cleanupTestDirs()
        VotData.resetForTesting()
        BackupSettingsPresenter.unhold()
        GDriveBackupManager.unhold()
        resetAppDialogPresenterSingleton()
        AppDialogPresenter.instance(ctx).setView(fakeView)

        val rawVotPrefs = ctx.getSharedPreferences("vot_data", Context.MODE_PRIVATE)
        val vot = VotData.instance(ctx)
        val oauthSentinel = "SYNTHETIC_B10_OAUTH_DO_NOT_LEAK"
        val proxySentinel = "SYNTHETIC_B10_PROXY_DO_NOT_LEAK"
        vot.setOAuthToken(oauthSentinel)
        vot.setVoxProxyPassword(proxySentinel)
        vot.setSourceLanguage("fr")
        vot.setAudioBoosterPercent(225)
        vot.setAutoTranslateEnabled(true)

        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_e</string></map>")
        }
        val keepFile = File(filesDir, "app_prefs/state.txt").apply {
            parentFile?.mkdirs()
            writeText("orig_file_e")
        }

        val badImportBackup = tempFolder.newFolder("backup_e_crash")
        File(badImportBackup, "shared_prefs").mkdirs()
        File(badImportBackup, "shared_prefs/yt_service_prefs.xml").writeText("<map><string name=\"k\">new_e</string></map>")
        File(badImportBackup, "files/app_prefs").mkdirs()
        File(badImportBackup, "files/app_prefs/state.txt").writeText("new_file_e")
        File(badImportBackup, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE).writeText(
            """{"schemaVersion":1,"preferences":{"source_language":"de","audio_booster_percent":290,"auto_translate_enabled":false,"target_language":"es","original_volume_percent":65}}"""
        )

        val crashMgr = BackupAndRestoreManager(ctx)
        setJournalIoOps(crashMgr, onWriteJournal = { _, content, defaultWrite ->
            if (content.contains("\"COMMITTED\"")) {
                throw SimulatedCrashError("Simulated crash before COMMITTED")
            }
            defaultWrite()
        })
        try {
            crashMgr.restoreFromDirWithOutcome(badImportBackup)
            fail("Expected SimulatedCrashError")
        } catch (_: SimulatedCrashError) {
        }

        // Verify GDrive restore is blocked with localized message
        val gdrive = GDriveBackupManager.instance(ctx)
        val gdriveExits = AtomicInteger(0)
        gdrive.setExitSchedulerForTesting(GDriveBackupManager.ExitScheduler { gdriveExits.incrementAndGet() })
        ShadowToast.reset()
        gdrive.restore()
        assertEquals(0, gdriveExits.get())
        assertNotNull(gdrive.lastRestoreOutcome)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, gdrive.lastRestoreOutcome.status)
        val toastMsg = ShadowToast.getTextOfLatestToast() ?: ""
        assertFalse("Blocked toast must be localized, not hardcoded English", toastMsg.startsWith("Restore blocked ("))

        // Fresh BackupSettingsPresenter -> dialog top action AND Google Drive submenu expose recovery action
        val presenter2 = BackupSettingsPresenter.instance(ctx)
        val uiExitCalls = AtomicInteger(0)
        setExitMethod.invoke(presenter2, Runnable { uiExitCalls.incrementAndGet() })

        fakeView.showCalls.clear()
        presenter2.show()
        val mainTopOptions = fakeView.showCalls.last().categories.flatMap { it.options ?: emptyList() }
        assertEquals(actionTitle, mainTopOptions[0].title)

        // Check Google Drive submenu also exposes recovery action
        val gdriveBtn = mainTopOptions.first { it.title == "Google Drive" }
        fakeView.showCalls.clear()
        gdriveBtn.onSelect(true)
        val gdriveSubOptions = fakeView.showCalls.last().categories.flatMap { it.options ?: emptyList() }
        assertTrue("Google Drive submenu must expose recovery action when blocked", gdriveSubOptions.any { it.title == actionTitle })

        // Invoke recovery from UI presenter -> confirm -> schedules exit ONCE and restores everything on fresh instances
        fakeView.showCalls.clear()
        mainTopOptions[0].onSelect(true)
        val confirmUiBtn = fakeView.showCalls.last().categories.flatMap { it.options ?: emptyList() }
            .first { it.title == ctx.getString(R.string.btn_confirm) }
        confirmUiBtn.onSelect(true)

        assertEquals("Verified UI recovery must schedule exit once", 1, uiExitCalls.get())
        VotData.resetForTesting()
        val freshVot = VotData.instance(ctx)
        assertEquals("fr", freshVot.sourceLanguage)
        assertEquals(225, freshVot.audioBoosterPercent)
        assertTrue(freshVot.isAutoTranslateEnabled)
        assertFalse("Previously absent target_language must stay absent", rawVotPrefs.contains("target_language"))
        assertFalse("Previously absent original_volume_percent must stay absent", rawVotPrefs.contains("original_volume_percent"))
        assertEquals(oauthSentinel, freshVot.oAuthToken)
        assertEquals(proxySentinel, freshVot.voxProxyPassword)
        assertTrue(localPref.readText().contains("orig_e"))
        assertEquals("orig_file_e", keepFile.readText())

        // Subsequent restore succeeds ONLY after verified recovery
        val subsequentZip = File(tempFolder.root, "subsequent_e.zip")
        ZipOutputStream(FileOutputStream(subsequentZip)).use { zos ->
            zos.putNextEntry(ZipEntry("shared_prefs/yt_service_prefs.xml"))
            zos.write("<map><string name=\"k\">subsequent_ok</string></map>".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":1,"preferences":{"source_language":"es"}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        assertTrue(gdrive.applyDownloadedZipForTesting(subsequentZip) { fail("Subsequent restore after verified recovery must succeed") })
        assertEquals(1, gdriveExits.get())
        assertTrue(localPref.readText().contains("subsequent_ok"))
        assertEquals("es", VotData.instance(ctx).sourceLanguage)
    }
}
