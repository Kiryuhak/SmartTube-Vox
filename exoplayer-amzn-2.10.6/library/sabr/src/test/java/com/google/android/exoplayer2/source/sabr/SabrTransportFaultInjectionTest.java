package com.google.android.exoplayer2.source.sabr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.source.TrackGroup;
import com.google.android.exoplayer2.source.chunk.Chunk;
import com.google.android.exoplayer2.source.chunk.ChunkHolder;
import com.google.android.exoplayer2.source.sabr.manifest.AdaptationSet;
import com.google.android.exoplayer2.source.sabr.manifest.Period;
import com.google.android.exoplayer2.source.sabr.manifest.RangedUri;
import com.google.android.exoplayer2.source.sabr.manifest.Representation;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.google.android.exoplayer2.source.sabr.manifest.SegmentBase.SingleSegmentBase;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrBackoffError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrPoTokenError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrReloadPlayerError;
import com.google.android.exoplayer2.source.sabr.parser.misc.SabrExtractorInput;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.trackselection.FixedTrackSelection;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.DummyDataSource;
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException;
import com.google.android.exoplayer2.upstream.LoaderErrorThrower;
import com.google.android.exoplayer2.util.MimeTypes;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

import java.io.EOFException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Collections;

/**
 * Deterministic fault-injection tests for SABR chunk source and extractor input transport resilience.
 */
@RunWith(AndroidJUnit4.class)
@Config(sdk = 28)
public class SabrTransportFaultInjectionTest {
    private static final String PRIMARY_URL =
            "https://rr1---sn-primary.googlevideo.com/videoplayback?mn=sn-primary%2Csn-secondary";
    private static final long DURATION_MS = 60_000L;

    private static SabrManifest createVideoManifest() {
        Format video = Format.createVideoContainerFormat(
                "137", null, MimeTypes.VIDEO_MP4, MimeTypes.VIDEO_H264, null, null,
                2_000_000, 1920, 1080, 30f, null, 0, 0);
        Representation rep = Representation.newInstance(
                video, PRIMARY_URL,
                new SingleSegmentBase(new RangedUri(null, 0, 100), 1, 0, 0, 0));
        AdaptationSet set = new AdaptationSet(0, C.TRACK_TYPE_VIDEO, Collections.singletonList(rep));
        Period period = new Period("test", 0, Collections.singletonList(set));
        return new SabrManifest(
                C.TIME_UNSET, DURATION_MS, 1_500, false,
                C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET,
                Collections.singletonList(period),
                PRIMARY_URL, "", null, "vid_120", ClientInfo.getDefaultInstance(), null);
    }

    private static DefaultSabrChunkSource createSource(SabrManifest manifest) {
        AdaptationSet set = manifest.getPeriod(0).adaptationSets.get(0);
        return new DefaultSabrChunkSource(
                new LoaderErrorThrower.Dummy(),
                manifest,
                0,
                new int[]{0},
                new FixedTrackSelection(new TrackGroup(set.representations.get(0).format), 0),
                C.TRACK_TYPE_VIDEO,
                DummyDataSource.INSTANCE,
                0L,
                1,
                false,
                Collections.emptyList(),
                null);
    }

    @Test
    public void connectTimeoutAndReadTimeout_switchesCdnOnceThenStopsBlacklisting() {
        SabrManifest manifest = createVideoManifest();
        DefaultSabrChunkSource source = createSource(manifest);
        ChunkHolder out = new ChunkHolder();
        source.getNextChunk(0, 0, Collections.emptyList(), out);
        Chunk firstChunk = out.chunk;
        String initialHost = firstChunk.dataSpec.uri.getHost();

        // First timeout on primary CDN switches to secondary CDN
        assertTrue(source.onChunkLoadError(
                firstChunk, true, new SocketTimeoutException("connect timed out"), 60_000L));

        ChunkHolder nextOut = new ChunkHolder();
        source.getNextChunk(0, 0, Collections.emptyList(), nextOut);
        String nextHost = nextOut.chunk.dataSpec.uri.getHost();
        assertNotEquals("Must advance to alternate CDN", initialHost, nextHost);

        // Second timeout when all CDNs exhausted must return false (not blacklist quality)
        assertFalse(source.onChunkLoadError(
                nextOut.chunk, true, new SocketTimeoutException("read timed out"), 60_000L));
    }

    @Test
    public void cancelableFalse_ignoresCallbackAndDoesNotMutateCdnSelector() {
        SabrManifest manifest = createVideoManifest();
        DefaultSabrChunkSource source = createSource(manifest);
        ChunkHolder out = new ChunkHolder();
        source.getNextChunk(0, 0, Collections.emptyList(), out);
        String initialHost = out.chunk.dataSpec.uri.getHost();

        assertFalse("Cancelled load must not retry or advance CDN",
                source.onChunkLoadError(out.chunk, false, new SocketTimeoutException("cancelled"), 60_000L));

        ChunkHolder afterCancel = new ChunkHolder();
        source.getNextChunk(0, 0, Collections.emptyList(), afterCancel);
        assertEquals(initialHost, afterCancel.chunk.dataSpec.uri.getHost());
    }

    @Test
    public void http401And403AndSabrControlSignals_neverSwitchCdnOrRetryInChunkSource() {
        SabrManifest manifest = createVideoManifest();
        DefaultSabrChunkSource source = createSource(manifest);
        ChunkHolder out = new ChunkHolder();
        source.getNextChunk(0, 0, Collections.emptyList(), out);
        String initialHost = out.chunk.dataSpec.uri.getHost();

        InvalidResponseCodeException err403 = new InvalidResponseCodeException(
                403, "Forbidden", Collections.emptyMap(), out.chunk.dataSpec);
        assertFalse(source.onChunkLoadError(out.chunk, true, err403, C.TIME_UNSET));

        assertFalse(source.onChunkLoadError(
                out.chunk, true, new IOException(new SabrReloadPlayerError("tok")), 60_000L));
        assertFalse(source.onChunkLoadError(
                out.chunk, true, new IOException(new SabrBackoffError(30_000)), 60_000L));
        assertFalse(source.onChunkLoadError(
                out.chunk, true, new IOException(new SabrPoTokenError("pot")), 60_000L));

        ChunkHolder after = new ChunkHolder();
        source.getNextChunk(0, 0, Collections.emptyList(), after);
        assertEquals("Host must remain unchanged after refusal/control errors",
                initialHost, after.chunk.dataSpec.uri.getHost());
    }

    @Test
    public void extractorInput_unwrapsIllegalStateWrappingIoException() throws Exception {
        SabrStream failingStream = new SabrStream(
                PRIMARY_URL, null, ClientInfo.newBuilder().build(),
                -1, -1, -1, null, false, "vid_120", DURATION_MS) {
            @Override
            public com.google.android.exoplayer2.source.sabr.parser.parts.SabrPart parse(
                    com.google.android.exoplayer2.extractor.ExtractorInput extractorInput) {
                throw new IllegalStateException("ump read failed", new EOFException("truncated"));
            }
        };
        SabrExtractorInput input = new SabrExtractorInput(failingStream);
        input.init(new com.google.android.exoplayer2.testutil.FakeExtractorInput.Builder()
                .setData(new byte[16])
                .build());
        try {
            input.read(new byte[16], 0, 16);
            org.junit.Assert.fail("Expected IOException");
        } catch (EOFException expected) {
            assertEquals("truncated", expected.getMessage());
        }
    }
}
