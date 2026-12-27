/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Isolated state machine orchestrating Yandex VOT translation requests, polling loops,
 * audio upload flow, generation safety, and lifecycle state transitions.
 */
public class YandexVotOrchestrator {
    private static final String TAG = YandexVotOrchestrator.class.getSimpleName();

    public interface Listener {
        void onStateChanged(@NonNull YandexVotState state);
    }

    public static final class RequestParams {
        private final String videoId;
        private final String videoUrl;
        private final double duration;
        private final String sourceLang;
        private final String targetLang;
        private final String videoTitle;
        private final boolean useLiveVoices;
        private final String oauthToken;

        public RequestParams(
                @Nullable String videoId,
                @NonNull String videoUrl,
                double duration,
                @Nullable String sourceLang,
                @NonNull String targetLang,
                @Nullable String videoTitle,
                boolean useLiveVoices,
                @Nullable String oauthToken
        ) {
            this.videoId = videoId;
            this.videoUrl = Objects.requireNonNull(videoUrl, "videoUrl cannot be null");
            this.duration = duration;
            this.sourceLang = sourceLang;
            this.targetLang = Objects.requireNonNull(targetLang, "targetLang cannot be null");
            this.videoTitle = videoTitle;
            this.useLiveVoices = useLiveVoices;
            this.oauthToken = oauthToken;
        }

        @Nullable public String getVideoId() { return videoId; }
        @NonNull public String getVideoUrl() { return videoUrl; }
        public double getDuration() { return duration; }
        @Nullable public String getSourceLang() { return sourceLang; }
        @NonNull public String getTargetLang() { return targetLang; }
        @Nullable public String getVideoTitle() { return videoTitle; }
        public boolean isUseLiveVoices() { return useLiveVoices; }
        @Nullable public String getOauthToken() { return oauthToken; }
    }

    private final YandexVotApi api;
    @Nullable private final YandexVotAudioSourceProvider sourceProvider;
    @Nullable private final YandexVotAudioUploadTransport uploadTransport;
    private final ScheduledExecutorService scheduler;
    private final boolean ownsScheduler;

    private final Object lock = new Object();
    private static final int MAX_POST_UPLOAD_AUDIO_REQUESTED_RETRIES = 20;
    public static final int MAX_WAITING_POLL_COUNT = 60;
    public static final int MAX_CONSECUTIVE_STALLED_POLLS = 20;
    private final Set<String> completedUploadKeys = new HashSet<>();
    private final Set<String> inFlightUploadKeys = new HashSet<>();
    private int postUploadAudioRequestedCount = 0;
    private int waitingPollCount = 0;
    private int consecutiveStalledPolls = 0;
    private int lastRemainingTime = -1;
    private boolean isAttachedJob = false;
    private long generationCounter = 0;
    @NonNull private YandexVotState currentState = YandexVotState.idle();
    @Nullable private Listener listener;
    @Nullable private ScheduledFuture<?> activePollFuture;
    @Nullable private YandexVotAudioTransfer activeTransfer;

    public YandexVotOrchestrator() {
        this(YandexVotApi.DEFAULT);
    }

    public YandexVotOrchestrator(@NonNull YandexVotApi api) {
        this(api, null, null, createDefaultScheduler(), true);
    }

    public YandexVotOrchestrator(@NonNull YandexVotApi api, @NonNull ScheduledExecutorService scheduler) {
        this(api, null, null, scheduler, false);
    }

    public YandexVotOrchestrator(
            @NonNull YandexVotApi api,
            @Nullable YandexVotAudioSourceProvider sourceProvider,
            @Nullable YandexVotAudioUploadTransport uploadTransport
    ) {
        this(api, sourceProvider, uploadTransport, createDefaultScheduler(), true);
    }

    public YandexVotOrchestrator(
            @NonNull YandexVotApi api,
            @Nullable YandexVotAudioSourceProvider sourceProvider,
            @Nullable YandexVotAudioUploadTransport uploadTransport,
            @NonNull ScheduledExecutorService scheduler
    ) {
        this(api, sourceProvider, uploadTransport, scheduler, false);
    }

