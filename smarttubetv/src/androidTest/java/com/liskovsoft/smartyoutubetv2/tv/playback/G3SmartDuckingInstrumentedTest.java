package com.liskovsoft.smartyoutubetv2.tv.playback;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.exoplayer2.ExoPlayerFactory;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.ExtractorMediaSource;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;
import com.liskovsoft.smartyoutubetv2.common.vot.yandex.YandexVotPlaybackAdapter;
import com.liskovsoft.smartyoutubetv2.common.vox.audio.VoxAdaptiveVolumeController;
import com.liskovsoft.smartyoutubetv2.common.vox.audio.VoxSmartDuckingPolicy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * G3 synthetic two-track deterministic instrumented test for Smart Ducking P0-A and 4PDA #272 classic FIXED mode.
 * Uses real ExoPlayer original + real YandexVotPlaybackAdapter / TranslationAudioPlayer / VoxAudioLevelProcessor.
 */
@RunWith(AndroidJUnit4.class)
public class G3SmartDuckingInstrumentedTest {

    private static final int SAMPLE_RATE = 44100;
    private Context mContext;
    private File mOriginalWav;
    private File mTranslatedWav;
    private SimpleExoPlayer mOriginalPlayer;
    private YandexVotPlaybackAdapter mAdapter;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    @Before
    public void setUp() throws IOException {
        mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File dir = mContext.getFilesDir();
        mOriginalWav = new File(dir, "g3_original_440hz.wav");
        mTranslatedWav = new File(dir, "g3_translated_880hz_onoff.wav");
        generateConstantToneWav(mOriginalWav, 440.0, 0.5, 8000);
        generateOnOffToneWav(mTranslatedWav, 880.0, 0.5, 8000);
    }

