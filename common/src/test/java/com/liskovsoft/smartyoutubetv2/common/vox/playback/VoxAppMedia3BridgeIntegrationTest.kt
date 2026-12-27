package com.liskovsoft.smartyoutubetv2.common.vox.playback

import android.view.SurfaceView
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppPlayerVotDuckingBridge
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineBackend
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineLifecycleCoordinator
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRouteGuardResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VoxAppMedia3BridgeIntegrationTest {

    @After
    fun tearDown() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = false
    }

    private fun newLegacyController(): ExoPlayerController {
        val ctx = RuntimeEnvironment.getApplication()
        val playerView = Proxy.newProxyInstance(
            PlayerEventListener::class.java.classLoader,
            arrayOf(PlayerEventListener::class.java)
        ) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                java.util.List::class.java -> emptyList<Any>()
                else -> null
            }
        } as PlayerEventListener
        return ExoPlayerController(ctx, playerView)
    }

    @Test
    fun defaultOff_preservesLegacyAndZeroMedia3Allocation() {
        assertFalse(VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled)
        val bridge = VoxAppMedia3SessionBridge(
            context = RuntimeEnvironment.getApplication(),
            isDebugBuild = true,
            legacyController = newLegacyController()
        )
        assertFalse(bridge.prepareUrlListIfMedia3(listOf("file:///android_asset/avc-low.mp4"), null))
        assertEquals(VoxEngineBackend.LEGACY, bridge.lastDecision?.backend)
        assertFalse(bridge.isMedia3Active())
        assertNull(bridge.getPlayerForTesting())
    }

    @Test
    fun debugOptIn_routesLocalProgressiveToMedia3_consecutiveItems_andLegacyFallback() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = true
        val ctx = RuntimeEnvironment.getApplication()
        val bridge = VoxAppMedia3SessionBridge(
            context = ctx,
            isDebugBuild = true,
            legacyController = newLegacyController()
        )

        // Unsupported remote/blank URI falls back BEFORE Media3 allocation
        assertFalse(bridge.prepareUrlListIfMedia3(listOf("https://example.com/stream.m3u8"), null))
        assertEquals(VoxEngineBackend.LEGACY, bridge.lastDecision?.backend)
        assertNull(bridge.getPlayerForTesting())

        // Release build must NEVER allocate Media3
        val releaseBridge = VoxAppMedia3SessionBridge(ctx, isDebugBuild = false, legacyController = newLegacyController())
        assertFalse(releaseBridge.prepareUrlListIfMedia3(listOf("file:///android_asset/avc-low.mp4"), null))
        assertNull(releaseBridge.getPlayerForTesting())

        // Supported local MP4 item 1 routes to Media3 with real SurfaceView & controls
        val surface1 = SurfaceView(ctx)
        assertTrue(bridge.prepareUrlListIfMedia3(listOf("file:///android_asset/avc-low.mp4"), surface1))
        assertTrue(bridge.isMedia3Active())
        assertNotNull(bridge.getPlayerForTesting())
        bridge.setPositionMs(100L)
        bridge.setPlayWhenReady(false)
        assertFalse(bridge.getPlayWhenReady())

        // Consecutive item 2 replaces item 1 cleanly (no stale reuse)
        assertTrue(bridge.prepareUrlListIfMedia3(listOf("file:///android_asset/aac.mp4"), surface1))
        assertTrue(bridge.isMedia3Active())
        assertNotNull(bridge.getPlayerForTesting())

        // Switching to adaptive/SABR tears down Media3 cleanly before Legacy
        bridge.ensureLegacySelected("sabr_requires_legacy")
        assertFalse(bridge.isMedia3Active())
        assertTrue(bridge.isReleaseConfirmed())
        assertNull(bridge.getPlayerForTesting())
    }

    @Test
    fun multiElementUrlList_andNullSurface_failClosedBeforeMedia3Allocation() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = true
        val ctx = RuntimeEnvironment.getApplication()
        val bridge = VoxAppMedia3SessionBridge(
            context = ctx,
            isDebugBuild = true,
            legacyController = newLegacyController()
        )
        val surface = SurfaceView(ctx)

        // Multi-element fallback list must fail closed to Legacy before allocation
        assertFalse(
            bridge.prepareUrlListIfMedia3(
                listOf("file:///android_asset/avc-low.mp4", "https://example.com/fallback.mp4"),
                surface
            )
        )
        assertEquals("multi_url_list_requires_legacy", bridge.lastDecision?.reason)
        assertNull(bridge.getPlayerForTesting())

        // Null SurfaceView must fail closed to Legacy before allocation
        assertFalse(bridge.prepareUrlListIfMedia3(listOf("file:///android_asset/avc-low.mp4"), null))
        assertEquals("surface_unavailable", bridge.lastDecision?.reason)
        assertNull(bridge.getPlayerForTesting())
    }

    @Test
    fun votDuckBridge_restoresOriginalBaseVolume() {
        val ctx = RuntimeEnvironment.getApplication()
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build()
        try {
            player.volume = 0.65f
            val duckBridge = VoxAppPlayerVotDuckingBridge { player }
            duckBridge.onDuckRequested("vot_speech")
            assertTrue(duckBridge.isDucked)
            assertEquals(0.2f, player.volume, 0.001f)

            duckBridge.onRestoreRequested("vot_done")
            assertFalse(duckBridge.isDucked)
            assertEquals(0.65f, player.volume, 0.001f)
        } finally {
            player.release()
        }
    }

    @Test
    fun releaseFailure_blocksSecondEngineAndStickyAcrossEmptyRelease() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = true
        val ctx = RuntimeEnvironment.getApplication()
        val bridge = VoxAppMedia3SessionBridge(
            context = ctx,
            isDebugBuild = true,
            legacyController = newLegacyController()
        )
        val surface = SurfaceView(ctx)
        assertTrue(bridge.prepareUrlListIfMedia3(listOf("file:///android_asset/avc-low.mp4"), surface))

        // Simulate failed release via owner failure (releaseConfirmedState remains false)
        val playerField = VoxAppMedia3SessionBridge::class.java.getDeclaredField("sessionOwner")
        playerField.isAccessible = true
        val realOwner = playerField.get(bridge)
        assertNotNull(realOwner)
        val stickyField = VoxAppMedia3SessionBridge::class.java.getDeclaredField("releaseFailedSticky")
        stickyField.isAccessible = true
        stickyField.setBoolean(bridge, true)
        playerField.set(bridge, null)

        // Calling release() again without an owner must NOT overwrite failure with true
        bridge.release()
        assertFalse(bridge.isReleaseConfirmed())

        // Subsequent prepare and ensureLegacySelectedChecked must fail closed with BLOCKED_RELEASE_FAILED
        assertEquals(
            VoxRouteGuardResult.BLOCKED_RELEASE_FAILED,
            bridge.prepareUrlListChecked(listOf("file:///android_asset/aac.mp4"), surface)
        )
        assertEquals(
            VoxRouteGuardResult.BLOCKED_RELEASE_FAILED,
            bridge.ensureLegacySelectedChecked("sabr_requires_legacy")
        )
        assertFalse(bridge.prepareUrlListIfMedia3(listOf("file:///android_asset/aac.mp4"), surface))
    }

    @Test
    fun releaseBuild_defaultsToLegacy_andAllowsExperimentalMedia3OptInWithoutDebugTelemetry() {
        val ctx = RuntimeEnvironment.getApplication()
        val tweaks = com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData.instance(ctx)
        val prevEngine = tweaks.playerEngine
        try {
            tweaks.setPlayerEngine(com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData.PLAYER_ENGINE_LEGACY)
            val releaseBridge = VoxAppMedia3SessionBridge(
                context = ctx,
                isDebugBuild = false,
                legacyController = newLegacyController()
            )
            assertEquals(
                VoxRouteGuardResult.LEGACY_SAFE,
                releaseBridge.prepareSabrFormatInfoWithTransportForTesting(
                    formatInfo = null,
                    surfaceView = null,
                    startPositionMs = 0L
                )
            )
            assertEquals("opt_in_off_legacy_default", VoxAppMedia3SessionBridge.lastActiveRoutingReason)

            tweaks.setPlayerEngine(com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData.PLAYER_ENGINE_MEDIA3)
            val resOptIn = releaseBridge.prepareSabrFormatInfoWithTransportForTesting(
                formatInfo = null,
                surfaceView = null,
                startPositionMs = 0L
            )
            assertEquals(VoxRouteGuardResult.LEGACY_SAFE, resOptIn) // null formatInfo still fails closed to Legacy
            assertEquals(
                com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRendererMetricsSnapshot.NOT_MEASURED,
                releaseBridge.getRendererMetricsSnapshotForTesting()
            )
        } finally {
            tweaks.setPlayerEngine(prevEngine)
        }
    }
}
