/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.BuildConfig;

import java.util.Objects;

/**
 * Debug-only safe observability helper for Yandex VOT voice provenance.
 * Emits structured markers containing only booleans and enum names (zero URLs, titles, tokens, or PII).
 */
public final class YandexVotVoiceObservability {
    private static final String TAG = "YandexVotVoiceObs";
    public static final String LOG_PREFIX = "VOT voice_obs:";

    public enum VoiceObservationPath {
        FRESH,
        CACHE_L1,
        CACHE_L2,
        BACKEND_LOOKUP
    }

    private YandexVotVoiceObservability() {
    }

    @NonNull
    public static String format(
            boolean requestedLively,
            @NonNull YandexVotState.VoiceType receivedVoiceType,
            @NonNull VoiceObservationPath path
    ) {
        Objects.requireNonNull(receivedVoiceType, "receivedVoiceType cannot be null");
        Objects.requireNonNull(path, "path cannot be null");
        boolean serverField10Present = receivedVoiceType != YandexVotState.VoiceType.UNKNOWN;
        return LOG_PREFIX
                + " requestedLively=" + requestedLively
                + " serverField10Present=" + serverField10Present
                + " receivedVoiceType=" + receivedVoiceType.name()
                + " path=" + path.name();
    }

    @NonNull
    public static String format(
            boolean requestedLively,
            @Nullable Boolean isLivelyVoiceField10,
            @NonNull VoiceObservationPath path
    ) {
        return format(requestedLively, YandexVotState.VoiceType.fromBoolean(isLivelyVoiceField10), path);
    }

    public static void emit(
            boolean requestedLively,
            @NonNull YandexVotState.VoiceType receivedVoiceType,
            @NonNull VoiceObservationPath path
    ) {
        if (!BuildConfig.DEBUG) {
            return;
        }
        YandexVotLog.d(TAG, format(requestedLively, receivedVoiceType, path));
    }

    public static void emit(
            boolean requestedLively,
            @Nullable Boolean isLivelyVoiceField10,
            @NonNull VoiceObservationPath path
    ) {
        if (!BuildConfig.DEBUG) {
            return;
        }
        YandexVotLog.d(TAG, format(requestedLively, isLivelyVoiceField10, path));
    }
}
