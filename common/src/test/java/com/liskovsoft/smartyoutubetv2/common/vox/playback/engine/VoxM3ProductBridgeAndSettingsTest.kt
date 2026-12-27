package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import android.view.SurfaceView
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxMedia3SabrMediaSource
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxSabrFormatInfoMapper
import com.newtube.sabr.SabrException
import com.newtube.sabr.SabrFixtures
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VoxM3ProductBridgeAndSettingsTest {

    private lateinit var context: Context
    private lateinit var tweaks: PlayerTweaksData
    private var prevEngine: Int = PlayerTweaksData.PLAYER_ENGINE_LEGACY

    private var activeBridge: VoxAppMedia3SessionBridge? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        tweaks = PlayerTweaksData.instance(context)
        prevEngine = tweaks.playerEngine
        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_LEGACY)
    }

    @After
    fun tearDown() {
        activeBridge?.release()
        activeBridge = null
        tweaks.setPlayerEngine(prevEngine)
    }

    @Test
    fun `typed player engine setting defaults to legacy persists media3 and clamps unknown`() {
        assertEquals(PlayerTweaksData.PLAYER_ENGINE_LEGACY, tweaks.playerEngine)
        assertFalse(tweaks.isMedia3ExperimentalSelected)

        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)
        assertEquals(PlayerTweaksData.PLAYER_ENGINE_MEDIA3, tweaks.playerEngine)
        assertTrue(tweaks.isMedia3ExperimentalSelected)

        tweaks.setPlayerEngine(999)
        assertEquals(PlayerTweaksData.PLAYER_ENGINE_LEGACY, tweaks.playerEngine)
        assertFalse(tweaks.isMedia3ExperimentalSelected)

        assertTrue(context.getString(R.string.player_engine_title).isNotBlank())
        assertTrue(context.getString(R.string.player_engine_legacy).isNotBlank())
        assertTrue(context.getString(R.string.player_engine_media3).isNotBlank())
    }

    @Test
    fun `sabr vod router and bridge preserve legacy default and route eligible opt-in to media3`() {
        val bridge = VoxAppMedia3SessionBridge(
            context = context,
            isDebugBuild = true,
            legacyController = ExoPlayerController(context, null)
        )

        val fixture = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false)
        val bwMeter = DefaultBandwidthMeter.Builder(context).build()
        val sourceFactory = { VoxMedia3SabrMediaSource(fixture.info, fixture, bwMeter, null) }

        val defaultRes = bridge.prepareSabrVodChecked(
            mediaUri = "sabr://vod/test",
            sabrSourceFactory = sourceFactory,
            surfaceView = null
        )
        assertEquals(VoxRouteGuardResult.LEGACY_SAFE, defaultRes)
        assertEquals(VoxEngineBackend.LEGACY, bridge.lastDecision?.backend)

        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)
        assertEquals(
            VoxRouteGuardResult.LEGACY_SAFE,
            bridge.prepareSabrVodChecked("sabr://vod/test", sourceFactory, null, isLiveOrDvr = true)
        )
        assertEquals(VoxEngineBackend.LEGACY, bridge.lastDecision?.backend)
        assertEquals("SABR_REQUIRES_LEGACY", bridge.lastDecision?.reason)

        assertEquals(
            VoxRouteGuardResult.LEGACY_SAFE,
            bridge.prepareSabrVodChecked("sabr://vod/test", sourceFactory, null, isProtected = true)
        )
        assertEquals(VoxEngineBackend.LEGACY, bridge.lastDecision?.backend)
        assertEquals("SABR_REQUIRES_LEGACY", bridge.lastDecision?.reason)

        assertEquals(
            VoxRouteGuardResult.LEGACY_SAFE,
            bridge.prepareSabrVodChecked("sabr://vod/test", sourceFactory, null, hasUnsupportedVotRequirement = true)
        )
        assertEquals(VoxEngineBackend.LEGACY, bridge.lastDecision?.backend)
        assertEquals("SABR_REQUIRES_LEGACY", bridge.lastDecision?.reason)

        val sv = SurfaceView(context)
        var fallbackCalls = 0
        // Synchronous prepare failure with terminal error returns BLOCKED_POLICY_DENIED (never LEGACY_SAFE)
        val terminalRes = bridge.prepareSabrVodChecked(
            mediaUri = "sabr://vod/test",
            sabrSourceFactory = { throw SabrException("http_error", 403, -1L) },
            surfaceView = sv
        )
        assertEquals(VoxRouteGuardResult.BLOCKED_POLICY_DENIED, terminalRes)
        assertTrue(bridge.consumeLegacyReleased())
        assertEquals("BLOCKED", VoxAppMedia3SessionBridge.lastActiveBackendLabel)

        val res = bridge.prepareSabrVodChecked("sabr://vod/test", sourceFactory, sv) { fallbackCalls++ }
        assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, res)
        assertTrue(bridge.isMedia3Active())
        assertEquals(VoxEngineBackend.MEDIA3, bridge.activeBackend)
        assertEquals("ELIGIBLE_AUTHORIZED_SABR_VOD_MEDIA3", bridge.lastDecision?.reason)

        // Unknown error & stale generation callback do NOT trigger fallback
        assertFalse(bridge.handlePostPrepareError(RuntimeException("decoder_init_recoverable"), expectedGeneration = 9999L) { fallbackCalls++ })
        assertFalse(bridge.handlePostPrepareError(RuntimeException("some_unknown_error")) { fallbackCalls++ })
        assertEquals(0, fallbackCalls)
        // Unknown error released Media3 fail-closed; re-prepare for recoverable listener test
        assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, bridge.prepareSabrVodChecked("sabr://vod/test", sourceFactory, sv) { fallbackCalls++ })

        // Allowlisted recoverable local error via real Player.Listener.onPlayerError triggers fallback at most once
        val listener = bridge.getPlayerListenerForTesting()!!
        listener.onPlayerError(PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertEquals(1, fallbackCalls)
        assertTrue(bridge.isReleaseConfirmed())
        assertEquals(VoxEngineBackend.LEGACY, bridge.activeBackend)
        // Duplicate / post-fallback callback via listener or direct call is ignored
        listener.onPlayerError(PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertFalse(bridge.handlePostPrepareError(RuntimeException("decoder_init_recoverable")) { fallbackCalls++ })
        assertEquals(1, fallbackCalls)

        // Terminal restriction error (direct, nested 3+ cause, cyclic, typed) releases Media3 with zero fallback
        for (termErr in listOf(
            RuntimeException("HTTP 403 forbidden"),
            RuntimeException("wrapper1", RuntimeException("wrapper2", SabrException("http_error", 429, 31_000L))),
            PlaybackException("drm", null, PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED)
        )) {
            assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, bridge.prepareSabrVodChecked("sabr://vod/test", sourceFactory, sv) { fallbackCalls++ })
            assertFalse(bridge.handlePostPrepareError(termErr) { fallbackCalls++ })
            assertFalse(bridge.isMedia3Active())
            assertEquals("BLOCKED", VoxAppMedia3SessionBridge.lastActiveBackendLabel)
        }
        val cycleA = RuntimeException("wrapperA")
        val cycleB = RuntimeException("wrapperB", cycleA)
        cycleA.initCause(cycleB)
        assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, bridge.prepareSabrVodChecked("sabr://vod/test", sourceFactory, sv) { fallbackCalls++ })
        assertFalse(bridge.handlePostPrepareError(cycleA) { fallbackCalls++ })
        assertEquals(1, fallbackCalls)
        assertFalse(bridge.handlePostPrepareError(RuntimeException("decoder_init_recoverable")) { fallbackCalls++ })
        assertEquals(1, fallbackCalls)
        activeBridge = bridge
    }

    @Test
    fun `terminal restriction reasons never allow fallback`() {
        val bridge = VoxAppMedia3SessionBridge(
            context = context,
            isDebugBuild = true,
            legacyController = ExoPlayerController(context, null)
        )
        activeBridge = bridge
        assertTrue(bridge.isTerminalRestrictionReason("HTTP 401"))
        assertTrue(bridge.isTerminalRestrictionReason("HTTP 403"))
        assertTrue(bridge.isTerminalRestrictionReason("HTTP 429"))
        assertTrue(bridge.isTerminalRestrictionReason("HTTP 503"))
        assertTrue(bridge.isTerminalRestrictionReason("drm_protected"))
        assertTrue(bridge.isTerminalRestrictionReason("protected"))
        assertTrue(bridge.isTerminalRestrictionReason("repeated_media"))
        assertTrue(bridge.isTerminalRestrictionReason("malformed"))
        assertFalse(bridge.isTerminalRestrictionReason("decoder_init_recoverable"))
    }

    private class FakeMediaFormat(
        private val formatTypeVal: Int = MediaFormat.FORMAT_TYPE_SABR,
        private val iTagVal: String? = null,
        private val mimeTypeVal: String? = null,
        private val lmtVal: String? = null,
        private val widthVal: Int = 0,
        private val heightVal: Int = 0,
        private val fpsVal: String? = null,
        private val bitrateVal: String? = null,
        private val languageVal: String? = null
    ) : MediaFormat {
        override fun getFormatType() = formatTypeVal
        override fun getUrl(): String? = null
        override fun getMimeType() = mimeTypeVal
        override fun getITag() = iTagVal
        override fun isDrc() = false
        override fun getClen(): String? = null
        override fun getBitrate() = bitrateVal
        override fun getProjectionType(): String? = null
        override fun getXtags(): String? = null
        override fun getAudioTrackId(): String? = null
        override fun getWidth() = widthVal
        override fun getHeight() = heightVal
        override fun getIndex(): String? = null
        override fun getInit(): String? = null
        override fun getFps() = fpsVal
        override fun getLmt() = lmtVal
        override fun getQualityLabel(): String? = null
        override fun getFormat(): String? = null
        override fun isOtf() = false
        override fun getOtfInitUrl(): String? = null
        override fun getOtfTemplateUrl(): String? = null
        override fun getLanguage() = languageVal
        override fun getTargetDurationSec() = 0
        override fun getMaxDvrDurationSec() = 0
        override fun getApproxDurationMs() = 0
        override fun getQuality(): String? = null
        override fun getSignature(): String? = null
        override fun getAudioSamplingRate(): String? = null
        override fun getSourceUrl(): String? = null
        override fun getSegmentUrlList(): List<String>? = null
        override fun getGlobalSegmentList(): List<String>? = null
        override fun compareTo(other: MediaFormat?) = 0
    }

    private class FakeMediaItemFormatInfo(
        private val hasSabr: Boolean = false,
        private val live: Boolean = false,
        private val unplayable: Boolean = false,
        private val reason: String? = null,
        private val vid: String? = null,
        private val lenSec: String? = null,
        private val sabrUrl: String? = null,
        private val ustreamerCfg: String? = null,
        private val client: MediaItemFormatInfo.ClientInfo? = null,
        private val formats: List<MediaFormat>? = null
    ) : MediaItemFormatInfo {
        override fun getAdaptiveFormats() = formats
        override fun getUrlFormats(): List<MediaFormat>? = null
        override fun getSubtitles(): List<com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle>? = null
        override fun getHlsManifestUrl(): String? = null
        override fun getDashManifestUrl(): String? = null
        override fun getLengthSeconds() = lenSec
        override fun getTitle(): String? = null
        override fun getAuthor(): String? = null
        override fun getViewCount(): String? = null
        override fun getDescription(): String? = null
        override fun getVideoId() = vid
        override fun getChannelId(): String? = null
        override fun isLive() = live
        override fun isLiveContent() = live
        override fun isLiveDvrEnabled() = false
        override fun containsMedia() = hasSabr
        override fun containsSabrFormats() = hasSabr
        override fun containsDashFormats() = false
        override fun containsHlsUrl() = false
        override fun containsDashUrl() = false
        override fun containsUrlFormats() = false
        override fun hasExtendedHlsFormats() = false
        override fun getVolumeLevel() = 1.0f
        override fun createMpdStream(): java.io.InputStream? = null
        override fun createMpdStreamObservable(): io.reactivex.Observable<java.io.InputStream>? = null
        override fun createUrlList(): List<String>? = null
        override fun createStoryboard(): com.liskovsoft.mediaserviceinterfaces.data.MediaItemStoryboard? = null
        override fun isUnplayable() = unplayable
        override fun isUnknownError() = false
        override fun getPlayabilityReason() = reason
        override fun isStreamSeekable() = !live
        override fun getStartTimestamp(): String? = null
        override fun getUploadDate(): String? = null
        override fun getStartTimeMs() = 0L
        override fun getStartSegmentNum() = 0
        override fun getSegmentDurationUs() = 0
        override fun getPaidContentText(): String? = null
        override fun getVideoPlaybackUstreamerConfig() = ustreamerCfg
        override fun getServerAbrStreamingUrl() = sabrUrl
        override fun getPoToken(): String? = null
        override fun getVisitorCookie(): String? = null
        override fun getClientInfo() = client
        override fun isSynced() = false
        override fun isAuth() = false
        override fun getEventId(): String? = null
        override fun getVisitorMonitoringData(): String? = null
        override fun getOfParam(): String? = null
        override fun getClickTrackingParams(): String? = null
        override fun setClickTrackingParams(clickTrackingParams: String?) {}
        override fun isCacheActual() = true
        override fun sync(formatInfo: MediaItemFormatInfo?) {}
    }

    @Test
    fun `sabr format info mapper validates fields and openSabr bridge dispatches eligible vod`() {
        val clientInfo = object : MediaItemFormatInfo.ClientInfo {
            override fun getClientName() = "TVHTML5"
            override fun getClientVersion() = "7.20250101.00.00"
            override fun getOsName() = "Android"
            override fun getOsVersion() = "14"
            override fun getUserAgent() = "SmartTube-QA"
        }
        val videoFmt = FakeMediaFormat(
            iTagVal = "137",
            mimeTypeVal = "video/mp4; codecs=\"avc1.640028\"",
            lmtVal = "1700000000000",
            widthVal = 1920,
            heightVal = 1080,
            fpsVal = "30",
            bitrateVal = "2500000"
        )
        val audioFmt = FakeMediaFormat(
            iTagVal = "140",
            mimeTypeVal = "audio/mp4; codecs=\"mp4a.40.2\"",
            lmtVal = "1700000000000",
            languageVal = "en",
            bitrateVal = "128000"
        )
        val validInfo = FakeMediaItemFormatInfo(
            hasSabr = true,
            vid = "voxTestVid1",
            lenSec = "120",
            sabrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback",
            ustreamerCfg = "AA==",
            client = clientInfo,
            formats = listOf(videoFmt, audioFmt)
        )

        val mapped = VoxSabrFormatInfoMapper.mapVod(validInfo)
        assertTrue(mapped is VoxSabrFormatInfoMapper.VoxSabrMappingResult.Eligible)
        val eligible = mapped as VoxSabrFormatInfoMapper.VoxSabrMappingResult.Eligible
        assertEquals(120_000_000L, eligible.streamInfo.durationUs)
        assertEquals(2, eligible.streamInfo.tracks.size)

        // WebM + AV1 valid mapping
        val webmAv1Info = FakeMediaItemFormatInfo(
            hasSabr = true,
            vid = "voxTestVid2",
            lenSec = "90",
            sabrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback",
            ustreamerCfg = "AA==",
            client = clientInfo,
            formats = listOf(
                FakeMediaFormat(MediaFormat.FORMAT_TYPE_SABR, "399", "video/webm; codecs=\"av01.0.04M.08\"", "1700000000000", 1920, 1080, "30", "2000000"),
                FakeMediaFormat(MediaFormat.FORMAT_TYPE_SABR, "251", "audio/webm; codecs=\"opus\"", "1700000000000", bitrateVal = "128000", languageVal = "ru")
            )
        )
        assertTrue(VoxSabrFormatInfoMapper.mapVod(webmAv1Info) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.Eligible)

        // 1B: missing codec, container/codec mismatch, missing audio track, contradictory dimensions -> LegacyFallback
        val noCodecInfo = FakeMediaItemFormatInfo(
            hasSabr = true, vid = "voxTestVid1", lenSec = "120",
            sabrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback", ustreamerCfg = "AA==", client = clientInfo,
            formats = listOf(FakeMediaFormat(MediaFormat.FORMAT_TYPE_SABR, "137", "video/mp4", "1700000000000", 1920, 1080), audioFmt)
        )
        assertTrue(VoxSabrFormatInfoMapper.mapVod(noCodecInfo) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback)
        val mismatchInfo = FakeMediaItemFormatInfo(
            hasSabr = true, vid = "voxTestVid1", lenSec = "120",
            sabrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback", ustreamerCfg = "AA==", client = clientInfo,
            formats = listOf(FakeMediaFormat(MediaFormat.FORMAT_TYPE_SABR, "137", "video/mp4; codecs=\"mp4a.40.2\"", "1700000000000", 1920, 1080), audioFmt)
        )
        assertTrue(VoxSabrFormatInfoMapper.mapVod(mismatchInfo) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback)
        val videoOnlyInfo = FakeMediaItemFormatInfo(
            hasSabr = true, vid = "voxTestVid1", lenSec = "120",
            sabrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback", ustreamerCfg = "AA==", client = clientInfo,
            formats = listOf(videoFmt)
        )
        assertTrue(VoxSabrFormatInfoMapper.mapVod(videoOnlyInfo) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback)
        val badDimInfo = FakeMediaItemFormatInfo(
            hasSabr = true, vid = "voxTestVid1", lenSec = "120",
            sabrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback", ustreamerCfg = "AA==", client = clientInfo,
            formats = listOf(FakeMediaFormat(MediaFormat.FORMAT_TYPE_SABR, "137", "video/mp4; codecs=\"avc1.640028\"", "1700000000000", 1920, 0), audioFmt)
        )
        assertTrue(VoxSabrFormatInfoMapper.mapVod(badDimInfo) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback)

        // Unsupported routes stay on Legacy
        assertTrue(VoxSabrFormatInfoMapper.mapVod(validInfo, hasActiveVotRequirement = true) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback)
        assertTrue(VoxSabrFormatInfoMapper.mapVod(validInfo, voiceBoostEnabled = true) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback)
        val liveInfo = FakeMediaItemFormatInfo(hasSabr = true, live = true)
        assertTrue(VoxSabrFormatInfoMapper.mapVod(liveInfo) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback)

        // Unplayable => PolicyDenied
        val deniedInfo = FakeMediaItemFormatInfo(unplayable = true, reason = "LOGIN_REQUIRED")
        assertTrue(VoxSabrFormatInfoMapper.mapVod(deniedInfo) is VoxSabrFormatInfoMapper.VoxSabrMappingResult.PolicyDenied)

        // 1C: Global seam alone without user opt-in does NOT open product route
        val fixture = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false)
        val bridge = VoxAppMedia3SessionBridge(
            context = context,
            isDebugBuild = true,
            legacyController = ExoPlayerController(context, null)
        )
        activeBridge = bridge
        val prevSeam = VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled
        try {
            VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = true
            assertEquals(VoxRouteGuardResult.LEGACY_SAFE, bridge.prepareSabrFormatInfoWithTransportForTesting(validInfo, SurfaceView(context), transportFactoryOverride = fixture))
            assertEquals("opt_in_off_legacy_default", bridge.lastDecision?.reason)
        } finally {
            VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = prevSeam
        }

        // 1A: VotData / YandexVotShadowController feature requirement resolution
        val votData = com.liskovsoft.smartyoutubetv2.common.prefs.VotData.instance(context)
        val prevAutoTranslate = votData.isAutoTranslateEnabled
        val prevAudioBooster = votData.isAudioBoosterEnabled
        try {
            votData.setAutoTranslateEnabled(true)
            assertTrue(bridge.resolveAppFeatureRequirements(context).votRequired)
            votData.setAutoTranslateEnabled(false)
            votData.setAudioBoosterEnabled(true)
            assertTrue(bridge.resolveAppFeatureRequirements(context).voiceBoostRequired)
            votData.setAudioBoosterEnabled(false)
        } finally {
            votData.setAutoTranslateEnabled(prevAutoTranslate)
            votData.setAudioBoosterEnabled(prevAudioBooster)
        }

        tweaks.setPlayerEngine(PlayerTweaksData.PLAYER_ENGINE_MEDIA3)
        assertEquals(VoxRouteGuardResult.BLOCKED_POLICY_DENIED, bridge.prepareSabrFormatInfoWithTransportForTesting(deniedInfo, SurfaceView(context), transportFactoryOverride = fixture))
        val res = bridge.prepareSabrFormatInfoWithTransportForTesting(validInfo, SurfaceView(context), startPositionMs = 15_000L, transportFactoryOverride = fixture)
        assertEquals(VoxRouteGuardResult.MEDIA3_HANDLED, res)
        assertTrue(bridge.isMedia3Active())
        bridge.setPositionMs(15_000L)
        bridge.setPlayWhenReady(false)
        bridge.setPlayWhenReady(true)
        bridge.release()
        assertTrue(bridge.isReleaseConfirmed())
        assertEquals(VoxEngineBackend.LEGACY, bridge.activeBackend)
        assertEquals("LEGACY", VoxAppMedia3SessionBridge.lastActiveBackendLabel)
    }
}
