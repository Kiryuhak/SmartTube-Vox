package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * Where the segment of each SABR media request began, as its media header said, in the player's time: put when its chunk loaded (see
 * DefaultSabrChunkSource#onChunkLoadCompleted), taken by the app with the load's completion. By the request's URL, unique by its request number (rn).
 */
public final class SabrSegmentTimes {
    @VisibleForTesting
    static final int MAX_REQUESTS = 16;
    private static final LinkedHashMap<String, Long> sStartMs = new LinkedHashMap<>();

    private SabrSegmentTimes() {
    }

    static synchronized void put(@Nullable String requestUrl, long startMs) {
        if (requestUrl == null || startMs < 0) {
            return;
        }

        sStartMs.put(requestUrl, startMs);
        Iterator<String> oldest = sStartMs.keySet().iterator();

        while (sStartMs.size() > MAX_REQUESTS && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    public static synchronized long take(@Nullable String requestUrl) {
        Long startMs = requestUrl != null ? sStartMs.remove(requestUrl) : null;
        return startMs != null ? startMs : -1;
    }

    @VisibleForTesting
    public static synchronized void clearForTesting() {
        sStartMs.clear();
    }
}
