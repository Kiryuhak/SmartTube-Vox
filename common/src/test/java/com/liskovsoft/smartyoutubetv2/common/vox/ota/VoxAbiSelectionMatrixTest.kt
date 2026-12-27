package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class VoxAbiSelectionMatrixTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("vox_update_channel_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        VoxUpdateChannelManager.resetForTesting()
    }

    @Test
    fun assetNameNormalization_excludesX86_64FromX86() {
        assertEquals(VoxApkVariant.X86, VoxApkVariant.fromAssetName("SmartTube_vot_32.83-vox.12-beta.11_x86.apk"))
        assertEquals(VoxApkVariant.UNKNOWN, VoxApkVariant.fromAssetName("SmartTube_vot_32.83-vox.12-beta.11_x86_64.apk"))
        assertEquals(VoxApkVariant.ARM64_V8A, VoxApkVariant.fromAssetName("SmartTube_vot_32.83-vox.12-beta.11_arm64-v8a.apk"))
        assertEquals(VoxApkVariant.ARMEABI_V7A, VoxApkVariant.fromAssetName("SmartTube_vot_32.83-vox.12-beta.11_armeabi-v7a.apk"))
        assertEquals(VoxApkVariant.UNIVERSAL, VoxApkVariant.fromAssetName("SmartTube_vot_32.83-vox.12-beta.11_universal.apk"))
    }

    @Test
    fun selectAsset_keepsExactVariant_andFallsBackOnlyToUniversal() {
        val assets = listOf(
            VoxReleaseAsset("SmartTube_vot_universal.apk", "https://example.com/universal.apk", abi = "universal"),
            VoxReleaseAsset("SmartTube_vot_x86.apk", "https://example.com/x86.apk", abi = "x86"),
            VoxReleaseAsset("SmartTube_vot_arm64-v8a.apk", "https://example.com/arm64.apk", abi = "arm64-v8a"),
            VoxReleaseAsset("SmartTube_vot_armeabi-v7a.apk", "https://example.com/armeabi.apk", abi = "armeabi-v7a")
        )

        val x86Selected = VoxReleaseAssetSelector.selectAsset(assets, VoxApkVariant.X86, listOf("x86"))
        assertEquals("SmartTube_vot_x86.apk", x86Selected?.name)

        val universalSelected = VoxReleaseAssetSelector.selectAsset(assets, VoxApkVariant.UNIVERSAL, listOf("x86"))
        assertEquals("SmartTube_vot_universal.apk", universalSelected?.name)

        // Incompatible target falls back to universal, never wrong split ABI
        val incompatFallback = VoxReleaseAssetSelector.selectAsset(assets, VoxApkVariant.ARM64_V8A, listOf("x86"))
        assertEquals("SmartTube_vot_universal.apk", incompatFallback?.name)

        // When only incompatible splits exist and no universal, returns null
        val splitsOnly = assets.filter { it.abi != "universal" }
        assertNull(VoxReleaseAssetSelector.selectAsset(splitsOnly, VoxApkVariant.ARM64_V8A, listOf("x86")))
    }

    @Test
    fun zipFallback_detectsUniversalAndSingleSplit() {
        val uniZip = File(context.cacheDir, "test_uni.apk")
        ZipOutputStream(FileOutputStream(uniZip)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/armeabi-v7a/libfoo.so")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libfoo.so")); zos.write(byteArrayOf(1)); zos.closeEntry()
        }
        assertEquals(VoxApkVariant.UNIVERSAL, VoxApkVariantResolver.resolveVariantFromApkZip(uniZip))

        val x86Zip = File(context.cacheDir, "test_x86.apk")
        ZipOutputStream(FileOutputStream(x86Zip)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/x86/libfoo.so")); zos.write(byteArrayOf(1)); zos.closeEntry()
        }
        assertEquals(VoxApkVariant.X86, VoxApkVariantResolver.resolveVariantFromApkZip(x86Zip))

        uniZip.delete()
        x86Zip.delete()
    }

    @Test
    fun preInstallValidator_rejectsMismatchedExpectedVariant() {
        val x86Zip = File(context.cacheDir, "validator_x86.apk")
        ZipOutputStream(FileOutputStream(x86Zip)).use { zos ->
            zos.setLevel(0)
            zos.putNextEntry(ZipEntry("AndroidManifest.xml")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/x86/libfoo.so")); zos.write(ByteArray(6 * 1024 * 1024)); zos.closeEntry()
        }
        try {
            val res = VoxOtaPreInstallValidator.validate(
                context = context,
                apkFile = x86Zip,
                expectedVariant = VoxApkVariant.UNIVERSAL,
                supportedAbis = listOf("x86")
            )
            assertFalse(res.isValid)
            assertEquals(VoxOtaErrorCode.ARCH_MISMATCH, res.errorCode)
        } finally {
            x86Zip.delete()
        }
    }

    @Test
    fun channelManager_persistsPreferredVariantAndMigrationNoticeFlag() {
        val mgr = VoxUpdateChannelManager.instance(context)
        assertEquals(VoxPreferredVariant.AUTO_KEEP, mgr.getPreferredApkVariant())
        assertFalse(mgr.hasSeenAbiMigrationNotice())

        mgr.setPreferredApkVariant(VoxPreferredVariant.X86)
        mgr.setSeenAbiMigrationNotice(true)
        VoxUpdateChannelManager.resetForTesting()

        val reloaded = VoxUpdateChannelManager.instance(context)
        assertEquals(VoxPreferredVariant.X86, reloaded.getPreferredApkVariant())
        assertTrue(reloaded.hasSeenAbiMigrationNotice())
        assertNotNull(reloaded.getPreferredApkVariant().toApkVariant())
    }

    @Test
    fun typedManifest_enforcesChannelIsolationBetweenBetaAndQa() {
        val qaJson = """
            {
              "schemaVersion": 1,
              "channel": "qa",
              "packageName": "io.github.kiryuhak.smarttubevot.stable",
              "versionName": "32.83-vox.12-qa.1",
              "versionCode": 2483099,
              "assets": [
                { "name": "SmartTube_vot_universal.apk", "downloadUrl": "https://example.com/qa.apk", "abi": "universal" }
              ]
            }
        """.trimIndent()

        var betaRejectedQa = false
        try {
            VoxOtaReleaseParser.parseRelease(qaJson, channel = VoxUpdateChannel.BETA, currentVersion = "32.83-vox.12-beta.11", installedVersionCode = 2483011L)
        } catch (e: VoxOtaException) {
            betaRejectedQa = e.code == VoxOtaErrorCode.CHANNEL_MISMATCH
        }
        assertTrue("BETA channel must reject QA typed manifest", betaRejectedQa)

        val stableJson = """
            {
              "schemaVersion": 1,
              "channel": "stable",
              "packageName": "io.github.kiryuhak.smarttubevot.stable",
              "versionName": "32.83-vox.12",
              "versionCode": 2483099,
              "assets": [
                { "name": "SmartTube_vot_universal.apk", "downloadUrl": "https://example.com/stable.apk", "abi": "universal" }
              ]
            }
        """.trimIndent()

        var qaRejectedStable = false
        try {
            VoxOtaReleaseParser.parseRelease(stableJson, channel = VoxUpdateChannel.QA, currentVersion = "32.83-vox.12-qa.1", installedVersionCode = 2483011L)
        } catch (e: VoxOtaException) {
            qaRejectedStable = e.code == VoxOtaErrorCode.CHANNEL_MISMATCH
        }
        assertTrue("QA channel must reject STABLE typed manifest", qaRejectedStable)
    }

    @Test
    fun preInstallValidator_rejectsUniversalWithoutSupportedDeviceAbis() {
        val armOnlyUni = File(context.cacheDir, "arm_only_uni.apk")
        ZipOutputStream(FileOutputStream(armOnlyUni)).use { zos ->
            zos.setLevel(0)
            zos.putNextEntry(ZipEntry("AndroidManifest.xml")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex")); zos.write(byteArrayOf(1)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/armeabi-v7a/libfoo.so")); zos.write(ByteArray(3 * 1024 * 1024)); zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libfoo.so")); zos.write(ByteArray(3 * 1024 * 1024)); zos.closeEntry()
        }
        try {
            val res = VoxOtaPreInstallValidator.validate(
                context = context,
                apkFile = armOnlyUni,
                expectedVariant = VoxApkVariant.UNIVERSAL,
                supportedAbis = listOf("x86")
            )
            assertFalse(res.isValid)
            assertEquals(VoxOtaErrorCode.ARCH_MISMATCH, res.errorCode)
        } finally {
            armOnlyUni.delete()
        }
    }
}
