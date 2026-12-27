package com.liskovsoft.smartyoutubetv2.common.vox.ota

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * Парсер информации о релизах и обновлениях из GitHub API и JSON-манифестов.
 *
 * Поддерживает:
 * - Выбор LATEST ALLOWED VERSION (прямые skip-обновления без промежуточных шагов);
 * - Строгое разделение каналов (Stable видит только 9, 10, 11; Beta видит 9.1...9.x, 10...);
 * - Монотонность versionCode (candidate.versionCode > installed.versionCode);
 * - Защиту от даунгрейда;
 * - Извлечение versionCode из JSON-полей и текста changelog.
 */
object VoxOtaReleaseParser {

    /**
     * Разбирает тело ответа сервера (GitHub Releases API или custom manifest).
     * Защищён от HTML 404 страниц и некорректного JSON.
     */
    @JvmStatic
    @JvmOverloads
    fun parseRelease(
        jsonString: String?,
        channel: VoxUpdateChannel = VoxUpdateChannel.STABLE,
        currentVersion: String? = null,
        installedVersionCode: Long = 0L
    ): VoxReleaseInfo {
        if (jsonString.isNullOrBlank()) {
            throw VoxOtaException(VoxOtaErrorCode.RELEASE_PARSE_FAILED, "Empty release response")
        }

        val trimmed = jsonString.trim()
        if (trimmed.startsWith("<") || trimmed.contains("<!DOCTYPE", ignoreCase = true)) {
            throw VoxOtaException(
                VoxOtaErrorCode.RELEASE_PARSE_FAILED,
                "Received HTML page instead of JSON release data (HTTP 404/Error)"
            )
        }

        try {
            // Вариант 0: Массив релизов GitHub API
            if (trimmed.startsWith("[")) {
                val allReleases = parseAllReleases(trimmed)
                if (allReleases.isEmpty()) {
                    throw VoxOtaException(VoxOtaErrorCode.RELEASE_NOT_FOUND, "Release list is empty")
                }

                val best = selectBestRelease(allReleases, currentVersion, channel, installedVersionCode)
                if (best != null) {
                    return best
                }

                // Если не найден подходящий релиз в списке
                val channelName = channel.id
                throw VoxOtaException(
                    VoxOtaErrorCode.NO_UPDATE,
                    "No compatible update found in release list for version: $currentVersion, channel: $channelName"
                )
            }

            val root = JSONObject(trimmed)

            // Вариант 1: GitHub Releases API объект (одиночный релиз)
            if (root.has("tag_name") && root.has("assets")) {
                val release = parseGitHubRelease(root)
                val parsed = VoxVersionComparator.parseVersion(release.versionName)
                val isQa = (parsed != null && parsed.isQa) || release.tagName.contains("qa", ignoreCase = true) || release.versionName.contains("qa", ignoreCase = true)
                val isPre = release.isPrerelease || (parsed != null && parsed.isPreRelease)

                if (channel == VoxUpdateChannel.QA) {
                    if (!isQa) {
                        throw VoxOtaException(
                            VoxOtaErrorCode.CHANNEL_MISMATCH,
                            "Release is not a QA release but requested QA channel"
                        )
                    }
                } else {
                    if (isQa) {
                        throw VoxOtaException(
                            VoxOtaErrorCode.CHANNEL_MISMATCH,
                            "Release is QA release but requested production channel"
                        )
                    }
                    if (channel == VoxUpdateChannel.STABLE && isPre) {
                        throw VoxOtaException(
                            VoxOtaErrorCode.CHANNEL_MISMATCH,
                            "Release is pre-release but requested stable channel"
                        )
                    }
                }
                return release
            }

            // Вариант 1.5: Typed v12 Channel Manifest (stable.json, beta.json)
            if (root.has("schemaVersion") || (root.has("channel") && root.has("versionName") && root.has("versionCode"))) {
                return parseTypedChannelManifest(root, channel, currentVersion, installedVersionCode)
            }

            // Вариант 2: Custom SmartTube VOX manifest (smarttube_vox.json)
            if (root.has("version") && (root.has("assets") || root.has("downloadUrl"))) {
                return parseVoxManifest(root, channel, currentVersion, installedVersionCode)
            }

            // Вариант 3: Classic SmartTube manifest (версии как ключи верхнего уровня)
            return parseClassicManifest(root, channel, currentVersion, installedVersionCode)

        } catch (e: Exception) {
            if (e is VoxOtaException) throw e
            throw VoxOtaException(
                VoxOtaErrorCode.RELEASE_PARSE_FAILED,
                "Failed to parse release JSON: ${e.message}",
                VoxOtaStage.PARSE,
                null,
                false,
                e
            )
        }
    }

