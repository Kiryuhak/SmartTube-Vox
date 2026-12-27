package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.EngineState
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VotDuckingBridge
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineBackend
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineLifecycleCoordinator
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxHybridEngineRouter
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxMedia3PlayerEngineAdapter
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxPlayerEngineAdapter
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRoutingRequest
import com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxSessionPhase
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxMedia3SabrMediaSource
import com.newtube.sabr.SabrFixtures
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real end-to-end ExoPlayer -> VoxMedia3SabrMediaSource -> VoxMedia3SabrMediaPeriod ->
 * VoxMedia3SabrSampleStream -> SampleQueue -> BundledChunkExtractor verification.
 *
 * Provenance boundary:
 * - REAL: ExoPlayer, DefaultTrackSelector, DefaultLoadControl, MediaSource/MediaPeriod/SampleStream,
 *   SampleQueue, BundledChunkExtractor (FragmentedMp4Extractor), SampleStream.readData(), Loopers & Clock.
 * - SIMULATED: In-memory synthetic fMP4 + UMP binary fixtures via SabrFixtures DataSource.Factory,
 *   lightweight BaseRenderer test renderers reading real SampleStreams (so Robolectric without
 *   hardware codecs/AudioTrack/Surface still exercises the full ExoPlayer track selection & sample
 *   consumption pipeline without claiming hardware decode).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 32])
@LooperMode(LooperMode.Mode.PAUSED)
class VoxMedia3SabrEndToEndExoPlayerTest {

