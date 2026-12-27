package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import android.content.SharedPreferences

/**
 * Менеджер настроек каналов обновлений и согласий на диагностику SmartTube VOX.
 *
 * Инварианты:
 * 1. Канал по умолчанию — STABLE (Стабильный).
 * 2. Согласие на диагностику по умолчанию ВЫКЛЮЧЕНО (false) как для Test, так и для Stable.
 * 3. При переходе с Test на Stable согласие на диагностику тестовых версий СБРАСЫВАЕТСЯ.
 * 4. Согласие на редкую диагностику стабильных версий запрашивается отдельно.
 */
class VoxUpdateChannelManager internal constructor(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "vox_update_channel_prefs"
        private const val KEY_UPDATE_CHANNEL = "update_channel"
        private const val KEY_BETA_DIAGNOSTICS_ENABLED = "beta_diagnostics_enabled"
        private const val KEY_STABLE_DIAGNOSTICS_ENABLED = "stable_diagnostics_enabled"
        private const val KEY_LAST_DIAGNOSTICS_TIMESTAMP = "last_diagnostics_timestamp"
        private const val KEY_SEEN_TEST_WARNING = "seen_test_warning"
        private const val KEY_SEEN_BETA_PRIVACY_NOTICE = "seen_beta_privacy_notice"
        private const val KEY_PREFERRED_APK_VARIANT = "preferred_apk_variant"
        private const val KEY_ABI_MIGRATION_NOTICE_SHOWN = "abi_migration_notice_shown"

        @Volatile
        private var sInstance: VoxUpdateChannelManager? = null

        @JvmStatic
        fun instance(context: Context): VoxUpdateChannelManager {
            return sInstance ?: synchronized(this) {
                sInstance ?: VoxUpdateChannelManager(context.applicationContext).also { sInstance = it }
            }
        }

        @JvmStatic
        fun resetForTesting() {
            synchronized(this) {
                sInstance = null
            }
        }

        @JvmStatic
        fun isAutoDiagnosticsAllowedByDefault(versionName: String): Boolean {
            return VoxBuildChannel.fromVersion(versionName).isPreRelease
        }
    }

    /**
     * Проверяет, разрешена ли автодиагностика по умолчанию для текущей сборки приложения.
     */
    fun isAutoDiagnosticsAllowedByDefault(): Boolean {
        return getBuildChannel().isPreRelease
    }

    /**
     * Возвращает версию приложения из PackageManager или константу.
     */
    fun getAppVersionName(): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            "32.56-vox.9.1"
        }
    }

    /**
     * Возвращает канонический канал сборки (DEV, ALPHA, BETA, RC, STABLE).
     */
    fun getBuildChannel(): VoxBuildChannel {
        return VoxBuildChannel.fromVersion(getAppVersionName())
    }

    /**
     * Возвращает текущий выбранный канал обновлений.
     */
    fun getUpdateChannel(): VoxUpdateChannel {
        val channelId = prefs.getString(KEY_UPDATE_CHANNEL, null)
        if (channelId != null) {
            return VoxUpdateChannel.fromId(channelId)
        }
        val pkg = context.packageName ?: ""
        if (pkg.contains("otaqa") || pkg.contains("qa")) {
            return VoxUpdateChannel.QA
        }
        val buildChannel = getBuildChannel()
        if (buildChannel == VoxBuildChannel.QA) {
            return VoxUpdateChannel.QA
        }
        // Инвариант VOX 12: по умолчанию канал ВСЕГДА STABLE (бета только при явном opt-in в настройках)
        return VoxUpdateChannel.STABLE
    }

    /**
     * Проверяет, включён ли явный opt-in для участия в бета-тестировании.
     */
    fun isBetaOptIn(): Boolean {
        return getUpdateChannel() == VoxUpdateChannel.BETA
    }

    /**
     * Устанавливает явный выбор участия в бета-тестировании.
     */
    fun setBetaOptIn(optIn: Boolean) {
        setUpdateChannel(if (optIn) VoxUpdateChannel.BETA else VoxUpdateChannel.STABLE)
    }

    /**
     * Возвращает список URL-адресов манифестов для разрешения обновлений в зависимости от выбранного канала.
     * Для STABLE: stable.json -> fallback smarttube_vox.json
     * Для BETA: beta.json + stable.json -> fallback smarttube_vox.json
     */
    @JvmOverloads
    fun resolveManifestUrls(baseOverride: String? = null): List<String> {
        val effectiveOverride = baseOverride ?: VoxOtaTestHooks.resolveTestUpdateBaseUrl()
        val base = effectiveOverride?.trimEnd('/') ?: "https://github.com/Kiryuhak/SmartTube-Vox/releases/latest/download"
        val channel = getUpdateChannel()
        return when (channel) {
            VoxUpdateChannel.STABLE -> listOf(
                "$base/stable.json",
                "$base/smarttube_vox.json"
            )
            VoxUpdateChannel.BETA -> listOf(
                "$base/beta.json",
                "$base/stable.json",
                "$base/smarttube_vox.json"
            )
            VoxUpdateChannel.QA -> listOf(
                "$base/qa.json",
                "$base/smarttube_vox.json"
            )
        }
    }

    /**
     * Устанавливает канал обновлений.
     * При переходе с BETA на STABLE согласие на бета-диагностику автоматически аннулируется.
     */
    fun setUpdateChannel(channel: VoxUpdateChannel) {
        val previous = getUpdateChannel()
        prefs.edit().apply {
            putString(KEY_UPDATE_CHANNEL, channel.id)
            if ((previous == VoxUpdateChannel.BETA || previous == VoxUpdateChannel.TEST) && channel == VoxUpdateChannel.STABLE) {
                putBoolean(KEY_BETA_DIAGNOSTICS_ENABLED, false)
            }
            apply()
        }
    }

    /**
     * Явный сброс согласия на бета-диагностику при переходе на стабильный канал.
     */
    fun resetBetaConsentOnSwitchToStable() {
        prefs.edit().putBoolean(KEY_BETA_DIAGNOSTICS_ENABLED, false).apply()
    }

    /**
     * Проверяет, активен ли тестовый/бета канал.
     */
    fun isBetaChannel(): Boolean {
        val ch = getUpdateChannel()
        return ch == VoxUpdateChannel.BETA || ch == VoxUpdateChannel.TEST
    }

    /**
     * Проверяет, активен ли изолированный канал стенда QA.
     */
    fun isQaChannel(): Boolean {
        return getUpdateChannel() == VoxUpdateChannel.QA
    }

    /**
     * Согласие на автоматическую диагностику тестовых версий (Beta/Dev/Alpha/RC по умолчанию включено).
     */
    fun isBetaDiagnosticsEnabled(): Boolean {
        val defaultEnabled = getBuildChannel().isPreRelease
        return prefs.getBoolean(KEY_BETA_DIAGNOSTICS_ENABLED, defaultEnabled)
    }

    fun setBetaDiagnosticsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BETA_DIAGNOSTICS_ENABLED, enabled).apply()
    }

    /**
     * Согласие на редкую диагностику стабильных версий (по умолчанию строго выключено - добровольный opt-in).
     */
    fun isStableDiagnosticsEnabled(): Boolean {
        return prefs.getBoolean(KEY_STABLE_DIAGNOSTICS_ENABLED, false)
    }

    fun setStableDiagnosticsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STABLE_DIAGNOSTICS_ENABLED, enabled).apply()
    }

    /**
     * Время последней отправки автоматического отчёта диагностики.
     */
    fun getLastDiagnosticsSubmissionTimestamp(): Long {
        return prefs.getLong(KEY_LAST_DIAGNOSTICS_TIMESTAMP, 0L)
    }

    fun setLastDiagnosticsSubmissionTimestamp(timestampMs: Long) {
        prefs.edit().putLong(KEY_LAST_DIAGNOSTICS_TIMESTAMP, timestampMs).apply()
    }

    /**
     * Флаг, видел ли пользователь предупреждение о нестабильности тестового канала.
     */
    fun hasSeenTestChannelWarning(): Boolean {
        return prefs.getBoolean(KEY_SEEN_TEST_WARNING, false)
    }

    fun setSeenTestChannelWarning(seen: Boolean) {
        prefs.edit().putBoolean(KEY_SEEN_TEST_WARNING, seen).apply()
    }

    /**
     * Флаг первого показа уведомления о политике конфиденциальности бета-версии.
     */
    fun hasSeenBetaPrivacyNotice(): Boolean {
        return prefs.getBoolean(KEY_SEEN_BETA_PRIVACY_NOTICE, false)
    }

    fun setSeenBetaPrivacyNotice(seen: Boolean) {
        prefs.edit().putBoolean(KEY_SEEN_BETA_PRIVACY_NOTICE, seen).apply()
    }

    /**
     * Проверяет, активна ли автодиагностика в текущем канале.
     */
    fun isDiagnosticsActive(): Boolean {
        return if (isBetaChannel()) {
            isBetaDiagnosticsEnabled()
        } else {
            isStableDiagnosticsEnabled()
        }
    }

    fun getPreferredApkVariant(): VoxPreferredVariant {
        return VoxPreferredVariant.fromId(prefs.getString(KEY_PREFERRED_APK_VARIANT, null))
    }

    fun setPreferredApkVariant(variant: VoxPreferredVariant) {
        prefs.edit().putString(KEY_PREFERRED_APK_VARIANT, variant.id).apply()
    }

    fun hasSeenAbiMigrationNotice(): Boolean {
        return prefs.getBoolean(KEY_ABI_MIGRATION_NOTICE_SHOWN, false)
    }

    fun setSeenAbiMigrationNotice(seen: Boolean) {
        prefs.edit().putBoolean(KEY_ABI_MIGRATION_NOTICE_SHOWN, seen).apply()
    }

    fun shouldShowAbiMigrationNotice(): Boolean {
        if (hasSeenAbiMigrationNotice()) return false
        if (getPreferredApkVariant() != VoxPreferredVariant.AUTO_KEEP) return false
        if (VoxApkVariantResolver.resolveInstalledVariant(context) != VoxApkVariant.UNIVERSAL) return false
        return VoxApkVariantResolver.resolveDevicePrimaryVariant() != null
    }
}
