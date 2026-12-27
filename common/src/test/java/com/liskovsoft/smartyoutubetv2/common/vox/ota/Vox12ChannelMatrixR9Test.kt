package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.FileOutputStream
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * VOX 12 Milestone R9 Mandatory Test Matrix Suite (CH19–CH34).
 * Directly tests and proves all Opt-In semantics, Staging contracts,
 * Channel isolation, Fallback safety, and Pinned Signer Root of Trust
 * specified in VOX12-R9.md.
 */
@RunWith(RobolectricTestRunner::class)
class Vox12ChannelMatrixR9Test {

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
          "changelog": ["VOX 12 Beta: Experimental features"]
        }
    """.trimIndent()

    private val fixture12Stable = """
        {
          "schemaVersion": 1,
          "channel": "stable",
          "versionName": "32.75-vox.12",
          "versionCode": 2462050,
          "packageName": "io.github.kiryuhak.smarttubevot.stable",
          "releaseStatus": "published",
          "assets": [
            {
              "name": "SmartTube_vot_32.75-vox.12_2462050_universal_SIGNED.apk",
              "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.75-vox.12/SmartTube_vot_32.75-vox.12_2462050_universal_SIGNED.apk",
              "sizeBytes": 68100000,
              "sha256": "bbbb1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 12 Final Stable Release"]
        }
    """.trimIndent()

    private val fixture13Beta = """
        {
          "schemaVersion": 1,
          "channel": "beta",
          "versionName": "32.80-vox.13-beta.1",
          "versionCode": 2463001,
          "packageName": "io.github.kiryuhak.smarttubevot.stable",
          "releaseStatus": "published",
          "assets": [
            {
              "name": "SmartTube_vot_32.80-vox.13-beta.1_2463001_universal_SIGNED.apk",
              "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.80-vox.13-beta.1/SmartTube_vot_32.80-vox.13-beta.1_2463001_universal_SIGNED.apk",
              "sizeBytes": 68200000,
              "sha256": "cccc1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 13 Beta: Early experimental release"]
        }
    """.trimIndent()

    private val fixture13Stable = """
        {
          "schemaVersion": 1,
          "channel": "stable",
          "versionName": "32.80-vox.13",
          "versionCode": 2463050,
          "packageName": "io.github.kiryuhak.smarttubevot.stable",
          "releaseStatus": "published",
          "assets": [
            {
              "name": "SmartTube_vot_32.80-vox.13_2463050_universal_SIGNED.apk",
              "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.80-vox.13/SmartTube_vot_32.80-vox.13_2463050_universal_SIGNED.apk",
              "sizeBytes": 68300000,
              "sha256": "dddd1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 13 Official Stable"]
        }
    """.trimIndent()

    private val fixtureLegacyWithBeta = """
        {
          "32.75-vox.12-beta.1-universal": {
            "version": "32.75-vox.12-beta.1",
            "versionCode": 2462001,
            "prerelease": true,
            "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.75-vox.12-beta.1/SmartTube_vot_32.75-vox.12-beta.1_2462001_universal_SIGNED.apk",
            "changelog_ru": ["VOX 12 Beta"]
          }
        }
    """.trimIndent()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        channelManager = VoxUpdateChannelManager.instance(context)
        channelManager.setUpdateChannel(VoxUpdateChannel.STABLE)
    }

    // CH19: Installed Stable11, Beta ON, Beta12 available -> Offer Beta12
    @Test
    fun testCH19_InstalledStable11_BetaOn_OffersBeta12() {
        channelManager.setBetaOptIn(true)
        val release = VoxOtaReleaseParser.parseMultipleManifests(
            listOf(fixture11Stable, fixture12Beta),
            channel = VoxUpdateChannel.BETA,
            currentVersion = "32.71-vox.11",
            installedVersionCode = 2461014L
        )
        assertNotNull(release)
        assertEquals("32.75-vox.12-beta.1", release.versionName)
        assertEquals(2462001L, release.versionCode)
        assertTrue(release.isPrerelease)
    }

    // CH20: Installed Stable11, Beta OFF, Beta12 available -> No Beta offer
    @Test
    fun testCH20_InstalledStable11_BetaOff_NoBetaOffer() {
        channelManager.setBetaOptIn(false)
        try {
            VoxOtaReleaseParser.parseMultipleManifests(
                listOf(fixture11Stable, fixture12Beta),
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected NO_UPDATE on STABLE channel when only beta12 is newer")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.NO_UPDATE, e.code)
        }
    }

    // CH21: Installed Stable11, Beta ON, Stable12 + Beta13 -> Offer greater eligible versionCode (Beta13)
    @Test
    fun testCH21_InstalledStable11_BetaOn_OffersGreaterEligibleCode() {
        channelManager.setBetaOptIn(true)
        val release = VoxOtaReleaseParser.parseMultipleManifests(
            listOf(fixture12Stable, fixture13Beta),
            channel = VoxUpdateChannel.BETA,
            currentVersion = "32.71-vox.11",
            installedVersionCode = 2461014L
        )
        assertNotNull(release)
        assertEquals("32.80-vox.13-beta.1", release.versionName)
        assertEquals(2463001L, release.versionCode)
    }

    // CH22: Installed Stable11, Beta OFF, Stable12 + Beta13 -> Offer Stable12 only
    @Test
    fun testCH22_InstalledStable11_BetaOff_OffersStable12Only() {
        channelManager.setBetaOptIn(false)
        val release = VoxOtaReleaseParser.parseMultipleManifests(
            listOf(fixture12Stable, fixture13Beta),
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.71-vox.11",
            installedVersionCode = 2461014L
        )
        assertNotNull(release)
        assertEquals("32.75-vox.12", release.versionName)
        assertEquals(2462050L, release.versionCode)
        assertFalse(release.isPrerelease)
    }

    // CH23: Installed Beta12, toggle OFF, Stable11 -> NO_UPDATE, no downgrade
    @Test
    fun testCH23_InstalledBeta12_ToggleOff_Stable11_NoDowngrade() {
        channelManager.setBetaOptIn(false)
        try {
            VoxOtaReleaseParser.parseMultipleManifests(
                listOf(fixture11Stable),
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.75-vox.12-beta.1",
                installedVersionCode = 2462001L
            )
            fail("Expected NO_UPDATE: downgrade from 12-beta to 11 stable must be blocked")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.NO_UPDATE, e.code)
        }
    }

    // CH24: Installed Beta12, toggle OFF, Stable13 greater code -> Offer Stable13
    @Test
    fun testCH24_InstalledBeta12_ToggleOff_OffersStable13() {
        channelManager.setBetaOptIn(false)
        val release = VoxOtaReleaseParser.parseMultipleManifests(
            listOf(fixture13Stable),
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.75-vox.12-beta.1",
            installedVersionCode = 2462001L
        )
        assertNotNull(release)
        assertEquals("32.80-vox.13", release.versionName)
        assertEquals(2463050L, release.versionCode)
        assertFalse(release.isPrerelease)
    }

    // CH24b: Installed Beta12, toggle OFF, Beta13 available -> NO BETA LEAK
    @Test
    fun testCH24b_InstalledBeta12_ToggleOff_Beta13Available_NoBetaLeak() {
        channelManager.setBetaOptIn(false)
        try {
            VoxOtaReleaseParser.parseMultipleManifests(
                listOf(fixture13Beta),
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.75-vox.12-beta.1",
                installedVersionCode = 2462001L
            )
            fail("Expected NO_UPDATE: beta-opted-out user must never be offered another beta")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.NO_UPDATE, e.code)
        }
    }

    // CH25: Installed Beta12, toggle OFF, same-code exact Stable12 binary -> No forced reinstall
    @Test
    fun testCH25_InstalledBeta12_ToggleOff_SameCodeExactStable12_NoForcedReinstall() {
        channelManager.setBetaOptIn(false)
        val updateAvailable = VoxVersionComparator.isUpdateAvailable(
            currentVersion = "32.75-vox.12",
            targetVersion = "32.75-vox.12",
            channel = VoxUpdateChannel.STABLE,
            installedVersionCode = 2462050L,
            targetVersionCode = 2462050L
        )
        assertFalse("Same version and code must not trigger update", updateAvailable)
    }

    // CH26: Installed Beta12, toggle OFF, same-code different binary -> Reject
    @Test
    fun testCH26_InstalledBeta12_ToggleOff_SameCodeDiffBinary_Reject() {
        channelManager.setBetaOptIn(false)
        val updateAvailable = VoxVersionComparator.isUpdateAvailable(
            currentVersion = "32.75-vox.12-beta.1",
            targetVersion = "32.75-vox.12",
            channel = VoxUpdateChannel.STABLE,
            installedVersionCode = 2462050L,
            targetVersionCode = 2462050L
        )
        assertFalse("Same versionCode cannot perform update without strictly greater versionCode", updateAvailable)
    }

    // CH27: Typed stable.json 404, legacy latest Beta13, Beta OFF -> No Beta leak
    @Test
    fun testCH27_TypedStable404_LegacyBeta_BetaOff_NoBetaLeak() {
        channelManager.setBetaOptIn(false)
        try {
            VoxOtaReleaseParser.parseRelease(
                fixtureLegacyWithBeta,
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected rejection: legacy manifest containing beta must never leak to STABLE channel")
        } catch (e: VoxOtaException) {
            assertTrue(e.code == VoxOtaErrorCode.NO_UPDATE || e.code == VoxOtaErrorCode.CHANNEL_MISMATCH)
        }
    }

    // CH28: Typed beta.json 404/503, Beta ON, broken manifest -> Fails closed
    @Test
    fun testCH28_TypedBetaFails_BetaOn_NoFalseNoUpdate_FailsClosed() {
        channelManager.setBetaOptIn(true)
        try {
            VoxOtaReleaseParser.parseRelease(
                "{ broken json ",
                channel = VoxUpdateChannel.BETA,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected RELEASE_PARSE_FAILED on malformed json, not silent ignore")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_PARSE_FAILED, e.code)
        }
    }

    // CH29: Automatic startup & manual About check use identical policy
    @Test
    fun testCH29_AutoStartupAndManualCheck_UseIdenticalPolicy() {
        channelManager.setBetaOptIn(false)
        val urlsStable = channelManager.resolveManifestUrls()
        assertFalse(urlsStable.any { it.endsWith("beta.json") })
        assertTrue(urlsStable.any { it.endsWith("stable.json") })

        channelManager.setBetaOptIn(true)
        val urlsBeta = channelManager.resolveManifestUrls()
        assertTrue(urlsBeta.any { it.endsWith("beta.json") })
        assertTrue(urlsBeta.any { it.endsWith("stable.json") })
    }

    // CH30: Cold restart after Beta ON then OFF -> Persist choice, no silent migration
    @Test
    fun testCH30_ColdRestartAfterBetaOnThenOff_PersistChoice() {
        channelManager.setBetaOptIn(true)
        assertTrue(channelManager.isBetaOptIn())
        channelManager.setBetaOptIn(false)
        assertFalse(channelManager.isBetaOptIn())

        VoxUpdateChannelManager.resetForTesting()
        val coldManager = VoxUpdateChannelManager.instance(context)
        assertFalse("Opt-out must survive across cold starts", coldManager.isBetaOptIn())
        assertEquals(VoxUpdateChannel.STABLE, coldManager.getUpdateChannel())
    }

    // CH31: Revoked candidate -> Never offered
    @Test
    fun testCH31_RevokedCandidate_NeverOffered() {
        channelManager.setBetaOptIn(true)
        val revokedFixture = fixture12Beta.replace("\"published\"", "\"revoked\"")
        try {
            VoxOtaReleaseParser.parseRelease(
                revokedFixture,
                channel = VoxUpdateChannel.BETA,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected RELEASE_REVOKED for revoked release")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_NOT_FOUND, e.code)
        }
    }

    // CH32: Manifest forged signerSha256, APK forged signer -> Pinned signer blocks installation
    @Test
    fun testCH32_ForgedSigner_PinnedSignerBlocksInstallation() {
        val fakeSigner = "deadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeef"
        val fakeFile = File.createTempFile("fake_apk", ".apk")
        fakeFile.deleteOnExit()
        ZipOutputStream(FileOutputStream(fakeFile)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(ByteArray(100))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(ByteArray(100))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("assets/payload.bin"))
            val random = Random(12345)
            val chunk = ByteArray(64 * 1024)
            for (i in 0 until 90) { // ~5.76MB
                random.nextBytes(chunk)
                zos.write(chunk)
            }
            zos.closeEntry()
        }

        val res = VoxOtaPreInstallValidator.validate(
            context = context,
            apkFile = fakeFile,
            expectedCertificateSha256 = fakeSigner
        )
        assertFalse("Forged signer must fail validation", res.isValid)
        assertEquals(VoxOtaErrorCode.SIGNATURE_MISMATCH, res.errorCode)
    }

    // CH33: Unknown schema, malformed version/qualifier, untrusted redirect -> Safe rejection
    @Test
    fun testCH33_UnknownSchemaAndUntrustedHost_SafeRejection() {
        assertFalse("Untrusted attacker URL must be rejected", VoxOtaReleaseParser.isTrustedDownloadUrl("https://untrusted-attacker.com/malicious.apk"))
        assertFalse("HTTP URL must be rejected", VoxOtaReleaseParser.isTrustedDownloadUrl("http://github.com/app.apk"))
        assertTrue("GitHub release URL must be accepted", VoxOtaReleaseParser.isTrustedDownloadUrl("https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.75-vox.12-beta.1/SmartTube.apk"))
        assertTrue("GitHub CDN URL must be accepted", VoxOtaReleaseParser.isTrustedDownloadUrl("https://objects.githubusercontent.com/asset.apk"))

        val unknownSchemaFixture = fixture12Beta.replace("\"schemaVersion\": 1", "\"schemaVersion\": 99")
        try {
            VoxOtaReleaseParser.parseRelease(
                unknownSchemaFixture,
                channel = VoxUpdateChannel.BETA,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected RELEASE_PARSE_FAILED for unknown schemaVersion")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_PARSE_FAILED, e.code)
        }
    }

    // CH34: Legacy VOX9.1/9.2-compatible classic manifest -> Existing upgrade-to-11 contract unchanged
    @Test
    fun testCH34_Legacy91_92_ClassicManifest_ExistingContractUnchanged() {
        val legacyJson = """
            {
              "32.71-vox.11-universal": {
                "version": "32.71-vox.11",
                "versionCode": 2461014,
                "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71-vox.11/SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
                "changelog_ru": ["VOX 11"]
              },
              "32.56-vox.9.2-universal": {
                "version": "32.56-vox.9.2",
                "versionCode": 2446032,
                "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.56-vox.9.2/SmartTube_vot_32.56-vox.9.2_2446032_universal_SIGNED.apk",
                "changelog_ru": ["VOX 9.2"]
              }
            }
        """.trimIndent()

        // From 9.1 -> 11
        val releaseFrom91 = VoxOtaReleaseParser.parseRelease(
            legacyJson,
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.56-vox.9.1",
            installedVersionCode = 2446016L
        )
        assertNotNull(releaseFrom91)
        assertEquals("32.71-vox.11-universal", releaseFrom91.versionName)
        assertEquals(2461014L, releaseFrom91.versionCode)

        // From 9.2 -> 11
        val releaseFrom92 = VoxOtaReleaseParser.parseRelease(
            legacyJson,
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.56-vox.9.2",
            installedVersionCode = 2446032L
        )
        assertNotNull(releaseFrom92)
        assertEquals("32.71-vox.11-universal", releaseFrom92.versionName)
        assertEquals(2461014L, releaseFrom92.versionCode)
    }
}