    @JvmStatic
    @JvmOverloads
    fun parseRelease(
        jsonString: String?,
        isBetaChannel: Boolean,
        currentVersion: String? = null,
        installedVersionCode: Long = 0L
    ): VoxReleaseInfo {
        return parseRelease(
            jsonString,
            if (isBetaChannel) VoxUpdateChannel.BETA else VoxUpdateChannel.STABLE,
            currentVersion,
            installedVersionCode
        )
    }

    /**
     * Разбирает JSON-массив релизов GitHub API в список объектов VoxReleaseInfo.
     */
    @JvmStatic
    fun parseAllReleases(jsonString: String?): List<VoxReleaseInfo> {
        if (jsonString.isNullOrBlank()) return emptyList()
        val trimmed = jsonString.trim()
        if (!trimmed.startsWith("[")) {
            return try {
                listOf(parseRelease(trimmed))
            } catch (e: Exception) {
                emptyList()
            }
        }

        val result = mutableListOf<VoxReleaseInfo>()
        val array = JSONArray(trimmed)
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            if (item.optBoolean("draft", false)) continue
            if (item.has("tag_name") && item.has("assets")) {
                try {
                    result.add(parseGitHubRelease(item))
                } catch (e: Exception) {
                    // skip malformed release entry
                }
            }
        }
        return result
    }

    /**
     * Выбирает НАИЛУЧШИЙ разрешённый релиз (LATEST ALLOWED VERSION) с поддержкой direct skip.
     * Не требует последовательной установки промежуточных версий.
     */
    @JvmStatic
    @JvmOverloads
    fun selectBestRelease(
        releases: List<VoxReleaseInfo>,
        currentVersion: String?,
        channel: VoxUpdateChannel = VoxUpdateChannel.STABLE,
        installedVersionCode: Long = 0L
    ): VoxReleaseInfo? {
        val candidates = releases.filter { release ->
            val parsed = VoxVersionComparator.parseVersion(release.versionName) ?: return@filter false

            // Изоляция каналов:
            if (channel == VoxUpdateChannel.QA) {
                // QA канал принимает только QA обновления
                if (!parsed.isQa && !release.tagName.contains("qa", ignoreCase = true) && !release.versionName.contains("qa", ignoreCase = true)) {
                    return@filter false
                }
            } else {
                // Публичный клиент (stable / beta) НИКОГДА не видит релизы стенда QA
                if (parsed.isQa || release.tagName.contains("qa", ignoreCase = true) || release.versionName.contains("qa", ignoreCase = true)) {
                    return@filter false
                }

                // Правило стабильного канала: стабильный канал принимает только проверенные релизы по правилам канала
                if (channel == VoxUpdateChannel.STABLE) {
                    if (release.isPrerelease || parsed.stage != VoxReleaseStage.STABLE) {
                        return@filter false
                    }
                    if (currentVersion == null && parsed.isPreRelease) {
                        return@filter false
                    }
                }
            }

            // Проверка, что релиз новее установленного (если текущая версия известна)
            if (currentVersion != null) {
                if (!VoxVersionComparator.isUpdateAvailable(currentVersion, release.versionName, channel, installedVersionCode, release.versionCode)) {
                    return@filter false
                }
            }

            // Инвариант монотонности versionCode: candidate.versionCode > installedVersionCode
            if (installedVersionCode > 0L && release.versionCode != null && release.versionCode <= installedVersionCode) {
                return@filter false
            }

            true
        }

        // Выбираем релиз с максимальной версией
        return candidates.maxWithOrNull(Comparator { r1, r2 ->
            // Если у обоих релизов задан versionCode, сначала сравниваем его
            if (r1.versionCode != null && r2.versionCode != null && r1.versionCode != r2.versionCode) {
                return@Comparator r1.versionCode.compareTo(r2.versionCode)
            }
            val p1 = VoxVersionComparator.parseVersion(r1.versionName)
            val p2 = VoxVersionComparator.parseVersion(r2.versionName)
            if (p1 != null && p2 != null) {
                return@Comparator p1.compareTo(p2)
            }
            r1.versionName.compareTo(r2.versionName)
        })
    }

    @JvmStatic
    @JvmOverloads
    fun selectBestRelease(
        releases: List<VoxReleaseInfo>,
        currentVersion: String?,
        isBetaChannel: Boolean,
        installedVersionCode: Long = 0L
    ): VoxReleaseInfo? {
        return selectBestRelease(
            releases,
            currentVersion,
            if (isBetaChannel) VoxUpdateChannel.BETA else VoxUpdateChannel.STABLE,
            installedVersionCode
        )
    }

    private fun parseGitHubRelease(obj: JSONObject): VoxReleaseInfo {
        val tagName = obj.getString("tag_name")
        val versionName = tagName.removePrefix("v").removePrefix("V")
        val body = obj.optString("body", "")
        val changelog = parseChangelogText(body)
        val isPrerelease = obj.optBoolean("prerelease", false)

        val versionCode = if (obj.has("versionCode")) {
            obj.optLong("versionCode", 0L).takeIf { it > 0L }
        } else {
            val match = Regex("""(?:versionCode|code)[:=\s]+(\d+)""", RegexOption.IGNORE_CASE).find(body)
            match?.groupValues?.get(1)?.toLongOrNull()
        }

        val assetsArray = obj.getJSONArray("assets")
        val assets = mutableListOf<VoxReleaseAsset>()
        var sha256SumsUrl: String? = null

        for (i in 0 until assetsArray.length()) {
            val assetObj = assetsArray.getJSONObject(i)
            val name = assetObj.getString("name")
            val downloadUrl = assetObj.getString("browser_download_url")
            val size = assetObj.optLong("size", 0L)
            assets.add(VoxReleaseAsset(name, downloadUrl, size))

            if (name.equals("SHA256SUMS.txt", ignoreCase = true) || name.endsWith(".sha256", ignoreCase = true)) {
                sha256SumsUrl = downloadUrl
            }
        }

        return VoxReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            changelog = changelog,
            assets = assets,
            sha256SumsUrl = sha256SumsUrl,
            isPrerelease = isPrerelease,
            versionCode = versionCode
        )
    }

    private fun parseVoxManifest(
        obj: JSONObject,
        channel: VoxUpdateChannel = VoxUpdateChannel.STABLE,
        currentVersion: String? = null,
        installedVersionCode: Long = 0L
    ): VoxReleaseInfo {
        val versionName = obj.getString("version")
        val tagName = "v$versionName"
        val changelog = mutableListOf<String>()

        val parsedVersion = VoxVersionComparator.parseVersion(versionName)
        val isPrerelease = if (obj.has("prerelease")) {
            obj.getBoolean("prerelease")
        } else {
            (parsedVersion != null && parsedVersion.stage != VoxReleaseStage.STABLE)
        }

        if (channel == VoxUpdateChannel.STABLE && isPrerelease) {
            throw VoxOtaException(
                VoxOtaErrorCode.CHANNEL_MISMATCH,
                "Release $versionName is pre-release but requested stable channel",
                VoxOtaStage.PARSE
            )
        }

        val versionCode = if (obj.has("versionCode")) {
            obj.optLong("versionCode", 0L).takeIf { it > 0L }
        } else null

        if (obj.has("changelog")) {
            val arr = obj.optJSONArray("changelog")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    changelog.add(arr.getString(i))
                }
            } else {
                changelog.addAll(parseChangelogText(obj.optString("changelog", "")))
            }
        }

        val assets = mutableListOf<VoxReleaseAsset>()
        var sha256SumsUrl: String? = null

        if (obj.has("assets")) {
            val arr = obj.getJSONArray("assets")
            for (i in 0 until arr.length()) {
                val a = arr.getJSONObject(i)
                val name = a.getString("name")
                val url = a.getString("downloadUrl")
                val size = a.optLong("size", 0L)
                assets.add(VoxReleaseAsset(name, url, size))
                if (name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                    sha256SumsUrl = url
                }
            }
        } else if (obj.has("downloadUrl")) {
            assets.add(VoxReleaseAsset("SmartTube_vot_universal.apk", obj.getString("downloadUrl")))
        }

        return VoxReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            changelog = changelog,
            assets = assets,
            sha256SumsUrl = sha256SumsUrl,
            isPrerelease = isPrerelease,
            versionCode = versionCode
        )
    }

    /**
     * Разбирает типизированный манифест канала v12 (stable.json, beta.json).
     * Строго валидирует канал, имя пакета, монотонность versionCode и отсутствие флага revoked.
     */
    @JvmStatic
    fun parseTypedChannelManifest(
        root: JSONObject,
        channel: VoxUpdateChannel = VoxUpdateChannel.STABLE,
        currentVersion: String? = null,
        installedVersionCode: Long = 0L
    ): VoxReleaseInfo {
        val schemaVer = root.optInt("schemaVersion", 1)
        if (schemaVer != 1) {
            throw VoxOtaException(
                VoxOtaErrorCode.RELEASE_PARSE_FAILED,
                "Unsupported manifest schemaVersion $schemaVer (expected 1)",
                VoxOtaStage.PARSE
            )
        }
        val manifestChannel = root.optString("channel", "").lowercase().trim()
        if (manifestChannel != "stable" && manifestChannel != "beta" && manifestChannel != "qa") {
            throw VoxOtaException(
                VoxOtaErrorCode.CHANNEL_MISMATCH,
                "Invalid or missing manifest channel: '$manifestChannel'",
                VoxOtaStage.PARSE
            )
        }
        val versionName = root.getString("versionName")
        val versionCode = root.getLong("versionCode")
        val pkgName = root.optString("packageName", "").trim()
        val minSdk = root.optInt("minSdk", 19)
        val releaseStatus = root.optString("releaseStatus", "published").lowercase().trim()

        // Fail-closed на статус отличный от published (revoked, draft, etc.)
        if (releaseStatus != "published") {
            throw VoxOtaException(
                VoxOtaErrorCode.RELEASE_NOT_FOUND,
                "Release $versionName status is '$releaseStatus' (not published)",
                VoxOtaStage.PARSE
            )
        }

        // Проверка соответствия пакета приложения: обязательно валидный и строго единственный идентификатор для обновлений VOX
        val isAllowedPackage = pkgName == "io.github.kiryuhak.smarttubevot.stable" ||
                (channel == VoxUpdateChannel.QA && pkgName == "io.github.kiryuhak.smarttubevot.otaqa")
        if (pkgName.isEmpty() || !isAllowedPackage) {
            throw VoxOtaException(
                VoxOtaErrorCode.PACKAGE_MISMATCH,
                "Manifest package '$pkgName' does not match allowed SmartTube packages",
                VoxOtaStage.PARSE
            )
        }

        // Изоляция каналов: Stable отклоняет не-stable; Beta отклоняет qa; QA отклоняет не-qa
        if (channel == VoxUpdateChannel.STABLE && manifestChannel != "stable") {
            throw VoxOtaException(
                VoxOtaErrorCode.CHANNEL_MISMATCH,
                "Manifest channel '$manifestChannel' is rejected on STABLE channel",
                VoxOtaStage.PARSE
            )
        }
        if (channel == VoxUpdateChannel.BETA && manifestChannel == "qa") {
            throw VoxOtaException(
                VoxOtaErrorCode.CHANNEL_MISMATCH,
                "Manifest channel '$manifestChannel' is rejected on BETA channel",
                VoxOtaStage.PARSE
            )
        }
        if (channel == VoxUpdateChannel.QA && manifestChannel != "qa") {
            throw VoxOtaException(
                VoxOtaErrorCode.CHANNEL_MISMATCH,
                "Manifest channel '$manifestChannel' is rejected on QA channel",
                VoxOtaStage.PARSE
            )
        }

        // Инвариант монотонности versionCode: candidate.versionCode > installedVersionCode
        if (installedVersionCode > 0L && versionCode <= installedVersionCode) {
            throw VoxOtaException(
                VoxOtaErrorCode.VERSION_NOT_NEWER,
                "Candidate versionCode $versionCode is not newer than installed $installedVersionCode",
                VoxOtaStage.COMPARE
            )
        }

        val changelog = mutableListOf<String>()
        val chArr = root.optJSONArray("changelog")
        if (chArr != null) {
            for (i in 0 until chArr.length()) {
                changelog.add(chArr.getString(i))
            }
        } else {
            changelog.addAll(parseChangelogText(root.optString("changelog", "")))
        }

        val assets = mutableListOf<VoxReleaseAsset>()
        var sha256SumsUrl: String? = null
        val assetsArr = root.optJSONArray("assets")
        if (assetsArr != null) {
            for (i in 0 until assetsArr.length()) {
                val a = assetsArr.getJSONObject(i)
                val name = a.getString("name")
                val downloadUrl = a.getString("downloadUrl")
                val size = a.optLong("sizeBytes", a.optLong("size", 0L))
                val sha = a.optString("sha256", "").takeIf { it.isNotBlank() }
                val certSha = a.optString("certificateSha256", "").takeIf { it.isNotBlank() }
                val abi = a.optString("abi", "universal")

                assets.add(
                    VoxReleaseAsset(
                        name = name,
                        downloadUrl = downloadUrl,
                        sizeBytes = size,
                        sha256 = sha,
                        certificateSha256 = certSha,
                        abi = abi
                    )
                )
                if (name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                    sha256SumsUrl = downloadUrl
                }
            }
        } else if (root.has("downloadUrl")) {
            val downloadUrl = root.getString("downloadUrl")
            assets.add(
                VoxReleaseAsset(
                    name = "SmartTube_vot_${versionName}_universal.apk",
                    downloadUrl = downloadUrl,
                    sizeBytes = root.optLong("sizeBytes", 0L),
                    sha256 = root.optString("sha256", "").takeIf { it.isNotBlank() },
                    certificateSha256 = root.optString("certificateSha256", "").takeIf { it.isNotBlank() },
                    abi = "universal"
                )
            )
        }

        val isPre = manifestChannel != "stable" || (VoxVersionComparator.parseVersion(versionName)?.isPreRelease ?: false)

        return VoxReleaseInfo(
            tagName = "v$versionName",
            versionName = versionName,
            changelog = changelog,
            assets = assets,
            sha256SumsUrl = sha256SumsUrl,
            isPrerelease = isPre,
            versionCode = versionCode,
            channel = manifestChannel,
            packageName = pkgName,
            minSdk = minSdk,
            releaseStatus = releaseStatus,
            schemaVersion = schemaVer
        )
    }

    /**
     * Разбирает несколько манифестов (например, beta.json и stable.json для канала Beta)
     * и выбирает наилучший совместимый релиз с максимальным versionCode > installedVersionCode.
     */
    @JvmStatic
    fun parseMultipleManifests(
        manifestContents: List<String>,
        channel: VoxUpdateChannel = VoxUpdateChannel.STABLE,
        currentVersion: String? = null,
        installedVersionCode: Long = 0L
    ): VoxReleaseInfo {
        val candidates = mutableListOf<VoxReleaseInfo>()
        for (content in manifestContents) {
            try {
                val rel = parseRelease(content, channel, currentVersion, installedVersionCode)
                candidates.add(rel)
            } catch (e: VoxOtaException) {
                // Игнорируем несовпадение канала или отсутствие обновления в отдельном манифесте
                if (e.code != VoxOtaErrorCode.NO_UPDATE &&
                    e.code != VoxOtaErrorCode.VERSION_NOT_NEWER &&
                    e.code != VoxOtaErrorCode.CHANNEL_MISMATCH &&
                    e.code != VoxOtaErrorCode.RELEASE_NOT_FOUND) {
                    throw e
                }
            }
        }
        if (candidates.isEmpty()) {
            throw VoxOtaException(
                VoxOtaErrorCode.NO_UPDATE,
                "No update available across ${manifestContents.size} checked manifests",
                VoxOtaStage.COMPARE
            )
        }
        val best = selectBestRelease(candidates, currentVersion, channel, installedVersionCode)
        return best ?: throw VoxOtaException(
            VoxOtaErrorCode.NO_UPDATE,
            "No compatible candidate found among manifests",
            VoxOtaStage.COMPARE
        )
    }

    private fun parseClassicManifest(
        root: JSONObject,
        channel: VoxUpdateChannel = VoxUpdateChannel.STABLE,
        currentVersion: String? = null,
        installedVersionCode: Long = 0L
    ): VoxReleaseInfo {
        val keys = root.keys()
        val releases = mutableListOf<VoxReleaseInfo>()

        while (keys.hasNext()) {
            val key = keys.next()
            if (key.equals("package", ignoreCase = true)) continue
            val versionObj = root.optJSONObject(key) ?: continue

            val changelog = mutableListOf<String>()
            val chArr = versionObj.optJSONArray("changelog_ru") ?: versionObj.optJSONArray("changelog")
            if (chArr != null) {
                for (i in 0 until chArr.length()) {
                    changelog.add(chArr.getString(i))
                }
            }

            val downloadUrl = versionObj.optString("downloadUrl", "")
                .ifEmpty { root.optJSONObject("package")?.optString("downloadUrl", "") ?: "" }

            val assets = if (downloadUrl.isNotEmpty()) {
                listOf(VoxReleaseAsset("SmartTube_vot_$key.apk", downloadUrl))
            } else emptyList()

            val versionCode = versionObj.optLong("versionCode", 0L).takeIf { it > 0L }
            val parsed = VoxVersionComparator.parseVersion(key)
            val isPrerelease = if (versionObj.has("prerelease")) {
                versionObj.getBoolean("prerelease")
            } else {
                (parsed != null && parsed.stage != VoxReleaseStage.STABLE)
            }

            releases.add(
                VoxReleaseInfo(
                    tagName = "v$key",
                    versionName = key,
                    changelog = changelog,
                    assets = assets,
                    isPrerelease = isPrerelease,
                    versionCode = versionCode
                )
            )
        }

        if (releases.isEmpty()) {
            throw VoxOtaException(VoxOtaErrorCode.RELEASE_PARSE_FAILED, "No valid release version found in manifest")
        }

        val best = selectBestRelease(releases, currentVersion, channel, installedVersionCode)
        if (best != null) {
            return best
        }

        val isBetaChannel = channel == VoxUpdateChannel.BETA
        // Если best не найден, отбираем релизы, разрешенные для канала:
        // Для STABLE: ТОЛЬКО релизы с !it.isPrerelease и parsed.stage == STABLE.
        val eligibleReleases = releases.filter { release ->
            val p = VoxVersionComparator.parseVersion(release.versionName)
            if (channel == VoxUpdateChannel.QA) {
                p?.isQa == true || release.tagName.contains("qa", ignoreCase = true)
            } else if (channel == VoxUpdateChannel.STABLE) {
                !release.isPrerelease && (p == null || p.stage == VoxReleaseStage.STABLE)
            } else {
                p?.isQa != true && !release.tagName.contains("qa", ignoreCase = true)
            }
        }

        val fallback = eligibleReleases.maxWithOrNull(Comparator { r1, r2 ->
            val p1 = VoxVersionComparator.parseVersion(r1.versionName)
            val p2 = VoxVersionComparator.parseVersion(r2.versionName)
            if (p1 != null && p2 != null) p1.compareTo(p2) else r1.versionName.compareTo(r2.versionName)
        })

        if (fallback != null) {
            return fallback
        }

        if (isBetaChannel && releases.isNotEmpty()) {
            return releases.first()
        }

        // Если для стабильного канала нет ни одного стабильного релиза: СТРОГО FAIL-CLOSED!
        // НИ ПРИ КАКИХ ОБСТОЯТЕЛЬСТВАХ НЕ ВОЗВРАЩАТЬ BETA!
        throw VoxOtaException(
            VoxOtaErrorCode.CHANNEL_MISMATCH,
            "No release available for channel ${channel.id} in legacy manifest",
            VoxOtaStage.PARSE
        )
    }

    private fun parseChangelogText(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return text.lines()
            .map { it.trim().removePrefix("-").removePrefix("*").trim() }
            .filter { it.isNotBlank() }
    }

    private val TRUSTED_GITHUB_HOSTS = setOf(
        "github.com",
        "api.github.com",
        "releases.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "raw.githubusercontent.com"
    )

    @JvmStatic
    fun isTrustedDownloadUrl(urlStr: String): Boolean {
        return try {
            val trimmed = urlStr.trim()
            if (trimmed.isEmpty()) return false
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT) ?: return false
            val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return false

            // Reject trailing-dot or malformed hostnames and any embedded credentials (including empty userinfo '@')
            if (host.endsWith(".") || uri.rawUserInfo != null || uri.userInfo != null || uri.rawAuthority.orEmpty().contains('@')) {
                return false
            }

            if (host == "localhost" || host == "127.0.0.1") {
                return scheme == "http" || scheme == "https"
            }

            // External hosts must be HTTPS on standard port (default -1 or 443)
            val isStandardPort = uri.port == -1 || uri.port == 443
            if (!isStandardPort) {
                return false
            }

            (scheme == "https") && TRUSTED_GITHUB_HOSTS.contains(host)
        } catch (e: Exception) {
            false
        }
    }
}
