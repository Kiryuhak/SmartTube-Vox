package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * What each SABR init request's response held, its parts as SabrStream#getInitResponseParts reads them: put when its chunk loaded (see
 * DefaultSabrChunkSource#onChunkLoadCompleted), taken by the app with the load's completion.
 */
public final class SabrInitParts {
    @VisibleForTesting
    static final int MAX_REQUESTS = 16;
    private static final LinkedHashMap<String, String> sParts = new LinkedHashMap<>();

    private SabrInitParts() {
    }

    static synchronized void put(@Nullable String requestUrl, @Nullable String parts) {
        if (requestUrl == null || parts == null || parts.isEmpty()) {
            return;
        }

        sParts.put(requestUrl, parts);
        Iterator<String> oldest = sParts.keySet().iterator();

        while (sParts.size() > MAX_REQUESTS && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    @Nullable
    public static synchronized String take(@Nullable String requestUrl) {
        return requestUrl != null ? sParts.remove(requestUrl) : null;
    }

    @VisibleForTesting
    public static synchronized void clearForTesting() {
        sParts.clear();
    }
}
