package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import android.view.SurfaceView
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.liskovsoft.sharedutils.prefs.GlobalPreferences
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxSabrTransportPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class VoxV154QualitySelectionTest {

    private lateinit var context: Context
    private lateinit var tweaks: PlayerTweaksData
    private lateinit var playerData: PlayerData
    private var prevEngine: Int = PlayerTweaksData.PLAYER_ENGINE_LEGACY
    private var prevFormat: FormatItem? = null
    private var activeBridge: VoxAppMedia3SessionBridge? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        GlobalPreferences.instance(context)
        tweaks = PlayerTweaksData.instance(context)
        playerData = PlayerData.instance(context)
        prevEngine = tweaks.playerEngine
        prevFormat = playerData.getFormat(FormatItem.TYPE_VIDEO)
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)
        VoxAppMedia3SessionBridge.lastPrepareFailureDetail = "none"
    }

    @After
    fun tearDown() {
        activeBridge?.release()
        activeBridge = null
        playerData.setFormat(prevFormat ?: FormatItem.VIDEO_AUTO)
        tweaks.setPlayerEngine(prevEngine)
        VoxAppMedia3SessionBridge.lastPrepareFailureDetail = "none"
    }

    private inline fun <reified T> stub(crossinline handler: (String) -> Any?): T {
        val cls = T::class.java
        return Proxy.newProxyInstance(cls.classLoader, arrayOf(cls)) { _, method, _ ->
            handler(method.name) ?: when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                else -> null
            }
        } as T
    }

    private fun stubMultiResSabrVod(): MediaItemFormatInfo {
        val clientInfo: MediaItemFormatInfo.ClientInfo = stub { name ->
            when (name) {
                "getClientName" -> "ANDROID_TV"
                "getClientVersion" -> "4.0"
                else -> null
            }
        }
        val fmt720: MediaFormat = stub { name ->
            when (name) {
                "getFormatType" -> MediaFormat.FORMAT_TYPE_SABR
                "getITag" -> "398"
                "getMimeType" -> "video/mp4; codecs=\"av01.0.08M.08\""
                "getBitrate" -> "1200000"
                "getLmt" -> "1700000000000000"
                "getWidth" -> 1280
                "getHeight" -> 720
                "getFps" -> "60"
                else -> null
            }
        }
        val fmt1080: MediaFormat = stub { name ->
            when (name) {
                "getFormatType" -> MediaFormat.FORMAT_TYPE_SABR
                "getITag" -> "399"
                "getMimeType" -> "video/mp4; codecs=\"av01.0.09M.08\""
                "getBitrate" -> "2800000"
                "getLmt" -> "1700000000000000"
                "getWidth" -> 1920
                "getHeight" -> 1080
                "getFps" -> "60"
                else -> null
            }
        }
        val fmt2160: MediaFormat = stub { name ->
            when (name) {
                "getFormatType" -> MediaFormat.FORMAT_TYPE_SABR
                "getITag" -> "401"
                "getMimeType" -> "video/mp4; codecs=\"av01.0.12M.08\""
                "getBitrate" -> "12000000"
                "getLmt" -> "1700000000000000"
                "getWidth" -> 3840
                "getHeight" -> 2160
                "getFps" -> "60"
                else -> null
            }
        }
        val audioFmt: MediaFormat = stub { name ->
            when (name) {
                "getFormatType" -> MediaFormat.FORMAT_TYPE_SABR
                "getITag" -> "251"
                "getMimeType" -> "audio/webm; codecs=\"opus\""
                "getBitrate" -> "128000"
                "getLmt" -> "1700000000000000"
                else -> null
            }
        }
        return stub { name ->
            when (name) {
                "containsSabrFormats" -> true
                "getVideoId" -> "aircAruvnKk"
                "getServerAbrStreamingUrl" -> "https://rr1---sn-test.googlevideo.com/videoplayback"
                "getVideoPlaybackUstreamerConfig" -> "AA=="
                "getPoToken" -> "AA=="
                "getClientInfo" -> clientInfo
                "getLengthSeconds" -> "1120"
                "getSubtitles" -> emptyList<Any>()
                "getAdaptiveFormats" -> listOf(fmt720, fmt1080, fmt2160, audioFmt)
                else -> null
            }
        }
    }

    private fun extractExoPlayer(bridge: VoxAppMedia3SessionBridge): ExoPlayer? {
        val f = VoxAppMedia3SessionBridge::class.java.getDeclaredField("exoPlayer")
        f.isAccessible = true
        return f.get(bridge) as? ExoPlayer
    }

    @Test
    fun prepareSabrVod_1080p60Av01Profile_configuresTrackSelectionParameters() {
        val profile1080p60Av01 = ExoFormatItem.fromVideoSpec("1920,1080,60,av01", true)
        playerData.setFormat(profile1080p60Av01)

        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge

        val res = bridge.prepareSabrFormatInfoWithTransportForTesting(
            formatInfo = stubMultiResSabrVod(),
            surfaceView = SurfaceView(context),
            startPositionMs = 0L,
            hasActiveVotRequirement = false,
            voiceBoostEnabled = false,
            subtitlesRequired = false,
            transportFactoryOverride = VoxSabrTransportPolicy.createDefaultHttpFactory(5000, 5000),
            onRecoverableFallback = null
        )

        assertEquals(
            "reason=${VoxAppMedia3SessionBridge.lastActiveRoutingReason} detail=${VoxAppMedia3SessionBridge.lastPrepareFailureDetail}",
            VoxRouteGuardResult.MEDIA3_HANDLED,
            res
        )
        val player = extractExoPlayer(bridge)
        assertNotNull(player)
        val params = player!!.trackSelectionParameters
        assertEquals(1920, params.maxVideoWidth)
        assertEquals(1080, params.maxVideoHeight)
        assertEquals(60, params.maxVideoFrameRate)
        assertTrue(params.preferredVideoMimeTypes.contains(MimeTypes.VIDEO_AV1))
        assertTrue(params.forceHighestSupportedBitrate)
    }

    @Test
    fun prepareSabrVod_autoProfile_preservesAdaptiveAbr() {
        playerData.setFormat(FormatItem.VIDEO_AUTO)

        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge

        val res = bridge.prepareSabrFormatInfoWithTransportForTesting(
            formatInfo = stubMultiResSabrVod(),
            surfaceView = SurfaceView(context),
            startPositionMs = 0L,
            hasActiveVotRequirement = false,
            voiceBoostEnabled = false,
            subtitlesRequired = false,
            transportFactoryOverride = VoxSabrTransportPolicy.createDefaultHttpFactory(5000, 5000),
            onRecoverableFallback = null
        )

        assertEquals(
            "reason=${VoxAppMedia3SessionBridge.lastActiveRoutingReason} detail=${VoxAppMedia3SessionBridge.lastPrepareFailureDetail}",
            VoxRouteGuardResult.MEDIA3_HANDLED,
            res
        )
        val player = extractExoPlayer(bridge)
        assertNotNull(player)
        val params = player!!.trackSelectionParameters
        assertEquals(Int.MAX_VALUE, params.maxVideoWidth)
        assertEquals(Int.MAX_VALUE, params.maxVideoHeight)
        assertFalse(params.forceHighestSupportedBitrate)
    }
}
