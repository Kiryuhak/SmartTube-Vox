package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode
import com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger

class VoxOtaInstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != VoxOtaSessionInstaller.statusAction(context)) return
        val result = goAsync()
        VoxOtaUpdateManager.instance(context).handleInstallStatus(intent) { result?.finish() }
    }
}

/** Accessed on the OTA install executor, including broadcast handling and startup reconciliation. */
internal class VoxOtaInstallState(private val context: Context) {
    enum class Phase { WRITING, COMMITTED, CONFIRMATION_REQUESTED }

    internal data class Active(
        val id: Int,
        val version: Long,
        val packageName: String,
        val attempt: String,
        val phase: Phase = Phase.WRITING,
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    private val prefs = context.getSharedPreferences("vox_ota_active_install", Context.MODE_PRIVATE)
    private val installer get() = context.packageManager.packageInstaller

    fun active(): Active? {
        val id = prefs.getInt("session_id", -1)
        val version = prefs.getLong("target_version_code", 0)
        val attempt = prefs.getString("attempt", null)
        val packageName = prefs.getString("package_name", null)
        val storedPhase = prefs.getString("phase", null)
        val updatedAtMs = prefs.getLong("updated_at_ms", System.currentTimeMillis())
        val phase = Phase.values().firstOrNull { it.name == storedPhase }
        if (id < 0 || version <= 0 || attempt.isNullOrEmpty() || packageName != context.packageName || phase == null) {
            return null
        }
        return Active(id, version, context.packageName, attempt, phase, updatedAtMs)
    }

    fun save(active: Active) {
        val now = System.currentTimeMillis()
        check(prefs.edit()
            .putInt("session_id", active.id)
            .putLong("target_version_code", active.version)
            .putString("package_name", active.packageName)
            .putString("attempt", active.attempt)
            .putString("phase", active.phase.name)
            .putLong("updated_at_ms", now)
            .commit())
    }

    fun clear() {
        check(prefs.edit().clear().commit())
    }

    fun reconcile() {
        val active = active()
        if (active == null) {
            if (prefs.contains("session_id")) {
                clear()
                logOtaInstall("reconciliation", "invalid_record")
            }
            return
        }
        val installed = installedVersion()
        val session = ownedSession(active)
        when {
            installed >= active.version -> {
                clearPendingConfirmation(active)
                clear()
                logOtaInstall("reconciliation", "installed")
            }
            session == null -> {
                clearPendingConfirmation(active)
                clear()
                logOtaInstall("reconciliation", "session_missing")
            }
            active.phase == Phase.WRITING || (Build.VERSION.SDK_INT >= 26 && !session.isSealed) -> {
                clearPendingConfirmation(active)
                abandon(active)
                clear()
                logOtaInstall("reconciliation", "uncommitted")
            }
            active.phase == Phase.COMMITTED -> {
                if (System.currentTimeMillis() - active.updatedAtMs > STALE_SESSION_TIMEOUT_MS) {
                    clearPendingConfirmation(active)
                    abandon(active)
                    clear()
                    logOtaInstall("reconciliation", "stale_committed_timeout")
                    return
                }
                val pending = takePendingConfirmation(active)
                if (pending != null) {
                    if (isForegroundHostAvailable() && launchConfirmation(active.id, pending)) {
                        save(active.copy(phase = Phase.CONFIRMATION_REQUESTED))
                        logOtaInstall("pending", "resumed_confirmation")
                    } else {
                        storePendingConfirmation(active, pending)
                    }
                }
            }
            active.phase == Phase.CONFIRMATION_REQUESTED -> {
                if (System.currentTimeMillis() - active.updatedAtMs > STALE_SESSION_TIMEOUT_MS) {
                    clearPendingConfirmation(active)
                    abandon(active)
                    clear()
                    logOtaInstall("reconciliation", "stale_confirmation_timeout")
                }
            }
        }
    }

    fun handle(intent: Intent) {
        val active = active() ?: return
        val reportedPackage = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
        if (intent.action != VoxOtaSessionInstaller.statusAction(context) ||
            intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != active.id ||
            intent.data != VoxOtaSessionInstaller.attemptUri(active.attempt) ||
            (reportedPackage != null && reportedPackage != active.packageName) ||
            !intent.hasExtra(PackageInstaller.EXTRA_STATUS) ||
            active.phase == Phase.WRITING
        ) {
            logOtaInstall("callback", "ignored")
            return
        }

        when (val status = VoxOtaSessionInstaller.readStatus(intent)) {
            is VoxOtaSessionInstaller.Status.PendingUserAction -> {
                if (active.phase != Phase.COMMITTED || ownedSession(active) == null) return
                logOtaInstall("pending", "user_action")
                if (!isForegroundHostAvailable()) {
                    storePendingConfirmation(active, status.confirmation)
                    logOtaInstall("pending", "deferred_to_foreground")
                    return
                }
                if (launchConfirmation(active.id, status.confirmation)) {
                    save(active.copy(phase = Phase.CONFIRMATION_REQUESTED))
                } else {
                    fail(active, "confirmation_unavailable")
                }
            }
            VoxOtaSessionInstaller.Status.Success -> {
                clearPendingConfirmation(active)
                val installed = installedVersion()
                if (installed >= active.version) {
                    clear()
                    logOtaInstall("success", "installed")
                } else {
                    logOtaInstall("success", "version_unconfirmed")
                }
            }
            VoxOtaSessionInstaller.Status.Aborted -> fail(active, "aborted")
            is VoxOtaSessionInstaller.Status.Failure -> fail(active, status.code.toString())
        }
    }

    private fun isForegroundHostAvailable(): Boolean {
        val hostActivity = com.liskovsoft.smartyoutubetv2.common.vox.ota.hud.VoxOtaHudPresenter.findActivity(context)
        if (hostActivity != null) {
            return com.liskovsoft.smartyoutubetv2.common.utils.Utils.isAppInForegroundFixed()
        }
        return context !is android.app.Application
    }

    private fun launchConfirmation(id: Int, confirmation: Intent): Boolean {
        return try {
            if (!isForegroundHostAvailable()) return false
            if (confirmation.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, id) != id) return false
            val activity = context.packageManager.resolveActivity(confirmation, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo ?: return false
            val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            if (activity.applicationInfo.flags and systemFlags == 0) return false
            val target = Intent(confirmation)
                .apply { selector = null }
                .setComponent(ComponentName(activity.packageName, activity.name))
            val hostActivity = com.liskovsoft.smartyoutubetv2.common.vox.ota.hud.VoxOtaHudPresenter.findActivity(context)
            if (hostActivity != null) {
                hostActivity.startActivity(target)
                true
            } else if (context !is android.app.Application) {
                context.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } else {
                false
            }
        } catch (e: RuntimeException) {
            false
        }
    }

    private fun fail(active: Active, result: String) {
        clearPendingConfirmation(active)
        abandon(active)
        clear()
        logOtaInstall("failure", result)
    }

    companion object {
        private const val STALE_SESSION_TIMEOUT_MS = 120_000L

        @Volatile
        private var pendingConfirmation: Pair<String, Intent>? = null

        private fun storePendingConfirmation(active: Active, intent: Intent) {
            pendingConfirmation = active.attempt to Intent(intent)
        }

        private fun takePendingConfirmation(active: Active): Intent? {
            val current = pendingConfirmation ?: return null
            if (current.first != active.attempt) return null
            pendingConfirmation = null
            return current.second
        }

        private fun clearPendingConfirmation(active: Active) {
            if (pendingConfirmation?.first == active.attempt) pendingConfirmation = null
        }
    }

    private fun ownedSession(active: Active): PackageInstaller.SessionInfo? =
        installer.mySessions.firstOrNull {
            it.sessionId == active.id && it.appPackageName == active.packageName
        }

    private fun abandon(active: Active) {
        try {
            if (ownedSession(active) != null) installer.abandonSession(active.id)
        } catch (e: RuntimeException) {
            logOtaInstall("session", "abandon_failed")
        }
    }

    private fun installedVersion(): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).otaVersionCode()
}

@Suppress("DEPRECATION")
internal fun PackageInfo.otaVersionCode(): Long =
    if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

internal fun logOtaInstall(stage: String, result: String) {
    VoxSafeLogger.info(
        VoxLogCategory.OTA,
        VoxLogCode.OTA_INSTALL_REQUESTED,
        "OTA installation",
        mapOf("stage" to stage, "result" to result)
    )
}
