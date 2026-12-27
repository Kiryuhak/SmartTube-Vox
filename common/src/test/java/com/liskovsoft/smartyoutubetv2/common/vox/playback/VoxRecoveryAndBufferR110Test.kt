package com.liskovsoft.smartyoutubetv2.common.vox.playback

import android.content.Context
import android.os.Looper
import com.google.android.exoplayer2.ExoPlayerFactory
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import com.liskovsoft.smartyoutubetv2.common.vox.capability.VoxPerformanceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class VoxRecoveryAndBufferR110Test {

    @Test
    fun recoveryController_preservesNullVideoIdAcrossMultipleReloads_andPreservesNetworkFailureReason() {
        val lastFailedReason = AtomicReference<String>("")
        val handler = object : VoxPlayerRecoveryController.PlayerRecoveryActionHandler {
            override fun onSourceRefreshRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {}
            override fun onEngineSwitchRequested(nextEngine: Int, targetPositionMs: Long, playWhenReady: Boolean, gen: Long) {}
            override fun onQualityFallbackRequested(targetPositionMs: Long, playWhenReady: Boolean, gen: Long): Boolean = false
            override fun onRecoverySucceeded(gen: Long) {}
            override fun onRecoveryFailed(gen: Long, onRetry: Runnable) {}
            override fun onRecoveryFailed(gen: Long, failureReason: String, onRetry: Runnable) {
                lastFailedReason.set(failureReason)
            }
            override fun showRecoveryOverlay(messageResId: Int) {}
            override fun hideRecoveryOverlay() {}
            override fun hideBufferingSpinner() {}
        }
        val controller = VoxPlayerRecoveryController(handler, Looper.getMainLooper())
        controller.onPlaybackStart(1L, false, 0, null)
        // First error triggers source refresh 1
        controller.handlePlayerError(RuntimeException("HTTP 403 Forbidden"), 10_000L, true)
        // First internal reload with null videoId
        controller.onPlaybackStart(2L, false, 0, null)
        // Second error triggers source refresh 2
        controller.handlePlayerError(RuntimeException("HTTP 403 Forbidden"), 10_000L, true)
        // Second internal reload with null videoId (must NOT reset recovery budget!)
        controller.onPlaybackStart(3L, false, 0, null)
        // Third error triggers engine switch
        controller.handlePlayerError(RuntimeException("HTTP 403 Forbidden"), 10_000L, true)
        // Fourth error exhausts budget
        controller.handlePlayerError(RuntimeException("HTTP 403 Forbidden"), 10_000L, true)

        assertEquals(VoxPlayerRecoveryState.FAILED, controller.getState())
        assertTrue(
            "Failure reason must preserve underlying network error classification, got: ${lastFailedReason.get()}",
            lastFailedReason.get().contains("HTTP") || lastFailedReason.get().contains("403")
        )
    }

    @Test
    fun bufferPolicy_resolveAdaptive_capsBasicAndLowRamDevices_andPreventsIntOverflow() {
        val basic4k = VoxPlaybackBufferPolicy.resolveAdaptive(
            tier = VoxPerformanceTier.BASIC,
            ramBytes = 1024L * 1024 * 1024,
            isLive = false,
            isLocal = false,
            videoHeight = 2160,
            bitrate = 45_000_000L,
            rebufferCount = 2
        )
        assertTrue("BASIC 4K must stay capped <= 32MB, got ${basic4k.targetBufferBytes}", basic4k.targetBufferBytes <= 32 * 1024 * 1024)

        val extremeBitrate = VoxPlaybackBufferPolicy.resolveAdaptive(
            tier = VoxPerformanceTier.STANDARD,
            ramBytes = 4L * 1024 * 1024 * 1024,
            isLive = false,
            isLocal = false,
            videoHeight = 2160,
            bitrate = 1_000_000_000L,
            rebufferCount = 0
        )
        assertEquals(96 * 1024 * 1024, extremeBitrate.targetBufferBytes)
    }

    @Test
    fun exoPlayerController_setPositionMs_ignoresOutOfRangeSeekWithoutMutatingPendingPos() {
        val context: Context = RuntimeEnvironment.getApplication()
        val listener = Proxy.newProxyInstance(
            PlayerEventListener::class.java.classLoader,
            arrayOf(PlayerEventListener::class.java)
        ) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                else -> null
            }
        } as PlayerEventListener

        val controller = ExoPlayerController(context, listener)
        val player = ExoPlayerFactory.newSimpleInstance(context)
        try {
            val playerField = ExoPlayerController::class.java.getDeclaredField("mPlayer")
            playerField.isAccessible = true
            playerField.set(controller, player)

            val video = Video()
            video.videoId = "vod_bounds_test"
            video.durationMs = 60_000L
            video.pendingPosMs = 5_000L
            controller.setVideo(video)

            controller.setPositionMs(120_000L)
            assertEquals("Out-of-range seek must not overwrite pendingPosMs", 5_000L, video.pendingPosMs)
        } finally {
            player.release()
        }
    }
}