    private YandexVotOrchestrator(
            @NonNull YandexVotApi api,
            @Nullable YandexVotAudioSourceProvider sourceProvider,
            @Nullable YandexVotAudioUploadTransport uploadTransport,
            @NonNull ScheduledExecutorService scheduler,
            boolean ownsScheduler
    ) {
        this.api = Objects.requireNonNull(api, "api cannot be null");
        this.sourceProvider = sourceProvider;
        this.uploadTransport = uploadTransport;
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler cannot be null");
        this.ownsScheduler = ownsScheduler;
    }

    private static ScheduledExecutorService createDefaultScheduler() {
        return Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "YandexVotOrchestrator-Worker");
                t.setDaemon(true);
                return t;
            }
        });
    }

    public void setListener(@Nullable Listener listener) {
        synchronized (lock) {
            this.listener = listener;
        }
    }

    @NonNull
    public YandexVotState getCurrentState() {
        synchronized (lock) {
            return currentState;
        }
    }

    @NonNull
    public static String makeUploadKey(@NonNull String videoUrl, @Nullable String translationId) {
        return videoUrl + "#" + (translationId != null ? translationId : "");
    }

    public boolean isUploadCompleted(@NonNull String videoUrl, @Nullable String translationId) {
        synchronized (lock) {
            return completedUploadKeys.contains(makeUploadKey(videoUrl, translationId));
        }
    }

    public boolean isUploadInFlight(@NonNull String videoUrl, @Nullable String translationId) {
        synchronized (lock) {
            return inFlightUploadKeys.contains(makeUploadKey(videoUrl, translationId));
        }
    }

    public long startTranslation(@NonNull RequestParams params) {
        long gen;
        YandexVotState newState;
        synchronized (lock) {
            cancelActiveOperationsLocked();
            gen = ++generationCounter;
            postUploadAudioRequestedCount = 0;
            waitingPollCount = 0;
            consecutiveStalledPolls = 0;
            lastRemainingTime = -1;
            isAttachedJob = false;
            newState = YandexVotState.requesting(
                    gen,
                    params.getVideoId(),
                    params.getVideoUrl(),
                    params.isUseLiveVoices()
            );
            currentState = newState;
            YandexVotLog.d(TAG, "VOT startTranslation: gen=" + gen + " liveVoices=" + params.isUseLiveVoices());
            notifyListenerLocked(newState);
        }

        scheduler.execute(new Runnable() {
            @Override
            public void run() {
                executeRequest(gen, params, true, 0);
            }
        });

        return gen;
    }

    public long attachToExistingJob(@NonNull RequestParams params, @Nullable String translationId, int remainingSec) {
        final long gen;
        YandexVotState newState;
        synchronized (lock) {
            cancelActiveOperationsLocked();
            gen = ++generationCounter;
            postUploadAudioRequestedCount = 0;
            waitingPollCount = 0;
            consecutiveStalledPolls = 0;
            lastRemainingTime = remainingSec;
            isAttachedJob = true;
            newState = YandexVotState.waiting(
                    gen,
                    params.getVideoId(),
                    params.getVideoUrl(),
                    translationId,
                    remainingSec,
                    params.isUseLiveVoices()
            );
            currentState = newState;
            YandexVotLog.d(TAG, "VOT attachToExistingJob: gen=" + gen + " translationId=" + translationId + " remainingSec=" + remainingSec);
            notifyListenerLocked(newState);

            int delaySeconds = YandexVotTiming.pollDelaySeconds(remainingSec);
            activePollFuture = scheduler.schedule(new Runnable() {
                @Override
                public void run() {
                    // Yandex /video-translation/translate requires firstRequest=true (field 5) on every poll/attach.
                    executeRequest(gen, params, true, 0);
                }
            }, delaySeconds, TimeUnit.SECONDS);
        }

        return gen;
    }

    public void cancel() {
        YandexVotState newState = null;
        synchronized (lock) {
            cancelActiveOperationsLocked();
            long gen = ++generationCounter;
            waitingPollCount = 0;
            consecutiveStalledPolls = 0;
            lastRemainingTime = -1;
            isAttachedJob = false;
            if (currentState.getStatus() != YandexVotState.Status.IDLE &&
                    currentState.getStatus() != YandexVotState.Status.CANCELLED) {
                newState = YandexVotState.cancelled(
                        gen,
                        currentState.getVideoId(),
                        currentState.getVideoUrl()
                );
                currentState = newState;
                YandexVotLog.d(TAG, "VOT cancelled: gen=" + gen);
                notifyListenerLocked(newState);
            }
        }
    }

    public void reset() {
        synchronized (lock) {
            cancelActiveOperationsLocked();
            long gen = ++generationCounter;
            postUploadAudioRequestedCount = 0;
            waitingPollCount = 0;
            consecutiveStalledPolls = 0;
            lastRemainingTime = -1;
            isAttachedJob = false;
            currentState = YandexVotState.idle();
            YandexVotLog.d(TAG, "VOT reset: gen=" + gen);
            notifyListenerLocked(currentState);
        }
    }

    public long nextGenerationId() {
        synchronized (lock) {
            cancelActiveOperationsLocked();
            return ++generationCounter;
        }
    }

    public long getCurrentGenerationId() {
        synchronized (lock) {
            return generationCounter;
        }
    }

    public void ensureGenerationAtLeast(long minGen) {
        synchronized (lock) {
            if (minGen > generationCounter) {
                generationCounter = minGen;
            }
        }
    }

    public void shutdown() {
        cancel();
        if (ownsScheduler) {
            scheduler.shutdownNow();
        }
    }

    private void cancelActiveOperationsLocked() {
        if (activePollFuture != null) {
            activePollFuture.cancel(true);
            activePollFuture = null;
        }
        if (activeTransfer != null) {
            activeTransfer.cancel();
            activeTransfer = null;
        }
        inFlightUploadKeys.clear();
    }

    private void executeRequest(final long gen, final RequestParams params, final boolean firstRequest, final int sessionRetryCount) {
        synchronized (lock) {
            if (gen != generationCounter) {
                YandexVotLog.d(TAG, "VOT dropping stale executeRequest: gen=" + gen + ", currentGen=" + generationCounter);
                return;
            }
        }

        YandexVotApiClient.TranslationResult result = null;
        try {
            result = api.requestTranslation(
                    params.getVideoUrl(),
                    params.getDuration(),
                    params.getSourceLang(),
                    params.getTargetLang(),
                    params.getVideoTitle(),
                    params.isUseLiveVoices(),
                    params.getOauthToken(),
                    firstRequest
            );
        } catch (Exception e) {
            YandexVotLog.d(TAG, "VOT requestTranslation threw exception: gen=" + gen + " error=" + e.getClass().getSimpleName());
        }

        synchronized (lock) {
            if (gen != generationCounter) {
                YandexVotLog.d(TAG, "VOT dropping stale response callback: gen=" + gen + ", currentGen=" + generationCounter);
                return;
            }

            if (result == null || result.isTransportError()) {
                String errorMsg = (result != null && result.getMessage() != null) ? result.getMessage() : "Translation request failed";
                String errorCat = (result != null && result.getErrorCategory() != null) ? result.getErrorCategory() : "network";
                YandexVotState errorState = YandexVotState.error(
                        gen,
                        params.getVideoId(),
                        params.getVideoUrl(),
                        errorMsg,
                        errorCat,
                        params.isUseLiveVoices()
                );
                currentState = errorState;
                YandexVotLog.d(TAG, "VOT request error: gen=" + gen + ", cat=" + errorCat);
                notifyListenerLocked(errorState);
                return;
            }

            int status = result.getStatus();
            YandexVotLog.d(TAG, "VOT response: gen=" + gen + " status=" + status + " remaining=" + result.getRemainingTime());

            switch (status) {
                case YandexVotApiClient.STATUS_FINISHED: {
                    postUploadAudioRequestedCount = 0;
                    String respLang = result.getResponseLanguage();
                    if (respLang != null && !respLang.isEmpty()) {
                        YandexVotLog.d(TAG, "VOT STATUS_FINISHED source language: " + respLang);
                    }
                    if (!com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.isValidAudioUrl(result.getAudioUrl())) {
                        YandexVotLog.w(TAG, "VOT STATUS_FINISHED but audioUrl is invalid: gen=" + gen);
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_INVALID_AUDIO_URL,
                                "Backend returned STATUS_FINISHED with invalid audio URL"
                        );
                        YandexVotState errorState = YandexVotState.error(
                                gen,
                                params.getVideoId(),
                                params.getVideoUrl(),
                                "Invalid translation audio URL",
                                "invalid_audio_url",
                                params.isUseLiveVoices()
                        );
                        currentState = errorState;
                        notifyListenerLocked(errorState);
                        break;
                    }
                    YandexVotState.VoiceType receivedVoice = YandexVotState.VoiceType.fromBoolean(result.getIsLivelyVoice());
                    YandexVotState readyState = YandexVotState.ready(
                            gen,
                            params.getVideoId(),
                            params.getVideoUrl(),
                            result.getTranslationId(),
                            result.getAudioUrl(),
                            params.isUseLiveVoices(),
                            receivedVoice
                    );
                    currentState = readyState;
                    notifyListenerLocked(readyState);
                    break;
                }

                case YandexVotApiClient.STATUS_PART_CONTENT: {
                    postUploadAudioRequestedCount = 0;
                    if (com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.isValidAudioUrl(result.getAudioUrl())) {
                        YandexVotState.VoiceType receivedVoice = YandexVotState.VoiceType.fromBoolean(result.getIsLivelyVoice());
                        YandexVotState readyState = YandexVotState.ready(
                                gen,
                                params.getVideoId(),
                                params.getVideoUrl(),
                                result.getTranslationId(),
                                result.getAudioUrl(),
                                params.isUseLiveVoices(),
                                receivedVoice
                        );
                        currentState = readyState;
                        notifyListenerLocked(readyState);
                    } else {
                        schedulePollLocked(gen, params, result);
                    }
                    break;
                }

                case YandexVotApiClient.STATUS_WAITING:
                case YandexVotApiClient.STATUS_LONG_WAITING: {
                    postUploadAudioRequestedCount = 0;
                    schedulePollLocked(gen, params, result);
                    break;
                }

                case YandexVotApiClient.STATUS_AUDIO_REQUESTED: {
                    final String translationId = result.getTranslationId();
                    if (!com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationStateMachine.isValidTranslationId(translationId)) {
                        YandexVotLog.w(TAG, "VOT STATUS_AUDIO_REQUESTED with invalid translationId: gen=" + gen);
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_INVALID_ID,
                                "Backend requested audio upload with invalid translationId"
                        );
                        YandexVotState errorState = YandexVotState.error(
                                gen,
                                params.getVideoId(),
                                params.getVideoUrl(),
                                "Invalid translation ID",
                                "invalid_translation_id",
                                params.isUseLiveVoices()
                        );
                        currentState = errorState;
                        notifyListenerLocked(errorState);
                        break;
                    }
                    final String uploadKey = makeUploadKey(params.getVideoUrl(), translationId);

                    if (completedUploadKeys.contains(uploadKey)) {
                        postUploadAudioRequestedCount++;
                        if (postUploadAudioRequestedCount > MAX_POST_UPLOAD_AUDIO_REQUESTED_RETRIES) {
                            YandexVotLog.w(TAG, "VOT AUDIO_REQUESTED repeated " + postUploadAudioRequestedCount
                                    + " times after upload for " + uploadKey + ", timing out");
                            YandexVotState errorState = YandexVotState.error(
                                    gen,
                                    params.getVideoId(),
                                    params.getVideoUrl(),
                                    "Audio processing timed out",
                                    "timeout",
                                    params.isUseLiveVoices()
                            );
                            currentState = errorState;
                            notifyListenerLocked(errorState);
                            return;
                        }

                        YandexVotLog.i(TAG, "VOT audio already uploaded for " + uploadKey
                                + " (count=" + postUploadAudioRequestedCount + "), continuing to poll");
                        schedulePostUploadPollLocked(gen, params, translationId);
                        break;
                    }

                    if (inFlightUploadKeys.contains(uploadKey)) {
                        YandexVotLog.i(TAG, "VOT audio upload already in flight for " + uploadKey + ", skipping duplicate trigger");
                        break;
                    }

                    postUploadAudioRequestedCount = 0;
                    YandexVotState audioRequiredState = YandexVotState.audioRequired(
                            gen,
                            params.getVideoId(),
                            params.getVideoUrl(),
                            translationId,
                            params.isUseLiveVoices()
                    );
                    currentState = audioRequiredState;
                    notifyListenerLocked(audioRequiredState);

                    if (sourceProvider != null) {
                        inFlightUploadKeys.add(uploadKey);
                        scheduler.execute(new Runnable() {
                            @Override
                            public void run() {
                                handleAudioRequired(gen, params, translationId, uploadKey);
                            }
                        });
                    }
                    break;
                }

                case YandexVotApiClient.STATUS_SESSION_REQUIRED: {
                    if (sessionRetryCount < 1) {
                        YandexVotLog.d(TAG, "VOT SESSION_REQUIRED: retrying once (gen=" + gen + ")");
                        scheduler.execute(new Runnable() {
                            @Override
                            public void run() {
                                executeRequest(gen, params, firstRequest, sessionRetryCount + 1);
                            }
                        });
                    } else {
                        YandexVotState errorState = YandexVotState.error(
                                gen,
                                params.getVideoId(),
                                params.getVideoUrl(),
                                "Session required",
                                "session_required",
                                params.isUseLiveVoices()
                        );
                        currentState = errorState;
                        notifyListenerLocked(errorState);
                    }
                    break;
                }

                case YandexVotApiClient.STATUS_FAILED:
                default: {
                    String msg = result.getMessage() != null ? result.getMessage() : "Translation failed";
                    String category = YandexVotApiClient.isLivelyVoiceUnavailableError(msg)
                            ? "lively_unavailable"
                            : "api_failed";
                    if ("lively_unavailable".equals(category) && params.isUseLiveVoices()) {
                        YandexVotLog.i(TAG, "Lively voice unavailable for gen=" + gen + ", falling back to standard voice");
                        final RequestParams fallbackParams = new RequestParams(
                                params.getVideoId(),
                                params.getVideoUrl(),
                                params.getDuration(),
                                params.getSourceLang(),
                                params.getTargetLang(),
                                params.getVideoTitle(),
                                false,
                                params.getOauthToken()
                        );
                        scheduler.execute(new Runnable() {
                            @Override
                            public void run() {
                                executeRequest(gen, fallbackParams, true, 0);
                            }
                        });
                        break;
                    }

                    YandexVotState errorState = YandexVotState.error(
                            gen,
                            params.getVideoId(),
                            params.getVideoUrl(),
                            msg,
                            category,
                            params.isUseLiveVoices()
                    );
                    currentState = errorState;
                    notifyListenerLocked(errorState);
                    break;
                }
            }
        }
    }

    private void handleAudioRequired(final long gen, final RequestParams params, final String translationId, final String uploadKey) {
        synchronized (lock) {
            if (gen != generationCounter) {
                inFlightUploadKeys.remove(uploadKey);
                YandexVotLog.d(TAG, "VOT dropping stale handleAudioRequired: gen=" + gen);
                return;
            }
            currentState = YandexVotState.preparingAudio(
                    gen,
                    params.getVideoId(),
                    params.getVideoUrl(),
                    translationId,
                    params.isUseLiveVoices()
            );
            notifyListenerLocked(currentState);
        }

        YandexVotAudioSource source = null;
        YandexVotAudioStreamReader reader = null;
        YandexVotAudioSourceSelectionReason failureReason = YandexVotAudioSourceSelectionReason.SOURCE_ERROR;
        int totalFormats = 0;
        int audioCandidates = 0;
        try {
            if (sourceProvider != null) {
                YandexVotAudioSourceSelectionResult selectionResult =
                        sourceProvider.getAudioSourceResult(params.getVideoId(), params.getVideoUrl());
                totalFormats = selectionResult.getTotalFormatsCount();
                audioCandidates = selectionResult.getAudioCandidateCount();
                source = selectionResult.getSource();
                if (source != null) {
                    YandexVotLog.i(TAG, "source_selected itag=" + source.getItag()
                            + " bitrate=" + source.getBitrate()
                            + " content_length=" + source.getContentLength());
                    reader = sourceProvider.getStreamReader(source);
                    if (reader == null) {
                        failureReason = YandexVotAudioSourceSelectionReason.SOURCE_ERROR;
                    }
                } else {
                    failureReason = selectionResult.getReason();
                }
            }
        } catch (Exception e) {
            failureReason = YandexVotAudioSourceSelectionReason.SOURCE_ERROR;
            YandexVotLog.d(TAG, "VOT sourceProvider error: " + e.getClass().getSimpleName());
        }

        if (source == null || reader == null) {
            synchronized (lock) {
                inFlightUploadKeys.remove(uploadKey);
                if (gen != generationCounter) {
                    YandexVotLog.d(TAG, "VOT audio source lookup stale/cancelled: reason="
                            + YandexVotAudioSourceSelectionReason.CANCELLED_OR_STALE.name()
                            + " gen=" + gen);
                    return;
                }
                YandexVotLog.w(TAG, "Audio source unavailable: reason=" + failureReason.name()
                        + " totalFormats=" + totalFormats
                        + " audioCandidates=" + audioCandidates);
                YandexVotState errorState = YandexVotState.error(
                        gen,
                        params.getVideoId(),
                        params.getVideoUrl(),
                        "Audio source unavailable",
                        "source",
                        params.isUseLiveVoices()
                );
                currentState = errorState;
                notifyListenerLocked(errorState);
            }
            return;
        }

        final YandexVotAudioTransfer transfer = new YandexVotAudioTransfer();
        synchronized (lock) {
            if (gen != generationCounter) {
                inFlightUploadKeys.remove(uploadKey);
                return;
            }
            activeTransfer = transfer;
        }

        YandexVotAudioUploadTransport transportToUse = uploadTransport != null
                ? uploadTransport
                : YandexVotAudioUploadTransport.DEFAULT;

        YandexVotAudioResult transferResult = transfer.transfer(
                source,
                params.getVideoUrl(),
                translationId,
                params.getVideoId() != null ? params.getVideoId() : "video",
                reader,
                transportToUse,
                new YandexVotAudioTransfer.TransferListener() {
                    @Override
                    public void onPreparing(long totalBytes, int totalParts) {
                        synchronized (lock) {
                            if (gen != generationCounter) return;
                            currentState = YandexVotState.preparingAudio(
                                    gen,
                                    params.getVideoId(),
                                    params.getVideoUrl(),
                                    translationId,
                                    params.isUseLiveVoices()
                            );
                            notifyListenerLocked(currentState);
                        }
                    }

                    @Override
                    public void onPartStarted(int partIndex, int totalParts, long startByte, int partLength) {
                        synchronized (lock) {
                            if (gen != generationCounter) return;
                            currentState = YandexVotState.uploading(
                                    gen,
                                    params.getVideoId(),
                                    params.getVideoUrl(),
                                    translationId,
                                    partIndex,
                                    totalParts,
                                    params.isUseLiveVoices()
                            );
                            notifyListenerLocked(currentState);
                        }
                    }

                    @Override
                    public void onPartCompleted(int partIndex, int totalParts) {
                    }

                    @Override
                    public void onCompleted(long totalBytesTransferred) {
                    }

                    @Override
                    public void onError(@NonNull YandexVotAudioResult error) {
                    }

                    @Override
                    public void onCancelled() {
                    }
                }
        );

        synchronized (lock) {
            inFlightUploadKeys.remove(uploadKey);
            if (activeTransfer == transfer) {
                activeTransfer = null;
            }
            if (gen != generationCounter) {
                YandexVotLog.d(TAG, "VOT dropping stale transfer outcome: gen=" + gen);
                return;
            }

            if (transferResult == YandexVotAudioResult.SUCCESS) {
                completedUploadKeys.add(uploadKey);
                YandexVotLog.d(TAG, "VOT audio upload complete, scheduling post-upload poll: gen=" + gen);
                schedulePostUploadPollLocked(gen, params, translationId);
            } else if (transferResult == YandexVotAudioResult.CANCELLED) {
                if (!currentState.isCancelled()) {
                    currentState = YandexVotState.cancelled(gen, params.getVideoId(), params.getVideoUrl());
                    notifyListenerLocked(currentState);
                }
            } else {
                String category = transferResult.failureKind().name().toLowerCase();
                String msg = "Audio upload failed: " + transferResult.name();
                YandexVotState errorState = YandexVotState.error(
                        gen,
                        params.getVideoId(),
                        params.getVideoUrl(),
                        msg,
                        category,
                        params.isUseLiveVoices()
                );
                currentState = errorState;
                notifyListenerLocked(errorState);
            }
        }
    }

    private void schedulePostUploadPollLocked(final long gen, final RequestParams params, final String translationId) {
        int delaySeconds = YandexVotTiming.DEFAULT_POLL_DELAY_SECONDS;
        YandexVotState waitingState = YandexVotState.waiting(
                gen,
                params.getVideoId(),
                params.getVideoUrl(),
                translationId,
                0,
                params.isUseLiveVoices()
        );
        currentState = waitingState;
        notifyListenerLocked(waitingState);

        YandexVotLog.d(TAG, "VOT scheduling post-upload poll in " + delaySeconds + "s: gen=" + gen);
        activePollFuture = scheduler.schedule(new Runnable() {
            @Override
            public void run() {
                // Yandex /video-translation/translate requires firstRequest=true (field 5) on every poll.
                executeRequest(gen, params, true, 0);
            }
        }, delaySeconds, TimeUnit.SECONDS);
    }

    private void schedulePollLocked(final long gen, final RequestParams params, final YandexVotApiClient.TranslationResult result) {
        waitingPollCount++;
        if (waitingPollCount > MAX_WAITING_POLL_COUNT) {
            YandexVotLog.e(TAG, "VOT waiting poll count exceeded limit (" + MAX_WAITING_POLL_COUNT + "): gen=" + gen);
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.e(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_TIMEOUT,
                    "Превышено максимальное число попыток опроса готовности перевода"
            );
            YandexVotState errorState = YandexVotState.error(
                    gen,
                    params.getVideoId(),
                    params.getVideoUrl(),
                    "Превышено время ожидания готовности перевода",
                    "timeout",
                    params.isUseLiveVoices()
            );
            currentState = errorState;
            notifyListenerLocked(errorState);
            return;
        }

        if (isAttachedJob) {
            int remaining = result.getRemainingTime();
            if (lastRemainingTime == -1 || (remaining > 0 && remaining < lastRemainingTime)) {
                consecutiveStalledPolls = 0;
                lastRemainingTime = remaining;
            } else if (remaining >= 0 && remaining == lastRemainingTime) {
                consecutiveStalledPolls++;
                if (consecutiveStalledPolls >= MAX_CONSECUTIVE_STALLED_POLLS) {
                    YandexVotLog.e(TAG, "VOT stalled job detected (" + consecutiveStalledPolls + " identical polls): gen=" + gen);
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.e(
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.TRANSLATION,
                            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_TIMEOUT,
                            "Перевод завис на стороне сервера: прогресс отсутствует"
                    );
                    YandexVotState errorState = YandexVotState.error(
                            gen,
                            params.getVideoId(),
                            params.getVideoUrl(),
                            "Перевод завис: отсутствие прогресса",
                            "job_stalled",
                            params.isUseLiveVoices()
                    );
                    currentState = errorState;
                    notifyListenerLocked(errorState);
                    return;
                }
            }
        }

        int delaySeconds = YandexVotTiming.pollDelaySeconds(result.getRemainingTime());
        YandexVotState waitingState = YandexVotState.waiting(
                gen,
                params.getVideoId(),
                params.getVideoUrl(),
                result.getTranslationId(),
                result.getRemainingTime(),
                params.isUseLiveVoices()
        );
        currentState = waitingState;
        notifyListenerLocked(waitingState);

        YandexVotLog.d(TAG, "VOT scheduling poll in " + delaySeconds + "s: gen=" + gen);
        activePollFuture = scheduler.schedule(new Runnable() {
            @Override
            public void run() {
                // Yandex /video-translation/translate requires firstRequest=true (field 5) on every poll.
                executeRequest(gen, params, true, 0);
            }
        }, delaySeconds, TimeUnit.SECONDS);
    }

    private void notifyListenerLocked(@NonNull YandexVotState state) {
        if (listener != null) {
            try {
                listener.onStateChanged(state);
            } catch (Exception e) {
                YandexVotLog.d(TAG, "VOT state listener exception: " + e.getMessage());
            }
        }
    }

    public int getConsecutiveStalledPolls() {
        synchronized (lock) {
            return consecutiveStalledPolls;
        }
    }
}
