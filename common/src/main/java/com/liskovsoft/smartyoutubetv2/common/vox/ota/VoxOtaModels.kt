package com.liskovsoft.smartyoutubetv2.common.vox.ota

/**
 * Каналы обновлений SmartTube VOX.
 */
enum class VoxUpdateChannel(val id: String, val titleRu: String, val descriptionRu: String) {
    STABLE("stable", "Стабильный", "Только проверенные стабильные релизы"),
    BETA("beta", "Бета (Beta)", "Ранний доступ к новым функциям и исправлениям (возможна нестабильная работа)"),
    QA("qa", "Тестовый стенд (QA)", "Внутренний изолированный канал OTA LAB");

    companion object {
        @JvmField
        val TEST = BETA

        @JvmStatic
        fun fromId(id: String?): VoxUpdateChannel {
            return when {
                id.equals("qa", ignoreCase = true) || id.equals("otaqa", ignoreCase = true) -> QA
                id.equals("beta", ignoreCase = true) || id.equals("test", ignoreCase = true) -> BETA
                else -> STABLE
            }
        }
    }
}

/**
 * Канонические каналы сборки SmartTube VOX (Canonical Build Channels).
 */
enum class VoxBuildChannel(val id: String, val titleRu: String, val isPreRelease: Boolean) {
    DEV("dev", "Разработка (Dev)", true),
    ALPHA("alpha", "Альфа (Alpha)", true),
    BETA("beta", "Бета (Beta)", true),
    RC("rc", "Кандидат в релиз (RC)", true),
    STABLE("stable", "Стабильный (Stable)", false),
    QA("qa", "Тестовый стенд (QA)", true);

    companion object {
        @JvmStatic
        fun fromVersion(versionName: String?): VoxBuildChannel {
            if (versionName == null) return STABLE
            val lower = versionName.lowercase()
            val parsed = VoxVersionComparator.parseVersion(versionName)
            if (parsed != null && ((parsed.voxMajor >= 9 && parsed.voxMinor > 0) || parsed.stage != VoxReleaseStage.STABLE)) {
                return when (parsed.stage) {
                    VoxReleaseStage.DEV -> DEV
                    VoxReleaseStage.ALPHA -> ALPHA
                    VoxReleaseStage.BETA -> BETA
                    VoxReleaseStage.QA -> QA
                    VoxReleaseStage.RC -> RC
                    VoxReleaseStage.STABLE -> BETA // Minor versions (9.1, 9.2, 10.1...) are canonical Betas
                }
            }
            return when {
                lower.contains("otaqa") || lower.contains("-qa") -> QA
                lower.contains("-dev") -> DEV
                lower.contains("-alpha") -> ALPHA
                lower.contains("-beta") || lower.contains("beta") -> BETA
                lower.contains("-rc") -> RC
                else -> STABLE
            }
        }
    }
}

/**
 * Стадии процесса проверки и установки обновления OTA.
 */
enum class VoxOtaStage(val id: String) {
    START("START"),
    DNS("DNS"),
    CONNECT("CONNECT"),
    TLS("TLS"),
    HTTP("HTTP"),
    PARSE("PARSE"),
    COMPARE("COMPARE"),
    RESULT("RESULT");
}

/**
 * Типизированные коды ошибок и результатов системы обновления OTA.
 */
