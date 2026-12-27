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
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemStoryboard;
import com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle;

import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import io.reactivex.Observable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Offline unit tests for VOX14-R197 typed audio source selection reasons,
 * multi-candidate precedence, zero-policy-regression parity, and safe logging.
 */
public class SourceSelectionReasonContractTest {

    @After
    public void tearDown() {
        YandexVotLog.clearTestSink();
    }

    @Test
    public void testNoFormatInfo_whenFormatInfoOrAdaptiveListNull() throws Exception {
        YandexVotAudioSourceSelectionResult nullInfo =
                YandexVotAudioSourceSelector.selectFromMediaItemFormatInfo(null);
        assertEquals(YandexVotAudioSourceSelectionReason.NO_FORMAT_INFO, nullInfo.getReason());
        assertNull(nullInfo.getSource());
        assertEquals(0, nullInfo.getTotalFormatsCount());
        assertEquals(0, nullInfo.getAudioCandidateCount());

        YandexVotAudioSourceSelectionResult nullList =
                YandexVotAudioSourceSelector.selectFromMediaItemFormatInfo(makeFormatInfo("v1", null));
        assertEquals(YandexVotAudioSourceSelectionReason.NO_FORMAT_INFO, nullList.getReason());
        assertNull(nullList.getSource());

        SmartTubeYandexVotAudioSourceProvider provider =
                new SmartTubeYandexVotAudioSourceProvider((vid, url) -> null);
        YandexVotAudioSourceSelectionResult providerResult =
                provider.getAudioSourceResult("v1", "https://localhost.invalid/watch?v=v1");
        assertEquals(YandexVotAudioSourceSelectionReason.NO_FORMAT_INFO, providerResult.getReason());
        assertNull(provider.getAudioSource("v1", "https://localhost.invalid/watch?v=v1"));
    }

    @Test
    public void testNoAudioCandidate_emptyAndVideoOnlyFormats() {
        YandexVotAudioSourceSelectionResult emptyRes =
                YandexVotAudioSourceSelector.selectFromMediaItemFormatInfo(
                        makeFormatInfo("v2", Collections.emptyList())
                );
        assertEquals(YandexVotAudioSourceSelectionReason.NO_AUDIO_CANDIDATE, emptyRes.getReason());
        assertEquals(0, emptyRes.getTotalFormatsCount());
        assertEquals(0, emptyRes.getAudioCandidateCount());

        MediaFormat videoOnly = makeFormat(
                "https://localhost.invalid/video", "video/mp4", "137", "2000000",
                MediaFormat.FORMAT_TYPE_DASH, false, "en", "main"
        );
        YandexVotAudioSourceSelectionResult videoOnlyRes =
                YandexVotAudioSourceSelector.selectFromMediaItemFormatInfo(
                        makeFormatInfo("v2", Collections.singletonList(videoOnly))
                );
        assertEquals(YandexVotAudioSourceSelectionReason.NO_AUDIO_CANDIDATE, videoOnlyRes.getReason());
        assertEquals(1, videoOnlyRes.getTotalFormatsCount());
        assertEquals(0, videoOnlyRes.getAudioCandidateCount());
    }

    @Test
    public void testSabrOtfMissingUrlAndUnsupportedCodecReasons() {
        MediaFormat sabr = makeFormat(
                "https://localhost.invalid/sabr", "audio/webm", "251", "128000",
                MediaFormat.FORMAT_TYPE_SABR, false, "en", "original"
        );
        YandexVotAudioSourceSelectionResult sabrRes =
                YandexVotAudioSourceSelector.selectFromMediaFormats("v3", Collections.singletonList(sabr));
        assertEquals(YandexVotAudioSourceSelectionReason.SABR_UNSUPPORTED, sabrRes.getReason());
        assertEquals(1, sabrRes.getAudioCandidateCount());

        MediaFormat otf = makeFormat(
                "https://localhost.invalid/otf", "audio/mp4", "140", "128000",
                MediaFormat.FORMAT_TYPE_DASH, true, "en", "original"
        );
        YandexVotAudioSourceSelectionResult otfRes =
                YandexVotAudioSourceSelector.selectFromMediaFormats("v3", Collections.singletonList(otf));
        assertEquals(YandexVotAudioSourceSelectionReason.OTF_UNSUPPORTED, otfRes.getReason());

        MediaFormat missingUrl = makeFormat(
                "   ", "audio/webm", "251", "128000",
                MediaFormat.FORMAT_TYPE_DASH, false, "en", "original"
        );
        YandexVotAudioSourceSelectionResult missingRes =
                YandexVotAudioSourceSelector.selectFromMediaFormats("v3", Collections.singletonList(missingUrl));
        assertEquals(YandexVotAudioSourceSelectionReason.MISSING_URL, missingRes.getReason());
        assertEquals(1, missingRes.getAudioCandidateCount());

        MediaFormat ac3 = makeFormat(
                "https://localhost.invalid/ac3", "audio/ac3", "328", "384000",
                MediaFormat.FORMAT_TYPE_DASH, false, "en", "original"
        );
        YandexVotAudioSourceSelectionResult codecRes =
                YandexVotAudioSourceSelector.selectFromMediaFormats("v3", Collections.singletonList(ac3));
        assertEquals(YandexVotAudioSourceSelectionReason.UNSUPPORTED_CODEC, codecRes.getReason());
    }

