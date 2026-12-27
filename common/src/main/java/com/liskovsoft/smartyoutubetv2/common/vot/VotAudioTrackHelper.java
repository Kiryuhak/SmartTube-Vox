package com.liskovsoft.smartyoutubetv2.common.vot;

import androidx.annotation.Nullable;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.ExoFormatItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.FormatItem;
import com.liskovsoft.smartyoutubetv2.common.exoplayer.selector.track.MediaTrack;

import java.util.List;
import java.util.Locale;

/**
 * Parses YouTube audio track labels (e.g. {@code en-US (dubbed-auto)}, {@code ru (original)}).
 */
public final class VotAudioTrackHelper {
    private VotAudioTrackHelper() {
    }

    public static final class TrackInfo {
        @Nullable
        public final FormatItem format;
        @Nullable
        public final String rawLabel;
        @Nullable
        public final String langCode;
        @Nullable
        public final String acont;

        public TrackInfo(@Nullable FormatItem format, @Nullable String rawLabel,
                         @Nullable String langCode, @Nullable String acont) {
            this.format = format;
            this.rawLabel = rawLabel;
            this.langCode = langCode;
            this.acont = acont;
        }
    }

    public static TrackInfo from(@Nullable FormatItem format) {
        if (format == null) {
            return new TrackInfo(null, null, null, null);
        }
        return parse(format, pickRawLabel(format));
    }

    @Nullable
    private static String pickRawLabel(@Nullable FormatItem format) {
        if (format == null) {
            return null;
        }
        String lang = format.getLanguage();
        return (lang != null && !lang.isEmpty()) ? lang : null;
    }

