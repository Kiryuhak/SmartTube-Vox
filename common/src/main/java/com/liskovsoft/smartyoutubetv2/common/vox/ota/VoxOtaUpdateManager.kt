package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.liskovsoft.sharedutils.helpers.DeviceHelpers
import com.liskovsoft.sharedutils.helpers.FileHelpers
import com.liskovsoft.sharedutils.mylogger.Log
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

/**
 * Менеджер обновлений OTA для SmartTube VOX (Patch #35 Hardened).
 *
 * Особенности:
 * - Строгая классификация ошибок (DNS, Timeout, TLS, Rate Limit, HTTP, Release Not Found);
 * - Гарантия Single-Flight и защита от параллельного спама запросов;
 * - Безопасный переход NO_UPDATE / VERSION_NOT_NEWER без сетевых ложных тревог;
 * - Обработка 404 манифеста с прозрачным переходом к актуальному релизу;
 * - Разделение Stable и Beta каналов с корректной иерархией версий;
 * - Полное покрытие телеметрией этапов проверки обновления.
 */
class VoxOtaUpdateManager internal constructor(
    private val context: Context,
    private val installExecutor: Executor,
    private val sessionInstaller: () -> VoxOtaSessionInstaller,
    private val validateInstallApk: (Context, File, String, Long?, String?, VoxApkVariant?) -> Unit = ::validateApkForInstall
) {
    constructor(context: Context) : this(context, Executors.newSingleThreadExecutor(), { VoxOtaSessionInstaller(context) })

    companion object {
        private const val TAG = "VoxOtaUpdateManager"
        const val GITHUB_LATEST_RELEASE_API =
            "https://api.github.com/repos/Kiryuhak/SmartTube-Vox/releases/latest"
        const val GITHUB_RELEASES_LIST_API =
            "https://api.github.com/repos/Kiryuhak/SmartTube-Vox/releases?per_page=15"
        private const val USER_AGENT = "SmartTube-VOX-OTA/1.0"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_REDIRECTS = 5
        private const val BUFFER_SIZE = 128 * 1024
        const val AUTO_CHECK_COOLDOWN_MS = 4L * 60 * 60 * 1000 // 4 hours
        const val RATE_LIMIT_COOLDOWN_MS = 1L * 60 * 60 * 1000 // 1 hour

        @JvmStatic
        var testUpdateBaseUrl: String?
            get() = VoxOtaTestHooks.testUpdateBaseUrl
            set(value) {
                VoxOtaTestHooks.testUpdateBaseUrl = value
            }

        @Volatile
        private var sInstance: VoxOtaUpdateManager? = null

        @JvmStatic
        fun instance(context: Context): VoxOtaUpdateManager {
            return sInstance ?: synchronized(this) {
                sInstance ?: VoxOtaUpdateManager(context.applicationContext).also { sInstance = it }
            }
        }

        @JvmStatic
        fun reconcilePendingInstallOnStartup(context: Context) {
            val manager = instance(context)
            manager.installExecutor.execute {
                manager.runInstallTask("reconciliation") { manager.installState.reconcile() }
            }
        }

        @JvmStatic
        fun resetInstanceForTesting() {
            val prev: VoxOtaUpdateManager?
            synchronized(this) {
                prev = sInstance
                sInstance = null
                testUpdateBaseUrl = null
            }
            if (prev != null) {
                prev.isDownloadCancelled.set(true)
                prev.isInFlight.set(false)
                prev.frozenTarget = null
                prev.pendingPermission = null
                try {
                    prev.activeDownloadConnection?.disconnect()
                } catch (_: Throwable) {
                    // ignore
                }
                prev.activeDownloadConnection = null
                try {
                    prev.mainHandler.removeCallbacksAndMessages(null)
                } catch (_: Throwable) {
                    // ignore
                }
                try {
                    prev.executor.shutdownNow()
                } catch (_: Throwable) {
                    // ignore
                }
                try {
                    (prev.installExecutor as? java.util.concurrent.ExecutorService)?.shutdownNow()
                } catch (_: Throwable) {
                    // ignore
                }
            }
        }

        @JvmStatic
        fun classifyProtocolReason(throwable: Throwable): String {
            var cur: Throwable? = throwable
            while (cur != null) {
                val m = cur.message?.lowercase() ?: ""
                when {
                    m.contains("unexpected end of stream") -> return "PREMATURE_EOF"
                    m.contains("cleartext") -> return "CLEARTEXT_DENIED"
                    m.contains("too many follow-up") || m.contains("redirect") -> return "TOO_MANY_REDIRECTS"
                    m.contains("content-length") || m.contains("chunk") -> return "FRAMING_MISMATCH"
                }
                cur = cur.cause
            }
            return "OTHER"
        }

        @JvmStatic
        fun formatSafeDownloadError(
            throwable: Throwable,
            isDebugBuild: Boolean = com.liskovsoft.smartyoutubetv2.common.BuildConfig.DEBUG,
            phase: String = "UNKNOWN",
            readBytes: Long = -1L,
            totalBytes: Long = -1L,
            encoding: String = "unknown"
        ): String? {
            if (!isDebugBuild) {
                return null
            }
            val causes = mutableListOf<String>()
            var root: Throwable = throwable
            var cur: Throwable? = throwable.cause
            var depth = 0
            while (cur != null && depth < 4) {
                causes.add(cur.javaClass.name)
                root = cur
                cur = cur.cause
                depth++
            }
            val rootFrames = root.stackTrace.take(3).joinToString(",") { frame ->
                val cls = frame.className.substringAfterLast('.')
                "$cls.${frame.methodName}:${frame.lineNumber}"
            }
            val causeStr = if (causes.isEmpty()) "none" else causes.joinToString("->")
            val protoReason = classifyProtocolReason(throwable)
            return "phase=$phase exc=${throwable.javaClass.name} cause=$causeStr proto=$protoReason read=$readBytes/$totalBytes enc=$encoding rootAt=[$rootFrames]"
        }

        @JvmStatic
        fun classifyException(
            throwable: Throwable,
            customMessage: String? = null,
            stage: VoxOtaStage = VoxOtaStage.HTTP
        ): VoxOtaException {
            if (throwable is VoxOtaException) return throwable
            val msg = customMessage ?: throwable.message ?: throwable.javaClass.simpleName
            val (code, resolvedStage, isRetryable) = when (throwable) {
                is LinkageError -> Triple(VoxOtaErrorCode.LINKAGE_ERROR, stage, false)
                is UnknownHostException -> Triple(VoxOtaErrorCode.DNS_ERROR, VoxOtaStage.DNS, true)
                is SocketTimeoutException, is java.util.concurrent.TimeoutException -> Triple(VoxOtaErrorCode.TIMEOUT, VoxOtaStage.CONNECT, true)
                is ConnectException -> Triple(VoxOtaErrorCode.NETWORK_ERROR, VoxOtaStage.CONNECT, true)
                is SSLException -> Triple(VoxOtaErrorCode.TLS_ERROR, VoxOtaStage.TLS, false)
                is org.json.JSONException -> Triple(VoxOtaErrorCode.PARSE_ERROR, VoxOtaStage.PARSE, false)
                else -> {
                    val m = throwable.message?.lowercase() ?: ""
                    when {
                        m.contains("rate limit") || m.contains("429") -> Triple(VoxOtaErrorCode.RATE_LIMIT, VoxOtaStage.HTTP, true)
                        m.contains("401") || m.contains("403") || m.contains("forbidden") || m.contains("unauthorized") -> {
                            if (m.contains("rate limit") || m.contains("rate_limit")) {
                                Triple(VoxOtaErrorCode.RATE_LIMIT, VoxOtaStage.HTTP, true)
                            } else {
                                Triple(VoxOtaErrorCode.FORBIDDEN, VoxOtaStage.HTTP, false)
                            }
                        }
                        m.contains("404") || m.contains("not found") -> Triple(VoxOtaErrorCode.RELEASE_NOT_FOUND, VoxOtaStage.HTTP, false)
                        m.contains("dns") || m.contains("unknown host") -> Triple(VoxOtaErrorCode.DNS_ERROR, VoxOtaStage.DNS, true)
                        m.contains("timeout") || m.contains("timed out") -> Triple(VoxOtaErrorCode.TIMEOUT, VoxOtaStage.CONNECT, true)
                        m.contains("ssl") || m.contains("tls") || m.contains("handshake") || m.contains("certificate") -> Triple(VoxOtaErrorCode.TLS_ERROR, VoxOtaStage.TLS, false)
                        m.contains("refused") || m.contains("reset") || m.contains("no route") || m.contains("unreachable") -> Triple(VoxOtaErrorCode.NETWORK_ERROR, VoxOtaStage.CONNECT, true)
                        m.contains("500") || m.contains("502") || m.contains("503") || m.contains("504") -> Triple(VoxOtaErrorCode.HTTP_ERROR, VoxOtaStage.HTTP, true)
                        else -> Triple(VoxOtaErrorCode.NETWORK_ERROR, stage, false)
                    }
                }
            }
            return VoxOtaException(
                code = code,
                message = msg,
                stage = resolvedStage,
                httpStatus = null,
                isRetryable = isRetryable,
                cause = throwable
            )
        }

        private fun validateApkForInstall(
            context: Context,
            apk: File,
            sha: String,
            size: Long?,
            certificate: String?,
            variant: VoxApkVariant?
        ) {
            val supportedAbis = VoxApkVariantResolver.resolveSupportedAbis()
            val primaryAbi = supportedAbis.firstOrNull() ?: try { DeviceHelpers.getPrimaryAbi() } catch (e: Exception) { null }
            VoxOtaPreInstallValidator.validateOrThrow(
                context, apk, sha, size, primaryAbi,
                expectedCertificateSha256 = certificate,
                expectedVariant = variant,
                supportedAbis = supportedAbis
            )
        }

        private fun sanitizeUrl(urlStr: String): String {
            return try {
                val url = URL(urlStr)
                "${url.protocol}://${url.host}${url.path}"
            } catch (e: Exception) {
                urlStr.substringBefore("?").substringBefore("#").replace(Regex("://[^@/]+@"), "://")
            }
        }
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isInFlight = AtomicBoolean(false)
    private val isDownloadCancelled = AtomicBoolean(false)

    private data class FrozenOtaTarget(
        val downloadUrl: String,
        val sha256: String?,
        val certificateSha256: String?,
        val sizeBytes: Long,
        val versionCode: Long?,
        val channel: VoxUpdateChannel,
        val variant: VoxApkVariant
    )

    @Volatile
    private var activeDownloadConnection: HttpURLConnection? = null

    @Volatile
    private var frozenTarget: FrozenOtaTarget? = null

    internal fun setFrozenTargetForTesting(release: VoxReleaseInfo, asset: VoxReleaseAsset) {
        frozenTarget = FrozenOtaTarget(
            downloadUrl = asset.downloadUrl,
            sha256 = asset.sha256,
            certificateSha256 = asset.certificateSha256,
            sizeBytes = asset.sizeBytes,
            versionCode = release.versionCode,
            channel = VoxUpdateChannel.STABLE,
            variant = VoxApkVariant.fromId(asset.abi)
        )
    }

    @Volatile
    private var lastSuccessfulCheckTimeMs: Long = 0L

    @Volatile
    private var lastRateLimitTimeMs: Long = 0L

    @Volatile
    private var wasRateLimited: Boolean = false

    fun getLastSuccessfulCheckTimeMs(): Long = lastSuccessfulCheckTimeMs
    fun getLastRateLimitTimeMs(): Long = lastRateLimitTimeMs
    fun wasRateLimited(): Boolean = wasRateLimited

    fun cancelDownload() {
        isDownloadCancelled.set(true)
        try {
            activeDownloadConnection?.disconnect()
        } catch (e: Exception) {
            // ignore
        }
        val cacheDir = FileHelpers.getCacheDir(context) ?: context.cacheDir
        val tmpFile = File(cacheDir, "update.apk.tmp")
        if (tmpFile.exists()) {
            tmpFile.delete()
        }
        VoxSafeLogger.info(
            VoxLogCategory.OTA,
            VoxLogCode.OTA_DOWNLOAD_CANCELLED,
            "Скачивание обновления отменено пользователем",
            mapOf("reason" to "USER_CANCELLED")
        )
    }

    fun isDownloadCancelled(): Boolean = isDownloadCancelled.get()

    fun resetCooldownForTesting() {
        lastSuccessfulCheckTimeMs = 0L
        lastRateLimitTimeMs = 0L
        wasRateLimited = false
    }

    fun setCooldownStateForTesting(successTimeMs: Long, rateLimitTimeMs: Long, rateLimited: Boolean) {
        lastSuccessfulCheckTimeMs = successTimeMs
        lastRateLimitTimeMs = rateLimitTimeMs
        wasRateLimited = rateLimited
    }

    private fun markCheckSucceeded(currentVersion: String, channelName: String) {
        lastSuccessfulCheckTimeMs = System.currentTimeMillis()
        if (wasRateLimited) {
            wasRateLimited = false
            lastRateLimitTimeMs = 0L
            VoxSafeLogger.info(
                VoxLogCategory.OTA,
                VoxLogCode.OTA_RATE_LIMIT_RECOVERED,
                "Связь с сервером обновлений успешно восстановлена после ограничения частоты",
                mapOf("currentVersion" to currentVersion, "channel" to channelName)
            )
        }
    }

    interface Callback {
        fun onUpdateAvailable(release: VoxReleaseInfo, asset: VoxReleaseAsset)
        fun onNoUpdateAvailable(currentVersion: String)
        fun onDownloadProgress(bytesRead: Long, totalBytes: Long, percent: Int)
        fun onDownloadCompleted(apkFile: File)
        fun onError(error: VoxOtaException)
    }

    fun isCheckingForUpdates(): Boolean = isInFlight.get()

    /**
     * Запускает проверку наличия обновлений с защитой от параллельных запросов (Single-Flight)
     * и периодами охлаждения (Cooldown) для автоматических проверок.
     */
    @JvmOverloads
    fun checkForUpdates(
        currentVersion: String,
        manifestUrls: Array<String>?,
        channel: VoxUpdateChannel = VoxUpdateChannel.STABLE,
        isManual: Boolean = false,
        callback: Callback
    ) {
        if (!isManual) {
            val now = System.currentTimeMillis()
            if (lastRateLimitTimeMs > 0L) {
                val rateLimitElapsed = now - lastRateLimitTimeMs
                if (rateLimitElapsed in 0 until RATE_LIMIT_COOLDOWN_MS) {
                    val remaining = RATE_LIMIT_COOLDOWN_MS - rateLimitElapsed
                    VoxSafeLogger.info(
                        VoxLogCategory.OTA,
                        VoxLogCode.OTA_CHECK_SKIPPED_COOLDOWN,
                        "Автоматическая проверка обновлений пропущена (активен период ожидания ограничения частоты)",
                        mapOf(
                            "currentVersion" to currentVersion,
                            "cooldownRemainingMs" to remaining.toString(),
                            "reason" to "RATE_LIMIT_COOLDOWN"
                        )
                    )
                    mainHandler.post { callback.onNoUpdateAvailable(currentVersion) }
                    return
                }
            }

            if (lastSuccessfulCheckTimeMs > 0L) {
                val successElapsed = now - lastSuccessfulCheckTimeMs
                if (successElapsed in 0 until AUTO_CHECK_COOLDOWN_MS) {
                    val remaining = AUTO_CHECK_COOLDOWN_MS - successElapsed
                    VoxSafeLogger.info(
                        VoxLogCategory.OTA,
                        VoxLogCode.OTA_CHECK_SKIPPED_COOLDOWN,
                        "Автоматическая проверка обновлений пропущена (активен период охлаждения)",
                        mapOf(
                            "currentVersion" to currentVersion,
                            "cooldownRemainingMs" to remaining.toString(),
                            "reason" to "AUTO_CHECK_COOLDOWN"
                        )
                    )
                    mainHandler.post { callback.onNoUpdateAvailable(currentVersion) }
                    return
                }
            }
        }

        if (!isInFlight.compareAndSet(false, true)) {
            Log.d(TAG, "Update check already in flight, ignoring duplicate request")
            return
        }

        executor.execute {
            val startTimeMs = System.currentTimeMillis()
            val channelName = channel.id

            try {
                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_CHECK_STARTED,
                    "Начата проверка обновлений",
                    mapOf("currentVersion" to currentVersion, "channel" to channelName)
                )

                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_CHANNEL_SELECTED,
                    "Выбран канал обновления",
                    mapOf("channel" to channelName, "currentVersion" to currentVersion)
                )

                val release = try {
                    fetchReleaseInfo(manifestUrls, channel, currentVersion)
                } catch (e: VoxOtaException) {
                    if (e.code == VoxOtaErrorCode.RELEASE_NOT_FOUND || e.code == VoxOtaErrorCode.NO_UPDATE) {
                        // 404, отсутствие релиза или отсутствие подходящих обновлений = NO_UPDATE
                        val elapsed = System.currentTimeMillis() - startTimeMs
                        VoxSafeLogger.info(
                            VoxLogCategory.OTA,
                            VoxLogCode.OTA_RELEASE_NOT_FOUND,
                            "Релиз не найден на сервере (трактуется как отсутствие обновлений)",
                            mapOf("currentVersion" to currentVersion, "channel" to channelName, "elapsedMs" to elapsed.toString())
                        )
                        VoxSafeLogger.info(
                            VoxLogCategory.OTA,
                            VoxLogCode.OTA_NO_UPDATE,
                            "Новых обновлений нет",
                            mapOf("currentVersion" to currentVersion, "reason" to e.code.name)
                        )
                        VoxSafeLogger.info(
                            VoxLogCategory.OTA,
                            VoxLogCode.OTA_CHECK_COMPLETED,
                            "Проверка обновлений завершена",
                            mapOf("resultCode" to VoxOtaErrorCode.NO_UPDATE.name, "elapsedMs" to elapsed.toString(), "retryable" to "false")
                        )
                        markCheckSucceeded(currentVersion, channelName)
                        mainHandler.post { callback.onNoUpdateAvailable(currentVersion) }
                        return@execute
                    }
                    throw e
                }

                val targetVersion = release.versionName
                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_RELEASE_PARSED,
                    "Информация о релизе успешно разобрана",
                    mapOf(
                        "targetVersion" to targetVersion,
                        "tag" to release.tagName,
                        "assetsCount" to release.assets.size.toString(),
                        "isPrerelease" to release.isPrerelease.toString()
                    )
                )

                val installedVersionCode = try {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionCode.toLong()
                } catch (e: Throwable) {
                    0L
                }

                val updateAvailable = VoxVersionComparator.isUpdateAvailable(
                    currentVersion,
                    targetVersion,
                    channel,
                    installedVersionCode,
                    release.versionCode
                )

                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_VERSION_COMPARED,
                    "Сравнение версий завершено",
                    mapOf(
                        "currentVersion" to currentVersion,
                        "targetVersion" to targetVersion,
                        "updateAvailable" to updateAvailable.toString(),
                        "channel" to channelName
                    )
                )

                val elapsed = System.currentTimeMillis() - startTimeMs

                if (!updateAvailable) {
                    VoxSafeLogger.info(
                        VoxLogCategory.OTA,
                        VoxLogCode.OTA_NO_UPDATE,
                        "У вас установлена последняя версия",
                        mapOf(
                            "currentVersion" to currentVersion,
                            "targetVersion" to targetVersion,
                            "resultCode" to VoxOtaErrorCode.VERSION_NOT_NEWER.name,
                            "channel" to channelName
                        )
                    )
                    VoxSafeLogger.info(
                        VoxLogCategory.OTA,
                        VoxLogCode.OTA_CHECK_COMPLETED,
                        "Проверка обновлений завершена",
                        mapOf(
                            "resultCode" to VoxOtaErrorCode.NO_UPDATE.name,
                            "elapsedMs" to elapsed.toString(),
                            "retryable" to "false"
                        )
                    )
                    markCheckSucceeded(currentVersion, channelName)
                    mainHandler.post { callback.onNoUpdateAvailable(currentVersion) }
                    return@execute
                }

                val supportedAbis = VoxApkVariantResolver.resolveSupportedAbis()
                val primaryAbi = supportedAbis.firstOrNull() ?: try { DeviceHelpers.getPrimaryAbi() } catch (e: Exception) { null }
                val targetVariant = VoxApkVariantResolver.resolveEffectiveTargetVariant(context)
                val selectedAsset = VoxReleaseAssetSelector.selectAsset(release.assets, targetVariant, supportedAbis)
                    ?: throw VoxOtaException(
                        VoxOtaErrorCode.NO_COMPATIBLE_ASSET,
                        "Compatible APK asset not found in release: ${release.tagName} (target=${targetVariant.id})",
                        VoxOtaStage.COMPARE,
                        null,
                        false
                    )
                val resolvedVariant = VoxApkVariant.fromAssetName(selectedAsset.name, selectedAsset.abi)
                frozenTarget = FrozenOtaTarget(
                    downloadUrl = selectedAsset.downloadUrl,
                    sha256 = selectedAsset.sha256,
                    certificateSha256 = selectedAsset.certificateSha256,
                    sizeBytes = selectedAsset.sizeBytes,
                    versionCode = release.versionCode,
                    channel = channel,
                    variant = resolvedVariant
                )

                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_UPDATE_AVAILABLE,
                    "Найдено доступное обновление",
                    mapOf(
                        "currentVersion" to currentVersion,
                        "targetVersion" to targetVersion,
                        "assetName" to selectedAsset.name
                    )
                )

                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_ASSET_SELECTED,
                    "Выбран файл обновления",
                    mapOf(
                        "assetName" to selectedAsset.name,
                        "sizeBytes" to selectedAsset.sizeBytes.toString(),
                        "deviceAbi" to (primaryAbi ?: "unknown")
                    )
                )

                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_CHECK_COMPLETED,
                    "Проверка обновлений завершена",
                    mapOf(
                        "resultCode" to VoxOtaErrorCode.UPDATE_AVAILABLE.name,
                        "elapsedMs" to elapsed.toString(),
                        "retryable" to "false"
                    )
                )

                markCheckSucceeded(currentVersion, channelName)
                mainHandler.post { callback.onUpdateAvailable(release, selectedAsset) }

            } catch (e: Throwable) {
                val elapsed = System.currentTimeMillis() - startTimeMs
                handleError(e, currentVersion, channelName, elapsed, callback)
            } finally {
                isInFlight.set(false)
            }
        }
    }

    /**
     * Загружает и проверяет выбранный APK файл обновления.
     */
    fun downloadAndVerify(
        asset: VoxReleaseAsset,
        release: VoxReleaseInfo,
        callback: Callback
    ) {
        executor.execute {
            var destinationFile: File? = null
            var tmpFile: File? = null
            var dlPhase = "CONNECT"
            var dlReadBytes = 0L
            var dlTotalBytes = -1L
            var dlEnc = "identity"
            isDownloadCancelled.set(false)
            try {
                // Client-side guard: reject same or older version before logging OTA_DOWNLOAD_STARTED or making network requests
                val installedVersionCode = try {
                    val pkg = context.packageName
                    if (pkg != null) context.packageManager.getPackageInfo(pkg, 0).versionCode.toLong() else 0L
                } catch (e: Throwable) {
                    0L
                }

                val currentVersionName = try {
                    val pkg = context.packageName
                    if (pkg != null) context.packageManager.getPackageInfo(pkg, 0).versionName else null
                } catch (e: Throwable) {
                    null
                }

                val activeFrozen = frozenTarget?.takeIf { it.downloadUrl == asset.downloadUrl } ?: FrozenOtaTarget(
                    downloadUrl = asset.downloadUrl,
                    sha256 = asset.sha256,
                    certificateSha256 = asset.certificateSha256,
                    sizeBytes = asset.sizeBytes,
                    versionCode = release.versionCode,
                    channel = try { VoxUpdateChannelManager.instance(context).getUpdateChannel() } catch (e: Throwable) { VoxUpdateChannel.STABLE },
                    variant = VoxApkVariant.fromAssetName(asset.name, asset.abi)
                )
                val userChannel = activeFrozen.channel
                val targetVersionCode = activeFrozen.versionCode

                val isStaleVersionCode = installedVersionCode > 0L && targetVersionCode != null && targetVersionCode > 0L && targetVersionCode <= installedVersionCode
                val isStaleVersionName = !currentVersionName.isNullOrBlank() && release.versionName.isNotBlank() &&
                        !VoxVersionComparator.isUpdateAvailable(
                            currentVersion = currentVersionName,
                            targetVersion = release.versionName,
                            channel = userChannel,
                            installedVersionCode = installedVersionCode,
                            targetVersionCode = targetVersionCode
                        )

                if (isStaleVersionCode || isStaleVersionName) {
                    throw VoxOtaException(
                        VoxOtaErrorCode.VERSION_NOT_NEWER,
                        "Candidate version (${release.versionName} / ${release.versionCode ?: 0}) is not newer than installed ($currentVersionName / $installedVersionCode)",
                        stage = VoxOtaStage.COMPARE,
                        isRetryable = false
                    )
                }
                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_DOWNLOAD_STARTED,
                    "Начато скачивание файла обновления",
                    mapOf("assetName" to asset.name)
                )

                val cacheDir = FileHelpers.getCacheDir(context) ?: context.cacheDir
                val freeSpace = cacheDir.usableSpace
                val requiredBytes = if (asset.sizeBytes > 0) asset.sizeBytes + 20 * 1024 * 1024L else 50 * 1024 * 1024L
                if (freeSpace in 1 until requiredBytes) {
                    throw VoxOtaException(
                        VoxOtaErrorCode.STORAGE_LOW,
                        "Недостаточно места на накопителе для загрузки обновления ($freeSpace байт свободно, требуется $requiredBytes байт)",
                        stage = VoxOtaStage.HTTP,
                        isRetryable = false
                    )
                }

                destinationFile = File(cacheDir, "update.apk")
                tmpFile = File(cacheDir, "update.apk.tmp")
                if (tmpFile.exists()) tmpFile.delete()
                if (destinationFile.exists()) destinationFile.delete()

                val startTime = System.currentTimeMillis()
                downloadToFile(asset.downloadUrl, tmpFile, { bytesRead, totalBytes, pct ->
                    dlReadBytes = bytesRead
                    dlTotalBytes = totalBytes
                    mainHandler.post { callback.onDownloadProgress(bytesRead, totalBytes, pct) }
                }, { ph, enc, tot ->
                    dlPhase = ph
                    dlEnc = enc
                    if (tot >= 0) dlTotalBytes = tot
                })
                dlPhase = "PREVALIDATE"
                val elapsedMs = System.currentTimeMillis() - startTime

                // Проверка контрольной суммы SHA-256 (из типизированного ассета или SHA256SUMS)
                var expectedSha256: String? = asset.sha256?.takeIf { it.isNotBlank() }
                if (expectedSha256.isNullOrBlank()) {
                    val sumsUrl = release.sha256SumsUrl ?: VoxReleaseAssetSelector.findSha256SumsAsset(release.assets)?.downloadUrl
                    if (!sumsUrl.isNullOrBlank()) {
                        try {
                            val sumsContent = downloadString(sumsUrl)
                            val sumsMap = VoxOtaSecurityVerifier.parseSha256Sums(sumsContent)
                            expectedSha256 = sumsMap[asset.name]
                        } catch (sumErr: Throwable) {
                            Log.w(TAG, "SHA256SUMS check skipped due to error: ${sumErr.message}")
                        }
                    }
                }

                val expectedCertSha256 = asset.certificateSha256?.takeIf { it.isNotBlank() }

                // Строгая предварительная валидация скачанного APK перед переименованием
                val supportedAbis = VoxApkVariantResolver.resolveSupportedAbis()
                val primaryAbi = supportedAbis.firstOrNull() ?: try { DeviceHelpers.getPrimaryAbi() } catch (e: Exception) { null }
                val activeTargetVariant = activeFrozen.variant.takeIf { it != VoxApkVariant.UNKNOWN }
                val frozenExpectedSha = expectedSha256 ?: activeFrozen.sha256?.takeIf { it.isNotBlank() }
                val frozenCertSha = expectedCertSha256 ?: activeFrozen.certificateSha256?.takeIf { it.isNotBlank() }
                val frozenSize = if (activeFrozen.sizeBytes > 0L) activeFrozen.sizeBytes else null
                VoxOtaPreInstallValidator.validateOrThrow(
                    context = context,
                    apkFile = tmpFile,
                    expectedSha256 = frozenExpectedSha,
                    expectedContentLength = frozenSize,
                    primaryAbi = primaryAbi,
                    expectedCertificateSha256 = frozenCertSha,
                    expectedVariant = activeTargetVariant,
                    supportedAbis = supportedAbis
                )
                frozenTarget = activeFrozen.copy(sha256 = frozenExpectedSha, certificateSha256 = frozenCertSha)

                // Атомарное перемещение временного файла в update.apk
                if (!tmpFile.renameTo(destinationFile)) {
                    tmpFile.copyTo(destinationFile, overwrite = true)
                    tmpFile.delete()
                }

                VoxSafeLogger.info(
                    VoxLogCategory.OTA,
                    VoxLogCode.OTA_DOWNLOAD_COMPLETED,
                    "Скачивание и предварительная валидация обновления завершены",
                    mapOf("assetName" to asset.name, "elapsedMs" to elapsedMs.toString(), "sizeBytes" to destinationFile.length().toString())
                )

                mainHandler.post { callback.onDownloadCompleted(destinationFile) }

            } catch (e: Throwable) {
                formatSafeDownloadError(
                    e,
                    phase = dlPhase,
                    readBytes = dlReadBytes,
                    totalBytes = dlTotalBytes,
                    encoding = dlEnc
                )?.let { safeErr ->
                    Log.e(TAG, "OTA_DOWNLOAD_ERROR: $safeErr")
                }
                tmpFile?.delete()
                destinationFile?.delete()
                val otaEx = if (e is VoxOtaException) e else classifyException(e)
                if (otaEx.code == VoxOtaErrorCode.INSTALL_CANCELLED || isDownloadCancelled.get()) {
                    Log.d(TAG, "Download cancelled, skipping error callback")
                } else {
                    handleError(e, "", "", 0L, callback)
                }
            } finally {
                activeDownloadConnection = null
            }
        }
    }

    private val installState by lazy { VoxOtaInstallState(context) }
    private val permissionPrefs by lazy { context.getSharedPreferences("vox_ota_install_prefs", Context.MODE_PRIVATE) }
    private val permissionPreflight = VoxOtaPermissionPreflight()
    private val installRequested = AtomicBoolean(false)
    // Only accessed on the main thread.
    private var pendingPermission: Pair<(File) -> Unit, ((VoxOtaErrorCode) -> Unit)?>? = null

    /** Returns whether the request was queued. Validation and session writes run on I/O. */
    @JvmOverloads
    fun installUpdate(apkFile: File, onError: ((VoxOtaErrorCode) -> Unit)? = null): Boolean {
        if (!apkFile.isFile || apkFile.length() < VoxOtaPreInstallValidator.MIN_SANE_APK_SIZE) return false
        if (!installRequested.compareAndSet(false, true)) return false
        val target = frozenTarget
        installExecutor.execute {
            try {
                installState.reconcile()
                check(installState.active() == null)
                val restoring = permissionPrefs.getString("pending_apk_path", null) == apkFile.absolutePath
                val expectedSha = permissionPrefs.getString("pending_sha256", null).takeIf { restoring } ?: target?.sha256
                val expectedCert = permissionPrefs.getString("pending_cert_sha256", null).takeIf { restoring }
                    ?: target?.certificateSha256
                val expectedSize = target?.sizeBytes?.takeIf { it > 0 }
                    ?: permissionPrefs.getLong("pending_size_bytes", 0).takeIf { restoring && it > 0 }
                val expectedVariant = target?.variant?.takeIf { it != VoxApkVariant.UNKNOWN }
                    ?: permissionPrefs.getString("pending_variant", null)?.takeIf { restoring }?.let { VoxApkVariant.fromId(it) }
                val expectedVersionCode = target?.versionCode?.takeIf { it > 0L }
                    ?: permissionPrefs.getLong("pending_version_code", 0L).takeIf { restoring && it > 0L }
                if (restoring) permissionPrefs.edit().clear().apply()

                // Bind the session copy to bytes from before validation, even without a release digest.
                val sha = expectedSha?.trim()?.takeIf { it.isNotEmpty() }
                    ?: VoxOtaSecurityVerifier.computeSha256(apkFile)
                validateInstallApk(context, apkFile, sha, expectedSize, expectedCert, expectedVariant)
                val pm = context.packageManager
                val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
                val version = archive?.otaVersionCode()
                if (archive?.packageName != context.packageName || version == null ||
                    version <= pm.getPackageInfo(context.packageName, 0).otaVersionCode() ||
                    (expectedVersionCode != null && version != expectedVersionCode)
                ) {
                    logOtaInstall("preflight", "archive_mismatch")
                    finishInstallRequest(onError, VoxOtaErrorCode.APK_INVALID)
                    return@execute
                }
                val digest = sha.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                if (!VoxOtaPermissionPreflight.canInstall(context)) {
                    check(permissionPrefs.edit().clear()
                        .putString("pending_apk_path", apkFile.absolutePath)
                        .putString("pending_sha256", sha)
                        .putString("pending_cert_sha256", expectedCert)
                        .putLong("pending_size_bytes", expectedSize ?: 0)
                        .putString("pending_variant", expectedVariant?.id)
                        .putLong("pending_version_code", expectedVersionCode ?: 0L)
                        .putBoolean("pending_awaiting_permission", true)
                        .putLong("pending_timestamp_ms", System.currentTimeMillis())
                        .commit())
                }
                mainHandler.post {
                    val submit: (File) -> Unit = { file ->
                        installExecutor.execute { submitInstall(file, digest, version, onError) }
                    }
                    val result = permissionPreflight.requestInstall(context, apkFile, submit)
                    logOtaInstall("preflight", result.name)
                    if (result != VoxOtaPermissionPreflight.Result.WAITING_FOR_PERMISSION) {
                        permissionPrefs.edit().clear().apply()
                    }
                    when (result) {
                        VoxOtaPermissionPreflight.Result.WAITING_FOR_PERMISSION -> pendingPermission = submit to onError
                        VoxOtaPermissionPreflight.Result.LAUNCHED -> Unit
                        else -> finishInstallRequest(onError, VoxOtaErrorCode.INSTALL_PERMISSION)
                    }
                }
            } catch (e: Exception) {
                logOtaInstall("preflight", e.javaClass.simpleName)
                finishInstallRequest(onError, (e as? VoxOtaException)?.code ?: VoxOtaErrorCode.INSTALL_FAILED)
            }
        }
        return true
    }

    private fun submitInstall(apk: File, digest: ByteArray, version: Long, onError: ((VoxOtaErrorCode) -> Unit)?) {
        val attempt = UUID.randomUUID().toString()
        var active: VoxOtaInstallState.Active? = null
        try {
            check(installState.active() == null)
            sessionInstaller().submit(
                context, apk, digest, ComponentName(context, VoxOtaInstallStatusReceiver::class.java), attempt,
                onCreated = { id ->
                    val record = VoxOtaInstallState.Active(id, version, context.packageName, attempt)
                    active = record
                    installState.save(record)
                    logOtaInstall("session", "created")
                },
                beforeCommit = { installState.save(checkNotNull(active).copy(phase = VoxOtaInstallState.Phase.COMMITTED)) }
            )
            logOtaInstall("commit", "submitted")
            installRequested.set(false)
        } catch (e: Exception) {
            runInstallTask("session") {
                if (installState.active()?.attempt == attempt) installState.clear()
            }
            logOtaInstall("commit", e.javaClass.simpleName)
            finishInstallRequest(onError, if (e is SecurityException) VoxOtaErrorCode.INSTALL_PERMISSION else VoxOtaErrorCode.INSTALL_FAILED)
        }
    }

    /** Called by the host on the main thread after returning from install permission settings. */
    fun resumePendingInstallIfPermitted(): Boolean {
        val pending = pendingPermission
        if (pending != null) {
            pendingPermission = null
            permissionPrefs.edit().clear().apply()
            val result = permissionPreflight.onResume(context, pending.first)
            logOtaInstall("preflight", result.name)
            if (result == VoxOtaPermissionPreflight.Result.LAUNCHED) return true
            finishInstallRequest(pending.second, VoxOtaErrorCode.INSTALL_PERMISSION)
            return false
        }

        // Settings can outlive this process. Revalidate the persisted APK once on return.
        if (installRequested.get()) return false
        if (!permissionPrefs.getBoolean("pending_awaiting_permission", false)) return false
        permissionPrefs.edit().remove("pending_awaiting_permission").apply()
        val path = permissionPrefs.getString("pending_apk_path", null)
        val age = System.currentTimeMillis() - permissionPrefs.getLong("pending_timestamp_ms", 0)
        if (path != null && age in 0..600_000 && VoxOtaPermissionPreflight.canInstall(context) &&
            installUpdate(File(path))
        ) return true
        permissionPrefs.edit().clear().apply()
        return false
    }

    internal fun handleInstallStatus(intent: Intent, finish: () -> Unit) {
        installExecutor.execute {
            try {
                runInstallTask("callback") { installState.handle(intent) }
            } finally {
                finish()
            }
        }
    }

    private inline fun runInstallTask(stage: String, task: () -> Unit) {
        try {
            task()
        } catch (e: Exception) {
            logOtaInstall(stage, e.javaClass.simpleName)
        }
    }

    private fun finishInstallRequest(onError: ((VoxOtaErrorCode) -> Unit)?, code: VoxOtaErrorCode) {
        installRequested.set(false)
        if (onError != null) mainHandler.post { onError(code) }
    }

    fun checkForUpdates(
        currentVersion: String,
        manifestUrls: Array<String>?,
        isBetaChannel: Boolean,
        isManual: Boolean,
        callback: Callback
    ) {
        val channel = if (isBetaChannel) VoxUpdateChannel.BETA else VoxUpdateChannel.STABLE
        checkForUpdates(currentVersion, manifestUrls, channel, isManual, callback)
    }

    fun checkForUpdates(
        currentVersion: String,
        manifestUrls: Array<String>?,
        isBetaChannel: Boolean,
        callback: Callback
    ) {
        val channel = if (isBetaChannel) VoxUpdateChannel.BETA else VoxUpdateChannel.STABLE
        checkForUpdates(currentVersion, manifestUrls, channel, false, callback)
    }

    private fun fetchReleaseInfo(
        manifestUrls: Array<String>?,
        channel: VoxUpdateChannel,
        currentVersion: String? = null
    ): VoxReleaseInfo {
        val installedVersionCode = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionCode.toLong()
        } catch (e: Throwable) {
            0L
        }

        // Сначала пробуем конфигурационные URL манифестов
        if (!manifestUrls.isNullOrEmpty()) {
            val isTypedUrl: (String) -> Boolean = { u ->
                u.endsWith("stable.json") || u.endsWith("beta.json") || u.endsWith("qa.json")
            }
            val typedUrls = manifestUrls.filter(isTypedUrl)
            val legacyUrls = manifestUrls.filter { !isTypedUrl(it) }

            // 1. Приоритетный путь: Типизированные манифесты v12 (stable.json, beta.json)
            if (typedUrls.isNotEmpty()) {
                val candidateReleases = mutableListOf<VoxReleaseInfo>()
                var hadValidTypedResponse = false

                for (url in typedUrls) {
                    val safeUrl = sanitizeUrl(url)
                    VoxSafeLogger.info(
                        VoxLogCategory.OTA,
                        VoxLogCode.OTA_ENDPOINT_REQUEST,
                        "Запрос типизированного манифеста канала",
                        mapOf("endpoint" to safeUrl, "channel" to channel.id, "stage" to VoxOtaStage.HTTP.name)
                    )
                    try {
                        val content = downloadString(url)
                        val parsed = VoxOtaReleaseParser.parseRelease(content, channel, currentVersion, installedVersionCode)
                        candidateReleases.add(parsed)
                        hadValidTypedResponse = true
                    } catch (e: Exception) {
                        if (e is VoxOtaException) {
                            if (e.code == VoxOtaErrorCode.VERSION_NOT_NEWER) {
                                // Манифест валиден, но версия не новее установленной
                                hadValidTypedResponse = true
                            } else if (e.code == VoxOtaErrorCode.RELEASE_NOT_FOUND && e.message?.contains("revoked", ignoreCase = true) == true) {
                                // Релиз явно отозван на сервере -> fail-closed, без отката на устаревшие каналы
                                VoxSafeLogger.warn(
                                    VoxLogCategory.OTA,
                                    VoxLogCode.OTA_NO_UPDATE,
                                    "Релиз отозван на сервере: отмена дальнейшего поиска",
                                    mapOf("endpoint" to safeUrl)
                                )
                                throw VoxOtaException(
                                    VoxOtaErrorCode.NO_UPDATE,
                                    "Релиз в канале ${channel.id} отозван на сервере",
                                    VoxOtaStage.PARSE
                                )
                            }
                        }
                        val is404 = (e as? VoxOtaException)?.httpStatus == 404 ||
                                (e as? VoxOtaException)?.code == VoxOtaErrorCode.RELEASE_NOT_FOUND ||
                                (e as? VoxOtaException)?.code == VoxOtaErrorCode.MANIFEST_MISSING
                        if (is404) {
                            VoxSafeLogger.warn(
                                VoxLogCategory.OTA,
                                VoxLogCode.OTA_MANIFEST_MISSING,
                                "Типизированный манифест не найден на сервере (404)",
                                mapOf("endpoint" to safeUrl, "httpStatus" to "404")
                            )
                        }
                        Log.w(TAG, "Failed to fetch/parse typed manifest from $safeUrl: ${e.message}")
                    }
                }

                if (candidateReleases.isNotEmpty()) {
                    val best = VoxOtaReleaseParser.selectBestRelease(candidateReleases, currentVersion, channel, installedVersionCode)
                    if (best != null) {
                        return best
                    }
                    throw VoxOtaException(
                        VoxOtaErrorCode.NO_UPDATE,
                        "No newer compatible release found in typed manifests for $currentVersion",
                        VoxOtaStage.COMPARE
                    )
                }

                if (hadValidTypedResponse) {
                    // Сервер вернул валидный типизированный манифест, но обновлений нет (код <= установленному)
                    throw VoxOtaException(
                        VoxOtaErrorCode.NO_UPDATE,
                        "Installed version is up to date according to typed channel manifest",
                        VoxOtaStage.COMPARE
                    )
                }
            }

            // 2. Резервный путь обратной совместимости: Legacy манифест (smarttube_vox.json)
            // Опрашивается ТОЛЬКО если типизированные манифесты v12 отсутствуют (404)
            if (legacyUrls.isNotEmpty()) {
                val legacyCandidates = mutableListOf<VoxReleaseInfo>()
                var lastLegacyException: Exception? = null
                for (url in legacyUrls) {
                    val safeUrl = sanitizeUrl(url)
                    VoxSafeLogger.info(
                        VoxLogCategory.OTA,
                        VoxLogCode.OTA_ENDPOINT_REQUEST,
                        "Запрос legacy манифеста обновления (fallback)",
                        mapOf("endpoint" to safeUrl, "stage" to VoxOtaStage.HTTP.name)
                    )
                    try {
                        val content = downloadString(url)
                        val parsed = VoxOtaReleaseParser.parseRelease(content, channel, currentVersion, installedVersionCode)
                        legacyCandidates.add(parsed)
                    } catch (e: Exception) {
                        lastLegacyException = e
                        Log.w(TAG, "Failed to fetch/parse legacy manifest from ${sanitizeUrl(url)}: ${e.message}")
                    }
                }

                if (legacyCandidates.isNotEmpty()) {
                    val best = VoxOtaReleaseParser.selectBestRelease(legacyCandidates, currentVersion, channel, installedVersionCode)
                    if (best != null) {
                        return best
                    }
                    throw VoxOtaException(
                        VoxOtaErrorCode.NO_UPDATE,
                        "No newer compatible release found in legacy manifest for $currentVersion",
                        VoxOtaStage.COMPARE
                    )
                }

                // Если все переданные URL потерпели сетевую ошибку (не 404), пробрасываем сетевую ошибку fail-closed
                if (lastLegacyException != null) {
                    val is404 = (lastLegacyException as? VoxOtaException)?.httpStatus == 404 ||
                            (lastLegacyException as? VoxOtaException)?.code == VoxOtaErrorCode.RELEASE_NOT_FOUND ||
                            (lastLegacyException as? VoxOtaException)?.code == VoxOtaErrorCode.MANIFEST_MISSING
                    if (!is404) {
                        if (lastLegacyException is VoxOtaException) throw lastLegacyException
                        throw classifyException(lastLegacyException, "Failed to reach legacy update servers: ${lastLegacyException.message}", VoxOtaStage.CONNECT)
                    }
                }
            }
        }

        // Резервный канал: официальный GitHub Releases API или тестовый источник (только в debug)
        val testUrl = VoxOtaTestHooks.resolveTestUpdateBaseUrl()
        val fallbackApi = if (!testUrl.isNullOrBlank()) {
            val clean = testUrl.trimEnd('/')
            when (channel) {
                VoxUpdateChannel.QA -> "$clean/releases"
                VoxUpdateChannel.BETA -> "$clean/releases"
                VoxUpdateChannel.STABLE -> "$clean/releases/latest"
            }
        } else {
            when (channel) {
                VoxUpdateChannel.QA -> GITHUB_RELEASES_LIST_API
                VoxUpdateChannel.BETA -> GITHUB_RELEASES_LIST_API
                VoxUpdateChannel.STABLE -> GITHUB_LATEST_RELEASE_API
            }
        }

        val safeApiUrl = sanitizeUrl(fallbackApi)
        VoxSafeLogger.info(
            VoxLogCategory.OTA,
            VoxLogCode.OTA_ENDPOINT_REQUEST,
            "Резервный запрос GitHub Releases API",
            mapOf("endpoint" to safeApiUrl, "stage" to VoxOtaStage.HTTP.name)
        )
        try {
            val content = downloadString(fallbackApi)
            return VoxOtaReleaseParser.parseRelease(content, channel, currentVersion, installedVersionCode)
        } catch (e: Exception) {
            if (e is VoxOtaException) throw e
            throw classifyException(e, "Failed to reach update servers: ${e.message}", VoxOtaStage.CONNECT)
        }
    }

    private fun downloadString(urlStr: String): String {
        val reqStartTime = System.currentTimeMillis()
        val conn = openConnectionWithRedirects(urlStr)
        try {
            val code = conn.responseCode
            val reqElapsed = System.currentTimeMillis() - reqStartTime

            VoxSafeLogger.info(
                VoxLogCategory.OTA,
                VoxLogCode.OTA_HTTP_RESULT,
                "HTTP ответ от сервера обновлений",
                mapOf("httpStatus" to code.toString(), "elapsedMs" to reqElapsed.toString())
            )

            if (code !in 200..299) {
                val remainingHeader = conn.getHeaderField("X-RateLimit-Remaining")
                val retryAfterHeader = conn.getHeaderField("Retry-After")
                val isRateLimited = code == 429 || (code == 403 && (remainingHeader == "0" || retryAfterHeader != null))

                val errorCode = when {
                    isRateLimited -> VoxOtaErrorCode.RATE_LIMIT
                    code == 404 -> VoxOtaErrorCode.RELEASE_NOT_FOUND
                    code in 500..599 -> VoxOtaErrorCode.HTTP_ERROR
                    code == 401 || code == 403 -> {
                        val errBody = try { conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "" } catch (e: Exception) { "" }
                        if (errBody.contains("rate limit", ignoreCase = true) || errBody.contains("API rate limit exceeded", ignoreCase = true)) {
                            VoxOtaErrorCode.RATE_LIMIT
                        } else {
                            VoxOtaErrorCode.FORBIDDEN
                        }
                    }
                    else -> VoxOtaErrorCode.HTTP_ERROR
                }

                val isRetryable = errorCode == VoxOtaErrorCode.RATE_LIMIT ||
                        errorCode == VoxOtaErrorCode.TIMEOUT ||
                        errorCode == VoxOtaErrorCode.HTTP_ERROR

                throw VoxOtaException(
                    code = errorCode,
                    message = "HTTP error $code while fetching ${sanitizeUrl(urlStr)}",
                    stage = VoxOtaStage.HTTP,
                    httpStatus = code,
                    isRetryable = isRetryable
                )
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            if (e is VoxOtaException) throw e
            throw classifyException(e, "Network error fetching ${sanitizeUrl(urlStr)}", VoxOtaStage.CONNECT)
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadToFile(
        urlStr: String,
        targetFile: File,
        onProgress: (bytesRead: Long, totalBytes: Long, percent: Int) -> Unit,
        onPhase: ((phase: String, encoding: String, totalBytes: Long) -> Unit)? = null
    ) {
        onPhase?.invoke("CONNECT", "identity", -1L)
        val conn = openConnectionWithRedirects(urlStr)
        activeDownloadConnection = conn
        try {
            if (isDownloadCancelled.get()) {
                throw VoxOtaException(
                    code = VoxOtaErrorCode.INSTALL_CANCELLED,
                    message = "Download cancelled by user",
                    stage = VoxOtaStage.HTTP,
                    httpStatus = null,
                    isRetryable = false
                )
            }

            onPhase?.invoke("HEADERS", "identity", -1L)
            val code = conn.responseCode
            val rawTe = conn.getHeaderField("Transfer-Encoding")?.lowercase() ?: ""
            val rawCe = conn.getHeaderField("Content-Encoding")?.lowercase() ?: ""
            val encEnum = when {
                rawTe.contains("chunked") -> "chunked"
                rawCe.contains("gzip") -> "gzip"
                rawCe.isEmpty() && rawTe.isEmpty() -> "identity"
                else -> "other"
            }
            if (code !in 200..299) {
                val remainingHeader = conn.getHeaderField("X-RateLimit-Remaining")
                val retryAfterHeader = conn.getHeaderField("Retry-After")
                val isRateLimited = code == 429 || (code == 403 && (remainingHeader == "0" || retryAfterHeader != null))
                val errorCode = when {
                    isRateLimited -> VoxOtaErrorCode.RATE_LIMIT
                    code == 404 -> VoxOtaErrorCode.RELEASE_NOT_FOUND
                    code == 401 || code == 403 -> VoxOtaErrorCode.FORBIDDEN
                    code in 500..599 -> VoxOtaErrorCode.HTTP_ERROR
                    else -> VoxOtaErrorCode.ASSET_DOWNLOAD_FAILED
                }
                throw VoxOtaException(
                    code = errorCode,
                    message = "HTTP error $code while downloading APK",
                    stage = VoxOtaStage.HTTP,
                    httpStatus = code,
                    isRetryable = errorCode == VoxOtaErrorCode.RATE_LIMIT || errorCode == VoxOtaErrorCode.HTTP_ERROR
                )
            }

            val totalBytes = conn.contentLength.toLong()
            var bytesCopied = 0L
            onPhase?.invoke("READ", encEnum, totalBytes)

            conn.inputStream.use { input ->
                FileOutputStream(targetFile).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        if (isDownloadCancelled.get()) {
                            throw VoxOtaException(
                                code = VoxOtaErrorCode.INSTALL_CANCELLED,
                                message = "Download cancelled by user",
                                stage = VoxOtaStage.HTTP,
                                httpStatus = null,
                                isRetryable = false
                            )
                        }
                        output.write(buffer, 0, read)
                        bytesCopied += read
                        if (totalBytes > 0L) {
                            val pct = ((bytesCopied * 100) / totalBytes).toInt().coerceIn(0, 100)
                            onProgress(bytesCopied, totalBytes, pct)
                        } else {
                            onProgress(bytesCopied, -1L, -1)
                        }
                    }
                    output.flush()
                    try {
                        output.fd.sync()
                    } catch (e: Exception) {
                        Log.w(TAG, "File descriptor sync skipped: ${e.message}")
                    }
                }
            }

            if (totalBytes > 0L && bytesCopied != totalBytes) {
                throw VoxOtaException(
                    VoxOtaErrorCode.DOWNLOAD_INCOMPLETE,
                    "Загрузка оборвана: получено $bytesCopied байт из ожидаемых $totalBytes",
                    stage = VoxOtaStage.HTTP,
                    httpStatus = code,
                    isRetryable = true
                )
            }
        } catch (e: Exception) {
            if (e is VoxOtaException) throw e
            throw classifyException(e, "Failed to download update APK: ${e.message}", VoxOtaStage.CONNECT)
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnectionWithRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        var redirectCount = 0
        val visitedUrls = mutableSetOf<String>()

        while (redirectCount < MAX_REDIRECTS) {
            if (!VoxOtaReleaseParser.isTrustedDownloadUrl(currentUrl)) {
                throw VoxOtaException(
                    code = VoxOtaErrorCode.INVALID_METADATA,
                    message = "Untrusted download URL or redirect target: ${sanitizeUrl(currentUrl)}",
                    stage = VoxOtaStage.CONNECT,
                    httpStatus = null,
                    isRetryable = false
                )
            }
            if (!visitedUrls.add(currentUrl)) {
                throw VoxOtaException(
                    code = VoxOtaErrorCode.NETWORK_ERROR,
                    message = "Redirect loop detected while accessing ${sanitizeUrl(initialUrl)}",
                    stage = VoxOtaStage.CONNECT,
                    httpStatus = null,
                    isRetryable = false
                )
            }
            val url = URL(currentUrl)
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/vnd.github.v3+json, application/json, */*")

            val status = conn.responseCode
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw VoxOtaException(
                        code = VoxOtaErrorCode.NETWORK_ERROR,
                        message = "Empty redirect location header",
                        stage = VoxOtaStage.CONNECT,
                        httpStatus = status,
                        isRetryable = false
                    )
                }
                val resolvedLocation = if (location.startsWith("http://") || location.startsWith("https://")) {
                    location
                } else {
                    URL(url, location).toString()
                }
                currentUrl = resolvedLocation
                redirectCount++
            } else {
                return conn
            }
        }
        throw VoxOtaException(
            code = VoxOtaErrorCode.NETWORK_ERROR,
            message = "Too many redirects while accessing ${sanitizeUrl(initialUrl)}",
            stage = VoxOtaStage.CONNECT,
            httpStatus = null,
            isRetryable = false
        )
    }

    private fun handleError(
        throwable: Throwable,
        currentVersion: String,
        channel: String,
        elapsedMs: Long,
        callback: Callback
    ) {
        val otaError = if (throwable is VoxOtaException) {
            throwable
        } else {
            classifyException(throwable)
        }

        val eventCode = when (otaError.code) {
            VoxOtaErrorCode.RATE_LIMIT -> VoxLogCode.OTA_RATE_LIMIT
            VoxOtaErrorCode.FORBIDDEN -> VoxLogCode.OTA_FORBIDDEN
            VoxOtaErrorCode.MANIFEST_MISSING -> VoxLogCode.OTA_MANIFEST_MISSING
            VoxOtaErrorCode.DNS_ERROR -> VoxLogCode.OTA_DNS_ERROR
            VoxOtaErrorCode.TIMEOUT -> VoxLogCode.OTA_TIMEOUT
            VoxOtaErrorCode.TLS_ERROR -> VoxLogCode.OTA_TLS_ERROR
            VoxOtaErrorCode.HTTP_ERROR -> VoxLogCode.OTA_HTTP_ERROR
            VoxOtaErrorCode.RELEASE_NOT_FOUND -> VoxLogCode.OTA_RELEASE_NOT_FOUND
            VoxOtaErrorCode.INVALID_RELEASE -> VoxLogCode.OTA_INVALID_RELEASE
            VoxOtaErrorCode.CHANNEL_MISMATCH -> VoxLogCode.OTA_CHANNEL_MISMATCH
            VoxOtaErrorCode.VERSION_NOT_NEWER -> VoxLogCode.OTA_PRE_VALIDATION_FAILED
            else -> VoxLogCode.OTA_FAILED
        }

        val extraDetails = mutableMapOf(
            "errorCode" to otaError.code.name,
            "stage" to otaError.stage.name,
            "httpStatus" to (otaError.httpStatus?.toString() ?: "none"),
            "isRetryable" to otaError.isRetryable.toString(),
            "reason" to (throwable.javaClass.simpleName),
            "channel" to channel,
            "currentVersion" to currentVersion
        )
        if (throwable is LinkageError) {
            val rawMsg = throwable.message ?: ""
            extraDetails["linkageSignature"] = rawMsg.replace(Regex("https?://\\S+"), "<url>").take(160)
            throwable.stackTrace.firstOrNull()?.let { frame ->
                extraDetails["topFrame"] = "${frame.className}.${frame.methodName}:${frame.lineNumber}"
            }
            Log.e(TAG, "OTA linkage failure: ${extraDetails["linkageSignature"]} at ${extraDetails["topFrame"] ?: "unknown"}")
        }

        VoxSafeLogger.error(
            VoxLogCategory.OTA,
            eventCode,
            "Ошибка процесса обновления: ${otaError.userMessageRu}",
            extraDetails
        )

        VoxSafeLogger.info(
            VoxLogCategory.OTA,
            VoxLogCode.OTA_CHECK_COMPLETED,
            "Проверка обновлений завершена с ошибкой",
            mapOf(
                "resultCode" to otaError.code.name,
                "elapsedMs" to elapsedMs.toString(),
                "retryable" to otaError.isRetryable.toString()
            )
        )

        if (otaError.code == VoxOtaErrorCode.RATE_LIMIT) {
            lastRateLimitTimeMs = System.currentTimeMillis()
            wasRateLimited = true
        }

        // RELEASE_NOT_FOUND трактуется как отсутствие обновлений без пугания пользователя
        if (otaError.code == VoxOtaErrorCode.RELEASE_NOT_FOUND ||
            otaError.code == VoxOtaErrorCode.NO_UPDATE ||
            otaError.code == VoxOtaErrorCode.VERSION_NOT_NEWER) {
            mainHandler.post { callback.onNoUpdateAvailable(currentVersion) }
        } else {
            mainHandler.post { callback.onError(otaError) }
        }
    }
}
