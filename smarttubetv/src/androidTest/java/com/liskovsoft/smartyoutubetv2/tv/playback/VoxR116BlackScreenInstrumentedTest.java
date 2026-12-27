package com.liskovsoft.smartyoutubetv2.tv.playback;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.exoplayer2.ExoPlayerFactory;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.ExtractorMediaSource;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerRecoveryController;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerRecoveryState;
import com.liskovsoft.smartyoutubetv2.common.vox.playback.VoxPlayerRecoveryTestHooks;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class VoxR116BlackScreenInstrumentedTest {
    private Context mContext;
    private SimpleExoPlayer mPlayer;

    @Before
    public void setUp() {
        mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        VoxPlayerRecoveryTestHooks.INSTANCE.reset();
    }

    @After
    public void tearDown() {
        VoxPlayerRecoveryTestHooks.INSTANCE.reset();
        if (mPlayer != null) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                mPlayer.stop();
                mPlayer.release();
                mPlayer = null;
            });
        }
    }

    @Test
    public void g2_injectedVideoFrameFreeze_triggersBoundedRecovery_andRecoversWhenCleared() throws Exception {
        final AtomicInteger refreshCount = new AtomicInteger(0);
        final AtomicInteger recoveredCount = new AtomicInteger(0);
        final VoxPlayerRecoveryController recovery = new VoxPlayerRecoveryController(
                new VoxPlayerRecoveryController.PlayerRecoveryActionHandler() {
                    @Override public void onSourceRefreshRequested(long targetPositionMs, boolean playWhenReady, long gen) {
                        refreshCount.incrementAndGet();
                        VoxPlayerRecoveryTestHooks.INSTANCE.setForceVideoFrameFreeze(false);
                    }
                    @Override public void onEngineSwitchRequested(int nextEngine, long targetPositionMs, boolean playWhenReady, long gen) {}
                    @Override public boolean onQualityFallbackRequested(long targetPositionMs, boolean playWhenReady, long gen) { return false; }
                    @Override public void onRecoverySucceeded(long gen) { recoveredCount.incrementAndGet(); }
                    @Override public void onRecoveryFailed(long gen, Runnable onRetry) {}
                    @Override public void onRecoveryFailed(long gen, String reason, Runnable onRetry) {}
                    @Override public void showRecoveryOverlay(int messageResId) {}
                    @Override public void hideRecoveryOverlay() {}
                    @Override public void hideBufferingSpinner() {}
                }
        );

        final File sampleFile = new File(mContext.getFilesDir(), "g2_sample_long.mp4");
        if (!sampleFile.exists()) {
            try (InputStream is = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("sample_long.mp4");
                 FileOutputStream fos = new FileOutputStream(sampleFile)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            }
        }

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            mPlayer = ExoPlayerFactory.newSimpleInstance(mContext, new DefaultTrackSelector());
            DefaultDataSourceFactory dsf = new DefaultDataSourceFactory(mContext, "G2BlackScreenTest");
            Uri uri = Uri.fromFile(sampleFile);
            mPlayer.setPlayWhenReady(true);
            mPlayer.prepare(new ExtractorMediaSource.Factory(dsf).createMediaSource(uri));
            recovery.onPlaybackStart(1L, false, 1, "g2_sample");
        });

        // Wait for real playback & rendered frames
        long readyDeadline = SystemClock.elapsedRealtime() + 8000L;
        while (SystemClock.elapsedRealtime() < readyDeadline) {
            final boolean[] ok = new boolean[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                if (mPlayer != null && mPlayer.getPlaybackState() == Player.STATE_READY && mPlayer.getVideoDecoderCounters() != null) {
                    mPlayer.getVideoDecoderCounters().ensureUpdated();
                    ok[0] = mPlayer.getVideoDecoderCounters().renderedOutputBufferCount > 0;
                }
            });
            if (ok[0]) break;
            Thread.sleep(100);
        }

        // Inject black-screen stall (renderedVideoFrames frozen at 0 while audio/position advances)
        VoxPlayerRecoveryTestHooks.INSTANCE.setForceVideoFrameFreeze(true);
        long injectDeadline = SystemClock.elapsedRealtime() + 8000L;
        while (SystemClock.elapsedRealtime() < injectDeadline) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                if (mPlayer != null && mPlayer.getVideoDecoderCounters() != null) {
                    mPlayer.getVideoDecoderCounters().ensureUpdated();
                    long frames = VoxPlayerRecoveryTestHooks.INSTANCE.getForceVideoFrameFreeze()
                            ? 0L
                            : mPlayer.getVideoDecoderCounters().renderedOutputBufferCount;
                    recovery.onPlaybackCheck(
                            mPlayer.getCurrentPosition(),
                            mPlayer.getBufferedPosition(),
                            mPlayer.getPlaybackState() == Player.STATE_READY && mPlayer.getPlayWhenReady(),
                            mPlayer.getPlayWhenReady(),
                            frames,
                            true
                    );
                }
            });
            if (refreshCount.get() >= 1) break;
            Thread.sleep(250);
        }
        assertEquals("Injected video frame freeze must trigger single recovery", 1, refreshCount.get());

        // Simulate reload completion & verify recovery succeeds with advancing frames
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                recovery.onPlaybackStart(2L, true, 1, "g2_sample"));
        long recDeadline = SystemClock.elapsedRealtime() + 6000L;
        while (SystemClock.elapsedRealtime() < recDeadline) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                if (mPlayer != null && mPlayer.getVideoDecoderCounters() != null) {
                    mPlayer.getVideoDecoderCounters().ensureUpdated();
                    recovery.onPlaybackCheck(
                            mPlayer.getCurrentPosition(),
                            mPlayer.getBufferedPosition(),
                            mPlayer.getPlaybackState() == Player.STATE_READY && mPlayer.getPlayWhenReady(),
                            mPlayer.getPlayWhenReady(),
                            mPlayer.getVideoDecoderCounters().renderedOutputBufferCount,
                            true
                    );
                    recovery.onPlaybackProgress(mPlayer.getCurrentPosition(), mPlayer.getBufferedPosition());
                }
            });
            if (recovery.getState() == VoxPlayerRecoveryState.RECOVERED || recoveredCount.get() > 0) break;
            Thread.sleep(250);
        }
        assertTrue("Recovery must reach RECOVERED or call onRecoverySucceeded",
                recovery.getState() == VoxPlayerRecoveryState.RECOVERED || recoveredCount.get() > 0);
    }
}
