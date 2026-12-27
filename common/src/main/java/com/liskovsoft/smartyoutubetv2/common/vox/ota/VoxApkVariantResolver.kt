package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.liskovsoft.sharedutils.helpers.DeviceHelpers
import java.io.File
import java.util.zip.ZipFile

/**
 * Единый источник истины для определения установленного и целевого ABI-варианта APK.
 *
 * Приоритет определения:
 * 1. Build-time manifest meta-data (`com.liskovsoft.smartyoutubetv2.VOX_APK_VARIANT`)
 * 2. Fallback по структуре `lib/<abi>/` внутри APK-архива (для legacy 9.2/11 сборок)
 */
object VoxApkVariantResolver {

    const val META_DATA_KEY = "com.liskovsoft.smartyoutubetv2.VOX_APK_VARIANT"

    @JvmStatic
    fun resolveInstalledVariant(context: Context): VoxApkVariant {
        try {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            val marker = appInfo.metaData?.getString(META_DATA_KEY)
            val fromMeta = VoxApkVariant.fromId(marker)
            if (fromMeta != VoxApkVariant.UNKNOWN) {
                return fromMeta
            }
            val sourceDir = appInfo.sourceDir
            if (!sourceDir.isNullOrBlank()) {
                val fromZip = resolveVariantFromApkZip(File(sourceDir))
                if (fromZip != VoxApkVariant.UNKNOWN) {
                    return fromZip
                }
            }
        } catch (_: Throwable) {
        }
        return VoxApkVariant.UNKNOWN
    }

    @JvmStatic
    fun resolveManifestVariant(context: Context, apkFile: File): VoxApkVariant {
        return try {
            val pm = context.packageManager
            val info = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_META_DATA)
            val marker = info?.applicationInfo?.metaData?.getString(META_DATA_KEY)
            VoxApkVariant.fromId(marker)
        } catch (_: Throwable) {
            VoxApkVariant.UNKNOWN
        }
    }

    @JvmStatic
    fun resolveArchiveVariant(context: Context, apkFile: File): VoxApkVariant {
        val fromMeta = resolveManifestVariant(context, apkFile)
        if (fromMeta != VoxApkVariant.UNKNOWN) {
            return fromMeta
        }
        return resolveVariantFromApkZip(apkFile)
    }

    @JvmStatic
    fun resolveVariantFromApkZip(apkFile: File): VoxApkVariant {
        if (!apkFile.exists() || !apkFile.isFile) {
            return VoxApkVariant.UNKNOWN
        }
        return try {
            ZipFile(apkFile).use { zip ->
                val abis = HashSet<String>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    if (name.startsWith("lib/")) {
                        val parts = name.split('/')
                        if (parts.size >= 3 && parts[1].isNotBlank()) {
                            abis.add(parts[1].lowercase())
                        }
                    }
                }
                when {
                    abis.size >= 2 -> VoxApkVariant.UNIVERSAL
                    abis.size == 1 -> VoxApkVariant.fromId(abis.first())
                    else -> VoxApkVariant.UNKNOWN
                }
            }
        } catch (_: Throwable) {
            VoxApkVariant.UNKNOWN
        }
    }

    @JvmStatic
    fun resolveSupportedAbis(): List<String> {
        val supported = try {
            Build.SUPPORTED_ABIS?.filter { !it.isNullOrBlank() } ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
        if (supported.isNotEmpty()) {
            return supported
        }
        val primary = try {
            DeviceHelpers.getPrimaryAbi()
        } catch (_: Throwable) {
            null
        }
        return if (!primary.isNullOrBlank()) listOf(primary) else emptyList()
    }

    @JvmStatic
    @JvmOverloads
    fun resolveDevicePrimaryVariant(supportedAbis: List<String> = resolveSupportedAbis()): VoxApkVariant? {
        for (abi in supportedAbis) {
            val variant = VoxApkVariant.fromId(abi)
            if (variant == VoxApkVariant.ARM64_V8A ||
                variant == VoxApkVariant.ARMEABI_V7A ||
                variant == VoxApkVariant.X86
            ) {
                return variant
            }
        }
        return null
    }

    @JvmStatic
    fun resolveEffectiveTargetVariant(context: Context): VoxApkVariant {
        val preferred = VoxUpdateChannelManager.instance(context).getPreferredApkVariant()
        if (preferred != VoxPreferredVariant.AUTO_KEEP) {
            val explicit = preferred.toApkVariant()
            if (explicit != VoxApkVariant.UNKNOWN) {
                return explicit
            }
        }
        val installed = resolveInstalledVariant(context)
        if (installed != VoxApkVariant.UNKNOWN) {
            return installed
        }
        return resolveDevicePrimaryVariant() ?: VoxApkVariant.UNIVERSAL
    }
}
