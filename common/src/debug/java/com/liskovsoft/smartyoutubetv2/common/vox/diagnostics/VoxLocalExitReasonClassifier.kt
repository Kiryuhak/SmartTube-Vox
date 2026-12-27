package com.liskovsoft.smartyoutubetv2.common.vox.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Looper
import androidx.annotation.RequiresApi

/**
 * Debug-only local exit-reason classifier (API 30+ ApplicationExitInfo).
 *
 * Excluded from release artifacts by living in the `debug` source set.
 * Never reads `traceInputStream`, never retains raw `description` or PII,
 * and never hooks into `VoxDiagnosticReport` or auto-upload.
 */
enum class VoxLocalExitReason {
    UNKNOWN,
    CRASH,
    CRASH_NATIVE,
    ANR,
    LOW_MEMORY,
    USER_REQUESTED,
    EXIT_SELF,
    OTHER
}

enum class VoxExitDeltaBucket {
    UNKNOWN,
    UNDER_ONE_MIN,
    ONE_TO_FIVE_MIN,
    FIVE_TO_THIRTY_MIN,
    OVER_THIRTY_MIN
}

data class VoxLocalExitRecord(
    val packageName: String,
    val reasonCode: Int,
    val timestampMs: Long
)

data class VoxLocalExitResult(
    val reason: VoxLocalExitReason,
    val deltaBucket: VoxExitDeltaBucket
) {
    fun toSafeSummary(): String = "reason=${reason.name},delta=${deltaBucket.name}"
}

object VoxLocalExitReasonClassifier {
    private const val API_R = 30 // Build.VERSION_CODES.R
    private const val ONE_MIN_MS = 60_000L
    private const val FIVE_MIN_MS = 300_000L
    private const val THIRTY_MIN_MS = 1_800_000L

    fun classifyLatestExit(context: Context, sessionEndMs: Long): VoxLocalExitResult {
        val sdkInt = Build.VERSION.SDK_INT
        val isMainThread = Looper.getMainLooper().thread == Thread.currentThread()
        val ownPackage = context.packageName
        return classifyLatestExit(
            sdkInt = sdkInt,
            isMainThread = isMainThread,
            ownPackageName = ownPackage,
            sessionEndMs = sessionEndMs
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                queryHistoricalExitsApi30(context, ownPackage)
            } else {
                emptyList()
            }
        }
    }

    internal fun classifyLatestExit(
        sdkInt: Int,
        isMainThread: Boolean,
        ownPackageName: String,
        sessionEndMs: Long,
        exitProvider: () -> List<VoxLocalExitRecord>
    ): VoxLocalExitResult {
        check(!isMainThread) { "VoxLocalExitReasonClassifier must run off the main thread" }
        if (sdkInt < API_R) {
            return VoxLocalExitResult(VoxLocalExitReason.UNKNOWN, VoxExitDeltaBucket.UNKNOWN)
        }

        val ownLatest = exitProvider()
            .asSequence()
            .filter { it.packageName == ownPackageName }
            .maxByOrNull { it.timestampMs }
            ?: return VoxLocalExitResult(VoxLocalExitReason.UNKNOWN, VoxExitDeltaBucket.UNKNOWN)

        return VoxLocalExitResult(
            reason = mapReasonCode(ownLatest.reasonCode),
            deltaBucket = bucketDelta(ownLatest.timestampMs - sessionEndMs)
        )
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun queryHistoricalExitsApi30(
        context: Context,
        ownPackageName: String
    ): List<VoxLocalExitRecord> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return emptyList()
        return am.getHistoricalProcessExitReasons(ownPackageName, 0, 5)
            .map { info ->
                // Intentionally ignore info.traceInputStream and info.description (no PII/traces).
                VoxLocalExitRecord(
                    packageName = ownPackageName,
                    reasonCode = info.reason,
                    timestampMs = info.timestamp
                )
            }
    }

    private fun mapReasonCode(code: Int): VoxLocalExitReason = when (code) {
        ApplicationExitInfo.REASON_CRASH -> VoxLocalExitReason.CRASH
        ApplicationExitInfo.REASON_CRASH_NATIVE -> VoxLocalExitReason.CRASH_NATIVE
        ApplicationExitInfo.REASON_ANR -> VoxLocalExitReason.ANR
        ApplicationExitInfo.REASON_LOW_MEMORY -> VoxLocalExitReason.LOW_MEMORY
        ApplicationExitInfo.REASON_USER_REQUESTED -> VoxLocalExitReason.USER_REQUESTED
        ApplicationExitInfo.REASON_EXIT_SELF -> VoxLocalExitReason.EXIT_SELF
        else -> VoxLocalExitReason.OTHER
    }

    private fun bucketDelta(deltaMs: Long): VoxExitDeltaBucket {
        if (deltaMs < 0L) return VoxExitDeltaBucket.UNKNOWN
        return when {
            deltaMs < ONE_MIN_MS -> VoxExitDeltaBucket.UNDER_ONE_MIN
            deltaMs < FIVE_MIN_MS -> VoxExitDeltaBucket.ONE_TO_FIVE_MIN
            deltaMs < THIRTY_MIN_MS -> VoxExitDeltaBucket.FIVE_TO_THIRTY_MIN
            else -> VoxExitDeltaBucket.OVER_THIRTY_MIN
        }
    }
}
