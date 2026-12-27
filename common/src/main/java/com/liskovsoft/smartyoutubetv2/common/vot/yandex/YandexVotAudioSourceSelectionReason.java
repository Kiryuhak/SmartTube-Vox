/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

/**
 * Deterministic diagnostic reason for Yandex VOT original audio source selection.
 * Used for offline/debug observability without altering selection eligibility or ranking policy.
 */
public enum YandexVotAudioSourceSelectionReason {
    SELECTED,
    NO_FORMAT_INFO,
    NO_AUDIO_CANDIDATE,
    SABR_UNSUPPORTED,
    OTF_UNSUPPORTED,
    MISSING_URL,
    UNSUPPORTED_CODEC,
    SOURCE_ERROR,
    CANCELLED_OR_STALE
}
