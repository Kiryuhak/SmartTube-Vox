package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.content.Context
import android.view.SurfaceView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxMedia3SabrMediaSource
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxSabrFormatInfoMapper
import com.newtube.sabr.SabrException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Real [VoxPlayerEngineAdapter] wrapping the TV app's [ExoPlayerController]
 * (no no-op stubs). Used only when routing to [VoxEngineBackend.LEGACY].
 */
class VoxLegacyExoPlayerControllerAdapter(
    private val controller: ExoPlayerController
) : VoxPlayerEngineAdapter {

    @Volatile
    private var released: Boolean = false

    @Volatile
    private var lastError: Throwable? = null

    override fun prepare(mediaUri: String, startPositionMs: Long) {
        if (mediaUri.isNotBlank()) {
            controller.openUrlList(listOf(mediaUri))
            if (startPositionMs > 0L) {
                controller.setPositionMs(startPositionMs)
            }
        }
    }

    override fun play() {
        controller.setPlayWhenReady(true)
    }

    override fun pause() {
        controller.setPlayWhenReady(false)
    }

    override fun seekTo(positionMs: Long) {
        controller.setPositionMs(positionMs)
    }

    override fun release() {
        controller.release()
        released = true
    }

    override fun isReleaseConfirmed(): Boolean = released

    override fun getState(): EngineState {
        if (released) return EngineState.RELEASED
        return if (controller.isPlaying) EngineState.PLAYING else EngineState.PAUSED
    }

    override fun getPositionMs(): Long = controller.positionMs

    override fun getLastError(): Throwable? = lastError
}

/**
 * Real [VotDuckingBridge] applying volume duck/restore on the active Media3 [Player]
 * without synthetic speech injection.
 */
class VoxAppPlayerVotDuckingBridge(
    private val playerProvider: () -> Player?
) : VotDuckingBridge {
    @Volatile
    var isDucked: Boolean = false
        private set

    @Volatile
    private var savedVolume: Float? = null

    override fun onDuckRequested(reason: String) {
        val player = playerProvider()
        if (!isDucked) {
            savedVolume = player?.volume ?: 1.0f
        }
        isDucked = true
        player?.volume = 0.2f
    }

    override fun onRestoreRequested(reason: String) {
        val targetVolume = savedVolume ?: 1.0f
        savedVolume = null
        isDucked = false
        playerProvider()?.volume = targetVolume
    }
}

enum class VoxRouteGuardResult {
    MEDIA3_HANDLED,
    LEGACY_SAFE,
    BLOCKED_RELEASE_FAILED,
    BLOCKED_POLICY_DENIED,
}

/**
 * Single-authority TV app playback bridge connecting [VoxHybridEngineRouter],
 * [VoxAppPlayerSessionOwner], [VoxAndroidSurfaceHandoffTarget], and
 * [VoxMedia3PlayerEngineAdapter] at the actual [PlaybackFragment] prepare boundary.
 */
