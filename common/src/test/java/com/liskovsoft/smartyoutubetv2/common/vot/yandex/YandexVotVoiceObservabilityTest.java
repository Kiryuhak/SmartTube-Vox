/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

import com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationReusePolicy;
import com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationServerFirstPipeline;
import com.liskovsoft.smartyoutubetv2.common.vox.translation.VoxTranslationSessionCache;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Offline unit tests for VOX14-R197 safe debug-only voice observability
 * across FRESH, CACHE_L1, CACHE_L2, and BACKEND_LOOKUP paths with zero PII/URL leakage.
 */
public class YandexVotVoiceObservabilityTest {

    @After
    public void tearDown() {
        YandexVotLog.clearTestSink();
        YandexVotApiClient.clearTranslationCache();
    }

    @Test
    public void testFormat_absentVsStandardVsLivelyField10() {
        String absent = YandexVotVoiceObservability.format(
                true,
                (Boolean) null,
                YandexVotVoiceObservability.VoiceObservationPath.CACHE_L2
        );
        assertEquals(
                "VOT voice_obs: requestedLively=true serverField10Present=false receivedVoiceType=UNKNOWN path=CACHE_L2",
                absent
        );

        String standard = YandexVotVoiceObservability.format(
                true,
                Boolean.FALSE,
                YandexVotVoiceObservability.VoiceObservationPath.FRESH
        );
        assertEquals(
                "VOT voice_obs: requestedLively=true serverField10Present=true receivedVoiceType=STANDARD path=FRESH",
                standard
        );

        String lively = YandexVotVoiceObservability.format(
                true,
                Boolean.TRUE,
                YandexVotVoiceObservability.VoiceObservationPath.BACKEND_LOOKUP
        );
        assertEquals(
                "VOT voice_obs: requestedLively=true serverField10Present=true receivedVoiceType=LIVELY path=BACKEND_LOOKUP",
                lively
        );
    }

    @Test
    public void testEmit_routesToTestSinkAndContainsNoSecrets() {
        final List<String> obsLogs = new ArrayList<>();
        YandexVotLog.setTestSink((level, tag, msg) -> {
            if (msg != null && msg.startsWith(YandexVotVoiceObservability.LOG_PREFIX)) {
                obsLogs.add(msg);
            }
        });

        YandexVotVoiceObservability.emit(
                false,
                YandexVotState.VoiceType.STANDARD,
                YandexVotVoiceObservability.VoiceObservationPath.CACHE_L1
        );

        assertEquals(1, obsLogs.size());
        String line = obsLogs.get(0);
        assertTrue(line.contains("requestedLively=false"));
        assertTrue(line.contains("serverField10Present=true"));
        assertTrue(line.contains("receivedVoiceType=STANDARD"));
        assertTrue(line.contains("path=CACHE_L1"));
        assertFalse(line.contains("http"));
        assertFalse(line.contains("Bearer"));
    }

    @Test
    public void testAllPathsSupported_freshL1L2BackendLookup() {
        final List<String> obsLogs = new ArrayList<>();
        YandexVotLog.setTestSink((level, tag, msg) -> {
            if (msg != null && msg.startsWith(YandexVotVoiceObservability.LOG_PREFIX)) {
                obsLogs.add(msg);
            }
        });

        for (YandexVotVoiceObservability.VoiceObservationPath path : YandexVotVoiceObservability.VoiceObservationPath.values()) {
            YandexVotVoiceObservability.emit(true, Boolean.TRUE, path);
        }

        assertEquals(4, obsLogs.size());
        assertTrue(obsLogs.get(0).endsWith("path=FRESH"));
        assertTrue(obsLogs.get(1).endsWith("path=CACHE_L1"));
        assertTrue(obsLogs.get(2).endsWith("path=CACHE_L2"));
        assertTrue(obsLogs.get(3).endsWith("path=BACKEND_LOOKUP"));
    }

