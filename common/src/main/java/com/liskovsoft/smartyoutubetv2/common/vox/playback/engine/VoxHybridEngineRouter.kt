package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.source.MediaSource
import java.util.Locale

/**
 * Target playback backend chosen by [VoxHybridEngineRouter] before `prepare()`.
 */
enum class VoxEngineBackend {
    LEGACY,
    MEDIA3
}

/**
 * Coarse media container / manifest classification used for pre-prepare routing.
 */
enum class VoxMediaContainer {
    MP4,
    MKV,
    WEBM,
    DASH,
    HLS,
    SMOOTH_STREAMING,
    UNKNOWN
}

/**
 * Lifecycle stage of a routed session inside [VoxHybridEngineRouter].
 */
enum class VoxSessionPhase {
    PRE_PREPARE,
    PREPARING,
    ACTIVE_PLAYBACK,
    ENDED,
    ERROR,
    RELEASED
}

/**
 * Stage at which [VoxHybridEngineRouter.tryHandleErrorWithFallback] is evaluated.
 */
enum class VoxFallbackStage {
    PRE_PREPARE,
    PREPARE_FAILURE,
    ACTIVE_PLAYBACK
}

/**
 * Immutable input descriptor evaluated by [VoxHybridEngineRouter] before `prepare()`.
 */
data class VoxRoutingRequest(
    val mediaUri: String,
    val isLocal: Boolean = false,
    val container: VoxMediaContainer = VoxHybridEngineRouter.inferContainerFromUri(mediaUri),
    val compatibleConfig: Boolean = true,
    val isSabr: Boolean = false,
    val isLiveOrDvr: Boolean = false,
    val isAdaptiveOrMerged: Boolean = false,
    val isProtected: Boolean = false,
    val hasUnsupportedVotRequirement: Boolean = false,
    val allowIsolatedSyntheticSabr: Boolean = false,
    val syntheticSabrSourceFactory: (() -> MediaSource)? = null,
    val allowIsolatedLoopbackFixture: Boolean = false,
    val allowAuthorizedMedia3SabrVod: Boolean = false,
    val userMedia3OptIn: Boolean = false
) {
    companion object {
        @JvmStatic
        fun fromUri(mediaUri: String): VoxRoutingRequest {
            return VoxRoutingRequest(
                mediaUri = mediaUri,
                isLocal = VoxHybridEngineRouter.isLocalScheme(mediaUri),
                container = VoxHybridEngineRouter.inferContainerFromUri(mediaUri),
                compatibleConfig = true
            )
        }
    }
}

/**
 * Deterministic pre-prepare routing verdict.
 */
data class VoxRoutingDecision(
    val backend: VoxEngineBackend,
    val reason: String,
    val prePrepareOnly: Boolean = true
)

/**
 * Result of an attempted mid-session engine re-evaluation / swap.
 */
data class VoxMidSessionSwapResult(
    val swapAllowed: Boolean,
    val activeBackend: VoxEngineBackend,
    val reason: String
)

/**
 * Result of [VoxHybridEngineRouter.tryHandleErrorWithFallback] across session stages.
 */
data class VoxFallbackResult(
    val handled: Boolean,
    val stage: VoxFallbackStage,
    val backendBefore: VoxEngineBackend,
    val backendAfter: VoxEngineBackend,
    val reason: String
)

/**
 * Shared [VoxPlayerEngineAdapter] hybrid routing seam (host-only prototype; zero production hooks).
 *
 * Policy:
 * - Defaults to [VoxEngineBackend.LEGACY] for ALL inputs when
 *   [VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled] is `false`.
 * - Allows [VoxEngineBackend.MEDIA3] ONLY when the experimental flag is `true` AND the input
 *   matches an allowlisted offline local progressive format (`MP4`, `MKV`, or `WEBM`,
 *   `isLocal == true`, compatible config, and zero SABR/Live/DVR/adaptive/DRM/VOT-unsupported
 *   requirements).
 * - Routes SABR, Live/DVR, DASH/HLS/SmoothStreaming, unknown, protected, or incompatible configs
 *   to [VoxEngineBackend.LEGACY] BEFORE `prepare()`.
 * - Forbids mid-session engine swaps once past pre-prepare (`PREPARING` or `hasEnteredActivePlayback`).
 * - Treats any `ACTIVE_PLAYBACK` error as TERMINAL for the session (unduck once, release active
 *   adapter, enter `ERROR`, zero implicit mid-session fallback); explicit legacy retry is permitted
 *   ONLY via a new `prepare(...)` session after verified teardown (`releaseConfirmed == true`).
 * - Fails closed on any `release()`, factory, or `prepare()` failure without constructing a
 *   second engine or double-unducking VOT.
 */
