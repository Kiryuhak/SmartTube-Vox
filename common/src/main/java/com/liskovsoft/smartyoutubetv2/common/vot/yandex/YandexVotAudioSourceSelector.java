/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Isolated selection policy for picking the optimal original audio source for Yandex upload.
 */
public final class YandexVotAudioSourceSelector {

    public static final class Candidate {
        private final String videoId;
        private final String streamUrl;
        private final String mimeType;
        private final String codec;
        private final int bitrate;
        private final long contentLength;
        private final int itag;
        private final boolean rangeSupported;
        private final boolean isSabr;
        private final String audioTrackType; // e.g. "original", "dubbed", "auto-dubbed"
        private final String language;

        public Candidate(
                @Nullable String videoId,
                @Nullable String streamUrl,
                @Nullable String mimeType,
                @Nullable String codec,
                int bitrate,
                long contentLength,
                int itag,
                boolean rangeSupported,
                boolean isSabr,
                @Nullable String audioTrackType,
                @Nullable String language
        ) {
            this.videoId = videoId;
            this.streamUrl = streamUrl;
            this.mimeType = mimeType;
            this.codec = codec;
            this.bitrate = bitrate;
            this.contentLength = contentLength;
            this.itag = itag;
            this.rangeSupported = rangeSupported;
            this.isSabr = isSabr;
            this.audioTrackType = audioTrackType;
            this.language = language;
        }

        @Nullable public String getVideoId() { return videoId; }
        @Nullable public String getStreamUrl() { return streamUrl; }
        @Nullable public String getMimeType() { return mimeType; }
        @Nullable public String getCodec() { return codec; }
        public int getBitrate() { return bitrate; }
        public long getContentLength() { return contentLength; }
        public int getItag() { return itag; }
        public boolean isRangeSupported() { return rangeSupported; }
        public boolean isSabr() { return isSabr; }
        @Nullable public String getAudioTrackType() { return audioTrackType; }
        @Nullable public String getLanguage() { return language; }
    }

    private YandexVotAudioSourceSelector() {
    }

    @Nullable
    public static YandexVotAudioSource fromMediaItemFormatInfo(@Nullable MediaItemFormatInfo formatInfo) {
        return selectFromMediaItemFormatInfo(formatInfo).getSource();
    }

    @NonNull
    public static YandexVotAudioSourceSelectionResult selectFromMediaItemFormatInfo(@Nullable MediaItemFormatInfo formatInfo) {
        if (formatInfo == null || formatInfo.getAdaptiveFormats() == null) {
            return YandexVotAudioSourceSelectionResult.rejected(
                    YandexVotAudioSourceSelectionReason.NO_FORMAT_INFO,
                    0,
                    0
            );
        }
        return selectFromMediaFormats(formatInfo.getVideoId(), formatInfo.getAdaptiveFormats());
    }

    @Nullable
    public static YandexVotAudioSource fromMediaFormats(@Nullable String videoId, @Nullable List<MediaFormat> formats) {
        return selectFromMediaFormats(videoId, formats).getSource();
    }

    @NonNull
    public static YandexVotAudioSourceSelectionResult selectFromMediaFormats(@Nullable String videoId, @Nullable List<MediaFormat> formats) {
        if (formats == null || formats.isEmpty()) {
            return YandexVotAudioSourceSelectionResult.rejected(
                    YandexVotAudioSourceSelectionReason.NO_AUDIO_CANDIDATE,
                    0,
                    0
            );
        }
        int totalFormats = formats.size();
        int audioCount = 0;
        boolean hasSabr = false;
        boolean hasOtf = false;
        boolean hasMissingUrl = false;
        boolean hasUnsupportedCodec = false;

        List<Candidate> candidates = new ArrayList<>();
        for (MediaFormat f : formats) {
            if (f == null) {
                continue;
            }
            String rawMime = f.getMimeType();
            boolean isAudioMime = rawMime != null && rawMime.toLowerCase(Locale.US).startsWith("audio/");
            if (isAudioMime) {
                audioCount++;
                String url = f.getUrl();
                if (url == null || url.trim().isEmpty()) {
                    if (f.getFormatType() == MediaFormat.FORMAT_TYPE_SABR) {
                        hasSabr = true;
                    } else if (f.isOtf()) {
                        hasOtf = true;
                    } else {
                        hasMissingUrl = true;
                    }
                    continue;
                }
            }
            Candidate c = toCandidate(videoId, f);
            if (c != null) {
                candidates.add(c);
            }
        }
        return selectBestAudioSourceWithReason(
                candidates,
                totalFormats,
                audioCount,
                hasSabr,
                hasOtf,
                hasMissingUrl,
                hasUnsupportedCodec
        );
    }

