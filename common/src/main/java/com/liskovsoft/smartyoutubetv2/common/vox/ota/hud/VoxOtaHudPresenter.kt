package com.liskovsoft.smartyoutubetv2.common.vox.ota.hud

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import com.liskovsoft.sharedutils.helpers.AppInfoHelpers
import com.liskovsoft.sharedutils.helpers.MessageHelpers
import com.liskovsoft.sharedutils.mylogger.Log
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter
import com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager
import com.liskovsoft.smartyoutubetv2.common.utils.Utils
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaErrorCode
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaException
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaProgressEstimator
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseAsset
import com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseInfo
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

/**
 * Singleton presenter coordinating the complete OTA HUD experience:
 * - Update Available Offers (Stable / Beta / Dev)
 * - Download Confirmation
 * - Full Progress Modal & Secondary Stages
 * - Bottom-Right Mini-HUD & Restoration
 * - Download Complete & Installation Step-Flow
 */
object VoxOtaHudPresenter {

    private const val TAG = "VoxOtaHudPresenter"
    private const val UI_THROTTLE_MS = 250L

    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeDialog: VoxOtaHudDialog? = null
    private var activeDialogHostRef: WeakReference<Activity>? = null
    private var resumedActivityRef: WeakReference<Activity>? = null
    private var miniHudOverlay: VoxOtaMiniHudOverlay? = null

    data class PendingOffer(
        val attemptId: Long,
        val release: VoxReleaseInfo,
        val asset: VoxReleaseAsset,
        val manualCheck: Boolean
    )

    data class PendingCompletion(
        val attemptId: Long,
        val release: VoxReleaseInfo,
        val asset: VoxReleaseAsset,
        val apkFile: File
    )

    private val offerLock = Any()
    private val attemptCounter = AtomicLong(0L)
    @Volatile
    private var currentAttemptId: Long = 0L
    @Volatile
    private var currentOfferAttemptId: Long = 0L
    @Volatile
    private var currentOfferManualCheck: Boolean = true
    @Volatile
    private var pendingOffer: PendingOffer? = null
    @Volatile
    private var pendingCompletion: PendingCompletion? = null
    @Volatile
    private var activeDownloadAttemptId: Long = 0L
    @Volatile
    private var dismissGeneration: Long = 0L

    var currentState: VoxOtaHudState = VoxOtaHudState.Idle
        private set

    private var progressEstimator: VoxOtaProgressEstimator? = null
    private var lastProgressUpdateTime = 0L

    @JvmStatic
    fun nextAttemptId(): Long = synchronized(offerLock) {
        val id = attemptCounter.incrementAndGet()
        currentAttemptId = id
        dismissGeneration += 1L
        pendingOffer = null
        pendingCompletion = null
        activeDownloadAttemptId = 0L
        id
    }

    @JvmStatic
    fun getCurrentAttemptId(): Long = currentAttemptId

    @JvmStatic
    fun cancelPendingOffers() {
        synchronized(offerLock) {
            currentAttemptId = attemptCounter.incrementAndGet()
            pendingOffer = null
            pendingCompletion = null
            activeDownloadAttemptId = 0L
        }
    }

    @JvmStatic
    fun cancelPendingOffers(expectedAttemptId: Long) {
        synchronized(offerLock) {
            if (expectedAttemptId == currentAttemptId) {
                currentAttemptId = attemptCounter.incrementAndGet()
                pendingOffer = null
                pendingCompletion = null
                activeDownloadAttemptId = 0L
            }
        }
    }

    @JvmStatic
    fun isDialogShowingForTesting(): Boolean = activeDialog?.isShowing == true

    @JvmStatic
    fun getDialogHostForTesting(): Activity? = activeDialogHostRef?.get()

    @JvmStatic
    fun getPendingOfferForTesting(): PendingOffer? = pendingOffer

    @JvmStatic
    fun getPendingCompletionForTesting(): PendingCompletion? = pendingCompletion

