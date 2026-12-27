package com.liskovsoft.smartyoutubetv2.common.vox

import android.content.Context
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * B9: Crash-consistent transaction journal & disk-backed recovery tests.
 * Note: All crash/restart scenarios are deterministic JVM recovery simulations
 * (no actual Android OS process kill).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VotB9CrashConsistentRecoveryTest {

    private class SimulatedCrashError(message: String) : Error(message)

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
        if (recoveryRoot.isFile) {
            recoveryRoot.delete()
        }
        sharedPrefsDir.listFiles()?.forEach { it.deleteRecursively() }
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
                while (it.hasNext()) {
                    keys.add(it.next())
                }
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

    private fun invokeRecoverPendingTransaction(manager: BackupAndRestoreManager): BackupAndRestoreManager.RestoreOutcome {
        return try {
            val m = BackupAndRestoreManager::class.java.getMethod("recoverPendingTransaction")
            m.invoke(manager) as BackupAndRestoreManager.RestoreOutcome
        } catch (e: NoSuchMethodException) {
            fail("Missing B9 method BackupAndRestoreManager.recoverPendingTransaction(): ${e.message}")
            throw AssertionError(e)
        } catch (e: InvocationTargetException) {
            val target = e.targetException
            if (target is RuntimeException) throw target
            if (target is Error) throw target
            throw RuntimeException(target)
        }
    }

    private fun invokeToPortableJournalJson(snapshot: VotData.PortableSnapshot): JSONObject {
        return try {
            val m = VotData.PortableSnapshot::class.java.getMethod("toPortableJournalJson")
            m.invoke(snapshot) as JSONObject
        } catch (e: NoSuchMethodException) {
            fail("Missing B9 method PortableSnapshot.toPortableJournalJson(): ${e.message}")
            throw AssertionError(e)
        } catch (e: InvocationTargetException) {
            val target = e.targetException
            if (target is RuntimeException) throw target
            if (target is Error) throw target
            throw RuntimeException(target)
        }
    }

    private fun invokeFromPortableJournalJson(obj: JSONObject?): VotData.PortableSnapshot? {
        return try {
            val m = VotData.PortableSnapshot::class.java.getMethod("fromPortableJournalJson", JSONObject::class.java)
            m.invoke(null, obj) as VotData.PortableSnapshot?
        } catch (e: NoSuchMethodException) {
            fail("Missing B9 method PortableSnapshot.fromPortableJournalJson(JSONObject): ${e.message}")
            throw AssertionError(e)
        } catch (e: InvocationTargetException) {
            val target = e.targetException
            if (target is RuntimeException) throw target
            if (target is Error) throw target
            throw RuntimeException(target)
        }
    }

    private fun requireJournalPhaseEnum(): Class<*> {
        return try {
            Class.forName("com.liskovsoft.smartyoutubetv2.common.misc.BackupAndRestoreManager\$JournalPhase")
        } catch (e: ClassNotFoundException) {
            fail("Missing B9 enum BackupAndRestoreManager.JournalPhase: ${e.message}")
            throw AssertionError(e)
        }
    }

    private fun setJournalIoOps(
        manager: BackupAndRestoreManager,
        onWriteJournal: ((targetFile: File, jsonContent: String, defaultWrite: () -> Unit) -> Unit)? = null,
        onFsync: ((fos: FileOutputStream, defaultFsync: () -> Unit) -> Unit)? = null,
        onListChildren: ((root: File, defaultList: () -> Array<File>?) -> Array<File>?)? = null
    ) {
        val iface = try {
            Class.forName("com.liskovsoft.smartyoutubetv2.common.misc.BackupAndRestoreManager\$JournalIoOps")
        } catch (e: ClassNotFoundException) {
            fail("Missing B9 interface BackupAndRestoreManager.JournalIoOps: ${e.message}")
            return
        }
        val setter = try {
            BackupAndRestoreManager::class.java.getMethod("setJournalIoOpsForTesting", iface)
        } catch (e: NoSuchMethodException) {
            fail("Missing B9 method setJournalIoOpsForTesting(JournalIoOps): ${e.message}")
            return
        }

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
                            if (onFsync != null) {
                                onFsync(out, defaultFsync)
                            } else {
                                defaultFsync()
                            }
                        }
                        if (targetFile.exists()) {
                            targetFile.delete()
                        }
                        if (!tmp.renameTo(targetFile)) {
                            throw IOException("Rename failed in test helper")
                        }
                    }
                    if (onWriteJournal != null) {
                        onWriteJournal(targetFile, content, defaultWrite)
                    } else {
                        defaultWrite()
                    }
                    null
                }
                "fsync" -> {
                    val fos = args[0] as FileOutputStream
                    val defaultFsync = { fos.fd.sync() }
                    if (onFsync != null) {
                        onFsync(fos, defaultFsync)
                    } else {
                        defaultFsync()
                    }
                    null
                }
                "listRecoveryChildren" -> {
                    val root = args[0] as File
                    val defaultList = { root.listFiles() }
                    if (onListChildren != null) {
                        onListChildren(root, defaultList)
                    } else {
                        defaultList()
                    }
                }
                else -> null
            }
        }
        setter.invoke(manager, proxy)
    }

    private fun readJournalJsonFromSnapshot(snapDir: File): JSONObject {
        val seqFiles = snapDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("journal_") && it.name.endsWith(".json") && !it.name.contains(".tmp.") }
            ?.sortedBy { it.name }
            ?: emptyList()
        val f = seqFiles.lastOrNull() ?: File(snapDir, "transaction_journal.json")
        assertTrue("Authoritative journal must exist in ${snapDir.name}", f.isFile)
        return JSONObject(f.readText(Charset.forName("UTF-8")))
    }

    private fun writeValidSnapDir(
        snapName: String,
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
            .put("txId", snapName.removePrefix("snap_"))
            .put("phase", phase)
            .put("timestampMs", System.currentTimeMillis())
            .put("hasSharedPrefs", sharedPrefsMap.isNotEmpty())
            .put("hasFiles", filesMap.isNotEmpty())
            .put("hasPortableVot", true)
            .put("sharedPrefsFileHashes", spHashes)
            .put("filesHashes", fHashes)
            .put("priorPortableSnapshot", portableSnapshotJson)
        File(snapDir, "transaction_journal.json").writeText(signJournalJson(journal), Charset.forName("UTF-8"))
        return snapDir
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

    @Test
    fun `1_orphanSnapshotWithoutPendingMarker_andMarkerWriteFailure_stillBlockNextRestore`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"k\">orig</string></map>")
        VotData.instance(ctx).setSourceLanguage("fr")

        // Case A: Orphan snap_* directory with missing pending_recovery.json MUST block next restore (RED against D2!)
        recoveryRoot.mkdirs()
        val orphanSnap = File(recoveryRoot, "snap_orphan_d2_gap").apply { mkdirs() }
        File(orphanSnap, BackupAndRestoreManager.RECOVERY_MANIFEST_FILE).writeText("""{"hasSharedPrefs":true}""")
        assertFalse(File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE).exists())

        val backupDir = createBasicBackup("backup_1a", "evil_overwrite", "evil_file", "de")
        val outcome = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupDir)

        assertFalse("Orphan snap_* without pending_recovery.json must block restore", outcome.isComplete)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, outcome.status)
        assertTrue(
            "Live shared_prefs must remain untouched when orphan snap_* exists",
            localPref.readText().contains("orig")
        )
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)

        // Case B: Simulate failed apply + failed rollback where pending_recovery.json cannot be written (blocked by dir)
        cleanupTestDirs()
        localPref.writeText("<map><string name=\"k\">orig_b</string></map>")
        VotData.instance(ctx).setSourceLanguage("fr")
        File(filesDir, "app_prefs").mkdirs()
        File(filesDir, "app_prefs/state.txt").writeText("orig_file_b")

        val failBackup = createBasicBackup("backup_1b", "new_b", "trigger_fail_b", "de")
        val markerBlocker = File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE)

        val failManager = BackupAndRestoreManager(ctx)
        failManager.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
            override fun copyFile(src: File, dst: File) {
                if (src.name == "state.txt" && !dst.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME) && !src.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                    throw IOException("Injected files apply failure")
                }
                if (dst.absolutePath.contains("shared_prefs") && src.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                    markerBlocker.mkdirs()
                    throw IOException("Injected shared_prefs rollback failure")
                }
                copyRaw(src, dst)
            }

            override fun deleteFile(target: File) {
                if (target.exists() && !target.delete()) {
                    throw IOException("Delete failed")
                }
            }
        })

        val failOutcome = failManager.restoreFromDirWithOutcome(failBackup)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, failOutcome.status)

        if (markerBlocker.isDirectory) {
            markerBlocker.delete()
        }
        assertFalse("pending_recovery.json must be absent", markerBlocker.exists())

        val retryOutcome = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(
            createBasicBackup("backup_1b_retry", "should_block", "should_block", "es")
        )
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, retryOutcome.status)
        assertFalse(retryOutcome.isComplete)
        assertFalse(
            "Retry must remain blocked even when pending_recovery.json write failed",
            localPref.exists() && localPref.readText().contains("should_block")
        )
    }

    @Test
    fun `2_journalWriteOrFsyncFailureBeforeMutation_causesZeroLiveMutations`() {
        requireJournalPhaseEnum()
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"k\">orig</string></map>")
        val keepFile = File(filesDir, "app_prefs/state.txt").apply {
            parentFile?.mkdirs()
            writeText("orig_file")
        }
        val votData = VotData.instance(ctx)
        votData.setSourceLanguage("fr")

        val backupDir = createBasicBackup("backup_2", "mutated", "mutated_file", "de")

        // 2a: Fail writeJournalAtomically on PREPARED
        val mgrWriteFail = BackupAndRestoreManager(ctx)
        setJournalIoOps(mgrWriteFail, onWriteJournal = { _, _, _ ->
            throw IOException("Injected journal write failure")
        })
        val o1 = mgrWriteFail.restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, o1.status)
        assertTrue(localPref.readText().contains("orig"))
        assertEquals("orig_file", keepFile.readText())
        assertEquals("fr", votData.sourceLanguage)

        // 2b: Fail fsync on PREPARED
        val mgrFsyncFail = BackupAndRestoreManager(ctx)
        setJournalIoOps(mgrFsyncFail, onFsync = { _, _ ->
            throw IOException("Injected fsync failure")
        })
        val o2 = mgrFsyncFail.restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, o2.status)
        assertTrue(localPref.readText().contains("orig"))
        assertEquals("orig_file", keepFile.readText())
        assertEquals("fr", votData.sourceLanguage)

        // 2c: Fail writeJournalAtomically on APPLYING (2nd write)
        val writeCount = AtomicInteger(0)
        val mgrApplyPhaseFail = BackupAndRestoreManager(ctx)
        setJournalIoOps(mgrApplyPhaseFail, onWriteJournal = { _, _, defaultWrite ->
            if (writeCount.incrementAndGet() == 2) {
                throw IOException("Injected APPLYING journal write failure")
            }
            defaultWrite()
        })
        val o3 = mgrApplyPhaseFail.restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, o3.status)
        assertTrue(localPref.readText().contains("orig"))
        assertEquals("orig_file", keepFile.readText())
        assertEquals("fr", votData.sourceLanguage)
    }

    @Test
    fun `3_simulatedJvmCrashAfterEachDomainAndAfterCommitted_distinguishesTerminalFromApplying`() {
        requireJournalPhaseEnum()

        // 3a: Simulated JVM crash after shared_prefs domain, before files completes
        run {
            cleanupTestDirs()
            VotData.resetForTesting()
            val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
                writeText("<map><string name=\"k\">orig_3a</string></map>")
            }
            val keepFile = File(filesDir, "app_prefs/state.txt").apply {
                parentFile?.mkdirs()
                writeText("orig_file_3a")
            }
            VotData.instance(ctx).setSourceLanguage("fr")
            val backupDir = createBasicBackup("backup_3a", "new_3a", "new_file_3a", "de")

            val mgr = BackupAndRestoreManager(ctx)
            mgr.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
                override fun copyFile(src: File, dst: File) {
                    if (src.name == "state.txt" && !dst.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME) && !src.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                        throw SimulatedCrashError("JVM crash simulation after shared_prefs")
                    }
                    copyRaw(src, dst)
                }

                override fun deleteFile(target: File) {
                    if (target.exists() && !target.delete()) throw IOException("Delete failed")
                }
            })

            try {
                mgr.restoreFromDirWithOutcome(backupDir)
                fail("Expected SimulatedCrashError")
            } catch (_: SimulatedCrashError) {
            }

            assertTrue(localPref.readText().contains("new_3a"))

            VotData.resetForTesting()
            val freshMgr = BackupAndRestoreManager(ctx)
            val blocked = freshMgr.restoreFromDirWithOutcome(backupDir)
            assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, blocked.status)

            val rec = invokeRecoverPendingTransaction(freshMgr)
            assertTrue(rec.isComplete)
            assertTrue(rec.isRollbackSucceeded)
            assertTrue(rec.isCleanupSucceeded)
            assertTrue(localPref.readText().contains("orig_3a"))
            assertEquals("orig_file_3a", keepFile.readText())
            assertEquals("fr", VotData.instance(ctx).sourceLanguage)
        }

        // 3b: Simulated JVM crash after files domain, before portable completes
        run {
            cleanupTestDirs()
            VotData.resetForTesting()
            val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
                writeText("<map><string name=\"k\">orig_3b</string></map>")
            }
            val keepFile = File(filesDir, "app_prefs/state.txt").apply {
                parentFile?.mkdirs()
                writeText("orig_file_3b")
            }
            val vot = VotData.instance(ctx)
            vot.setSourceLanguage("fr")
            vot.setBatchCommitterForTesting(VotData.BatchCommitter {
                throw SimulatedCrashError("JVM crash simulation after files before portable commit")
            })
            val backupDir = createBasicBackup("backup_3b", "new_3b", "new_file_3b", "de")

            try {
                BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupDir)
                fail("Expected SimulatedCrashError")
            } catch (_: SimulatedCrashError) {
            }

            assertTrue(localPref.readText().contains("new_3b"))
            assertEquals("new_file_3b", keepFile.readText())

            VotData.resetForTesting()
            val rec = invokeRecoverPendingTransaction(BackupAndRestoreManager(ctx))
            assertTrue(rec.isComplete)
            assertTrue(localPref.readText().contains("orig_3b"))
            assertEquals("orig_file_3b", keepFile.readText())
            assertEquals("fr", VotData.instance(ctx).sourceLanguage)
        }

        // 3c: Simulated JVM crash after portable committed, BEFORE COMMITTED journal write
        run {
            cleanupTestDirs()
            VotData.resetForTesting()
            val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
                writeText("<map><string name=\"k\">orig_3c</string></map>")
            }
            val keepFile = File(filesDir, "app_prefs/state.txt").apply {
                parentFile?.mkdirs()
                writeText("orig_file_3c")
            }
            VotData.instance(ctx).setSourceLanguage("fr")
            val backupDir = createBasicBackup("backup_3c", "new_3c", "new_file_3c", "de")

            val mgr = BackupAndRestoreManager(ctx)
            setJournalIoOps(mgr, onWriteJournal = { _, content, defaultWrite ->
                if (content.contains("\"COMMITTED\"")) {
                    throw SimulatedCrashError("JVM crash simulation before COMMITTED journal write")
                }
                defaultWrite()
            })

            try {
                mgr.restoreFromDirWithOutcome(backupDir)
                fail("Expected SimulatedCrashError")
            } catch (_: SimulatedCrashError) {
            }

            assertEquals("de", VotData.instance(ctx).sourceLanguage)

            VotData.resetForTesting()
            val rec = invokeRecoverPendingTransaction(BackupAndRestoreManager(ctx))
            assertTrue(rec.isComplete)
            assertTrue(localPref.readText().contains("orig_3c"))
            assertEquals("orig_file_3c", keepFile.readText())
            assertEquals("fr", VotData.instance(ctx).sourceLanguage)
        }

        // 3d: Simulated JVM crash AFTER COMMITTED journal write, BEFORE cleanup -> terminal snapshot, does NOT roll back
        run {
            cleanupTestDirs()
            VotData.resetForTesting()
            val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
                writeText("<map><string name=\"k\">orig_3d</string></map>")
            }
            val keepFile = File(filesDir, "app_prefs/state.txt").apply {
                parentFile?.mkdirs()
                writeText("orig_file_3d")
            }
            VotData.instance(ctx).setSourceLanguage("fr")
            val backupDir = createBasicBackup("backup_3d", "committed_3d", "committed_file_3d", "de")

            val mgr = BackupAndRestoreManager(ctx)
            mgr.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
                override fun copyFile(src: File, dst: File) = copyRaw(src, dst)
                override fun deleteFile(target: File) {
                    if (target.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                        throw SimulatedCrashError("JVM crash simulation after COMMITTED before cleanup")
                    }
                    if (target.exists() && !target.delete()) throw IOException("Delete failed")
                }
            })

            try {
                mgr.restoreFromDirWithOutcome(backupDir)
                fail("Expected SimulatedCrashError")
            } catch (_: SimulatedCrashError) {
            }

            VotData.resetForTesting()
            val freshMgr = BackupAndRestoreManager(ctx)
            val secondBackup = createBasicBackup("backup_3d_next", "final_3d", "final_file_3d", "es")
            val nextOutcome = freshMgr.restoreFromDirWithOutcome(secondBackup)
            assertTrue("Verified terminal COMMITTED snapshot must not block subsequent restore", nextOutcome.isComplete)
            assertTrue(localPref.readText().contains("final_3d"))
            assertEquals("final_file_3d", keepFile.readText())
            assertEquals("es", VotData.instance(ctx).sourceLanguage)
        }
    }

    @Test
    fun `4_freshRestartRecoverPendingTransaction_restoresTypedPortableAndAbsentKeysAndPreservesOAuth`() {
        val rawPrefs = ctx.getSharedPreferences("vot_data", Context.MODE_PRIVATE)
        val vot = VotData.instance(ctx)
        vot.setOAuthToken("FAKE_OAUTH_SYNTHETIC_B9")
        vot.setVoxProxyPassword("FAKE_PROXY_PW_SYNTHETIC_B9")
        vot.setSourceLanguage("fr")
        vot.setAudioBoosterPercent(175)
        vot.setAutoTranslateEnabled(true)

        assertFalse(rawPrefs.contains("target_language"))
        assertFalse(rawPrefs.contains("smart_ducking_enabled"))
        assertFalse(rawPrefs.contains("original_volume_percent"))

        val captured = vot.capturePortableSnapshot()
        val journalObj = invokeToPortableJournalJson(captured)
        assertFalse(journalObj.toString().contains("FAKE_OAUTH_SYNTHETIC_B9"))
        assertFalse(journalObj.toString().contains("FAKE_PROXY_PW_SYNTHETIC_B9"))
        assertEquals(false, journalObj.getJSONObject("target_language").getBoolean("present"))
        assertEquals(true, journalObj.getJSONObject("audio_booster_percent").getBoolean("present"))
        assertEquals("INT", journalObj.getJSONObject("audio_booster_percent").getString("type"))
        assertEquals(175, journalObj.getJSONObject("audio_booster_percent").getInt("value"))
        assertNotNull(invokeFromPortableJournalJson(journalObj))

        assertNull(invokeFromPortableJournalJson(JSONObject().put("yandex_oauth_token", JSONObject().put("present", true).put("type", "STRING").put("value", "x"))))
        assertNull(invokeFromPortableJournalJson(JSONObject().put("audio_booster_percent", JSONObject().put("present", true).put("type", "STRING").put("value", "bad"))))

        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_4</string></map>")
        }
        val keepFile = File(filesDir, "app_prefs/state.txt").apply {
            parentFile?.mkdirs()
            writeText("orig_file_4")
        }

        val backupDir = tempFolder.newFolder("backup_4")
        File(backupDir, "shared_prefs").mkdirs()
        File(backupDir, "shared_prefs/yt_service_prefs.xml").writeText("<map><string name=\"k\">new_4</string></map>")
        File(backupDir, "files/app_prefs").mkdirs()
        File(backupDir, "files/app_prefs/state.txt").writeText("new_file_4")
        File(backupDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE).writeText(
            """{"schemaVersion":1,"preferences":{"source_language":"de","audio_booster_percent":280,"auto_translate_enabled":false,"target_language":"es","smart_ducking_enabled":true,"original_volume_percent":77}}"""
        )

        val mgr = BackupAndRestoreManager(ctx)
        setJournalIoOps(mgr, onWriteJournal = { _, content, defaultWrite ->
            if (content.contains("\"COMMITTED\"")) {
                throw SimulatedCrashError("JVM crash simulation after all 3 domains applied")
            }
            defaultWrite()
        })

        try {
            mgr.restoreFromDirWithOutcome(backupDir)
            fail("Expected SimulatedCrashError")
        } catch (_: SimulatedCrashError) {
        }

        assertEquals("de", vot.sourceLanguage)
        assertEquals(280, vot.audioBoosterPercent)
        assertTrue(rawPrefs.contains("target_language"))
        assertTrue(rawPrefs.contains("original_volume_percent"))

        VotData.resetForTesting()
        val freshMgr = BackupAndRestoreManager(ctx)
        val recOutcome = invokeRecoverPendingTransaction(freshMgr)

        assertTrue(recOutcome.isComplete)
        assertTrue(recOutcome.isRollbackAttempted)
        assertTrue(recOutcome.isRollbackSucceeded)
        assertTrue(recOutcome.isCleanupSucceeded)

        val freshVot = VotData.instance(ctx)
        assertEquals("fr", freshVot.sourceLanguage)
        assertEquals(175, freshVot.audioBoosterPercent)
        assertTrue(freshVot.isAutoTranslateEnabled)
        assertFalse("Previously absent target_language must be ABSENT, not default", rawPrefs.contains("target_language"))
        assertFalse("Previously absent smart_ducking_enabled must be ABSENT, not default", rawPrefs.contains("smart_ducking_enabled"))
        assertFalse("Previously absent original_volume_percent must be ABSENT, not default", rawPrefs.contains("original_volume_percent"))
        assertEquals("FAKE_OAUTH_SYNTHETIC_B9", freshVot.oAuthToken)
        assertEquals("FAKE_PROXY_PW_SYNTHETIC_B9", freshVot.voxProxyPassword)
        assertTrue(localPref.readText().contains("orig_4"))
        assertEquals("orig_file_4", keepFile.readText())
    }

    @Test
    fun `5_corruptBadSchemaOrChecksumMismatchJournal_failsClosedRecoveryRequired`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">untouched</string></map>")
        }
        VotData.instance(ctx).setSourceLanguage("fr")

        // 5a: Corrupt JSON syntax
        recoveryRoot.mkdirs()
        val snap5a = File(recoveryRoot, "snap_corrupt_json").apply { mkdirs() }
        File(snap5a, "transaction_journal.json").writeText("{not valid json")
        val o5a = invokeRecoverPendingTransaction(BackupAndRestoreManager(ctx))
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, o5a.status)
        assertTrue(localPref.readText().contains("untouched"))
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)

        // 5b: Bad schemaVersion
        cleanupTestDirs()
        VotData.instance(ctx).setSourceLanguage("fr")
        localPref.writeText("<map><string name=\"k\">untouched</string></map>")
        val snap5b = File(recoveryRoot, "snap_bad_schema").apply { mkdirs() }
        val badSchemaObj = JSONObject()
            .put("schemaVersion", 99)
            .put("txId", "bad_schema")
            .put("phase", "APPLYING")
            .put("hasSharedPrefs", false)
            .put("hasFiles", false)
            .put("hasPortableVot", true)
            .put("sharedPrefsFileHashes", JSONObject())
            .put("filesHashes", JSONObject())
            .put("priorPortableSnapshot", JSONObject().put("source_language", JSONObject().put("present", true).put("type", "STRING").put("value", "de")))
        File(snap5b, "transaction_journal.json").writeText(signJournalJson(badSchemaObj))
        val o5b = invokeRecoverPendingTransaction(BackupAndRestoreManager(ctx))
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, o5b.status)
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)

        // 5c: Mismatched contentSha256
        cleanupTestDirs()
        VotData.instance(ctx).setSourceLanguage("fr")
        localPref.writeText("<map><string name=\"k\">untouched</string></map>")
        val snap5c = writeValidSnapDir(
            "snap_bad_sha",
            "APPLYING",
            sharedPrefsMap = mapOf("yt_service_prefs.xml" to "<map><string name=\"k\">corrupt_apply</string></map>")
        )
        val journalFile = File(snap5c, "transaction_journal.json")
        val tampered = journalFile.readText().replace("\"fr\"", "\"es\"")
        journalFile.writeText(tampered)
        val o5c = invokeRecoverPendingTransaction(BackupAndRestoreManager(ctx))
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, o5c.status)
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)
        assertTrue(localPref.readText().contains("untouched"))

        // 5d: Valid journal contentSha256, but snapshotted file altered on disk
        cleanupTestDirs()
        localPref.writeText("<map><string name=\"k\">untouched</string></map>")
        val snap5d = writeValidSnapDir(
            "snap_file_tamper",
            "APPLYING",
            sharedPrefsMap = mapOf("yt_service_prefs.xml" to "<map><string name=\"k\">expected_snap</string></map>")
        )
        File(snap5d, "shared_prefs/yt_service_prefs.xml").writeText("<map><string name=\"k\">tampered_snap</string></map>")
        val o5d = invokeRecoverPendingTransaction(BackupAndRestoreManager(ctx))
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, o5d.status)
        assertTrue(localPref.readText().contains("untouched"))
    }

    @Test
    fun `6_unreadableRecoveryRoot_fileOrNullListFiles_failsClosedNoMutation`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_6</string></map>")
        }
        VotData.instance(ctx).setSourceLanguage("fr")
        val backupDir = createBasicBackup("backup_6", "new_6", "new_file_6", "de")

        // 6a: recoveryRoot is a regular file
        recoveryRoot.writeText("i_am_a_regular_file")
        val o6a = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, o6a.status)
        assertTrue(localPref.readText().contains("orig_6"))
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)

        val zipFile = File(tempFolder.root, "backup_6.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":1,"preferences":{"source_language":"de"}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        val o6aZip = BackupAndRestoreManager.restoreFromZipFileWithOutcome(ctx, zipFile)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, o6aZip.status)
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)

        // 6b: listFiles() returns null via JournalIoOps
        recoveryRoot.delete()
        recoveryRoot.mkdirs()
        val mgrNullList = BackupAndRestoreManager(ctx)
        setJournalIoOps(mgrNullList, onListChildren = { _, _ -> null })
        val o6b = mgrNullList.restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, o6b.status)
        assertTrue(localPref.readText().contains("orig_6"))
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)
    }

    @Test
    fun `7_multiplePendingUnresolvedSnapshots_failClosedNoMutation`() {
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_7</string></map>")
        }
        VotData.instance(ctx).setSourceLanguage("fr")

        writeValidSnapDir("snap_multi_1", "APPLYING", sharedPrefsMap = mapOf("yt_service_prefs.xml" to "a"))
        writeValidSnapDir("snap_multi_2", "PREPARED", sharedPrefsMap = mapOf("yt_service_prefs.xml" to "b"))

        val backupDir = createBasicBackup("backup_7", "new_7", "new_file_7", "de")
        val outcome = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupDir)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, outcome.status)
        assertTrue(localPref.readText().contains("orig_7"))
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)

        val recOutcome = invokeRecoverPendingTransaction(BackupAndRestoreManager(ctx))
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.RECOVERY_REQUIRED, recOutcome.status)
        assertTrue(localPref.readText().contains("orig_7"))
    }

    @Test
    fun `8_cleanupFailureOnCommittedVsRolledBack_reportedSeparatelyAndHandledCleanly`() {
        requireJournalPhaseEnum()
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_8</string></map>")
        }
        File(filesDir, "app_prefs").mkdirs()
        File(filesDir, "app_prefs/state.txt").writeText("orig_file_8")
        VotData.instance(ctx).setSourceLanguage("fr")

        // 8a: Cleanup failure on COMMITTED
        val backup8a = createBasicBackup("backup_8a", "committed_8a", "committed_file_8a", "de")
        val mgr8a = BackupAndRestoreManager(ctx)
        mgr8a.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
            override fun copyFile(src: File, dst: File) = copyRaw(src, dst)
            override fun deleteFile(target: File) {
                if (target.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                    throw IOException("Injected cleanup failure on COMMITTED")
                }
                if (target.exists() && !target.delete()) throw IOException("Delete failed")
            }
        })
        val o8a = mgr8a.restoreFromDirWithOutcome(backup8a)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.COMPLETE, o8a.status)
        assertFalse(o8a.isCleanupSucceeded)
        assertNotNull(o8a.recoverySnapshotPath)
        val committedSnap = File(o8a.recoverySnapshotPath!!)
        assertEquals("COMMITTED", readJournalJsonFromSnapshot(committedSnap).getString("phase"))

        // Clean manager must handle terminal COMMITTED snapshot cleanly without blocking next restore
        val backup8aNext = createBasicBackup("backup_8a_next", "after_committed_8a", "after_file_8a", "es")
        val o8aNext = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backup8aNext)
        assertTrue(o8aNext.isComplete)
        assertTrue(o8aNext.isCleanupSucceeded)
        assertFalse("Verified terminal COMMITTED snapshot should be cleaned up", committedSnap.exists())

        // 8b: Cleanup failure on ROLLED_BACK
        val failNext = AtomicInteger(1)
        val vot = VotData.instance(ctx)
        vot.setBatchCommitterForTesting(VotData.BatchCommitter { editor ->
            if (failNext.getAndDecrement() > 0) false else editor.commit()
        })
        val backup8b = createBasicBackup("backup_8b", "should_rb_8b", "should_rb_file_8b", "ru")
        val mgr8b = BackupAndRestoreManager(ctx)
        mgr8b.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
            override fun copyFile(src: File, dst: File) = copyRaw(src, dst)
            override fun deleteFile(target: File) {
                if (target.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                    throw IOException("Injected cleanup failure on ROLLED_BACK")
                }
                if (target.exists() && !target.delete()) throw IOException("Delete failed")
            }
        })
        val o8b = mgr8b.restoreFromDirWithOutcome(backup8b)
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, o8b.status)
        assertTrue(o8b.isRollbackAttempted)
        assertTrue(o8b.isRollbackSucceeded)
        assertFalse(o8b.isCleanupSucceeded)
        assertNotNull(o8b.recoverySnapshotPath)
        val rolledBackSnap = File(o8b.recoverySnapshotPath!!)
        assertEquals("ROLLED_BACK", readJournalJsonFromSnapshot(rolledBackSnap).getString("phase"))
        assertTrue(localPref.readText().contains("after_committed_8a"))
        assertEquals("es", vot.sourceLanguage)

        // Next valid restore cleans up terminal ROLLED_BACK snapshot and succeeds
        vot.setBatchCommitterForTesting(null)
        val backup8bNext = createBasicBackup("backup_8b_next", "final_8b", "final_file_8b", "fr")
        val o8bNext = BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backup8bNext)
        assertTrue(o8bNext.isComplete)
        assertFalse("Verified terminal ROLLED_BACK snapshot should be cleaned up", rolledBackSnap.exists())
    }

    @Test
    fun `9_concurrentLock_gdriveGate_andSecretSentinelsAbsentFromJournalAndExport`() {
        val vot = VotData.instance(ctx)
        val oauthSentinel = "SYNTHETIC_OAUTH_SENTINEL_B9_DO_NOT_LEAK"
        val proxyPwSentinel = "SYNTHETIC_PROXY_PW_SENTINEL_B9_DO_NOT_LEAK"
        vot.setOAuthToken(oauthSentinel)
        vot.setVoxProxyPassword(proxyPwSentinel)
        vot.setSourceLanguage("fr")

        // Export must never contain secret sentinels
        val exported = vot.exportPortablePreferencesJson()
        assertFalse(exported.contains(oauthSentinel))
        assertFalse(exported.contains(proxyPwSentinel))
        assertFalse(exported.contains("yandex_oauth_token"))
        assertFalse(exported.contains("vox_proxy_password"))

        // Retain snapshot via cleanup failure on COMMITTED -> inspect every file in snapshot for secret absence
        val backup9 = createBasicBackup("backup_9_secret", "v9", "f9", "de")
        val mgrSecret = BackupAndRestoreManager(ctx)
        mgrSecret.setRestoreIoOpsForTesting(object : BackupAndRestoreManager.RestoreIoOps {
            override fun copyFile(src: File, dst: File) = copyRaw(src, dst)
            override fun deleteFile(target: File) {
                if (target.absolutePath.contains(BackupAndRestoreManager.RECOVERY_ROOT_DIR_NAME)) {
                    throw IOException("Retain snapshot for secret audit")
                }
                if (target.exists() && !target.delete()) throw IOException("Delete failed")
            }
        })
        val secretOutcome = mgrSecret.restoreFromDirWithOutcome(backup9)
        assertTrue(secretOutcome.isComplete)
        val retainedDir = File(secretOutcome.recoverySnapshotPath!!)
        val allSnapFiles = retainedDir.walkTopDown().filter { it.isFile }.toList()
        assertTrue(allSnapFiles.isNotEmpty())
        for (f in allSnapFiles) {
            val txt = f.readText(Charset.forName("UTF-8"))
            assertFalse("Secret OAuth sentinel leaked in ${f.name}", txt.contains(oauthSentinel))
            assertFalse("Secret proxy password sentinel leaked in ${f.name}", txt.contains(proxyPwSentinel))
        }
        retainedDir.deleteRecursively()

        // GDrive + ZIP + local restore must all honor orphan snap_* gate (no pending_recovery.json)
        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml").apply {
            writeText("<map><string name=\"k\">orig_9</string></map>")
        }
        writeValidSnapDir("snap_gate_9", "APPLYING", sharedPrefsMap = mapOf("yt_service_prefs.xml" to "orig_9"))
        assertFalse(File(recoveryRoot, BackupAndRestoreManager.PENDING_RECOVERY_FILE).exists())

        val staging = tempFolder.newFolder("gdrive_staging_9")
        File(staging, "shared_prefs").mkdirs()
        File(staging, "shared_prefs/yt_service_prefs.xml").writeText("<map><string name=\"k\">evil_gd</string></map>")
        val exits = AtomicInteger(0)
        val errs = AtomicInteger(0)
        val gdrive = GDriveBackupManager.instance(ctx)
        gdrive.setExitSchedulerForTesting(GDriveBackupManager.ExitScheduler { exits.incrementAndGet() })
        assertFalse(gdrive.applyOldRestoreStagingForTesting(staging) { errs.incrementAndGet() })
        assertEquals(0, exits.get())
        assertEquals(1, errs.get())
        assertEquals(BackupAndRestoreManager.RestoreOutcome.Status.NO_MUTATION, gdrive.lastRestoreOutcome.status)
        assertTrue(localPref.readText().contains("orig_9"))

        val zip9 = File(tempFolder.root, "gdrive_9.zip")
        ZipOutputStream(FileOutputStream(zip9)).use { zos ->
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":1,"preferences":{"source_language":"es"}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        assertFalse(gdrive.applyDownloadedZipForTesting(zip9) { errs.incrementAndGet() })
        assertEquals(2, errs.get())
        assertEquals("de", vot.sourceLanguage)

        // Clear gate and verify concurrent local + GDrive ZIP restore are serialized under RESTORE_LOCK
        recoveryRoot.listFiles()?.forEach { it.deleteRecursively() }
        val backupA = createBasicBackup("concurrent_b9_a", "A", "FA", "fr")
        val zipB = File(tempFolder.root, "concurrent_b9_b.zip")
        ZipOutputStream(FileOutputStream(zipB)).use { zos ->
            zos.putNextEntry(ZipEntry("shared_prefs/yt_service_prefs.xml"))
            zos.write("<map><string name=\"k\">B</string></map>".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":1,"preferences":{"source_language":"es"}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }

        val pool = Executors.newFixedThreadPool(2)
        val latch = CountDownLatch(1)
        try {
            val f1 = pool.submit<Boolean> {
                latch.await()
                BackupAndRestoreManager(ctx).restoreFromDirWithOutcome(backupA).isComplete
            }
            val f2 = pool.submit<Boolean> {
                latch.await()
                gdrive.applyDownloadedZipForTesting(zipB) { }
            }
            latch.countDown()
            assertTrue(f1.get(15, TimeUnit.SECONDS))
            assertTrue(f2.get(15, TimeUnit.SECONDS))
            val prefText = localPref.readText()
            val matchesA = prefText.contains(">A<") && vot.sourceLanguage == "fr"
            val matchesB = prefText.contains(">B<") && vot.sourceLanguage == "es"
            assertTrue("Concurrent restores must serialize without cross-domain tearing", matchesA || matchesB)
        } finally {
            pool.shutdownNow()
        }
    }
}
