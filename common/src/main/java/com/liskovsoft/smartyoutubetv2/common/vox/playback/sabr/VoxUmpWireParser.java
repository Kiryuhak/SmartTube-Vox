package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr;

import androidx.annotation.Nullable;

import com.newtube.sabr.ump.UMPDecoder;
import com.newtube.sabr.ump.UMPPart;
import com.newtube.sabr.ump.UMPPartId;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProtocolException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Real UMP wire parser supporting both streaming {@link InputStream} decoding and incremental
 * chunked buffer accumulation with strict frame/control/response bounds.
 */
public final class VoxUmpWireParser {
    public static final int DEFAULT_MAX_PART_BYTES = 32 * 1024 * 1024;
    public static final int DEFAULT_MAX_CONTROL_BYTES = 64 * 1024;
    public static final int DEFAULT_MAX_PARTS = 8192;

    public static final class ParsedUmpPart {
        public final int partId;
        public final int size;
        public final byte[] payload;

        public ParsedUmpPart(int partId, int size, byte[] payload) {
            this.partId = partId;
            this.size = size;
            this.payload = payload;
        }
    }

    private final UMPDecoder decoder;
    private final int maxControlBytes;
    private final int maxBufferBytes;
    private final int maxParts;

    private byte[] buffer = new byte[0];
    private int readPos = 0;
    private int writePos = 0;
    private int emittedParts = 0;
    private boolean finished = false;

    public VoxUmpWireParser() {
        this(DEFAULT_MAX_PART_BYTES, DEFAULT_MAX_CONTROL_BYTES, DEFAULT_MAX_PART_BYTES, DEFAULT_MAX_PARTS);
    }

    public VoxUmpWireParser(int maxPartBytes, int maxControlBytes, int maxBufferBytes, int maxParts) {
        if (maxPartBytes <= 0 || maxControlBytes <= 0 || maxBufferBytes < maxPartBytes || maxParts <= 0) {
            throw new IllegalArgumentException("Invalid UMP parser limits");
        }
        this.decoder = new UMPDecoder(maxPartBytes);
        this.maxControlBytes = maxControlBytes;
        this.maxBufferBytes = maxBufferBytes;
        this.maxParts = maxParts;
    }

    public UMPDecoder getDecoder() {
        return decoder;
    }

    public int bufferedBytes() {
        return writePos - readPos;
    }

    public int getEmittedPartsCount() {
        return emittedParts;
    }

    public void reset() {
        readPos = 0;
        writePos = 0;
        emittedParts = 0;
        finished = false;
    }

    /** Appends an arbitrary wire chunk for incremental parsing (may split mid-varint or mid-payload). */
    public void feed(byte[] chunk, int offset, int length) throws IOException {
        if (finished) {
            throw new ProtocolException("UMP parser already finished");
        }
        if (chunk == null) {
            throw new NullPointerException("chunk");
        }
        if (offset < 0 || length < 0 || offset > chunk.length - length) {
            throw new IndexOutOfBoundsException("Invalid chunk bounds");
        }
        if (length == 0) {
            return;
        }
        int currentBuffered = bufferedBytes();
        if (currentBuffered + length > maxBufferBytes) {
            throw new ProtocolException("UMP buffer exceeds bound");
        }
        compactIfNeeded(length);
        System.arraycopy(chunk, offset, buffer, writePos, length);
        writePos += length;
    }

    /**
     * Polls the next complete UMP part from the buffered bytes.
     * Returns {@code null} when more bytes are needed (and {@link #finish()} has not been called).
     * Rejects oversized frames, excessive parts, and invalid varints immediately.
     */
    @Nullable
    public ParsedUmpPart pollNextPart() throws IOException {
        int available = bufferedBytes();
        if (available == 0) {
            return null;
        }
        int cursor = readPos;

        VarIntResult tagResult = tryReadVarInt(cursor, writePos);
        if (tagResult == null) {
            if (finished) {
                throw new EOFException("Truncated UMP integer");
            }
            return null;
        }
        cursor = tagResult.nextPos;

        if (tagResult.value < 0 || tagResult.value > Integer.MAX_VALUE) {
            throw new ProtocolException("UMP part tag out of range");
        }
        int partId = (int) tagResult.value;

        VarIntResult sizeResult = tryReadVarInt(cursor, writePos);
        if (sizeResult == null) {
            if (finished) {
                throw new EOFException("Missing UMP part size");
            }
            return null;
        }
        cursor = sizeResult.nextPos;

        long sizeLong = sizeResult.value;
        if (sizeLong < 0 || sizeLong > decoder.getMaxPartBytes()) {
            throw new ProtocolException("UMP part exceeds bound");
        }
        int size = (int) sizeLong;
        if (partId != UMPPartId.MEDIA && size > maxControlBytes) {
            throw new ProtocolException("UMP control part exceeds bound");
        }

        if (emittedParts + 1 > maxParts) {
            throw new ProtocolException("UMP part count exceeds bound");
        }

        if (writePos - cursor < size) {
            if (finished) {
                throw new EOFException("Truncated UMP payload");
            }
            return null;
        }

        byte[] payload = Arrays.copyOfRange(buffer, cursor, cursor + size);
        readPos = cursor + size;
        if (readPos == writePos) {
            readPos = 0;
            writePos = 0;
        }
        emittedParts++;
        return new ParsedUmpPart(partId, size, payload);
    }

