package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import java.io.File

/**
 * Release no-op implementation of OTA test hooks.
 * Physically excludes test URL overrides and mock archive bypasses from release builds.
 */
internal object VoxOtaTestHooks {
    var testUpdateBaseUrl: String?
        get() = null
        set(_) {
            // No-op in release builds.
        }

    fun resolveTestUpdateBaseUrl(): String? = null

    fun isMockPackageArchiveAllowed(context: Context, apkFile: File): Boolean = false
}
