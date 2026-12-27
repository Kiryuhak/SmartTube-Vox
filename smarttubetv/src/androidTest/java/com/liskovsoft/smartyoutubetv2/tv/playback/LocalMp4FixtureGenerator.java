package com.liskovsoft.smartyoutubetv2.tv.playback;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Deterministic on-device MP4 fixture generator using Android MediaCodec + MediaMuxer
 * for VOX12-R108 G3 local decoder control (no external ffmpeg or network required).
 */
public final class LocalMp4FixtureGenerator {
    private static final int WIDTH = 320;
    private static final int HEIGHT = 240;
    private static final int FPS = 30;
    private static final int DURATION_SEC = 12;
    private static final int TOTAL_FRAMES = FPS * DURATION_SEC; // 360 frames = 12.0s

    private LocalMp4FixtureGenerator() {
    }

    public static File generateControlMp4(File outFile) throws IOException {
        if (outFile.exists() && outFile.length() > 10_000) {
            return outFile;
        }
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 400_000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        MediaCodec encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        MediaMuxer muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        boolean muxerStarted = false;
        int trackIndex = -1;

        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            int inputFrame = 0;
            boolean inputDone = false;
            boolean outputDone = false;

            while (!outputDone) {
                if (!inputDone) {
                    int inIdx = encoder.dequeueInputBuffer(10_000);
                    if (inIdx >= 0) {
                        long ptsUs = (inputFrame * 1_000_000L) / FPS;
                        if (inputFrame >= TOTAL_FRAMES) {
                            encoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            ByteBuffer inBuf = encoder.getInputBuffer(inIdx);
                            int size = fillYuv420Frame(inBuf, WIDTH, HEIGHT, inputFrame);
                            encoder.queueInputBuffer(inIdx, 0, size, ptsUs, 0);
                            inputFrame++;
                        }
                    }
                }

                int outIdx = encoder.dequeueOutputBuffer(bufferInfo, 10_000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    trackIndex = muxer.addTrack(encoder.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (outIdx >= 0) {
                    ByteBuffer outBuf = encoder.getOutputBuffer(outIdx);
                    if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        bufferInfo.size = 0;
                    }
                    if (bufferInfo.size > 0 && muxerStarted && outBuf != null) {
                        outBuf.position(bufferInfo.offset);
                        outBuf.limit(bufferInfo.offset + bufferInfo.size);
                        muxer.writeSampleData(trackIndex, outBuf, bufferInfo);
                    }
                    encoder.releaseOutputBuffer(outIdx, false);
                    if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
        } finally {
            try {
                encoder.stop();
            } catch (Throwable ignored) {}
            encoder.release();
            if (muxerStarted) {
                try {
                    muxer.stop();
                } catch (Throwable ignored) {}
            }
            muxer.release();
        }
        return outFile;
    }

    public static File generateCorruptMp4(File outFile) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write("VOX_R108_CORRUPT_NOT_AN_MP4_STREAM_00000000".getBytes(StandardCharsets.US_ASCII));
        }
        return outFile;
    }

    private static int fillYuv420Frame(ByteBuffer buf, int w, int h, int frameIdx) {
        buf.clear();
        int ySize = w * h;
        int uvSize = ySize / 2;
        byte yVal = (byte) (32 + ((frameIdx * 5) % 180));
        int barX = (frameIdx * 4) % w;
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                buf.put(Math.abs(col - barX) < 16 ? (byte) 235 : yVal);
            }
        }
        byte uvVal = (byte) (64 + ((frameIdx * 3) % 128));
        for (int i = 0; i < uvSize; i++) {
            buf.put(uvVal);
        }
        return ySize + uvSize;
    }
}
