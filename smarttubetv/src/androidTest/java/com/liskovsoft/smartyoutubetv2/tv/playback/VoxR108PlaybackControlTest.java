package com.liskovsoft.smartyoutubetv2.tv.playback;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.exoplayer2.ExoPlaybackException;
import com.google.android.exoplayer2.ExoPlayerFactory;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;
import com.google.android.exoplayer2.video.VideoListener;
import com.liskovsoft.smartyoutubetv2.tv.ui.browse.BrowseActivity;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertTrue;

/**
 * VOX12-R108 G3 Dual-Path Local Decoder Control:
 * Path A: Android platform MediaPlayer + Surface
 * Path B: VOX bundled ExoPlayer 2.10.6 SimpleExoPlayer + TextureView
 * Both run against a deterministic locally-generated 12s H.264 MP4 and a corrupt negative fixture.
 */
@RunWith(AndroidJUnit4.class)
public class VoxR108PlaybackControlTest {
    private static final String TAG = "VoxR108DecoderControl";
    private Instrumentation instrumentation;
    private Context targetContext;
    private File controlMp4;
    private File corruptMp4;

    @Before
    public void setUp() throws Exception {
        instrumentation = InstrumentationRegistry.getInstrumentation();
        targetContext = instrumentation.getTargetContext();
        controlMp4 = LocalMp4FixtureGenerator.generateControlMp4(
                new File(targetContext.getFilesDir(), "vox_r108_control.mp4"));
        corruptMp4 = LocalMp4FixtureGenerator.generateCorruptMp4(
                new File(targetContext.getFilesDir(), "vox_r108_corrupt.mp4"));
        assertTrue("Generated control MP4 must be non-empty", controlMp4.length() > 10_000);
    }

