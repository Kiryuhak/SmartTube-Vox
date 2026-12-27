/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemStoryboard;
import com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle;

import org.junit.After;
import org.junit.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.reactivex.Observable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * R197 contract verification (formerly RED on 62f1774e4, now GREEN):
 * 1) Distinct rejected audio source inputs (SABR vs AC-3) produce distinct typed reasons.
 * 2) Safe debug-only voice observability emits structured markers via YandexVotLog.TestSink.
 */
public class R197RedContractTest {

    @After
    public void tearDown() {
        YandexVotLog.clearTestSink();
    }

    @Test
    public void testRed_twoDistinctRejectionsCollapseIndistinguishably() {
        MediaItemFormatInfo sabrInfo = formatInfoWithSingleFormat(
                "vid_sabr",
                "https://localhost.invalid/sabr",
                "audio/mp4; codecs=\"mp4a.40.2\"",
                MediaFormat.FORMAT_TYPE_SABR
        );
        MediaItemFormatInfo ac3Info = formatInfoWithSingleFormat(
                "vid_ac3",
                "https://localhost.invalid/ac3",
                "audio/ac3",
                MediaFormat.FORMAT_TYPE_DASH
        );

        assertNull(YandexVotAudioSourceSelector.fromMediaItemFormatInfo(sabrInfo));
        assertNull(YandexVotAudioSourceSelector.fromMediaItemFormatInfo(ac3Info));

        YandexVotAudioSourceSelectionResult sabrRes =
                YandexVotAudioSourceSelector.selectFromMediaItemFormatInfo(sabrInfo);
        YandexVotAudioSourceSelectionResult ac3Res =
                YandexVotAudioSourceSelector.selectFromMediaItemFormatInfo(ac3Info);

        assertNotNull(sabrRes);
        assertNotNull(ac3Res);
        assertEquals(YandexVotAudioSourceSelectionReason.SABR_UNSUPPORTED, sabrRes.getReason());
        assertEquals(YandexVotAudioSourceSelectionReason.UNSUPPORTED_CODEC, ac3Res.getReason());
        assertEquals(1, sabrRes.getTotalFormatsCount());
        assertEquals(1, sabrRes.getAudioCandidateCount());
    }

    @Test
    public void testRed_voiceObservabilityContractMissing() {
        final List<String> logs = new ArrayList<>();
        YandexVotLog.setTestSink((level, tag, msg) -> {
            if (msg != null && msg.startsWith(YandexVotVoiceObservability.LOG_PREFIX)) {
                logs.add(msg);
            }
        });

        YandexVotVoiceObservability.emit(
                true,
                Boolean.FALSE,
                YandexVotVoiceObservability.VoiceObservationPath.FRESH
        );

        assertEquals(1, logs.size());
        assertTrue(logs.get(0).contains("requestedLively=true"));
        assertTrue(logs.get(0).contains("serverField10Present=true"));
        assertTrue(logs.get(0).contains("receivedVoiceType=STANDARD"));
        assertTrue(logs.get(0).contains("path=FRESH"));
    }

    private static MediaItemFormatInfo formatInfoWithSingleFormat(
            final String videoId,
            final String url,
            final String mimeType,
            final int formatType
    ) {
        final MediaFormat fmt = new MediaFormat() {
            @Override public int getFormatType() { return formatType; }
            @Override public String getUrl() { return url; }
            @Override public String getMimeType() { return mimeType; }
            @Override public String getITag() { return "140"; }
            @Override public boolean isDrc() { return false; }
            @Override public String getClen() { return "1024"; }
            @Override public String getBitrate() { return "128000"; }
            @Override public String getProjectionType() { return null; }
            @Override public String getXtags() { return null; }
            @Override public String getAudioTrackId() { return "original"; }
            @Override public int getWidth() { return 0; }
            @Override public int getHeight() { return 0; }
            @Override public String getIndex() { return null; }
            @Override public String getInit() { return null; }
            @Override public String getFps() { return null; }
            @Override public String getLmt() { return null; }
            @Override public String getQualityLabel() { return null; }
            @Override public String getFormat() { return null; }
            @Override public boolean isOtf() { return false; }
            @Override public String getOtfInitUrl() { return null; }
            @Override public String getOtfTemplateUrl() { return null; }
            @Override public String getLanguage() { return "en"; }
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

        return new MediaItemFormatInfo() {
            @Override public List<MediaFormat> getAdaptiveFormats() { return Collections.singletonList(fmt); }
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
            @Override public boolean containsSabrFormats() { return formatType == MediaFormat.FORMAT_TYPE_SABR; }
            @Override public boolean containsDashFormats() { return formatType == MediaFormat.FORMAT_TYPE_DASH; }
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
}
