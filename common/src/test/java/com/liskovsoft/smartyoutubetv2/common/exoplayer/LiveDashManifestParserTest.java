package com.liskovsoft.smartyoutubetv2.common.exoplayer;

import android.net.Uri;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.source.dash.manifest.DashManifest;
import com.google.android.exoplayer2.source.dash.manifest.RangedUri;
import com.google.android.exoplayer2.source.dash.manifest.Representation;
import com.google.android.exoplayer2.source.dash.manifest.Representation.MultiSegmentRepresentation;
import com.google.android.exoplayer2.source.dash.manifest.SegmentBase;
import com.google.android.exoplayer2.source.dash.manifest.SegmentBase.SegmentList;
import com.google.android.exoplayer2.source.dash.manifest.SegmentBase.SegmentTimelineElement;
import com.liskovsoft.sharedutils.helpers.Helpers;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class LiveDashManifestParserTest {

    private static String buildDynamicSegmentListMpd(int winStart, int winEnd, String publishTime) {
        StringBuilder vUrls = new StringBuilder();
        StringBuilder aUrls = new StringBuilder();
        for (int n = winStart; n <= winEnd; n++) {
            vUrls.append(String.format("<SegmentURL media=\"chunk-stream0-%05d.m4s\" />\n", n));
            aUrls.append(String.format("<SegmentURL media=\"chunk-stream1-%05d.m4s\" />\n", n));
        }
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\"\n"
                + "     profiles=\"urn:mpeg:dash:profile:isoff-live:2011\"\n"
                + "     type=\"dynamic\"\n"
                + "     availabilityStartTime=\"2026-12-18T19:11:28Z\"\n"
                + "     publishTime=\"" + publishTime + "\"\n"
                + "     minimumUpdatePeriod=\"PT2S\"\n"
                + "     timeShiftBufferDepth=\"PT8S\"\n"
                + "     suggestedPresentationDelay=\"PT2S\"\n"
                + "     minBufferTime=\"PT2.0S\"\n"
                + "     maxSegmentDuration=\"PT2.0S\">\n"
                + "  <Period id=\"0\" start=\"PT0.0S\">\n"
                + "    <AdaptationSet id=\"0\" contentType=\"video\" startWithSAP=\"1\" segmentAlignment=\"true\" frameRate=\"24/1\">\n"
                + "      <Representation id=\"0\" mimeType=\"video/mp4\" codecs=\"avc1.42c01e\" bandwidth=\"1763917\" width=\"640\" height=\"360\">\n"
                + "        <SegmentList timescale=\"12288\" duration=\"24576\" startNumber=\"" + winStart + "\">\n"
                + "          <Initialization sourceURL=\"init-stream0.m4s\" />\n"
                + vUrls
                + "        </SegmentList>\n"
                + "      </Representation>\n"
                + "    </AdaptationSet>\n"
                + "    <AdaptationSet id=\"1\" contentType=\"audio\" startWithSAP=\"1\" segmentAlignment=\"true\">\n"
                + "      <Representation id=\"1\" mimeType=\"audio/mp4\" codecs=\"mp4a.40.2\" bandwidth=\"96000\" audioSamplingRate=\"48000\">\n"
                + "        <SegmentList timescale=\"48000\" duration=\"96000\" startNumber=\"" + winStart + "\">\n"
                + "          <Initialization sourceURL=\"init-stream1.m4s\" />\n"
                + aUrls
                + "        </SegmentList>\n"
                + "      </Representation>\n"
                + "    </AdaptationSet>\n"
                + "  </Period>\n"
                + "</MPD>";
    }

    @Test
    public void dynamicSlidingSegmentListPreservesStartNumberAndDoesNotNpeOnRefresh() throws Exception {
        LiveDashManifestParser parser = new LiveDashManifestParser();
        Uri uri = Uri.parse("http://127.0.0.1:18080/live.mpd");

        String mpd1 = buildDynamicSegmentListMpd(2, 5, "2026-12-18T19:11:36Z");
        DashManifest m1 = parser.parse(uri, new ByteArrayInputStream(mpd1.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(m1);
        assertTrue(m1.dynamic);
        assertEquals(8000L, m1.timeShiftBufferDepthMs);

        MultiSegmentRepresentation rep1 = (MultiSegmentRepresentation) m1.getPeriod(0).adaptationSets.get(0).representations.get(0);
        SegmentList sl1 = (SegmentList) Helpers.getField(rep1, "segmentBase");
        long sn1 = (Long) Helpers.getField(sl1, "startNumber");
        assertEquals(2L, sn1);

        // Second MPD refresh sliding window [3..6] — previously threw NPE on null segmentTimeline
        String mpd2 = buildDynamicSegmentListMpd(3, 6, "2026-12-18T19:11:38Z");
        DashManifest m2 = parser.parse(uri, new ByteArrayInputStream(mpd2.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(m2);
        assertTrue(m2.dynamic);
        MultiSegmentRepresentation rep2 = (MultiSegmentRepresentation) m2.getPeriod(0).adaptationSets.get(0).representations.get(0);
        SegmentList sl2 = (SegmentList) Helpers.getField(rep2, "segmentBase");
        long sn2 = (Long) Helpers.getField(sl2, "startNumber");
        assertEquals(3L, sn2);

        // Stale out-of-order manifest with older publishTime must not regress active window [3..6]
        String staleMpd = buildDynamicSegmentListMpd(1, 4, "2026-12-18T19:11:34Z");
        DashManifest mStale = parser.parse(uri, new ByteArrayInputStream(staleMpd.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(mStale);
        MultiSegmentRepresentation repStale = (MultiSegmentRepresentation) mStale.getPeriod(0).adaptationSets.get(0).representations.get(0);
        SegmentList slStale = (SegmentList) Helpers.getField(repStale, "segmentBase");
        long snStale = (Long) Helpers.getField(slStale, "startNumber");
        assertEquals(3L, snStale);
    }

    @Test
    public void staticVodAndLegacySegmentListWithTimelinePreserveBehavior() throws Exception {
        LiveDashManifestParser parser = new LiveDashManifestParser();
        Uri uri = Uri.parse("http://127.0.0.1:18080/vod.mpd");

        // Static VOD SegmentTemplate with startNumber=1
        String staticMpd = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" mediaPresentationDuration=\"PT4.0S\" minBufferTime=\"PT2.0S\">\n"
                + "  <Period id=\"0\" start=\"PT0.0S\">\n"
                + "    <AdaptationSet id=\"0\" contentType=\"video\">\n"
                + "      <Representation id=\"0\" mimeType=\"video/mp4\" codecs=\"avc1.42c01e\" bandwidth=\"1000000\" width=\"640\" height=\"360\">\n"
                + "        <SegmentTemplate timescale=\"12288\" initialization=\"init.m4s\" media=\"seg-$Number$.m4s\" startNumber=\"1\">\n"
                + "          <SegmentTimeline><S t=\"0\" d=\"24576\" r=\"1\" /></SegmentTimeline>\n"
                + "        </SegmentTemplate>\n"
                + "      </Representation>\n"
                + "    </AdaptationSet>\n"
                + "  </Period>\n"
                + "</MPD>";
        DashManifest vod = parser.parse(uri, new ByteArrayInputStream(staticMpd.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(vod);
        assertEquals(false, vod.dynamic);

        // Legacy YouTube SegmentList WITH SegmentTimeline and startNumber=5 still normalizes startNumber=0
        LiveDashManifestParser legacyParser = new LiveDashManifestParser();
        String legacyLive = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"dynamic\" availabilityStartTime=\"2026-12-18T19:00:00Z\" publishTime=\"2026-12-18T19:10:00Z\" minimumUpdatePeriod=\"PT5S\" minBufferTime=\"PT2.0S\">\n"
                + "  <Period id=\"0\" start=\"PT0.0S\">\n"
                + "    <AdaptationSet id=\"0\" contentType=\"video\">\n"
                + "      <Representation id=\"0\" mimeType=\"video/mp4\" codecs=\"avc1.42c01e\" bandwidth=\"1000000\" width=\"640\" height=\"360\">\n"
                + "        <SegmentList timescale=\"1000\" startNumber=\"5\">\n"
                + "          <SegmentTimeline><S t=\"5000\" d=\"5000\" /><S t=\"10000\" d=\"5000\" /></SegmentTimeline>\n"
                + "          <SegmentURL media=\"seg-5.m4s\" />\n"
                + "          <SegmentURL media=\"seg-6.m4s\" />\n"
                + "        </SegmentList>\n"
                + "      </Representation>\n"
                + "    </AdaptationSet>\n"
                + "  </Period>\n"
                + "</MPD>";
        DashManifest leg = legacyParser.parse(uri, new ByteArrayInputStream(legacyLive.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(leg);
        assertTrue(leg.dynamic);
        MultiSegmentRepresentation legRep = (MultiSegmentRepresentation) leg.getPeriod(0).adaptationSets.get(0).representations.get(0);
        SegmentList legSl = (SegmentList) Helpers.getField(legRep, "segmentBase");
        long legSn = (Long) Helpers.getField(legSl, "startNumber");
        assertEquals(0L, legSn);
    }

    @Test
    public void appendRepresentationDeduplicatesSegmentsAndClampsShift() throws Exception {
        String segBase = "http://127.0.0.1:18080/";
        RangedUri s1 = new RangedUri("chunk-00001.m4s", 0, 100);
        RangedUri s2 = new RangedUri("chunk-00002.m4s", 0, 100);
        RangedUri s3 = new RangedUri("chunk-00003.m4s", 0, 100);

        List<RangedUri> oldSegs = new ArrayList<>(java.util.Arrays.asList(s1, s2));
        List<SegmentTimelineElement> oldTl = new ArrayList<>(java.util.Arrays.asList(
                new SegmentTimelineElement(0L, 24576L),
                new SegmentTimelineElement(24576L, 24576L)
        ));
        SegmentBase.SegmentList oldList = new SegmentBase.SegmentList(
                null, 12288L, 0L, 1L, 24576L, oldTl, oldSegs);
        Representation oldRep = Representation.newInstance(
                -1L, Format.createVideoContainerFormat("0", null, "video/mp4", "avc1.42c01e", null, null, 100000, 640, 360, 24f, null, 0, 0),
                segBase, oldList);

        List<RangedUri> newSegs = new ArrayList<>(java.util.Arrays.asList(s2, s3));
        List<SegmentTimelineElement> newTl = new ArrayList<>(java.util.Arrays.asList(
                new SegmentTimelineElement(24576L, 24576L),
                new SegmentTimelineElement(49152L, 24576L)
        ));
        SegmentBase.SegmentList newList = new SegmentBase.SegmentList(
                null, 12288L, 0L, 2L, 24576L, newTl, newSegs);
        Representation newRep = Representation.newInstance(
                -1L, Format.createVideoContainerFormat("0", null, "video/mp4", "avc1.42c01e", null, null, 100000, 640, 360, 24f, null, 0, 0),
                segBase, newList);

        java.lang.reflect.Method m = LiveDashManifestParser.class.getDeclaredMethod(
                "appendRepresentation", Representation.class, Representation.class, long.class);
        m.setAccessible(true);
        // Oversized shift (5 > newSegs.size()=2) must not synthesize timestamps across missing segments
        m.invoke(null, oldRep, newRep, 5L);
        assertEquals(2, oldSegs.size());
        assertEquals(2, oldTl.size());

        // Shift=2 overlaps s2 (already in oldSegs) and adds s3 with exact timeline startTime 49152
        m.invoke(null, oldRep, newRep, 2L);
        assertEquals(3, oldSegs.size());
        assertEquals(s3, oldSegs.get(2));
        assertEquals(3, oldTl.size());
        long addedStart = (Long) Helpers.getField(oldTl.get(2), "startTime");
        assertEquals(49152L, addedStart);
    }
}