    @Test
    public void testMultiCandidatePrecedence_andSelectedOverridesRejections() {
        MediaFormat video = makeFormat(
                "https://localhost.invalid/v", "video/mp4", "137", "1500000",
                MediaFormat.FORMAT_TYPE_DASH, false, "en", "main"
        );
        MediaFormat ac3 = makeFormat(
                "https://localhost.invalid/ac3", "audio/ac3", "328", "384000",
                MediaFormat.FORMAT_TYPE_DASH, false, "en", "original"
        );
        MediaFormat sabr = makeFormat(
                "https://localhost.invalid/sabr", "audio/webm", "251", "128000",
                MediaFormat.FORMAT_TYPE_SABR, false, "en", "original"
        );

        YandexVotAudioSourceSelectionResult mixedRejected =
                YandexVotAudioSourceSelector.selectFromMediaFormats("v4", Arrays.asList(video, ac3, sabr));
        assertEquals(YandexVotAudioSourceSelectionReason.SABR_UNSUPPORTED, mixedRejected.getReason());
        assertEquals(3, mixedRejected.getTotalFormatsCount());
        assertEquals(2, mixedRejected.getAudioCandidateCount());

        MediaFormat validOpus = makeFormat(
                "https://localhost.invalid/opus", "audio/webm; codecs=\"opus\"", "251", "128000",
                MediaFormat.FORMAT_TYPE_DASH, false, "en", "original"
        );
        YandexVotAudioSourceSelectionResult selectedRes =
                YandexVotAudioSourceSelector.selectFromMediaFormats("v4", Arrays.asList(video, sabr, validOpus));
        assertEquals(YandexVotAudioSourceSelectionReason.SELECTED, selectedRes.getReason());
        assertTrue(selectedRes.isSelected());
        assertNotNull(selectedRes.getSource());
        assertEquals(251, selectedRes.getSource().getItag());
        assertEquals(selectedRes.getSource(),
                YandexVotAudioSourceSelector.fromMediaFormats("v4", Arrays.asList(video, sabr, validOpus)));
    }

    @Test
    public void testZeroPolicyRegression_rankingAndRussianFallbackParity() {
        YandexVotAudioSourceSelector.Candidate ruOpus = new YandexVotAudioSourceSelector.Candidate(
                "v5", "https://localhost.invalid/ru", "audio/webm", "opus",
                128000, 1000, 251, true, false, "original", "ru"
        );
        YandexVotAudioSourceSelector.Candidate enAac = new YandexVotAudioSourceSelector.Candidate(
                "v5", "https://localhost.invalid/en", "audio/mp4", "mp4a",
                128000, 1000, 140, true, false, "original", "en"
        );
        List<YandexVotAudioSourceSelector.Candidate> list = Arrays.asList(ruOpus, enAac);

        YandexVotAudioSource legacy = YandexVotAudioSourceSelector.selectBestAudioSource(list);
        YandexVotAudioSourceSelectionResult withReason =
                YandexVotAudioSourceSelector.selectBestAudioSourceWithReason(list);

        assertEquals(YandexVotAudioSourceSelectionReason.SELECTED, withReason.getReason());
        assertEquals(legacy, withReason.getSource());
        assertEquals(140, withReason.getSource().getItag());
    }

