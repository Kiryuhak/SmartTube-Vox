package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * VOX12-R122 G2 Public OTA Redirect & Security Hardening Tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class Vox12PublicRedirectR122Test {

    private lateinit var context: Context
    private lateinit var serverSocket: ServerSocket
    private var port: Int = 0
    @Volatile
    private var running = true

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        port = serverSocket.localPort
        thread(isDaemon = true) {
            while (running) {
                try {
                    val sock = serverSocket.accept()
                    sock.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        val reqLine = reader.readLine() ?: ""
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrNull(1) ?: "/"
                        val resp = when (path) {
                            "/loopA" -> "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/loopB\r\nConnection: close\r\n\r\n"
                            "/loopB" -> "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/loopA\r\nConnection: close\r\n\r\n"
                            "/emptyLoc" -> "HTTP/1.1 302 Found\r\nConnection: close\r\n\r\n"
                            "/rel1" -> "HTTP/1.1 302 Found\r\nLocation: /final\r\nConnection: close\r\n\r\n"
                            "/final" -> {
                                val body = "{\"ok\":true}"
                                "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                            }
                            "/evilHop" -> "HTTP/1.1 302 Found\r\nLocation: https://evil.example.com/payload.json\r\nConnection: close\r\n\r\n"
                            else -> "HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n"
                        }
                        s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                        s.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }
    }

    @After
    fun tearDown() {
        running = false
        try {
            serverSocket.close()
        } catch (_: Exception) {
        }
    }

    @Test
    fun testOfficialGitHubReleaseAssetsHost_accepted() {
        assertTrue(
            VoxOtaReleaseParser.isTrustedDownloadUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/1362525423/c690800b-0aac-403b-802a-225e8350d5d7?rscd=attachment"
            )
        )
        assertTrue(VoxOtaReleaseParser.isTrustedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/123/app.apk"))
        assertTrue(VoxOtaReleaseParser.isTrustedDownloadUrl("https://raw.githubusercontent.com/Kiryuhak/SmartTube-Vox/main/stable.json"))
        assertTrue(VoxOtaReleaseParser.isTrustedDownloadUrl("https://github.com/Kiryuhak/SmartTube-Vox/releases/latest/download/smarttube_vox.json"))
        assertTrue(VoxOtaReleaseParser.isTrustedDownloadUrl("https://api.github.com/repos/Kiryuhak/SmartTube-Vox/releases/latest"))
    }

    @Test
    fun testUntrustedUserContentAndWildcardSubdomains_rejected() {
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://gist.githubusercontent.com/evil/payload.apk"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://user-images.githubusercontent.com/1/a.apk"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://camo.githubusercontent.com/abc"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://evil.githubusercontent.com/app.apk"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://gist.github.com/evil/file"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://github.com./Kiryuhak/SmartTube-Vox"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://@github.com/Kiryuhak/SmartTube-Vox"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://10.0.0.1/app.apk"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://169.254.169.254/latest"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl("https://[::1]/app.apk"))
        assertFalse(VoxOtaReleaseParser.isTrustedDownloadUrl(""))
    }

    @Test
    fun testHttpRedirectLoop_and_EmptyLocation_and_UntrustedHop() {
        val mgr = VoxOtaUpdateManager(context)
        val m = VoxOtaUpdateManager::class.java.getDeclaredMethod("downloadString", String::class.java)
        m.isAccessible = true

        val ok = m.invoke(mgr, "http://127.0.0.1:$port/rel1") as String
        assertEquals("{\"ok\":true}", ok)

        try {
            m.invoke(mgr, "http://127.0.0.1:$port/loopA")
            fail("Expected redirect loop failure")
        } catch (e: Exception) {
            val cause = e.cause as? VoxOtaException
            assertNotNull(cause)
            assertEquals(VoxOtaErrorCode.NETWORK_ERROR, cause!!.code)
            assertTrue(cause.message!!.contains("Redirect loop", ignoreCase = true))
        }

        try {
            m.invoke(mgr, "http://127.0.0.1:$port/emptyLoc")
            fail("Expected empty location failure")
        } catch (e: Exception) {
            val cause = e.cause as? VoxOtaException
            assertNotNull(cause)
            assertEquals(VoxOtaErrorCode.NETWORK_ERROR, cause!!.code)
        }

        try {
            m.invoke(mgr, "http://127.0.0.1:$port/evilHop")
            fail("Expected untrusted redirect failure")
        } catch (e: Exception) {
            val cause = e.cause as? VoxOtaException
            assertNotNull(cause)
            assertEquals(VoxOtaErrorCode.INVALID_METADATA, cause!!.code)
        }
    }

    @Test
    fun testNoDowngrade_whenPublicFeedHas2461014_andInstalledIs2483016() {
        val legacyJson = """
            {
              "32.71-vox.11": {
                "versionCode": 2461014,
                "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/32.71-vox.11/SmartTube_vot_32.71-vox.11_universal.apk"
              }
            }
        """.trimIndent()
        val release = VoxOtaReleaseParser.parseRelease(
            legacyJson,
            VoxUpdateChannel.STABLE,
            "32.83-vox.12-beta.16",
            2483016L
        )
        assertFalse(
            "Should not offer 2461014 downgrade when installed is 2483016",
            VoxVersionComparator.isUpdateAvailable(
                "32.83-vox.12-beta.16",
                release.versionName,
                VoxUpdateChannel.STABLE,
                2483016L,
                release.versionCode
            )
        )
    }
}