@UnstableApi
class VoxAppMedia3SessionBridge(
    context: Context,
    private val isDebugBuild: Boolean,
    private val legacyController: ExoPlayerController
) {
    private val appContext = context.applicationContext
    private val votBridge = VoxAppPlayerVotDuckingBridge { exoPlayer }

    @Volatile
    var lastDecision: VoxRoutingDecision? = null
        private set

    @Volatile
    var activeBackend: VoxEngineBackend = VoxEngineBackend.LEGACY
        private set

    @Volatile
    var activeMediaUri: String? = null
        private set

    @Volatile
    var audioTrackInitialized: Boolean = false
        private set

    @Volatile
    var audioTrackSessionId: Int = 0
        private set

    @Volatile
    var firstFrameRendered: Boolean = false
    @Volatile
    var firstFrameMonoMs: Long = 0L
    @Volatile
    var audioInitMonoMs: Long = 0L
        private set

    @Volatile
    var lastError: Throwable? = null
        private set

    @Volatile
    private var releaseConfirmedState: Boolean = false

    @Volatile
    private var releaseFailedSticky: Boolean = false

    @Volatile
    private var exoPlayer: ExoPlayer? = null

    @Volatile
    private var media3Adapter: VoxMedia3PlayerEngineAdapter? = null

    @Volatile
    private var router: VoxHybridEngineRouter? = null

    @Volatile
    private var surfaceTarget: VoxAndroidSurfaceHandoffTarget? = null

    @Volatile
    private var sessionOwner: VoxAppPlayerSessionOwner? = null

    val bridgeSessionId: Long = nextBridgeSessionId.incrementAndGet()
    private val activeGeneration = AtomicLong(0L)
    private val fallbackGeneration = AtomicLong(-1L)
    private val callbackLock = Any()

    @Volatile
    private var retired: Boolean = false

    init {
        currentActiveSessionId = bridgeSessionId
    }

    fun retireSession() {
        retired = true
        release()
    }

    private fun isSessionAndGenActive(gen: Long): Boolean =
        !retired && currentActiveSessionId == bridgeSessionId && gen == activeGeneration.get()

    @Volatile
    private var analyticsListener: AnalyticsListener? = null

    @Volatile
    private var playerListener: Player.Listener? = null

    @Volatile
    private var legacyReleasedByBridge: Boolean = false

    fun consumeLegacyReleased(): Boolean {
        val was = legacyReleasedByBridge
        legacyReleasedByBridge = false
        return was
    }

    private fun releaseLegacyControllerForMedia3() {
        legacyReleasedByBridge = true
        legacyController.release()
    }

    private val rendererMetricsObserver = VoxRendererMetricsObserver(isDebugBuild)

    fun isMedia3Active(): Boolean =
        activeBackend == VoxEngineBackend.MEDIA3 && sessionOwner != null && media3Adapter != null

    /**
     * Evaluates pre-prepare routing BEFORE allocating Media3.
     */
    fun shouldUseMedia3PrePrepare(
        mediaUri: String,
        isLocal: Boolean = false,
        isSabr: Boolean = false
    ): Boolean {
        if (!isDebugBuild || !VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled) {
            lastDecision = VoxRoutingDecision(
                backend = VoxEngineBackend.LEGACY,
                reason = "debug_opt_in_off_legacy_default"
            )
            return false
        }
        val decision = VoxHybridEngineRouter.evaluatePrePrepareRoute(
            VoxRoutingRequest(mediaUri = mediaUri, isLocal = isLocal, isSabr = isSabr)
        )
        lastDecision = decision
        return decision.backend == VoxEngineBackend.MEDIA3
    }

    /**
     * Ensures any prior Media3 session is torn down before Legacy handles adaptive/SABR/unsupported media.
     */
    fun ensureLegacySelectedChecked(reason: String = "legacy_route_selected"): VoxRouteGuardResult {
        if (releaseFailedSticky) {
            return VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
        }
        if (sessionOwner != null || exoPlayer != null) {
            release()
            if (!releaseConfirmedState || releaseFailedSticky) {
                return VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
            }
        }
        activeBackend = VoxEngineBackend.LEGACY
        lastDecision = VoxRoutingDecision(backend = VoxEngineBackend.LEGACY, reason = reason)
        lastActiveBackendLabel = VoxEngineBackend.LEGACY.name
        lastActiveRoutingReason = reason
        return VoxRouteGuardResult.LEGACY_SAFE
    }

    fun ensureLegacySelected(reason: String = "legacy_route_selected"): Boolean =
        ensureLegacySelectedChecked(reason) == VoxRouteGuardResult.LEGACY_SAFE

    fun isTerminalRestrictionReason(reason: String?): Boolean {
        if (reason.isNullOrBlank()) return false
        val lower = reason.lowercase(java.util.Locale.ROOT)
        return lower.contains("401") ||
            lower.contains("403") ||
            lower.contains("429") ||
            lower.contains("503") ||
            lower.contains("drm") ||
            lower.contains("protected") ||
            lower.contains("unauthorized") ||
            lower.contains("forbidden") ||
            lower.contains("permission") ||
            lower.contains("retry_after_exceeded") ||
            lower.contains("repeated_media") ||
            lower.contains("malformed") ||
            lower.contains("parser")
    }

    private enum class ErrorClass {
        TERMINAL_RESTRICTION,
        ALLOWLISTED_LOCAL_RECOVERABLE,
        UNKNOWN_NON_RECOVERABLE
    }

    private fun classifyPlaybackFailure(error: Throwable?): ErrorClass {
        if (error == null) return ErrorClass.UNKNOWN_NON_RECOVERABLE
        val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var curr: Throwable? = error
        var sawRecoverable = false
        for (depth in 0 until 16) {
            if (curr == null || !visited.add(curr)) break
            if (curr is SabrException) {
                if (curr.httpStatus == 401 || curr.httpStatus == 403 || curr.httpStatus == 429 || curr.httpStatus == 503) {
                    return ErrorClass.TERMINAL_RESTRICTION
                }
                if (isTerminalRestrictionReason(curr.reason) || isTerminalRestrictionReason(curr.message)) {
                    return ErrorClass.TERMINAL_RESTRICTION
                }
            }
            if (curr is HttpDataSource.InvalidResponseCodeException) {
                val code = curr.responseCode
                if (code == 401 || code == 403 || code == 429 || code == 503) {
                    return ErrorClass.TERMINAL_RESTRICTION
                }
            }
            if (curr is ParserException || curr is SecurityException) {
                return ErrorClass.TERMINAL_RESTRICTION
            }
            if (curr is PlaybackException || curr is VoxSanitizedMedia3Exception) {
                val code = if (curr is PlaybackException) curr.errorCode else (curr as VoxSanitizedMedia3Exception).errorCode
                if (code in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR ||
                    code in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
                ) {
                    return ErrorClass.TERMINAL_RESTRICTION
                }
                if (code == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                    code == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
                    code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    code == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                ) {
                    sawRecoverable = true
                }
            }
            val msg = curr.message
            if (isTerminalRestrictionReason(msg)) {
                return ErrorClass.TERMINAL_RESTRICTION
            }
            if (!msg.isNullOrBlank()) {
                val lower = msg.lowercase(java.util.Locale.ROOT)
                if (lower.contains("surface_unavailable") ||
                    lower.contains("media3_local_io_recoverable") ||
                    lower.contains("audio_track_init_recoverable") ||
                    lower.contains("decoder_init_recoverable")
                ) {
                    sawRecoverable = true
                }
            }
            curr = curr.cause
        }
        return if (sawRecoverable) {
            ErrorClass.ALLOWLISTED_LOCAL_RECOVERABLE
        } else {
            ErrorClass.UNKNOWN_NON_RECOVERABLE
        }
    }

    fun handlePostPrepareError(
        error: Throwable?,
        expectedGeneration: Long = activeGeneration.get(),
        onRecoverableFallback: (() -> Unit)? = null
    ): Boolean {
        synchronized(callbackLock) {
            if (retired || currentActiveSessionId != bridgeSessionId || expectedGeneration != activeGeneration.get() || !isMedia3Active()) {
                return false
            }
            lastError = error
            val errorClass = classifyPlaybackFailure(error)
            if (errorClass != ErrorClass.ALLOWLISTED_LOCAL_RECOVERABLE) {
                release()
                lastDecision = VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "terminal_error_blocked"
                )
                lastActiveBackendLabel = "BLOCKED"
                lastActiveRoutingReason = "terminal_error_blocked"
                return false
            }
            if (!fallbackGeneration.compareAndSet(-1L, expectedGeneration)) {
                return false
            }
            val res = ensureLegacySelectedChecked("recoverable_media3_error_fallback")
            if (res == VoxRouteGuardResult.LEGACY_SAFE) {
                onRecoverableFallback?.invoke()
                return true
            }
            return false
        }
    }

    fun prepareSabrVodChecked(
        mediaUri: String,
        sabrSourceFactory: (() -> androidx.media3.exoplayer.source.MediaSource)?,
        surfaceView: SurfaceView?,
        startPositionMs: Long = 0L,
        isLiveOrDvr: Boolean = false,
        isProtected: Boolean = false,
        hasUnsupportedVotRequirement: Boolean = false,
        compatibleConfig: Boolean = true,
        onRecoverableFallback: (() -> Unit)? = null
    ): VoxRouteGuardResult {
        if (releaseFailedSticky) {
            return VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
        }
        val userMedia3OptIn = try {
            com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData.instance(appContext).isMedia3ExperimentalSelected
        } catch (_: Throwable) {
            false
        }
        if (!userMedia3OptIn) {
            return ensureLegacySelectedChecked("opt_in_off_legacy_default")
        }
        val routingRequest = VoxRoutingRequest(
            mediaUri = mediaUri,
            isLocal = false,
            container = VoxMediaContainer.UNKNOWN,
            compatibleConfig = compatibleConfig,
            isSabr = true,
            isLiveOrDvr = isLiveOrDvr,
            isProtected = isProtected,
            hasUnsupportedVotRequirement = hasUnsupportedVotRequirement,
            syntheticSabrSourceFactory = sabrSourceFactory,
            allowAuthorizedMedia3SabrVod = sabrSourceFactory != null,
            userMedia3OptIn = userMedia3OptIn
        )
        val decision = VoxHybridEngineRouter.evaluatePrePrepareRoute(routingRequest)
        lastDecision = decision
        if (decision.backend != VoxEngineBackend.MEDIA3 || sabrSourceFactory == null) {
            return ensureLegacySelectedChecked(decision.reason)
        }
        if (surfaceView == null || surfaceView.holder == null) {
            return ensureLegacySelectedChecked("surface_unavailable")
        }
        if (sessionOwner != null || exoPlayer != null) {
            release()
            if (!releaseConfirmedState || releaseFailedSticky) {
                return VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
            }
        }
        releaseLegacyControllerForMedia3()

        val player = ExoPlayer.Builder(appContext).build()
        applySavedVideoProfile(player)
        val adapter = VoxMedia3PlayerEngineAdapter(player)
        val legacyAdapter = VoxLegacyExoPlayerControllerAdapter(legacyController)
        val activeRouter = VoxHybridEngineRouter(
            media3AdapterFactory = { adapter },
            legacyAdapterFactory = { legacyAdapter },
            votDuckingBridge = votBridge
        )
        val st = VoxAndroidSurfaceHandoffTarget(
            adapterProvider = { media3Adapter },
            holderResolver = { surfaceView.holder }
        )

        val gen = activeGeneration.incrementAndGet()
        fallbackGeneration.set(-1L)
        rendererMetricsObserver.attachGeneration(gen, VoxEngineBackend.MEDIA3.name)
        releaseConfirmedState = false
        audioTrackInitialized = false
        audioTrackSessionId = 0
        firstFrameRendered = false
        firstFrameMonoMs = 0L
        audioInitMonoMs = 0L
        lastError = null
        activeMediaUri = mediaUri

        val pListener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!isSessionAndGenActive(gen) || !isMedia3Active()) return
                uiSyncListener?.onMedia3UiStateChanged(
                    player.isPlaying,
                    playbackState == Player.STATE_BUFFERING,
                    getDurationMs()
                )
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isSessionAndGenActive(gen) || !isMedia3Active()) return
                uiSyncListener?.onMedia3UiStateChanged(
                    isPlaying,
                    player.playbackState == Player.STATE_BUFFERING,
                    getDurationMs()
                )
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (!isSessionAndGenActive(gen) || !isMedia3Active()) return
                uiSyncListener?.onMedia3UiStateChanged(
                    player.isPlaying,
                    player.playbackState == Player.STATE_BUFFERING,
                    getDurationMs()
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                handlePostPrepareError(error, gen, onRecoverableFallback)
            }
        }
        val aListener = createAnalyticsListener(player, gen)
        player.addListener(pListener)
        player.addAnalyticsListener(aListener)

        exoPlayer = player
        media3Adapter = adapter
        router = activeRouter
        surfaceTarget = st
        playerListener = pListener
        analyticsListener = aListener

        val owner = VoxAppPlayerSessionOwner(activeRouter, st, votBridge)
        sessionOwner = owner

        var prepareStage = "openSession"
        return try {
            owner.openSession(routingRequest, "tvapp_main_surface")
            prepareStage = "prepare"
            owner.prepare(routingRequest, startPositionMs)
            if (activeRouter.getPhase() == VoxSessionPhase.ERROR) {
                prepareStage = "post_prepare_error"
                throw activeRouter.getLastError()
                    ?: IllegalStateException("ADAPTER_PREPARE_FAILED_FAIL_CLOSED")
            }
            prepareStage = "play"
            owner.play()
            activeBackend = VoxEngineBackend.MEDIA3
            lastActiveBackendLabel = VoxEngineBackend.MEDIA3.name
            lastActiveRoutingReason = lastDecision?.reason ?: "MEDIA3_LOCAL_PROGRESSIVE"
            lastPrepareFailureDetail = "none"
            VoxRouteGuardResult.MEDIA3_HANDLED
        } catch (t: Throwable) {
            lastError = t
            val sanitizedType = (t as? VoxSanitizedMedia3Exception)?.errorType
            val causeType = t.cause?.javaClass?.simpleName ?: "none"
            val throwableType = t.javaClass.simpleName.ifBlank { "Throwable" }
            val detail = "$prepareStage:$throwableType:${sanitizedType ?: causeType}"
            lastPrepareFailureDetail = detail
            val errClass = classifyPlaybackFailure(t)
            try {
                android.util.Log.w(
                    "VoxMedia3Route",
                    "gen=$gen stage=$prepareStage errorClass=$errClass throwable=$throwableType " +
                        "errorType=${sanitizedType ?: "none"} cause=$causeType"
                )
            } catch (_: Throwable) {
            }
            release()
            if (!releaseConfirmedState || releaseFailedSticky) {
                return VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
            }
            if (t is java.util.concurrent.CancellationException || sanitizedType == "CancellationException") {
                ensureLegacySelectedChecked("cancelled_sabr_prepare")
            } else if (errClass == ErrorClass.ALLOWLISTED_LOCAL_RECOVERABLE) {
                ensureLegacySelectedChecked("recoverable_sabr_prepare_failed")
            } else {
                val reason = if (errClass == ErrorClass.TERMINAL_RESTRICTION) {
                    "terminal_sabr_prepare_failed"
                } else {
                    "unknown_sabr_prepare_failed"
                }
                lastDecision = VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = reason
                )
                lastActiveBackendLabel = "BLOCKED"
                lastActiveRoutingReason = reason
                VoxRouteGuardResult.BLOCKED_POLICY_DENIED
            }
        }
    }

    fun prepareUrlListChecked(
        urlList: List<String>?,
        surfaceView: SurfaceView?,
        startPositionMs: Long = 0L
    ): VoxRouteGuardResult {
        if (releaseFailedSticky) {
            return VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
        }
        if (urlList == null || urlList.size != 1) {
            return ensureLegacySelectedChecked(
                if (urlList.isNullOrEmpty()) "empty_url_list" else "multi_url_list_requires_legacy"
            )
        }

        val candidateUri = urlList[0].trim()
        val isLocal = candidateUri.startsWith("file://") ||
            candidateUri.startsWith("content://") ||
            candidateUri.startsWith("android.resource://")

        if (!shouldUseMedia3PrePrepare(candidateUri, isLocal = isLocal, isSabr = false)) {
            return ensureLegacySelectedChecked(lastDecision?.reason ?: "legacy_route_selected")
        }

        if (surfaceView == null || surfaceView.holder == null) {
            return ensureLegacySelectedChecked("surface_unavailable")
        }

        // Release any prior generation/session so two engines or stale owners never coexist.
        if (sessionOwner != null || exoPlayer != null) {
            release()
            if (!releaseConfirmedState || releaseFailedSticky) {
                return VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
            }
        }

        // Release legacy controller before starting Media3 so only one decoder/surface is active.
        releaseLegacyControllerForMedia3()

        val player = ExoPlayer.Builder(appContext).build()
        applySavedVideoProfile(player)
        val adapter = VoxMedia3PlayerEngineAdapter(player)
        val legacyAdapter = VoxLegacyExoPlayerControllerAdapter(legacyController)
        val activeRouter = VoxHybridEngineRouter(
            media3AdapterFactory = { adapter },
            legacyAdapterFactory = { legacyAdapter },
            votDuckingBridge = votBridge
        )
        val st = VoxAndroidSurfaceHandoffTarget(
            adapterProvider = { media3Adapter },
            holderResolver = { surfaceView.holder }
        )

        val gen = activeGeneration.incrementAndGet()
        rendererMetricsObserver.attachGeneration(gen, VoxEngineBackend.MEDIA3.name)
        releaseConfirmedState = false
        audioTrackInitialized = false
        audioTrackSessionId = 0
        firstFrameRendered = false
        firstFrameMonoMs = 0L
        audioInitMonoMs = 0L
        lastError = null
        activeMediaUri = candidateUri

        val listener = createAnalyticsListener(player, gen)
        player.addAnalyticsListener(listener)

        exoPlayer = player
        media3Adapter = adapter
        router = activeRouter
        surfaceTarget = st
        analyticsListener = listener

        val owner = VoxAppPlayerSessionOwner(activeRouter, st, votBridge)
        sessionOwner = owner

        return try {
            val req = VoxRoutingRequest(mediaUri = candidateUri, isLocal = true, isSabr = false)
            owner.openSession(req, "tvapp_main_surface")
            owner.prepare(req, startPositionMs)
            owner.play()
            activeBackend = VoxEngineBackend.MEDIA3
            lastActiveBackendLabel = VoxEngineBackend.MEDIA3.name
            lastActiveRoutingReason = lastDecision?.reason ?: "MEDIA3_LOCAL_PROGRESSIVE"
            VoxRouteGuardResult.MEDIA3_HANDLED
        } catch (t: Throwable) {
            lastError = t
            release()
            if (!releaseConfirmedState || releaseFailedSticky) {
                VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
            } else {
                VoxRouteGuardResult.LEGACY_SAFE
            }
        }
    }

    private fun createAnalyticsListener(player: ExoPlayer, gen: Long): AnalyticsListener {
        return object : AnalyticsListener {
            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long
            ) {
                if (!isSessionAndGenActive(gen)) return
                firstFrameRendered = true
                if (firstFrameMonoMs == 0L) {
                    firstFrameMonoMs = android.os.SystemClock.elapsedRealtime()
                }
                rendererMetricsObserver.onFirstFrameRendered(gen, firstFrameMonoMs)
                if (isMedia3Active()) {
                    uiSyncListener?.onMedia3FirstFrameRendered()
                }
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?
            ) {
                if (!isSessionAndGenActive(gen)) return
                rendererMetricsObserver.onVideoInputFormat(
                    gen,
                    format.width,
                    format.height,
                    format.frameRate,
                    format.sampleMimeType
                )
            }

            override fun onVideoSizeChanged(
                eventTime: AnalyticsListener.EventTime,
                videoSize: VideoSize
            ) {
                if (!isSessionAndGenActive(gen)) return
                rendererMetricsObserver.onRendererVideoSize(
                    gen,
                    videoSize.width,
                    videoSize.height,
                    videoSize.pixelWidthHeightRatio
                )
            }

            override fun onSurfaceSizeChanged(
                eventTime: AnalyticsListener.EventTime,
                width: Int,
                height: Int
            ) {
                if (!isSessionAndGenActive(gen)) return
                rendererMetricsObserver.onSurfaceSize(gen, width, height)
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                if (!isSessionAndGenActive(gen)) return
                rendererMetricsObserver.onVideoDecoderInitialized(gen, decoderName)
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                if (!isSessionAndGenActive(gen)) return
                rendererMetricsObserver.onAudioDecoderInitialized(gen, decoderName)
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?
            ) {
                if (!isSessionAndGenActive(gen)) return
                rendererMetricsObserver.onAudioInputFormat(
                    gen,
                    format.sampleRate,
                    format.channelCount,
                    format.sampleMimeType
                )
            }

            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig
            ) {
                if (!isSessionAndGenActive(gen)) return
                audioTrackInitialized = true
                if (audioInitMonoMs == 0L) {
                    audioInitMonoMs = android.os.SystemClock.elapsedRealtime()
                }
                if (audioTrackSessionId <= 0) {
                    val sid = player.audioSessionId
                    if (sid > 0) {
                        audioTrackSessionId = sid
                    }
                }
                val chCount = VoxRendererMetricsSnapshot.mapPcmChannelMaskToCount(
                    audioTrackConfig.encoding,
                    audioTrackConfig.channelConfig
                )
                val outRate = if (chCount > 0 && audioTrackConfig.sampleRate > 0) {
                    audioTrackConfig.sampleRate
                } else {
                    VoxRendererMetricsSnapshot.NOT_MEASURED_INT
                }
                rendererMetricsObserver.onAudioTrackInitialized(
                    gen,
                    audioTrackSessionId,
                    outRate,
                    chCount
                )
            }

            override fun onAudioSessionIdChanged(
                eventTime: AnalyticsListener.EventTime,
                audioSessionId: Int
            ) {
                if (!isSessionAndGenActive(gen)) return
                audioTrackSessionId = audioSessionId
                rendererMetricsObserver.onAudioSessionId(gen, audioSessionId)
            }
        }
    }

    data class VoxAppFeatureRequirements(
        val votRequired: Boolean,
        val voiceBoostRequired: Boolean,
        val subtitlesRequired: Boolean
    )

    @JvmOverloads
    fun prepareSabrFormatInfoFromAppStateChecked(
        formatInfo: MediaItemFormatInfo?,
        surfaceView: SurfaceView?,
        startPositionMs: Long = 0L,
        onRecoverableFallback: Runnable? = null,
        channelId: String? = null
    ): VoxRouteGuardResult {
        val reqs = resolveAppFeatureRequirements(appContext, channelId)
        return prepareSabrFormatInfoWithTransportForTesting(
            formatInfo = formatInfo,
            surfaceView = surfaceView,
            startPositionMs = startPositionMs,
            hasActiveVotRequirement = reqs.votRequired,
            voiceBoostEnabled = reqs.voiceBoostRequired,
            subtitlesRequired = reqs.subtitlesRequired,
            transportFactoryOverride = null,
            onRecoverableFallback = onRecoverableFallback
        )
    }

    internal fun resolveAppFeatureRequirements(
        context: Context,
        channelId: String? = null
    ): VoxAppFeatureRequirements {
        return try {
            val votData = com.liskovsoft.smartyoutubetv2.common.prefs.VotData.instance(context)
            val shadow = com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotShadowController.instance()
            val lastVotStatus = shadow?.lastState?.status
            val hasPendingOrReadyVot = lastVotStatus == com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState.Status.REQUESTING ||
                lastVotStatus == com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState.Status.WAITING ||
                lastVotStatus == com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState.Status.AUDIO_REQUIRED ||
                lastVotStatus == com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState.Status.PREPARING_AUDIO ||
                lastVotStatus == com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState.Status.UPLOADING ||
                lastVotStatus == com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotState.Status.READY
            val votBaseActive = (shadow?.isEnabled == true) ||
                (shadow?.isAutoStartOnNewVideo == true) ||
                hasPendingOrReadyVot ||
                votData.isAutoTranslateEnabled
            // isAutoActivateReadyTranslation (default=true) is subordinate to an active/auto/pending translation.
            val votReq = votBaseActive ||
                votData.isAutoSubtitlesEnabled ||
                votData.isPreferYoutubeAutoDub
            val vbReq = votData.isAudioBoosterEnabled
            val playerData = com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData.instance(context)
            val subFmt = playerData.getFormat(com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem.TYPE_SUBTITLE)
            val tempSubFmt = playerData.getTempSubtitleFormat()
            val lastSubFmt = playerData.lastSubtitleFormat
            val noneSub = com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem.SUBTITLE_NONE
            val hasSelectedSub = (subFmt != null && !noneSub.equals(subFmt)) ||
                (tempSubFmt != null && !noneSub.equals(tempSubFmt))
            val hasPerChannelSub = if (!playerData.isSubtitlesPerChannelEnabled) {
                false
            } else if (!channelId.isNullOrBlank()) {
                playerData.isSubtitlesPerChannelEnabled(channelId)
            } else {
                // Unknown channel: only infer subtitle requirement if ANY channel has per-channel
                // subtitles enabled or lastSubtitleFormat is non-NONE; empty override list + NONE is OFF.
                playerData.hasAnySubtitlesPerChannelEnabled() ||
                    (lastSubFmt != null && !noneSub.equals(lastSubFmt))
            }
            val subReq = votData.isAutoSubtitlesEnabled || hasSelectedSub || hasPerChannelSub
            VoxAppFeatureRequirements(votReq, vbReq, subReq)
        } catch (_: Throwable) {
            // Uncertain feature state fails safe to Legacy
            VoxAppFeatureRequirements(votRequired = true, voiceBoostRequired = true, subtitlesRequired = true)
        }
    }

    @JvmOverloads
    fun prepareSabrFormatInfoChecked(
        formatInfo: MediaItemFormatInfo?,
        surfaceView: SurfaceView?,
        startPositionMs: Long = 0L,
        hasActiveVotRequirement: Boolean = false,
        voiceBoostEnabled: Boolean = false,
        onRecoverableFallback: Runnable? = null,
        subtitlesRequired: Boolean = false
    ): VoxRouteGuardResult = prepareSabrFormatInfoWithTransportForTesting(
        formatInfo = formatInfo,
        surfaceView = surfaceView,
        startPositionMs = startPositionMs,
        hasActiveVotRequirement = hasActiveVotRequirement,
        voiceBoostEnabled = voiceBoostEnabled,
        subtitlesRequired = subtitlesRequired,
        transportFactoryOverride = null,
        onRecoverableFallback = onRecoverableFallback
    )

    internal fun prepareSabrFormatInfoWithTransportForTesting(
        formatInfo: MediaItemFormatInfo?,
        surfaceView: SurfaceView?,
        startPositionMs: Long = 0L,
        hasActiveVotRequirement: Boolean = false,
        voiceBoostEnabled: Boolean = false,
        subtitlesRequired: Boolean = false,
        transportFactoryOverride: DataSource.Factory? = null,
        onRecoverableFallback: Runnable? = null
    ): VoxRouteGuardResult {
        val routeGen = activeGeneration.incrementAndGet()
        val sabrTrackCount = formatInfo?.adaptiveFormats?.count {
            it != null && it.formatType == com.liskovsoft.mediaserviceinterfaces.data.MediaFormat.FORMAT_TYPE_SABR
        } ?: 0
        val subAvailCount = formatInfo?.subtitles?.size ?: 0
        val featureFlags = "vot=$hasActiveVotRequirement,vb=$voiceBoostEnabled,sub=$subtitlesRequired"

        if (releaseFailedSticky) {
            recordInitialRouteTelemetry(
                gen = routeGen,
                requested = VoxEngineBackend.LEGACY,
                active = VoxEngineBackend.LEGACY,
                reason = "blocked_release_failed",
                featureFlags = featureFlags,
                sabrTrackCount = sabrTrackCount,
                subtitleAvailCount = subAvailCount
            )
            return VoxRouteGuardResult.BLOCKED_RELEASE_FAILED
        }
        val userMedia3OptIn = try {
            com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData.instance(appContext).isMedia3ExperimentalSelected
        } catch (_: Throwable) {
            false
        }
        val requestedBackend = if (userMedia3OptIn) VoxEngineBackend.MEDIA3 else VoxEngineBackend.LEGACY
        if (!userMedia3OptIn) {
            val res = ensureLegacySelectedChecked("opt_in_off_legacy_default")
            recordInitialRouteTelemetry(
                gen = routeGen,
                requested = requestedBackend,
                active = activeBackend,
                reason = lastActiveRoutingReason,
                featureFlags = featureFlags,
                sabrTrackCount = sabrTrackCount,
                subtitleAvailCount = subAvailCount
            )
            return res
        }
        val mapped = VoxSabrFormatInfoMapper.mapVod(
            formatInfo = formatInfo,
            hasActiveVotRequirement = hasActiveVotRequirement,
            voiceBoostEnabled = voiceBoostEnabled,
            subtitlesRequired = subtitlesRequired
        )
        val result = when (mapped) {
            is VoxSabrFormatInfoMapper.VoxSabrMappingResult.PolicyDenied -> {
                lastDecision = VoxRoutingDecision(backend = VoxEngineBackend.LEGACY, reason = mapped.reason)
                lastActiveBackendLabel = "BLOCKED"
                lastActiveRoutingReason = mapped.reason
                VoxRouteGuardResult.BLOCKED_POLICY_DENIED
            }
            is VoxSabrFormatInfoMapper.VoxSabrMappingResult.LegacyFallback -> {
                ensureLegacySelectedChecked(mapped.reason)
            }
            is VoxSabrFormatInfoMapper.VoxSabrMappingResult.Eligible -> {
                val streamInfo = mapped.streamInfo
                val transportFactory = transportFactoryOverride
                    ?: com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxSabrTransportPolicy
                        .createDefaultHttpFactory(
                            streamInfo.connectTimeoutMs.toInt(),
                            streamInfo.readTimeoutMs.toInt()
                        )
                val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext).build()
                prepareSabrVodChecked(
                    mediaUri = mapped.mediaUri,
                    sabrSourceFactory = { VoxMedia3SabrMediaSource(streamInfo, transportFactory, bandwidthMeter) },
                    surfaceView = surfaceView,
                    startPositionMs = startPositionMs,
                    isLiveOrDvr = false,
                    isProtected = false,
                    hasUnsupportedVotRequirement = hasActiveVotRequirement,
                    compatibleConfig = true,
                    onRecoverableFallback = onRecoverableFallback?.let { cb -> { cb.run() } }
                )
            }
        }
        recordInitialRouteTelemetry(
            sessionId = bridgeSessionId,
            gen = routeGen,
            requested = requestedBackend,
            active = activeBackend,
            reason = lastActiveRoutingReason,
            featureFlags = featureFlags,
            sabrTrackCount = sabrTrackCount,
            subtitleAvailCount = subAvailCount
        )
        return result
    }

    fun recordDirectLegacyRoute(reason: String) {
        val routeGen = activeGeneration.incrementAndGet()
        val reqs = resolveAppFeatureRequirements(appContext, null)
        val featureFlags = "vot=${reqs.votRequired},vb=${reqs.voiceBoostRequired},sub=${reqs.subtitlesRequired}"
        recordInitialRouteTelemetry(
            sessionId = bridgeSessionId,
            gen = routeGen,
            requested = VoxEngineBackend.LEGACY,
            active = VoxEngineBackend.LEGACY,
            reason = reason,
            featureFlags = featureFlags,
            sabrTrackCount = 0,
            subtitleAvailCount = 0
        )
    }

    /**
     * Actual `PlaybackFragment.openUrlList(...)` prepare boundary.
     */
    fun prepareUrlListIfMedia3(
        urlList: List<String>?,
        surfaceView: SurfaceView?,
        startPositionMs: Long = 0L
    ): Boolean = prepareUrlListChecked(urlList, surfaceView, startPositionMs) == VoxRouteGuardResult.MEDIA3_HANDLED

    fun getPositionMs(): Long = media3Adapter?.getPositionMs() ?: 0L

    fun setPositionMs(positionMs: Long) {
        sessionOwner?.seekTo(positionMs)
    }

    fun getDurationMs(): Long {
        val d = exoPlayer?.duration ?: C.TIME_UNSET
        return if (d == C.TIME_UNSET) 0L else d
    }

    fun getVolume(): Float = exoPlayer?.volume ?: 1.0f

    fun setVolume(volume: Float) {
        exoPlayer?.volume = volume
    }

    fun setPlayWhenReady(play: Boolean) {
        if (play) {
            sessionOwner?.play()
        } else {
            sessionOwner?.pause()
        }
    }

    fun getPlayWhenReady(): Boolean = exoPlayer?.playWhenReady ?: false

    fun isPlaying(): Boolean = media3Adapter?.isPlayerActuallyPlaying() ?: false

    fun getBufferedPositionMs(): Long = exoPlayer?.bufferedPosition ?: 0L

    fun getActiveAdapter(): VoxMedia3PlayerEngineAdapter? = media3Adapter

    fun getSessionOwner(): VoxAppPlayerSessionOwner? = sessionOwner

    fun getPlayerForTesting(): Player? = exoPlayer

    internal fun getPlayerListenerForTesting(): Player.Listener? = playerListener

    fun getVotBridgeForTesting(): VoxAppPlayerVotDuckingBridge = votBridge

    fun runVotDuckAndRestoreForTesting(baseVol: Float): String {
        val p = exoPlayer ?: return "no_player"
        p.volume = baseVol
        val before = p.volume
        votBridge.onDuckRequested("qa_vot_test")
        val ducked = p.volume
        votBridge.onRestoreRequested("qa_vot_test_done")
        val restored = p.volume
        return "before=$before ducked=$ducked restored=$restored"
    }

    fun isReleaseConfirmed(): Boolean = releaseConfirmedState

    fun release() {
        val preOwner = sessionOwner
        val preGen = activeGeneration.get()
        val preAudioSid = audioTrackSessionId
        val preBackend = activeBackend.name
        activeGeneration.incrementAndGet()
        val player = exoPlayer
        val pListener = playerListener
        playerListener = null
        if (player != null && pListener != null) {
            try {
                player.removeListener(pListener)
            } catch (_: Throwable) {
            }
        }
        val listener = analyticsListener
        analyticsListener = null
        if (player != null && listener != null) {
            try {
                player.removeAnalyticsListener(listener)
            } catch (_: Throwable) {
            }
        }
        var confirmed: Boolean
        if (preOwner != null) {
            try {
                preOwner.release()
                confirmed = preOwner.isReleaseConfirmed()
            } catch (t: Throwable) {
                lastError = t
                confirmed = false
            }
            if (!confirmed) {
                releaseFailedSticky = true
                releaseConfirmedState = false
                if (isDebugBuild) {
                    recordReleaseTelemetry(
                        sessionId = bridgeSessionId,
                        gen = preGen,
                        confirmed = false,
                        audioSessionId = preAudioSid,
                        backend = preBackend,
                        outcome = "FAILED"
                    )
                }
                lastActiveBackendLabel = "RELEASE_FAILED"
                lastActiveRoutingReason = "release_failed"
                return
            }
            releaseFailedSticky = false
        } else {
            if (releaseFailedSticky) {
                releaseConfirmedState = false
                return
            }
            confirmed = true
        }
        releaseConfirmedState = confirmed
        if (isDebugBuild && preOwner != null) {
            recordReleaseTelemetry(
                sessionId = bridgeSessionId,
                gen = preGen,
                confirmed = confirmed,
                audioSessionId = preAudioSid,
                backend = preBackend,
                outcome = "CONFIRMED"
            )
        }
        rendererMetricsObserver.release()
        sessionOwner = null
        surfaceTarget = null
        router = null
        media3Adapter = null
        exoPlayer = null
        activeMediaUri = null
        activeBackend = VoxEngineBackend.LEGACY
        lastActiveBackendLabel = VoxEngineBackend.LEGACY.name
        lastActiveRoutingReason = "released_to_legacy"
        audioTrackInitialized = false
        audioTrackSessionId = 0
        firstFrameRendered = false
        firstFrameMonoMs = 0L
        audioInitMonoMs = 0L
    }

    fun getRendererMetricsSnapshotForTesting(): VoxRendererMetricsSnapshot {
        if (!isDebugBuild) return VoxRendererMetricsSnapshot.NOT_MEASURED
        val gen = activeGeneration.get()
        val counters = exoPlayer?.videoDecoderCounters?.also { it.ensureUpdated() }
        val rendered = counters?.renderedOutputBufferCount?.toLong() ?: VoxRendererMetricsSnapshot.NOT_MEASURED_LONG
        val dropped = counters?.droppedBufferCount?.toLong() ?: VoxRendererMetricsSnapshot.NOT_MEASURED_LONG
        val skipped = counters?.skippedOutputBufferCount?.toLong() ?: VoxRendererMetricsSnapshot.NOT_MEASURED_LONG
        return rendererMetricsObserver.snapshotWithCounters(gen, rendered, dropped, skipped)
    }

    interface Media3UiSyncListener {
        fun onMedia3UiStateChanged(isPlaying: Boolean, isBuffering: Boolean, durationMs: Long)
        fun onMedia3FirstFrameRendered()
    }

    @Volatile
    private var uiSyncListener: Media3UiSyncListener? = null

    fun setUiSyncListener(listener: Media3UiSyncListener?) {
        uiSyncListener = listener
    }

    fun getActiveGeneration(): Long = activeGeneration.get()

    fun isBuffering(): Boolean {
        val player = exoPlayer ?: return false
        return isMedia3Active() && player.playbackState == Player.STATE_BUFFERING
    }

    private fun applySavedVideoProfile(player: ExoPlayer) {
        val videoFormat = try {
            PlayerData.instance(appContext).getFormat(FormatItem.TYPE_VIDEO)
        } catch (_: Throwable) {
            null
        }
        val updated = applyVideoProfileToTrackSelectionParameters(player.trackSelectionParameters, videoFormat)
        if (updated != player.trackSelectionParameters) {
            player.trackSelectionParameters = updated
        }
    }

    internal fun applyVideoProfileToTrackSelectionParameters(
        params: TrackSelectionParameters,
        videoFormat: FormatItem?
    ): TrackSelectionParameters {
        if (videoFormat == null || videoFormat.isDefault || (videoFormat.width <= 0 && videoFormat.height <= 0)) {
            return params
        }
        val builder = params.buildUpon()
            .setMaxVideoSize(videoFormat.width, videoFormat.height)
            .setViewportSize(videoFormat.width, videoFormat.height, false)
            .setForceHighestSupportedBitrate(true)
        if (videoFormat.frameRate > 0f) {
            builder.setMaxVideoFrameRate(videoFormat.frameRate.toInt())
        }
        val codecHint = (videoFormat.track?.format?.codecs
            ?: videoFormat.title?.toString()
            ?: videoFormat.formatId
            ?: "").lowercase()
        when {
            codecHint.contains("av01") || codecHint.contains("av1") ->
                builder.setPreferredVideoMimeTypes(MimeTypes.VIDEO_AV1)
            codecHint.contains("vp9") || codecHint.contains("vp09") ->
                builder.setPreferredVideoMimeTypes(MimeTypes.VIDEO_VP9)
            codecHint.contains("avc") || codecHint.contains("h264") ->
                builder.setPreferredVideoMimeTypes(MimeTypes.VIDEO_H264)
        }
        return builder.build()
    }

    companion object {
        private val nextBridgeSessionId = AtomicLong(0L)
        @Volatile @JvmField var currentActiveSessionId: Long = 0L
        @Volatile @JvmField var lastReleasedSessionId: Long = 0L
        @Volatile @JvmField var lastReleasedGen: Long = 0L
        @Volatile @JvmField var lastReleaseConfirmed: Boolean = false
        @Volatile @JvmField var lastReleasedAudioSessionId: Int = 0
        @Volatile @JvmField var lastReleasedBackend: String = "NONE"
        @Volatile @JvmField var lastReleaseOutcome: String = "NONE"
        @Volatile @JvmField var lastActiveBackendLabel: String = "LEGACY"
        @Volatile @JvmField var lastActiveRoutingReason: String = "legacy_default"
        @Volatile @JvmField var lastInitialSessionId: Long = 0L
        @Volatile @JvmField var lastInitialRouteGen: Long = 0L
        @Volatile @JvmField var lastInitialRequestedBackend: String = "LEGACY"
        @Volatile @JvmField var lastInitialActiveBackend: String = "LEGACY"
        @Volatile @JvmField var lastInitialRoutingReason: String = "legacy_default"
        @Volatile @JvmField var lastInitialFeatureFlags: String = "none"
        @Volatile @JvmField var lastPrepareFailureDetail: String = "none"
        @Volatile @JvmField var lastInitialSubtitleAvailCount: Int = 0

        private val routeTelemetryLock = Any()

        @JvmStatic
        fun recordReleaseTelemetry(
            sessionId: Long,
            gen: Long,
            confirmed: Boolean,
            audioSessionId: Int,
            backend: String,
            outcome: String
        ) {
            synchronized(routeTelemetryLock) {
                if (sessionId < lastReleasedSessionId || (sessionId == lastReleasedSessionId && gen < lastReleasedGen)) {
                    return
                }
                lastReleasedSessionId = sessionId
                lastReleasedGen = gen
                lastReleaseConfirmed = confirmed
                lastReleasedAudioSessionId = audioSessionId
                lastReleasedBackend = backend
                lastReleaseOutcome = outcome
            }
        }

        @JvmStatic
        fun recordInitialRouteTelemetry(
            gen: Long,
            requested: VoxEngineBackend,
            active: VoxEngineBackend,
            reason: String,
            featureFlags: String,
            sabrTrackCount: Int,
            subtitleAvailCount: Int,
            sessionId: Long = currentActiveSessionId.coerceAtLeast(1L)
        ) {
            synchronized(routeTelemetryLock) {
                if (sessionId < lastInitialSessionId || (sessionId == lastInitialSessionId && gen < lastInitialRouteGen)) {
                    return
                }
                lastInitialSessionId = sessionId
                lastInitialRouteGen = gen
                lastInitialRequestedBackend = requested.name
                lastInitialActiveBackend = active.name
                lastInitialRoutingReason = reason
                lastInitialFeatureFlags = featureFlags
                lastInitialSubtitleAvailCount = subtitleAvailCount
            }
            try {
                android.util.Log.i(
                    "VoxMedia3Route",
                    "sessionId=$sessionId gen=$gen stage=PREPARE requested=${requested.name} active=${active.name} " +
                        "reason=$reason flags=$featureFlags sabrTracks=$sabrTrackCount subAvail=$subtitleAvailCount"
                )
            } catch (_: Throwable) {
                // Unit test environment without Android Log stub
            }
        }
    }
}
