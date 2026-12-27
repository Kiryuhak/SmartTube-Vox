package com.liskovsoft.smartyoutubetv2.common.vox

import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.misc.BackupAndRestoreManager
import com.liskovsoft.smartyoutubetv2.common.misc.GDriveBackupManager
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs
import com.liskovsoft.smartyoutubetv2.common.prefs.HiddenPrefs
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguageCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * B5: Atomic Validated Backup/Restore Hardening regression suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VotB5AtomicRestoreHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var ctx: Context
    private lateinit var sharedPrefsDir: File

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        AppPrefs.unhold()
        GDriveBackupManager.unhold()
        VotData.resetForTesting()
        VoxVideoLanguageCache.getInstance(ctx).clear()
        sharedPrefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        sharedPrefsDir.mkdirs()
        clearSensitivePrefs()
        ShadowToast.reset()
    }

    @After
    fun tearDown() {
        ShadowToast.reset()
        GDriveBackupManager.unhold()
        clearSensitivePrefs()
        VoxVideoLanguageCache.getInstance(ctx).clear()
        VotData.resetForTesting()
        AppPrefs.unhold()
    }

    private fun clearSensitivePrefs() {
        ctx.getSharedPreferences("vot_data", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("vot_auth_secure", Context.MODE_PRIVATE).edit().clear().commit()
        sharedPrefsDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun seedExistingState(): Pair<File, File> {
        val votData = VotData.instance(ctx)
        votData.setOAuthToken("FAKE_LOCAL_OAUTH")
        votData.setSourceLanguage("fr")
        votData.setAutoTranslateEnabled(false)
        votData.setAudioBoosterPercent(120)

        val localPref = File(sharedPrefsDir, "yt_service_prefs.xml")
        localPref.writeText("<map><string name=\"keep\">original_value</string></map>")

        val localSecure = File(sharedPrefsDir, "vot_auth_secure.xml")
        localSecure.writeText("<map><string name=\"sec_access_token\">FAKE_LOCAL_OAUTH</string></map>")
        return localPref to localSecure
    }

    @Test
    fun `1_invalidSchema99_returnsFalseAndPreservesExistingPrefsAndLocalOAuth`() {
        val (localPref, localSecure) = seedExistingState()

        val parsed = VotData.parseAndValidatePortablePreferencesJson(
            """{"schemaVersion":99,"preferences":{"source_language":"de","audio_booster_percent":250}}"""
        )
        assertFalse(parsed.isValid)

        val backupDir = tempFolder.newFolder("invalid_schema_backup")
        File(backupDir, "shared_prefs").mkdirs()
        File(backupDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">overwritten_value</string></map>")
        File(backupDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":99,"preferences":{"source_language":"de","audio_booster_percent":250}}""")

        val ok = BackupAndRestoreManager(ctx).restoreFromDir(backupDir)

        assertFalse("Invalid schemaVersion=99 must fail restoreFromDir", ok)
        assertTrue(localPref.isFile)
        assertTrue("Existing non-sensitive prefs must remain untouched", localPref.readText().contains("original_value"))
        assertEquals("FAKE_LOCAL_OAUTH", VotData.instance(ctx).oAuthToken)
        assertTrue(localSecure.readText().contains("FAKE_LOCAL_OAUTH"))
        assertEquals("fr", VotData.instance(ctx).sourceLanguage)
        assertEquals(120, VotData.instance(ctx).audioBoosterPercent)
    }

    @Test
    fun `2_malformedAndOversizePortableJson_returnsFalseAndPreservesExistingPrefsAndLocalOAuth`() {
        val (localPref, localSecure) = seedExistingState()

        // 2a: Truncated / malformed JSON
        val malformedDir = tempFolder.newFolder("malformed_json_backup")
        File(malformedDir, "shared_prefs").mkdirs()
        File(malformedDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">evil_value</string></map>")
        File(malformedDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"source_language":""")

        assertFalse("Malformed JSON must fail restoreFromDir", BackupAndRestoreManager(ctx).restoreFromDir(malformedDir))
        assertTrue("Existing prefs must remain untouched after malformed JSON", localPref.readText().contains("original_value"))
        assertEquals("FAKE_LOCAL_OAUTH", VotData.instance(ctx).oAuthToken)
        assertTrue(localSecure.readText().contains("FAKE_LOCAL_OAUTH"))

        // 2b: Oversize (> 64 KiB) JSON
        val oversizeDir = tempFolder.newFolder("oversize_json_backup")
        File(oversizeDir, "shared_prefs").mkdirs()
        File(oversizeDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">evil_value</string></map>")
        val pad = "x".repeat(70_000)
        File(oversizeDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"futureKey":"$pad"}}""")

        assertFalse("Oversize (>64 KiB) portable JSON must fail restoreFromDir", BackupAndRestoreManager(ctx).restoreFromDir(oversizeDir))
        assertTrue("Existing prefs must remain untouched after oversize JSON", localPref.readText().contains("original_value"))
        assertEquals("FAKE_LOCAL_OAUTH", VotData.instance(ctx).oAuthToken)
    }

    @Test
    fun `3_validEmptyAndUnknownKeyOnly_distinguishedFromInvalidSchema`() {
        val votData = VotData.instance(ctx)

        val emptyParsed = VotData.parseAndValidatePortablePreferencesJson("""{"schemaVersion":1,"preferences":{}}""")
        assertTrue(emptyParsed.isValid)
        assertEquals(0, emptyParsed.appliedCount)
        assertEquals(0, votData.applyValidatedPortablePreferences(emptyParsed))

        val unknownParsed = VotData.parseAndValidatePortablePreferencesJson("""{"schemaVersion":1,"preferences":{"futureKey":"abc"}}""")
        assertTrue(unknownParsed.isValid)
        assertEquals(0, unknownParsed.appliedCount)
        assertEquals(0, votData.applyValidatedPortablePreferences(unknownParsed))

        val invalidParsed = VotData.parseAndValidatePortablePreferencesJson("""{"schemaVersion":99,"preferences":{}}""")
        assertFalse(invalidParsed.isValid)
        assertTrue(votData.importPortablePreferencesJson("""{"schemaVersion":99,"preferences":{}}""") < 0)

        val validEmptyDir = tempFolder.newFolder("valid_empty_backup")
        File(validEmptyDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"futureKey":"abc"}}""")
        assertTrue(BackupAndRestoreManager(ctx).restoreFromDir(validEmptyDir))
    }

    @Test
    fun `4_mixedValidAndInvalidTypedKnownKey_atomicRejectWithoutPartialMutation`() {
        val (localPref, _) = seedExistingState()
        val votData = VotData.instance(ctx)

        val parsedBadString = VotData.parseAndValidatePortablePreferencesJson(
            """{"schemaVersion":1,"preferences":{"auto_translate_enabled":true,"audio_booster_percent":"bad"}}"""
        )
        assertFalse("Mixed valid + bad-type JSON must be invalid", parsedBadString.isValid)
        assertTrue(votData.importPortablePreferencesJson(
            """{"schemaVersion":1,"preferences":{"auto_translate_enabled":true,"audio_booster_percent":"bad"}}"""
        ) < 0)
        assertFalse("auto_translate_enabled must NOT be mutated on partial failure", votData.isAutoTranslateEnabled)

        val parsedFractional = VotData.parseAndValidatePortablePreferencesJson(
            """{"schemaVersion":1,"preferences":{"auto_translate_enabled":true,"audio_booster_percent":150.5}}"""
        )
        assertFalse("Mixed valid + fractional int JSON must be invalid", parsedFractional.isValid)
        assertTrue(votData.importPortablePreferencesJson(
            """{"schemaVersion":1,"preferences":{"auto_translate_enabled":true,"audio_booster_percent":150.5}}"""
        ) < 0)
        assertFalse("auto_translate_enabled must NOT be mutated on fractional failure", votData.isAutoTranslateEnabled)

        val mixedDir = tempFolder.newFolder("mixed_invalid_backup")
        File(mixedDir, "shared_prefs").mkdirs()
        File(mixedDir, "shared_prefs/yt_service_prefs.xml")
            .writeText("<map><string name=\"keep\">changed</string></map>")
        File(mixedDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"auto_translate_enabled":true,"audio_booster_percent":"bad"}}""")

        assertFalse("Mixed valid/invalid portable JSON must fail restoreFromDir atomically", BackupAndRestoreManager(ctx).restoreFromDir(mixedDir))
        assertFalse("auto_translate_enabled must remain false", votData.isAutoTranslateEnabled)
        assertTrue("Non-sensitive prefs must remain untouched", localPref.readText().contains("original_value"))
    }

    @Test
    fun `5_forcedCopyFailure_returnsFalseAndRollsBackOriginalPrefs`() {
        val (localPref, _) = seedExistingState()

        val backupDir = tempFolder.newFolder("forced_copy_fail_backup")
        val srcPrefs = File(backupDir, "shared_prefs").apply { mkdirs() }
        File(srcPrefs, "yt_service_prefs.xml").writeText("<map><string name=\"keep\">new_partial</string></map>")
        val lockedSrc = File(srcPrefs, "locked_pref.xml")
        lockedSrc.writeText("<map><string name=\"locked\">data</string></map>")

        RandomAccessFile(lockedSrc, "rw").use { raf ->
            val lock = raf.channel.lock()
            lockedSrc.setReadable(false, false)
            try {
                val ok = BackupAndRestoreManager(ctx).restoreFromDir(backupDir)
                assertFalse("Copy IOException must cause restoreFromDir to return false", ok)
                assertTrue("Original non-sensitive prefs must be rolled back", localPref.isFile && localPref.readText().contains("original_value"))
            } finally {
                lockedSrc.setReadable(true, false)
                lock.release()
            }
        }
    }

    @Test
    fun `6_portableOnlyZip_withoutSharedPrefsDir_importsPortablePrefsViaRestoreFromZipFile`() {
        val votData = VotData.instance(ctx)
        votData.setSourceLanguage("en")
        votData.setAudioBoosterPercent(100)

        val zipFile = File(tempFolder.root, "portable_only.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":1,"preferences":{"source_language":"es","audio_booster_percent":220}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }

        val ok = BackupAndRestoreManager.restoreFromZipFile(ctx, zipFile)

        assertTrue("Portable-only ZIP must restore cleanly via restoreFromZipFile", ok)
        assertEquals("es", votData.sourceLanguage)
        assertEquals(220, votData.audioBoosterPercent)
    }

    @Test
    fun `7_poisonedZipTraversalAndNestedSensitiveFile_rejectedAndPreservesLocalOAuth`() {
        val (_, localSecure) = seedExistingState()

        val traversalZip = File(tempFolder.root, "traversal.zip")
        ZipOutputStream(FileOutputStream(traversalZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../escape.xml"))
            zos.write("<map/>".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        assertFalse("Path traversal ZIP must be rejected", BackupAndRestoreManager.restoreFromZipFile(ctx, traversalZip))
        assertFalse(File(ctx.cacheDir.parentFile, "escape.xml").exists())

        val nestedSensitiveZip = File(tempFolder.root, "nested_sensitive.zip")
        ZipOutputStream(FileOutputStream(nestedSensitiveZip)).use { zos ->
            zos.putNextEntry(ZipEntry("shared_prefs/sub/vot_data.xml"))
            zos.write("<map><string name=\"yandex_oauth_token\">EVIL</string></map>".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("shared_prefs/${HiddenPrefs.SHARED_PREFERENCES_NAME}.xml"))
            zos.write("<map/>".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        BackupAndRestoreManager.restoreFromZipFile(ctx, nestedSensitiveZip)
        assertFalse("Nested sensitive vot_data.xml must NEVER be copied", File(sharedPrefsDir, "sub/vot_data.xml").exists())
        assertTrue(localSecure.readText().contains("FAKE_LOCAL_OAUTH"))
    }

    @Test
    fun `8_callerSeam_backupManagerAndGDriveNeverScheduleExitOrShowDoneOnFailure`() {
        seedExistingState()
        val msgDone = ctx.getString(R.string.msg_done)

        // 8a: BackupAndRestoreManager.restoreDataFromDir
        val exitCount = AtomicInteger(0)
        val manager = BackupAndRestoreManager(ctx)
        manager.setExitSchedulerForTesting { exitCount.incrementAndGet() }

        val invalidDir = tempFolder.newFolder("caller_invalid_backup")
        File(invalidDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":99,"preferences":{}}""")

        assertFalse(manager.restoreDataFromDir(invalidDir))
        assertEquals("Exit scheduler must NOT run on restore failure", 0, exitCount.get())
        assertFalse("msg_done must NOT be shown on restore failure", ShadowToast.showedToast(msgDone))

        val validDir = tempFolder.newFolder("caller_valid_backup")
        File(validDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
            .writeText("""{"schemaVersion":1,"preferences":{"source_language":"de"}}""")
        assertTrue(manager.restoreDataFromDir(validDir))
        assertEquals("Exit scheduler must run once on restore success", 1, exitCount.get())
        assertTrue("msg_done must be shown on restore success", ShadowToast.showedToast(msgDone))

        // 8b: GDriveBackupManager ZIP & Old restore seams
        ShadowToast.reset()
        val gdriveExits = AtomicInteger(0)
        val gdriveErrors = AtomicInteger(0)
        val gdrive = GDriveBackupManager.instance(ctx)
        gdrive.setExitSchedulerForTesting(GDriveBackupManager.ExitScheduler { gdriveExits.incrementAndGet() })

        // Remote filename validator checks
        assertFalse(GDriveBackupManager.isSafeRemoteFileName(""))
        assertFalse(GDriveBackupManager.isSafeRemoteFileName("../evil.xml"))
        assertFalse(GDriveBackupManager.isSafeRemoteFileName("sub/evil.xml"))
        assertFalse(GDriveBackupManager.isSafeRemoteFileName("sub\\evil.xml"))
        assertFalse(GDriveBackupManager.isSafeRemoteFileName("C:evil.xml"))
        assertFalse(GDriveBackupManager.isSafeRemoteFileName("vot_data.xml"))
        assertTrue(GDriveBackupManager.isSafeRemoteFileName("yt_service_prefs.xml"))

        // Bad ZIP via GDriveBackupManager -> no exit, no msg_done, onError invoked
        val badZip = File(tempFolder.root, "gdrive_bad.zip")
        ZipOutputStream(FileOutputStream(badZip)).use { zos ->
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":99,"preferences":{}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        assertFalse(gdrive.applyDownloadedZipForTesting(badZip) { gdriveErrors.incrementAndGet() })
        assertEquals(0, gdriveExits.get())
        assertEquals(1, gdriveErrors.get())
        assertFalse(ShadowToast.showedToast(msgDone))

        // Bad Old staging via GDriveBackupManager -> no exit, no msg_done, onError invoked
        val badOldStaging = tempFolder.newFolder("gdrive_old_bad")
        assertFalse(gdrive.applyOldRestoreStagingForTesting(badOldStaging) { gdriveErrors.incrementAndGet() })
        assertEquals(0, gdriveExits.get())
        assertEquals(2, gdriveErrors.get())
        assertFalse(ShadowToast.showedToast(msgDone))

        // Valid ZIP via GDriveBackupManager -> exit scheduled, msg_done shown
        val goodZip = File(tempFolder.root, "gdrive_good.zip")
        ZipOutputStream(FileOutputStream(goodZip)).use { zos ->
            zos.putNextEntry(ZipEntry(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE))
            zos.write("""{"schemaVersion":1,"preferences":{"audio_booster_percent":250}}""".toByteArray(Charset.forName("UTF-8")))
            zos.closeEntry()
        }
        assertTrue(gdrive.applyDownloadedZipForTesting(goodZip) { gdriveErrors.incrementAndGet() })
        assertEquals(1, gdriveExits.get())
        assertEquals(2, gdriveErrors.get())
        assertTrue(ShadowToast.showedToast(msgDone))
        assertEquals(250, VotData.instance(ctx).audioBoosterPercent)
    }
}
