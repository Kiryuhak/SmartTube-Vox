package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class VoxOtaR159LinkageAndContractTest {

    @Test
    fun classifyException_marksNoSuchMethodErrorAsNonRetryableLinkageError() {
        val err = NoSuchMethodError("No virtual method readAllBytes()[B in class Ljava/io/InputStream;")
        val classified = VoxOtaUpdateManager.classifyException(err, stage = VoxOtaStage.PARSE)

        assertEquals(VoxOtaErrorCode.LINKAGE_ERROR, classified.code)
        assertEquals(VoxOtaStage.PARSE, classified.stage)
        assertFalse(classified.isRetryable)
    }

    @Test
    fun versionComparator_accepts13To14AndRejects14To14LoopAndPrerelease() {
        assertTrue(
            VoxVersionComparator.isUpdateAvailable(
                currentVersion = "32.83-vox.13",
                targetVersion = "32.83-vox.14",
                channel = VoxUpdateChannel.STABLE,
                installedVersionCode = 2483021L,
                targetVersionCode = 2483022L
            )
        )
        assertFalse(
            VoxVersionComparator.isUpdateAvailable(
                currentVersion = "32.83-vox.14",
                targetVersion = "32.83-vox.14",
                channel = VoxUpdateChannel.STABLE,
                installedVersionCode = 2483022L,
                targetVersionCode = 2483022L
            )
        )
        // Legacy dot-prerelease check: .13.1 must not be treated as newer stable release
        assertFalse(
            VoxVersionComparator.isUpdateAvailable(
                currentVersion = "32.83-vox.13",
                targetVersion = "32.83-vox.13.1",
                channel = VoxUpdateChannel.STABLE,
                installedVersionCode = 2483021L,
                targetVersionCode = 2483022L
            )
        )
    }

    @Test
    fun preInstallValidator_rejectsHtmlStubAndZeroByteFile() {
        val context: Context = RuntimeEnvironment.getApplication()
        val tmpDir = File(context.cacheDir, "r159_neg_test").apply { mkdirs() }
        try {
            val zeroFile = File(tmpDir, "zero.apk").apply { writeBytes(ByteArray(0)) }
            val zeroRes = VoxOtaPreInstallValidator.validate(context, zeroFile)
            assertFalse(zeroRes.isValid)
            assertEquals(VoxOtaErrorCode.DOWNLOAD_INCOMPLETE, zeroRes.errorCode)

            val htmlFile = File(tmpDir, "err.apk").apply {
                writeText("<!DOCTYPE html><html><body>Rate limit exceeded</body></html>")
            }
            val htmlRes = VoxOtaPreInstallValidator.validate(context, htmlFile)
            assertFalse(htmlRes.isValid)
            assertEquals(VoxOtaErrorCode.INVALID_CONTENT, htmlRes.errorCode)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