    @Nullable
    public static Candidate toCandidate(@Nullable String videoId, @Nullable MediaFormat f) {
        if (f == null) return null;
        String url = f.getUrl();
        if (url == null || url.trim().isEmpty()) return null;

        String rawMime = f.getMimeType();
        if (rawMime == null || !rawMime.toLowerCase(Locale.US).startsWith("audio/")) {
            return null;
        }

        boolean isSabr = (f.getFormatType() == MediaFormat.FORMAT_TYPE_SABR);
        boolean isOtf = f.isOtf();
        boolean rangeSupported = (!isSabr && !isOtf);

        int bitrate = parseBitrate(f.getBitrate());
        long clen = parseContentLength(f.getClen());
        int itag = parseItag(f.getITag());

        String mimeType = extractBaseMime(rawMime);
        String codec = extractCodec(rawMime);

        return new Candidate(
                videoId,
                url.trim(),
                mimeType,
                codec,
                bitrate,
                clen,
                itag,
                rangeSupported,
                isSabr,
                f.getAudioTrackId(),
                f.getLanguage()
        );
    }

    @Nullable
    public static YandexVotAudioSource selectBestAudioSource(@Nullable List<Candidate> candidates) {
        return selectBestAudioSourceWithReason(candidates).getSource();
    }