enum class VoxOtaErrorCode(val userMessageRu: String) {
    NO_UPDATE("У вас установлена последняя версия"),
    UPDATE_AVAILABLE("Доступно обновление"),
    NETWORK_ERROR("Ошибка сети при проверке обновления"),
    DNS_ERROR("Ошибка DNS при подключении к серверу обновлений"),
    TIMEOUT("Превышено время ожидания ответа сервера обновлений"),
    TLS_ERROR("Ошибка защищенного соединения (TLS/SSL)"),
    HTTP_ERROR("Ошибка HTTP-сервера обновлений"),
    FORBIDDEN("Доступ к серверу обновлений ограничен (403 Forbidden)"),
    RATE_LIMIT("Сервер временно ограничил частоту проверок. Попробуйте позже."),
    RATE_LIMITED("Сервер временно ограничил частоту проверок. Попробуйте позже."),
    RELEASE_NOT_FOUND("Данные обновления не найдены на сервере"),
    MANIFEST_MISSING("Манифест обновлений отсутствует на сервере"),
    INVALID_RELEASE("Некорректный формат данных обновления"),
    INVALID_METADATA("Некорректный формат данных обновления"),
    VERSION_NOT_NEWER("У вас установлена последняя версия"),
    CHANNEL_MISMATCH("Обновление не соответствует выбранному каналу"),
    PARSE_ERROR("Ошибка обработки данных обновления"),
    NO_COMPATIBLE_ASSET("Не найден подходящий файл обновления для вашего устройства"),
    UNIVERSAL_ASSET_NOT_FOUND("Не найден универсальный пакет обновления."),
    ASSET_DOWNLOAD_FAILED("Не удалось скачать обновление"),
    DOWNLOAD_ERROR("Не удалось скачать обновление"),
    HASH_MISMATCH("Ошибка проверки целостности обновления (не совпадает SHA-256)"),
    SIGNATURE_MISMATCH("Цифровая подпись обновления не совпадает с установленным приложением"),
    SIGNATURE_UNKNOWN("Не удалось проверить цифровую подпись обновления"),
    PACKAGE_MISMATCH("Пакет обновления не соответствует установленному приложению"),
    ARCH_MISMATCH("Пакет обновления несовместим с архитектурой процессора устройства"),
    DOWNLOAD_INCOMPLETE("Файл обновления загружен не полностью"),
    INVALID_CONTENT("Сервер вернул некорректный ответ вместо файла обновления"),
    APK_INVALID("Пакет обновления повреждён или не является APK"),
    VERIFY_ERROR("Не удалось проверить файл обновления"),
    LINKAGE_ERROR("Ошибка совместимости среды выполнения при обновлении"),
    INSTALL_PERMISSION("Для установки обновления требуется разрешение в настройках системы"),
    INSTALL_CANCELLED("Установка обновления была отменена"),
    INSTALL_FAILED("Не удалось запустить установку обновления"),
    INSTALL_ERROR("Не удалось запустить установку обновления"),
    STORAGE_LOW("Недостаточно свободного места на устройстве для обновления"),
    INSTALL_INTENT_FAILED("Не удалось открыть программу установки обновления"),
    PERMISSION_REQUIRED("Для установки обновления требуется разрешение"),
    UPDATE_CHECK_FAILED("Не удалось проверить наличие обновлений"),
    RELEASE_PARSE_FAILED("Не удалось обработать данные обновления"),
    VERSION_PARSE_FAILED("Не удалось определить версию приложения"),
    UNKNOWN("Не удалось обновить приложение");

    companion object {
        val OTA_NO_UPDATE get() = NO_UPDATE
        val OTA_RATE_LIMIT get() = RATE_LIMIT
        val OTA_RATE_LIMITED get() = RATE_LIMITED
        val OTA_NETWORK_ERROR get() = NETWORK_ERROR
        val OTA_DNS_ERROR get() = DNS_ERROR
        val OTA_TLS_ERROR get() = TLS_ERROR
        val OTA_TIMEOUT get() = TIMEOUT
        val OTA_INVALID_METADATA get() = INVALID_METADATA
        val OTA_DOWNLOAD_ERROR get() = DOWNLOAD_ERROR
        val OTA_VERIFY_ERROR get() = VERIFY_ERROR
        val OTA_INSTALL_ERROR get() = INSTALL_ERROR
        val OTA_HTTP_ERROR get() = HTTP_ERROR
        val OTA_FORBIDDEN get() = FORBIDDEN
        val OTA_MANIFEST_MISSING get() = MANIFEST_MISSING
        val OTA_DOWNLOAD_INCOMPLETE get() = DOWNLOAD_INCOMPLETE
        val OTA_INVALID_CONTENT get() = INVALID_CONTENT
        val OTA_APK_INVALID get() = APK_INVALID
        val OTA_SIGNATURE_MISMATCH get() = SIGNATURE_MISMATCH
        val OTA_SIGNATURE_UNKNOWN get() = SIGNATURE_UNKNOWN
        val OTA_PACKAGE_MISMATCH get() = PACKAGE_MISMATCH
        val OTA_ARCH_MISMATCH get() = ARCH_MISMATCH
        val OTA_INSTALL_PERMISSION get() = INSTALL_PERMISSION
        val OTA_INSTALL_CANCELLED get() = INSTALL_CANCELLED
        val OTA_INSTALL_FAILED get() = INSTALL_FAILED
        val OTA_UNIVERSAL_ASSET_NOT_FOUND get() = UNIVERSAL_ASSET_NOT_FOUND
        val OTA_UNKNOWN get() = UNKNOWN
    }
}

/**
 * Структурированный результат проверки обновлений OTA.
 */
data class VoxOtaResult(
    val code: VoxOtaErrorCode,
    val stage: VoxOtaStage = VoxOtaStage.RESULT,
    val httpStatus: Int? = null,
    val isRetryable: Boolean = false,
    val userMessage: String = code.userMessageRu,
    val diagnosticReason: String = "",
    val releaseInfo: VoxReleaseInfo? = null,
    val selectedAsset: VoxReleaseAsset? = null
) {
    val isSuccessful: Boolean
        get() = code == VoxOtaErrorCode.UPDATE_AVAILABLE || code == VoxOtaErrorCode.NO_UPDATE || code == VoxOtaErrorCode.VERSION_NOT_NEWER

    val isUpdateAvailable: Boolean
        get() = code == VoxOtaErrorCode.UPDATE_AVAILABLE
}

