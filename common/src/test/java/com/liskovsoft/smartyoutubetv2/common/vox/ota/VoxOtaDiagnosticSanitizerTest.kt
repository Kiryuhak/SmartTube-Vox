package com.liskovsoft.smartyoutubetv2.common.vox.ota

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class VoxOtaDiagnosticSanitizerTest {
    @Test
    fun formatSafeDownloadError_redactsSensitiveMessagesAndDisablesInRelease() {
        val inner = SecurityException("Bearer SUPER_SECRET_TOKEN_999 at /data/user/0/pkg/cache")
        val outer = IOException("GET https://private.example.com/ota.apk?token=ABC123 failed", inner)

        assertNull("Release build must suppress diagnostic download error string",
            VoxOtaUpdateManager.formatSafeDownloadError(outer, isDebugBuild = false))

        val safe = VoxOtaUpdateManager.formatSafeDownloadError(
            outer,
            isDebugBuild = true,
            phase = "READ",
            readBytes = 1024L,
            totalBytes = 4096L,
            encoding = "identity"
        )
        assertNotNull(safe)
        assertTrue(safe!!.contains("phase=READ"))
        assertTrue(safe.contains("exc=java.io.IOException"))
        assertTrue(safe.contains("cause=java.lang.SecurityException"))
        assertTrue(safe.contains("read=1024/4096"))
        assertTrue(safe.contains("enc=identity"))
        assertTrue(safe.contains("rootAt=["))
        assertFalse(safe.contains("https://"))
        assertFalse(safe.contains("ABC123"))
        assertFalse(safe.contains("Bearer"))
        assertFalse(safe.contains("SUPER_SECRET_TOKEN_999"))
        assertFalse(safe.contains("/data/user/0"))
    }
}
