package com.liskovsoft.youtubeapi.innertube.impl

import com.google.gson.Gson
import com.liskovsoft.sharedutils.TestHelpers
import com.liskovsoft.youtubeapi.innertube.models.PlayerResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxR136DashLiveBrokenTest {
    @Test
    fun dashLiveWithoutStartTimeExcludesDashFormats() {
        val response = parsePlayerResponse("player/web/2025.11.10_player_regular.json")
        val dashFormat = response.streamingData?.adaptiveFormats
            ?.first { it.mimeType?.startsWith("video/") == true }
            ?.copy(url = "https://example.com/live", cipher = null, signatureCipher = null, approxDurationMs = null)
        val brokenLive = response.copy(
            videoDetails = response.videoDetails?.copy(isLive = true, isLiveContent = true),
            streamingData = response.streamingData?.copy(
                adaptiveFormats = listOfNotNull(dashFormat),
                serverAbrStreamingUrl = null
            )
        )
        val formatInfo = MediaItemFormatInfoImpl(brokenLive)

        assertTrue(formatInfo.isLive())
        assertEquals(0L, formatInfo.getStartTimeMs())
        assertFalse(formatInfo.containsDashFormats())
    }

    @Test
    fun vodWithZeroStartTimeRetainsDashFormats() {
        val response = parsePlayerResponse("player/web/2025.11.10_player_regular.json")
        val dashFormat = response.streamingData?.adaptiveFormats
            ?.first { it.mimeType?.startsWith("video/") == true }
            ?.copy(url = "https://example.com/vod", cipher = null, signatureCipher = null)
        val vod = response.copy(
            videoDetails = response.videoDetails?.copy(isLive = false, isLiveContent = false),
            streamingData = response.streamingData?.copy(
                adaptiveFormats = listOfNotNull(dashFormat),
                serverAbrStreamingUrl = null
            )
        )
        val formatInfo = MediaItemFormatInfoImpl(vod)

        assertFalse(formatInfo.isLive())
        assertTrue(formatInfo.containsDashFormats())
    }

    private fun parsePlayerResponse(path: String) =
        Gson().fromJson(TestHelpers.readResource(path), PlayerResult::class.java)
}
