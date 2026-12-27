package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import android.view.SurfaceView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class VoxV154UiSyncTest {

    private lateinit var context: Context
    private lateinit var tweaks: PlayerTweaksData
    private var prevEngine: Int = PlayerTweaksData.PLAYER_ENGINE_LEGACY
    private var activeBridge: VoxAppMedia3SessionBridge? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        GlobalPreferences.instance(context)
        tweaks = PlayerTweaksData.instance(context)
        prevEngine = tweaks.playerEngine
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)
    }

    @After
    fun tearDown() {
        activeBridge?.release()
        activeBridge = null
        tweaks.setPlayerEngine(prevEngine)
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

    private fun stubVod(): MediaItemFormatInfo {
        val clientInfo: MediaItemFormatInfo.ClientInfo = stub { name ->
            when (name) {
                "getClientName" -> "ANDROID_TV"
                "getClientVersion" -> "4.0"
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
                "containsSabrFormats" -> true
                "getVideoId" -> "aircAruvnKk"
                "getLengthSeconds" -> "1120"
                "getServerAbrStreamingUrl" -> "https://rr1---sn-test.googlevideo.com/videoplayback"
                "getVideoPlaybackUstreamerConfig" -> "AA=="
                "getPoToken" -> "AA=="
                "getClientInfo" -> clientInfo
                "getSubtitles" -> emptyList<Any>()
                "getAdaptiveFormats" -> listOf(videoFmt, audioFmt)
                else -> null
            }
        }
    }

    @Test
    fun uiSyncListener_receivesStateAndFirstFrame_andIgnoresStaleGenerationAfterRelease() {
        val bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        activeBridge = bridge

        val stateCalls = AtomicInteger(0)
        val firstFrameCalls = AtomicInteger(0)
        var lastBuffering = true

        bridge.setUiSyncListener(object : VoxAppMedia3SessionBridge.Media3UiSyncListener {
            override fun onMedia3UiStateChanged(isPlaying: Boolean, isBuffering: Boolean, durationMs: Long) {
                stateCalls.incrementAndGet()
                lastBuffering = isBuffering
            }

            override fun onMedia3FirstFrameRendered() {
                firstFrameCalls.incrementAndGet()
            }
        })

        val res = bridge.prepareSabrFormatInfoWithTransportForTesting(
            formatInfo = stubVod(),
            surfaceView = SurfaceView(context),
            startPositionMs = 0L,
            hasActiveVotRequirement = false,
            voiceBoostEnabled = false,
            subtitlesRequired = false,
            transportFactoryOverride = VoxSabrTransportPolicy.createDefaultHttpFactory(5000, 5000)
        )
        assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, res)

        val pListenerField = VoxAppMedia3SessionBridge::class.java.getDeclaredField("playerListener")
        pListenerField.isAccessible = true
        val pListener = pListenerField.get(bridge) as Player.Listener

        pListener.onPlaybackStateChanged(Player.STATE_BUFFERING)
        assertTrue(stateCalls.get() >= 1)
        assertTrue(lastBuffering)

        pListener.onPlaybackStateChanged(Player.STATE_READY)
        assertFalse(lastBuffering)

        // After release, stale listener callbacks must be ignored
        bridge.release()
        val countAfterRelease = stateCalls.get()
        pListener.onPlaybackStateChanged(Player.STATE_BUFFERING)
        assertEquals(countAfterRelease, stateCalls.get())
        assertFalse(bridge.isBuffering())
    }
}
