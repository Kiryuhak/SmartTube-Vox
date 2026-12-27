package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VoxM1LoopbackContractTest {

    private var prevSeamEnabled: Boolean = false

    @Before
    fun setUp() {
        prevSeamEnabled = VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = true
    }

    @After
    fun tearDown() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = prevSeamEnabled
    }

    @Test
    fun `allowlisted loopback progressive and adaptive route to MEDIA3 only when flag enabled`() {
        val mp4 = VoxHybridEngineRouter.evaluatePrePrepareRoute(
            VoxRoutingRequest(
                mediaUri = "http://127.0.0.1:18080/fixture.mp4",
                isLocal = false,
                allowIsolatedLoopbackFixture = true
            )
        )
        assertEquals(VoxEngineBackend.MEDIA3, mp4.backend)
        assertTrue(mp4.reason.startsWith("ELIGIBLE_LOOPBACK_M1_"))

        val dash = VoxHybridEngineRouter.evaluatePrePrepareRoute(
            VoxRoutingRequest(
                mediaUri = "http://localhost:18081/manifest.mpd",
                isLocal = false,
                allowIsolatedLoopbackFixture = true
            )
        )
        assertEquals(VoxEngineBackend.MEDIA3, dash.backend)
        assertEquals("ELIGIBLE_LOOPBACK_M1_DASH", dash.reason)

        val defaultOff = VoxHybridEngineRouter.evaluatePrePrepareRoute(
            VoxRoutingRequest(
                mediaUri = "http://127.0.0.1:18080/fixture.mp4",
                isLocal = false,
                allowIsolatedLoopbackFixture = false
            )
        )
        assertEquals(VoxEngineBackend.LEGACY, defaultOff.backend)
    }

    @Test
    fun `rejects non-loopback userInfo missing port drm and live even with flag enabled`() {
        assertFalse(VoxHybridEngineRouter.isAllowlistedLoopbackUri("http://192.168.1.50:8080/a.mp4"))
        assertFalse(VoxHybridEngineRouter.isAllowlistedLoopbackUri("https://127.0.0.1:8080/a.mp4"))
        assertFalse(VoxHybridEngineRouter.isAllowlistedLoopbackUri("http://user:pass@127.0.0.1:8080/a.mp4"))
        assertFalse(VoxHybridEngineRouter.isAllowlistedLoopbackUri("http://127.0.0.1/a.mp4"))
        assertFalse(VoxHybridEngineRouter.validateLoopbackRedirect("https://youtube.com/watch?v=1"))
        assertTrue(VoxHybridEngineRouter.validateLoopbackRedirect("http://127.0.0.1:18080/seg1.m4s"))

        val drm = VoxHybridEngineRouter.evaluatePrePrepareRoute(
            VoxRoutingRequest(
                mediaUri = "http://127.0.0.1:18080/fixture.mp4",
                isProtected = true,
                allowIsolatedLoopbackFixture = true
            )
        )
        assertEquals(VoxEngineBackend.LEGACY, drm.backend)

        val live = VoxHybridEngineRouter.evaluatePrePrepareRoute(
            VoxRoutingRequest(
                mediaUri = "http://127.0.0.1:18080/live.m3u8",
                isLiveOrDvr = true,
                allowIsolatedLoopbackFixture = true
            )
        )
        assertEquals(VoxEngineBackend.LEGACY, live.backend)
    }
}
