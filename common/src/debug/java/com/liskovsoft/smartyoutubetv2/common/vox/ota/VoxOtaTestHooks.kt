package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import com.liskovsoft.smartyoutubetv2.common.BuildConfig
import java.io.File

/**
 * Debug-only implementation of OTA test hooks (local HTTP base URL overrides and mock archive allowance).
 */
internal object VoxOtaTestHooks {
    @Volatile
    var testUpdateBaseUrl: String? = null

    fun resolveTestUpdateBaseUrl(): String? {
        if (!BuildConfig.DEBUG) return null
        return testUpdateBaseUrl
            ?: System.getProperty("vox.ota.test_base_url")
            ?: getAndroidDebugProp("debug.vox.ota_base_url")
    }

    fun isMockPackageArchiveAllowed(context: Context, apkFile: File): Boolean {
        if (!BuildConfig.DEBUG) return false
        return try {
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0) == null
        } catch (_: Throwable) {
            true
        }
    }

    private fun getAndroidDebugProp(key: String): String? {
        return try {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getMethod("get", String::class.java)
            val value = method.invoke(null, key) as? String
            if (value.isNullOrBlank()) null else value
        } catch (_: Throwable) {
            null
        }
    }
}