    @Test
    public void testOrchestratorEmitsSafeReasonAndNeverLeaksUrls() {
        final List<String> logs = new ArrayList<>();
        YandexVotLog.setTestSink((level, tag, msg) -> {
            if (msg != null) {
                logs.add(msg);
            }
        });

        final String secretSignedUrl = "https://secret-cdn.invalid/videoplayback?sig=TOP_SECRET_TOKEN_999";
        YandexVotApi fakeApi = (videoUrl, duration, sourceLang, targetLang, videoTitle, firstRequest, useLiveVoices, oauthToken) ->
                new YandexVotApiClient.TranslationResult(
                        YandexVotApiClient.STATUS_AUDIO_REQUESTED, null, 0, "tr_1", null, null, false, "en", null
                );

        YandexVotAudioSourceProvider throwingProvider = new YandexVotAudioSourceProvider() {
            @Override
            public YandexVotAudioSource getAudioSource(@Nullable String videoId, @NonNull String videoUrl) throws Exception {
                throw new IOException("Failed fetching " + secretSignedUrl);
            }

            @Override
            public YandexVotAudioStreamReader getStreamReader(@NonNull YandexVotAudioSource source) {
                return null;
            }
        };

        final List<YandexVotState> states = new ArrayList<>();
        YandexVotOrchestrator orchestrator = new YandexVotOrchestrator(
                fakeApi,
                throwingProvider,
                (videoUrl, translationId, fileId, totalParts, version, chunkId, audioData) ->
                        YandexVotAudioUploadTransport.UploadOutcome.PERMANENT_ERROR,
                new ImmediateExecutor()
        );
        orchestrator.setListener(states::add);
        orchestrator.startTranslation(new YandexVotOrchestrator.RequestParams(
                "v_err", "https://localhost.invalid/watch?v=v_err", 60.0, "en", "ru", "Title", false, null
        ));

        YandexVotState last = states.get(states.size() - 1);
        assertEquals(YandexVotState.Status.ERROR, last.getStatus());
        assertEquals("source", last.getErrorCategory());
        assertEquals("Audio source unavailable", last.getErrorMessage());

        boolean sawReasonLog = false;
        for (String line : logs) {
            assertFalse("Signed URL leaked in logs: " + line, line.contains("secret-cdn.invalid"));
            assertFalse("Token leaked in logs: " + line, line.contains("TOP_SECRET_TOKEN_999"));
            if (line.contains("Audio source unavailable: reason=SOURCE_ERROR")) {
                sawReasonLog = true;
            }
        }
        assertTrue("Expected SOURCE_ERROR diagnostic log", sawReasonLog);
    }

    @Test
    public void testSelectionResultSafeSummary_redactsUrls() {
        YandexVotAudioSource source = new YandexVotAudioSource(
                "v6", "https://secret-cdn.invalid/stream?sig=SECRET", "audio/webm", "opus",
                128000, 4096, 251, true, Collections.singletonMap("Authorization", "Bearer SECRET_HDR")
        );
        YandexVotAudioSourceSelectionResult res =
                YandexVotAudioSourceSelectionResult.selected(source, 3, 2);
        String summary = res.safeSummary();
        String str = res.toString();
        assertTrue(summary.contains("reason=SELECTED"));
        assertTrue(summary.contains("totalFormats=3"));
        assertTrue(summary.contains("audioCandidates=2"));
        assertFalse(str.contains("secret-cdn.invalid"));
        assertFalse(str.contains("SECRET"));
        assertFalse(str.contains("Bearer"));
    }

    private static MediaFormat makeFormat(
            final String url, final String mimeType, final String itag, final String bitrate,
            final int formatType, final boolean otf, final String language, final String trackId
    ) {
        return new MediaFormat() {
            @Override public int getFormatType() { return formatType; }
            @Override public String getUrl() { return url; }
            @Override public String getMimeType() { return mimeType; }
            @Override public String getITag() { return itag; }
            @Override public boolean isDrc() { return false; }
            @Override public String getClen() { return "2048"; }
            @Override public String getBitrate() { return bitrate; }
            @Override public String getProjectionType() { return null; }
            @Override public String getXtags() { return null; }
            @Override public String getAudioTrackId() { return trackId; }
            @Override public int getWidth() { return 0; }
            @Override public int getHeight() { return 0; }
            @Override public String getIndex() { return null; }
            @Override public String getInit() { return null; }
            @Override public String getFps() { return null; }
            @Override public String getLmt() { return null; }
            @Override public String getQualityLabel() { return null; }
            @Override public String getFormat() { return null; }
            @Override public boolean isOtf() { return otf; }
            @Override public String getOtfInitUrl() { return null; }
            @Override public String getOtfTemplateUrl() { return null; }
            @Override public String getLanguage() { return language; }
            @Override public int getTargetDurationSec() { return 0; }
            @Override public int getMaxDvrDurationSec() { return 0; }
            @Override public int getApproxDurationMs() { return 0; }
            @Override public String getQuality() { return null; }
            @Override public String getSignature() { return null; }
            @Override public String getAudioSamplingRate() { return null; }
            @Override public String getSourceUrl() { return null; }
            @Override public List<String> getSegmentUrlList() { return null; }
            @Override public List<String> getGlobalSegmentList() { return null; }
            @Override public int compareTo(MediaFormat o) { return 0; }
        };
    }

