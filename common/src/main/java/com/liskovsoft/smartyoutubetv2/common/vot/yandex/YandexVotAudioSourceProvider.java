/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Provider abstraction supplying the optimal original audio source and stream reader
 * for a YouTube video when Yandex VOT requests original audio.
 */
public interface YandexVotAudioSourceProvider {
    @Nullable
    YandexVotAudioSource getAudioSource(@Nullable String videoId, @NonNull String videoUrl) throws Exception;

    @NonNull
    default YandexVotAudioSourceSelectionResult getAudioSourceResult(@Nullable String videoId, @NonNull String videoUrl) throws Exception {
        YandexVotAudioSource source = getAudioSource(videoId, videoUrl);
        if (source != null) {
            return YandexVotAudioSourceSelectionResult.selected(source, 1, 1);
        }
        return YandexVotAudioSourceSelectionResult.rejected(
                YandexVotAudioSourceSelectionReason.NO_AUDIO_CANDIDATE,
                0,
                0
        );
    }

    @Nullable
    YandexVotAudioStreamReader getStreamReader(@NonNull YandexVotAudioSource source) throws Exception;
}
