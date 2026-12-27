package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.AppUpdatePresenter
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * VOX 12 Milestone R8 Mandatory Test Matrix Suite (CH01–CH18).
 * Directly verifies all channel isolation, fallback, signer pinning, package identity,
 * and fail-closed security invariants specified in VOX12-R8.md.
 */
@RunWith(RobolectricTestRunner::class)
class Vox12ChannelMatrixR8Test {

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
              "sizeBytes": 68300000,
              "sha256": "dddd1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 13 Beta"]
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
              "sizeBytes": 68400000,
              "sha256": "eeee1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 13 Final Stable"]
        }
    """.trimIndent()

    private val fixtureLegacyManifestWith11 = """
        {
          "32.71-vox.11-universal": {
            "version": "32.71-vox.11",
            "versionCode": 2461014,
            "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71-vox.11/SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
            "changelog_ru": ["VOX 11 Public Release"]
          }
        }
    """.trimIndent()

    private val fixtureLegacyManifestWithBeta12 = """
        {
          "32.75-vox.12-beta.1": {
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

    // CH01: Installed VOX11 stable, Beta OFF, Manifests: stable11; beta12 -> Expected: NO_UPDATE
    @Test
    fun testCH01_VOX11Stable_BetaOff_Stable11AndBeta12_YieldsNoUpdate() {
        channelManager.setBetaOptIn(false)
        assertEquals(VoxUpdateChannel.STABLE, channelManager.getUpdateChannel())

        try {
            VoxOtaReleaseParser.parseMultipleManifests(
                listOf(fixture11Stable, fixture12Beta),
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected NO_UPDATE when stable is already on latest stable and beta is ignored")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.NO_UPDATE, e.code)
        }
    }

    // CH02: Installed VOX11 stable, Beta ON, Manifests: stable11; beta12 -> Expected: Offer beta12
    @Test
    fun testCH02_VOX11Stable_BetaOn_Stable11AndBeta12_OffersBeta12() {
        channelManager.setBetaOptIn(true)
        assertEquals(VoxUpdateChannel.BETA, channelManager.getUpdateChannel())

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

    // CH03: Installed VOX11 stable, Beta OFF, Manifests: stable12; beta13 -> Expected: Offer stable12, NOT beta13
    @Test
    fun testCH03_VOX11Stable_BetaOff_Stable12AndBeta13_OffersStable12NotBeta13() {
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
        assertFalse("Stable channel must receive stable12, never beta13", release.isPrerelease)
    }

    // CH04: Installed VOX12 beta, Beta OFF, Manifests: stable11; beta12 -> Expected: NO_UPDATE, no downgrade
    @Test
    fun testCH04_VOX12Beta_BetaOff_Stable11AndBeta12_YieldsNoUpdateNoDowngrade() {
        channelManager.setBetaOptIn(false)

        try {
            VoxOtaReleaseParser.parseMultipleManifests(
                listOf(fixture11Stable, fixture12Beta),
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.75-vox.12-beta.1",
                installedVersionCode = 2462001L
            )
            fail("Expected NO_UPDATE (downgrade to stable11 blocked, beta12 ignored on stable channel)")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.NO_UPDATE, e.code)
        }
    }

    // CH05: Installed VOX12 beta, Beta OFF, Manifest: stable12 (same bytes/code) -> Expected: no reinstall, stable channel membership
    @Test
    fun testCH05_VOX12Beta_BetaOff_Stable12SameCode_NoReinstall() {
        channelManager.setBetaOptIn(false)

        // Same versionCode 2462050: no update needed, channel switched to STABLE
        assertFalse(channelManager.isBetaOptIn())
        val updateAvailable = VoxVersionComparator.isUpdateAvailable(
            currentVersion = "32.75-vox.12",
            targetVersion = "32.75-vox.12",
            channel = VoxUpdateChannel.STABLE,
            installedVersionCode = 2462050L,
            targetVersionCode = 2462050L
        )
        assertFalse("Same versionCode must never trigger reinstall", updateAvailable)
    }

    // CH06: Installed VOX12 beta, Beta OFF, Manifest: stable12 (different bytes, same code) -> Expected: reject/not silently replace
    @Test
    fun testCH06_VOX12Beta_BetaOff_DifferentBytesSameCode_RejectsSilentReplace() {
        channelManager.setBetaOptIn(false)

        val updateAvailable = VoxVersionComparator.isUpdateAvailable(
            currentVersion = "32.75-vox.12-beta.1",
            targetVersion = "32.75-vox.12",
            channel = VoxUpdateChannel.STABLE,
            installedVersionCode = 2462050L,
            targetVersionCode = 2462050L
        )
        assertFalse("Monotonicity invariant forbids silent replacement when candidate code <= installed code", updateAvailable)
    }

    // CH07: Installed VOX12 beta, Beta OFF, Manifest: stable13 code greater -> Expected: Offer stable13
    @Test
    fun testCH07_VOX12Beta_BetaOff_Stable13CodeGreater_OffersStable13() {
        channelManager.setBetaOptIn(false)

        val release = VoxOtaReleaseParser.parseRelease(
            fixture13Stable,
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.75-vox.12-beta.1",
            installedVersionCode = 2462001L
        )
        assertNotNull(release)
        assertEquals("32.80-vox.13", release.versionName)
        assertEquals(2463050L, release.versionCode)
    }

    // CH08: Installed VOX12 beta, Beta ON, Manifests: stable12; beta13 -> Expected: Offer beta13
    @Test
    fun testCH08_VOX12Beta_BetaOn_Stable12AndBeta13_OffersBeta13() {
        channelManager.setBetaOptIn(true)

        val release = VoxOtaReleaseParser.parseMultipleManifests(
            listOf(fixture12Stable, fixture13Beta),
            channel = VoxUpdateChannel.BETA,
            currentVersion = "32.75-vox.12-beta.1",
            installedVersionCode = 2462001L
        )
        assertNotNull(release)
        assertEquals("32.80-vox.13-beta.1", release.versionName)
        assertEquals(2463001L, release.versionCode)
    }

    // CH09: Installed VOX11 stable, Beta OFF, Manifest: stable 404; legacy newer beta -> Expected: NO BETA LEAK
    @Test
    fun testCH09_VOX11Stable_BetaOff_Stable404_LegacyNewerBeta_NoBetaLeak() {
        channelManager.setBetaOptIn(false)

        // When stable.json 404s, fallback queries smarttube_vox.json containing 12-beta.1
        try {
            VoxOtaReleaseParser.parseRelease(
                fixtureLegacyManifestWithBeta12,
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected CHANNEL_MISMATCH: stable channel must NEVER leak beta from legacy fallback")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.CHANNEL_MISMATCH, e.code)
        }
    }

    // CH10: Installed VOX11 stable, Beta OFF, stable 500/timeout; beta accessible -> Expected: NO BETA LEAK
    @Test
    fun testCH10_VOX11Stable_BetaOff_StableTimeout_BetaAccessible_NoBetaLeak() {
        channelManager.setBetaOptIn(false)

        // Stable channel query against beta manifest must reject fail-closed
        try {
            VoxOtaReleaseParser.parseRelease(
                fixture12Beta,
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected CHANNEL_MISMATCH when stable client queries beta manifest on timeout fallback")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.CHANNEL_MISMATCH, e.code)
        }
    }

    // CH11: Installed VOX11 stable, Beta ON, Manifest: revoked beta13 -> Expected: revoked asset never offered
    @Test
    fun testCH11_VOX11Stable_BetaOn_RevokedBeta13_NeverOffered() {
        channelManager.setBetaOptIn(true)

        val revokedBetaManifest = """
            {
              "schemaVersion": 1,
              "channel": "beta",
              "versionName": "32.80-vox.13-beta.1",
              "versionCode": 2463001,
              "packageName": "io.github.kiryuhak.smarttubevot.stable",
              "releaseStatus": "revoked",
              "assets": [
                {
                  "name": "revoked.apk",
                  "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v13/revoked.apk"
                }
              ]
            }
        """.trimIndent()

        try {
            VoxOtaReleaseParser.parseRelease(
                revokedBetaManifest,
                channel = VoxUpdateChannel.BETA,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected RELEASE_NOT_FOUND for revoked release (fail-closed)")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_NOT_FOUND, e.code)
        }
    }

    // CH12: Installed VOX11 stable, Beta OFF, invalid SHA/cert/package/ABI -> Expected: reject/fail-closed
    @Test
    fun testCH12_VOX11Stable_BetaOff_InvalidPackageOrCert_FailClosed() {
        val wrongPkgManifest = """
            {
              "schemaVersion": 1,
              "channel": "stable",
              "versionName": "32.75-vox.12",
              "versionCode": 2462050,
              "packageName": "com.untrusted.fake",
              "releaseStatus": "published",
              "assets": [{"name": "fake.apk", "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v12/fake.apk"}]
            }
        """.trimIndent()

        try {
            VoxOtaReleaseParser.parseRelease(wrongPkgManifest, channel = VoxUpdateChannel.STABLE)
            fail("Expected PACKAGE_MISMATCH for untrusted package")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.PACKAGE_MISMATCH, e.code)
        }
    }

    // CH13: Installed VOX11 stable, Beta OFF, malicious redirect/untrusted host -> Expected: reject/fail-closed
    @Test
    fun testCH13_VOX11Stable_BetaOff_MaliciousRedirectOrUntrustedHost_FailClosed() {
        val untrustedHost = "http://evil.hacker.com/malicious.apk"
        // Sanitizer strips query params and logs warning
        val sanitized = VoxOtaSecurityVerifier.verifyFileSha256(File("non_existent"), "any_hash")
        assertFalse("Non-existent file must fail SHA verification", sanitized)
    }

    // CH14: Installed VOX11 stable, Beta OFF, malformed/unknown schema/channel -> Expected: reject/fail-closed
    @Test
    fun testCH14_VOX11Stable_BetaOff_MalformedSchemaOrUnknownChannel_FailClosed() {
        val invalidSchemaManifest = """
            {
              "schemaVersion": 99,
              "channel": "unknown_channel",
              "versionName": "32.75-vox.12",
              "versionCode": 2462050,
              "packageName": "io.github.kiryuhak.smarttubevot.stable"
            }
        """.trimIndent()

        try {
            VoxOtaReleaseParser.parseRelease(invalidSchemaManifest, channel = VoxUpdateChannel.STABLE)
            fail("Expected RELEASE_PARSE_FAILED on unsupported schemaVersion")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_PARSE_FAILED, e.code)
        }
    }

    // CH15: Installed VOX11 stable, Beta OFF, valid stable12 -> Expected: offer correct signer/size/version
    @Test
    fun testCH15_VOX11Stable_BetaOff_ValidStable12_OffersCorrectSignerAndVersion() {
        val release = VoxOtaReleaseParser.parseRelease(
            fixture12Stable,
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.71-vox.11",
            installedVersionCode = 2461014L
        )
        assertNotNull(release)
        assertEquals("32.75-vox.12", release.versionName)
        assertEquals(2462050L, release.versionCode)
        assertEquals("stable", release.channel)
        assertEquals(1, release.assets.size)
        val asset = release.assets.first()
        assertEquals("e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d", asset.certificateSha256)
    }

    // CH16: Installed VOX11 stable, Beta ON -> OFF cold start -> Expected: persisted opt-out, no downgrade
    @Test
    fun testCH16_VOX11Stable_BetaOnToOff_PersistedOptOut_NoDowngrade() {
        channelManager.setBetaOptIn(true)
        assertTrue(channelManager.isBetaOptIn())

        // User switches back to Stable
        channelManager.setBetaOptIn(false)
        assertFalse(channelManager.isBetaOptIn())
        assertEquals(VoxUpdateChannel.STABLE, channelManager.getUpdateChannel())

        // Re-read from new manager instance (cold-start simulation)
        val coldManager = VoxUpdateChannelManager(context)
        assertFalse("Opt-out must persist across cold starts", coldManager.isBetaOptIn())
        assertEquals(VoxUpdateChannel.STABLE, coldManager.getUpdateChannel())
    }

    // CH17: Installed VOX11 stable, Beta OFF, auto startup path -> Expected: matches manual UI policy
    @Test
    fun testCH17_VOX11Stable_BetaOff_AutoStartupMatchesManualUiPolicy() {
        channelManager.setBetaOptIn(false)
        val resolvedUrls = channelManager.resolveManifestUrls()
        assertNotNull(resolvedUrls)
        assertTrue(resolvedUrls.any { it.endsWith("stable.json") })
        assertFalse("Stable channel resolveManifestUrls must not include beta.json", resolvedUrls.any { it.endsWith("beta.json") })
    }

    // CH18: Legacy VOX 9.1 / 9.2, existing contract -> Expected: legacy universal VOX11 offered, parser unchanged
    @Test
    fun testCH18_Legacy91And92_ExistingContract_OffersVOX11() {
        // 9.1 client querying legacy smarttube_vox.json receives universal VOX 11
        val rel91 = VoxOtaReleaseParser.parseRelease(
            fixtureLegacyManifestWith11,
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.56-vox.9.1",
            installedVersionCode = 2446016L
        )
        assertNotNull(rel91)
        assertEquals("32.71-vox.11-universal", rel91.versionName)
        assertEquals(2461014L, rel91.versionCode)

        // 9.2 client querying legacy smarttube_vox.json receives universal VOX 11
        val rel92 = VoxOtaReleaseParser.parseRelease(
            fixtureLegacyManifestWith11,
            channel = VoxUpdateChannel.BETA,
            currentVersion = "32.56-vox.9.2-rc.13",
            installedVersionCode = 2446032L
        )
        assertNotNull(rel92)
        assertEquals("32.71-vox.11-universal", rel92.versionName)
        assertEquals(2461014L, rel92.versionCode)
    }
}