    /** Drains all currently complete parts from the incremental buffer. */
    public List<ParsedUmpPart> drainAvailableParts() throws IOException {
        List<ParsedUmpPart> result = new ArrayList<>();
        ParsedUmpPart part;
        while ((part = pollNextPart()) != null) {
            result.add(part);
        }
        return result;
    }

    /** Marks EOF on the incremental stream and verifies no truncated trailing frame remains. */
    public List<ParsedUmpPart> finish() throws IOException {
        finished = true;
        List<ParsedUmpPart> remaining = drainAvailableParts();
        if (bufferedBytes() > 0) {
            throw new EOFException("Trailing truncated UMP frame");
        }
        return remaining;
    }

    /** Decodes all parts from a complete InputStream with strict bounds. */
    public List<ParsedUmpPart> parseStream(InputStream input) throws IOException {
        List<ParsedUmpPart> result = new ArrayList<>();
        int count = 0;
        UMPPart part;
        while ((part = decoder.decode(input)) != null) {
            if (++count > maxParts) {
                throw new ProtocolException("UMP part count exceeds bound");
            }
            if (part.partId != UMPPartId.MEDIA && part.size > maxControlBytes) {
                throw new ProtocolException("UMP control part exceeds bound");
            }
            byte[] payload = readExact(part.toStream(), part.size);
            result.add(new ParsedUmpPart(part.partId, part.size, payload));
        }
        return result;
    }

    /** Encodes a 1-5 byte UMP varint. */
    public static byte[] encodeVarInt(long value) {
        if (value < 0 || value > 0xFFFFFFFFL) {
            throw new IllegalArgumentException("UMP varint out of unsigned 32-bit range");
        }
        int size = value < 128 ? 1 : value < 16384 ? 2 : value < 2097152 ? 3 : value < 268435456 ? 4 : 5;
        int bits = size == 5 ? 0 : 8 - size;
        int prefix = size == 1 ? 0 : size == 2 ? 0x80 : size == 3 ? 0xc0 : size == 4 ? 0xe0 : 0xf0;
        ByteArrayOutputStream out = new ByteArrayOutputStream(size);
        out.write(prefix | (int) (value & ((1L << bits) - 1)));
        value >>= bits;
        for (int i = 1; i < size; i++) {
            out.write((int) (value & 0xFFL));
            value >>= 8;
        }
        return out.toByteArray();
    }

    public static byte[] encodePart(int partId, byte[] payload) throws IOException {
        byte[] tag = encodeVarInt(partId & 0xFFFFFFFFL);
        byte[] size = encodeVarInt(payload.length & 0xFFFFFFFFL);
        ByteArrayOutputStream out = new ByteArrayOutputStream(tag.length + size.length + payload.length);
        out.write(tag);
        out.write(size);
        out.write(payload);
        return out.toByteArray();
    }

    private void compactIfNeeded(int incoming) {
        int current = bufferedBytes();
        if (buffer.length - writePos >= incoming) {
            return;
        }
        if (readPos > 0 && (buffer.length - current >= incoming)) {
            System.arraycopy(buffer, readPos, buffer, 0, current);
            readPos = 0;
            writePos = current;
            return;
        }
        int targetCapacity = Math.max(4096, Math.min(maxBufferBytes, Math.max(buffer.length * 2, current + incoming)));
        if (targetCapacity < current + incoming) {
            targetCapacity = current + incoming;
        }
        byte[] next = new byte[targetCapacity];
        if (current > 0) {
            System.arraycopy(buffer, readPos, next, 0, current);
        }
        buffer = next;
        readPos = 0;
        writePos = current;
    }

    @Nullable
    private VarIntResult tryReadVarInt(int start, int limit) {
        if (start >= limit) {
            return null;
        }
        int first = buffer[start] & 0xFF;
        int size = first < 128 ? 1 : first < 192 ? 2 : first < 224 ? 3 : first < 240 ? 4 : 5;
        if (limit - start < size) {
            return null;
        }
        int shift = size == 5 ? 0 : 8 - size;
        long value = size == 5 ? 0 : first & ((1 << shift) - 1);
        for (int index = 1; index < size; index++) {
            int next = buffer[start + index] & 0xFF;
            value |= (long) next << shift;
            shift += 8;
        }
        return new VarIntResult(value, start + size);
    }

    private static byte[] readExact(InputStream in, int size) throws IOException {
        byte[] out = new byte[size];
        int pos = 0;
        while (pos < size) {
            int read = in.read(out, pos, size - pos);
            if (read == -1) {
                throw new EOFException("Truncated UMP payload");
            }
            pos += read;
        }
        return out;
    }

    private static final class VarIntResult {
        final long value;
        final int nextPos;

        VarIntResult(long value, int nextPos) {
            this.value = value;
            this.nextPos = nextPos;
        }
    }
}