    @After
    public void tearDown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            if (mAdapter != null) {
                mAdapter.onVideoChanged();
                mAdapter = null;
            }
            if (mOriginalPlayer != null) {
                mOriginalPlayer.release();
                mOriginalPlayer = null;
            }
        });
    }

    @Test
    public void testSyntheticTwoTrack_smartDuckingDucksOnSpeech_releasesOnSilence_andRestoresOnStop() throws Exception {
        final AtomicBoolean smartEnabled = new AtomicBoolean(true);
        final AtomicBoolean autoVolEnabled = new AtomicBoolean(true);
        final float[] volHolder = new float[]{1.0f};
        final AtomicBoolean ready = new AtomicBoolean(false);
        final AtomicInteger maxDuckEvents = new AtomicInteger(0);

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            mOriginalPlayer = ExoPlayerFactory.newSimpleInstance(mContext, new DefaultTrackSelector());
            DefaultDataSourceFactory dsf = new DefaultDataSourceFactory(mContext, "G3SmartDuckingTest");
            ExtractorMediaSource src = new ExtractorMediaSource.Factory(dsf).createMediaSource(Uri.fromFile(mOriginalWav));
            mOriginalPlayer.setVolume(1.0f);
            mOriginalPlayer.setPlayWhenReady(true);
            mOriginalPlayer.prepare(src);

            YandexVotPlaybackAdapter.AudioDuckingBridge bridge = new YandexVotPlaybackAdapter.AudioDuckingBridge() {
                @Override public void duckOriginalAudio() {
                    // Real VoiceTranslateController does NOT hard-snap when VoxAdaptiveVolumeController owns gain
                }
                @Override public void restoreOriginalAudio() {}
                @Override public float getTranslationVolume() { return 1.0f; }
                @Override public long getCurrentVideoPositionMs() { return mOriginalPlayer != null ? mOriginalPlayer.getCurrentPosition() : 0L; }
                @Override public boolean isMainVideoPlaying() {
                    return mOriginalPlayer != null && mOriginalPlayer.getPlayWhenReady() && mOriginalPlayer.getPlaybackState() == Player.STATE_READY;
                }
                @Override public void setOriginalVideoVolume(float volume01) {
                    volHolder[0] = volume01;
                    if (mOriginalPlayer != null) mOriginalPlayer.setVolume(volume01);
                }
                @Override public float getOriginalVideoVolume() {
                    return mOriginalPlayer != null ? mOriginalPlayer.getVolume() : volHolder[0];
                }
                @Override public boolean isAutoVolumeEnabled() { return autoVolEnabled.get(); }
                @Override public boolean isSmartDuckingEnabled() { return smartEnabled.get(); }
                @Override public float getOriginalVolumeMultiplier() { return 0.15f; }
                @Override public Float getDuckingStrength01() { return 0.85f; }
            };

            mAdapter = new YandexVotPlaybackAdapter(
                    YandexVotPlaybackAdapter.createDefaultPlayerFactory(mContext),
                    bridge
            );
        });

        long deadline = SystemClock.elapsedRealtime() + 8000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            final boolean[] ok = new boolean[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    ok[0] = mOriginalPlayer != null && mOriginalPlayer.getPlaybackState() == Player.STATE_READY);
            if (ok[0]) break;
            Thread.sleep(50);
        }

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                mAdapter.startPlayback(1L, Uri.fromFile(mTranslatedWav).toString(), 1.0f));

        // Phase 1: Wait for speech (0..1200ms) -> original volume must duck <= 0.30f
        float minDuckedVol = 1.0f;
        long p1End = SystemClock.elapsedRealtime() + 2500L;
        while (SystemClock.elapsedRealtime() < p1End) {
            final float[] snap = new float[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                snap[0] = mOriginalPlayer.getVolume();
                if (mAdapter.getAdaptiveVolumeController().getDuckingState().isDucked()) {
                    maxDuckEvents.incrementAndGet();
                }
            });
            if (snap[0] < minDuckedVol) minDuckedVol = snap[0];
            if (minDuckedVol <= 0.30f && maxDuckEvents.get() > 0) break;
            Thread.sleep(50);
        }
        assertTrue("Phase 1 speech must duck original volume <= 0.30f (min=" + minDuckedVol + ")", minDuckedVol <= 0.30f);

        // Phase 2: Silence window (1200..4500ms) -> must release back toward 1.0f (>= 0.70f)
        float maxReleasedVol = 0.0f;
        long p2End = SystemClock.elapsedRealtime() + 5000L;
        while (SystemClock.elapsedRealtime() < p2End) {
            final float[] snap = new float[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> snap[0] = mOriginalPlayer.getVolume());
            if (snap[0] > maxReleasedVol) maxReleasedVol = snap[0];
            if (maxReleasedVol >= 0.70f) break;
            Thread.sleep(50);
        }
        assertTrue("Phase 2 silence must release original volume >= 0.70f (max=" + maxReleasedVol + ")", maxReleasedVol >= 0.70f);

        // Phase 3: Stop -> restores 1.0f
        final float[] finalVol = new float[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            mAdapter.onVideoChanged();
            finalVol[0] = mOriginalPlayer.getVolume();
        });
        assertEquals("Stop must restore baseline 1.0f", 1.0f, finalVol[0], 0.05f);
    }

    @Test
    public void testClassicFixedMode_4pda272_appliesImmediatelyAndRestoresOnStop() throws Exception {
        final AtomicBoolean smartEnabled = new AtomicBoolean(false);
        final AtomicBoolean autoVolEnabled = new AtomicBoolean(true);

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            mOriginalPlayer = ExoPlayerFactory.newSimpleInstance(mContext, new DefaultTrackSelector());
            DefaultDataSourceFactory dsf = new DefaultDataSourceFactory(mContext, "G3FixedDuckingTest");
            ExtractorMediaSource src = new ExtractorMediaSource.Factory(dsf).createMediaSource(Uri.fromFile(mOriginalWav));
            mOriginalPlayer.setVolume(1.0f);
            mOriginalPlayer.setPlayWhenReady(true);
            mOriginalPlayer.prepare(src);

            YandexVotPlaybackAdapter.AudioDuckingBridge bridge = new YandexVotPlaybackAdapter.AudioDuckingBridge() {
                @Override public void duckOriginalAudio() {}
                @Override public void restoreOriginalAudio() {}
                @Override public float getTranslationVolume() { return 1.0f; }
                @Override public long getCurrentVideoPositionMs() { return mOriginalPlayer != null ? mOriginalPlayer.getCurrentPosition() : 0L; }
                @Override public boolean isMainVideoPlaying() { return mOriginalPlayer != null && mOriginalPlayer.getPlayWhenReady(); }
                @Override public void setOriginalVideoVolume(float volume01) { if (mOriginalPlayer != null) mOriginalPlayer.setVolume(volume01); }
                @Override public float getOriginalVideoVolume() { return mOriginalPlayer != null ? mOriginalPlayer.getVolume() : 1.0f; }
                @Override public boolean isAutoVolumeEnabled() { return autoVolEnabled.get(); }
                @Override public boolean isSmartDuckingEnabled() { return smartEnabled.get(); }
                @Override public float getOriginalVolumeMultiplier() { return 0.15f; }
                @Override public Float getDuckingStrength01() { return null; }
            };

            mAdapter = new YandexVotPlaybackAdapter(
                    YandexVotPlaybackAdapter.createDefaultPlayerFactory(mContext),
                    bridge
            );
        });

        long deadline = SystemClock.elapsedRealtime() + 8000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            final boolean[] ok = new boolean[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    ok[0] = mOriginalPlayer != null && mOriginalPlayer.getPlaybackState() == Player.STATE_READY);
            if (ok[0]) break;
            Thread.sleep(50);
        }

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                mAdapter.startPlayback(2L, Uri.fromFile(mTranslatedWav).toString(), 1.0f));

        float minVol = 1.0f;
        long duckEnd = SystemClock.elapsedRealtime() + 2500L;
        while (SystemClock.elapsedRealtime() < duckEnd) {
            final float[] snap = new float[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> snap[0] = mOriginalPlayer.getVolume());
            if (snap[0] < minVol) minVol = snap[0];
            if (minVol <= 0.25f) break;
            Thread.sleep(50);
        }
        assertTrue("4PDA #272 FIXED mode must duck immediately <= 0.25f (min=" + minVol + ")", minVol <= 0.25f);

        final float[] restored = new float[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            mAdapter.onVideoChanged();
            restored[0] = mOriginalPlayer.getVolume();
        });
        assertEquals("Stop must restore baseline 1.0f", 1.0f, restored[0], 0.05f);
    }

    private static void generateConstantToneWav(File outFile, double freqHz, double amp, int durationMs) throws IOException {
        int numSamples = (SAMPLE_RATE * durationMs) / 1000;
        short[] samples = new short[numSamples];
        for (int i = 0; i < numSamples; i++) {
            samples[i] = (short) (Math.sin(2.0 * Math.PI * freqHz * i / SAMPLE_RATE) * amp * 32767.0);
        }
        writeMono16BitWav(outFile, samples);
    }

    private static void generateOnOffToneWav(File outFile, double freqHz, double amp, int durationMs) throws IOException {
        int numSamples = (SAMPLE_RATE * durationMs) / 1000;
        short[] samples = new short[numSamples];
        for (int i = 0; i < numSamples; i++) {
            int ms = (i * 1000) / SAMPLE_RATE;
            boolean active = (ms < 1200) || (ms >= 4500 && ms < 6500);
            samples[i] = active ? (short) (Math.sin(2.0 * Math.PI * freqHz * i / SAMPLE_RATE) * amp * 32767.0) : 0;
        }
        writeMono16BitWav(outFile, samples);
    }

    private static void writeMono16BitWav(File outFile, short[] samples) throws IOException {
        int dataSize = samples.length * 2;
        ByteBuffer buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.put("RIFF".getBytes());
        buf.putInt(36 + dataSize);
        buf.put("WAVE".getBytes());
        buf.put("fmt ".getBytes());
        buf.putInt(16);
        buf.putShort((short) 1);
        buf.putShort((short) 1);
        buf.putInt(SAMPLE_RATE);
        buf.putInt(SAMPLE_RATE * 2);
        buf.putShort((short) 2);
        buf.putShort((short) 16);
        buf.put("data".getBytes());
        buf.putInt(dataSize);
        for (short s : samples) buf.putShort(s);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(buf.array());
        }
    }
}
