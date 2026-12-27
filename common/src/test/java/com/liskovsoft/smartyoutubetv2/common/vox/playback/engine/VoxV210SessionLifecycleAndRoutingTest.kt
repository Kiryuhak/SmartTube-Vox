package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import android.view.SurfaceView
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.liskovsoft.sharedutils.prefs.GlobalPreferences
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxSabrTransportPolicy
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
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class VoxV210SessionLifecycleAndRoutingTest {

    private lateinit var context: Context
    private lateinit var tweaks: PlayerTweaksData
    private var prevEngine: Int = PlayerTweaksData.PLAYER_ENGINE_LEGACY
    private var prevTransport: Int = PlayerTweaksData.VIDEO_TRANSPORT_AUTO
    private val bridges = mutableListOf<VoxAppMedia3SessionBridge>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        GlobalPreferences.instance(context)
        tweaks = PlayerTweaksData.instance(context)
        prevEngine = tweaks.playerEngine
        prevTransport = tweaks.videoTransportPreference
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)
        tweaks.setVideoTransportPreference(PlayerTweaksData.VIDEO_TRANSPORT_SABR)
    }

    @After
    fun tearDown() {
        bridges.forEach { it.retireSession() }
        bridges.clear()
        tweaks.setPlayerEngine(prevEngine)
        tweaks.setVideoTransportPreference(prevTransport)
    }

    private fun newBridge(): VoxAppMedia3SessionBridge =
        VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null)).also { bridges.add(it) }

    private inline fun <reified T> stub(crossinline handler: (String) -> Any?): T =
        Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java)
        ) { _, method, _ ->
            handler(method.name) ?: when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                else -> null
            }
        } as T

    private fun sabrFormatInfo(videoId: String = "aircAruvnKk"): MediaItemFormatInfo {
        val clientInfo: com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo.ClientInfo = stub { name ->
            when (name) {
                "getClientName" -> "WEB"
                "getClientVersion" -> "2.20250101.00.00"
                "getOsName" -> "Android"
                else -> null
            }
        }
        val videoFmt: MediaFormat = stub { name ->
            when (name) {
                "getFormatType" -> MediaFormat.FORMAT_TYPE_SABR
                "getITag" -> "137"
                "getMimeType" -> "video/mp4; codecs=\"avc1.640028\""
                "getBitrate" -> "2500000"
                "getLmt" -> "1700000000000000"
                "getWidth" -> 1920
                "getHeight" -> 1080
                "getFps" -> "30"
                else -> null
            }
        }
        val audioFmt: MediaFormat = stub { name ->
            when (name) {
                "getFormatType" -> MediaFormat.FORMAT_TYPE_SABR
                "getITag" -> "140"
                "getMimeType" -> "audio/mp4; codecs=\"mp4a.40.2\""
                "getBitrate" -> "128000"
                "getLmt" -> "1700000000000000"
                else -> null
            }
        }
        return stub { name ->
            when (name) {
                "getVideoId" -> videoId
                "isLive", "isLiveContent" -> false
                "containsSabrFormats" -> true
                "getLengthSeconds" -> "1152"
                "getServerAbrStreamingUrl" -> "https://rr1---sn-test.googlevideo.com/videoplayback?id=$videoId"
                "getVideoPlaybackUstreamerConfig" -> "AA=="
                "getClientInfo" -> clientInfo
                "getAdaptiveFormats" -> listOf(videoFmt, audioFmt)
                "getSubtitles" -> emptyList<Any>()
                else -> null
            }
        }
    }

    @Test
    fun `new bridge session updates telemetry even when routeGen is smaller than retired session`() {
        val bridge1 = newBridge()
        VoxAppMedia3SessionBridge.recordInitialRouteTelemetry(
            gen = 5L,
            requested = VoxEngineBackend.MEDIA3,
            active = VoxEngineBackend.MEDIA3,
            reason = "ELIGIBLE_AUTHORIZED_SABR_VOD_MEDIA3",
            featureFlags = "vot=false,vb=false,sub=false",
            sabrTrackCount = 2,
            subtitleAvailCount = 0,
            sessionId = bridge1.bridgeSessionId
        )
        bridge1.retireSession()

        val bridge2 = newBridge()
        assertTrue(bridge2.bridgeSessionId > bridge1.bridgeSessionId)
        bridge2.recordDirectLegacyRoute("dash_requires_legacy")

        assertEquals(bridge2.bridgeSessionId, VoxAppMedia3SessionBridge.lastInitialSessionId)
        assertEquals(1L, VoxAppMedia3SessionBridge.lastInitialRouteGen)
        assertEquals("LEGACY", VoxAppMedia3SessionBridge.lastInitialActiveBackend)
        assertEquals("dash_requires_legacy", VoxAppMedia3SessionBridge.lastInitialRoutingReason)
    }

    @Test
    fun `late callback and stale telemetry from retired session are rejected`() {
        val bridge1 = newBridge()
        val bridge2 = newBridge()

        bridge2.recordDirectLegacyRoute("sabr_requires_legacy")
        val sid2 = VoxAppMedia3SessionBridge.lastInitialSessionId
        assertEquals(bridge2.bridgeSessionId, sid2)

        // Late telemetry from older sessionId must be ignored
        VoxAppMedia3SessionBridge.recordInitialRouteTelemetry(
            gen = 99L,
            requested = VoxEngineBackend.MEDIA3,
            active = VoxEngineBackend.MEDIA3,
            reason = "STALE_OLD_SESSION_REASON",
            featureFlags = "vot=false,vb=false,sub=false",
            sabrTrackCount = 1,
            subtitleAvailCount = 0,
            sessionId = bridge1.bridgeSessionId
        )
        assertEquals(bridge2.bridgeSessionId, VoxAppMedia3SessionBridge.lastInitialSessionId)
        assertEquals("sabr_requires_legacy", VoxAppMedia3SessionBridge.lastInitialRoutingReason)

        // Late post-prepare error on retired/superseded sessionId must be rejected
        bridge1.retireSession()
        val fallbackTriggered = bridge1.handlePostPrepareError(
            IllegalStateException("surface_unavailable"),
            expectedGeneration = 1L
        )
        assertFalse(fallbackTriggered)
    }

    @Test
    fun `subtitle toggle ON to LEGACY then OFF restores MEDIA3 across reopen with startPositionMs`() {
        val bridge1 = newBridge()
        val fmt = sabrFormatInfo()
        val surface = SurfaceView(context)
        val okFactory = VoxSabrTransportPolicy.createDefaultHttpFactory(5_000, 5_000)

        // 1. Subtitles ON -> SUBTITLES_REQUIRE_LEGACY
        val legRes = bridge1.prepareSabrFormatInfoWithTransportForTesting(
            formatInfo = fmt,
            surfaceView = surface,
            startPositionMs = 12_000L,
            subtitlesRequired = true,
            transportFactoryOverride = okFactory
        )
        assertEquals(VoxRouteGuardResult.LEGACY_SAFE, legRes)
        assertEquals("LEGACY", VoxAppMedia3SessionBridge.lastInitialActiveBackend)
        assertEquals("SUBTITLES_REQUIRE_LEGACY", VoxAppMedia3SessionBridge.lastInitialRoutingReason)
        assertTrue(VoxAppMedia3SessionBridge.lastInitialFeatureFlags.contains("sub=true"))
        bridge1.retireSession()

        // 2. Reopen in new PlaybackFragment with subtitles OFF -> MEDIA3_HANDLED
        val bridge2 = newBridge()
        val m3Res = bridge2.prepareSabrFormatInfoWithTransportForTesting(
            formatInfo = fmt,
            surfaceView = surface,
            startPositionMs = 45_000L,
            subtitlesRequired = false,
            transportFactoryOverride = okFactory
        )
        assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, m3Res)
        assertEquals(bridge2.bridgeSessionId, VoxAppMedia3SessionBridge.lastInitialSessionId)
        assertEquals("MEDIA3", VoxAppMedia3SessionBridge.lastInitialActiveBackend)
        assertEquals("ELIGIBLE_AUTHORIZED_SABR_VOD_MEDIA3", VoxAppMedia3SessionBridge.lastInitialRoutingReason)
        assertTrue(VoxAppMedia3SessionBridge.lastInitialFeatureFlags.contains("sub=false"))
    }

    @Test
    fun `ExoFormatItem fromMediaSubtitle builds selectable subtitle track and default off track`() {
        val sub: com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle = stub { name ->
            when (name) {
                "getLanguageCode" -> "en"
                "getName" -> "English"
                "getMimeType" -> "text/vtt"
                else -> null
            }
        }
        val noneItem = com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem.fromMediaSubtitle(null, true)
        val enItem = com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem.fromMediaSubtitle(sub, false)

        assertTrue(noneItem.isDefault)
        assertTrue(noneItem.isSelected)
        assertFalse(enItem.isDefault)
        assertFalse(enItem.isSelected)
        assertEquals("English", enItem.title)
        assertEquals("en", enItem.language)
        assertEquals(com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem.TYPE_SUBTITLE, enItem.type)
    }

    @Test
    fun `sabrFormatInfo without sabr tracks falls back safely to LEGACY`() {
        val bridge = newBridge()
        val noSabrFmt: MediaItemFormatInfo = stub { name ->
            when (name) {
                "getVideoId" -> "aircAruvnKk"
                "isLive", "isLiveContent" -> false
                "containsSabrFormats" -> false
                "getAdaptiveFormats" -> emptyList<MediaFormat>()
                "getSubtitles" -> emptyList<Any>()
                else -> null
            }
        }
        val res = bridge.prepareSabrFormatInfoWithTransportForTesting(
            formatInfo = noSabrFmt,
            surfaceView = SurfaceView(context),
            startPositionMs = 0L,
            subtitlesRequired = false,
            transportFactoryOverride = VoxSabrTransportPolicy.createDefaultHttpFactory(5_000, 5_000)
        )
        assertEquals(VoxRouteGuardResult.LEGACY_SAFE, res)
        assertEquals("LEGACY", VoxAppMedia3SessionBridge.lastInitialActiveBackend)
    }
}
