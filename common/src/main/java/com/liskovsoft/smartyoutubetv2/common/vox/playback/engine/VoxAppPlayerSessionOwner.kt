package com.liskovsoft.smartyoutubetv2.common.vox.playback.engine

import android.view.Surface
import android.view.SurfaceHolder
import java.util.concurrent.atomic.AtomicLong

/**
 * Isolated surface handoff target owned by [VoxAppPlayerSessionOwner].
 * Guarantees a surface token is bound to at most one active backend session at a time.
 */
interface VoxSurfaceHandoffTarget {
    fun attachSurface(surfaceToken: String): Boolean
    fun detachSurface(surfaceToken: String)
}

/**
 * Generation-aware Android [SurfaceHolder] / [Surface] handoff target backed by
 * [VoxMedia3PlayerEngineAdapter], keeping a single authoritative binding per generation.
 */
class VoxAndroidSurfaceHandoffTarget(
    private val adapterProvider: () -> VoxMedia3PlayerEngineAdapter?,
    private val surfaceResolver: (String) -> Surface? = { null },
    private val holderResolver: (String) -> SurfaceHolder? = { null },
    private val onGenerationSurfaceDestroyed: ((Long, String) -> Unit)? = null
) : VoxSurfaceHandoffTarget, SurfaceHolder.Callback {

    @Volatile
    private var activeToken: String? = null

    @Volatile
    private var activeGeneration: Long = 0L

    @Volatile
    private var activeHolder: SurfaceHolder? = null

    @Volatile
    private var activeSurface: Surface? = null

    @Synchronized
    fun bindGeneration(generation: Long) {
        activeGeneration = generation
    }

    @Synchronized
    override fun attachSurface(surfaceToken: String): Boolean {
        if (activeToken != null && activeToken != surfaceToken) return false
        if (activeToken == surfaceToken) return true
        val adapter = adapterProvider()
        val holder = holderResolver(surfaceToken)
        if (holder != null) {
            adapter?.attachSurfaceHolder(holder)
            activeToken = surfaceToken
            activeHolder = holder
            activeSurface = null
            return true
        }
        val surface = surfaceResolver(surfaceToken) ?: return false
        adapter?.attachSurface(surface)
        activeToken = surfaceToken
        activeSurface = surface
        activeHolder = null
        return true
    }

    @Synchronized
    fun rebindToAdapter(): Boolean {
        val adapter = adapterProvider() ?: return false
        val holder = activeHolder
        if (holder != null) {
            adapter.attachSurfaceHolder(holder)
            return true
        }
        val surface = activeSurface ?: return false
        adapter.attachSurface(surface)
        return true
    }

    @Synchronized
    override fun detachSurface(surfaceToken: String) {
        if (activeToken != surfaceToken) return
        val adapter = adapterProvider()
        val holder = activeHolder
        val surface = activeSurface
        activeToken = null
        activeHolder = null
        activeSurface = null
        if (adapter != null) {
            if (holder != null) {
                adapter.detachSurfaceHolder(holder)
            } else if (surface != null) {
                adapter.detachSurface(surface)
            }
        }
    }

    @Synchronized
    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceCreatedForGeneration(activeGeneration, holder)
    }

    @Synchronized
    fun surfaceCreatedForGeneration(generation: Long, holder: SurfaceHolder): Boolean {
        if (generation <= 0L || generation != activeGeneration) return false
        val adapter = adapterProvider() ?: return false
        adapter.attachSurfaceHolder(holder)
        activeHolder = holder
        activeSurface = null
        return true
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // Dimensions handled by SurfaceHolder / Media3 VideoSize listener.
    }

    @Synchronized
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceDestroyedForGeneration(activeGeneration, holder)
    }

    @Synchronized
    fun surfaceDestroyedForGeneration(generation: Long, holder: SurfaceHolder): Boolean {
        if (generation <= 0L || generation != activeGeneration) return false
        if (activeHolder != null && activeHolder !== holder) return false
        val adapter = adapterProvider()
        val token = activeToken
        val surface = activeSurface
        activeToken = null
        activeHolder = null
        activeSurface = null
        if (adapter != null) {
            adapter.detachSurfaceHolder(holder)
            if (surface != null) {
                adapter.detachSurface(surface)
            }
        }
        if (token != null) {
            onGenerationSurfaceDestroyed?.invoke(generation, token)
        }
        return true
    }

    fun isSurfaceBound(): Boolean = activeToken != null

    /**
     * Returns a [SurfaceHolder.Callback] bound to the exact [registeredGeneration] at creation time,
     * ensuring stale callbacks from prior sessions never mutate a newer generation.
     */
    fun createSessionCallback(registeredGeneration: Long): SurfaceHolder.Callback {
        return object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceCreatedForGeneration(registeredGeneration, holder)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                // Dimensions handled by SurfaceHolder / Media3 VideoSize listener.
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceDestroyedForGeneration(registeredGeneration, holder)
            }
        }
    }
}