class VoxHybridEngineRouter @JvmOverloads constructor(
    private val media3AdapterFactory: () -> VoxPlayerEngineAdapter,
    private val legacyAdapterFactory: () -> VoxPlayerEngineAdapter,
    private val votDuckingBridge: VotDuckingBridge? = null
) : VoxPlayerEngineAdapter {

    companion object {
        private val ALLOWLISTED_MEDIA3_CONTAINERS = setOf(
            VoxMediaContainer.MP4,
            VoxMediaContainer.MKV,
            VoxMediaContainer.WEBM
        )

        private val ADAPTIVE_CONTAINERS = setOf(
            VoxMediaContainer.DASH,
            VoxMediaContainer.HLS,
            VoxMediaContainer.SMOOTH_STREAMING
        )

        @JvmStatic
        fun isLocalScheme(mediaUri: String): Boolean {
            val trimmed = mediaUri.trim()
            if (trimmed.isEmpty()) return false
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx <= 0) return false
            val scheme = trimmed.substring(0, colonIdx).lowercase(Locale.ROOT)
            return scheme == "file" || scheme == "content"
        }

        @JvmStatic
        fun isIsolatedSyntheticSabrUri(mediaUri: String): Boolean {
            val lower = mediaUri.trim().lowercase(Locale.ROOT)
            return lower.startsWith("sabr://vod/") || lower.startsWith("sabr://synthetic/")
        }

        @JvmStatic
        fun isAllowlistedLoopbackUri(mediaUri: String): Boolean {
            val trimmed = mediaUri.trim()
            if (trimmed.isEmpty()) return false
            return try {
                val uri = java.net.URI(trimmed)
                val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
                if (scheme != "http") return false
                if (!uri.userInfo.isNullOrEmpty()) return false
                val host = uri.host?.lowercase(Locale.ROOT) ?: return false
                if (host != "127.0.0.1" && host != "localhost") return false
                if (uri.port <= 0) return false
                !uri.path.isNullOrBlank()
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun validateLoopbackRedirect(targetUri: String): Boolean {
            return isAllowlistedLoopbackUri(targetUri)
        }

        @JvmStatic
        fun inferContainerFromUri(mediaUri: String): VoxMediaContainer {
            val cleaned = mediaUri.trim()
                .substringBefore('#')
                .substringBefore('?')
                .lowercase(Locale.ROOT)
            return when {
                cleaned.endsWith(".mpd") -> VoxMediaContainer.DASH
                cleaned.endsWith(".m3u8") || cleaned.endsWith(".m3u") -> VoxMediaContainer.HLS
                cleaned.endsWith(".ism") || cleaned.endsWith(".isml") -> VoxMediaContainer.SMOOTH_STREAMING
                cleaned.endsWith(".mp4") || cleaned.endsWith(".m4v") -> VoxMediaContainer.MP4
                cleaned.endsWith(".mkv") -> VoxMediaContainer.MKV
                cleaned.endsWith(".webm") -> VoxMediaContainer.WEBM
                else -> VoxMediaContainer.UNKNOWN
            }
        }

        @JvmStatic
        fun evaluatePrePrepareRoute(request: VoxRoutingRequest): VoxRoutingDecision {
            val bypassGlobalSeamForUserSabrVod =
                request.isSabr && request.allowAuthorizedMedia3SabrVod && request.userMedia3OptIn
            if (!VoxEngineLifecycleCoordinator.media3AdapterSeamEnabled && !bypassGlobalSeamForUserSabrVod) {
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "FLAG_MEDIA3_ADAPTER_SEAM_DISABLED"
                )
            }
            if (request.mediaUri.isBlank()) {
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "BLANK_OR_EMPTY_URI"
                )
            }
            if (request.isSabr) {
                if (request.allowIsolatedSyntheticSabr &&
                    request.syntheticSabrSourceFactory != null &&
                    isIsolatedSyntheticSabrUri(request.mediaUri) &&
                    !request.isLiveOrDvr &&
                    !request.isProtected &&
                    request.compatibleConfig &&
                    !request.hasUnsupportedVotRequirement
                ) {
                    return VoxRoutingDecision(
                        backend = VoxEngineBackend.MEDIA3,
                        reason = "ISOLATED_SYNTHETIC_SABR_TEST_HARNESS"
                    )
                }
                if (request.allowAuthorizedMedia3SabrVod &&
                    request.syntheticSabrSourceFactory != null &&
                    !request.isLiveOrDvr &&
                    !request.isProtected &&
                    request.compatibleConfig &&
                    !request.hasUnsupportedVotRequirement
                ) {
                    return VoxRoutingDecision(
                        backend = VoxEngineBackend.MEDIA3,
                        reason = "ELIGIBLE_AUTHORIZED_SABR_VOD_MEDIA3"
                    )
                }
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "SABR_REQUIRES_LEGACY"
                )
            }
            if (request.isLiveOrDvr) {
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "LIVE_OR_DVR_REQUIRES_LEGACY"
                )
            }
            val uriInferredContainer = inferContainerFromUri(request.mediaUri)
            val isM1Loopback = request.allowIsolatedLoopbackFixture && isAllowlistedLoopbackUri(request.mediaUri)
            val isM1Adaptive = isM1Loopback && (
                request.container == VoxMediaContainer.DASH ||
                    request.container == VoxMediaContainer.HLS ||
                    uriInferredContainer == VoxMediaContainer.DASH ||
                    uriInferredContainer == VoxMediaContainer.HLS
                )
            if ((request.isAdaptiveOrMerged ||
                    request.container in ADAPTIVE_CONTAINERS ||
                    uriInferredContainer in ADAPTIVE_CONTAINERS) && !isM1Adaptive
            ) {
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "ADAPTIVE_OR_MERGED_STREAM_REQUIRES_LEGACY"
                )
            }
            if (request.isProtected) {
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "PROTECTED_OR_DRM_REQUIRES_LEGACY"
                )
            }
            if (!request.compatibleConfig) {
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "INCOMPATIBLE_CONFIG_REQUIRES_LEGACY"
                )
            }
            if (request.hasUnsupportedVotRequirement) {
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "UNSUPPORTED_VOT_REQUIREMENT_REQUIRES_LEGACY"
                )
            }
            if (!request.isLocal || !isLocalScheme(request.mediaUri)) {
                if (isM1Loopback && (request.container in ALLOWLISTED_MEDIA3_CONTAINERS || isM1Adaptive)) {
                    return VoxRoutingDecision(
                        backend = VoxEngineBackend.MEDIA3,
                        reason = "ELIGIBLE_LOOPBACK_M1_${request.container.name}"
                    )
                }
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "NON_LOCAL_SOURCE_REQUIRES_LEGACY"
                )
            }
            if (request.container !in ALLOWLISTED_MEDIA3_CONTAINERS) {
                return VoxRoutingDecision(
                    backend = VoxEngineBackend.LEGACY,
                    reason = "CONTAINER_NOT_ALLOWLISTED_FOR_MEDIA3"
                )
            }
            return VoxRoutingDecision(
                backend = VoxEngineBackend.MEDIA3,
                reason = "ELIGIBLE_LOCAL_PROGRESSIVE_${request.container.name}"
            )
        }
    }

    @Volatile
    private var phase: VoxSessionPhase = VoxSessionPhase.PRE_PREPARE

    @Volatile
    private var lockedBackend: VoxEngineBackend = VoxEngineBackend.LEGACY

    @Volatile
    private var activeAdapter: VoxPlayerEngineAdapter? = null

    @Volatile
    private var coordinator: VoxEngineLifecycleCoordinator? = null

    @Volatile
    private var hasEnteredActivePlayback: Boolean = false

    @Volatile
    private var fallbackAttemptedForSession: Boolean = false

    @Volatile
    private var priorReleaseFailed: Boolean = false

    @Volatile
    private var lastPreparedUri: String? = null

    @Volatile
    private var lastDecision: VoxRoutingDecision? = null

    @Volatile
    private var lastRouterError: Throwable? = null

    fun getPhase(): VoxSessionPhase {
        refreshSessionState()
        return phase
    }

    fun getActiveBackend(): VoxEngineBackend {
        refreshSessionState()
        return lockedBackend
    }

    fun getActiveCoordinator(): VoxEngineLifecycleCoordinator? = coordinator

    fun getActiveAdapter(): VoxPlayerEngineAdapter? = activeAdapter

    fun getLastRoutingDecision(): VoxRoutingDecision? = lastDecision

    override fun isReleaseConfirmed(): Boolean = !priorReleaseFailed && (coordinator?.isReleaseConfirmed() ?: true)

    fun hasEnteredActivePlayback(): Boolean {
        refreshSessionState()
        return hasEnteredActivePlayback
    }

    fun canSwapEngineMidSession(): Boolean {
        refreshSessionState()
        return phase == VoxSessionPhase.PRE_PREPARE && !hasEnteredActivePlayback && !priorReleaseFailed
    }

    @Synchronized
    fun requestMidSessionEngineSwap(newRequest: VoxRoutingRequest): VoxMidSessionSwapResult {
        refreshSessionState()
        if (phase == VoxSessionPhase.RELEASED) {
            return VoxMidSessionSwapResult(
                swapAllowed = false,
                activeBackend = lockedBackend,
                reason = "ROUTER_RELEASED"
            )
        }
        if (priorReleaseFailed || phase == VoxSessionPhase.ERROR) {
            return VoxMidSessionSwapResult(
                swapAllowed = false,
                activeBackend = lockedBackend,
                reason = "SESSION_TERMINAL_ERROR"
            )
        }
        if (phase != VoxSessionPhase.PRE_PREPARE || hasEnteredActivePlayback) {
            val lockReason = if (hasEnteredActivePlayback) {
                "NO_MID_SESSION_SWAP_ACTIVE_PLAYBACK_LOCKED"
            } else {
                "NO_MID_SESSION_SWAP_PAST_PRE_PREPARE_LOCKED"
            }
            return VoxMidSessionSwapResult(
                swapAllowed = false,
                activeBackend = lockedBackend,
                reason = lockReason
            )
        }
        val decision = evaluatePrePrepareRoute(newRequest)
        return VoxMidSessionSwapResult(
            swapAllowed = true,
            activeBackend = decision.backend,
            reason = decision.reason
        )
    }

    @Synchronized
    @JvmOverloads
    fun prepare(request: VoxRoutingRequest, startPositionMs: Long = 0L): VoxRoutingDecision {
        refreshSessionState()
        if (phase == VoxSessionPhase.RELEASED) {
            return VoxRoutingDecision(lockedBackend, "ROUTER_RELEASED")
        }

        // Release any previous session adapter cleanly before preparing a new source;
        // never share or transfer an active Surface/AudioTrack/MediaCodec across backends.
        if (!releaseCurrentSessionOnly()) {
            hasEnteredActivePlayback = false
            phase = VoxSessionPhase.ERROR
            val failDecision = VoxRoutingDecision(lockedBackend, "PRIOR_SESSION_RELEASE_FAILED_FAIL_CLOSED")
            lastDecision = failDecision
            return failDecision
        }

        val decision = evaluatePrePrepareRoute(request)
        lastDecision = decision
        lockedBackend = decision.backend
        lastPreparedUri = request.mediaUri
        lastRouterError = null
        hasEnteredActivePlayback = false
        fallbackAttemptedForSession = (decision.backend == VoxEngineBackend.LEGACY)
        phase = VoxSessionPhase.PREPARING

        val selectedAdapter = try {
            when (decision.backend) {
                VoxEngineBackend.MEDIA3 -> media3AdapterFactory()
                VoxEngineBackend.LEGACY -> legacyAdapterFactory()
            }
        } catch (t: Throwable) {
            lastRouterError = sanitizeRouterThrowable(t)
            phase = VoxSessionPhase.ERROR
            val failDecision = VoxRoutingDecision(decision.backend, "ADAPTER_FACTORY_FAILED_FAIL_CLOSED")
            lastDecision = failDecision
            return failDecision
        }

        val sessionCoordinator = VoxEngineLifecycleCoordinator(
            activeAdapter = selectedAdapter,
            legacyFallbackFactory = legacyAdapterFactory,
            votDuckingBridge = votDuckingBridge,
            initialUsingLegacy = (decision.backend == VoxEngineBackend.LEGACY)
        )
        (selectedAdapter as? VoxMedia3PlayerEngineAdapter)?.attachCoordinator(sessionCoordinator)

        activeAdapter = selectedAdapter
        coordinator = sessionCoordinator

        try {
            if (decision.backend == VoxEngineBackend.MEDIA3 && request.syntheticSabrSourceFactory != null) {
                val sabrSource = request.syntheticSabrSourceFactory.invoke()
                sessionCoordinator.prepareMediaSource(
                    request.mediaUri,
                    sabrSource,
                    startPositionMs.coerceAtLeast(0L)
                )
            } else {
                sessionCoordinator.prepare(request.mediaUri, startPositionMs.coerceAtLeast(0L))
            }
        } catch (t: Throwable) {
            lastRouterError = sanitizeRouterThrowable(t)
            releaseCurrentSessionOnly()
            phase = VoxSessionPhase.ERROR
            val failDecision = VoxRoutingDecision(decision.backend, "ADAPTER_PREPARE_FAILED_FAIL_CLOSED")
            lastDecision = failDecision
            return failDecision
        }

        refreshSessionState()
        return decision
    }

    override fun prepare(mediaUri: String, startPositionMs: Long) {
        prepare(VoxRoutingRequest.fromUri(mediaUri), startPositionMs)
    }

    @Synchronized
    override fun play() {
        refreshSessionState()
        if (phase == VoxSessionPhase.RELEASED || phase == VoxSessionPhase.ERROR) return
        val coord = coordinator ?: return
        coord.play()
        refreshSessionState()
    }

    @Synchronized
    override fun pause() {
        refreshSessionState()
        if (phase == VoxSessionPhase.RELEASED || phase == VoxSessionPhase.ERROR) return
        val coord = coordinator ?: return
        coord.pause()
        refreshSessionState()
    }

    @Synchronized
    override fun seekTo(positionMs: Long) {
        refreshSessionState()
        if (phase == VoxSessionPhase.RELEASED || phase == VoxSessionPhase.ERROR) return
        coordinator?.seekTo(positionMs)
    }

    @Synchronized
    fun seekToWithGeneration(positionMs: Long): Long {
        refreshSessionState()
        if (phase == VoxSessionPhase.RELEASED || phase == VoxSessionPhase.ERROR) return -1L
        return coordinator?.seekTo(positionMs) ?: -1L
    }

    @Synchronized
    fun setVotTranslationActive(active: Boolean) {
        refreshSessionState()
        if (phase == VoxSessionPhase.RELEASED || phase == VoxSessionPhase.ERROR) return
        coordinator?.setVotTranslationActive(active)
    }

    @Synchronized
    @JvmOverloads
    fun tryHandleErrorWithFallback(
        error: Throwable,
        mediaUri: String = lastPreparedUri ?: "",
        resumePositionMs: Long = getPositionMs()
    ): VoxFallbackResult {
        refreshSessionState()
        val stage = currentFallbackStage()
        val backendBefore = lockedBackend

        if (phase == VoxSessionPhase.RELEASED) {
            return VoxFallbackResult(
                handled = false,
                stage = stage,
                backendBefore = backendBefore,
                backendAfter = backendBefore,
                reason = "ROUTER_RELEASED"
            )
        }
        if (phase == VoxSessionPhase.PRE_PREPARE) {
            // Never call prepare() before pre-prepare routing has chosen an engine.
            return VoxFallbackResult(
                handled = false,
                stage = VoxFallbackStage.PRE_PREPARE,
                backendBefore = backendBefore,
                backendAfter = backendBefore,
                reason = "PRE_PREPARE_NO_ADAPTER_PREPARED"
            )
        }
        if (phase == VoxSessionPhase.ERROR) {
            return VoxFallbackResult(
                handled = false,
                stage = stage,
                backendBefore = backendBefore,
                backendAfter = backendBefore,
                reason = "SESSION_TERMINAL_ERROR_NO_DOUBLE_FALLBACK"
            )
        }

        val coord = coordinator
        if (stage == VoxFallbackStage.ACTIVE_PLAYBACK || hasEnteredActivePlayback) {
            coord?.tryHandleErrorWithFallback(error, mediaUri, resumePositionMs)
            if (coord?.hasReleaseFailed() == true) {
                priorReleaseFailed = true
            }
            lastRouterError = coord?.getLastError() ?: sanitizeRouterThrowable(error)
            phase = VoxSessionPhase.ERROR
            hasEnteredActivePlayback = true
            return VoxFallbackResult(
                handled = false,
                stage = VoxFallbackStage.ACTIVE_PLAYBACK,
                backendBefore = backendBefore,
                backendAfter = lockedBackend,
                reason = if (priorReleaseFailed) {
                    "ACTIVE_PLAYBACK_TERMINAL_ERROR_RELEASE_FAILED"
                } else {
                    "ACTIVE_PLAYBACK_TERMINAL_ERROR_TEARDOWN"
                }
            )
        }

        if (backendBefore == VoxEngineBackend.LEGACY ||
            fallbackAttemptedForSession ||
            coord == null ||
            coord.isUsingLegacyFallback()
        ) {
            fallbackAttemptedForSession = true
            coord?.tryHandleErrorWithFallback(error, mediaUri, resumePositionMs)
            if (coord?.hasReleaseFailed() == true) {
                priorReleaseFailed = true
            }
            lastRouterError = coord?.getLastError() ?: sanitizeRouterThrowable(error)
            phase = VoxSessionPhase.ERROR
            return VoxFallbackResult(
                handled = false,
                stage = stage,
                backendBefore = backendBefore,
                backendAfter = lockedBackend,
                reason = "ALREADY_ON_LEGACY_NO_DOUBLE_PREPARE"
            )
        }

        fallbackAttemptedForSession = true
        val handled = coord.tryHandleErrorWithFallback(error, mediaUri, resumePositionMs)
        if (coord.hasReleaseFailed()) {
            priorReleaseFailed = true
        }
        if (handled) {
            lockedBackend = VoxEngineBackend.LEGACY
            hasEnteredActivePlayback = false
            phase = VoxSessionPhase.PREPARING
            return VoxFallbackResult(
                handled = true,
                stage = stage,
                backendBefore = VoxEngineBackend.MEDIA3,
                backendAfter = VoxEngineBackend.LEGACY,
                reason = "MEDIA3_PREPARE_FAILURE_FALLBACK_TO_LEGACY"
            )
        }

        lastRouterError = coord.getLastError() ?: sanitizeRouterThrowable(error)
        phase = VoxSessionPhase.ERROR
        return VoxFallbackResult(
            handled = false,
            stage = stage,
            backendBefore = backendBefore,
            backendAfter = lockedBackend,
            reason = if (priorReleaseFailed) {
                "MEDIA3_RELEASE_FAILED_FAIL_CLOSED"
            } else {
                "FALLBACK_REJECTED_FAIL_CLOSED"
            }
        )
    }

    @Synchronized
    override fun release() {
        if (phase == VoxSessionPhase.RELEASED) return
        phase = VoxSessionPhase.RELEASED
        hasEnteredActivePlayback = false
        releaseCurrentSessionOnly()
    }

    @Synchronized
    override fun getState(): EngineState {
        if (phase == VoxSessionPhase.RELEASED) {
            return if (priorReleaseFailed) EngineState.ERROR else EngineState.RELEASED
        }
        refreshSessionState()
        if (phase == VoxSessionPhase.ERROR || priorReleaseFailed) {
            return EngineState.ERROR
        }
        return coordinator?.getState() ?: EngineState.IDLE
    }

    @Synchronized
    override fun getPositionMs(): Long {
        if (phase == VoxSessionPhase.RELEASED || phase == VoxSessionPhase.ERROR) return 0L
        return coordinator?.getPositionMs() ?: 0L
    }

    @Synchronized
    override fun getLastError(): Throwable? {
        return coordinator?.getLastError() ?: lastRouterError
    }

    private fun currentFallbackStage(): VoxFallbackStage {
        return when {
            phase == VoxSessionPhase.PRE_PREPARE -> VoxFallbackStage.PRE_PREPARE
            hasEnteredActivePlayback -> VoxFallbackStage.ACTIVE_PLAYBACK
            else -> VoxFallbackStage.PREPARE_FAILURE
        }
    }

    private fun refreshSessionState() {
        if (phase == VoxSessionPhase.RELEASED || phase == VoxSessionPhase.ERROR) return
        val coord = coordinator ?: return
        if (coord.hasReleaseFailed()) {
            priorReleaseFailed = true
        }
        if (coord.hasEnteredActivePlayback()) {
            hasEnteredActivePlayback = true
        }
        if (coord.isTerminalError()) {
            lastRouterError = coord.getLastError() ?: lastRouterError
            phase = VoxSessionPhase.ERROR
            return
        }
        if (coord.isUsingLegacyFallback() && lockedBackend == VoxEngineBackend.MEDIA3) {
            lockedBackend = VoxEngineBackend.LEGACY
            fallbackAttemptedForSession = true
            hasEnteredActivePlayback = false
        }
        val adapter = activeAdapter
        val adapterEnteredPlayback = if (lockedBackend == VoxEngineBackend.MEDIA3 && !coord.isUsingLegacyFallback()) {
            (adapter as? VoxMedia3PlayerEngineAdapter)?.hasEnteredActivePlayback() == true
        } else {
            false
        }
        val state = coord.getState()
        if (adapterEnteredPlayback ||
            coord.hasEnteredActivePlayback() ||
            state == EngineState.PLAYING ||
            state == EngineState.PAUSED
        ) {
            hasEnteredActivePlayback = true
        }
        phase = when (state) {
            EngineState.RELEASED -> if (coord.isTerminalError()) VoxSessionPhase.ERROR else VoxSessionPhase.RELEASED
            EngineState.ERROR -> VoxSessionPhase.ERROR
            EngineState.ENDED -> VoxSessionPhase.ENDED
            EngineState.PLAYING, EngineState.PAUSED -> VoxSessionPhase.ACTIVE_PLAYBACK
            EngineState.READY -> if (hasEnteredActivePlayback) {
                VoxSessionPhase.ACTIVE_PLAYBACK
            } else {
                VoxSessionPhase.PREPARING
            }
            EngineState.PREPARING, EngineState.BUFFERING -> VoxSessionPhase.PREPARING
            EngineState.IDLE -> if (phase == VoxSessionPhase.PRE_PREPARE) {
                VoxSessionPhase.PRE_PREPARE
            } else {
                VoxSessionPhase.PREPARING
            }
        }
    }

    private fun releaseCurrentSessionOnly(): Boolean {
        if (priorReleaseFailed) {
            return false
        }
        val coord = coordinator
        val adapter = activeAdapter
        coordinator = null
        activeAdapter = null
        if (coord != null) {
            if (coord.hasReleaseFailed()) {
                priorReleaseFailed = true
                lastRouterError = coord.getLastError() ?: lastRouterError
                return false
            }
            val confirmed = try {
                coord.release()
                coord.isReleaseConfirmed()
            } catch (t: Throwable) {
                lastRouterError = sanitizeRouterThrowable(t)
                false
            }
            if (!confirmed || coord.hasReleaseFailed()) {
                priorReleaseFailed = true
                lastRouterError = coord.getLastError() ?: lastRouterError
                return false
            }
            return true
        }
        if (adapter != null) {
            val confirmed = try {
                adapter.release()
                adapter.isReleaseConfirmed()
            } catch (t: Throwable) {
                lastRouterError = sanitizeRouterThrowable(t)
                false
            }
            if (!confirmed) {
                priorReleaseFailed = true
                return false
            }
        }
        return true
    }

    private fun sanitizeRouterThrowable(t: Throwable): Throwable {
        if (t is VoxSanitizedMedia3Exception) return t
        if (t is PlaybackException) {
            return VoxSanitizedMedia3Exception(
                errorType = t.javaClass.simpleName.ifBlank { "PlaybackException" },
                errorCode = t.errorCode,
                errorCodeName = t.errorCodeName
            )
        }
        return VoxSanitizedMedia3Exception(
            errorType = t.javaClass.simpleName.ifBlank { "Throwable" },
            errorCode = PlaybackException.ERROR_CODE_UNSPECIFIED,
            errorCodeName = "ERROR_CODE_ROUTER_FAILURE"
        )
    }
}