    @Test
    public void testPipelineLocalCacheHitEmitsCacheL1WithoutNetwork() {
        final List<String> obsLogs = new ArrayList<>();
        YandexVotLog.setTestSink((level, tag, msg) -> {
            if (msg != null && msg.startsWith(YandexVotVoiceObservability.LOG_PREFIX)) {
                obsLogs.add(msg);
            }
        });

        VoxTranslationServerFirstPipeline.LocalCacheProvider fakeLocalCache = new VoxTranslationServerFirstPipeline.LocalCacheProvider() {
            @Override
            public VoxTranslationSessionCache.LookupResult lookup(VoxTranslationServerFirstPipeline.TranslationRequest request) {
                VoxTranslationSessionCache.TranslationRecord rec = new VoxTranslationSessionCache.TranslationRecord(
                        request.getCacheKey(),
                        request.getVideoId(),
                        "en",
                        "ru",
                        "https://localhost.invalid/audio.mp3",
                        60.0,
                        true,
                        System.currentTimeMillis(),
                        System.currentTimeMillis(),
                        2
                );
                return new VoxTranslationSessionCache.LookupResult.Hit(rec, "L1");
            }

            @Override
            public void store(VoxTranslationServerFirstPipeline.TranslationRequest request, String audioUrl, double durationSec) {
            }
        };

        VoxTranslationServerFirstPipeline.ServerDatabaseService unusedServer = new VoxTranslationServerFirstPipeline.ServerDatabaseService() {
            @Override
            public VoxTranslationServerFirstPipeline.ServerLookupResponse queryExistingTranslation(String videoId, String sourceLang, String targetLang) {
                throw new AssertionError("Server lookup should not be called on L1 hit");
            }

            @Override
            public VoxTranslationServerFirstPipeline.ServerLookupResponse queryExistingTranslation(String videoId, String sourceLang, String targetLang, boolean useLiveVoices) {
                throw new AssertionError("Server lookup should not be called on L1 hit");
            }

            @Override
            public VoxTranslationServerFirstPipeline.ServerCreateResponse createTranslationJob(String videoId, String sourceLang, String targetLang) {
                throw new AssertionError("Server create should not be called on L1 hit");
            }

            @Override
            public VoxTranslationServerFirstPipeline.ServerCreateResponse createTranslationJob(String videoId, String sourceLang, String targetLang, boolean useLiveVoices) {
                throw new AssertionError("Server create should not be called on L1 hit");
            }

            @Override
            public VoxTranslationServerFirstPipeline.ServerRefreshResponse refreshSignedUrl(String videoId, String expiredAudioUrl) {
                throw new AssertionError("Server refresh should not be called on L1 hit");
            }
        };

        VoxTranslationServerFirstPipeline pipeline = new VoxTranslationServerFirstPipeline();
        VoxTranslationServerFirstPipeline.PipelineResult res = pipeline.execute(
                new VoxTranslationServerFirstPipeline.TranslationRequest(
                        "vid_l1", "https://localhost.invalid/watch?v=vid_l1", "en", "ru", true
                ),
                fakeLocalCache,
                unusedServer,
                0
        );

        assertTrue(res instanceof VoxTranslationServerFirstPipeline.PipelineResult.ImmediatePlayback);
        assertEquals(1, obsLogs.size());
        assertEquals(
                "VOT voice_obs: requestedLively=true serverField10Present=false receivedVoiceType=UNKNOWN path=CACHE_L1",
                obsLogs.get(0)
        );
    }

    @Test
    public void testPipelineServerReadyEmitsBackendLookupWithoutNetwork() {
        final List<String> obsLogs = new ArrayList<>();
        YandexVotLog.setTestSink((level, tag, msg) -> {
            if (msg != null && msg.startsWith(YandexVotVoiceObservability.LOG_PREFIX)) {
                obsLogs.add(msg);
            }
        });

        VoxTranslationServerFirstPipeline.LocalCacheProvider missCache = new VoxTranslationServerFirstPipeline.LocalCacheProvider() {
            @Override
            public VoxTranslationSessionCache.LookupResult lookup(VoxTranslationServerFirstPipeline.TranslationRequest request) {
                return VoxTranslationSessionCache.LookupResult.Miss.INSTANCE;
            }

            @Override
            public void store(VoxTranslationServerFirstPipeline.TranslationRequest request, String audioUrl, double durationSec) {
            }
        };

        VoxTranslationServerFirstPipeline.ServerDatabaseService fakeServer = new VoxTranslationServerFirstPipeline.ServerDatabaseService() {
            @Override
            public VoxTranslationServerFirstPipeline.ServerLookupResponse queryExistingTranslation(String videoId, String sourceLang, String targetLang) {
                return new VoxTranslationServerFirstPipeline.ServerLookupResponse.Ready(
                        "https://localhost.invalid/backend.mp3", 60.0, false, Boolean.FALSE
                );
            }

            @Override
            public VoxTranslationServerFirstPipeline.ServerLookupResponse queryExistingTranslation(String videoId, String sourceLang, String targetLang, boolean useLiveVoices) {
                return queryExistingTranslation(videoId, sourceLang, targetLang);
            }

            @Override
            public VoxTranslationServerFirstPipeline.ServerCreateResponse createTranslationJob(String videoId, String sourceLang, String targetLang) {
                throw new AssertionError("Should not create job on Ready lookup");
            }

            @Override
            public VoxTranslationServerFirstPipeline.ServerCreateResponse createTranslationJob(String videoId, String sourceLang, String targetLang, boolean useLiveVoices) {
                throw new AssertionError("Should not create job on Ready lookup");
            }

            @Override
            public VoxTranslationServerFirstPipeline.ServerRefreshResponse refreshSignedUrl(String videoId, String expiredAudioUrl) {
                throw new AssertionError("Should not refresh non-expired URL");
            }
        };

        VoxTranslationServerFirstPipeline pipeline = new VoxTranslationServerFirstPipeline();
        VoxTranslationServerFirstPipeline.PipelineResult res = pipeline.execute(
                new VoxTranslationServerFirstPipeline.TranslationRequest(
                        "vid_l2", "https://localhost.invalid/watch?v=vid_l2", "en", "ru", true
                ),
                missCache,
                fakeServer,
                0
        );

        assertTrue(res instanceof VoxTranslationServerFirstPipeline.PipelineResult.ImmediatePlayback);
        assertEquals(1, obsLogs.size());
        assertEquals(
                "VOT voice_obs: requestedLively=true serverField10Present=true receivedVoiceType=STANDARD path=BACKEND_LOOKUP",
                obsLogs.get(0)
        );
    }
}
