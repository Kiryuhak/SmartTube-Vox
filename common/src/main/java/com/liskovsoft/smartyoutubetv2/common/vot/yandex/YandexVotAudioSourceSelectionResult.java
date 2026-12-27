/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Immutable typed outcome of Yandex VOT audio source selection, pairing the optional
 * selected {@link YandexVotAudioSource} with a deterministic {@link YandexVotAudioSourceSelectionReason}
 * and sanitized format/candidate counts.
 */
public final class YandexVotAudioSourceSelectionResult {
    @Nullable
    private final YandexVotAudioSource source;
    @NonNull
    private final YandexVotAudioSourceSelectionReason reason;
    private final int totalFormatsCount;
    private final int audioCandidateCount;

    private YandexVotAudioSourceSelectionResult(
            @Nullable YandexVotAudioSource source,
            @NonNull YandexVotAudioSourceSelectionReason reason,
            int totalFormatsCount,
            int audioCandidateCount
    ) {
        this.source = source;
        this.reason = Objects.requireNonNull(reason, "reason cannot be null");
        this.totalFormatsCount = Math.max(0, totalFormatsCount);
        this.audioCandidateCount = Math.max(0, audioCandidateCount);
    }

    @NonNull
    public static YandexVotAudioSourceSelectionResult selected(
            @NonNull YandexVotAudioSource source,
            int totalFormatsCount,
            int audioCandidateCount
    ) {
        Objects.requireNonNull(source, "source cannot be null when SELECTED");
        return new YandexVotAudioSourceSelectionResult(
                source,
                YandexVotAudioSourceSelectionReason.SELECTED,
                totalFormatsCount,
                audioCandidateCount
        );
    }

    @NonNull
    public static YandexVotAudioSourceSelectionResult rejected(
            @NonNull YandexVotAudioSourceSelectionReason reason,
            int totalFormatsCount,
            int audioCandidateCount
    ) {
        if (reason == YandexVotAudioSourceSelectionReason.SELECTED) {
            throw new IllegalArgumentException("Use selected(...) for SELECTED reason");
        }
        return new YandexVotAudioSourceSelectionResult(
                null,
                reason,
                totalFormatsCount,
                audioCandidateCount
        );
    }

    @Nullable
    public YandexVotAudioSource getSource() {
        return source;
    }

    @NonNull
    public YandexVotAudioSourceSelectionReason getReason() {
        return reason;
    }

    public int getTotalFormatsCount() {
        return totalFormatsCount;
    }

    public int getAudioCandidateCount() {
        return audioCandidateCount;
    }

    public boolean isSelected() {
        return source != null && reason == YandexVotAudioSourceSelectionReason.SELECTED;
    }

    @NonNull
    public String safeSummary() {
        return "reason=" + reason.name()
                + " totalFormats=" + totalFormatsCount
                + " audioCandidates=" + audioCandidateCount
                + (source != null ? " itag=" + source.getItag() : "");
    }

    @Override
    public String toString() {
        return "YandexVotAudioSourceSelectionResult{" + safeSummary() + "}";
    }
}
