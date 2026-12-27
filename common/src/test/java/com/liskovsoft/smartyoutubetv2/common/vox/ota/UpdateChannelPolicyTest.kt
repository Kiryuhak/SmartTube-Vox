package com.liskovsoft.smartyoutubetv2.common.vox.ota

import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpdateChannelPolicyTest {

    private lateinit var channelManager: VoxUpdateChannelManager

    @Before
    fun setUp() {
        channelManager = VoxUpdateChannelManager.instance(RuntimeEnvironment.getApplication())
        channelManager.setUpdateChannel(VoxUpdateChannel.STABLE)
        channelManager.setBetaDiagnosticsEnabled(false)
        channelManager.setStableDiagnosticsEnabled(false)
    }

    @Test
    fun testDefaultChannelIsStable() {
        assertEquals(VoxUpdateChannel.STABLE, channelManager.getUpdateChannel())
        assertFalse(channelManager.isBetaChannel())
    }

    @Test
    fun testSwitchToTestChannel() {
        channelManager.setUpdateChannel(VoxUpdateChannel.TEST)
        assertEquals(VoxUpdateChannel.TEST, channelManager.getUpdateChannel())
        assertTrue(channelManager.isBetaChannel())
    }

    @Test
    fun testSwitchFromTestToStableResetsBetaConsent() {
        channelManager.setUpdateChannel(VoxUpdateChannel.TEST)
        channelManager.setBetaDiagnosticsEnabled(true)
        assertTrue(channelManager.isBetaDiagnosticsEnabled())

        // Переключение обратно на стабильный канал должно сбросить согласие на бета-диагностику
        channelManager.setUpdateChannel(VoxUpdateChannel.STABLE)
        assertFalse(channelManager.isBetaDiagnosticsEnabled())
        assertEquals(VoxUpdateChannel.STABLE, channelManager.getUpdateChannel())
    }

    @Test
    fun testSwitchToQaChannel() {
        channelManager.setUpdateChannel(VoxUpdateChannel.QA)
        assertEquals(VoxUpdateChannel.QA, channelManager.getUpdateChannel())
        assertTrue(channelManager.isQaChannel())
        assertFalse(channelManager.isBetaChannel())
    }

    @Test
    fun testFromIdParsing() {
        assertEquals(VoxUpdateChannel.BETA, VoxUpdateChannel.fromId("test"))
        assertEquals(VoxUpdateChannel.BETA, VoxUpdateChannel.fromId("beta"))
        assertEquals(VoxUpdateChannel.BETA, VoxUpdateChannel.fromId("BETA"))
        assertEquals(VoxUpdateChannel.QA, VoxUpdateChannel.fromId("qa"))
        assertEquals(VoxUpdateChannel.QA, VoxUpdateChannel.fromId("otaqa"))
        assertEquals(VoxUpdateChannel.QA, VoxUpdateChannel.fromId("QA"))
        assertEquals(VoxUpdateChannel.STABLE, VoxUpdateChannel.fromId("stable"))
        assertEquals(VoxUpdateChannel.STABLE, VoxUpdateChannel.fromId("unknown"))
        assertEquals(VoxUpdateChannel.STABLE, VoxUpdateChannel.fromId(null))
    }

    @Test
    fun testResolveManifestUrlsUsesDebugOverrideWhenSet() {
        val prev = VoxOtaTestHooks.testUpdateBaseUrl
        try {
            VoxOtaTestHooks.testUpdateBaseUrl = "http://127.0.0.1:18443/"
            channelManager.setUpdateChannel(VoxUpdateChannel.BETA)
            val urls = channelManager.resolveManifestUrls()
            assertEquals(
                listOf(
                    "http://127.0.0.1:18443/beta.json",
                    "http://127.0.0.1:18443/stable.json",
                    "http://127.0.0.1:18443/smarttube_vox.json"
                ),
                urls
            )
        } finally {
            VoxOtaTestHooks.testUpdateBaseUrl = prev
        }
    }
}