    private static TrackInfo parse(@Nullable FormatItem format, @Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return new TrackInfo(format, raw, null, null);
        }
        String acont = null;
        String langPart = raw;
        int open = raw.indexOf('(');
        if (open >= 0 && raw.endsWith(")")) {
            langPart = raw.substring(0, open).trim();
            acont = raw.substring(open + 1, raw.length() - 1).trim().toLowerCase(Locale.US);
        }
        String langCode = extractLangCode(langPart);
        return new TrackInfo(format, raw, langCode, acont);
    }

    public static TrackInfo resolveCurrent(@Nullable FormatItem current,
                                           @Nullable List<FormatItem> allFormats) {
        TrackInfo info = from(current);
        if (info.langCode != null || info.acont != null) {
            return info;
        }
        TrackInfo fromList = resolveFromList(allFormats);
        return fromList != null ? fromList : info;
    }

    @Nullable
    public static TrackInfo resolveFromList(@Nullable List<FormatItem> formats) {
        if (formats == null || formats.isEmpty()) {
            return null;
        }
        for (FormatItem format : formats) {
            if (format == null) {
                continue;
            }
            if (format.isSelected() || format.isDefault()) {
                TrackInfo info = from(format);
                if (info.langCode != null || info.acont != null) {
                    return info;
                }
            }
        }
        for (FormatItem format : formats) {
            if (format != null) {
                TrackInfo info = from(format);
                if (info.langCode != null || info.acont != null) {
                    return info;
                }
            }
        }
        return null;
    }

    public static boolean isYoutubeAutoDub(@Nullable TrackInfo info) {
        if (info == null) return false;
        if (info.acont != null && (info.acont.contains("dubbed-auto") || info.acont.contains("autodub") || info.acont.contains("auto-dub"))) {
            return true;
        }
        if (info.rawLabel != null) {
            String lower = info.rawLabel.toLowerCase(Locale.US);
            return lower.contains("dubbed-auto") || lower.contains("autodub") || lower.contains("auto-dub");
        }
        return false;
    }

    public static boolean isDubbed(@Nullable TrackInfo info) {
        if (info == null) return false;
        if (info.acont != null && (info.acont.contains("dubbed") || info.acont.contains("dubbed-auto") || info.acont.contains("autodub") || info.acont.contains(".d.") || info.acont.endsWith(".d"))) {
            return true;
        }
        if (info.rawLabel != null) {
            String lower = info.rawLabel.toLowerCase(Locale.US);
            return lower.contains("dubbed") || lower.contains("autodub") || lower.contains(".d.") || lower.endsWith(".d");
        }
        return false;
    }

    public static boolean isOriginalTrack(@Nullable TrackInfo info) {
        if (info == null) {
            return false;
        }
        if (info.acont == null) {
            return !isDubbed(info);
        }
        return "original".equals(info.acont) || "descriptive".equals(info.acont);
    }

    public static boolean isRussianLang(@Nullable String langCode) {
        if (langCode == null) {
            return false;
        }
        String normalized = normalizeSeparators(langCode);
        if (normalized.isEmpty()) {
            return false;
        }
        return normalized.equals("ru")
                || normalized.startsWith("ru-")
                || normalized.equals("rus")
                || normalized.equals("russian");
    }

    public static boolean isSameLanguage(@Nullable String langA, @Nullable String langB) {
        if (langA == null || langB == null) return false;
        String a = normalizeSeparators(langA);
        String b = normalizeSeparators(langB);
        if (a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b)) return true;
        String aPrefix = a.contains("-") ? a.substring(0, a.indexOf('-')) : a;
        String bPrefix = b.contains("-") ? b.substring(0, b.indexOf('-')) : b;
        return aPrefix.equals(bPrefix);
    }

    public static boolean isKnownLanguage(@Nullable String langCode) {
        if (langCode == null) {
            return false;
        }
        String normalized = normalizeSeparators(langCode);
        return !normalized.isEmpty() && !normalized.equals("und") && !normalized.equals("unknown");
    }

    public static boolean isExplicitNonRussian(@Nullable TrackInfo info) {
        if (info == null || !isKnownLanguage(info.langCode)) {
            return false;
        }
        return !isRussianLang(info.langCode);
    }

    public static boolean isEnglishLang(@Nullable String langCode) {
        return langCode != null && langCode.startsWith("en");
    }

    public static boolean isArabicLang(@Nullable String langCode) {
        if (langCode == null) {
            return false;
        }
        String normalized = normalizeSeparators(langCode);
        if (normalized.isEmpty()) {
            return false;
        }
        return normalized.equals("ar")
                || normalized.startsWith("ar-")
                || normalized.equals("ara")
                || normalized.equals("arabic");
    }

    public static boolean isUkrainianLang(@Nullable String langCode) {
        if (langCode == null) {
            return false;
        }
        String normalized = normalizeSeparators(langCode);
        if (normalized.isEmpty()) {
            return false;
        }
        return normalized.equals("uk")
                || normalized.startsWith("uk-")
                || normalized.equals("ukr")
                || normalized.equals("ukrainian");
    }

    /** Russian source audio that does not need Yandex (original ru track). */
    public static boolean isRussianOriginal(@Nullable TrackInfo info) {
        if (info == null || !isRussianLang(info.langCode)) {
            return false;
        }
        if (isYoutubeAutoDub(info)) {
            return false;
        }
        return isOriginalTrack(info) || !isDubbed(info);
    }

    /** Content already in Russian via YouTube auto-dub. */
    public static boolean isYoutubeRussianAutoDub(@Nullable TrackInfo info) {
        return info != null && isRussianLang(info.langCode) && isYoutubeAutoDub(info);
    }

    public static boolean shouldStartYandex(@Nullable TrackInfo info) {
        if (info == null) {
            return false;
        }
        if (isRussianOriginal(info)) {
            return false;
        }
        if (isYoutubeRussianAutoDub(info)) {
            return false;
        }
        return info.langCode != null && !isRussianLang(info.langCode);
    }

    public static boolean hasNonRussianOriginalCandidate(@Nullable List<FormatItem> formats) {
        if (formats == null) {
            return false;
        }
        for (FormatItem format : formats) {
            TrackInfo info = from(format);
            if (isExplicitNonRussian(info) && isOriginalTrack(info)) {
                return true;
            }
            if (isExplicitNonRussian(info) && !isDubbed(info)) {
                return true;
            }
            if (isExplicitNonRussian(info) && !hasRussianOriginalInList(formats)
                    && !hasYoutubeRussianAutoDubInList(formats)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasYoutubeRussianAutoDubInList(@Nullable List<FormatItem> formats) {
        if (formats == null) {
            return false;
        }
        for (FormatItem format : formats) {
            if (isYoutubeRussianAutoDub(from(format))) {
                return true;
            }
        }
        return false;
    }

    /**
     * YouTube served a single-language English stream (no xtags, no ru dub branch).
     * Typical yt-dlp label: {@code [en]} only — SmartTube Exo often has empty {@code Format.language}.
     */
    public static boolean isLegacyEnglishStream(@Nullable TrackInfo current,
                                                @Nullable List<FormatItem> formats) {
        if (formats == null || formats.isEmpty()) {
            return false;
        }
        if (hasRussianOriginalInList(formats) || hasYoutubeRussianAutoDubInList(formats)) {
            return false;
        }
        if (current != null && isEnglishLang(current.langCode) && !isYoutubeRussianAutoDub(current)) {
            return true;
        }
        return hasEnglishLangInList(formats);
    }

    /**
     * Last resort when Exo still exposes only bitrate rows without {@code Format.language}.
     */
    public static boolean isMetadataPoorNonRussianAudio(@Nullable List<FormatItem> formats) {
        return isMetadataPoorNonRussianAudioInternal(formats);
    }

    private static boolean hasEnglishLangInList(@Nullable List<FormatItem> formats) {
        if (formats == null) {
            return false;
        }
        for (FormatItem format : formats) {
            if (isEnglishLang(from(format).langCode)) {
                return true;
            }
        }
        return false;
    }

    /** Absence of language metadata NEVER means non-Russian audio. */
    private static boolean isMetadataPoorNonRussianAudioInternal(@Nullable List<FormatItem> formats) {
        return false;
    }

    /**
     * AUTO start policy: start Yandex ONLY when current audio or track list has explicit non-Russian language.
     * Never start if language is unknown, missing, und, or Russian.
     */
    public static boolean shouldAutoStartLikeManual(@Nullable TrackInfo current,
                                                    @Nullable List<FormatItem> formats) {
        if (current != null && isRussianLang(current.langCode)) {
            return false;
        }
        if (isRussianOriginal(current)) {
            return false;
        }
        if (isExplicitNonRussian(current)) {
            return true;
        }
        if (hasNonRussianOriginalCandidate(formats)) {
            return true;
        }
        return false;
    }

    /** After metadata retries: same gate as the manual translate button. */
    public static boolean canStartLikeManualButton(@Nullable TrackInfo current) {
        return !isRussianOriginal(current);
    }

    public static boolean hasRussianOriginalInList(@Nullable List<FormatItem> formats) {
        if (formats == null) {
            return false;
        }
        for (FormatItem format : formats) {
            if (isRussianOriginal(from(format))) {
                return true;
            }
        }
        return false;
    }

    /** True when auto-translate should not run (Russian source content). */
    public static boolean isLikelyRussianContent(@Nullable TrackInfo current,
                                                 @Nullable List<FormatItem> formats) {
        if (isRussianOriginal(current)) {
            return true;
        }
        if (formats == null || formats.isEmpty()) {
            return false;
        }
        if (hasRussianOriginalInList(formats) && !hasNonRussianOriginalCandidate(formats)) {
            return true;
        }
        return onlyRussianOriginalTracks(formats);
    }

    private static boolean onlyRussianOriginalTracks(@Nullable List<FormatItem> formats) {
        if (formats == null || formats.isEmpty()) {
            return false;
        }
        boolean sawRussianOriginal = false;
        boolean sawNonRussian = false;
        for (FormatItem format : formats) {
            TrackInfo info = from(format);
            if (isRussianOriginal(info)) {
                sawRussianOriginal = true;
            }
            if (info.langCode != null && !isRussianLang(info.langCode)) {
                sawNonRussian = true;
            }
        }
        return sawRussianOriginal && !sawNonRussian;
    }

    @Nullable
    public static String formatTracksForLog(@Nullable List<FormatItem> formats) {
        if (formats == null || formats.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < formats.size(); i++) {
            FormatItem f = formats.get(i);
            if (i > 0) {
                sb.append(", ");
            }
            TrackInfo info = from(f);
            sb.append(info.rawLabel != null ? info.rawLabel : "?");
            if (f != null && f.isSelected()) {
                sb.append("*");
            }
        }
        sb.append("]");
        return sb.toString();
    }

    @Nullable
    public static FormatItem findYoutubeRussianAutoDub(@Nullable List<FormatItem> formats) {
        if (formats == null) {
            return null;
        }
        FormatItem fallbackRuDub = null;
        for (FormatItem format : formats) {
            TrackInfo info = from(format);
            if (isYoutubeRussianAutoDub(info)) {
                return format;
            }
            if (isRussianLang(info.langCode) && isDubbed(info)) {
                fallbackRuDub = format;
            }
        }
        return fallbackRuDub;
    }

    @Nullable
    public static FormatItem findBestOriginalForYandex(@Nullable List<FormatItem> formats) {
        if (formats == null) {
            return null;
        }
        FormatItem originalNonRu = null;
        FormatItem nonDubbedNonRu = null;
        FormatItem nonAutoDubNonRu = null;
        FormatItem anyNonRu = null;
        FormatItem explicitOriginalUnknownLang = null;

        for (FormatItem format : formats) {
            if (format == null) {
                continue;
            }
            TrackInfo info = from(format);
            // Yandex translation translates INTO Russian from a foreign source;
            // findBestOriginalForYandex must NEVER return a Russian track.
            if (isRussianLang(info.langCode)) {
                continue;
            }
            // Skip YouTube auto-dubs as original source candidate
            if (isYoutubeAutoDub(info)) {
                continue;
            }
            if (!isKnownLanguage(info.langCode)) {
                if (!isDubbed(info) && hasExplicitOriginalRole(info) && explicitOriginalUnknownLang == null) {
                    explicitOriginalUnknownLang = format;
                }
                continue;
            }

            // Priority 1: Explicit original track (e.g. "en (original)")
            if (isOriginalTrack(info)) {
                if (originalNonRu == null || isEnglishLang(info.langCode)) {
                    originalNonRu = format;
                }
            }

            // Priority 2: Non-dubbed foreign track (e.g. plain "en")
            if (!isDubbed(info)) {
                if (nonDubbedNonRu == null || isEnglishLang(info.langCode)) {
                    nonDubbedNonRu = format;
                }
            }

            // Priority 3: Non-auto-dub foreign track (even if tagged "dubbed" due to YouTube locale defaults)
            if (nonAutoDubNonRu == null || isEnglishLang(info.langCode)) {
                nonAutoDubNonRu = format;
            }

            // Priority 4: Any non-Russian candidate
            if (anyNonRu == null || isEnglishLang(info.langCode)) {
                anyNonRu = format;
            }
        }

        if (originalNonRu != null) {
            return originalNonRu;
        }
        if (nonDubbedNonRu != null) {
            return nonDubbedNonRu;
        }
        if (nonAutoDubNonRu != null) {
            return nonAutoDubNonRu;
        }
        return anyNonRu != null ? anyNonRu : explicitOriginalUnknownLang;
    }

    private static boolean hasExplicitOriginalRole(@Nullable TrackInfo info) {
        return info != null && info.acont != null && info.acont.contains("original");
    }

    public static boolean isSameFormat(@Nullable FormatItem a, @Nullable FormatItem b) {
        if (a == null || b == null) {
            return false;
        }
        if (a == b) {
            return true;
        }

        if (a.getType() != b.getType()) {
            return false;
        }

        // Compare MediaTrack indices if available
        MediaTrack trackA = a.getTrack();
        MediaTrack trackB = b.getTrack();
        if (trackA != null && trackB != null
                && trackA.groupIndex != -1 && trackB.groupIndex != -1
                && trackA.trackIndex != -1 && trackB.trackIndex != -1) {
            return trackA.groupIndex == trackB.groupIndex && trackA.trackIndex == trackB.trackIndex;
        }

        // Compare language metadata via TrackInfo
        TrackInfo infoA = from(a);
        TrackInfo infoB = from(b);

        if (isRussianLang(infoA.langCode) != isRussianLang(infoB.langCode)) {
            return false;
        }

        String langA = infoA.langCode != null ? infoA.langCode : (a.getLanguage() != null ? a.getLanguage().trim().toLowerCase(Locale.US) : null);
        String langB = infoB.langCode != null ? infoB.langCode : (b.getLanguage() != null ? b.getLanguage().trim().toLowerCase(Locale.US) : null);

        if (langA != null && langB != null) {
            if (!isSameLanguage(langA, langB)) {
                return false;
            }
        }

        if (infoA.acont != null && infoB.acont != null) {
            if (!Helpers.equals(infoA.acont, infoB.acont)) {
                return false;
            }
        }

        String formatIdA = a.getFormatId();
        String formatIdB = b.getFormatId();
        if (formatIdA != null && formatIdB != null) {
            if (!Helpers.equals(formatIdA, formatIdB)) {
                return false;
            }
        } else if (a.getId() != 0 && b.getId() != 0 && a.getId() != b.getId()) {
            return false;
        }

        return true;
    }

    /**
     * Checks if current selected audio is a Russian dubbed track (YouTube dub)
     * for an originally non-Russian video.
     *
     * Strict rules:
     * - selected track language must be Russian.
     * - MUST NOT be native Russian (i.e. not an original Russian track).
     * - An explicit original non-Russian track must exist, OR the track is explicitly tagged as dubbed/dubbed-auto and non-Russian tracks exist.
     */
    public static boolean isRussianDubbedTrack(@Nullable TrackInfo current,
                                               @Nullable List<FormatItem> formats) {
        if (current == null || !isRussianLang(current.langCode)) {
            return false;
        }
        if (formats == null || formats.isEmpty()) {
            return false;
        }

        // If the track is explicitly auto-dubbed or dubbed, it's definitely a dub!
        if (isDubbed(current) || isYoutubeAutoDub(current)) {
            return true;
        }

        // Check if there is a verified non-Russian original track available
        FormatItem originalNonRu = findBestOriginalForYandex(formats);
        if (originalNonRu != null) {
            TrackInfo origInfo = from(originalNonRu);
            if (isKnownLanguage(origInfo.langCode) && !isRussianLang(origInfo.langCode)) {
                // If another track is marked original (never treat a dubbed track as a foreign original),
                // then the Russian track is a localized dub even if YouTube tagged it as default/original.
                // When the current Russian track is itself explicitly marked "original", require an explicit
                // "original" foreign track so an untagged English track does not misclassify native Russian.
                boolean foreignIsExplicitOriginal = "original".equals(origInfo.acont);
                boolean currentIsExplicitOriginal = "original".equals(current.acont);
                if (currentIsExplicitOriginal ? foreignIsExplicitOriginal : isOriginalTrack(origInfo)) {
                    return true;
                }
            }
        }

        // If the current track is explicitly marked as the original track and no foreign original was found, it's native Russian!
        if ("original".equals(current.acont) || "descriptive".equals(current.acont)) {
            return false;
        }

        return false;
    }

    private static String normalizeSeparators(String langCode) {
        return langCode.trim().toLowerCase(Locale.US).replaceAll("[\u2010-\u2015\u2212_]", "-");
    }

    @Nullable
    private static String extractLangCode(@Nullable String langPart) {
        if (langPart == null || langPart.isEmpty()) {
            return null;
        }
        String trimmed = normalizeSeparators(langPart);
        int dash = trimmed.indexOf('-');
        String code = dash > 0 ? trimmed.substring(0, dash) : trimmed;
        if (code.length() >= 2) {
            return code;
        }
        return null;
    }
}