    private Activity launchHostActivity() {
        Intent intent = new Intent(targetContext, BrowseActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return instrumentation.startActivitySync(intent);
    }

    @Test
    public void pathA_platformMediaPlayer_rendersFirstFrame_advancesPosition_pausesSeeks_andRejectsCorrupt() throws Exception {
        Activity activity = launchHostActivity();
        CountDownLatch surfaceLatch = new CountDownLatch(1);
        AtomicInteger textureUpdates = new AtomicInteger(0);
        AtomicReference<Surface> surfaceRef = new AtomicReference<>();

        try {
            instrumentation.runOnMainSync(() -> {
                TextureView tv = new TextureView(activity);
                tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                    @Override
                    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                        surfaceRef.set(new Surface(st));
                        surfaceLatch.countDown();
                    }
                    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}
                    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }
                    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { textureUpdates.incrementAndGet(); }
                });
                activity.setContentView(tv, new ViewGroup.LayoutParams(640, 360));
            });

            assertTrue("Surface must become available", surfaceLatch.await(10, TimeUnit.SECONDS));

            MediaPlayer mp = new MediaPlayer();
            CountDownLatch prepared = new CountDownLatch(1);
            CountDownLatch firstFrame = new CountDownLatch(1);
            AtomicBoolean errorSeen = new AtomicBoolean(false);
            try {
                mp.setSurface(surfaceRef.get());
                mp.setDataSource(controlMp4.getAbsolutePath());
                mp.setOnPreparedListener(p -> {
                    prepared.countDown();
                    p.start();
                });
                mp.setOnInfoListener((p, what, extra) -> {
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        firstFrame.countDown();
                    }
                    return false;
                });
                mp.setOnErrorListener((p, what, extra) -> {
                    errorSeen.set(true);
                    return true;
                });
                mp.prepareAsync();

                assertTrue("MediaPlayer must prepare", prepared.await(10, TimeUnit.SECONDS));
                boolean gotFirst = firstFrame.await(5, TimeUnit.SECONDS) || textureUpdates.get() > 0;
                assertTrue("MediaPlayer must render first frame", gotFirst);

                List<Integer> samples = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    Thread.sleep(1600);
                    samples.add(mp.getCurrentPosition());
                }
                Log.i(TAG, "PATH_A_SAMPLES=" + samples + " textureUpdates=" + textureUpdates.get());
                assertTrue("Path A errorSeen must be false", !errorSeen.get());
                assertTrue("Path A position must advance >= 4500ms: " + samples,
                        samples.get(samples.size() - 1) - samples.get(0) >= 4500);
                assertTrue("Path A rendered frames > 1", textureUpdates.get() > 1);

                mp.pause();
                int pausedPos = mp.getCurrentPosition();
                Thread.sleep(900);
                int pausedPos2 = mp.getCurrentPosition();
                assertTrue("Path A paused position must stay bounded", Math.abs(pausedPos2 - pausedPos) <= 250);

                CountDownLatch seekLatch = new CountDownLatch(1);
                mp.setOnSeekCompleteListener(p -> seekLatch.countDown());
                mp.seekTo(2000);
                assertTrue("Path A seekTo must complete", seekLatch.await(5, TimeUnit.SECONDS));
                mp.start();
                Thread.sleep(1200);
                assertTrue("Path A must resume advancing after seek", mp.getCurrentPosition() > 2300);
            } finally {
                mp.release();
            }

            MediaPlayer corruptMp = new MediaPlayer();
            CountDownLatch corruptErrLatch = new CountDownLatch(1);
            try {
                corruptMp.setOnErrorListener((p, what, extra) -> {
                    corruptErrLatch.countDown();
                    return true;
                });
                corruptMp.setDataSource(corruptMp4.getAbsolutePath());
                corruptMp.prepareAsync();
                assertTrue("Path A corrupt control must report error", corruptErrLatch.await(5, TimeUnit.SECONDS));
            } catch (Exception expected) {
                // Synchronous IOException on setDataSource/prepare is also valid error detection
            } finally {
                corruptMp.release();
            }
        } finally {
            if (surfaceRef.get() != null) {
                surfaceRef.get().release();
            }
        }
    }

    @Test
    public void pathB_voxExoPlayer_rendersFirstFrame_advancesPosition_pausesSeeks_andRejectsCorrupt() throws Exception {
        Activity activity = launchHostActivity();
        CountDownLatch readyLatch = new CountDownLatch(1);
        CountDownLatch firstFrameLatch = new CountDownLatch(1);
        AtomicInteger textureUpdates = new AtomicInteger(0);
        AtomicInteger renderedFirstFrames = new AtomicInteger(0);
        AtomicReference<SimpleExoPlayer> playerRef = new AtomicReference<>();
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        Handler mainHandler = new Handler(Looper.getMainLooper());

        try {
            instrumentation.runOnMainSync(() -> {
                TextureView tv = new TextureView(activity);
                tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {}
                    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}
                    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }
                    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { textureUpdates.incrementAndGet(); }
                });
                activity.setContentView(tv, new ViewGroup.LayoutParams(640, 360));

                SimpleExoPlayer player = ExoPlayerFactory.newSimpleInstance(targetContext);
                playerRef.set(player);
                player.setVideoTextureView(tv);
                player.addVideoListener(new VideoListener() {
                    @Override
                    public void onRenderedFirstFrame() {
                        renderedFirstFrames.incrementAndGet();
                        firstFrameLatch.countDown();
                    }
                });
                player.addListener(new Player.EventListener() {
                    @Override
                    public void onPlayerStateChanged(boolean playWhenReady, int playbackState) {
                        if (playbackState == Player.STATE_READY && playWhenReady) {
                            readyLatch.countDown();
                        }
                    }

                    @Override
                    public void onPlayerError(ExoPlaybackException error) {
                        errorRef.set(error);
                    }
                });
                MediaSource ms = new ProgressiveMediaSource.Factory(
                        new DefaultDataSourceFactory(targetContext, "VOX-R108-Harness"))
                        .createMediaSource(Uri.fromFile(controlMp4));
                player.setPlayWhenReady(true);
                player.prepare(ms);
            });

            try {
                assertTrue("ExoPlayer must reach STATE_READY", readyLatch.await(10, TimeUnit.SECONDS));
                assertTrue("ExoPlayer must render first frame", firstFrameLatch.await(5, TimeUnit.SECONDS));

                List<Long> samples = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    Thread.sleep(1600);
                    CountDownLatch posLatch = new CountDownLatch(1);
                    mainHandler.post(() -> {
                        samples.add(playerRef.get().getCurrentPosition());
                        posLatch.countDown();
                    });
                    posLatch.await(2, TimeUnit.SECONDS);
                }
                Log.i(TAG, "PATH_B_SAMPLES=" + samples + " firstFrames=" + renderedFirstFrames.get()
                        + " textureUpdates=" + textureUpdates.get());
                assertTrue("Path B errorRef must be null", errorRef.get() == null);
                assertTrue("Path B position must advance >= 4500ms: " + samples,
                        samples.get(samples.size() - 1) - samples.get(0) >= 4500L);
                assertTrue("Path B renderedFirstFrames >= 1", renderedFirstFrames.get() >= 1);

                CountDownLatch pauseLatch = new CountDownLatch(1);
                mainHandler.post(() -> {
                    playerRef.get().setPlayWhenReady(false);
                    pauseLatch.countDown();
                });
                pauseLatch.await(2, TimeUnit.SECONDS);
                Thread.sleep(300);
                long[] pausedPositions = new long[2];
                CountDownLatch p1 = new CountDownLatch(1);
                mainHandler.post(() -> { pausedPositions[0] = playerRef.get().getCurrentPosition(); p1.countDown(); });
                p1.await(2, TimeUnit.SECONDS);
                Thread.sleep(800);
                CountDownLatch p2 = new CountDownLatch(1);
                mainHandler.post(() -> { pausedPositions[1] = playerRef.get().getCurrentPosition(); p2.countDown(); });
                p2.await(2, TimeUnit.SECONDS);
                assertTrue("Path B paused position must stay frozen", Math.abs(pausedPositions[1] - pausedPositions[0]) <= 200L);

                CountDownLatch seekResumeLatch = new CountDownLatch(1);
                mainHandler.post(() -> {
                    playerRef.get().seekTo(2000L);
                    playerRef.get().setPlayWhenReady(true);
                    seekResumeLatch.countDown();
                });
                seekResumeLatch.await(2, TimeUnit.SECONDS);
                Thread.sleep(1200);
                long[] resumedPos = new long[1];
                CountDownLatch p3 = new CountDownLatch(1);
                mainHandler.post(() -> { resumedPos[0] = playerRef.get().getCurrentPosition(); p3.countDown(); });
                p3.await(2, TimeUnit.SECONDS);
                assertTrue("Path B must resume advancing after seek: " + resumedPos[0], resumedPos[0] > 2300L);
            } finally {
                CountDownLatch rel = new CountDownLatch(1);
                mainHandler.post(() -> {
                    if (playerRef.get() != null) playerRef.get().release();
                    rel.countDown();
                });
                rel.await(3, TimeUnit.SECONDS);
            }

            CountDownLatch corruptErrLatch = new CountDownLatch(1);
            AtomicReference<SimpleExoPlayer> corruptPlayerRef = new AtomicReference<>();
            mainHandler.post(() -> {
                SimpleExoPlayer cp = ExoPlayerFactory.newSimpleInstance(targetContext);
                corruptPlayerRef.set(cp);
                cp.addListener(new Player.EventListener() {
                    @Override public void onPlayerError(ExoPlaybackException error) { corruptErrLatch.countDown(); }
                });
                MediaSource cms = new ProgressiveMediaSource.Factory(
                        new DefaultDataSourceFactory(targetContext, "VOX-R108-Harness"))
                        .createMediaSource(Uri.fromFile(corruptMp4));
                cp.setPlayWhenReady(true);
                cp.prepare(cms);
            });
            try {
                assertTrue("Path B corrupt control must fire onPlayerError", corruptErrLatch.await(10, TimeUnit.SECONDS));
            } finally {
                CountDownLatch rel2 = new CountDownLatch(1);
                mainHandler.post(() -> {
                    if (corruptPlayerRef.get() != null) corruptPlayerRef.get().release();
                    rel2.countDown();
                });
                rel2.await(3, TimeUnit.SECONDS);
            }
        } finally {
            // Do not call BrowseActivity.finish(): SmartTube exits VM on root activity finish.
        }
    }
}