    @After
    fun resetFlag() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = false
    }

    private class SampleReadingTestRenderer(
        trackType: Int,
        private val samplesReadCounter: AtomicInteger,
        private val expectedMimePrefix: String
    ) : BaseRenderer(trackType) {
        private val inputBuffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private var ended = false
        private var ready = false

        override fun getName(): String = "SampleReadingTestRenderer-$trackType"

        override fun supportsFormat(format: Format): Int {
            val mime = format.sampleMimeType ?: return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
            return if (mime.startsWith(expectedMimePrefix)) {
                RendererCapabilities.create(C.FORMAT_HANDLED)
            } else {
                RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
            }
        }

        override fun onPositionReset(positionUs: Long, joining: Boolean) {
            ended = false
            ready = false
        }

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            if (ended) return
            while (true) {
                inputBuffer.clear()
                val result = readSource(formatHolder, inputBuffer, 0)
                when (result) {
                    C.RESULT_FORMAT_READ -> {
                        ready = true
                    }
                    C.RESULT_BUFFER_READ -> {
                        ready = true
                        if (inputBuffer.isEndOfStream) {
                            ended = true
                            return
                        }
                        samplesReadCounter.incrementAndGet()
                        // Pace consumption up to positionUs + 250ms so seek/ready states are observable
                        if (inputBuffer.timeUs > positionUs + 250_000L) {
                            return
                        }
                    }
                    C.RESULT_NOTHING_READ -> return
                }
            }
        }

        override fun isReady(): Boolean = ready || isSourceReady
        override fun isEnded(): Boolean = ended
    }

    private fun testRenderersFactory(
        videoSamples: AtomicInteger,
        audioSamples: AtomicInteger
    ): RenderersFactory = RenderersFactory {
            _: Handler,
            _: VideoRendererEventListener,
            _: AudioRendererEventListener,
            _: TextOutput,
            _: MetadataOutput ->
        arrayOf<Renderer>(
            SampleReadingTestRenderer(C.TRACK_TYPE_VIDEO, videoSamples, "video/"),
            SampleReadingTestRenderer(C.TRACK_TYPE_AUDIO, audioSamples, "audio/")
        )
    }

    private fun awaitMainLooper(timeoutSec: Long = 10, cond: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec)
        while (!cond() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        }
        assertTrue("Timed out awaiting ExoPlayer condition", cond())
    }

    @Test
    fun realExoPlayer_preparesReadsSyntheticSabrAudioVideoSeeksReachesEndedAndReleases() {
        val context = RuntimeEnvironment.getApplication()
        val fixture = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false)
        val bandwidthMeter = DefaultBandwidthMeter.Builder(context).build()
        val sabrSource = VoxMedia3SabrMediaSource(fixture.info, fixture, bandwidthMeter)

        val videoSamples = AtomicInteger(0)
        val audioSamples = AtomicInteger(0)

        val player = ExoPlayer.Builder(context, testRenderersFactory(videoSamples, audioSamples))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1500, 5000, 250, 500)
                    .build()
            )
            .build()

        var observedReady = false
        var observedEnded = false
        var observedSeekDiscontinuity = false
        var observedError: Throwable? = null

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) observedReady = true
                if (playbackState == Player.STATE_ENDED) observedEnded = true
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    observedSeekDiscontinuity = true
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                observedError = error
            }
        })

        try {
            assertEquals("sabr://vod/sabrfixture", sabrSource.mediaItem.localConfiguration?.uri.toString())
            player.setMediaSource(sabrSource)
            player.prepare()

            awaitMainLooper { observedError != null || observedReady }
            assertNull("Unexpected ExoPlayer error: $observedError", observedError)
            assertTrue("Expected ExoPlayer to reach STATE_READY", observedReady)
            assertTrue("Expected positive duration from SinglePeriodTimeline", player.duration > 0L)
            assertTrue("Expected real SABR requests issued by ExoPlayer", fixture.openCount.get() >= 2)
            assertTrue("Expected real tracks selected in ExoPlayer", player.currentTracks.groups.isNotEmpty())
            assertTrue("Expected video samples read via SampleStream", videoSamples.get() > 0)
            assertTrue("Expected audio samples read via SampleStream", audioSamples.get() > 0)

            // Start playback & seek to 10_000 ms, then advance to STATE_ENDED
            player.play()
            player.seekTo(10_000L)
            awaitMainLooper { observedError != null || observedSeekDiscontinuity }
            assertNull("Unexpected ExoPlayer error during seek: $observedError", observedError)
            assertTrue(observedSeekDiscontinuity)
            assertTrue(player.currentPosition >= 9_500L)

            awaitMainLooper(timeoutSec = 15) { observedError != null || observedEnded }
            assertNull("Unexpected ExoPlayer error before EOS: $observedError", observedError)
            assertTrue("Expected ExoPlayer to reach STATE_ENDED via real SampleStream EOS", observedEnded)
            assertEquals(Player.STATE_ENDED, player.playbackState)
        } finally {
            player.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun hybridRouterWithRealExoPlayerAndSabrSource_preservesVotDuckingAndSeekGeneration() {
        VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled = true
        val context = RuntimeEnvironment.getApplication()
        val fixture = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false)
        val bandwidthMeter = DefaultBandwidthMeter.Builder(context).build()

        val ducks = AtomicInteger(0)
        val restores = AtomicInteger(0)
        val duckBridge = object : VotDuckingBridge {
            override fun onDuckRequested(reason: String) { ducks.incrementAndGet() }
            override fun onRestoreRequested(reason: String) { restores.incrementAndGet() }
        }

        val noLegacyCalls = AtomicInteger(0)
        val dummyLegacy = object : VoxPlayerEngineAdapter {
            override fun prepare(mediaUri: String, startPositionMs: Long) { noLegacyCalls.incrementAndGet() }
            override fun play() {}
            override fun pause() {}
            override fun seekTo(positionMs: Long) {}
            override fun release() {}
            override fun getState(): EngineState = EngineState.RELEASED
            override fun getPositionMs(): Long = 0L
            override fun getLastError(): Throwable? = null
        }

        val videoSamples = AtomicInteger(0)
        val audioSamples = AtomicInteger(0)
        val realExoPlayer = ExoPlayer.Builder(context, testRenderersFactory(videoSamples, audioSamples)).build()
        val router = VoxHybridEngineRouter(
            media3AdapterFactory = { VoxMedia3PlayerEngineAdapter(realExoPlayer) },
            legacyAdapterFactory = { dummyLegacy },
            votDuckingBridge = duckBridge
        )

        try {
            val request = VoxRoutingRequest(
                mediaUri = "sabr://vod/${fixture.info.videoId}",
                isSabr = true,
                allowIsolatedSyntheticSabr = true,
                syntheticSabrSourceFactory = { VoxMedia3SabrMediaSource(fixture.info, fixture, bandwidthMeter) }
            )
            val decision = router.prepare(request, 0L)
            assertEquals(VoxEngineBackend.MEDIA3, decision.backend)
            assertEquals(0, noLegacyCalls.get())

            router.setVotTranslationActive(true)
            router.play()
            awaitMainLooper { router.getState() == EngineState.PLAYING || router.getState() == EngineState.ERROR }
            assertEquals(EngineState.PLAYING, router.getState())
            assertEquals(VoxSessionPhase.ACTIVE_PLAYBACK, router.getPhase())
            assertTrue(router.getActiveCoordinator()!!.isVotDucked)
            assertEquals(1, ducks.get())

            val seekGen = router.seekToWithGeneration(4_000L)
            assertTrue(seekGen > 0L)
            assertFalse(router.getActiveCoordinator()!!.isVotDucked)
            assertEquals(1, restores.get())

            awaitMainLooper { router.getActiveCoordinator()!!.isVotDucked && router.getState() == EngineState.PLAYING }
            assertTrue(router.getActiveCoordinator()!!.isVotDucked)
            assertEquals(2, ducks.get())
        } finally {
            router.release()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(EngineState.RELEASED, router.getState())
            assertEquals(0, noLegacyCalls.get())
        }
    }
}
