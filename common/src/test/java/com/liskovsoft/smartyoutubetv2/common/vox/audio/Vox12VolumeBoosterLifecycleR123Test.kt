package com.liskovsoft.smartyoutubetv2.common.vox.audio

import com.liskovsoft.smartyoutubetv2.common.exoplayer.other.ExoPlayerInitializer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * VOX12-R123 G1 Behavior test exercising ExoPlayerInitializer.setVolumeBoosterSuppressed wiring.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class Vox12VolumeBoosterLifecycleR123Test {

    @Test
    fun testExoPlayerInitializer_volumeBoosterSuppressionFlagRoundTrip() {
        val ctx = RuntimeEnvironment.getApplication()
        val initializer = ExoPlayerInitializer(ctx)
        val field = ExoPlayerInitializer::class.java.getDeclaredField("mVolumeBoosterSuppressed")
        field.isAccessible = true

        assertFalse("VolumeBooster must not be suppressed initially", field.getBoolean(initializer))
        initializer.setVolumeBoosterSuppressed(true)
        assertTrue("VolumeBooster must be suppressed when VOT dual-track is active", field.getBoolean(initializer))
        initializer.setVolumeBoosterSuppressed(false)
        assertFalse("VolumeBooster must be restored when VOT stops", field.getBoolean(initializer))
    }
}
