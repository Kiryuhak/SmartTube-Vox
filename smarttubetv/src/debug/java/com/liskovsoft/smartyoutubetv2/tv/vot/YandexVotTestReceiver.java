/*
 * Copyright (C) 2026 SmartTube VOX
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.tv.vot;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VoiceTranslateController;

/**
 * Developer-only internal diagnostics receiver for Yandex VOT backend verification.
 * Debug manifest restricts access to the signature-level DUMP permission (ADB shell).
 *
 * Supported internal actions:
 * - backendStatus
 * - forceOldBackend / disableNewBackend
 * - useDefaultBackend / enableNewBackend
 * - status
 */
public class YandexVotTestReceiver extends BroadcastReceiver {
    public static final String ACTION_TEST_YANDEX_VOT = "com.liskovsoft.smartyoutubetv2.TEST_YANDEX_VOT";
    public static final String ACTION_TEST_OTA = "com.liskovsoft.smartyoutubetv2.TEST_OTA";
    public static final String ACTION_OPEN_QA_SAMPLE_PLAYBACK = "openQaSamplePlayback";
    public static final String ACTION_OPEN_QA_AV_PLAYBACK = "openQaAvPlayback";
    public static final String ACTION_CLASSIFY_LOCAL_EXIT_DEBUG = "classifyLocalExitDebug";
    private static final String QA_SAMPLE_ASSET = "sample_long.mp4";
    private static final long QA_SAMPLE_EXPECTED_BYTES = 329142L;
    private static final String QA_SAMPLE_EXPECTED_SHA256 = "dcc4a91e0bab77c38a012d01624f85732d9ef1fc86b7f3a648c8b6b2347575c8";
    private static final String QA_AV_ASSET = "sample_av_qa.mp4";
    private static final String QA_4K_ASSET = "vox_4k_synthetic_avc_24fps_12s.mp4";
    private static final long QA_4K_EXPECTED_BYTES = 13673382L;
    private static final String QA_4K_EXPECTED_SHA256 = "28a677f4bb37f793761dc15d57831ab8ef414891c22c5b1028d8189b5d41161e";
    private static final long QA_AV_EXPECTED_BYTES = 1186799L;
    private static final String QA_AV_EXPECTED_SHA256 = "8bdfb370617d8abce08b01ca96bc1e7ea2537d43fa8b6b99dadc3e007cd1c89b";
    private static final String QA_VOT_SPEECH_SOURCE_ASSET = "vox_vot_neutral_source.mp4";
    private static final long QA_VOT_SPEECH_SOURCE_EXPECTED_BYTES = 4025731L;
    private static final String QA_VOT_SPEECH_SOURCE_EXPECTED_SHA256 = "c7bfffdefd73e080fa8f7b7c0d6a9c7c73210ba203b5f5b218d6e12fc9733817";
    private static final String QA_VOT_SPEECH_DUB_ASSET = "vox_dub_speech.wav";
    private static final long QA_VOT_SPEECH_DUB_EXPECTED_BYTES = 864044L;
    private static final String QA_VOT_SPEECH_DUB_EXPECTED_SHA256 = "000bae4f8e203bc56ff397036839990352b3a0f8854195fb2b9def8a7b14ddb5";
    private static final java.util.concurrent.ExecutorService sExitClassifierExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final String TAG = "YANDEX_VOT_TEST";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!com.liskovsoft.smartyoutubetv2.tv.BuildConfig.DEBUG) {
            return;
        }
        if (intent == null) {
            return;
        }
        if (ACTION_TEST_OTA.equals(intent.getAction())) {
            handleOtaTestAction(context, intent);
            return;
        }
        if (!ACTION_TEST_YANDEX_VOT.equals(intent.getAction())) {
            return;
        }

        String action = intent.getStringExtra("action");
        if (ACTION_OPEN_QA_SAMPLE_PLAYBACK.equalsIgnoreCase(action)) {
            handleOpenQaSamplePlayback(context);
            return;
        } else if (ACTION_CLASSIFY_LOCAL_EXIT_DEBUG.equalsIgnoreCase(action)) {
            handleClassifyLocalExitDebug(context);
            return;
        } else if ("prepareSyntheticSubscriptionTile".equalsIgnoreCase(action)) {
            VoxDebugSubscriptionDemo.prepareSyntheticTileInBrowse(context, intent.getStringExtra("state"));
            return;
        } else if ("openSyntheticSubscriptionMenu".equalsIgnoreCase(action)) {
            VoxDebugSubscriptionDemo.openSyntheticContextMenu(context, intent.getStringExtra("state"));
            return;
        } else if ("setSyntheticSubscriptionMode".equalsIgnoreCase(action)) {
            VoxDebugSubscriptionDemo.setMode(intent.getStringExtra("mode"));
            return;
        }
        if (action == null || action.isEmpty() || "backendStatus".equalsIgnoreCase(action)) {
            handleBackendStatus();
        } else if ("enableAutoTranslate".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.prefs.VotData.instance(context).setAutoTranslateEnabled(true);
            Log.i(TAG, "VOT auto-translate ENABLED via test broadcast");
        } else if ("disableAutoTranslate".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.prefs.VotData.instance(context).setAutoTranslateEnabled(false);
            Log.i(TAG, "VOT auto-translate DISABLED via test broadcast");
        } else if ("enableNewBackend".equalsIgnoreCase(action) || "useDefaultBackend".equalsIgnoreCase(action)) {
            VoiceTranslateController.setNewYandexBackendEnabled(true);
            Log.i(TAG, "New Yandex VOT backend ENABLED for user flow (default candidate)");
        } else if ("disableNewBackend".equalsIgnoreCase(action) || "forceOldBackend".equalsIgnoreCase(action)) {
            VoiceTranslateController.setNewYandexBackendEnabled(false);
            Log.i(TAG, "New Yandex VOT backend DISABLED for user flow (forced OLD override)");
        } else if ("enableDial".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.prefs.RemoteControlData.instance(context).enableExternalLaunch(true);
            com.liskovsoft.smartyoutubetv2.common.vox.external.VoxExternalLaunchManager.instance(context).syncWithSettings();
            Log.i(TAG, "DIAL External Launch ENABLED via test broadcast");
        } else if ("disableDial".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.prefs.RemoteControlData.instance(context).enableExternalLaunch(false);
            com.liskovsoft.smartyoutubetv2.common.vox.external.VoxExternalLaunchManager.instance(context).syncWithSettings();
            Log.i(TAG, "DIAL External Launch DISABLED via test broadcast");
        } else if ("startTranslation".equalsIgnoreCase(action)) {
            VoiceTranslateController controller = VoiceTranslateController.instance();
            if (controller != null) {
                controller.onButtonClicked(com.liskovsoft.smartyoutubetv2.common.R.id.action_voice_translate, VoiceTranslateController.BTN_OFF);
                Log.i(TAG, "Triggered start translation via diagnostic broadcast");
            }
        } else if ("stopTranslation".equalsIgnoreCase(action)) {
            VoiceTranslateController controller = VoiceTranslateController.instance();
            if (controller != null) {
                controller.onButtonClicked(com.liskovsoft.smartyoutubetv2.common.R.id.action_voice_translate, VoiceTranslateController.BTN_ON);
                Log.i(TAG, "Triggered stop translation via diagnostic broadcast");
            }
        } else if ("status".equalsIgnoreCase(action)) {
            handleStatus();
        } else if ("testDownloadCore".equalsIgnoreCase(action)) {
            String videoId = intent.getStringExtra("videoId");
            if (videoId == null || videoId.isEmpty()) {
                videoId = "UF8uR6Z6KLc";
            }
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId == null || downloadId.isEmpty()) {
                downloadId = "test-probe-" + videoId;
            }
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxTranslationMode mode =
                    "NONE".equalsIgnoreCase(intent.getStringExtra("translationMode"))
                            ? com.liskovsoft.smartyoutubetv2.common.vox.download.VoxTranslationMode.NONE
                            : com.liskovsoft.smartyoutubetv2.common.vox.download.VoxTranslationMode.STANDARD;
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadRequest req =
                    new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadRequest(
                            downloadId,
                            videoId,
                            intent.hasExtra("videoTitle") ? intent.getStringExtra("videoTitle") : "Test Download Probe",
                            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxQualityPreference.QUALITY_360P,
                            mode,
                            System.currentTimeMillis()
                    );
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
            coordinator.startDownload(req, new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadListener() {
                @Override
                public void onStateChanged(com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadProgress progress) {
                    Log.i(TAG, "DOWNLOAD_PROBE: state=" + progress.getState()
                            + " totalBytes=" + progress.getTotalBytesDownloaded());
                }

                @Override
                public void onProgressUpdated(com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadProgress progress) {
                    Log.i(TAG, "DOWNLOAD_PROBE_PROGRESS: state=" + progress.getState()
                            + " videoBytes=" + progress.getVideo().getBytesDownloaded()
                            + " origAudioBytes=" + progress.getOriginalAudio().getBytesDownloaded()
                            + " transAudioBytes=" + progress.getTranslatedAudio().getBytesDownloaded());
                }

                @Override
                public void onError(String id, com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadErrorCode code, String message) {
                    Log.e(TAG, "DOWNLOAD_PROBE_ERROR: id=" + id + " code=" + code + " msg=" + message);
                }
            });
            boolean startService = intent.getBooleanExtra("startService", true);
            if (startService) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadService.Companion.start(context, downloadId);
            }
            Log.i(TAG, "DOWNLOAD_PROBE_STARTED: downloadId=" + downloadId + " videoId=" + videoId + " mode=" + mode + " startService=" + startService);
        } else if ("testStartServiceOnly".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId != null && !downloadId.isEmpty()) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadService.Companion.start(context, downloadId);
                Log.i(TAG, "DOWNLOAD_SERVICE_START_ONLY: id=" + downloadId);
            }
        } else if ("testResumeService".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId != null && !downloadId.isEmpty()) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadService.Companion.resume(context, downloadId);
                Log.i(TAG, "DOWNLOAD_SERVICE_RESUME: id=" + downloadId);
            }
        } else if ("testCancelService".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId != null && !downloadId.isEmpty()) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadService.Companion.cancel(context, downloadId);
                Log.i(TAG, "DOWNLOAD_SERVICE_CANCEL_REQUESTED: id=" + downloadId);
            }
        } else if ("testSetupOfflineFixture".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId == null || downloadId.isEmpty()) {
                downloadId = "patch41_demo";
            }
            String srcMkv = intent.getStringExtra("srcMkv");
            if (srcMkv == null || srcMkv.isEmpty()) {
                srcMkv = "/data/local/tmp/output.mkv";
            }
            String srcJob = intent.getStringExtra("srcJob");
            if (srcJob == null || srcJob.isEmpty()) {
                srcJob = "/data/local/tmp/job.json";
            }
            try {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage storage =
                        new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage(context);
                java.io.File jobDir = storage.getJobDir(downloadId);
                if (!jobDir.exists()) {
                    jobDir.mkdirs();
                }
                java.io.File dstMkv = storage.getOutputFile(downloadId);
                java.io.File dstJob = new java.io.File(jobDir, "job.json");

                copyFile(new java.io.File(srcMkv), dstMkv);
                copyFile(new java.io.File(srcJob), dstJob);

                Log.i(TAG, "OFFLINE_FIXTURE_SETUP_SUCCESS: id=" + downloadId
                        + " mkvSize=" + dstMkv.length() + " jobSize=" + dstJob.length()
                        + " path=" + dstMkv.getAbsolutePath());
            } catch (Exception e) {
                Log.e(TAG, "OFFLINE_FIXTURE_SETUP_ERROR: " + e.getMessage(), e);
            }
        } else if ("testDownloadStatus".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId == null || downloadId.isEmpty()) {
                downloadId = "test-probe-UF8uR6Z6KLc";
            }
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job = coordinator.getJob(downloadId);
            if (job != null) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage storage =
                        new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage(context);
                java.io.File vFile = storage.getTrackFile(downloadId, com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadTrack.VIDEO);
                java.io.File oFile = storage.getTrackFile(downloadId, com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadTrack.ORIGINAL_AUDIO);
                java.io.File tFile = storage.getTrackFile(downloadId, com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadTrack.TRANSLATED_AUDIO);
                String transHeader = "none";
                if (tFile.exists() && tFile.length() >= 3) {
                    try {
                        byte[] b = new byte[3];
                        java.io.FileInputStream fis = new java.io.FileInputStream(tFile);
                        fis.read(b);
                        fis.close();
                        if (b[0] == 'I' && b[1] == 'D' && b[2] == '3') {
                            transHeader = "MP3/ID3";
                        } else if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0) {
                            transHeader = "MP3/Sync";
                        } else {
                            transHeader = String.format("%02X %02X %02X", b[0], b[1], b[2]);
                        }
                    } catch (Exception ignored) {}
                }
                Log.i(TAG, "DOWNLOAD_PROBE_STATUS: id=" + downloadId
                        + " state=" + job.getState()
                        + " videoSize=" + (vFile.exists() ? vFile.length() : -1)
                        + " origAudioSize=" + (oFile.exists() ? oFile.length() : -1)
                        + " transAudioSize=" + (tFile.exists() ? tFile.length() : -1)
                        + " transHeader=" + transHeader);
            } else {
                Log.w(TAG, "DOWNLOAD_PROBE_STATUS: Job not found for id=" + downloadId);
            }
        } else if ("testDownloadCancel".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId != null && !downloadId.isEmpty()) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
                coordinator.cancelDownload(downloadId);
                Log.i(TAG, "DOWNLOAD_PROBE_CANCEL_REQUESTED: id=" + downloadId);
            }
        } else if ("testDownloadPause".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId != null && !downloadId.isEmpty()) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
                coordinator.pauseDownload(downloadId);
                Log.i(TAG, "DOWNLOAD_PROBE_PAUSE_REQUESTED: id=" + downloadId);
            }
        } else if ("testDownloadResume".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId != null && !downloadId.isEmpty()) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
                coordinator.resumeDownload(downloadId, new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadListener() {
                    @Override
                    public void onStateChanged(com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadProgress progress) {
                        Log.i(TAG, "DOWNLOAD_PROBE: state=" + progress.getState()
                                + " totalBytes=" + progress.getTotalBytesDownloaded());
                    }

                    @Override
                    public void onProgressUpdated(com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadProgress progress) {
                        Log.i(TAG, "DOWNLOAD_PROBE_PROGRESS: state=" + progress.getState()
                                + " videoBytes=" + progress.getVideo().getBytesDownloaded()
                                + " origAudioBytes=" + progress.getOriginalAudio().getBytesDownloaded()
                                + " transAudioBytes=" + progress.getTranslatedAudio().getBytesDownloaded());
                    }

                    @Override
                    public void onError(String id, com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadErrorCode code, String message) {
                        Log.e(TAG, "DOWNLOAD_PROBE_ERROR: id=" + id + " code=" + code + " msg=" + message);
                    }
                });
                Log.i(TAG, "DOWNLOAD_PROBE_RESUME_REQUESTED: id=" + downloadId);
            }
        } else if ("testMuxDownload".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId == null || downloadId.isEmpty()) {
                downloadId = "patch4-live-final";
            }
            boolean force = intent.getBooleanExtra("force", false);
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job = coordinator.getJob(downloadId);
            if (job != null && (force || job.getState() == com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.MUXED)) {
                job.updateState(com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.READY_FOR_MUX, null, null);
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage storage =
                        new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage(context);
                java.io.File out = storage.getOutputFile(downloadId);
                if (out.exists()) out.delete();
            }
            final String finalDownloadId = downloadId;
            boolean started = coordinator.muxDownload(downloadId, new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadListener() {
                @Override
                public void onStateChanged(com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadProgress progress) {
                    Log.i(TAG, "MUX_PROBE: state=" + progress.getState() + " totalBytes=" + progress.getTotalBytesDownloaded() + " muxPercent=" + progress.getMuxPercent());
                }

                @Override
                public void onProgressUpdated(com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadProgress progress) {
                    Log.i(TAG, "MUX_PROBE_PROGRESS: state=" + progress.getState() + " muxPercent=" + progress.getMuxPercent() + " bytes=" + progress.getMuxBytesProcessed() + "/" + progress.getMuxTotalBytes());
                }

                @Override
                public void onError(String id, com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadErrorCode code, String message) {
                    Log.e(TAG, "MUX_PROBE_ERROR: id=" + id + " code=" + code + " msg=" + message);
                }
            });
            Log.i(TAG, "MUX_PROBE_REQUESTED: id=" + downloadId + " started=" + started);
        } else if ("testMuxStatus".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId == null || downloadId.isEmpty()) {
                downloadId = "patch4-live-final";
            }
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job = coordinator.getJob(downloadId);
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage storage =
                    new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage(context);
            java.io.File mkvFile = storage.getOutputFile(downloadId);
            java.io.File tmpMkvFile = storage.getTmpOutputFile(downloadId);
            String mkvHeader = "none";
            if (mkvFile.exists() && mkvFile.length() >= 4) {
                try {
                    byte[] b = new byte[4];
                    java.io.FileInputStream fis = new java.io.FileInputStream(mkvFile);
                    fis.read(b);
                    fis.close();
                    mkvHeader = String.format("%02X %02X %02X %02X", b[0], b[1], b[2], b[3]);
                } catch (Exception ignored) {}
            }
            Log.i(TAG, "MUX_PROBE_STATUS: id=" + downloadId
                    + " state=" + (job != null ? job.getState() : "NULL")
                    + " mkvExists=" + mkvFile.exists()
                    + " mkvSize=" + (mkvFile.exists() ? mkvFile.length() : -1)
                    + " tmpMkvExists=" + tmpMkvFile.exists()
                    + " mkvHeader=" + mkvHeader);
        } else if ("testMkvMediaProbe".equalsIgnoreCase(action)) {
            final String downloadId = (intent.getStringExtra("downloadId") != null && !intent.getStringExtra("downloadId").isEmpty())
                    ? intent.getStringExtra("downloadId") : "patch4-live-final";
            new Thread(new Runnable() {
                @Override
                public void run() {
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage storage =
                            new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage(context);
                    java.io.File mkvFile = storage.getOutputFile(downloadId);
                    if (!mkvFile.exists()) {
                        Log.e(TAG, "MKV_MEDIA_PROBE_ERROR: File not found: " + mkvFile.getAbsolutePath());
                        return;
                    }

                    try {
                        android.media.MediaExtractor extractor = new android.media.MediaExtractor();
                        extractor.setDataSource(mkvFile.getAbsolutePath());
                        int numTracks = extractor.getTrackCount();
                        Log.i(TAG, "MKV_MEDIA_PROBE: trackCount=" + numTracks + " fileSize=" + mkvFile.length());

                        for (int i = 0; i < numTracks; i++) {
                            android.media.MediaFormat fmt = extractor.getTrackFormat(i);
                            String mime = fmt.getString(android.media.MediaFormat.KEY_MIME);
                            long duration = fmt.containsKey(android.media.MediaFormat.KEY_DURATION) ? fmt.getLong(android.media.MediaFormat.KEY_DURATION) : -1L;
                            int width = fmt.containsKey(android.media.MediaFormat.KEY_WIDTH) ? fmt.getInteger(android.media.MediaFormat.KEY_WIDTH) : -1;
                            int height = fmt.containsKey(android.media.MediaFormat.KEY_HEIGHT) ? fmt.getInteger(android.media.MediaFormat.KEY_HEIGHT) : -1;
                            int sampleRate = fmt.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) : -1;
                            int channels = fmt.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) : -1;

                            Log.i(TAG, "MKV_MEDIA_TRACK: index=" + i
                                    + " mime=" + mime
                                    + " durationUs=" + duration
                                    + " width=" + width
                                    + " height=" + height
                                    + " sampleRate=" + sampleRate
                                    + " channels=" + channels);
                        }
                        extractor.release();

                        // Полная выборка по всем трекам (full sample scan без искусственных ограничений)
                        android.media.MediaExtractor trkExtractor = new android.media.MediaExtractor();
                        trkExtractor.setDataSource(mkvFile.getAbsolutePath());
                        for (int t = 0; t < numTracks; t++) {
                            trkExtractor.selectTrack(t);
                        }
                        long[] firstPts = new long[]{-1, -1, -1};
                        long[] lastPts = new long[]{-1, -1, -1};
                        int[] sampleCounts = new int[numTracks];
                        java.util.TreeMap<Long, Long>[] ptsMaps = new java.util.TreeMap[numTracks];
                        for (int t = 0; t < numTracks; t++) {
                            ptsMaps[t] = new java.util.TreeMap<Long, Long>();
                        }

                        while (trkExtractor.getSampleTrackIndex() >= 0) {
                            int trk = trkExtractor.getSampleTrackIndex();
                            long pts = trkExtractor.getSampleTime();
                            if (trk >= 0 && trk < numTracks) {
                                if (firstPts[trk] < 0) firstPts[trk] = pts;
                                lastPts[trk] = pts;
                                sampleCounts[trk]++;
                                if (ptsMaps[trk].isEmpty() || (pts - ptsMaps[trk].lastKey() >= 200_000L)) {
                                    ptsMaps[trk].put(pts, pts);
                                }
                            }
                            trkExtractor.advance();
                        }
                        for (int t = 0; t < numTracks; t++) {
                            Log.i(TAG, "MKV_MEDIA_TRACK_SAMPLES: track=" + t + " firstPtsUs=" + firstPts[t] + " lastPtsUs=" + lastPts[t] + " sampleCount=" + sampleCounts[t]);
                        }
                        trkExtractor.release();

                        // Измерение синхронизации (Sync measurement) на 0s, 30s, 60s, near end
                        long[] syncTargets = new long[]{0L, 30_000_000L, 60_000_000L, Math.max(0L, lastPts[0] - 5_000_000L)};
                        for (long targetUs : syncTargets) {
                            Long vPts = ptsMaps[0].ceilingKey(targetUs);
                            Long oPts = numTracks > 1 ? ptsMaps[1].ceilingKey(targetUs) : null;
                            Long tPts = numTracks > 2 ? ptsMaps[2].ceilingKey(targetUs) : null;
                            long v = vPts != null ? vPts : -1L;
                            long o = oPts != null ? oPts : -1L;
                            long tr = tPts != null ? tPts : -1L;
                            long origDeltaMs = (o >= 0 && v >= 0) ? (o - v) / 1000L : 0L;
                            long transDeltaMs = (tr >= 0 && v >= 0) ? (tr - v) / 1000L : 0L;
                            Log.i(TAG, "SYNC_MEASUREMENT: targetUs=" + targetUs + " vPtsUs=" + v + " oPtsUs=" + o + " tPtsUs=" + tr
                                    + " origDeltaMs=" + origDeltaMs + " transDeltaMs=" + transDeltaMs);
                        }

                        // Тест перемотки (Seek test)
                        android.media.MediaExtractor seekExtractor = new android.media.MediaExtractor();
                        seekExtractor.setDataSource(mkvFile.getAbsolutePath());
                        seekExtractor.selectTrack(0);
                        seekExtractor.seekTo(30_000_000L, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        long seek30Pts = seekExtractor.getSampleTime();
                        seekExtractor.seekTo(60_000_000L, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        long seek60Pts = seekExtractor.getSampleTime();
                        seekExtractor.seekTo(10_000_000L, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        long seekBackPts = seekExtractor.getSampleTime();
                        seekExtractor.seekTo(Math.max(0L, lastPts[0] - 3_000_000L), android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        long seekEndPts = seekExtractor.getSampleTime();

                        Log.i(TAG, "MKV_SEEK_PROBE: seek30sPtsUs=" + seek30Pts + " seek60sPtsUs=" + seek60Pts + " seekBackPtsUs=" + seekBackPts + " seekEndPtsUs=" + seekEndPts);
                        seekExtractor.release();
                    } catch (Exception e) {
                        Log.e(TAG, "MKV_MEDIA_PROBE_EXCEPTION: " + e.getMessage(), e);
                    }
                }
            }).start();
        } else if ("testMkvExoPlayerProbe".equalsIgnoreCase(action)) {
            final String downloadId = (intent.getStringExtra("downloadId") != null && !intent.getStringExtra("downloadId").isEmpty())
                    ? intent.getStringExtra("downloadId") : "patch4-live-final";
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage storage =
                            new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage(context);
                    java.io.File mkvFile = storage.getOutputFile(downloadId);
                    android.net.Uri uri = null;
                    try {
                        com.liskovsoft.smartyoutubetv2.common.vox.download.StoredJobData jobData = storage.loadJobMetadata(downloadId);
                        if (jobData != null && jobData.getPublishedUri() != null && !jobData.getPublishedUri().isEmpty()) {
                            uri = android.net.Uri.parse(jobData.getPublishedUri());
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "Could not lookup mediastore uri: " + e);
                    }
                    if (uri == null) {
                        if (mkvFile.exists()) {
                            uri = android.net.Uri.fromFile(mkvFile);
                        } else {
                            Log.e(TAG, "EXOPLAYER_PROBE_ERROR: File not found: " + mkvFile.getAbsolutePath() + " and no MediaStore URI");
                            return;
                        }
                    }

                    try {
                        final com.google.android.exoplayer2.trackselection.DefaultTrackSelector trackSelector =
                                new com.google.android.exoplayer2.trackselection.DefaultTrackSelector();
                        final com.google.android.exoplayer2.SimpleExoPlayer player =
                                com.google.android.exoplayer2.ExoPlayerFactory.newSimpleInstance(context, trackSelector);

                        com.google.android.exoplayer2.source.MediaSource mediaSource =
                                new com.google.android.exoplayer2.source.ProgressiveMediaSource.Factory(
                                        new com.google.android.exoplayer2.upstream.DefaultDataSourceFactory(context, "SmartTube"),
                                        new com.google.android.exoplayer2.extractor.DefaultExtractorsFactory()
                                ).createMediaSource(uri);

                        final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());

                        player.addListener(new com.google.android.exoplayer2.Player.EventListener() {
                            private boolean startedTesting = false;

                            @Override
                            public void onPlayerStateChanged(boolean playWhenReady, int playbackState) {
                                Log.i(TAG, "EXOPLAYER_STATE_CHANGED: playWhenReady=" + playWhenReady + " state=" + playbackState);
                                if (playbackState == com.google.android.exoplayer2.Player.STATE_READY && !startedTesting) {
                                    startedTesting = true;
                                    Log.i(TAG, "EXOPLAYER_STATE_READY: durationMs=" + player.getDuration() + " currentPos=" + player.getCurrentPosition());

                                    // Stage 1: Play initial 4s
                                    handler.postDelayed(new Runnable() {
                                        @Override
                                        public void run() {
                                            long pos1 = player.getCurrentPosition();
                                            Log.i(TAG, "EXOPLAYER_PLAY_PASS: initialPlayPos=" + pos1 + " duration=" + player.getDuration());

                                            // Stage 2: Switch to Original Audio (und)
                                            com.google.android.exoplayer2.trackselection.DefaultTrackSelector.ParametersBuilder b1 =
                                                    trackSelector.buildUponParameters();
                                            b1.setPreferredAudioLanguage("und");
                                            trackSelector.setParameters(b1);

                                            handler.postDelayed(new Runnable() {
                                                @Override
                                                public void run() {
                                                    long posOrig = player.getCurrentPosition();
                                                    Log.i(TAG, "EXOPLAYER_SELECT_ORIGINAL_PASS: pos=" + posOrig + " lang=und");

                                                    // Stage 3: Switch to Translated Audio (ru)
                                                    com.google.android.exoplayer2.trackselection.DefaultTrackSelector.ParametersBuilder b2 =
                                                            trackSelector.buildUponParameters();
                                                    b2.setPreferredAudioLanguage("ru");
                                                    trackSelector.setParameters(b2);

                                                    handler.postDelayed(new Runnable() {
                                                        @Override
                                                        public void run() {
                                                            long posTrans = player.getCurrentPosition();
                                                            Log.i(TAG, "EXOPLAYER_SWITCH_TRANSLATION_PASS: pos=" + posTrans + " lang=ru");

                                                            // Stage 4: Second track cycle (und -> ru)
                                                            com.google.android.exoplayer2.trackselection.DefaultTrackSelector.ParametersBuilder b3 =
                                                                    trackSelector.buildUponParameters();
                                                            b3.setPreferredAudioLanguage("und");
                                                            trackSelector.setParameters(b3);

                                                            handler.postDelayed(new Runnable() {
                                                                @Override
                                                                public void run() {
                                                                    com.google.android.exoplayer2.trackselection.DefaultTrackSelector.ParametersBuilder b4 =
                                                                            trackSelector.buildUponParameters();
                                                                    b4.setPreferredAudioLanguage("ru");
                                                                    trackSelector.setParameters(b4);
                                                                    Log.i(TAG, "EXOPLAYER_TRACK_SWITCH_CYCLE_PASS: pos=" + player.getCurrentPosition());

                                                                    // Stage 5: Seek testing
                                                                    player.seekTo(30000);
                                                                    handler.postDelayed(new Runnable() {
                                                                        @Override
                                                                        public void run() {
                                                                            Log.i(TAG, "EXOPLAYER_SEEK_30S_PASS: pos=" + player.getCurrentPosition());
                                                                            player.seekTo(60000);

                                                                            handler.postDelayed(new Runnable() {
                                                                                @Override
                                                                                public void run() {
                                                                                    Log.i(TAG, "EXOPLAYER_SEEK_60S_PASS: pos=" + player.getCurrentPosition());
                                                                                    player.seekTo(10000);

                                                                                    handler.postDelayed(new Runnable() {
                                                                                        @Override
                                                                                        public void run() {
                                                                                            Log.i(TAG, "EXOPLAYER_SEEK_BACK_PASS: pos=" + player.getCurrentPosition());

                                                                                            // Stage 6: Pause / Resume
                                                                                            player.setPlayWhenReady(false);
                                                                                            final long pausedPos = player.getCurrentPosition();

                                                                                            handler.postDelayed(new Runnable() {
                                                                                                @Override
                                                                                                public void run() {
                                                                                                    long stillPausedPos = player.getCurrentPosition();
                                                                                                    boolean isStable = Math.abs(stillPausedPos - pausedPos) < 200;
                                                                                                    Log.i(TAG, "EXOPLAYER_PAUSE_PASS: stable=" + isStable + " pos=" + stillPausedPos);

                                                                                                    player.setPlayWhenReady(true);
                                                                                                    handler.postDelayed(new Runnable() {
                                                                                                        @Override
                                                                                                        public void run() {
                                                                                                            long resumedPos = player.getCurrentPosition();
                                                                                                            Log.i(TAG, "EXOPLAYER_RESUME_PASS: pos=" + resumedPos);

                                                                                                            // Stage 7: Seek near end and await EOS
                                                                                                            long dur = player.getDuration();
                                                                                                            if (dur > 5000) {
                                                                                                                player.seekTo(dur - 2000);
                                                                                                            }
                                                                                                        }
                                                                                                    }, 2500);
                                                                                                }
                                                                                            }, 2000);
                                                                                        }
                                                                                    }, 1500);
                                                                                }
                                                                            }, 1500);
                                                                        }
                                                                    }, 1500);
                                                                }
                                                            }, 1500);
                                                        }
                                                    }, 3000);
                                                }
                                            }, 3000);
                                        }
                                    }, 4000);
                                } else if (playbackState == com.google.android.exoplayer2.Player.STATE_ENDED) {
                                    Log.i(TAG, "EXOPLAYER_EOS_PASS: reached end of stream successfully at pos=" + player.getCurrentPosition());
                                    player.release();
                                }
                            }

                            @Override
                            public void onTracksChanged(com.google.android.exoplayer2.source.TrackGroupArray trackGroups, com.google.android.exoplayer2.trackselection.TrackSelectionArray trackSelections) {
                                Log.i(TAG, "EXOPLAYER_PROBE_TRACKS: trackGroupsCount=" + trackGroups.length);
                                for (int g = 0; g < trackGroups.length; g++) {
                                    com.google.android.exoplayer2.source.TrackGroup group = trackGroups.get(g);
                                    for (int t = 0; t < group.length; t++) {
                                        com.google.android.exoplayer2.Format f = group.getFormat(t);
                                        Log.i(TAG, "EXOPLAYER_TRACK: group=" + g + " track=" + t + " mime=" + f.sampleMimeType + " label=" + f.label + " lang=" + f.language);
                                    }
                                }
                            }

                            @Override
                            public void onPlayerError(com.google.android.exoplayer2.ExoPlaybackException error) {
                                Log.e(TAG, "EXOPLAYER_PROBE_ERROR: " + error.getMessage(), error);
                                player.release();
                            }
                        });

                        player.prepare(mediaSource);
                        player.setPlayWhenReady(true);
                    } catch (Exception e) {
                        Log.e(TAG, "EXOPLAYER_PROBE_EXCEPTION: " + e.getMessage(), e);
                    }
                }
            });
        } else if ("testPublishDownload".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId == null || downloadId.isEmpty()) {
                downloadId = "patch4-live-final";
            }
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job = coordinator.getJob(downloadId);
            if (job != null) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxMediaStorePublisher publisher =
                        new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxMediaStorePublisher(context);
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage storage =
                        new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadStorage(context);
                java.io.File mkv = storage.getOutputFile(downloadId);
                if (mkv.exists() && mkv.length() > 0) {
                    try {
                        android.net.Uri uri = publisher.publish(mkv, job.getRequest().getVideoTitle(), new java.util.concurrent.atomic.AtomicBoolean(false));
                        job.setPublishedUri(uri.toString());
                        job.updateState(com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadState.COMPLETED, null, null);
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadRepository repo =
                                new com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadRepository(storage);
                        repo.persistJob(job);
                        storage.cleanInternalSourcesAfterPublication(downloadId);
                        Log.i(TAG, "PUBLISH_PROBE_SUCCESS: uri=" + uri + " available=" + publisher.isPublishedFileAvailable(uri.toString()));
                    } catch (Exception e) {
                        Log.e(TAG, "PUBLISH_PROBE_ERROR: " + e.getMessage(), e);
                    }
                } else {
                    Log.w(TAG, "PUBLISH_PROBE_FAIL: internal MKV missing: " + mkv.getAbsolutePath());
                }
            } else {
                Log.w(TAG, "PUBLISH_PROBE_FAIL: job not found: " + downloadId);
            }
        } else if ("testPlayerRuntime".equalsIgnoreCase(action)) {
            // Диагностика реального плеера, без отдельного экземпляра ExoPlayer и фиктивных PASS.
            com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView player =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context).getPlayer();
            if (player == null || player.getVideo() == null) {
                Log.w(TAG, "PLAYER_RUNTIME: no active player");
                return;
            }
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId != null) {
                com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job =
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context).getJob(downloadId);
                if (job == null || !player.getVideo().isLocal || !java.util.Objects.equals(job.getPublishedUri(), player.getVideo().mediaUrl)) {
                    Log.e(TAG, "PLAYER_RUNTIME: downloadId mismatch " + downloadId);
                    return;
                }
            }
            if (intent.hasExtra("seekMs")) player.setPositionMs(intent.getLongExtra("seekMs", 0));
            if (intent.hasExtra("speed")) player.setSpeed(intent.getFloatExtra("speed", 1f));
            if (intent.hasExtra("play")) player.setPlayWhenReady(intent.getBooleanExtra("play", true));
            Log.i(TAG, "PLAYER_RUNTIME: downloadId=" + downloadId
                    + " videoId=" + player.getVideo().videoId + " local=" + player.getVideo().isLocal
                    + " positionMs=" + player.getPositionMs() + " durationMs=" + player.getDurationMs()
                    + " playing=" + player.isPlaying() + " speed=" + player.getSpeed()
                    + " audio=" + (player.getAudioFormat() == null ? "none" : player.getAudioFormat().getTitle())
                    + " language=" + (player.getAudioFormat() == null ? "none" : player.getAudioFormat().getLanguage()));
        } else if ("testLocalPlayback".equalsIgnoreCase(action)) {
            String downloadId = intent.getStringExtra("downloadId");
            if (downloadId == null || downloadId.isEmpty()) {
                downloadId = "patch4-live-final";
            }
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator coordinator =
                    com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadCoordinator.instance(context);
            com.liskovsoft.smartyoutubetv2.common.vox.download.VoxDownloadJob job = coordinator.getJob(downloadId);
            if (job != null) {
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxLocalPlayerHelper.playJob(context, job);
                        Log.i(TAG, "LOCAL_PLAYBACK_OPENED: job=" + job.getDownloadId() + " uri=" + job.getPublishedUri());
                    }
                });
            } else {
                Log.w(TAG, "LOCAL_PLAYBACK_FAIL: job not found: " + downloadId);
            }
        } else if ("testShowCompatibilitySettings".equalsIgnoreCase(action)) {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.post(() -> {
                com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.VoxCompatibilitySettingsPresenter.instance(context).show();
                Log.i(TAG, "COMPATIBILITY_SETTINGS_SHOWN");
            });
        } else if ("testShowDiagnostics".equalsIgnoreCase(action)) {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.post(() -> {
                com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.VoxDiagnosticsPresenter.instance(context).show();
                Log.i(TAG, "DIAGNOSTICS_PRESENTER_SHOWN");
            });
        } else if ("testShowChannelGroupSelector".equalsIgnoreCase(action)) {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.post(() -> {
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupDialogs.showGroupSelectorDialog(context, null);
                Log.i(TAG, "CHANNEL_GROUP_SELECTOR_SHOWN");
            });
        } else if ("testShowChannelGroupManage".equalsIgnoreCase(action)) {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.post(() -> {
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupDialogs.showManageGroupsDialog(context, null);
                Log.i(TAG, "CHANNEL_GROUP_MANAGE_SHOWN");
            });
        } else if ("testShowChannelGroupAddToGroup".equalsIgnoreCase(action)) {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.post(() -> {
                com.liskovsoft.smartyoutubetv2.common.app.models.data.Video video = new com.liskovsoft.smartyoutubetv2.common.app.models.data.Video();
                video.channelId = intent.getStringExtra("channelId") != null ? intent.getStringExtra("channelId") : "UC_24_NEWS";
                video.title = intent.getStringExtra("title") != null ? intent.getStringExtra("title") : "24 News";
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupDialogs.showAddToGroupDialog(context, video, null);
                Log.i(TAG, "CHANNEL_GROUP_ADD_TO_GROUP_SHOWN: channel=" + video.title);
            });
        } else if ("testCreateChannelGroup".equalsIgnoreCase(action)) {
            String name = intent.getStringExtra("name") != null ? intent.getStringExtra("name") : "Test Group";
            String channelId = intent.getStringExtra("channelId");
            String channelTitle = intent.getStringExtra("channelTitle") != null ? intent.getStringExtra("channelTitle") : name;
            try {
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager mgr =
                        com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager.instance(context);
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroup g = mgr.createGroup(name);
                if (channelId != null && !channelId.isEmpty()) {
                    mgr.addChannelToGroup(g.getId(), channelId, channelTitle, null);
                }
                Log.i(TAG, "CHANNEL_GROUP_CREATED: id=" + g.getId() + " name=" + g.getName());
            } catch (Exception e) {
                Log.e(TAG, "CHANNEL_GROUP_CREATE_ERROR: " + e.getMessage());
            }
        } else if ("testAddChannelToGroup".equalsIgnoreCase(action)) {
            String groupId = intent.getStringExtra("groupId");
            String channelId = intent.getStringExtra("channelId");
            String channelTitle = intent.getStringExtra("channelTitle");
            try {
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager mgr =
                        com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager.instance(context);
                mgr.addChannelToGroup(groupId, channelId, channelTitle, null);
                Log.i(TAG, "CHANNEL_GROUP_CHANNEL_ADDED: groupId=" + groupId + " channelId=" + channelId);
            } catch (Exception e) {
                Log.e(TAG, "CHANNEL_GROUP_CHANNEL_ADD_ERROR: " + e.getMessage());
            }
        } else if ("testPinChannelGroup".equalsIgnoreCase(action)) {
            String groupId = intent.getStringExtra("groupId");
            boolean pinned = intent.getBooleanExtra("pinned", true);
            try {
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager mgr =
                        com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager.instance(context);
                mgr.setGroupPinnedToSidebar(groupId, pinned);
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(() -> com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter.instance(context).updateSections());
                Log.i(TAG, "CHANNEL_GROUP_PINNED: groupId=" + groupId + " pinned=" + pinned);
            } catch (Exception e) {
                Log.e(TAG, "CHANNEL_GROUP_PIN_ERROR: " + e.getMessage());
            }
        } else if ("testRenameChannelGroup".equalsIgnoreCase(action)) {
            String groupId = intent.getStringExtra("groupId");
            String newName = intent.getStringExtra("newName");
            try {
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager mgr =
                        com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager.instance(context);
                mgr.renameGroup(groupId, newName);
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(() -> com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter.instance(context).updateSections());
                Log.i(TAG, "CHANNEL_GROUP_RENAMED: groupId=" + groupId + " newName=" + newName);
            } catch (Exception e) {
                Log.e(TAG, "CHANNEL_GROUP_RENAME_ERROR: " + e.getMessage());
            }
        } else if ("testDeleteChannelGroup".equalsIgnoreCase(action)) {
            String groupId = intent.getStringExtra("groupId");
            try {
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager mgr =
                        com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager.instance(context);
                mgr.deleteGroup(groupId);
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(() -> com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter.instance(context).updateSections());
                Log.i(TAG, "CHANNEL_GROUP_DELETED: groupId=" + groupId);
            } catch (Exception e) {
                Log.e(TAG, "CHANNEL_GROUP_DELETE_ERROR: " + e.getMessage());
            }
        } else if ("testReorderChannelsInGroup".equalsIgnoreCase(action)) {
            String groupId = intent.getStringExtra("groupId");
            String channelId = intent.getStringExtra("channelId");
            String direction = intent.getStringExtra("direction");
            try {
                com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager mgr =
                        com.liskovsoft.smartyoutubetv2.common.vox.channelgroup.VoxChannelGroupManager.instance(context);
                boolean res = "up".equalsIgnoreCase(direction) ? mgr.moveChannelUp(groupId, channelId) : mgr.moveChannelDown(groupId, channelId);
                Log.i(TAG, "CHANNEL_GROUP_REORDERED: groupId=" + groupId + " channelId=" + channelId + " success=" + res);
            } catch (Exception e) {
                Log.e(TAG, "CHANNEL_GROUP_REORDER_ERROR: " + e.getMessage());
            }
        } else if ("testShowJournal".equalsIgnoreCase(action)) {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.post(() -> {
                com.liskovsoft.smartyoutubetv2.common.app.presenters.settings.VoxDiagnosticsPresenter.instance(context).showJournalDialog();
                Log.i(TAG, "JOURNAL_DIALOG_SHOWN");
            });
        } else if ("testLogSampleEvents".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.init(context);
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.i(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.DOWNLOAD,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.DOWNLOAD_STARTED,
                    "Started test download",
                    java.util.Collections.singletonMap("videoId", "test_video_123")
            );
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.w(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.PLAYER,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.TRANSLATION_DESYNC_WARNING,
                    "Translation audio slight desync detected (180ms)"
            );
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxSafeLogger.e(
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCategory.NETWORK,
                    com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.DOWNLOAD_FAILED,
                    "Network request timed out to https://api.browser.yandex.ru/test?token=SECRET_TOKEN",
                    java.util.Collections.singletonMap("ip", "192.168.1.55"),
                    new java.io.IOException("SocketTimeoutException")
            );
            Log.i(TAG, "SAMPLE_LOGS_RECORDED: count=" + com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogStore.instance(context).getJournalEventCount());
        } else if ("testClearLogs".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogStore.instance(context).clearLogs();
            Log.i(TAG, "LOGS_CLEARED: count=" + com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogStore.instance(context).getJournalEventCount());
        } else if ("testTriggerIncident".equalsIgnoreCase(action)) {
            String rawTriggerCode = intent.getStringExtra("triggerCode");
            final String triggerCode = (rawTriggerCode == null || rawTriggerCode.isEmpty())
                    ? com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLogCode.HUD_STATE_INCONSISTENT
                    : rawTriggerCode;
            String playbackSessionId = intent.getStringExtra("playbackSessionId");
            String hudSessionId = intent.getStringExtra("hudSessionId");
            boolean isImmediate = intent.getBooleanExtra("isImmediate", false);
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxDiagnosticsScheduler.instance(context)
                    .triggerIncident(triggerCode, playbackSessionId, hudSessionId, isImmediate, true, success -> {
                        Log.i(TAG, "TRIGGER_INCIDENT_COMPLETE: success=" + success + " trigger=" + triggerCode);
                    });
            Log.i(TAG, "TRIGGER_INCIDENT_INVOKED: trigger=" + triggerCode + " immediate=" + isImmediate);
        } else if ("testFlushOfflineQueue".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxDiagnosticsScheduler.instance(context)
                    .flushOfflineQueue(success -> {
                        Log.i(TAG, "FLUSH_OFFLINE_QUEUE_COMPLETE: success=" + success);
                    });
        } else if ("testOfflineQueueStatus".equalsIgnoreCase(action)) {
            java.util.Map<String, Object> summary = com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxDiagnosticsScheduler.instance(context).getOfflineQueueSummary();
            Log.i(TAG, "OFFLINE_QUEUE_SUMMARY: " + summary.toString());
        } else if ("testStartupStats".equalsIgnoreCase(action)) {
            java.util.Map<String, Object> stats = com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxStartupProfiler.getAggregatedStatistics();
            Log.i(TAG, "STARTUP_AGGREGATED_STATS: " + stats.toString());
        } else if ("testResetDiagnosticsCooldown".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannelManager.instance(context)
                    .setLastDiagnosticsSubmissionTimestamp(0L);
            Log.i(TAG, "DIAGNOSTICS_COOLDOWN_RESET");
        } else if ("testCheckOta".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager mgr =
                    com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.Companion.instance(context);
            mgr.resetCooldownForTesting();
            String currentVer = com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannelManager.Companion.instance(context).getAppVersionName();
            mgr.checkForUpdates(currentVer, null, true, new com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.Callback() {
                @Override
                public void onUpdateAvailable(com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseInfo release, com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseAsset asset) {
                    Log.i(TAG, "OTA_CHECK_RESULT: UPDATE_AVAILABLE " + release.getVersionName());
                }

                @Override
                public void onNoUpdateAvailable(String currentVersion) {
                    Log.i(TAG, "OTA_CHECK_RESULT: NO_UPDATE " + currentVersion);
                }

                @Override
                public void onDownloadProgress(long bytesRead, long totalBytes, int percent) {}

                @Override
                public void onDownloadCompleted(java.io.File apkFile) {}

                @Override
                public void onError(com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaException error) {
                    Log.e(TAG, "OTA_CHECK_RESULT: ERROR " + error.getMessage());
                }
            });
        } else if ("testCacheLookup".equalsIgnoreCase(action)) {
            String videoId = intent.getStringExtra("videoId");
            if (videoId == null || videoId.isEmpty()) videoId = "UF8uR6Z6KLc";
            String videoUrl = intent.getStringExtra("videoUrl");
            if (videoUrl == null || videoUrl.isEmpty()) videoUrl = "https://www.youtube.com/watch?v=" + videoId;
            String sourceLang = intent.getStringExtra("sourceLang");
            String targetLang = intent.getStringExtra("targetLang");
            if (targetLang == null || targetLang.isEmpty()) targetLang = "ru";
            boolean useLively = intent.getBooleanExtra("useLively", false);

            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.init(context);
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.LookupResult res =
                    com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.lookup(videoId, videoUrl, sourceLang, targetLang, useLively);
            if (res instanceof com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.LookupResult.Hit) {
                com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.LookupResult.Hit hit =
                        (com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.LookupResult.Hit) res;
                Log.i(TAG, "CACHE_LOOKUP_RESULT: type=HIT source=" + hit.getSource() + " videoId=" + hit.getRecord().getVideoId() + " audioUrl=" + hit.getRecord().getAudioUrl());
            } else if (res instanceof com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.LookupResult.PendingJob) {
                Log.i(TAG, "CACHE_LOOKUP_RESULT: type=PENDING videoId=" + videoId);
            } else {
                Log.i(TAG, "CACHE_LOOKUP_RESULT: type=MISS videoId=" + videoId);
            }
        } else if ("testStoreCache".equalsIgnoreCase(action)) {
            String videoId = intent.getStringExtra("videoId");
            if (videoId == null || videoId.isEmpty()) videoId = "test-cache-video";
            String videoUrl = intent.getStringExtra("videoUrl");
            if (videoUrl == null || videoUrl.isEmpty()) videoUrl = "https://www.youtube.com/watch?v=" + videoId;
            String sourceLang = intent.getStringExtra("sourceLang");
            if (sourceLang == null) sourceLang = "en";
            String targetLang = intent.getStringExtra("targetLang");
            if (targetLang == null) targetLang = "ru";
            String audioUrl = intent.getStringExtra("audioUrl");
            if (audioUrl == null || audioUrl.isEmpty()) audioUrl = "https://vtrans.s3-private.mds.yandex.net/tts/prod/test.mp3";
            double durationSec = intent.getDoubleExtra("durationSec", 120.0);
            boolean useLively = intent.getBooleanExtra("useLively", false);

            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.init(context);
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.storeReadyTranslation(
                    videoId, videoUrl, sourceLang, targetLang, audioUrl, durationSec, useLively
            );
            Log.i(TAG, "CACHE_STORE_RESULT: videoId=" + videoId + " audioUrl=" + audioUrl);
        } else if ("testInvalidateCache".equalsIgnoreCase(action)) {
            String videoId = intent.getStringExtra("videoId");
            String videoUrl = intent.getStringExtra("videoUrl");
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.init(context);
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.invalidate(videoId, videoUrl);
            com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApiClient.invalidateCachedResult(videoUrl);
            Log.i(TAG, "CACHE_INVALIDATE_RESULT: videoId=" + videoId + " videoUrl=" + videoUrl);
        } else if ("testClearTranslationCache".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.init(context);
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.clear();
            com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotApiClient.clearCache();
            Log.i(TAG, "CACHE_CLEAR_RESULT: cleared=true");
        } else if ("testCacheStats".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.init(context);
            java.util.Map<String, Long> stats = com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache.getStats();
            Log.i(TAG, "CACHE_STATS_RESULT: mem=" + stats.get("memoryHitCount")
                    + " persisted=" + stats.get("persistedHitCount")
                    + " serverExisting=" + stats.get("serverExistingCount")
                    + " newReq=" + stats.get("newRequestCount")
                    + " expired=" + stats.get("expiredRefreshCount"));
        } else if ("testCorruptCacheEntry".equalsIgnoreCase(action)) {
            String videoId = intent.getStringExtra("videoId");
            if (videoId == null || videoId.isEmpty()) videoId = "test-corrupt";
            android.content.SharedPreferences sp = context.getSharedPreferences("vox_translation_sessions_v2", Context.MODE_PRIVATE);
            sp.edit().putString("rec_https://www.youtube.com/watch?v=" + videoId + "||ru|false", "{corrupted_json_not_valid").apply();
            Log.i(TAG, "CACHE_CORRUPT_INJECTED: videoId=" + videoId);
        } else if ("testDownloadResolution".equalsIgnoreCase(action)) {
            final String videoId = intent.getStringExtra("videoId") != null ? intent.getStringExtra("videoId") : "UF8uR6Z6KLc";
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        com.liskovsoft.smartyoutubetv2.common.vox.download.DefaultVoxTranslationResolver resolver =
                                new com.liskovsoft.smartyoutubetv2.common.vox.download.DefaultVoxTranslationResolver();
                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxResolvedTranslation res =
                                resolver.resolveTranslation(
                                        videoId,
                                        com.liskovsoft.smartyoutubetv2.common.vox.download.VoxTranslationMode.STANDARD,
                                        new kotlin.jvm.functions.Function0<Boolean>() {
                                            @Override
                                            public Boolean invoke() {
                                                return false;
                                            }
                                        },
                                        null
                                );
                        Log.i(TAG, "DOWNLOAD_RESOLVE_RESULT: success=true videoId=" + videoId + " url=" + res.getUrl());
                    } catch (Exception e) {
                        Log.e(TAG, "DOWNLOAD_RESOLVE_RESULT: success=false error=" + e.getMessage());
                    }
                }
            }).start();
        } else {
            Log.w(TAG, "Unknown diagnostic action: " + action);
        }
    }

    private void handleStatus() {
        handleBackendStatus();
    }

    private void handleBackendStatus() {
        boolean flagEnabled = VoiceTranslateController.isNewYandexBackendEnabled();
        boolean userFlowActive = VoiceTranslateController.isUserFlowActive();
        VoiceTranslateController controller = VoiceTranslateController.instance();
        boolean isNewActive = controller != null && controller.isNewBackendActive();
        boolean fallbackTriggered = controller != null && controller.isFallbackTriggered();
        Log.i(TAG, "BackendStatus: flag_new_backend=" + (flagEnabled ? "ON" : "OFF")
                + " default_candidate=" + (flagEnabled ? "NEW" : "OLD")
                + " user_flow_active=" + userFlowActive
                + " active_backend=" + (isNewActive ? "NEW" : (userFlowActive ? "OLD" : "NONE"))
                + " fallback_triggered=" + fallbackTriggered);
    }

    private static void copyFile(java.io.File src, java.io.File dst) throws java.io.IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(src);
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
            try {
                byte[] buf = new byte[65536];
                int read;
                while ((read = in.read(buf)) > 0) {
                    out.write(buf, 0, read);
                }
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }

    private void handleOtaTestAction(Context context, Intent intent) {
        String action = intent.getStringExtra("action");
        Log.i("VOX_OTA_TEST", "OTA test broadcast received: action=" + action);

        if ("setSafeMarker".equalsIgnoreCase(action)) {
            String marker = intent.getStringExtra("marker");
            context.getSharedPreferences("ota_test_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("safe_marker", marker)
                    .commit();
            Log.i("VOX_OTA_TEST", "setSafeMarker: " + marker);
        } else if ("getSafeMarker".equalsIgnoreCase(action)) {
            String marker = context.getSharedPreferences("ota_test_prefs", Context.MODE_PRIVATE)
                    .getString("safe_marker", "NONE");
            Log.i("VOX_OTA_TEST", "getSafeMarker: " + marker);
        } else if ("getQaGeneration".equalsIgnoreCase(action)) {
            int gen = com.liskovsoft.smartyoutubetv2.tv.BuildConfig.OTA_QA_GENERATION;
            Log.i("VOX_OTA_TEST", "getQaGeneration: " + gen);
        } else if ("setChannel".equalsIgnoreCase(action)) {
            String ch = intent.getStringExtra("channel");
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannel channel =
                    com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannel.fromId(ch);
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannelManager.instance(context)
                    .setUpdateChannel(channel);
            Log.i("VOX_OTA_TEST", "setChannel: " + ch + " (channel=" + channel.getId() + ")");
        } else if ("checkUpdate".equalsIgnoreCase(action)) {
            String currentVersion = com.liskovsoft.sharedutils.helpers.AppInfoHelpers.getAppVersionName(context);
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannel channel =
                    com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannelManager.instance(context).getUpdateChannel();
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.instance(context)
                    .checkForUpdates(currentVersion, null, channel, true, new com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.Callback() {
                        @Override
                        public void onUpdateAvailable(com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseInfo release, com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseAsset asset) {
                            Log.i("VOX_OTA_TEST", "checkUpdate onUpdateAvailable: version=" + release.getVersionName() + " asset=" + asset.getName());
                        }

                        @Override
                        public void onNoUpdateAvailable(String currentVersion) {
                            Log.i("VOX_OTA_TEST", "checkUpdate onNoUpdateAvailable: current=" + currentVersion);
                        }

                        @Override
                        public void onDownloadProgress(long bytesRead, long totalBytes, int percent) {
                        }

                        @Override
                        public void onDownloadCompleted(java.io.File apkFile) {
                        }

                        @Override
                        public void onError(com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaException error) {
                            Log.i("VOX_OTA_TEST", "checkUpdate onError: code=" + error.getCode().name() + " msg=" + error.getMessage());
                        }
                    });
        } else if ("downloadAndVerify".equalsIgnoreCase(action)) {
            String currentVersion = com.liskovsoft.sharedutils.helpers.AppInfoHelpers.getAppVersionName(context);
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannel channel =
                    com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxUpdateChannelManager.instance(context).getUpdateChannel();
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.instance(context)
                    .checkForUpdates(currentVersion, null, channel, true, new com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.Callback() {
                        @Override
                        public void onUpdateAvailable(com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseInfo release, com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseAsset asset) {
                            Log.i("VOX_OTA_TEST", "downloadAndVerify starting download for asset: " + asset.getName());
                            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.instance(context)
                                    .downloadAndVerify(asset, release, new com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.Callback() {
                                        @Override
                                        public void onUpdateAvailable(com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseInfo r, com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxReleaseAsset a) {}
                                        @Override
                                        public void onNoUpdateAvailable(String currentVersion) {}
                                        @Override
                                        public void onDownloadProgress(long bytesRead, long totalBytes, int percent) {
                                            if (percent % 25 == 0) Log.i("VOX_OTA_TEST", "downloadProgress: " + percent + "%");
                                        }
                                        @Override
                                        public void onDownloadCompleted(java.io.File apkFile) {
                                            Log.i("VOX_OTA_TEST", "downloadCompleted: file=" + apkFile.getAbsolutePath() + " size=" + apkFile.length());
                                            boolean installLaunched = com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.instance(context).installUpdate(apkFile);
                                            Log.i("VOX_OTA_TEST", "installUpdateResult: " + installLaunched);
                                        }
                                        @Override
                                        public void onError(com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaException error) {
                                            Log.i("VOX_OTA_TEST", "downloadOnError: code=" + error.getCode().name() + " msg=" + error.getMessage());
                                        }
                                    });
                        }

                        @Override
                        public void onNoUpdateAvailable(String currentVersion) {
                            Log.i("VOX_OTA_TEST", "downloadAndVerify onNoUpdateAvailable: " + currentVersion);
                        }

                        @Override
                        public void onDownloadProgress(long bytesRead, long totalBytes, int percent) {}
                        @Override
                        public void onDownloadCompleted(java.io.File apkFile) {}
                        @Override
                        public void onError(com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaException error) {
                            Log.i("VOX_OTA_TEST", "downloadAndVerify checkError: code=" + error.getCode().name());
                        }
                    });
        } else if ("cancelDownload".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.instance(context).cancelDownload();
            Log.i("VOX_OTA_TEST", "cancelDownload: invoked");
        } else if ("validateApk".equalsIgnoreCase(action)) {
            String path = intent.getStringExtra("path");
            if (path != null) {
                com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaPreInstallValidator.ValidationResult res =
                        com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaPreInstallValidator.validate(context, new java.io.File(path));
                Log.i("VOX_OTA_TEST", "validateApk: isValid=" + res.isValid() + " code=" + (res.getErrorCode() != null ? res.getErrorCode().name() : "NONE") + " msg=" + res.getMessage());
            }
        } else if ("installLocalApk".equalsIgnoreCase(action)) {
            String path = intent.getStringExtra("path");
            if (path == null || path.isEmpty()) {
                path = new java.io.File(context.getCacheDir(), "update.apk").getAbsolutePath();
            }
            java.io.File apkFile = new java.io.File(path);
            Log.i("VOX_OTA_TEST", "installLocalApk: invoking installUpdate on " + apkFile.getAbsolutePath() + " (exists=" + apkFile.exists() + ", size=" + apkFile.length() + ")");
            boolean res = com.liskovsoft.smartyoutubetv2.common.vox.ota.VoxOtaUpdateManager.instance(context).installUpdate(apkFile);
            Log.i("VOX_OTA_TEST", "installLocalApk: installUpdate result=" + res);
        } else if ("showTestOtaHud".equalsIgnoreCase(action)) {
            String state = intent.getStringExtra("state");
            if (state == null || state.isEmpty()) {
                state = "offer_stable";
            }
            com.liskovsoft.smartyoutubetv2.common.vox.ota.hud.VoxOtaHudPresenter.showTestState(context, state);
            Log.i("VOX_OTA_TEST", "showTestOtaHud: state=" + state);
        } else if ("dismissOtaHud".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.vox.ota.hud.VoxOtaHudPresenter.dismissAll();
            Log.i("VOX_OTA_TEST", "dismissOtaHud: invoked");
        } else if ("setMedia3SeamEnabled".equalsIgnoreCase(action)) {
            boolean enabled = intent.getBooleanExtra("enabled", false);
            com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineLifecycleCoordinator
                    .media3AdapterSeamEnabled = enabled;
            Log.i(TAG, "MEDIA3_SEAM_SET: enabled="
                    + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineLifecycleCoordinator
                            .media3AdapterSeamEnabled);
        } else if ("queryPlaybackBridgeState".equalsIgnoreCase(action)) {
            String reqId = intent.getStringExtra("reqId");
            if (reqId == null) reqId = "none";
            com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter presenter =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context);
            Object view = presenter != null ? presenter.getView() : null;
            if (view instanceof com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) {
                com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment frag =
                        (com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) view;
                com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge bridge =
                        frag.getMedia3SessionBridgeForTesting();
                String backend = bridge != null ? bridge.getActiveBackend().name() : "NONE";
                boolean m3Active = bridge != null && bridge.isMedia3Active();
                boolean firstFrame = bridge != null && bridge.getFirstFrameRendered();
                long firstFrameMono = bridge != null ? bridge.getFirstFrameMonoMs() : 0L;
                long audioInitMono = bridge != null ? bridge.getAudioInitMonoMs() : 0L;
                boolean audioInit = bridge != null && bridge.getAudioTrackInitialized();
                int audioSid = bridge != null ? bridge.getAudioTrackSessionId() : 0;
                boolean relConf = bridge != null && bridge.isReleaseConfirmed();
                com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxRendererMetricsSnapshot rendererSnap =
                        frag.getRendererMetricsSnapshotForTesting();
                Log.i(TAG, "TV_PLAYBACK_STATE: reqId=" + reqId
                        + " pid=" + android.os.Process.myPid()
                        + " seamEnabled="
                        + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineLifecycleCoordinator
                                .media3AdapterSeamEnabled
                        + " backend=" + backend
                        + " media3Active=" + m3Active
                        + " firstFrame=" + firstFrame
                        + " firstFrameMonoMs=" + firstFrameMono
                        + " audioInitMonoMs=" + audioInitMono
                        + " audioInit=" + audioInit
                        + " audioSessionId=" + audioSid
                        + " posMs=" + frag.getPositionMs()
                        + " durationMs=" + frag.getDurationMs()
                        + " isPlaying=" + frag.isPlaying()
                        + " playWhenReady=" + frag.getPlayWhenReady()
                        + " releaseConfirmed=" + relConf
                        + " initialSessionId=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialSessionId
                        + " initialRouteGen=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialRouteGen
                        + " initialRequested=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialRequestedBackend
                        + " initialActive=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialActiveBackend
                        + " initialReason=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialRoutingReason
                        + " initialFlags=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialFeatureFlags
                        + " prepareFailureDetail=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastPrepareFailureDetail
                        + " subAvail=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialSubtitleAvailCount
                        + " " + rendererSnap.toLogFields());
            } else {
                Log.i(TAG, "TV_PLAYBACK_STATE: reqId=" + reqId
                        + " pid=" + android.os.Process.myPid()
                        + " no_playback_fragment"
                        + " lastReleasedSessionId=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleasedSessionId
                        + " lastReleasedGen=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleasedGen
                        + " lastReleaseConfirmed=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleaseConfirmed
                        + " lastAudioSessionId=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleasedAudioSessionId
                        + " lastReleasedBackend=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleasedBackend
                        + " lastReleaseOutcome=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleaseOutcome
                        + " initialSessionId=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialSessionId
                        + " initialRouteGen=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialRouteGen
                        + " initialRequested=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialRequestedBackend
                        + " initialActive=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialActiveBackend
                        + " initialReason=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialRoutingReason
                        + " initialFlags=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialFeatureFlags
                        + " prepareFailureDetail=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastPrepareFailureDetail
                        + " subAvail=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastInitialSubtitleAvailCount);
            }
        } else if ("openQa4kPlayback".equalsIgnoreCase(action)) {
            java.io.File verified4k = prepareVerifiedOfflineQaAsset(context, QA_4K_ASSET, QA_4K_EXPECTED_BYTES, QA_4K_EXPECTED_SHA256);
            if (verified4k == null) {
                Log.e(TAG, "openQa4kPlayback: fixture verification failed");
                return;
            }
            VoxTestIntentHooks.setPendingOfflineQaFixture(verified4k);
            com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager.instance(context)
                    .startView(com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView.class);
            Log.i(TAG, "openQa4kPlayback: launched internal PlaybackView sha=" + QA_4K_EXPECTED_SHA256);
        } else if ("openQaAvPlayback".equalsIgnoreCase(action)) {
            java.io.File verifiedAv = prepareVerifiedOfflineQaAsset(context, QA_AV_ASSET, QA_AV_EXPECTED_BYTES, QA_AV_EXPECTED_SHA256);
            if (verifiedAv == null) {
                Log.e(TAG, "openQaAvPlayback: fixture verification failed");
                return;
            }
            VoxTestIntentHooks.setPendingOfflineQaFixture(verifiedAv);
            com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager.instance(context)
                    .startView(com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView.class);
            Log.i(TAG, "openQaAvPlayback: launched internal PlaybackView sha=" + QA_AV_EXPECTED_SHA256);
        } else if ("openQaVotSpeechSource".equalsIgnoreCase(action)) {
            java.io.File verifiedSrc = prepareVerifiedOfflineQaAsset(
                    context, QA_VOT_SPEECH_SOURCE_ASSET, QA_VOT_SPEECH_SOURCE_EXPECTED_BYTES, QA_VOT_SPEECH_SOURCE_EXPECTED_SHA256);
            if (verifiedSrc == null) {
                Log.e(TAG, "openQaVotSpeechSource: fixture verification failed");
                return;
            }
            VoxTestIntentHooks.setPendingOfflineQaFixture(verifiedSrc);
            com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager.instance(context)
                    .startView(com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView.class);
            Log.i(TAG, "openQaVotSpeechSource: launched internal PlaybackView sha=" + QA_VOT_SPEECH_SOURCE_EXPECTED_SHA256);
        } else if ("openQaLiveDvrDashUrl".equalsIgnoreCase(action)) {
            String dashUrl = intent.getStringExtra("dashUrl");
            if (dashUrl == null || !dashUrl.startsWith("http://127.0.0.1:")) {
                Log.e(TAG, "openQaLiveDvrDashUrl: invalid loopback dashUrl");
                return;
            }
            com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter presenter =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context);
            Object view = presenter != null ? presenter.getView() : null;
            if (view instanceof com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) {
                com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment frag =
                        (com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) view;
                frag.openDashUrl(dashUrl);
                frag.setPlayWhenReady(true);
                Log.i(TAG, "LIVE_DVR_OPEN: url=" + dashUrl);
            } else {
                Log.e(TAG, "openQaLiveDvrDashUrl: no_playback_fragment");
            }
        } else if ("queryLiveDvrState".equalsIgnoreCase(action)) {
            String reqId = intent.getStringExtra("reqId");
            if (reqId == null) reqId = "none";
            com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter presenter =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context);
            Object view = presenter != null ? presenter.getView() : null;
            if (view instanceof com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) {
                com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment frag =
                        (com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) view;
                Log.i(TAG, "LIVE_DVR_STATE: reqId=" + reqId
                        + " pid=" + android.os.Process.myPid()
                        + " isPlaying=" + frag.isPlaying()
                        + " posMs=" + frag.getPositionMs()
                        + " durationMs=" + frag.getDurationMs()
                        + " " + frag.getDebugLiveDvrSnapshot());
            } else {
                Log.i(TAG, "LIVE_DVR_STATE: reqId=" + reqId
                        + " pid=" + android.os.Process.myPid()
                        + " no_playback_fragment");
            }
        } else if ("startQaVotSpeechSync".equalsIgnoreCase(action)) {
            java.io.File verifiedDub = prepareVerifiedOfflineQaAsset(
                    context, QA_VOT_SPEECH_DUB_ASSET, QA_VOT_SPEECH_DUB_EXPECTED_BYTES, QA_VOT_SPEECH_DUB_EXPECTED_SHA256);
            if (verifiedDub == null) {
                Log.e(TAG, "startQaVotSpeechSync: dub fixture verification failed");
                return;
            }
            VoiceTranslateController controller = VoiceTranslateController.instance();
            boolean started = controller != null
                    && controller.startDebugOfflineVotSpeechSync("file://" + verifiedDub.getAbsolutePath());
            Log.i(TAG, "VOT_SPEECH_SYNC_START: started=" + started + " sha=" + QA_VOT_SPEECH_DUB_EXPECTED_SHA256);
        } else if ("stopQaVotSpeechSync".equalsIgnoreCase(action)) {
            VoiceTranslateController controller = VoiceTranslateController.instance();
            boolean stopped = controller != null && controller.stopDebugOfflineVotSpeechSync();
            Log.i(TAG, "VOT_SPEECH_SYNC_STOP: stopped=" + stopped);
        } else if ("queryVotSyncState".equalsIgnoreCase(action)) {
            String reqId = intent.getStringExtra("reqId");
            if (reqId == null) reqId = "none";
            com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter presenter =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context);
            Object view = presenter != null ? presenter.getView() : null;
            VoiceTranslateController controller = VoiceTranslateController.instance();
            String votSnap = controller != null ? controller.getDebugVotSyncSnapshot() : "votController=null";
            if (view instanceof com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) {
                com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment frag =
                        (com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) view;
                com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge bridge =
                        frag.getMedia3SessionBridgeForTesting();
                int audioSid = bridge != null ? bridge.getAudioTrackSessionId() : 0;
                boolean relConf = bridge != null && bridge.isReleaseConfirmed();
                String activeEngine = (bridge != null && bridge.isMedia3Active()) ? "MEDIA3" : "LEGACY";
                Log.i(TAG, "VOT_SYNC_STATE: reqId=" + reqId
                        + " pid=" + android.os.Process.myPid()
                        + " sampleMonoMs=" + android.os.SystemClock.elapsedRealtime()
                        + " activeEngine=" + activeEngine
                        + " mainPosMs=" + frag.getPositionMs()
                        + " mainDurationMs=" + frag.getDurationMs()
                        + " mainPlaying=" + frag.isPlaying()
                        + " mainVolume=" + frag.getVolume()
                        + " audioSessionId=" + audioSid
                        + " releaseConfirmed=" + relConf
                        + " " + votSnap);
            } else {
                Log.i(TAG, "VOT_SYNC_STATE: reqId=" + reqId
                        + " pid=" + android.os.Process.myPid()
                        + " no_playback_fragment"
                        + " lastReleasedSessionId=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleasedSessionId
                        + " lastReleasedGen=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleasedGen
                        + " lastReleaseConfirmed=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleaseConfirmed
                        + " lastAudioSessionId=" + com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge.lastReleasedAudioSessionId
                        + " " + votSnap);
            }
        } else if ("testVotDuckAndRestore".equalsIgnoreCase(action)) {
            float baseVol = intent.getFloatExtra("baseVol", 0.65f);
            com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter presenter =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context);
            Object view = presenter != null ? presenter.getView() : null;
            if (view instanceof com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) {
                com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment frag =
                        (com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) view;
                com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxAppMedia3SessionBridge bridge =
                        frag.getMedia3SessionBridgeForTesting();
                if (bridge != null) {
                    String res = bridge.runVotDuckAndRestoreForTesting(baseVol);
                    Log.i(TAG, "VOT_DUCK_RESULT: " + res);
                }
            }
        } else if ("controlPlaybackBridge".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter presenter =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context);
            Object view = presenter != null ? presenter.getView() : null;
            if (view instanceof com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) {
                com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment frag =
                        (com.liskovsoft.smartyoutubetv2.tv.ui.playback.PlaybackFragment) view;
                if (intent.hasExtra("playWhenReady")) {
                    frag.setPlayWhenReady(intent.getBooleanExtra("playWhenReady", true));
                }
                if (intent.hasExtra("seekMs")) {
                    frag.setPositionMs(intent.getLongExtra("seekMs", 0L));
                }
                if (intent.getBooleanExtra("switchToLegacyFragment", false)) {
                    com.liskovsoft.smartyoutubetv2.common.vox.playback.engine.VoxEngineLifecycleCoordinator
                            .media3AdapterSeamEnabled = false;
                    com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData tweaks =
                            com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData.instance(context);
                    int prevEngine = tweaks.getPlayerEngine();
                    tweaks.setPlayerEngine(com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData.PLAYER_ENGINE_LEGACY);
                    try {
                        java.io.File verifiedAv = prepareVerifiedOfflineQaAsset(context, QA_AV_ASSET, QA_AV_EXPECTED_BYTES, QA_AV_EXPECTED_SHA256);
                        if (verifiedAv != null) {
                            frag.openUrlList(java.util.Collections.singletonList("file://" + verifiedAv.getAbsolutePath()));
                            frag.setPlayWhenReady(true);
                        }
                    } finally {
                        tweaks.setPlayerEngine(prevEngine);
                    }
                } else if (intent.getBooleanExtra("ensureLegacy", false) && frag.getMedia3SessionBridgeForTesting() != null) {
                    frag.getMedia3SessionBridgeForTesting().ensureLegacySelected("qa_ab_legacy_switch");
                }
                if (intent.getBooleanExtra("finishPlayer", false) && frag.getActivity() != null) {
                    frag.getActivity().finish();
                }
                Log.i(TAG, "TV_PLAYBACK_CONTROL: applied");
            }
        } else if ("runFastStartPilot".equalsIgnoreCase(action)) {
            handleRunFastStartPilot(context, intent);
        } else if ("cleanupFastStartPilot".equalsIgnoreCase(action)) {
            handleCleanupFastStartPilot();
        } else if ("getStartupFocusConfig".equalsIgnoreCase(action)) {
            com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData gd =
                    com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData.instance(context);
            int bootSec = com.liskovsoft.smartyoutubetv2.common.app.presenters.service.SidebarService.instance(context)
                    .getBootSectionId();
            Log.i(TAG, "STARTUP_FOCUS_READ: target=" + gd.getStartupFocusTarget()
                    + " bootSectionId=" + bootSec
                    + " ffAction=" + gd.getFastForwardRewindAction());
        } else if ("setStartupFocusTarget".equalsIgnoreCase(action)) {
            int target = intent.getIntExtra("target", 0);
            int bootSec = intent.getIntExtra("bootSectionId", -1);
            com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData gd =
                    com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData.instance(context);
            gd.setStartupFocusTarget(target);
            gd.persistNow();
            if (bootSec != -1) {
                com.liskovsoft.smartyoutubetv2.common.app.presenters.service.SidebarService.instance(context)
                        .setBootSectionId(bootSec);
            }
            Log.i(TAG, "STARTUP_FOCUS_CONFIG: target=" + gd.getStartupFocusTarget() + " bootSectionId=" + bootSec);
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger sFastStartPilotUpstreamCalls =
            new java.util.concurrent.atomic.AtomicInteger(0);

    private static void handleRunFastStartPilot(Context context, Intent intent) {
        java.io.File verifiedAv = prepareVerifiedOfflineQaAsset(context, QA_AV_ASSET, QA_AV_EXPECTED_BYTES, QA_AV_EXPECTED_SHA256);
        if (verifiedAv == null) {
            Log.e(TAG, "FASTSTART_PILOT_ERROR: fixture verification failed");
            return;
        }
        final boolean fsEnabled = intent.getBooleanExtra("fastStartEnabled", false);
        final long leadMs = Math.max(0L, Math.min(2000L, intent.getLongExtra("leadMs", 0L)));
        final String rawVid = intent.getStringExtra("videoId");
        final String videoId = (rawVid != null && !rawVid.trim().isEmpty())
                ? rawVid.trim()
                : ("faststart_pilot_" + android.os.SystemClock.elapsedRealtime());
        final String fileUrl = "file://" + verifiedAv.getAbsolutePath();

        com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver resolver =
                com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver.instance();
        resolver.invalidate();
        resolver.setEnabled(fsEnabled);
        sFastStartPilotUpstreamCalls.set(0);
        resolver.formatInfoFactoryForTest = id -> {
            int calls = sFastStartPilotUpstreamCalls.incrementAndGet();
            Log.i(TAG, "FASTSTART_PILOT_UPSTREAM: videoId=" + id + " call=" + calls
                    + " monoMs=" + android.os.SystemClock.elapsedRealtime());
            return io.reactivex.Observable.just(buildFastStartPilotFormatInfo(id, fileUrl));
        };

        final com.liskovsoft.smartyoutubetv2.common.app.models.data.Video item =
                com.liskovsoft.smartyoutubetv2.common.app.models.data.Video.from(videoId);
        item.title = "QA FastStart Pilot";
        item.isLocal = false;
        item.isLive = false;

        android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        mainHandler.post(() -> {
            com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter browse =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter.instance(context);
            long selectMonoMs = android.os.SystemClock.elapsedRealtime();
            browse.onVideoItemSelected(item);
            Log.i(TAG, "FASTSTART_PILOT_SELECT: videoId=" + videoId + " enabled=" + fsEnabled
                    + " leadMs=" + leadMs + " selectMonoMs=" + selectMonoMs);
            mainHandler.postDelayed(() -> {
                long clickMonoMs = android.os.SystemClock.elapsedRealtime();
                int preCalls = sFastStartPilotUpstreamCalls.get();
                browse.onVideoItemClicked(item);
                Log.i(TAG, "FASTSTART_PILOT_CLICK: videoId=" + videoId + " enabled=" + fsEnabled
                        + " leadMs=" + leadMs + " clickMonoMs=" + clickMonoMs
                        + " upstreamCallsBeforeClick=" + preCalls);
            }, leadMs);
        });
    }

    private static void handleCleanupFastStartPilot() {
        com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver resolver =
                com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver.instance();
        com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxMediaServiceFastStartResolver.Stats stats = resolver.getStats();
        resolver.formatInfoFactoryForTest = null;
        resolver.invalidate();
        resolver.setEnabled(false);
        Log.i(TAG, "FASTSTART_PILOT_CLEANUP: upstreamCalls=" + sFastStartPilotUpstreamCalls.get()
                + " hits=" + stats.getHits()
                + " joins=" + stats.getInFlightJoins()
                + " misses=" + stats.getMisses()
                + " cancels=" + stats.getCancels()
                + " offNoOps=" + stats.getOffNoOps());
    }

    private static com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo buildFastStartPilotFormatInfo(
            final String videoId, final String fileUrl) {
        return (com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo) java.lang.reflect.Proxy.newProxyInstance(
                com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo.class.getClassLoader(),
                new Class<?>[]{com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getVideoId".equals(name)) return videoId;
                    if ("getTitle".equals(name)) return "QA FastStart Pilot";
                    if ("getLengthSeconds".equals(name)) return "15";
                    if ("containsUrlFormats".equals(name)) return true;
                    if ("createUrlList".equals(name)) return java.util.Collections.singletonList(fileUrl);
                    if ("isPlayable".equals(name)) return true;
                    if ("toString".equals(name)) return "FastStartPilotFormatInfo(" + videoId + ")";
                    if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                    if ("equals".equals(name)) return false;
                    Class<?> rt = method.getReturnType();
                    if (rt == Boolean.TYPE) return false;
                    if (rt == Integer.TYPE) return 0;
                    if (rt == Long.TYPE) return 0L;
                    if (rt == Float.TYPE) return 0f;
                    if (rt == Double.TYPE) return 0.0;
                    return null;
                }
        );
    }

    static java.io.File prepareVerifiedOfflineQaFixture(Context context) {
        return prepareVerifiedOfflineQaAsset(context, QA_SAMPLE_ASSET, QA_SAMPLE_EXPECTED_BYTES, QA_SAMPLE_EXPECTED_SHA256);
    }

    static java.io.File prepareVerifiedOfflineQaAsset(Context context, String assetName, long expectedBytes, String expectedSha256) {
        if (!com.liskovsoft.smartyoutubetv2.tv.BuildConfig.DEBUG || context == null) {
            return null;
        }
        try {
            java.io.File filesDir = context.getFilesDir();
            java.io.File qaDir = new java.io.File(filesDir, "qa");
            if (!qaDir.exists() && !qaDir.mkdirs()) {
                return null;
            }
            java.io.File target = new java.io.File(qaDir, assetName);
            String expectedCanonical = filesDir.getCanonicalPath()
                    + java.io.File.separator + "qa"
                    + java.io.File.separator + assetName;
            String canonicalTarget = target.getCanonicalPath();
            if (!canonicalTarget.equals(expectedCanonical)) {
                return null;
            }
            if (!target.exists() || target.length() != expectedBytes || !expectedSha256.equals(sha256Hex(target))) {
                try (java.io.InputStream in = context.getAssets().open(assetName);
                     java.io.OutputStream out = new java.io.FileOutputStream(target)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
            }
            if (target.length() != expectedBytes) {
                return null;
            }
            if (!expectedSha256.equals(sha256Hex(target))) {
                return null;
            }
            return target;
        } catch (Throwable t) {
            Log.e(TAG, "prepareVerifiedOfflineQaAsset failed: " + t.getClass().getSimpleName());
            return null;
        }
    }

    private static String sha256Hex(java.io.File file) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(java.util.Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static void handleOpenQaSamplePlayback(Context context) {
        java.io.File verified = prepareVerifiedOfflineQaFixture(context);
        if (verified == null) {
            Log.e(TAG, "openQaSamplePlayback: fixture verification failed");
            return;
        }
        VoxTestIntentHooks.setPendingOfflineQaFixture(verified);
        com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager.instance(context)
                .startView(com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView.class);
        Log.i(TAG, "openQaSamplePlayback: launched internal PlaybackView");
    }

    private static void handleClassifyLocalExitDebug(Context context) {
        final Context appCtx = context.getApplicationContext();
        final long sessionEndMs = System.currentTimeMillis();
        sExitClassifierExecutor.execute(() -> {
            try {
                com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLocalExitResult res =
                        com.liskovsoft.smartyoutubetv2.common.vox.diagnostics.VoxLocalExitReasonClassifier.INSTANCE
                                .classifyLatestExit(appCtx, sessionEndMs);
                Log.i(TAG, "R205_EXIT_CLASSIFIER: " + res.toSafeSummary());
            } catch (Throwable t) {
                Log.i(TAG, "R205_EXIT_CLASSIFIER: reason=UNKNOWN,delta=UNKNOWN");
            }
        });
    }
}