    private static MediaItemFormatInfo makeFormatInfo(final String videoId, final List<MediaFormat> adaptive) {
        return new MediaItemFormatInfo() {
            @Override public List<MediaFormat> getAdaptiveFormats() { return adaptive; }
            @Override public List<MediaFormat> getUrlFormats() { return Collections.emptyList(); }
            @Override public List<MediaSubtitle> getSubtitles() { return Collections.emptyList(); }
            @Override public String getHlsManifestUrl() { return null; }
            @Override public String getDashManifestUrl() { return null; }
            @Override public String getLengthSeconds() { return "60"; }
            @Override public String getTitle() { return "Title"; }
            @Override public String getAuthor() { return "Author"; }
            @Override public String getViewCount() { return "1"; }
            @Override public String getDescription() { return "Desc"; }
            @Override public String getVideoId() { return videoId; }
            @Override public String getChannelId() { return "ch"; }
            @Override public boolean isLive() { return false; }
            @Override public boolean isLiveContent() { return false; }
            @Override public boolean isLiveDvrEnabled() { return false; }
            @Override public boolean containsMedia() { return true; }
            @Override public boolean containsSabrFormats() { return false; }
            @Override public boolean containsDashFormats() { return true; }
            @Override public boolean containsHlsUrl() { return false; }
            @Override public boolean containsDashUrl() { return false; }
            @Override public boolean containsUrlFormats() { return false; }
            @Override public boolean hasExtendedHlsFormats() { return false; }
            @Override public float getVolumeLevel() { return 1.0f; }
            @Override public InputStream createMpdStream() { return null; }
            @Override public Observable<InputStream> createMpdStreamObservable() { return null; }
            @Override public List<String> createUrlList() { return Collections.emptyList(); }
            @Override public MediaItemStoryboard createStoryboard() { return null; }
            @Override public boolean isUnplayable() { return false; }
            @Override public boolean isUnknownError() { return false; }
            @Override public String getPlayabilityReason() { return null; }
            @Override public boolean isStreamSeekable() { return true; }
            @Override public String getStartTimestamp() { return null; }
            @Override public String getUploadDate() { return null; }
            @Override public long getStartTimeMs() { return 0; }
            @Override public int getStartSegmentNum() { return 0; }
            @Override public int getSegmentDurationUs() { return 0; }
            @Override public String getPaidContentText() { return null; }
            @Override public String getVideoPlaybackUstreamerConfig() { return null; }
            @Override public String getServerAbrStreamingUrl() { return null; }
            @Override public String getPoToken() { return null; }
            @Override public String getVisitorCookie() { return null; }
            @Override public ClientInfo getClientInfo() { return null; }
            @Override public boolean isSynced() { return true; }
            @Override public boolean isAuth() { return false; }
            @Override public String getEventId() { return null; }
            @Override public String getVisitorMonitoringData() { return null; }
            @Override public String getOfParam() { return null; }
            @Override public String getClickTrackingParams() { return null; }
            @Override public void setClickTrackingParams(String clickTrackingParams) {}
            @Override public boolean isCacheActual() { return true; }
            @Override public void sync(MediaItemFormatInfo formatInfo) {}
        };
    }

    private static final class ImmediateExecutor extends AbstractExecutorService implements ScheduledExecutorService {
        @Override public void shutdown() {}
        @Override public List<Runnable> shutdownNow() { return Collections.emptyList(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
        @Override public void execute(Runnable command) { command.run(); }
        @Override public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) { return null; }
        @Override public <V> ScheduledFuture<V> schedule(java.util.concurrent.Callable<V> callable, long delay, TimeUnit unit) { return null; }
        @Override public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period, TimeUnit unit) { return null; }
        @Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay, TimeUnit unit) { return null; }
    }
}
