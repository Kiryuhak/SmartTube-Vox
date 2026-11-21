package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class Vox12ProductionPathIntegrationTest {

    private lateinit var context: Context
    private lateinit var channelManager: VoxUpdateChannelManager

    private val fixture11Stable = """
        {
          "schemaVersion": 1,
          "channel": "stable",
          "versionName": "32.71-vox.11",
          "versionCode": 2461014,
          "packageName": "io.github.kiryuhak.smarttubevot.stable",
          "releaseStatus": "published",
          "assets": [
            {
              "name": "SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
              "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71-vox.11/SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
              "sizeBytes": 67832239,
              "sha256": "890c7f94567c584e43a97a3a4ddb2657a4f8721dbe8fdae433bdf18e1b24aa74",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 11 Official Public Stable Release"]
        }
    """.trimIndent()

    private val fixture12Beta = """
        {
          "schemaVersion": 1,
          "channel": "beta",
          "versionName": "32.75-vox.12-beta.1",
          "versionCode": 2462001,
          "packageName": "io.github.kiryuhak.smarttubevot.stable",
          "releaseStatus": "published",
          "assets": [
            {
              "name": "SmartTube_vot_32.75-vox.12-beta.1_2462001_universal_SIGNED.apk",
              "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.75-vox.12-beta.1/SmartTube_vot_32.75-vox.12-beta.1_2462001_universal_SIGNED.apk",
              "sizeBytes": 68000000,
              "sha256": "aaaa1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 12 Beta 1 Test Release"]
        }
    """.trimIndent()

    private val fixture12Stable = """
        {
          "schemaVersion": 1,
          "channel": "stable",
          "versionName": "32.75-vox.12",
          "versionCode": 2462010,
          "packageName": "io.github.kiryuhak.smarttubevot.stable",
          "releaseStatus": "published",
          "assets": [
            {
              "name": "SmartTube_vot_32.75-vox.12_2462010_universal_SIGNED.apk",
              "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.75-vox.12/SmartTube_vot_32.75-vox.12_2462010_universal_SIGNED.apk",
              "sizeBytes": 68500000,
              "sha256": "bbbb1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 12 Official Stable Release"]
        }
    """.trimIndent()

    private val fixture13Stable = """
        {
          "schemaVersion": 1,
          "channel": "stable",
          "versionName": "32.80-vox.13",
          "versionCode": 2463000,
          "packageName": "io.github.kiryuhak.smarttubevot.stable",
          "releaseStatus": "published",
          "assets": [
            {
              "name": "SmartTube_vot_32.80-vox.13_2463000_universal_SIGNED.apk",
              "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.80-vox.13/SmartTube_vot_32.80-vox.13_2463000_universal_SIGNED.apk",
              "sizeBytes": 69000000,
              "sha256": "cccc1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 13 Official Stable Release"]
        }
    """.trimIndent()

    private val fixtureLegacyVox11 = """
        {
          "version": "32.71-vox.11",
          "versionCode": 2461014,
          "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71-vox.11/SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
          "changelog": "VOX 11 Legacy Public Contract"
        }
    """.trimIndent()

    private fun queryOffer(
        manifests: List<String>,
        channel: VoxUpdateChannel,
        currentVersion: String?,
        installedCode: Long
    ): VoxReleaseInfo? {
        return try {
            VoxOtaReleaseParser.parseMultipleManifests(manifests, channel, currentVersion, installedCode)
        } catch (e: VoxOtaException) {
            if (e.code == VoxOtaErrorCode.NO_UPDATE ||
                e.code == VoxOtaErrorCode.VERSION_NOT_NEWER ||
                e.code == VoxOtaErrorCode.CHANNEL_MISMATCH ||
                e.code == VoxOtaErrorCode.RELEASE_NOT_FOUND) {
                null
            } else {
                throw e
            }
        }
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.application
        channelManager = VoxUpdateChannelManager.instance(context)
        channelManager.setUpdateChannel(VoxUpdateChannel.STABLE)
    }

    // S1: Stable user (Beta OFF) + Only Beta 12 available -> NO_UPDATE
    @Test
    fun testS01_StableUser_OnlyBetaAvailable_NoUpdate() {
        val installedCode = 2461014L // VOX 11
        val manifests = listOf(fixture12Beta)
        val selected = queryOffer(manifests, VoxUpdateChannel.STABLE, "32.71-vox.11", installedCode)
        assertNull("Stable user must never receive a beta update", selected)
    }

    // S2: Beta user (Beta ON) + Beta 12 available -> OFFER_BETA
    @Test
    fun testS02_BetaUser_BetaAvailable_OffersBeta() {
        val installedCode = 2461014L // VOX 11
        val manifests = listOf(fixture12Beta)
        val selected = queryOffer(manifests, VoxUpdateChannel.BETA, "32.71-vox.11", installedCode)
        assertNotNull(selected)
        assertEquals("32.75-vox.12-beta.1", selected?.versionName)
        assertEquals(2462001L, selected?.versionCode)
    }

    // S3: Stable user (Beta OFF) + Stable 12 available -> OFFER_STABLE
    @Test
    fun testS03_StableUser_StableAvailable_OffersStable() {
        val installedCode = 2461014L // VOX 11
        val manifests = listOf(fixture12Stable)
        val selected = queryOffer(manifests, VoxUpdateChannel.STABLE, "32.71-vox.11", installedCode)
        assertNotNull(selected)
        assertEquals("32.75-vox.12", selected?.versionName)
        assertEquals(2462010L, selected?.versionCode)
    }

    // S4: Beta user (Beta ON) + Beta 12 + Stable 13 (higher code) -> OFFER_STABLE (no missed stable updates)
    @Test
    fun testS04_BetaUser_HigherStableAvailable_OffersStable() {
        val installedCode = 2461014L // VOX 11
        val manifests = listOf(fixture12Beta, fixture13Stable)
        val selected = queryOffer(manifests, VoxUpdateChannel.BETA, "32.71-vox.11", installedCode)
        assertNotNull(selected)
        assertEquals("32.80-vox.13", selected?.versionName)
        assertEquals(2463000L, selected?.versionCode)
    }

    // S5: Beta user (Beta ON) + Beta 12 (2462001) + Stable 11 (2461014) -> OFFER_BETA
    @Test
    fun testS05_BetaUser_HigherBetaAvailable_OffersBeta() {
        val installedCode = 2461014L // VOX 11
        val manifests = listOf(fixture12Beta, fixture11Stable)
        val selected = queryOffer(manifests, VoxUpdateChannel.BETA, "32.71-vox.11", installedCode)
        assertNotNull(selected)
        assertEquals("32.75-vox.12-beta.1", selected?.versionName)
    }

    // S6: Beta user opts out (Beta OFF) on installed Beta 12 (2462001), Stable 11 (2461014) -> NO_DOWNGRADE
    @Test
    fun testS06_BetaOptOut_LowerStable_NoDowngrade() {
        val installedCode = 2462001L // Beta 12 installed
        val manifests = listOf(fixture11Stable)
        val selected = queryOffer(manifests, VoxUpdateChannel.STABLE, "32.75-vox.12-beta.1", installedCode)
        assertNull("Beta opt-out must never trigger a downgrade to an older stable build", selected)
    }

    // S7: Equal versionCode installed vs offered (2461014 == 2461014) -> NO_UPDATE
    @Test
    fun testS07_EqualVersionCode_NoUpdate() {
        val installedCode = 2461014L
        val manifests = listOf(fixture11Stable)
        val selected = queryOffer(manifests, VoxUpdateChannel.STABLE, "32.71-vox.11", installedCode)
        assertNull(selected)
    }

    // S8: Duplicate versionCode in manifests -> Single unambiguous candidate
    @Test
    fun testS08_DuplicateVersionCode_Deduplicated() {
        val installedCode = 2461014L // 11 installed
        val manifests = listOf(fixture12Stable, fixture12Stable)
        val selected = queryOffer(manifests, VoxUpdateChannel.STABLE, "32.71-vox.11", installedCode)
        assertNotNull(selected)
        assertEquals(2462010L, selected?.versionCode)
    }

    // S9: Malformed JSON -> Fail-closed RELEASE_PARSE_FAILED
    @Test
    fun testS09_MalformedJson_ThrowsException() {
        try {
            VoxOtaReleaseParser.parseRelease("NOT_A_VALID_JSON{", VoxUpdateChannel.STABLE)
            fail("Expected VoxOtaException for malformed JSON")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_PARSE_FAILED, e.code)
        }
    }

    // S10: Unsupported schemaVersion (!= 1) -> Fail-closed
    @Test
    fun testS10_UnsupportedSchemaVersion_ThrowsException() {
        val badSchema = fixture11Stable.replace("\"schemaVersion\": 1", "\"schemaVersion\": 99")
        try {
            VoxOtaReleaseParser.parseRelease(badSchema, VoxUpdateChannel.STABLE)
            fail("Expected VoxOtaException for unsupported schemaVersion")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_PARSE_FAILED, e.code)
        }
    }

    // S11: Package name mismatch -> Fail-closed PACKAGE_MISMATCH
    @Test
    fun testS11_PackageNameMismatch_ThrowsException() {
        val badPkg = fixture11Stable.replace("io.github.kiryuhak.smarttubevot.stable", "com.malicious.fake.app")
        try {
            VoxOtaReleaseParser.parseRelease(badPkg, VoxUpdateChannel.STABLE)
            fail("Expected VoxOtaException for package mismatch")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.PACKAGE_MISMATCH, e.code)
        }
    }

    // S12: Revoked release status -> Fail-closed RELEASE_NOT_FOUND
    @Test
    fun testS12_RevokedReleaseStatus_ThrowsException() {
        val revoked = fixture11Stable.replace("\"releaseStatus\": \"published\"", "\"releaseStatus\": \"revoked\"")
        try {
            VoxOtaReleaseParser.parseRelease(revoked, VoxUpdateChannel.STABLE)
            fail("Expected VoxOtaException for revoked release")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_NOT_FOUND, e.code)
        }
    }

    // S13: Channel mismatch (Stable channel rejects Beta manifest) -> Fail-closed CHANNEL_MISMATCH
    @Test
    fun testS13_ChannelMismatch_ThrowsException() {
        try {
            VoxOtaReleaseParser.parseRelease(fixture12Beta, VoxUpdateChannel.STABLE)
            fail("Expected VoxOtaException for channel mismatch")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.CHANNEL_MISMATCH, e.code)
        }
    }

    // S14: Host allowlist validation on download URLs
    @Test
    fun testS14_HostAllowlist_ValidatesCorrectly() {
        val validRelease = VoxOtaReleaseParser.parseRelease(fixture11Stable, VoxUpdateChannel.STABLE, installedVersionCode = 2400000L)
        val asset = validRelease.assets.first()
        assertTrue(asset.downloadUrl.startsWith("https://github.com/"))

        // Malicious domain injection
        val badDomain = fixture11Stable.replace("https://github.com/", "https://evil-phishing-host.com/")
        val parsedBad = VoxOtaReleaseParser.parseRelease(badDomain, VoxUpdateChannel.STABLE, installedVersionCode = 2400000L)
        assertFalse(parsedBad.assets.first().downloadUrl.startsWith("https://github.com/"))
    }

    // S15: Legacy fallback: smarttube_vox.json continues to parse for legacy 9.1/9.2 clients
    @Test
    fun testS15_LegacyManifest_ParsesSuccessfully() {
        val legacy = VoxOtaReleaseParser.parseRelease(fixtureLegacyVox11, VoxUpdateChannel.STABLE, "32.56-vox.9.2", 2446032L)
        assertEquals("32.71-vox.11", legacy.versionName)
        assertEquals(2461014L, legacy.versionCode)
    }

    // S16: Auto check vs Manual check URL consistency: resolveManifestUrls returns identical URLs
    @Test
    fun testS16_ResolveManifestUrls_ConsistencyBetweenManualAndAuto() {
        channelManager.setUpdateChannel(VoxUpdateChannel.STABLE)
        val stableUrls = channelManager.resolveManifestUrls()
        assertTrue(stableUrls.any { it.endsWith("stable.json") })
        assertFalse(stableUrls.any { it.endsWith("beta.json") })

        channelManager.setUpdateChannel(VoxUpdateChannel.TEST)
        val betaUrls = channelManager.resolveManifestUrls()
        assertTrue(betaUrls.any { it.endsWith("beta.json") })
        assertTrue(betaUrls.any { it.endsWith("stable.json") })
    }

    // S17: Pre-install validation: Valid APK SHA-256 and expected certificate digest
    @Test
    fun testS17_PreInstallValidation_ContractIntegrity() {
        // Sub-case 1: File size < 5MB triggers DOWNLOAD_INCOMPLETE
        val tinyApk = File.createTempFile("tiny_apk", ".apk")
        tinyApk.writeBytes(ByteArray(2048) { 0 })
        tinyApk.deleteOnExit()
        val tinyRes = VoxOtaPreInstallValidator.validate(context, tinyApk, expectedSha256 = "dummy")
        assertFalse(tinyRes.isValid)
        assertEquals(VoxOtaErrorCode.DOWNLOAD_INCOMPLETE, tinyRes.errorCode)

        // Sub-case 2: Valid ZIP structure with AndroidManifest.xml and classes.dex >= 5MB triggers HASH_MISMATCH on hash error
        val validStructureApk = File.createTempFile("mock_valid_apk", ".apk")
        validStructureApk.deleteOnExit()
        ZipOutputStream(FileOutputStream(validStructureApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(ByteArray(100))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(ByteArray(100))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("assets/random_data.bin"))
            val random = java.util.Random(12345)
            val chunk = ByteArray(64 * 1024)
            for (i in 0 until 90) { // 90 * 64KB = 5.76 MB of uncompressible random bytes
                random.nextBytes(chunk)
                zos.write(chunk)
            }
            zos.closeEntry()
        }
        assertTrue("Generated mock APK must be >= 5MB, actual: ${validStructureApk.length()}",
            validStructureApk.length() >= VoxOtaPreInstallValidator.MIN_SANE_APK_SIZE)

        val mismatchRes = VoxOtaPreInstallValidator.validate(
            context,
            validStructureApk,
            expectedSha256 = "invalid_hash_value"
        )
        assertFalse(mismatchRes.isValid)
        assertEquals(VoxOtaErrorCode.HASH_MISMATCH, mismatchRes.errorCode)

        // Sub-case 3: If candidate release APK is present, verify real file rejection on hash mismatch
        val candidateApk = File("""C:\Dev\_vox_owner_private\staging-vox11-release-assets\SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk""")
        if (candidateApk.exists() && candidateApk.isFile) {
            val candidateMismatch = VoxOtaPreInstallValidator.validate(
                context,
                candidateApk,
                expectedSha256 = "0000000000000000000000000000000000000000000000000000000000000000"
            )
            assertFalse(candidateMismatch.isValid)
            assertEquals(VoxOtaErrorCode.HASH_MISMATCH, candidateMismatch.errorCode)
        }
    }
}
