package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotShadowController
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState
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
@Config(sdk = [30])
class VoxV150EffectiveRouteTest {

    private lateinit var context: Context
    private lateinit var bridge: VoxAppMedia3SessionBridge
    private lateinit var votData: VotData
    private lateinit var playerData: PlayerData
    private lateinit var shadow: YandexVotShadowController

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        com.liskovsoft.sharedutils.prefs.GlobalPreferences.instance(context)
        bridge = VoxAppMedia3SessionBridge(context, true, ExoPlayerController(context, null))
        votData = VotData.instance(context)
        playerData = PlayerData.instance(context)
        shadow = YandexVotShadowController.instance() ?: YandexVotShadowController()
        resetState()
    }

    @After
    fun tearDown() {
        resetState()
    }

    private fun setShadowLastState(state: YandexVotState) {
        val f = YandexVotShadowController::class.java.getDeclaredField("mLastState")
        f.isAccessible = true
        f.set(shadow, state)
    }

    private fun resetState() {
        shadow.setEnabled(false)
        shadow.setAutoStartOnNewVideo(false)
        setShadowLastState(YandexVotState.idle())
        votData.setAutoTranslateEnabled(false)
        votData.setAutoActivateReadyTranslation(true)
        votData.setAutoSubtitlesEnabled(false)
        votData.setPreferYoutubeAutoDub(false)
        votData.setAudioBoosterEnabled(false)
        playerData.setFormat(FormatItem.SUBTITLE_NONE)
        playerData.setTempSubtitleFormat(null)
        playerData.setSubtitlesPerChannelEnabled(true)
        playerData.disableSubtitlesPerChannel("UC_TEST_CH_1")
    }

    @Test
    fun `caseA default autoActivateReady true with translator off yields votRequired false`() {
        val reqs = bridge.resolveAppFeatureRequirements(context, null)
        assertFalse("subordinate autoActivateReady=true must not force votRequired", reqs.votRequired)
        assertFalse(reqs.voiceBoostRequired)
        assertFalse(reqs.subtitlesRequired)
    }

    @Test
    fun `caseA independent preferYoutubeAutoDub or autoSubtitles still require Legacy`() {
        votData.setPreferYoutubeAutoDub(true)
        assertTrue(bridge.resolveAppFeatureRequirements(context, null).votRequired)
        votData.setPreferYoutubeAutoDub(false)

        votData.setAutoSubtitlesEnabled(true)
        val reqs = bridge.resolveAppFeatureRequirements(context, null)
        assertTrue(reqs.votRequired)
        assertTrue(reqs.subtitlesRequired)
    }

    @Test
    fun `caseB active auto or pending ready translation requires Legacy even if autoActivateReady is false`() {
        votData.setAutoActivateReadyTranslation(false)

        shadow.setEnabled(true)
        assertTrue(bridge.resolveAppFeatureRequirements(context, null).votRequired)
        shadow.setEnabled(false)

        shadow.setAutoStartOnNewVideo(true)
        assertTrue(bridge.resolveAppFeatureRequirements(context, null).votRequired)
        shadow.setAutoStartOnNewVideo(false)

        votData.setAutoTranslateEnabled(true)
        assertTrue(bridge.resolveAppFeatureRequirements(context, null).votRequired)
        votData.setAutoTranslateEnabled(false)

        setShadowLastState(YandexVotState.ready(1L, "https://example.invalid/dub.mp3", "en", "ru", "male", false, true))
        assertTrue("ready translation must require Legacy even with autoActivateReady=false",
            bridge.resolveAppFeatureRequirements(context, null).votRequired)
    }

    @Test
    fun `caseC per-channel default true with unknown channel and explicit NONE yields subtitlesRequired false`() {
        playerData.setSubtitlesPerChannelEnabled(true)
        playerData.setFormat(FormatItem.SUBTITLE_NONE)
        playerData.setTempSubtitleFormat(null)
        val reqs = bridge.resolveAppFeatureRequirements(context, null)
        assertFalse("default per-channel true with empty override list and NONE must not force subtitlesRequired",
            reqs.subtitlesRequired)
    }

    @Test
    fun `caseD known channel enabled temp subtitle or unknown channel with existing override forces Legacy`() {
        playerData.enableSubtitlesPerChannel("UC_TEST_CH_1")
        // Known enabled channel -> Legacy
        assertTrue(bridge.resolveAppFeatureRequirements(context, "UC_TEST_CH_1").subtitlesRequired)
        // Unknown channel when some channel override exists -> fail closed Legacy
        assertTrue(bridge.resolveAppFeatureRequirements(context, null).subtitlesRequired)
        // Different known channel without override -> OFF
        assertFalse(bridge.resolveAppFeatureRequirements(context, "UC_OTHER_CH").subtitlesRequired)
        playerData.disableSubtitlesPerChannel("UC_TEST_CH_1")

        // Explicit temp subtitle -> Legacy
        val dummySub = ExoFormatItem.fromSubtitleParams("en")
        playerData.setTempSubtitleFormat(dummySub)
        assertTrue(bridge.resolveAppFeatureRequirements(context, "UC_OTHER_CH").subtitlesRequired)
        playerData.setTempSubtitleFormat(null)
    }

    @Test
    fun `caseE uncertain context fails closed to Legacy`() {
        val f = VotData::class.java.getDeclaredField("sInstance").apply { isAccessible = true }
        val prev = f.get(null)
        try {
            f.set(null, null)
            val badCtx = android.content.ContextWrapper(null)
            val reqs = bridge.resolveAppFeatureRequirements(badCtx, null)
            assertEquals(VoxAppMedia3SessionBridge.VoxAppFeatureRequirements(true, true, true), reqs)
        } finally {
            f.set(null, prev)
        }
    }
}
