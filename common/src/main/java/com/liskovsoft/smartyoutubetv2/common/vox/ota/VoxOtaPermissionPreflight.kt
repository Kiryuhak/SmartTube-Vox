package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import java.io.File

/** Keep one instance with the OTA flow and forward the host's onResume to it. */
class VoxOtaPermissionPreflight(
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime
) {
    enum class Result {
        LAUNCHED, WAITING_FOR_PERMISSION, PERMISSION_DENIED, SETTINGS_UNAVAILABLE, DUPLICATE, IDLE
    }

    private data class Request(val apk: File, val timestampMs: Long)

    private var pending: Request? = null
    private var lastLaunch: Request? = null

    /** Call with a validated APK. The launch callback can dispatch work to an I/O thread. */
    @Synchronized
    fun requestInstall(context: Context, validatedApk: File, launch: (File) -> Unit): Result {
        val request = Request(validatedApk.absoluteFile, elapsedRealtime())
        if (pending != null || isDuplicate(request)) return Result.DUPLICATE
        if (canInstall(context)) return launchIfAllowed(context, request, launch)

        pending = request
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName)
        )
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            Result.WAITING_FOR_PERMISSION
        } catch (e: ActivityNotFoundException) {
            pending = null
            Result.SETTINGS_UNAVAILABLE
        } catch (e: SecurityException) {
            pending = null
            Result.SETTINGS_UNAVAILABLE
        }
    }

    @Synchronized
    fun onResume(context: Context, launch: (File) -> Unit): Result {
        val request = pending ?: return Result.IDLE
        pending = null
        return launchIfAllowed(context, request.copy(timestampMs = elapsedRealtime()), launch)
    }

    private fun isDuplicate(request: Request): Boolean {
        val previous = lastLaunch ?: return false
        return previous.apk == request.apk &&
            request.timestampMs - previous.timestampMs in 0L until DEBOUNCE_MS
    }

    private fun launchIfAllowed(context: Context, request: Request, launch: (File) -> Unit): Result {
        if (isDuplicate(request)) return Result.DUPLICATE
        if (!canInstall(context)) return Result.PERMISSION_DENIED
        lastLaunch = request
        launch(request.apk)
        return Result.LAUNCHED
    }

    companion object {
        private const val DEBOUNCE_MS = 1_000L

        fun canInstall(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                context.packageManager.canRequestPackageInstalls()
    }
}
