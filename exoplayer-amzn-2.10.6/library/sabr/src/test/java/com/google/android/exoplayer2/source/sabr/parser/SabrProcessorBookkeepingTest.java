package com.google.android.exoplayer2.source.sabr.parser;

import com.google.android.exoplayer2.source.sabr.protos.misc.FormatId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.StreamerContext.ClientInfo;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.TimeRange;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class SabrProcessorBookkeepingTest {

    private static SabrProcessor newVodProcessor() {
        return new SabrProcessor(
                "ustreamer",
                ClientInfo.newBuilder().build(),
                -1,
                -1,
                0L,
                "",
                false,
                "testVid",
                60_000L
        );
    }

    @Test
    public void timeRangePopulatesStartMsAndDurationMsAndResponseFirstHeader() {
        SabrProcessor processor = newVodProcessor();
        processor.onResponseStart();
        FormatId fid = FormatId.newBuilder().setItag(248).build();
        processor.processFormatInitializationMetadata(
                FormatInitializationMetadata.newBuilder().setFormatId(fid).build()
        );

        MediaHeader header = MediaHeader.newBuilder()
                .setHeaderId(1)
                .setItag(248)
                .setSequenceNumber(1)
                .setIsInitSeg(false)
                .setFormatId(fid)
                .setTimeRange(TimeRange.newBuilder().setStartTicks(5000).setDurationTicks(2500).setTimescale(1000).build())
                .build();
        processor.processMediaHeader(header);
        processor.processMediaEnd(1L);

        MediaHeader initialized = processor.getInitializedFormats().get(248);
        assertNotNull(initialized);
        assertEquals(5000L, initialized.getStartMs());
        assertEquals(2500L, initialized.getDurationMs());

        MediaHeader first = processor.getResponseFirstHeader(248);
        assertNotNull(first);
        assertEquals(5000L, first.getStartMs());

        processor.onResponseStart();
        assertNull(processor.getResponseFirstHeader(248));
    }

    @Test
    public void endSegmentNumberReadsFormatInitializationMetadata() {
        SabrProcessor processor = newVodProcessor();
        FormatId fid = FormatId.newBuilder().setItag(248).build();
        processor.processFormatInitializationMetadata(
                FormatInitializationMetadata.newBuilder()
                        .setFormatId(fid)
                        .setEndSegmentNumber(12L)
                        .build()
        );
        MediaHeader header = MediaHeader.newBuilder()
                .setHeaderId(2)
                .setItag(248)
                .setSequenceNumber(12)
                .setIsInitSeg(false)
                .setFormatId(fid)
                .setStartMs(55000L)
                .setDurationMs(5000L)
                .build();
        processor.processMediaHeader(header);
        processor.processMediaEnd(2L);

        assertEquals(12L, processor.getEndSegmentNumber(248));
        assertEquals(-1L, processor.getEndSegmentNumber(140));
    }
}