/**
 * Исключение обновления OTA с типизированным кодом и понятным описанием для пользователя.
 */
class VoxOtaException(
    val code: VoxOtaErrorCode,
    override val message: String,
    val stage: VoxOtaStage = VoxOtaStage.HTTP,
    val httpStatus: Int? = null,
    val isRetryable: Boolean = false,
    cause: Throwable? = null
) : Exception(message, cause) {

    constructor(code: VoxOtaErrorCode, message: String, cause: Throwable?) :
            this(code, message, VoxOtaStage.HTTP, null, false, cause)

    val userMessageRu: String
        get() = code.userMessageRu
}

/**
 * Описание ассета релиза GitHub и манифестов каналов v12.
 */
data class VoxReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
    val sha256: String? = null,
    val certificateSha256: String? = null,
    val abi: String = "universal"
)

/**
 * Описание найденного релиза SmartTube VOX.
 */
data class VoxReleaseInfo(
    val tagName: String,
    val versionName: String,
    val changelog: List<String>,
    val assets: List<VoxReleaseAsset>,
    val sha256SumsUrl: String? = null,
    val isPrerelease: Boolean = false,
    val versionCode: Long? = null,
    val channel: String? = null,
    val packageName: String? = null,
    val minSdk: Int? = null,
    val releaseStatus: String? = null,
    val schemaVersion: Int? = null
)

/**
 * Канонический ABI-вариант APK-сборки SmartTube VOX.
 */
enum class VoxApkVariant(val id: String, val displayName: String) {
    UNIVERSAL("universal", "Universal"),
    ARM64_V8A("arm64-v8a", "arm64-v8a"),
    ARMEABI_V7A("armeabi-v7a", "armeabi-v7a"),
    X86("x86", "x86"),
    UNKNOWN("unknown", "Unknown");

    fun isCompatibleWith(supportedAbis: List<String>): Boolean {
        if (this == UNIVERSAL) return true
        if (this == UNKNOWN) return false
        if (supportedAbis.isEmpty()) return true
        return supportedAbis.any { it.equals(id, ignoreCase = true) }
    }

    companion object {
        @JvmStatic
        fun fromId(id: String?): VoxApkVariant {
            val normalized = id?.trim()?.lowercase() ?: return UNKNOWN
            return when {
                normalized == "universal" -> UNIVERSAL
                normalized == "arm64-v8a" || normalized == "arm64" -> ARM64_V8A
                normalized == "armeabi-v7a" || normalized == "armeabi" -> ARMEABI_V7A
                normalized == "x86" -> X86
                else -> UNKNOWN
            }
        }

        @JvmStatic
        fun fromAssetName(name: String?, declaredAbi: String? = null): VoxApkVariant {
            val lower = name?.lowercase() ?: ""
            // Exclude x86_64 explicitly so it never matches x86
            if (lower.contains("x86_64") || lower.contains("x86-64")) {
                return UNKNOWN
            }
            return when {
                lower.contains("universal") -> UNIVERSAL
                lower.contains("arm64-v8a") || lower.contains("-arm64") || lower.contains("_arm64") -> ARM64_V8A
                lower.contains("armeabi-v7a") || lower.contains("-armeabi") || lower.contains("_armeabi") || lower.contains("armv7") -> ARMEABI_V7A
                Regex("(^|[-_])x86([-_.]|$)").containsMatchIn(lower) -> X86
                !declaredAbi.isNullOrBlank() && !declaredAbi.equals("universal", ignoreCase = true) -> fromId(declaredAbi)
                else -> UNKNOWN
            }
        }
    }
}

/**
 * Пользовательское предпочтение ABI для OTA-обновлений.
 */
enum class VoxPreferredVariant(val id: String) {
    AUTO_KEEP("auto_keep"),
    UNIVERSAL("universal"),
    ARM64_V8A("arm64-v8a"),
    ARMEABI_V7A("armeabi-v7a"),
    X86("x86");

    fun toApkVariant(): VoxApkVariant {
        return when (this) {
            AUTO_KEEP -> VoxApkVariant.UNKNOWN
            UNIVERSAL -> VoxApkVariant.UNIVERSAL
            ARM64_V8A -> VoxApkVariant.ARM64_V8A
            ARMEABI_V7A -> VoxApkVariant.ARMEABI_V7A
            X86 -> VoxApkVariant.X86
        }
    }

    companion object {
        @JvmStatic
        fun fromId(id: String?): VoxPreferredVariant {
            val normalized = id?.trim()?.lowercase() ?: return AUTO_KEEP
            return values().firstOrNull { it.id == normalized } ?: AUTO_KEEP
        }
    }
}
