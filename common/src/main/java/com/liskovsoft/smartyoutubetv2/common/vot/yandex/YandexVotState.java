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
 * Immutable representation of the Yandex VOT request lifecycle state.
 */
public final class YandexVotState {
    public enum Status {
        IDLE,
        REQUESTING,
        WAITING,
        AUDIO_REQUIRED,
        PREPARING_AUDIO,
        UPLOADING,
        READY,
        CANCELLED,
        ERROR
    }

    private final Status status;
    private final long generationId;
    private final String videoId;
    private final String videoUrl;
    private final String translationId;
    private final String audioUrl;
    private final int remainingSeconds;
    private final int currentPart;
    private final int totalParts;
    private final String errorMessage;
    private final String errorCategory;
    public enum VoiceType {
        UNKNOWN,
        STANDARD,
        LIVELY;

        @NonNull
        public static VoiceType fromBoolean(@Nullable Boolean isLivelyVoice) {
            if (isLivelyVoice == null) {
                return UNKNOWN;
            }
            return isLivelyVoice ? LIVELY : STANDARD;
        }
    }

    private final boolean requestedLively;
    @NonNull
    private final VoiceType receivedVoiceType;

    public YandexVotState(
            @NonNull Status status,
            long generationId,
            @Nullable String videoId,
            @Nullable String videoUrl,
            @Nullable String translationId,
            @Nullable String audioUrl,
            int remainingSeconds,
            int currentPart,
            int totalParts,
            @Nullable String errorMessage,
            @Nullable String errorCategory,
            boolean requestedLively,
            boolean receivedLively
    ) {
        this(status, generationId, videoId, videoUrl, translationId, audioUrl, remainingSeconds,
                currentPart, totalParts, errorMessage, errorCategory, requestedLively,
                receivedLively ? VoiceType.LIVELY : VoiceType.STANDARD);
    }

    public YandexVotState(
            @NonNull Status status,
            long generationId,
            @Nullable String videoId,
            @Nullable String videoUrl,
            @Nullable String translationId,
            @Nullable String audioUrl,
            int remainingSeconds,
            int currentPart,
            int totalParts,
            @Nullable String errorMessage,
            @Nullable String errorCategory,
            boolean requestedLively,
            @NonNull VoiceType receivedVoiceType
    ) {
        this.status = status != null ? status : Status.IDLE;
        this.generationId = generationId;
        this.videoId = videoId;
        this.videoUrl = videoUrl;
        this.translationId = translationId;
        this.audioUrl = audioUrl;
        this.remainingSeconds = remainingSeconds;
        this.currentPart = currentPart;
        this.totalParts = totalParts;
        this.errorMessage = errorMessage;
        this.errorCategory = errorCategory;
        this.requestedLively = requestedLively;
        this.receivedVoiceType = receivedVoiceType != null ? receivedVoiceType : VoiceType.UNKNOWN;
    }

    @NonNull
    public static YandexVotState idle() {
        return new YandexVotState(Status.IDLE, 0, null, null, null, null, 0, 0, 0, null, null, false, VoiceType.UNKNOWN);
    }

    @NonNull
    public static YandexVotState requesting(long generationId, @Nullable String videoId, @Nullable String videoUrl, boolean requestedLively) {
        return new YandexVotState(Status.REQUESTING, generationId, videoId, videoUrl, null, null, 0, 0, 0, null, null, requestedLively, VoiceType.UNKNOWN);
    }

    @NonNull
    public static YandexVotState waiting(long generationId, @Nullable String videoId, @Nullable String videoUrl,
                                         @Nullable String translationId, int remainingSeconds, boolean requestedLively) {
        return new YandexVotState(Status.WAITING, generationId, videoId, videoUrl, translationId, null, remainingSeconds, 0, 0, null, null, requestedLively, VoiceType.UNKNOWN);
    }

    @NonNull
    public static YandexVotState audioRequired(long generationId, @Nullable String videoId, @Nullable String videoUrl,
                                               @Nullable String translationId, boolean requestedLively) {
        return new YandexVotState(Status.AUDIO_REQUIRED, generationId, videoId, videoUrl, translationId, null, 0, 0, 0, null, null, requestedLively, VoiceType.UNKNOWN);
    }

    @NonNull
    public static YandexVotState preparingAudio(long generationId, @Nullable String videoId, @Nullable String videoUrl,
                                                @Nullable String translationId, boolean requestedLively) {
        return new YandexVotState(Status.PREPARING_AUDIO, generationId, videoId, videoUrl, translationId, null, 0, 0, 0, null, null, requestedLively, VoiceType.UNKNOWN);
    }

    @NonNull
    public static YandexVotState uploading(long generationId, @Nullable String videoId, @Nullable String videoUrl,
                                           @Nullable String translationId, int currentPart, int totalParts, boolean requestedLively) {
        return new YandexVotState(Status.UPLOADING, generationId, videoId, videoUrl, translationId, null, 0, currentPart, totalParts, null, null, requestedLively, VoiceType.UNKNOWN);
    }

    @NonNull
    public static YandexVotState ready(long generationId, @Nullable String videoId, @Nullable String videoUrl,
                                       @Nullable String translationId, @Nullable String audioUrl,
                                       boolean requestedLively, boolean receivedLively) {
        return new YandexVotState(Status.READY, generationId, videoId, videoUrl, translationId, audioUrl, 0, 0, 0, null, null, requestedLively,
                receivedLively ? VoiceType.LIVELY : VoiceType.STANDARD);
    }

