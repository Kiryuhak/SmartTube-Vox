package com.google.android.exoplayer2.source.sabr;

import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class SabrSegmentTimesAndInitPartsTest {

    @After
    public void tearDown() {
        SabrSegmentTimes.clearForTesting();
        SabrInitParts.clearForTesting();
    }

    @Test
    public void segmentTimesPutAndTakeOnce() {
        SabrSegmentTimes.put("https://example.com/sabr?rn=1", 4900L);
        assertEquals(4900L, SabrSegmentTimes.take("https://example.com/sabr?rn=1"));
        assertEquals(-1L, SabrSegmentTimes.take("https://example.com/sabr?rn=1"));
        SabrSegmentTimes.put("https://example.com/sabr?rn=2", -5L);
        assertEquals(-1L, SabrSegmentTimes.take("https://example.com/sabr?rn=2"));
    }

    @Test
    public void segmentTimesEvictsOldestBeyondMaxRequests() {
        for (int i = 0; i < SabrSegmentTimes.MAX_REQUESTS + 3; i++) {
            SabrSegmentTimes.put("https://example.com/sabr?rn=" + i, i * 1000L);
        }
        assertEquals(-1L, SabrSegmentTimes.take("https://example.com/sabr?rn=0"));
        assertEquals(-1L, SabrSegmentTimes.take("https://example.com/sabr?rn=2"));
        assertEquals(3000L, SabrSegmentTimes.take("https://example.com/sabr?rn=3"));
    }

    @Test
    public void initPartsPutAndTakeOnce() {
        SabrInitParts.put("https://example.com/init?rn=1", "35:120 20:28(248/init)");
        assertEquals("35:120 20:28(248/init)", SabrInitParts.take("https://example.com/init?rn=1"));
        assertNull(SabrInitParts.take("https://example.com/init?rn=1"));
    }
}