    @JvmStatic
    fun resetForTesting() {
        activeDialog?.dismiss()
        activeDialog = null
        activeDialogHostRef = null
        resumedActivityRef = null
        pendingOffer = null
        pendingCompletion = null
        activeDownloadAttemptId = 0L
        currentState = VoxOtaHudState.Idle
        nextAttemptId()
    }

    @JvmStatic
    fun onHostResumed(activity: Activity?) {
        if (activity == null || !Utils.checkActivity(activity)) return
        if (activity.javaClass.simpleName.contains("Splash", ignoreCase = true)) return
        var completionToDrain: PendingCompletion? = null
        var offerToDrain: PendingOffer? = null
        var progressToReattach: Pair<Long, VoxOtaHudState.Progress>? = null
        synchronized(offerLock) {
            resumedActivityRef = WeakReference(activity)
            val comp = pendingCompletion
            if (comp != null) {
                if (comp.attemptId != currentAttemptId || !comp.apkFile.isFile || comp.apkFile.length() <= 0L) {
                    pendingCompletion = null
                } else if (!isPlayerInForegroundSafe(activity)) {
                    pendingCompletion = null
                    completionToDrain = comp
                }
            }
            if (completionToDrain == null) {
                val offer = pendingOffer
                if (offer != null) {
                    if (offer.attemptId != currentAttemptId) {
                        pendingOffer = null
                    } else if (!isPlayerInForegroundSafe(activity)) {
                        pendingOffer = null
                        offerToDrain = offer
                    }
                }
            }
            if (completionToDrain == null && offerToDrain == null) {
                val prog = currentState as? VoxOtaHudState.Progress
                if (prog != null && activeDownloadAttemptId == currentAttemptId &&
                    activeDialog == null && miniHudOverlay == null && !isPlayerInForegroundSafe(activity)
                ) {
                    progressToReattach = activeDownloadAttemptId to prog
                }
            }
        }
        completionToDrain?.let {
            showDownloadComplete(activity, it.release, it.asset, it.apkFile, it.attemptId)
            return
        }
        offerToDrain?.let {
            showUpdateAvailable(activity, it.release, it.asset, it.attemptId, it.manualCheck)
            return
        }
        progressToReattach?.let { (attId, prog) ->
            if (attId == currentAttemptId) {
                val reattach = Runnable {
                    val live = findActivity(activity)
                    if (live != null && attId == currentAttemptId && !isPlayerInForegroundSafe(live)) {
                        val dialog = getOrCreateDialog(live)
                        dialog.showProgressFull(
                            state = prog,
                            onMinimize = { minimizeToMiniHud(live) },
                            onCancel = { cancelDownload(live) }
                        )
                    }
                }
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    reattach.run()
                } else {
                    mainHandler.post(reattach)
                }
            }
        }
    }

    @JvmStatic
    fun onHostPaused(activity: Activity?) {
        synchronized(offerLock) {
            if (activity != null && resumedActivityRef?.get() === activity) {
                resumedActivityRef = null
            }
        }
    }

    @JvmStatic
    fun onHostDestroyed(activity: Activity?) {
        if (activity == null) return
        synchronized(offerLock) {
            if (resumedActivityRef?.get() === activity) {
                resumedActivityRef = null
            }
            if (activeDialogHostRef?.get() === activity) {
                val offerState = currentState as? VoxOtaHudState.Offer
                if (activeDialog?.isShowing == true && offerState != null && currentOfferAttemptId == currentAttemptId) {
                    pendingOffer = PendingOffer(
                        attemptId = currentOfferAttemptId,
                        release = offerState.release,
                        asset = offerState.asset,
                        manualCheck = currentOfferManualCheck
                    )
                }
                activeDialog?.dismiss()
                activeDialog = null
                activeDialogHostRef = null
            }
        }
    }

    private fun isPlayerInForegroundSafe(context: Context): Boolean {
        return try {
            ViewManager.instance(context).isPlayerInForeground
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun findActivity(context: Context?): Activity? {
        val resumed = resumedActivityRef?.get()
        if (resumed != null && Utils.checkActivity(resumed)) {
            return resumed
        }
        return null
    }

    private fun getOrCreateDialog(activity: Activity): VoxOtaHudDialog {
        val existing = activeDialog
        val existingHost = activeDialogHostRef?.get()
        if (existing != null && existingHost === activity && !activity.isFinishing && !activity.isDestroyed) {
            return existing
        }
        existing?.dismiss()
        val created = VoxOtaHudDialog(activity)
        activeDialog = created
        activeDialogHostRef = WeakReference(activity)
        return created
    }

    private fun getOrCreateMiniHud(context: Context): VoxOtaMiniHudOverlay {
        var mini = miniHudOverlay
        if (mini == null) {
            mini = VoxOtaMiniHudOverlay(context.applicationContext)
            miniHudOverlay = mini
        }
        return mini
    }

    // ==========================================
    // 1. UPDATE AVAILABLE (STABLE / BETA / DEV)
    // ==========================================

    @JvmStatic
    fun showUpdateAvailable(context: Context, release: VoxReleaseInfo, asset: VoxReleaseAsset) {
        showUpdateAvailable(context, release, asset, currentAttemptId, true)
    }

    @JvmStatic
    fun showUpdateAvailable(
        context: Context,
        release: VoxReleaseInfo,
        asset: VoxReleaseAsset,
        attemptId: Long,
        manualCheck: Boolean
    ) {
        if (attemptId != currentAttemptId) {
            VoxSafeLogger.info(
                VoxLogCategory.OTA,
                VoxLogCode.HUD_STALE_CALLBACK_DROPPED,
                "Stale OTA offer dropped",
                mapOf("attemptId" to attemptId.toString(), "currentAttemptId" to currentAttemptId.toString())
            )
            return
        }

        val activity = findActivity(context)
        val playerForeground = isPlayerInForegroundSafe(context)
        val hostReady = activity != null && Utils.checkActivity(activity) && !playerForeground
        val pendingReason = when {
            activity == null -> "no_activity"
            !Utils.checkActivity(activity) -> "activity_invalid"
            playerForeground -> "player_foreground"
            else -> "none"
        }

        VoxSafeLogger.info(
            VoxLogCategory.OTA,
            VoxLogCode.HUD_SHOW_REQUESTED,
            "OTA HUD offer requested",
            mapOf(
                "hostClass" to (activity?.javaClass?.simpleName ?: "null"),
                "resumed" to (resumedActivityRef?.get() === activity).toString(),
                "isFinishing" to (activity?.isFinishing ?: true).toString(),
                "isDestroyed" to (activity?.isDestroyed ?: true).toString(),
                "mainThread" to (Looper.myLooper() == Looper.getMainLooper()).toString(),
                "attemptId" to attemptId.toString(),
                "manualCheck" to manualCheck.toString(),
                "pendingReason" to pendingReason
            )
        )

        if (!hostReady || activity == null) {
            pendingOffer = PendingOffer(attemptId, release, asset, manualCheck)
            if (manualCheck) {
                MessageHelpers.showMessage(context, "Обновление готово: ${release.versionName}")
            }
            return
        }

        val existingOffer = currentState as? VoxOtaHudState.Offer
        if (activeDialog?.isShowing == true &&
            activeDialogHostRef?.get() === activity &&
            existingOffer != null &&
            existingOffer.release.versionName == release.versionName &&
            existingOffer.asset.sha256 == asset.sha256
        ) {
            return
        }

        val tier = VoxOtaDisplayHelper.detectTier(release.versionName, release)
        val displayVer = VoxOtaDisplayHelper.formatDisplayVersion(release.versionName, tier)
        val currentVerStr = AppInfoHelpers.getAppVersionName(context)
        val currentVerText = VoxOtaDisplayHelper.formatCurrentVersion(currentVerStr)
        val bullets = if (release.changelog.isNotEmpty() && release.changelog.any { it.length > 5 }) {
            release.changelog.take(3).map { if (it.startsWith("•") || it.startsWith("-")) it else "• $it" }
        } else {
            VoxOtaDisplayHelper.getDefaultBullets(tier)
        }

        val offerState = VoxOtaHudState.Offer(
            release = release,
            asset = asset,
            tier = tier,
            displayVersion = displayVer,
            currentVersionText = currentVerText,
            changelogBullets = bullets
        )
        currentState = offerState

        val renderRunnable = Runnable {
            val liveHost = synchronized(offerLock) {
                if (attemptId != currentAttemptId) {
                    return@Runnable
                }
                val currentResumed = resumedActivityRef?.get()
                if (currentResumed == null || !Utils.checkActivity(currentResumed) || isPlayerInForegroundSafe(currentResumed)) {
                    pendingOffer = PendingOffer(attemptId, release, asset, manualCheck)
                    return@Runnable
                }
                currentOfferAttemptId = attemptId
                currentOfferManualCheck = manualCheck
                currentResumed
            }
            val dialog = getOrCreateDialog(liveHost)
            dialog.showOffer(
                state = offerState,
                onUpdate = {
                    if (attemptId != currentAttemptId) {
                        VoxSafeLogger.info(
                            VoxLogCategory.OTA,
                            VoxLogCode.HUD_STALE_CALLBACK_DROPPED,
                            "Stale OTA CTA rejected",
                            mapOf("attemptId" to attemptId.toString(), "currentAttemptId" to currentAttemptId.toString())
                        )
                        return@showOffer
                    }
                    showConfirmDownload(liveHost, release, asset, attemptId)
                },
                onLater = {
                    synchronized(offerLock) {
                        if (pendingOffer?.attemptId == attemptId) {
                            pendingOffer = null
                        }
                    }
                    dismissAll()
                }
            )
            if (dialog.isShowing) {
                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.HUD_SHOWN,
                    "OTA HUD offer attached",
                    mapOf(
                        "hostClass" to liveHost.javaClass.simpleName,
                        "attemptId" to attemptId.toString(),
                        "version" to release.versionName
                    )
                )
            } else {
                synchronized(offerLock) {
                    if (attemptId == currentAttemptId) {
                        pendingOffer = PendingOffer(attemptId, release, asset, manualCheck)
                    }
                }
                VoxSafeLogger.warn(
                    VoxLogCategory.OTA,
                    VoxLogCode.HUD_STATE_INCONSISTENT,
                    "OTA HUD showOffer did not produce showing dialog",
                    mapOf("hostClass" to liveHost.javaClass.simpleName, "attemptId" to attemptId.toString())
                )
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            renderRunnable.run()
        } else {
            mainHandler.post(renderRunnable)
        }
    }

    // ==========================================
    // 2. CONFIRM DOWNLOAD MODAL
    // ==========================================

    @JvmStatic
    @JvmOverloads
    fun showConfirmDownload(
        context: Context,
        release: VoxReleaseInfo,
        asset: VoxReleaseAsset,
        attemptId: Long = currentAttemptId
    ) {
        if (attemptId != currentAttemptId) return
        val activity = findActivity(context) ?: return
        val tier = VoxOtaDisplayHelper.detectTier(release.versionName, release)
        val displayVer = VoxOtaDisplayHelper.formatDisplayVersion(release.versionName, tier)
        val sizeText = "Размер файла: ${VoxOtaDisplayHelper.formatFileSize(asset.sizeBytes)}"

        val confirmState = VoxOtaHudState.Confirm(
            release = release,
            asset = asset,
            displayVersion = displayVer,
            fileSizeText = sizeText
        )
        currentState = confirmState

        mainHandler.post {
            if (attemptId != currentAttemptId) return@post
            val live = findActivity(activity) ?: return@post
            val dialog = getOrCreateDialog(live)
            dialog.showConfirm(
                state = confirmState,
                onDownload = {
                    if (attemptId != currentAttemptId) return@showConfirm
                    startDownload(live, release, asset, attemptId)
                },
                onCancel = {
                    if (attemptId == currentAttemptId) dismissAll()
                }
            )
        }
    }

    // ==========================================
    // 3. START DOWNLOAD & FULL PROGRESS HUD
    // ==========================================

    @JvmStatic
    @JvmOverloads
    fun startDownload(
        context: Context,
        release: VoxReleaseInfo,
        asset: VoxReleaseAsset,
        attemptId: Long = currentAttemptId
    ) {
        synchronized(offerLock) {
            if (attemptId != currentAttemptId) {
                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.HUD_STALE_CALLBACK_DROPPED,
                    "Stale startDownload rejected",
                    mapOf("attemptId" to attemptId.toString(), "currentAttemptId" to currentAttemptId.toString())
                )
                return
            }
            if (activeDownloadAttemptId == attemptId && currentState is VoxOtaHudState.Progress) {
                return
            }
            activeDownloadAttemptId = attemptId
            pendingCompletion = null
        }

        val activity = findActivity(context)
        val tier = VoxOtaDisplayHelper.detectTier(release.versionName, release)
        val displayVer = VoxOtaDisplayHelper.formatDisplayVersion(release.versionName, tier)

        val progressState = VoxOtaHudState.Progress(
            release = release,
            asset = asset,
            displayVersion = displayVer,
            phase = VoxOtaProgressPhase.DOWNLOADING,
            percent = 0,
            bytesRead = 0L,
            totalBytes = if (asset.sizeBytes > 0L) asset.sizeBytes else 0L,
            speedBytesPerSec = 0.0,
            isMinimized = false
        )
        currentState = progressState
        progressEstimator = VoxOtaProgressEstimator(alpha = 0.25f, minAccumulationMs = 1000L)
        lastProgressUpdateTime = 0L

        if (activity != null && !isPlayerInForegroundSafe(activity)) {
            mainHandler.post {
                if (attemptId != currentAttemptId) return@post
                val live = findActivity(activity) ?: return@post
                val dialog = getOrCreateDialog(live)
                dialog.showProgressFull(
                    state = progressState,
                    onMinimize = {
                        minimizeToMiniHud(live)
                    },
                    onCancel = {
                        cancelDownload(live)
                    }
                )
            }
        }

        VoxOtaUpdateManager.instance(context).downloadAndVerify(asset, release, object : VoxOtaUpdateManager.Callback {
            override fun onUpdateAvailable(r: VoxReleaseInfo, a: VoxReleaseAsset) {}
            override fun onNoUpdateAvailable(currentVersion: String) {
                if (attemptId != currentAttemptId) return
                mainHandler.post {
                    if (attemptId != currentAttemptId) return@post
                    activeDownloadAttemptId = 0L
                    dismissAll()
                    try {
                        BrowsePresenter.instance(context)?.unpinItem(context.getString(R.string.update_found))
                    } catch (_: Throwable) {}
                    MessageHelpers.showMessage(context, "У вас уже установлена актуальная версия")
                }
            }

            override fun onDownloadProgress(bytesRead: Long, totalBytes: Long, percent: Int) {
                if (attemptId != currentAttemptId) return
                val now = System.currentTimeMillis()
                val effectiveTotal = if (totalBytes > 0L) totalBytes else asset.sizeBytes
                val estimate = progressEstimator?.update(bytesRead, effectiveTotal, now)

                val speed = estimate?.speedBytesPerSec ?: 0.0
                val calculatedPct = estimate?.percent ?: percent

                val activeProgress = (currentState as? VoxOtaHudState.Progress) ?: progressState
                val updated = activeProgress.copy(
                    percent = calculatedPct,
                    bytesRead = bytesRead,
                    totalBytes = effectiveTotal,
                    speedBytesPerSec = speed
                )
                currentState = updated

                if (now - lastProgressUpdateTime >= UI_THROTTLE_MS || calculatedPct >= 99) {
                    lastProgressUpdateTime = now
                    mainHandler.post {
                        if (attemptId != currentAttemptId) return@post
                        if (updated.isMinimized) {
                            miniHudOverlay?.updateProgress(updated)
                        } else if (findActivity(context) != null || activeDialog != null) {
                            activeDialog?.updateProgress(updated)
                        }
                    }
                }
            }

            override fun onDownloadCompleted(apkFile: File) {
                if (attemptId != currentAttemptId) return
                mainHandler.post {
                    if (attemptId != currentAttemptId) return@post
                    activeDownloadAttemptId = 0L
                    showDownloadComplete(context, release, asset, apkFile, attemptId)
                }
            }

            override fun onError(error: VoxOtaException) {
                if (attemptId != currentAttemptId) return
                mainHandler.post {
                    if (attemptId != currentAttemptId) return@post
                    activeDownloadAttemptId = 0L
                    dismissAll()
                    if (error.code == VoxOtaErrorCode.VERSION_NOT_NEWER || error.code == VoxOtaErrorCode.NO_UPDATE) {
                        try {
                            BrowsePresenter.instance(context)?.unpinItem(context.getString(R.string.update_found))
                        } catch (_: Throwable) {}
                    }
                    MessageHelpers.showMessage(context, error.userMessageRu)
                }
            }
        })
    }

    // ==========================================
    // 4. MINIMIZE TO BOTTOM-RIGHT MINI-HUD
    // ==========================================

    @JvmStatic
    fun minimizeToMiniHud(context: Context) {
        val activity = findActivity(context) ?: return
        val current = currentState
        if (current !is VoxOtaHudState.Progress) return

        val minimized = current.copy(isMinimized = true)
        currentState = minimized

        mainHandler.post {
            activeDialog?.dismiss()
            val mini = getOrCreateMiniHud(context)
            mini.show(
                activity = activity,
                progress = minimized,
                onExpand = {
                    restoreFromMiniHud(activity)
                },
                onCancel = {
                    cancelDownload(activity)
                }
            )
        }
    }

    // ==========================================
    // 5. RESTORE FROM MINI-HUD
    // ==========================================

    @JvmStatic
    fun hasMinimizedProgress(): Boolean {
        val current = currentState
        return current is VoxOtaHudState.Progress && current.isMinimized
    }

    @JvmStatic
    fun restoreFromMiniHud(context: Context) {
        val activity = findActivity(context) ?: return
        val current = currentState
        if (current !is VoxOtaHudState.Progress) return

        val restored = current.copy(isMinimized = false)
        currentState = restored

        mainHandler.post {
            miniHudOverlay?.hide {
                val dialog = getOrCreateDialog(activity)
                dialog.showProgressFull(
                    state = restored,
                    onMinimize = {
                        minimizeToMiniHud(activity)
                    },
                    onCancel = {
                        cancelDownload(activity)
                    }
                )
            }
        }
    }

    // ==========================================
    // 6. CANCEL DOWNLOAD
    // ==========================================

    @JvmStatic
    fun cancelDownload(context: Context) {
        VoxOtaUpdateManager.instance(context).cancelDownload()
        synchronized(offerLock) {
            activeDownloadAttemptId = 0L
            pendingCompletion = null
        }
        dismissAll()
    }

    // ==========================================
    // 7. DOWNLOAD COMPLETE MODAL
    // ==========================================

    @JvmStatic
    @JvmOverloads
    fun showDownloadComplete(
        context: Context,
        release: VoxReleaseInfo,
        asset: VoxReleaseAsset,
        apkFile: File,
        attemptId: Long = currentAttemptId
    ) {
        if (attemptId != currentAttemptId) return
        if (!apkFile.isFile || apkFile.length() <= 0L) return
        val activity = findActivity(context)
        if (activity == null || isPlayerInForegroundSafe(activity)) {
            synchronized(offerLock) {
                if (attemptId == currentAttemptId) {
                    pendingCompletion = PendingCompletion(attemptId, release, asset, apkFile)
                }
            }
            mainHandler.post {
                if (attemptId != currentAttemptId) return@post
                activeDialog?.dismiss()
                activeDialog = null
                activeDialogHostRef = null
                miniHudOverlay?.destroy()
                miniHudOverlay = null
            }
            return
        }
        val tier = VoxOtaDisplayHelper.detectTier(release.versionName, release)
        val displayVer = VoxOtaDisplayHelper.formatDisplayVersion(release.versionName, tier)

        val completeState = VoxOtaHudState.Complete(
            release = release,
            asset = asset,
            displayVersion = displayVer,
            apkFile = apkFile
        )
        currentState = completeState
        dismissGeneration += 1L

        mainHandler.post {
            if (attemptId != currentAttemptId) return@post
            val live = findActivity(activity) ?: run {
                synchronized(offerLock) {
                    if (attemptId == currentAttemptId) {
                        pendingCompletion = PendingCompletion(attemptId, release, asset, apkFile)
                    }
                }
                return@post
            }
            miniHudOverlay?.destroy()
            val dialog = getOrCreateDialog(live)
            dialog.showComplete(
                state = completeState,
                onInstall = {
                    if (attemptId != currentAttemptId) return@showComplete
                    startInstallationFlow(live, apkFile)
                },
                onLater = {
                    if (attemptId == currentAttemptId) dismissAll()
                }
            )
        }
    }

    // ==========================================
    // 8. INSTALLATION PROCESS MODAL
    // ==========================================

    @JvmStatic
    private fun startInstallationFlow(context: Context, apkFile: File) {
        val appContext = context.applicationContext
        dismissAll()
        val queued = VoxOtaUpdateManager.instance(appContext).installUpdate(apkFile) { code ->
            MessageHelpers.showMessage(appContext, code.userMessageRu)
        }
        if (!queued) MessageHelpers.showMessage(appContext, VoxOtaErrorCode.INSTALL_FAILED.userMessageRu)
    }

    // ==========================================
    // 9. TEST DRIVER (FOR EMULATOR VERIFICATION)
    // ==========================================

    @JvmStatic
    fun showTestState(context: Context, stateName: String) {
        val activity = findActivity(context)
        if (activity == null) {
            Log.w(TAG, "Cannot show test state '$stateName': No active Activity found")
            return
        }
        Log.i(TAG, "Showing test state '$stateName' on activity $activity")
        val dummyRelease = VoxReleaseInfo(
            tagName = "v32.56-vox.9.1",
            versionName = "32.56-vox.9.1",
            changelog = listOf("• Улучшения стабильности", "• Исправления ошибок", "• Новые функции"),
            assets = listOf(VoxReleaseAsset("SmartTube_vot_universal.apk", "http://10.0.2.2/univ.apk", 368L * 1024 * 1024)),
            sha256SumsUrl = null,
            isPrerelease = false,
            versionCode = 2446016L
        )
        val dummyAsset = dummyRelease.assets[0]
        val dummyApk = File(context.cacheDir, "test_update.apk")

        when (stateName.lowercase()) {
            "offer_stable" -> {
                showUpdateAvailable(activity, dummyRelease, dummyAsset)
            }
            "offer_beta" -> {
                val betaRel = dummyRelease.copy(
                    tagName = "v32.56-vox.9.2-beta.1",
                    versionName = "32.56-vox.9.2-beta.1",
                    isPrerelease = true,
                    changelog = listOf("• Новые функции (Beta)", "• Улучшения перевода", "• Исправления ошибок")
                )
                showUpdateAvailable(activity, betaRel, dummyAsset)
            }
            "offer_dev" -> {
                val devRel = dummyRelease.copy(
                    tagName = "v32.56-vox.9.3-dev",
                    versionName = "32.56-vox.9.3-dev",
                    isPrerelease = true,
                    changelog = listOf("• Экспериментальные функции", "• Улучшения производительности", "• Исправления ошибок")
                )
                showUpdateAvailable(activity, devRel, dummyAsset)
            }
            "confirm" -> {
                showConfirmDownload(activity, dummyRelease, dummyAsset)
            }
            "progress_full" -> {
                val prog = VoxOtaHudState.Progress(
                    release = dummyRelease,
                    asset = dummyAsset,
                    displayVersion = "SmartTube Vox - 9.1",
                    phase = VoxOtaProgressPhase.DOWNLOADING,
                    percent = 42,
                    bytesRead = 156L * 1024 * 1024,
                    totalBytes = 368L * 1024 * 1024,
                    speedBytesPerSec = 6.8 * 1024 * 1024,
                    isMinimized = false
                )
                currentState = prog
                mainHandler.post {
                    val dialog = getOrCreateDialog(activity)
                    dialog.showProgressFull(prog, { minimizeToMiniHud(activity) }, { dismissAll() })
                }
            }
            "progress_verify" -> {
                val prog = VoxOtaHudState.Progress(
                    release = dummyRelease,
                    asset = dummyAsset,
                    displayVersion = "SmartTube Vox - 9.1",
                    phase = VoxOtaProgressPhase.VERIFYING,
                    percent = 75,
                    bytesRead = 276L * 1024 * 1024,
                    totalBytes = 368L * 1024 * 1024,
                    speedBytesPerSec = 0.0,
                    isMinimized = false
                )
                currentState = prog
                mainHandler.post {
                    val dialog = getOrCreateDialog(activity)
                    dialog.showProgressFull(prog, { minimizeToMiniHud(activity) }, { dismissAll() })
                }
            }
            "progress_prepare" -> {
                val prog = VoxOtaHudState.Progress(
                    release = dummyRelease,
                    asset = dummyAsset,
                    displayVersion = "SmartTube Vox - 9.1",
                    phase = VoxOtaProgressPhase.PREPARING,
                    percent = 90,
                    bytesRead = 331L * 1024 * 1024,
                    totalBytes = 368L * 1024 * 1024,
                    speedBytesPerSec = 0.0,
                    isMinimized = false
                )
                currentState = prog
                mainHandler.post {
                    val dialog = getOrCreateDialog(activity)
                    dialog.showProgressFull(prog, { minimizeToMiniHud(activity) }, { dismissAll() })
                }
            }
            "minihud" -> {
                val prog = VoxOtaHudState.Progress(
                    release = dummyRelease,
                    asset = dummyAsset,
                    displayVersion = "SmartTube Vox - 9.1",
                    phase = VoxOtaProgressPhase.DOWNLOADING,
                    percent = 42,
                    bytesRead = 156L * 1024 * 1024,
                    totalBytes = 368L * 1024 * 1024,
                    speedBytesPerSec = 6.8 * 1024 * 1024,
                    isMinimized = true
                )
                currentState = prog
                mainHandler.post {
                    activeDialog?.dismiss()
                    val mini = getOrCreateMiniHud(context)
                    mini.show(activity, prog, { restoreFromMiniHud(activity) }, { dismissAll() })
                }
            }
            "restored" -> {
                val prog = VoxOtaHudState.Progress(
                    release = dummyRelease,
                    asset = dummyAsset,
                    displayVersion = "SmartTube Vox - 9.1",
                    phase = VoxOtaProgressPhase.DOWNLOADING,
                    percent = 67,
                    bytesRead = 246L * 1024 * 1024,
                    totalBytes = 368L * 1024 * 1024,
                    speedBytesPerSec = 7.3 * 1024 * 1024,
                    isMinimized = false
                )
                currentState = prog
                mainHandler.post {
                    miniHudOverlay?.destroy()
                    val dialog = getOrCreateDialog(activity)
                    dialog.showProgressFull(prog, { minimizeToMiniHud(activity) }, { dismissAll() })
                }
            }
            "complete" -> {
                showDownloadComplete(activity, dummyRelease, dummyAsset, dummyApk)
            }
            "installing" -> {
                val installingState = VoxOtaHudState.Installing(
                    release = dummyRelease,
                    asset = dummyAsset,
                    displayVersion = "SmartTube Vox - 9.1",
                    apkFile = dummyApk,
                    percent = 35,
                    step = VoxOtaInstallStep.PREPARING
                )
                currentState = installingState
                mainHandler.post {
                    val dialog = getOrCreateDialog(activity)
                    dialog.showInstalling(installingState) { dismissAll() }
                }
            }
            else -> {
                Log.w(TAG, "Unknown test state: $stateName")
            }
        }
    }

    @JvmStatic
    fun dismissAll() {
        val gen = dismissGeneration
        currentState = VoxOtaHudState.Idle
        progressEstimator = null
        mainHandler.post {
            if (gen != dismissGeneration) return@post
            activeDialog?.dismiss()
            activeDialog = null
            miniHudOverlay?.destroy()
            miniHudOverlay = null
        }
    }
}
