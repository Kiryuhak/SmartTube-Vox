package com.liskovsoft.smartyoutubetv2.common.vox.playback

import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.HttpDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.io.EOFException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class VoxPlayerRecoveryControllerR109Test {

    @Test
    fun pauseCancelsWatchdog_andBufferingWithPlayWhenReadyFalseDoesNotSchedule() {
        val sourceRefreshCount = AtomicInteger(0)
        val controller = VoxPlayerRecoveryController(
            actionHandler = object : VoxPlayerRecoveryController.PlayerRecoveryActionHandler {
                override fun onSourceRefreshRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {
                    sourceRefreshCount.incrementAndGet()
                }
                override fun onEngineSwitchRequested(nextEngine: Int, targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {}
                override fun onQualityFallbackRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long): Boolean = false
                override fun onRecoverySucceeded(gen: Long) {}
                override fun onRecoveryFailed(gen: Long, onRetry: Runnable) {}
                override fun showRecoveryOverlay(messageResId: Int) {}
                override fun hideRecoveryOverlay() {}
                override fun hideBufferingSpinner() {}
            }
        )

        controller.onPlaybackStart(1L, false, 1, "vid_pause")
        controller.onBufferingStarted(1000L, 1000L, false)
        ShadowLooper.idleMainLooper(15, TimeUnit.SECONDS)
        assertEquals("playWhenReady=false must not schedule stall watchdog", 0, sourceRefreshCount.get())

        controller.onBufferingStarted(1000L, 1000L, true)
        controller.onPaused()
        ShadowLooper.idleMainLooper(15, TimeUnit.SECONDS)
        assertEquals("onPaused() must cancel pending stall watchdog", 0, sourceRefreshCount.get())
    }

    @Test
    fun loopbackHttpErrors_403_429_503_truncation_areHandledWithinBoundedBudget() {
        val server = ServerSocket(0)
        val port = server.localPort
        val requestIndex = AtomicInteger(0)
        val serverThread = Thread {
            while (!server.isClosed) {
                try {
                    val sock = server.accept()
                    val ins = sock.getInputStream()
                    val reqBuf = ByteArray(1024)
                    ins.read(reqBuf)
                    val idx = requestIndex.incrementAndGet()
                    val out = sock.getOutputStream()
                    when (idx) {
                        1 -> out.write("HTTP/1.1 403 Forbidden\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                        2 -> out.write("HTTP/1.1 429 Too Many Requests\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                        3 -> out.write("HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                        else -> out.write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 10000\r\n\r\n0123456789abcdef".toByteArray(StandardCharsets.US_ASCII))
                    }
                    out.flush()
                    sock.shutdownOutput()
                    Thread.sleep(20)
                    sock.close()
                } catch (_: IOException) {
                    break
                }
            }
        }
        serverThread.isDaemon = true
        serverThread.start()

        try {
            val sourceRefreshCount = AtomicInteger(0)
            val engineSwitchCount = AtomicInteger(0)
            val failedCount = AtomicInteger(0)

            val controller = VoxPlayerRecoveryController(
                actionHandler = object : VoxPlayerRecoveryController.PlayerRecoveryActionHandler {
                    override fun onSourceRefreshRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {
                        sourceRefreshCount.incrementAndGet()
                    }
                    override fun onEngineSwitchRequested(nextEngine: Int, targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {
                        engineSwitchCount.incrementAndGet()
                    }
                    override fun onQualityFallbackRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long): Boolean = false
                    override fun onRecoverySucceeded(gen: Long) {}
                    override fun onRecoveryFailed(gen: Long, onRetry: Runnable) {
                        failedCount.incrementAndGet()
                    }
                    override fun showRecoveryOverlay(messageResId: Int) {}
                    override fun hideRecoveryOverlay() {}
                    override fun hideBufferingSpinner() {}
                }
            )

            controller.onPlaybackStart(10L, false, 1, "loopback_vid")

            for (i in 1..4) {
                val url = URL("http://127.0.0.1:$port/seg$i")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 2000
                conn.readTimeout = 2000
                val code = conn.responseCode
                val dataSpec = DataSpec(android.net.Uri.parse(url.toString()))
                val err: Throwable = if (code >= 400) {
                    HttpDataSource.InvalidResponseCodeException(code, emptyMap(), dataSpec)
                } else {
                    val buf = ByteArray(10000)
                    var total = 0
                    val ins = conn.inputStream
                    while (true) {
                        val r = ins.read(buf, total, buf.size - total)
                        if (r == -1) break
                        total += r
                    }
                    assertTrue("Expected truncated read < 10000", total < 10000)
                    HttpDataSource.HttpDataSourceException(
                        EOFException("Truncated at $total"),
                        dataSpec,
                        HttpDataSource.HttpDataSourceException.TYPE_READ
                    )
                }
                conn.disconnect()

                controller.handlePlayerError(err, 5000L, true)
                if (failedCount.get() == 0) {
                    controller.onPlaybackStart(10L, false, 1, "loopback_vid")
                }
            }

            assertEquals("Max 2 source refreshes within bounded budget", 2, sourceRefreshCount.get())
            assertEquals("Max 1 engine switch within bounded budget", 1, engineSwitchCount.get())
            assertEquals("Terminal FAILED reached on 4th error", 1, failedCount.get())
            assertFalse(
                "Further errors after FAILED must be rejected",
                controller.handlePlayerError(SocketTimeoutException("timeout"), 5000L, true)
            )
        } finally {
            server.close()
        }
    }

    @Test
    fun testLiveHttp429And503BoundedBackoffAndRetryAfter() {
        val sourceRefreshCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val scheduledDelays = mutableListOf<Long>()
        val pendingRunnables = mutableListOf<Runnable>()

        val scheduler = object : VoxPlayerRecoveryController.Scheduler {
            override fun postDelayed(runnable: Runnable, delayMs: Long) {
                scheduledDelays.add(delayMs)
                pendingRunnables.add(runnable)
            }
            override fun removeCallbacks(runnable: Runnable) {
                pendingRunnables.remove(runnable)
            }
            override fun removeCallbacksAndMessages(token: Any?) {
                pendingRunnables.clear()
            }
        }

        val handler = object : VoxPlayerRecoveryController.PlayerRecoveryActionHandler {
            override fun onSourceRefreshRequested(resumePosMs: Long, playWhenReady: Boolean, gen: Long) {
                sourceRefreshCount.incrementAndGet()
            }
            override fun onEngineSwitchRequested(nextEngine: Int, targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {}
            override fun onQualityFallbackRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long): Boolean = false
            override fun onRecoverySucceeded(gen: Long) {}
            override fun onRecoveryFailed(gen: Long, onRetry: Runnable) {
                failedCount.incrementAndGet()
            }
            override fun showRecoveryOverlay(messageResId: Int) {}
            override fun hideRecoveryOverlay() {}
            override fun hideBufferingSpinner() {}
        }

        val controller = VoxPlayerRecoveryController(handler, scheduler)
        controller.onPlaybackStart(100L, true, 1, "live_429_vid")

        val dataSpec = DataSpec(android.net.Uri.parse("https://example.com/live.m3u8"))
        val err429WithRetryAfter = HttpDataSource.InvalidResponseCodeException(
            429,
            mapOf("Retry-After" to listOf("5")),
            dataSpec
        )
        val err503 = HttpDataSource.InvalidResponseCodeException(503, emptyMap(), dataSpec)

        // 3 bounded retries allowed (429 Retry-After=5s, then 503 backoff 4s, then 503 backoff 8s)
        assertTrue(controller.handlePlayerError(err429WithRetryAfter, 60_000L, true))
        assertEquals(5_000L, scheduledDelays.last())
        pendingRunnables.removeAt(0).run()

        assertTrue(controller.handlePlayerError(err503, 60_000L, true))
        assertEquals(4_000L, scheduledDelays.last())
        pendingRunnables.removeAt(0).run()

        assertTrue(controller.handlePlayerError(err503, 60_000L, true))
        assertEquals(8_000L, scheduledDelays.last())
        pendingRunnables.removeAt(0).run()

        assertEquals(3, sourceRefreshCount.get())
        assertEquals(0, failedCount.get())

        // 4th 429/503 must hit terminal FAILED and NOT loop
        assertTrue(controller.handlePlayerError(err429WithRetryAfter, 60_000L, true))
        assertEquals(1, failedCount.get())
        assertEquals(VoxPlayerRecoveryState.FAILED, controller.getState())

        // Pause cancels pending 429 retry on a fresh live session
        controller.onPlaybackStart(101L, true, 1, "live_429_cancel")
        assertTrue(controller.handlePlayerError(err429WithRetryAfter, 10_000L, true))
        assertEquals(1, pendingRunnables.size)
        controller.onPaused()
        assertEquals(0, pendingRunnables.size)
    }

    @Test
    fun testLiveRecoveringSource_transitionsToVerifyingAndRecoveredOnSustainedProgress() {
        val succeededCount = AtomicInteger(0)
        val hideOverlayCount = AtomicInteger(0)
        val controller = VoxPlayerRecoveryController(
            actionHandler = object : VoxPlayerRecoveryController.PlayerRecoveryActionHandler {
                override fun onSourceRefreshRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {}
                override fun onEngineSwitchRequested(nextEngine: Int, targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {}
                override fun onQualityFallbackRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long): Boolean = false
                override fun onRecoverySucceeded(gen: Long) {
                    succeededCount.incrementAndGet()
                }
                override fun onRecoveryFailed(gen: Long, onRetry: Runnable) {}
                override fun showRecoveryOverlay(messageResId: Int) {}
                override fun hideRecoveryOverlay() {
                    hideOverlayCount.incrementAndGet()
                }
                override fun hideBufferingSpinner() {}
            }
        )

        controller.onPlaybackStart(200L, true, 1, "live_recover_vid")
        val dataSpec = DataSpec(android.net.Uri.parse("https://example.com/live.m3u8"))
        val err503 = HttpDataSource.InvalidResponseCodeException(503, emptyMap(), dataSpec)
        assertTrue(controller.handlePlayerError(err503, 10_000L, true))
        assertEquals(VoxPlayerRecoveryState.RECOVERING_SOURCE, controller.getState())

        // Live progress resumes -> must transition to RECOVERY_VERIFYING, then RECOVERED
        controller.onPlaybackProgress(10_500L, 15_000L)
        assertEquals(VoxPlayerRecoveryState.RECOVERY_VERIFYING, controller.getState())

        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
        controller.onPlaybackProgress(14_000L, 18_000L)
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
        assertEquals(VoxPlayerRecoveryState.RECOVERED, controller.getState())
        assertTrue(succeededCount.get() >= 1)
        assertTrue(hideOverlayCount.get() >= 1)
    }

    @Test
    fun testP0B_videoStallWithAudioProgress_triggersSingleRecovery_andAudioOnlyDoesNot() {
        val sourceRefreshCount = AtomicInteger(0)
        val controller = VoxPlayerRecoveryController(
            actionHandler = object : VoxPlayerRecoveryController.PlayerRecoveryActionHandler {
                override fun onSourceRefreshRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {
                    sourceRefreshCount.incrementAndGet()
                }
                override fun onEngineSwitchRequested(nextEngine: Int, targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {}
                override fun onQualityFallbackRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long): Boolean = false
                override fun onRecoverySucceeded(gen: Long) {}
                override fun onRecoveryFailed(gen: Long, onRetry: Runnable) {}
                override fun showRecoveryOverlay(messageResId: Int) {}
                override fun hideRecoveryOverlay() {}
                override fun hideBufferingSpinner() {}
            }
        )

        // 1. Negative control: audio-only (hasVideoTrack = false) advancing position must NOT trigger video stall recovery
        controller.onPlaybackStart(300L, false, 1, "audio_only_vid")
        controller.onPlaybackCheck(1_000L, 10_000L, true, true, 0L, false)
        ShadowLooper.idleMainLooper(12, TimeUnit.SECONDS)
        controller.onPlaybackCheck(13_000L, 25_000L, true, true, 0L, false)
        assertEquals("Audio-only must not trigger VIDEO_STALL_AUDIO_PROGRESS", 0, sourceRefreshCount.get())

        // 2. Video track present, position advances with audio clock, renderedVideoFrames stuck at 10 -> triggers recovery
        controller.onPlaybackStart(301L, false, 1, "video_stall_vid")
        controller.onPlaybackCheck(1_000L, 10_000L, true, true, 10L, true)
        ShadowLooper.idleMainLooper(12, TimeUnit.SECONDS)
        controller.onPlaybackCheck(13_000L, 25_000L, true, true, 10L, true)
        assertEquals("Frozen renderedVideoFrames with advancing position must trigger recovery", 1, sourceRefreshCount.get())
    }
}
