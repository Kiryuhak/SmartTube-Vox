package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxSabrFormatInfoMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class VoxV149SabrRouteCauseTest {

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

    private fun stubSabrTrack(
        itag: String,
        mime: String,
        isVb: Boolean = false,
        isOtf: Boolean = false
    ): MediaFormat = stub { name ->
        when (name) {
            "getFormatType" -> MediaFormat.FORMAT_TYPE_SABR
            "getITag" -> itag
            "getMimeType" -> mime
            "isVb" -> isVb
            "isOtf" -> isOtf
            "getBitrate" -> "128000"
            "getLmt" -> "1700000000000000"
            "getWidth" -> 1920
            "getHeight" -> 1080
            "getFps" -> "30"
            else -> null
        }
    }

    private fun stubValidSabrFormatInfo(
        withSubtitleMetadata: Boolean = false,
        withOptionalVbTrack: Boolean = false,
        onlyVbAudioTrack: Boolean = false,
        isLive: Boolean = false,
        paidText: String? = null
    ): MediaItemFormatInfo {
        val clientInfo: MediaItemFormatInfo.ClientInfo = stub { name ->
            when (name) {
                "getClientName" -> "ANDROID_TV"
                "getClientVersion" -> "4.0"
                else -> null
            }
        }
        val tracks = mutableListOf<MediaFormat>()
        tracks.add(stubSabrTrack("137", "video/mp4; codecs=\"avc1.640028\""))
        if (!onlyVbAudioTrack) {
            tracks.add(stubSabrTrack("140", "audio/mp4; codecs=\"mp4a.40.2\"", isVb = false))
        }
        if (withOptionalVbTrack || onlyVbAudioTrack) {
            tracks.add(stubSabrTrack("140-drc", "audio/mp4; codecs=\"mp4a.40.2\"", isVb = true))
        }
        val subs = if (withSubtitleMetadata) listOf(stub<MediaSubtitle> { null }) else emptyList()

        return stub { name ->
            when (name) {
                "isUnplayable" -> false
                "isUnknownError" -> false
                "getPlayabilityReason" -> null
                "getPaidContentText" -> paidText
                "containsSabrFormats" -> true
                "isLive" -> isLive
                "isLiveContent" -> isLive
                "isLiveDvrEnabled" -> false
                "getVideoId" -> "aircAruvnKk"
                "getLengthSeconds" -> "1152"
                "getServerAbrStreamingUrl" -> "https://rr1---sn-test.googlevideo.com/videoplayback"
                "getVideoPlaybackUstreamerConfig" -> "AA=="
                "getClientInfo" -> clientInfo
                "getSubtitles" -> subs
                "getAdaptiveFormats" -> tracks
                else -> null
            }
        }
    }

    @Test
    fun `available subtitle metadata alone does not force Legacy when subtitlesRequired is false`() {
        val info = stubValidSabrFormatInfo(withSubtitleMetadata = true)
        val res = VoxSabrFormatInfoMapper.mapVod(
            info,
            hasActiveVotRequirement = false,
            voiceBoostEnabled = false,
            subtitlesRequired = false
        )
        assertTrue(
            "Expected Eligible when subtitlesRequired=false, got $res",
            res is VoxSabrFormatInfoMapper.VoxSabrMappingResult.Eligible
        )
    }

    @Test
    fun `subtitlesRequired true still fails closed to Legacy`() {
        val info = stubValidSabrFormatInfo(withSubtitleMetadata = true)
        val res = VoxSabrFormatInfoMapper.mapVod(
            info,
            hasActiveVotRequirement = false,
            voiceBoostEnabled = false,
            subtitlesRequired = true
        )
        assertEquals(
            VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback("SUBTITLES_REQUIRE_LEGACY"),
            res
        )
    }

    @Test
    fun `optional isVb audio track skipped when voiceBoostEnabled is false and normal audio exists`() {
        val info = stubValidSabrFormatInfo(withSubtitleMetadata = true, withOptionalVbTrack = true)
        val res = VoxSabrFormatInfoMapper.mapVod(
            info,
            hasActiveVotRequirement = false,
            voiceBoostEnabled = false,
            subtitlesRequired = false
        )
        assertTrue(
            "Expected Eligible when normal audio exists alongside isVb, got $res",
            res is VoxSabrFormatInfoMapper.VoxSabrMappingResult.Eligible
        )
    }

    @Test
    fun `only isVb audio track fails closed to VOICE_BOOST_TRACK_REQUIRES_LEGACY`() {
        val info = stubValidSabrFormatInfo(onlyVbAudioTrack = true)
        val res = VoxSabrFormatInfoMapper.mapVod(
            info,
            hasActiveVotRequirement = false,
            voiceBoostEnabled = false,
            subtitlesRequired = false
        )
        assertEquals(
            VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback("VOICE_BOOST_TRACK_REQUIRES_LEGACY"),
            res
        )
    }

    @Test
    fun `vot live and paid guards remain fail-closed`() {
        val info = stubValidSabrFormatInfo()
        assertEquals(
            VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback("VOT_REQUIRES_LEGACY"),
            VoxSabrFormatInfoMapper.mapVod(info, hasActiveVotRequirement = true, voiceBoostEnabled = false, subtitlesRequired = false)
        )
        assertEquals(
            VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback("VOICE_BOOST_REQUIRES_LEGACY"),
            VoxSabrFormatInfoMapper.mapVod(info, hasActiveVotRequirement = false, voiceBoostEnabled = true, subtitlesRequired = false)
        )
        assertEquals(
            VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback("LIVE_OR_DVR_REQUIRES_LEGACY"),
            VoxSabrFormatInfoMapper.mapVod(stubValidSabrFormatInfo(isLive = true))
        )
        assertEquals(
            VoxSabrFormatInfoMapper.VoxSabrMappingResult.PolicyDenied("paid_or_protected_content"),
            VoxSabrFormatInfoMapper.mapVod(stubValidSabrFormatInfo(paidText = "Members only"))
        )
    }

    @Test
    fun `initial route telemetry preserves reason across release and ignores stale generation`() {
        VoxAppMedia3SessionBridge.lastInitialRouteGen = 0L
        VoxAppMedia3SessionBridge.recordInitialRouteTelemetry(
            gen = 10L,
            requested = VoxEngineBackend.MEDIA3,
            active = VoxEngineBackend.LEGACY,
            reason = "SUBTITLES_REQUIRE_LEGACY",
            featureFlags = "vot=false,vb=false,sub=true",
            sabrTrackCount = 2,
            subtitleAvailCount = 3
        )
        // Simulate release() updating lastActiveRoutingReason without touching lastInitialRoutingReason
        VoxAppMedia3SessionBridge.lastActiveRoutingReason = "released_to_legacy"

        assertEquals("released_to_legacy", VoxAppMedia3SessionBridge.lastActiveRoutingReason)
        assertEquals(10L, VoxAppMedia3SessionBridge.lastInitialRouteGen)
        assertEquals("SUBTITLES_REQUIRE_LEGACY", VoxAppMedia3SessionBridge.lastInitialRoutingReason)

        // Stale generation callback must not overwrite gen 10
        VoxAppMedia3SessionBridge.recordInitialRouteTelemetry(
            gen = 9L,
            requested = VoxEngineBackend.LEGACY,
            active = VoxEngineBackend.LEGACY,
            reason = "stale_reason",
            featureFlags = "vot=true,vb=true,sub=true",
            sabrTrackCount = 0,
            subtitleAvailCount = 0
        )
        assertEquals(10L, VoxAppMedia3SessionBridge.lastInitialRouteGen)
        assertEquals("SUBTITLES_REQUIRE_LEGACY", VoxAppMedia3SessionBridge.lastInitialRoutingReason)
    }
}
