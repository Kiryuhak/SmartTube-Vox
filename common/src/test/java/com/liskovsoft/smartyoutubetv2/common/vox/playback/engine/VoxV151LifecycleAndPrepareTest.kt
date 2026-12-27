package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import android.view.SurfaceView
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.liskovsoft.sharedutils.prefs.GlobalPreferences
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData
import com.newtube.sabr.SabrFixtures
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxMedia3SabrMediaSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CancellationException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class VoxV151LifecycleAndPrepareTest {

    private lateinit var context: Context
    private lateinit var tweaks: PlayerTweaksData
    private var prevEngine: Int = PlayerTweaksData.PLAYER_ENGINE_LEGACY
    private var prevSeam: Boolean = false
    private var activeBridge: VoxAppMedia3SessionBridge? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        GlobalPreferences.instance(context)
        tweaks = PlayerTweaksData.instance(context)
        prevEngine = tweaks.playerEngine
        prevSeam = VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_LEGACY)
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = false
        VoxAppMedia3SessionBridge.lastPrepareFailureDetail = "none"
    }

    @After
    fun tearDown() {
        activeBridge?.release()
        activeBridge = null
        tweaks.setPlayerEngine(prevEngine)
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = prevSeam
        VoxAppMedia3SessionBridge.lastPrepareFailureDetail = "none"
    }

    @Test
    fun `matrixA prepare failure records sanitized stage and throwable class without opaque unknown`() {
        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)

        val res = bridge.prepareSabrVodChecked(
            mediaUri = "https://rr1---sn-test.googlevideo.com/videoplayback",
            sabrSourceFactory = { throw IllegalStateException("sensitive_url_must_not_leak") },
            surfaceView = SurfaceView(context),
            startPositionMs = 0L
        )

        assertEquals(VoxRouteGuardResult.BLOCKED_POLICY_DENIED, res)
        assertFalse(bridge.isMedia3Active())
        assertTrue(bridge.isReleaseConfirmed())
        assertTrue(
            "Expected sanitized stage+throwable detail, got ${VoxAppMedia3SessionBridge.lastPrepareFailureDetail}",
            VoxAppMedia3SessionBridge.lastPrepareFailureDetail.contains("IllegalStateException")
        )
        assertFalse(VoxAppMedia3SessionBridge.lastPrepareFailureDetail.contains("sensitive_url_must_not_leak"))
    }

    @Test
    fun `matrixA cancellation during prepare is classified as cancelled_sabr_prepare`() {
        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)

        val res = bridge.prepareSabrVodChecked(
            mediaUri = "https://rr1---sn-test.googlevideo.com/videoplayback",
            sabrSourceFactory = { throw CancellationException("user_cancelled") },
            surfaceView = SurfaceView(context),
            startPositionMs = 0L
        )

        assertEquals(VoxRouteGuardResult.LEGACY_SAFE, res)
        assertEquals("cancelled_sabr_prepare", VoxAppMedia3SessionBridge.lastActiveRoutingReason)
        assertFalse(bridge.isMedia3Active())
        assertTrue(bridge.isReleaseConfirmed())
    }

    @Test
    fun `matrixB valid offline SABR VOD reaches MEDIA3_HANDLED and resets failure detail`() {
        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)

        val fixture = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false)
        val bwMeter = DefaultBandwidthMeter.Builder(context).build()
        val res = bridge.prepareSabrVodChecked(
            mediaUri = fixture.info.endpoint.toString(),
            sabrSourceFactory = { VoxMedia3SabrMediaSource(fixture.info, fixture, bwMeter, null) },
            surfaceView = SurfaceView(context),
            startPositionMs = 1000L
        )

        assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, res)
        assertTrue(bridge.isMedia3Active())
        assertEquals(VoxEngineBackend.MEDIA3, bridge.activeBackend)
        assertEquals("none", VoxAppMedia3SessionBridge.lastPrepareFailureDetail)
    }

    @Test
    fun `matrixC recoverable decoder init failure invokes fallback and keeps release confirmed`() {
        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)

        val res = bridge.prepareSabrVodChecked(
            mediaUri = "https://rr1---sn-test.googlevideo.com/videoplayback",
            sabrSourceFactory = {
                throw PlaybackException(
                    "decoder_init_recoverable",
                    null,
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                )
            },
            surfaceView = SurfaceView(context),
            startPositionMs = 0L
        )

        assertEquals(VoxRouteGuardResult.LEGACY_SAFE, res)
        assertEquals("recoverable_sabr_prepare_failed", VoxAppMedia3SessionBridge.lastActiveRoutingReason)
        assertTrue(bridge.isReleaseConfirmed())
        assertFalse(bridge.isMedia3Active())
    }

    @Test
    fun `matrixD release is idempotent and reopen after failure succeeds`() {
        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)

        // First prepare fails
        val failRes = bridge.prepareSabrVodChecked(
            mediaUri = "https://rr1---sn-test.googlevideo.com/videoplayback",
            sabrSourceFactory = { throw IllegalArgumentException("bad_source") },
            surfaceView = SurfaceView(context)
        )
        assertEquals(VoxRouteGuardResult.BLOCKED_POLICY_DENIED, failRes)
        bridge.release()
        bridge.release() // idempotent double release
        assertTrue(bridge.isReleaseConfirmed())

        // Reopen with valid SABR fixture succeeds
        val fixture = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false)
        val bwMeter = DefaultBandwidthMeter.Builder(context).build()
        val okRes = bridge.prepareSabrVodChecked(
            mediaUri = fixture.info.endpoint.toString(),
            sabrSourceFactory = { VoxMedia3SabrMediaSource(fixture.info, fixture, bwMeter, null) },
            surfaceView = SurfaceView(context)
        )
        assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, okRes)
        assertTrue(bridge.isMedia3Active())
    }

    @Test
    fun `matrixE legacy default stays LEGACY_SAFE without touching Media3`() {
        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_LEGACY)

        val res = bridge.prepareSabrVodChecked(
            mediaUri = "https://rr1---sn-test.googlevideo.com/videoplayback",
            sabrSourceFactory = { throw AssertionError("must not invoke factory when legacy default") },
            surfaceView = SurfaceView(context)
        )
        assertEquals(VoxRouteGuardResult.LEGACY_SAFE, res)
        assertEquals("opt_in_off_legacy_default", VoxAppMedia3SessionBridge.lastActiveRoutingReason)
        assertFalse(bridge.isMedia3Active())
    }
}