/**
 * App-to-player lifecycle owner bridging [VoxHybridEngineRouter], single-surface handoff,
 * canonical request binding, generation-gated commands, and exact-once VOT audio ducking
 * without altering Legacy defaults.
 */
class VoxAppPlayerSessionOwner @JvmOverloads constructor(
    private val router: VoxHybridEngineRouter,
    private val surfaceTarget: VoxSurfaceHandoffTarget,
    private val votDuckingBridge: VotDuckingBridge? = null
) {
    private val sessionGenerationCounter = AtomicLong(0L)

    @Volatile
    private var currentGeneration: Long = 0L

    @Volatile
    private var sessionOpen: Boolean = false

    @Volatile
    private var sessionClosed: Boolean = false

    @Volatile
    private var quarantined: Boolean = false

    @Volatile
    private var boundRequest: VoxRoutingRequest? = null

    @Volatile
    private var boundDecision: VoxRoutingDecision? = null

    @Volatile
    private var boundSurfaceToken: String? = null

    @Volatile
    private var votDuckedByOwner: Boolean = false

    @Volatile
    private var lastLifecycleError: Throwable? = null

    @Synchronized
    fun openSession(request: VoxRoutingRequest, surfaceToken: String): VoxRoutingDecision {
        require(surfaceToken.isNotBlank()) { "surfaceToken must not be blank" }
        if (quarantined || !router.isReleaseConfirmed()) {
            quarantined = true
            throw IllegalStateException("Prior session release unconfirmed; session quarantined")
        }
        if (sessionOpen && !sessionClosed) {
            throw IllegalStateException("Active session already open (gen=$currentGeneration)")
        }
        val decision = VoxHybridEngineRouter.evaluatePrePrepareRoute(request)
        val nextGen = sessionGenerationCounter.incrementAndGet()
        if (surfaceTarget is VoxAndroidSurfaceHandoffTarget) {
            surfaceTarget.bindGeneration(nextGen)
        }
        if (!attachSurfaceInternal(surfaceToken)) {
            throw IllegalStateException("Conflicting surface already bound: $boundSurfaceToken")
        }
        currentGeneration = nextGen
        boundRequest = request
        boundDecision = decision
        sessionOpen = true
        sessionClosed = false
        return decision
    }

    @Synchronized
    fun attachSurface(surfaceToken: String): Boolean {
        if (!sessionOpen || sessionClosed || quarantined) return false
        return attachSurfaceInternal(surfaceToken)
    }

    private fun attachSurfaceInternal(surfaceToken: String): Boolean {
        val current = boundSurfaceToken
        if (current == surfaceToken) {
            return true
        }
        if (current != null) {
            return false
        }
        if (!surfaceTarget.attachSurface(surfaceToken)) {
            return false
        }
        boundSurfaceToken = surfaceToken
        return true
    }

    @Synchronized
    fun onSurfaceDestroyedForGeneration(generation: Long, surfaceToken: String) {
        if (!isGenerationActive(generation)) return
        if (boundSurfaceToken == surfaceToken) {
            boundSurfaceToken = null
        }
    }

    @Synchronized
    fun detachSurface(surfaceToken: String) {
        if (boundSurfaceToken == surfaceToken) {
            try {
                surfaceTarget.detachSurface(surfaceToken)
                boundSurfaceToken = null
            } catch (t: Throwable) {
                lastLifecycleError = t
                quarantined = true
            }
        }
    }

    @Synchronized
    fun prepare(startPositionMs: Long = 0L): VoxRoutingDecision {
        val req = requireActiveBoundRequest()
        return executeCanonicalPrepare(req, startPositionMs)
    }

    @Synchronized
    fun prepare(mediaUri: String, startPositionMs: Long) {
        val req = requireActiveBoundRequest()
        if (req.mediaUri != mediaUri) {
            throw IllegalStateException("Divergent prepare URI '$mediaUri' != bound '${req.mediaUri}'")
        }
        executeCanonicalPrepare(req, startPositionMs)
    }

    @Synchronized
    fun prepare(request: VoxRoutingRequest, startPositionMs: Long): VoxRoutingDecision {
        val req = requireActiveBoundRequest()
        if (req != request) {
            throw IllegalStateException("Divergent prepare request after openSession")
        }
        return executeCanonicalPrepare(req, startPositionMs)
    }

    private fun executeCanonicalPrepare(request: VoxRoutingRequest, startPositionMs: Long): VoxRoutingDecision {
        val revalidated = VoxHybridEngineRouter.evaluatePrePrepareRoute(request)
        boundDecision = revalidated
        return router.prepare(request, startPositionMs)
    }

    private fun requireActiveBoundRequest(): VoxRoutingRequest {
        if (!sessionOpen || sessionClosed || quarantined) {
            throw IllegalStateException("No active open session")
        }
        return boundRequest ?: throw IllegalStateException("Missing bound VoxRoutingRequest")
    }

    private fun isGenerationActive(generation: Long): Boolean {
        return sessionOpen && !sessionClosed && !quarantined && generation == currentGeneration && generation > 0L
    }

    @Synchronized
    fun playForGeneration(generation: Long): Boolean {
        if (!isGenerationActive(generation)) return false
        router.play()
        return true
    }

    @Synchronized
    fun pauseForGeneration(generation: Long): Boolean {
        if (!isGenerationActive(generation)) return false
        router.pause()
        return true
    }

    @Synchronized
    fun seekToForGeneration(generation: Long, positionMs: Long): Long {
        if (!isGenerationActive(generation)) return -1L
        return router.seekToWithGeneration(positionMs)
    }

    @Synchronized
    fun play() {
        if (sessionOpen && !sessionClosed && !quarantined) {
            router.play()
        }
    }

    @Synchronized
    fun pause() {
        if (sessionOpen && !sessionClosed && !quarantined) {
            router.pause()
        }
    }

    @Synchronized
    fun seekTo(positionMs: Long): Long {
        if (!sessionOpen || sessionClosed || quarantined) return -1L
        return router.seekToWithGeneration(positionMs)
    }

    @Synchronized
    fun setVotTranslationActive(active: Boolean, reason: String) {
        if (!sessionOpen || sessionClosed || quarantined) return
        val coord = router.getActiveCoordinator()
        if (coord != null) {
            coord.setVotTranslationActive(active)
            votDuckedByOwner = coord.isVotDucked
            return
        }
        if (active && !votDuckedByOwner) {
            votDuckingBridge?.onDuckRequested(reason)
            votDuckedByOwner = true
        } else if (!active && votDuckedByOwner) {
            votDuckingBridge?.onRestoreRequested(reason)
            votDuckedByOwner = false
        }
    }

    @Synchronized
    fun onActivePlaybackError(error: Throwable): VoxFallbackResult {
        val req = boundRequest
        val result = router.tryHandleErrorWithFallback(
            error = error,
            mediaUri = req?.mediaUri ?: "",
            resumePositionMs = router.getPositionMs()
        )
        if (!result.handled) {
            sessionClosed = true
        }
        return result
    }

    @Synchronized
    fun release() {
        val hadCoordinator = router.getActiveCoordinator() != null
        try {
            router.release()
        } catch (t: Throwable) {
            lastLifecycleError = t
            quarantined = true
        }
        if (!router.isReleaseConfirmed()) {
            quarantined = true
        }
        if (votDuckedByOwner) {
            if (!hadCoordinator) {
                try {
                    votDuckingBridge?.onRestoreRequested("release")
                } catch (t: Throwable) {
                    lastLifecycleError = t
                }
            }
            votDuckedByOwner = false
        }
        val token = boundSurfaceToken
        if (token != null) {
            try {
                surfaceTarget.detachSurface(token)
                boundSurfaceToken = null
            } catch (t: Throwable) {
                lastLifecycleError = t
                quarantined = true
            }
        }
        boundRequest = null
        boundDecision = null
        sessionClosed = true
        sessionOpen = false
    }

    fun isReleaseConfirmed(): Boolean = !quarantined && router.isReleaseConfirmed()

    fun getSessionGeneration(): Long = currentGeneration

    fun getLastLifecycleError(): Throwable? = lastLifecycleError

    fun getBoundSurfaceToken(): String? = boundSurfaceToken
}
