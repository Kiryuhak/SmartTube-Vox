package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VoxMedia3SeekAndReleaseTest {
    private fun newLegacyController(ctx: Context): ExoPlayerController {
        val listener = Proxy.newProxyInstance(
            PlayerEventListener::class.java.classLoader,
            arrayOf(PlayerEventListener::class.java)
        ) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                List::class.java -> emptyList<Any>()
                else -> null
            }
        } as PlayerEventListener
        return ExoPlayerController(ctx, listener)
    }

    @Test
    fun releaseUpdatesDebugSnapshotAndBlocksPostReleaseSeek() {
        val ctx = RuntimeEnvironment.getApplication()
        val bridge = VoxAppMedia3SessionBridge(ctx, isDebugBuild = true, legacyController = newLegacyController(ctx))
        bridge.release()
        assertTrue(bridge.isReleaseConfirmed())
        assertFalse(bridge.isMedia3Active())
        bridge.setPositionMs(12_000L)
        assertEquals(0L, bridge.getPositionMs())
    }

    @Test
    fun noOwnerReleaseDoesNotOverwriteCompletedMedia3Snapshot() {
        val ctx = RuntimeEnvironment.getApplication()
        VoxAppMedia3SessionBridge.lastReleasedGen = 7L
        VoxAppMedia3SessionBridge.lastReleasedBackend = "MEDIA3"
        VoxAppMedia3SessionBridge.lastReleaseOutcome = "CONFIRMED"
        val bridge = VoxAppMedia3SessionBridge(ctx, isDebugBuild = true, legacyController = newLegacyController(ctx))
        bridge.release()
        assertTrue(bridge.isReleaseConfirmed())
        assertEquals(7L, VoxAppMedia3SessionBridge.lastReleasedGen)
        assertEquals("MEDIA3", VoxAppMedia3SessionBridge.lastReleasedBackend)
        assertEquals("CONFIRMED", VoxAppMedia3SessionBridge.lastReleaseOutcome)
    }
}