    @NonNull
    public static YandexVotState ready(long generationId, @Nullable String videoId, @Nullable String videoUrl,
                                       @Nullable String translationId, @Nullable String audioUrl,
                                       boolean requestedLively, @NonNull VoiceType receivedVoiceType) {
        return new YandexVotState(Status.READY, generationId, videoId, videoUrl, translationId, audioUrl, 0, 0, 0, null, null, requestedLively, receivedVoiceType);
    }

    @NonNull
    public static YandexVotState cancelled(long generationId, @Nullable String videoId, @Nullable String videoUrl) {
        return new YandexVotState(Status.CANCELLED, generationId, videoId, videoUrl, null, null, 0, 0, 0, null, null, false, VoiceType.UNKNOWN);
    }

    @NonNull
    public static YandexVotState error(long generationId, @Nullable String videoId, @Nullable String videoUrl,
                                       @Nullable String errorMessage, @Nullable String errorCategory, boolean requestedLively) {
        return new YandexVotState(Status.ERROR, generationId, videoId, videoUrl, null, null, 0, 0, 0, errorMessage, errorCategory, requestedLively, VoiceType.UNKNOWN);
    }

    @NonNull
    public static YandexVotState error(long generationId, @Nullable String errorMessage, @Nullable String errorCategory) {
        return new YandexVotState(Status.ERROR, generationId, null, null, null, null, 0, 0, 0, errorMessage, errorCategory, false, VoiceType.UNKNOWN);
    }

    @NonNull
    public Status getStatus() {
        return status;
    }

    public long getGenerationId() {
        return generationId;
    }

    @Nullable
    public String getVideoId() {
        return videoId;
    }

    @Nullable
    public String getVideoUrl() {
        return videoUrl;
    }

    @Nullable
    public String getTranslationId() {
        return translationId;
    }

    @Nullable
    public String getAudioUrl() {
        return audioUrl;
    }

    public int getRemainingSeconds() {
        return remainingSeconds;
    }

    public int getCurrentPart() {
        return currentPart;
    }

    public int getTotalParts() {
        return totalParts;
    }

    @Nullable
    public String getErrorMessage() {
        return errorMessage;
    }

    @Nullable
    public String getErrorCategory() {
        return errorCategory;
    }

    public boolean isRequestedLively() {
        return requestedLively;
    }

    public boolean isReceivedLively() {
        return receivedVoiceType == VoiceType.LIVELY;
    }

    @NonNull
    public VoiceType getReceivedVoiceType() {
        return receivedVoiceType;
    }

    @Nullable
    public Boolean getReceivedLivelyVoice() {
        if (receivedVoiceType == VoiceType.LIVELY) return Boolean.TRUE;
        if (receivedVoiceType == VoiceType.STANDARD) return Boolean.FALSE;
        return null;
    }

    public boolean isIdle() {
        return status == Status.IDLE;
    }

    public boolean isRequesting() {
        return status == Status.REQUESTING;
    }

    public boolean isWaiting() {
        return status == Status.WAITING;
    }

    public boolean isAudioRequired() {
        return status == Status.AUDIO_REQUIRED;
    }

    public boolean isPreparingAudio() {
        return status == Status.PREPARING_AUDIO;
    }

    public boolean isUploading() {
        return status == Status.UPLOADING;
    }

    public boolean isReady() {
        return status == Status.READY;
    }

    public boolean isCancelled() {
        return status == Status.CANCELLED;
    }

    public boolean isError() {
        return status == Status.ERROR;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        YandexVotState that = (YandexVotState) o;
        return generationId == that.generationId &&
                remainingSeconds == that.remainingSeconds &&
                currentPart == that.currentPart &&
                totalParts == that.totalParts &&
                requestedLively == that.requestedLively &&
                receivedVoiceType == that.receivedVoiceType &&
                status == that.status &&
                Objects.equals(videoId, that.videoId) &&
                Objects.equals(videoUrl, that.videoUrl) &&
                Objects.equals(translationId, that.translationId) &&
                Objects.equals(audioUrl, that.audioUrl) &&
                Objects.equals(errorMessage, that.errorMessage) &&
                Objects.equals(errorCategory, that.errorCategory);
    }

    @Override
    public int hashCode() {
        return Objects.hash(status, generationId, videoId, videoUrl, translationId,
                audioUrl, remainingSeconds, currentPart, totalParts, errorMessage, errorCategory, requestedLively, receivedVoiceType);
    }

    @Override
    public String toString() {
        return "YandexVotState{" +
                "status=" + status +
                ", generationId=" + generationId +
                ", videoId='" + videoId + '\'' +
                ", videoUrl='" + videoUrl + '\'' +
                ", translationId='" + translationId + '\'' +
                ", audioUrl=" + (audioUrl != null ? "[PROTECTED]" : "null") +
                ", remainingSeconds=" + remainingSeconds +
                ", currentPart=" + currentPart +
                ", totalParts=" + totalParts +
                ", errorMessage='" + errorMessage + '\'' +
                ", errorCategory='" + errorCategory + '\'' +
                ", requestedLively=" + requestedLively +
                ", receivedVoiceType=" + receivedVoiceType +
                '}';
    }
}
