package com.liskovsoft.smartyoutubetv2.common.vox.ota

/**
 * Селектор ассетов релиза для платформы Android.
 *
 * Требования:
 * - Игнорировать .wgt (Tizen) и .txt (SHA256SUMS);
 * - Сопоставлять ABI устройства: arm64-v8a, armeabi-v7a, x86;
 * - Резервный выбор (fallback): universal APK;
 * - Поиск файла контрольных сумм SHA256SUMS.txt.
 */
object VoxReleaseAssetSelector {

    private val IGNORED_EXTENSIONS = setOf(".wgt", ".txt", ".json", ".md", ".zip", ".tar.gz")

    /**
     * Выбирает APK ассет для OTA-обновления.
     *
     * Строгое правило SmartTube VOX 9.1:
     * Встроенный updater ВСЕГДА скачивает только UNIVERSAL APK.
     * Никакого автоматического выбора armeabi-v7a / arm64-v8a / x86.
     * Если universal APK отсутствует — возвращает null (ошибка OTA_UNIVERSAL_ASSET_NOT_FOUND).
     *
     * @param assets Список ассетов из релиза
     * @param primaryAbi Архитектура устройства (игнорируется в VOX 9.1 для OTA)
     * @return Выбранный universal ассет или null, если universal APK не найден
     */
    @JvmStatic
    @JvmOverloads
    fun selectAsset(assets: List<VoxReleaseAsset>, primaryAbi: String? = null): VoxReleaseAsset? {
        val target = if (!primaryAbi.isNullOrBlank()) {
            val parsed = VoxApkVariant.fromId(primaryAbi)
            if (parsed != VoxApkVariant.UNKNOWN) parsed else VoxApkVariant.UNIVERSAL
        } else {
            VoxApkVariant.UNIVERSAL
        }
        val supported = if (!primaryAbi.isNullOrBlank()) listOf(primaryAbi) else emptyList()
        return selectAsset(assets, target, supported)
    }

    @JvmStatic
    fun selectAsset(
        assets: List<VoxReleaseAsset>,
        targetVariant: VoxApkVariant,
        supportedAbis: List<String> = emptyList()
    ): VoxReleaseAsset? {
        val apkAssets = assets.filter { asset ->
            val lower = asset.name.lowercase()
            lower.endsWith(".apk") && IGNORED_EXTENSIONS.none { lower.endsWith(it) && !lower.endsWith(".apk") }
        }

        if (apkAssets.isEmpty()) return null

        fun hasVoxTag(name: String): Boolean {
            val lower = name.lowercase()
            return lower.contains("_vot_") || lower.contains("_vox_") || lower.contains("-vot") || lower.contains("-vox")
        }

        val compatibleAssets = apkAssets.filter { asset ->
            val variant = VoxApkVariant.fromAssetName(asset.name, asset.abi)
            variant != VoxApkVariant.UNKNOWN && variant.isCompatibleWith(supportedAbis)
        }

        val candidates = if (compatibleAssets.isNotEmpty()) compatibleAssets else apkAssets

        if (targetVariant != VoxApkVariant.UNKNOWN && targetVariant.isCompatibleWith(supportedAbis)) {
            val exactMatches = candidates.filter {
                VoxApkVariant.fromAssetName(it.name, it.abi) == targetVariant
            }
            if (exactMatches.isNotEmpty()) {
                return exactMatches.maxByOrNull { if (hasVoxTag(it.name)) 1 else 0 }
            }
        }

        // Safe fallback: universal APK only (never switch automatically to another split ABI)
        val universalApks = candidates.filter {
            VoxApkVariant.fromAssetName(it.name, it.abi) == VoxApkVariant.UNIVERSAL
        }
        if (universalApks.isNotEmpty()) {
            return universalApks.maxByOrNull { if (hasVoxTag(it.name)) 1 else 0 }
        }

        return null
    }

    /**
     * Находит файл контрольных сумм SHA256SUMS.txt среди ассетов.
     */
    @JvmStatic
    fun findSha256SumsAsset(assets: List<VoxReleaseAsset>): VoxReleaseAsset? {
        return assets.firstOrNull { asset ->
            val lower = asset.name.lowercase()
            lower == "sha256sums.txt" || lower.endsWith(".sha256") || lower == "sha256sums"
        }
    }
}
