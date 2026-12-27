package com.liskovsoft.smartyoutubetv2.common.vox.ota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.URI

class Vox12RedirectSecurityR11Test {

    @Test
    fun testInitialHttpUrl_rejected() {
        assertFalse(
            "External plain HTTP URL must be rejected",
            VoxOtaReleaseParser.isTrustedDownloadUrl("http://github.com/app.apk")
        )
    }

    @Test
    fun testUntrustedDomain_rejected() {
        assertFalse(
            "Untrusted third-party domain must be rejected",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://evil-mirror.com/app.apk")
        )
        assertFalse(
            "Phishing domain ending in github.com.evil.com must be rejected",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://github.com.evil.com/app.apk")
        )
        assertFalse(
            "Sibling domain without dot must be rejected",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://notgithub.com/app.apk")
        )
    }

    @Test
    fun testUserInfoInUrl_rejected() {
        assertFalse(
            "URL with embedded userinfo/credentials must be rejected",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://admin:secret@github.com/app.apk")
        )
        assertFalse(
            "URL with user token prefix must be rejected",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://token@objects.githubusercontent.com/asset.apk")
        )
    }

    @Test
    fun testNonStandardPort_rejected() {
        assertFalse(
            "Non-standard port 8443 on external host must be rejected",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://github.com:8443/app.apk")
        )
        assertFalse(
            "Non-standard port 8080 on objects.githubusercontent.com must be rejected",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://objects.githubusercontent.com:8080/asset.apk")
        )
    }

    @Test
    fun testStandardPort443_accepted() {
        assertTrue(
            "Standard port 443 on github.com must be accepted",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://github.com:443/releases/download/v12/app.apk")
        )
        assertTrue(
            "Default port (-1) on github.com must be accepted",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://github.com/releases/download/v12/app.apk")
        )
    }

    @Test
    fun testLoopbackLocalhost_allowedForTests() {
        assertTrue(
            "Localhost HTTP allowed with ephemeral port for unit test mock servers",
            VoxOtaReleaseParser.isTrustedDownloadUrl("http://localhost:54321/mock.apk")
        )
        assertTrue(
            "Localhost HTTPS allowed with ephemeral port for unit test mock servers",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://127.0.0.1:54322/mock.apk")
        )
    }

    @Test
    fun testOfficialGitHubCdnChain_accepted() {
        assertTrue(
            "Official github.com release URL must be accepted",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.75-vox.12/SmartTube.apk")
        )
        assertTrue(
            "Official objects.githubusercontent.com asset URL must be accepted",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset-2e65be/12345/abc?response-content-disposition=attachment")
        )
        assertTrue(
            "Official raw.githubusercontent.com manifest URL must be accepted",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://raw.githubusercontent.com/Kiryuhak/SmartTube-Vox/main/manifest.json")
        )
        assertTrue(
            "Official releases.github.com subdomain URL must be accepted",
            VoxOtaReleaseParser.isTrustedDownloadUrl("https://releases.github.com/download/asset.apk")
        )
    }
}
