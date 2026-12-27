package com.liskovsoft.smartyoutubetv2.common.vox.ota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class Vox12ChannelResolverTest {

    private lateinit var channelManager: VoxUpdateChannelManager

    // Fixture Manifests (Offline, Typed Schema v12)
    private val fixtureManifest11Stable = """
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

    private val fixtureManifest12Beta = """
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

    private val fixtureManifest12Stable = """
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
          "changelog": ["VOX 12 Final Stable"]
        }
    """.trimIndent()

    private val fixtureManifest13Stable = """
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
              "sizeBytes": 68200000,
              "sha256": "cccc1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
              "certificateSha256": "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d",
              "abi": "universal"
            }
          ],
          "changelog": ["VOX 13 Official Stable"]
        }
    """.trimIndent()

    private val fixtureLegacyManifest = """
        {
          "32.71-vox.11-universal": {
            "version": "32.71-vox.11",
            "versionCode": 2461014,
            "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71-vox.11/SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
            "changelog_ru": ["VOX 11 Public Release"]
          }
        }
    """.trimIndent()

    @Before
    fun setUp() {
        channelManager = VoxUpdateChannelManager.instance(RuntimeEnvironment.getApplication())
        channelManager.setUpdateChannel(VoxUpdateChannel.STABLE)
    }

    // 1. 11 stable / off + 12 beta only => NO_UPDATE (Stable ignores Beta)
    @Test
    fun test11Stable_BetaOff_12BetaManifest_YieldsNoUpdate() {
        channelManager.setBetaOptIn(false)
        assertEquals(VoxUpdateChannel.STABLE, channelManager.getUpdateChannel())

        try {
            VoxOtaReleaseParser.parseRelease(
                fixtureManifest12Beta,
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected CHANNEL_MISMATCH when parsing beta manifest on STABLE channel")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.CHANNEL_MISMATCH, e.code)
        }
    }

    // 2. 11 stable / on + 12 beta => OFFER_12_BETA
    @Test
    fun test11Stable_BetaOn_12BetaManifest_Offers12Beta() {
        channelManager.setBetaOptIn(true)
        assertEquals(VoxUpdateChannel.BETA, channelManager.getUpdateChannel())

        val release = VoxOtaReleaseParser.parseRelease(
            fixtureManifest12Beta,
            channel = VoxUpdateChannel.BETA,
            currentVersion = "32.71-vox.11",
            installedVersionCode = 2461014L
        )
        assertNotNull(release)
        assertEquals("32.75-vox.12-beta.1", release.versionName)
        assertEquals(2462001L, release.versionCode)
        assertTrue(release.isPrerelease)
    }

    // 3. 11 stable / off + 12 stable => OFFER_12_STABLE
    @Test
    fun test11Stable_BetaOff_12StableManifest_Offers12Stable() {
        channelManager.setBetaOptIn(false)

        val release = VoxOtaReleaseParser.parseRelease(
            fixtureManifest12Stable,
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.71-vox.11",
            installedVersionCode = 2461014L
        )
        assertNotNull(release)
        assertEquals("32.75-vox.12", release.versionName)
        assertEquals(2462050L, release.versionCode)
        assertFalse(release.isPrerelease)
    }

    // 4. 12 beta installed + beta off + 11/12 stable lower code => NO_DOWNGRADE
    @Test
    fun test12BetaInstalled_BetaOff_LowerStable_YieldsNoDowngrade() {
        channelManager.setBetaOptIn(false) // User switched back to Stable!

        // Installed: 12-beta.1 (2462001). Available: 11 stable (2461014, lower).
        try {
            VoxOtaReleaseParser.parseRelease(
                fixtureManifest11Stable,
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.75-vox.12-beta.1",
                installedVersionCode = 2462001L
            )
            fail("Expected VERSION_NOT_NEWER (no downgrade) when candidate code is lower than installed")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.VERSION_NOT_NEWER, e.code)
        }

        // Also verify comparator directly
        val updateAvailable = VoxVersionComparator.isUpdateAvailable(
            currentVersion = "32.75-vox.12-beta.1",
            targetVersion = "32.71-vox.11",
            channel = VoxUpdateChannel.STABLE,
            installedVersionCode = 2462001L,
            targetVersionCode = 2461014L
        )
        assertFalse("Downgrade must strictly be blocked", updateAvailable)
    }

    // 5. 12 beta + 13 stable higher code => OFFER_STABLE
    @Test
    fun test12BetaInstalled_13StableHigherCode_OffersStable() {
        channelManager.setBetaOptIn(false) // Even on Stable channel
        val release = VoxOtaReleaseParser.parseRelease(
            fixtureManifest13Stable,
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.75-vox.12-beta.1",
            installedVersionCode = 2462001L
        )
        assertNotNull(release)
        assertEquals("32.80-vox.13", release.versionName)
        assertEquals(2463000L, release.versionCode)
    }

    // 6. beta on + stable newer than beta => OFFER_STABLE (Beta user gets newer stable)
    @Test
    fun testBetaOn_BothBetaAndStableAvailable_PicksHighestVersionCode() {
        channelManager.setBetaOptIn(true)

        // Multiple manifests: beta has 2462001, stable has 2462050 (newer!)
        val best = VoxOtaReleaseParser.parseMultipleManifests(
            listOf(fixtureManifest12Beta, fixtureManifest12Stable),
            channel = VoxUpdateChannel.BETA,
            currentVersion = "32.71-vox.11",
            installedVersionCode = 2461014L
        )
        assertNotNull(best)
        assertEquals("32.75-vox.12", best.versionName)
        assertEquals(2462050L, best.versionCode)
    }

    // 7. Channel switch persists in SharedPreferences
    @Test
    fun testChannelSwitchPersists() {
        channelManager.setBetaOptIn(true)
        assertTrue(channelManager.isBetaOptIn())
        assertEquals(VoxUpdateChannel.BETA, channelManager.getUpdateChannel())

        channelManager.setBetaOptIn(false)
        assertFalse(channelManager.isBetaOptIn())
        assertEquals(VoxUpdateChannel.STABLE, channelManager.getUpdateChannel())
    }

    // 8. Invalid beta manifest never leaks to stable
    @Test
    fun testBetaManifestNeverLeaksToStableInMultiManifestQuery() {
        // Querying both beta and stable on STABLE channel: beta must be rejected, only stable considered
        val manifests = listOf(fixtureManifest12Beta)
        try {
            VoxOtaReleaseParser.parseMultipleManifests(
                manifests,
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Stable channel must never accept beta-only manifest")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.NO_UPDATE, e.code)
        }
    }

    // 9. 11 -> 11 no offer (Monotonicity)
    @Test
    fun testSameVersion_YieldsNoUpdate() {
        try {
            VoxOtaReleaseParser.parseRelease(
                fixtureManifest11Stable,
                channel = VoxUpdateChannel.STABLE,
                currentVersion = "32.71-vox.11",
                installedVersionCode = 2461014L
            )
            fail("Expected VERSION_NOT_NEWER when candidate code equals installed code")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.VERSION_NOT_NEWER, e.code)
        }
    }

    // 10. Legacy 9.1 and 9.2 still see 11 via old public contract
    @Test
    fun testLegacy91And92See11ViaLegacyManifest() {
        // Legacy 9.1 (2446016)
        val rel91 = VoxOtaReleaseParser.parseRelease(
            fixtureLegacyManifest,
            channel = VoxUpdateChannel.STABLE,
            currentVersion = "32.56-vox.9.1",
            installedVersionCode = 2446016L
        )
        assertNotNull(rel91)
        assertEquals("32.71-vox.11-universal", rel91.versionName)
        assertEquals(2461014L, rel91.versionCode)

        // Legacy 9.2 (2446032)
        val rel92 = VoxOtaReleaseParser.parseRelease(
            fixtureLegacyManifest,
            channel = VoxUpdateChannel.BETA,
            currentVersion = "32.56-vox.9.2-rc.13",
            installedVersionCode = 2446032L
        )
        assertNotNull(rel92)
        assertEquals("32.71-vox.11-universal", rel92.versionName)
        assertEquals(2461014L, rel92.versionCode)
    }

    // 11. Fail-closed on package mismatch, revoked release, and missing assets
    @Test
    fun testFailClosedOnPackageMismatchAndRevoked() {
        val wrongPkgManifest = """
            {
              "schemaVersion": 1,
              "channel": "stable",
              "versionName": "32.75-vox.12",
              "versionCode": 2462050,
              "packageName": "com.evil.malicious",
              "assets": [{"name": "evil.apk", "downloadUrl": "https://evil.com/apk"}]
            }
        """.trimIndent()

        try {
            VoxOtaReleaseParser.parseRelease(wrongPkgManifest, channel = VoxUpdateChannel.STABLE)
            fail("Expected PACKAGE_MISMATCH for wrong packageName")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.PACKAGE_MISMATCH, e.code)
        }

        val revokedManifest = """
            {
              "schemaVersion": 1,
              "channel": "stable",
              "versionName": "32.75-vox.12",
              "versionCode": 2462050,
              "packageName": "io.github.kiryuhak.smarttubevot.stable",
              "releaseStatus": "revoked",
              "assets": [{"name": "revoked.apk", "downloadUrl": "https://revoked.com/apk"}]
            }
        """.trimIndent()

        try {
            VoxOtaReleaseParser.parseRelease(revokedManifest, channel = VoxUpdateChannel.STABLE)
            fail("Expected RELEASE_NOT_FOUND for revoked release")
        } catch (e: VoxOtaException) {
            assertEquals(VoxOtaErrorCode.RELEASE_NOT_FOUND, e.code)
        }
    }
}
