/*
 * Adapted from NewTube :sabr-media3 (MIT, commit 6f96a1b42bb9272935360d7e5aec34d35f2753f0)
 * and ExoPlayer tv-legacy SABR UMPPart (Apache-2.0).
 */
package com.newtube.sabr.ump;

import java.io.IOException;
import java.io.InputStream;

/** Adapted from tv-legacy: a single bounded payload view prevents crossing part boundaries. */
public final class UMPPart {
    public final int partId;
    public final int size;
    private final UMPInputStream data;

    public UMPPart(int partId, int size, InputStream input) {
        this.partId = partId;
        this.size = size;
        data = new UMPInputStream(input, size);
    }

    public UMPInputStream toStream() { return data; }

    public void skip() throws IOException {
        byte[] discard = new byte[4096];
        while (data.read(discard) != -1) { }
    }
}
