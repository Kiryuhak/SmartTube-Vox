package com.liskovsoft.smartyoutubetv2.common.vox

import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.misc.BackupAndRestoreManager
import com.liskovsoft.smartyoutubetv2.common.misc.ZipHelper
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs
import com.liskovsoft.smartyoutubetv2.common.prefs.HiddenPrefs
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData
import com.liskovsoft.smartyoutubetv2.common.vox.language.VoxVideoLanguageCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * B3 (#118): Backup/Restore security & end-to-end ZIP roundtrip regression tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VotB3BackupRoundtripTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var ctx: Context
    private lateinit var sharedPrefsDir: File

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        AppPrefs.unhold()
        VotData.resetForTesting()
        VoxVideoLanguageCache.getInstance(ctx).clear()
        sharedPrefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        sharedPrefsDir.mkdirs()
        clearSensitivePrefs()
    }

    @After
    fun tearDown() {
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

    @Test
    fun `isExcludedSensitivePrefFile excludes vot_data vox_video_language_cache vot_auth_secure and HiddenPrefs`() {
        assertTrue(BackupAndRestoreManager.isExcludedSensitivePrefFile("vot_data.xml"))
        assertTrue(BackupAndRestoreManager.isExcludedSensitivePrefFile("shared_prefs/vot_data.xml"))
        assertTrue(BackupAndRestoreManager.isExcludedSensitivePrefFile("vot_auth_secure.xml"))
        assertTrue(BackupAndRestoreManager.isExcludedSensitivePrefFile("vox_video_language_cache.xml"))
        assertTrue(BackupAndRestoreManager.isExcludedSensitivePrefFile(HiddenPrefs.SHARED_PREFERENCES_NAME + ".xml"))
        assertFalse(BackupAndRestoreManager.isExcludedSensitivePrefFile("yt_service_prefs.xml"))
        assertFalse(BackupAndRestoreManager.isExcludedSensitivePrefFile("com.example_preferences.xml"))
    }

    @Test
    fun `endToEndZipBackupAndRestoreRoundtrip_preservesBoosterValuesAndLeaksZeroSecrets`() {
        val votData = VotData.instance(ctx)
        // Synthetic secrets that must NEVER be exported into backup or ZIP
        votData.setOAuthToken("FAKE_SECRET_OAUTH")
        votData.setVoxProxyEnabled(true)
        votData.setVoxProxyHost("10.0.0.2")
        votData.setVoxProxyPassword("FAKE_PROXY_PW")

        // Portable settings
        votData.setSourceLanguage("fr")
        votData.setTargetLanguage("ru")
        votData.setAutoTranslateEnabled(true)
        votData.setOriginalVolumePercent(15)
        votData.setTranslationVolumePercent(85)
        votData.setAudioBoosterEnabled(true)
        votData.setAudioBoosterPercent(150)
        votData.setDontTranslateLanguagesRaw("ru,uk")

        // Also seed synthetic XML files on disk inside shared_prefs to exercise file filtering
        File(sharedPrefsDir, "vot_data.xml").writeText("<map><string name=\"yandex_oauth_token\">FAKE_SECRET_OAUTH</string><string name=\"vox_proxy_password\">FAKE_PROXY_PW</string></map>")
        File(sharedPrefsDir, "vot_auth_secure.xml").writeText("<map><string name=\"sec_access_token\">FAKE_SECRET_OAUTH</string></map>")
        File(sharedPrefsDir, "vox_video_language_cache.xml").writeText("<map><string name=\"lang_abc\">en;123</string></map>")
        File(sharedPrefsDir, HiddenPrefs.SHARED_PREFERENCES_NAME + ".xml").writeText("<map><string name=\"unique_id\">FAKE_DEVICE_ID</string></map>")
        File(sharedPrefsDir, "${ctx.packageName}_preferences.xml").writeText("<map><boolean name=\"pref_ui_ok\" value=\"true\"/></map>")

        val backupDir = tempFolder.newFolder("backup_out")
        val manager = BackupAndRestoreManager(ctx)
        manager.backupToDir(backupDir)

        val portableJsonFile = File(backupDir, BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE)
        assertTrue("Portable VOT JSON file must be written on backup", portableJsonFile.isFile)
        val backedUpPrefsDir = File(backupDir, "shared_prefs")
        assertFalse(File(backedUpPrefsDir, "vot_data.xml").exists())
        assertFalse(File(backedUpPrefsDir, "vot_auth_secure.xml").exists())
        assertFalse(File(backedUpPrefsDir, "vox_video_language_cache.xml").exists())
        assertFalse(File(backedUpPrefsDir, HiddenPrefs.SHARED_PREFERENCES_NAME + ".xml").exists())
        assertTrue(File(backedUpPrefsDir, "${ctx.packageName}_preferences.xml").isFile)

        // Create real ZIP and inspect every single entry for zero secret leakage
        val zipFile = File(tempFolder.root, "roundtrip_backup.zip")
        assertTrue(ZipHelper.zipFolder(backupDir, zipFile, null))

        ZipFile(zipFile).use { zf ->
            val entries = zf.entries().toList()
            assertTrue(entries.any { it.name.endsWith(BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE) })
            for (entry in entries) {
                val baseName = File(entry.name).name
                assertFalse("Sensitive file $baseName must not be in ZIP", BackupAndRestoreManager.isExcludedSensitivePrefFile(baseName))
                if (!entry.isDirectory) {
                    val text = zf.getInputStream(entry).bufferedReader(Charset.forName("UTF-8")).readText()
                    assertFalse("OAuth secret leaked in ${entry.name}", text.contains("FAKE_SECRET_OAUTH"))
                    assertFalse("Proxy password leaked in ${entry.name}", text.contains("FAKE_PROXY_PW"))
                }
            }
        }

        // Mutate portable prefs before restore to verify roundtrip restores backed-up values
        votData.setSourceLanguage("de")
        votData.setAudioBoosterPercent(100)
        votData.setAutoTranslateEnabled(false)
        votData.setOriginalVolumePercent(50)

        val stagingDir = tempFolder.newFolder("restore_staging")
        assertTrue(ZipHelper.unzipToFolder(zipFile, stagingDir))
        assertTrue(manager.restoreFromDir(stagingDir))

        assertEquals("fr", votData.sourceLanguage)
        assertEquals("ru", votData.targetLanguage)
        assertTrue(votData.isAutoTranslateEnabled)
        assertEquals(15, votData.originalVolumePercent)
        assertEquals(85, votData.translationVolumePercent)
        assertTrue(votData.isAudioBoosterEnabled)
        assertEquals(150, votData.audioBoosterPercent)
        assertEquals("ru,uk", votData.dontTranslateLanguagesRaw)
        // Local secrets remain intact
        assertEquals("FAKE_SECRET_OAUTH", votData.oAuthToken)
        assertEquals("FAKE_PROXY_PW", votData.voxProxyPassword)
    }

    @Test
    fun `boosterLevels100_150_200_300_clampingAndMalformedRejection`() {
        val votData = VotData.instance(ctx)

        for (level in listOf(100, 150, 200, 300)) {
            votData.setAudioBoosterPercent(level)
            val json = votData.exportPortablePreferencesJson()
            votData.setAudioBoosterPercent(100)
            val applied = votData.importPortablePreferencesJson(json)
            assertTrue(applied > 0)
            assertEquals("Booster level $level must roundtrip accurately", level, votData.audioBoosterPercent)
        }

        // Clamping via JSON import
        val clampApplied = votData.importPortablePreferencesJson(
            """{"schemaVersion":1,"preferences":{"audio_booster_percent":999,"original_volume_percent":250,"translation_volume_percent":-10}}"""
        )
        assertEquals(3, clampApplied)
        assertEquals(300, votData.audioBoosterPercent)
        assertEquals(100, votData.originalVolumePercent)
        assertEquals(0, votData.translationVolumePercent)

        votData.importPortablePreferencesJson("""{"schemaVersion":1,"preferences":{"audio_booster_percent":20}}""")
        assertEquals(100, votData.audioBoosterPercent)

        // Exact integer parser rejects fractional doubles, NaN, Infinity, int overflow
        assertNull(VotData.toExactInt(150.5))
        assertNull(VotData.toExactInt(Double.NaN))
        assertNull(VotData.toExactInt(Double.POSITIVE_INFINITY))
        assertNull(VotData.toExactInt(Double.NEGATIVE_INFINITY))
        assertNull(VotData.toExactInt(3000000000L))
        assertEquals(Integer.valueOf(200), VotData.toExactInt(200))

        // Malformed JSON values must be rejected without mutating current booster 100
        votData.setAudioBoosterPercent(200)
        assertEquals(-1, votData.importPortablePreferencesJson("""{"schemaVersion":1,"preferences":{"audio_booster_percent":150.5}}"""))
        assertEquals(-1, votData.importPortablePreferencesJson("""{"schemaVersion":1,"preferences":{"audio_booster_percent":3000000000}}"""))
        assertEquals(-1, votData.importPortablePreferencesJson("""{"schemaVersion":2,"preferences":{"audio_booster_percent":150}}"""))
        assertEquals(200, votData.audioBoosterPercent)

        // Over-long string rejected
        val longLang = "a".repeat(300)
        assertEquals(0, votData.importPortablePreferences(mapOf("source_language" to longLang)))
        assertEquals(0, votData.importPortablePreferences(mapOf("audio_booster_percent" to Double.NaN)))
        assertEquals(0, votData.importPortablePreferences(mapOf("audio_booster_percent" to Double.POSITIVE_INFINITY)))
        assertEquals(200, votData.audioBoosterPercent)
    }

    @Test
    fun `poisonedLegacyZip_blocksSensitiveXmlsAndPreservesLocalOAuthAndProxyCredentials`() {
        val votData = VotData.instance(ctx)
        votData.setOAuthToken("FAKE_SECRET_OAUTH")
        votData.setVoxProxyPassword("FAKE_PROXY_PW")
        votData.setAudioBoosterPercent(100)

        val localVotXml = File(sharedPrefsDir, "vot_data.xml")
        localVotXml.writeText("<map><string name=\"vox_proxy_password\">FAKE_PROXY_PW</string></map>")
        val localSecureXml = File(sharedPrefsDir, "vot_auth_secure.xml")
        localSecureXml.writeText("<map><string name=\"sec_access_token\">FAKE_SECRET_OAUTH</string></map>")
        val localLangCacheXml = File(sharedPrefsDir, "vox_video_language_cache.xml")
        localLangCacheXml.writeText("<map><string name=\"lang_keep\">en;1</string></map>")
        val localHiddenXml = File(sharedPrefsDir, HiddenPrefs.SHARED_PREFERENCES_NAME + ".xml")
        localHiddenXml.writeText("<map><string name=\"unique_id\">LOCAL_ID</string></map>")

        // Build a poisoned legacy ZIP containing raw vot_data.xml, vot_auth_secure.xml, cache, HiddenPrefs, and unknown JSON fields
        val poisonedZip = File(tempFolder.root, "poisoned_legacy.zip")
        ZipOutputStream(FileOutputStream(poisonedZip)).use { zos ->
            fun addEntry(name: String, body: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray(Charset.forName("UTF-8")))
                zos.closeEntry()
            }
            addEntry("shared_prefs/vot_data.xml", "<map><string name=\"yandex_oauth_token\">EVIL_TOKEN</string><string name=\"vox_proxy_password\">EVIL_PW</string></map>")
            addEntry("shared_prefs/vot_auth_secure.xml", "<map><string name=\"sec_access_token\">EVIL_TOKEN</string></map>")
            addEntry("shared_prefs/vox_video_language_cache.xml", "<map><string name=\"lang_evil\">ru;999</string></map>")
            addEntry("shared_prefs/${HiddenPrefs.SHARED_PREFERENCES_NAME}.xml", "<map><string name=\"unique_id\">EVIL_ID</string></map>")
            addEntry("shared_prefs/com.other.pkg_preferences.xml", "<map><boolean name=\"restored_ok\" value=\"true\"/></map>")
            addEntry(
                BackupAndRestoreManager.PORTABLE_VOT_BACKUP_FILE,
                """{"schemaVersion":1,"unknownTopLevel":"evil","preferences":{"audio_booster_percent":200,"unknown_evil_key":"payload","yandex_oauth_token":"EVIL_TOKEN"}}"""
            )
        }

        val stagingDir = tempFolder.newFolder("poison_staging")
        assertTrue(ZipHelper.unzipToFolder(poisonedZip, stagingDir))
        assertTrue(BackupAndRestoreManager(ctx).restoreFromDir(stagingDir))

        // Poisoned XML files must NOT overwrite local sensitive files
        assertEquals("FAKE_SECRET_OAUTH", votData.oAuthToken)
        assertEquals("FAKE_PROXY_PW", votData.voxProxyPassword)
        assertTrue(localVotXml.readText().contains("FAKE_PROXY_PW"))
        assertFalse(localVotXml.readText().contains("EVIL_PW"))
        assertTrue(localSecureXml.readText().contains("FAKE_SECRET_OAUTH"))
        assertFalse(localSecureXml.readText().contains("EVIL_TOKEN"))
        assertTrue(localLangCacheXml.readText().contains("lang_keep"))
        assertFalse(localLangCacheXml.readText().contains("lang_evil"))
        assertTrue(localHiddenXml.readText().contains("LOCAL_ID"))

        // Safe portable pref applied, unknown fields ignored
        assertEquals(200, votData.audioBoosterPercent)
        // Non-sensitive package prefs restored & renamed
        assertTrue(File(sharedPrefsDir, "${ctx.packageName}_preferences.xml").isFile)
    }
}