    @NonNull
    public static YandexVotAudioSourceSelectionResult selectBestAudioSourceWithReason(@Nullable List<Candidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return YandexVotAudioSourceSelectionResult.rejected(
                    YandexVotAudioSourceSelectionReason.NO_AUDIO_CANDIDATE,
                    0,
                    0
            );
        }
        int audioCount = 0;
        for (Candidate c : candidates) {
            if (c != null && c.getMimeType() != null && c.getMimeType().toLowerCase(Locale.US).startsWith("audio/")) {
                audioCount++;
            }
        }
        return selectBestAudioSourceWithReason(
                candidates,
                candidates.size(),
                audioCount,
                false,
                false,
                false,
                false
        );
    }

    @NonNull
    private static YandexVotAudioSourceSelectionResult selectBestAudioSourceWithReason(
            @Nullable List<Candidate> candidates,
            int totalFormatsCount,
            int audioCandidateCount,
            boolean preHasSabr,
            boolean preHasOtf,
            boolean preHasMissingUrl,
            boolean preHasUnsupportedCodec
    ) {
        boolean hasSabr = preHasSabr;
        boolean hasOtf = preHasOtf;
        boolean hasMissingUrl = preHasMissingUrl;
        boolean hasUnsupportedCodec = preHasUnsupportedCodec;

        if (candidates == null || candidates.isEmpty()) {
            YandexVotAudioSourceSelectionReason reason = resolveRejectionReason(
                    audioCandidateCount, hasSabr, hasOtf, hasMissingUrl, hasUnsupportedCodec
            );
            return YandexVotAudioSourceSelectionResult.rejected(reason, totalFormatsCount, audioCandidateCount);
        }

        List<Candidate> valid = new ArrayList<>();
        boolean hasNonRussian = false;
        boolean hasNonDubbed = false;

        for (Candidate c : candidates) {
            if (!isValidAudioCandidate(c)) {
                if (c != null && c.getMimeType() != null && c.getMimeType().toLowerCase(Locale.US).startsWith("audio/")) {
                    if (c.isSabr()) {
                        hasSabr = true;
                    } else if (!c.isRangeSupported()) {
                        hasOtf = true;
                    } else if (c.getStreamUrl() == null || c.getStreamUrl().isEmpty()) {
                        hasMissingUrl = true;
                    } else if (isSurroundOrUnsupportedAudio(c.getMimeType(), c.getCodec())) {
                        hasUnsupportedCodec = true;
                    }
                }
                continue;
            }

            if (!isRussian(c)) {
                hasNonRussian = true;
            }
            if (!isDubbed(c)) {
                hasNonDubbed = true;
            }
            valid.add(c);
        }

        if (valid.isEmpty()) {
            YandexVotAudioSourceSelectionReason reason = resolveRejectionReason(
                    audioCandidateCount, hasSabr, hasOtf, hasMissingUrl, hasUnsupportedCodec
            );
            return YandexVotAudioSourceSelectionResult.rejected(reason, totalFormatsCount, audioCandidateCount);
        }

        List<Candidate> filtered = new ArrayList<>();
        for (Candidate c : valid) {
            if (hasNonRussian && isRussian(c)) {
                continue;
            }
            if (hasNonDubbed && isDubbed(c)) {
                continue;
            }
            filtered.add(c);
        }

        if (filtered.isEmpty()) {
            filtered.addAll(valid);
        }

        Collections.sort(filtered, new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                boolean compatA = isCompatibleMime(a.getMimeType());
                boolean compatB = isCompatibleMime(b.getMimeType());
                if (compatA != compatB) {
                    return compatA ? -1 : 1;
                }

                int tierA = getSpeechBitrateTier(a.getBitrate());
                int tierB = getSpeechBitrateTier(b.getBitrate());
                if (tierA != tierB) {
                    return Integer.compare(tierA, tierB); // Speech-friendly optimal range (96k-160k) first
                }

                // Prefer Opus / WebM over AAC / MP4 at equal tier
                boolean opusA = isOpus(a);
                boolean opusB = isOpus(b);
                if (opusA != opusB) {
                    return opusA ? -1 : 1;
                }

                if (tierA == 3 || tierA == 4) {
                    return Integer.compare(b.getBitrate(), a.getBitrate()); // higher bitrate better for low quality
                } else {
                    return Integer.compare(a.getBitrate(), b.getBitrate()); // lowest within tier to save TV upload bandwidth
                }
            }
        });

        Candidate best = filtered.get(0);
        YandexVotAudioSource source = new YandexVotAudioSource(
                best.getVideoId(),
                best.getStreamUrl(),
                best.getMimeType(),
                best.getCodec(),
                best.getBitrate(),
                best.getContentLength(),
                best.getItag(),
                best.isRangeSupported(),
                null
        );
        return YandexVotAudioSourceSelectionResult.selected(source, totalFormatsCount, audioCandidateCount);
    }

    @NonNull
    private static YandexVotAudioSourceSelectionReason resolveRejectionReason(
            int audioCandidateCount,
            boolean hasSabr,
            boolean hasOtf,
            boolean hasMissingUrl,
            boolean hasUnsupportedCodec
    ) {
        if (audioCandidateCount <= 0) {
            return YandexVotAudioSourceSelectionReason.NO_AUDIO_CANDIDATE;
        }
        if (hasSabr) {
            return YandexVotAudioSourceSelectionReason.SABR_UNSUPPORTED;
        }
        if (hasOtf) {
            return YandexVotAudioSourceSelectionReason.OTF_UNSUPPORTED;
        }
        if (hasMissingUrl) {
            return YandexVotAudioSourceSelectionReason.MISSING_URL;
        }
        if (hasUnsupportedCodec) {
            return YandexVotAudioSourceSelectionReason.UNSUPPORTED_CODEC;
        }
        return YandexVotAudioSourceSelectionReason.NO_AUDIO_CANDIDATE;
    }

    public static int getSpeechBitrateTier(int bitrate) {
        int bps = (bitrate > 0 && bitrate < 1000) ? bitrate * 1000 : bitrate;
        if (bps >= 96_000 && bps <= 170_000) {
            return 1; // Optimal speech range: 96k - 160k (standard itag 251 Opus ~130k / itag 140 AAC ~128k)
        } else if (bps > 170_000) {
            return 2; // High bitrate (>160k)
        } else if (bps >= 64_000 && bps < 96_000) {
            return 3; // Medium bitrate (64k-96k)
        } else {
            return 4; // Ultra-low bitrate (<64k, e.g. itag 249 Opus ~50k)
        }
    }

    public static boolean isSurroundOrUnsupportedAudio(@Nullable String mime, @Nullable String codec) {
        String combined = ((mime != null ? mime : "") + " " + (codec != null ? codec : "")).toLowerCase(Locale.US);
        return combined.contains("ac-3") || combined.contains("ec-3") || combined.contains("ac3")
                || combined.contains("eac3") || combined.contains("dts") || combined.contains("surround")
                || combined.contains("5.1") || combined.contains("7.1");
    }

    public static boolean isValidAudioCandidate(@Nullable Candidate c) {
        if (c == null) return false;
        if (c.getStreamUrl() == null || c.getStreamUrl().isEmpty()) return false;
        if (c.isSabr()) return false; // Reject SABR / segmented non-direct streams
        if (!c.isRangeSupported()) return false; // Must support range requests
        if (c.getMimeType() == null || !c.getMimeType().toLowerCase(Locale.US).startsWith("audio/")) return false;
        if (isSurroundOrUnsupportedAudio(c.getMimeType(), c.getCodec())) return false;
        return true;
    }

    private static boolean isCompatibleMime(@Nullable String mime) {
        if (mime == null) return false;
        String lower = mime.toLowerCase(Locale.US);
        if (lower.contains("ac-3") || lower.contains("ec-3") || lower.contains("ac3")
                || lower.contains("eac3") || lower.contains("dts") || lower.contains("surround")) {
            return false;
        }
        return lower.startsWith("audio/webm") || lower.startsWith("audio/mp4");
    }

    private static boolean isOpus(@NonNull Candidate c) {
        String codec = c.getCodec();
        String mime = c.getMimeType();
        return (codec != null && codec.toLowerCase(Locale.US).contains("opus")) ||
                (mime != null && mime.toLowerCase(Locale.US).contains("opus"));
    }

    private static boolean isRussian(@NonNull Candidate c) {
        String lang = c.getLanguage();
        if (lang != null && (lang.equalsIgnoreCase("ru") || lang.toLowerCase(Locale.US).startsWith("ru-") || lang.equalsIgnoreCase("rus") || lang.equalsIgnoreCase("russian"))) {
            return true;
        }
        return false;
    }

    private static boolean isDubbed(@NonNull Candidate c) {
        String trackType = c.getAudioTrackType();
        if (trackType != null) {
            String lower = trackType.toLowerCase(Locale.US);
            if (lower.contains("dubbed") || lower.contains("auto_dubbed") || lower.contains("secondary")) {
                return true;
            }
        }
        return false;
    }

    private static String extractBaseMime(String rawMime) {
        if (rawMime == null) return "unknown";
        int semicolon = rawMime.indexOf(';');
        return semicolon > 0 ? rawMime.substring(0, semicolon).trim() : rawMime.trim();
    }

    private static String extractCodec(String rawMime) {
        if (rawMime == null) return "";
        String lower = rawMime.toLowerCase(Locale.US);
        if (lower.contains("opus")) return "opus";
        if (lower.contains("mp4a")) return "mp4a";
        if (lower.contains("aac")) return "aac";
        return "";
    }

    private static int parseBitrate(String bitrateStr) {
        if (bitrateStr == null) return 0;
        try {
            return Integer.parseInt(bitrateStr.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long parseContentLength(String clenStr) {
        if (clenStr == null) return 0;
        try {
            return Long.parseLong(clenStr.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int parseItag(String itagStr) {
        if (itagStr == null) return 0;
        try {
            return Integer.parseInt(itagStr.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
