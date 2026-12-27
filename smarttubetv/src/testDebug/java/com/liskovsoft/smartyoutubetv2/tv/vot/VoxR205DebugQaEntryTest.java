package com.liskovsoft.smartyoutubetv2.tv.vot;

import android.content.Context;
import android.content.Intent;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class VoxR205DebugQaEntryTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        VoxTestIntentHooks.clearPendingOfflineQaFixture();
    }

    @Test
    public void testSplashForwardingRejectsDumpProtectedR205Actions() {
        Intent openIntent = new Intent(YandexVotTestReceiver.ACTION_TEST_YANDEX_VOT);
        openIntent.putExtra("action", YandexVotTestReceiver.ACTION_OPEN_QA_SAMPLE_PLAYBACK);
        VoxTestIntentHooks.forwardSplashTestIntent(context, openIntent);
        assertNull("SplashActivity forwarding must NOT set pending QA fixture (DUMP bypass guard)",
                VoxTestIntentHooks.peekPendingOfflineQaFixture());
        assertFalse("SplashActivity forwarding must reject openQaSamplePlayback",
                VoxTestIntentHooks.wasLastSplashForwardAccepted());

        Intent classifyIntent = new Intent(YandexVotTestReceiver.ACTION_TEST_YANDEX_VOT);
        classifyIntent.putExtra("action", YandexVotTestReceiver.ACTION_CLASSIFY_LOCAL_EXIT_DEBUG);
        VoxTestIntentHooks.forwardSplashTestIntent(context, classifyIntent);
        assertFalse("SplashActivity forwarding must reject classifyLocalExitDebug",
                VoxTestIntentHooks.wasLastSplashForwardAccepted());
    }

    @Test
    public void testPrepareOfflineQaFixtureUsesCanonicalFilesDirAndIgnoresArbitraryExtras() throws Exception {
        Intent spoofed = new Intent(YandexVotTestReceiver.ACTION_TEST_YANDEX_VOT);
        spoofed.putExtra("action", YandexVotTestReceiver.ACTION_OPEN_QA_SAMPLE_PLAYBACK);
        spoofed.putExtra("videoId", "https://evil.example.com/payload");
        spoofed.putExtra("uri", "file:///etc/passwd");
        spoofed.putExtra("path", "/sdcard/evil.mp4");

        new YandexVotTestReceiver().onReceive(context, spoofed);
        File prepared = VoxTestIntentHooks.peekPendingOfflineQaFixture();
        assertNotNull("Receiver must stage pending verified fixture on openQaSamplePlayback", prepared);
        String expectedCanonical = new File(new File(context.getFilesDir().getCanonicalFile(), "qa"), "sample_long.mp4")
                .getCanonicalPath();
        assertEquals("Fixture must match exact canonical filesDir/qa/sample_long.mp4",
                expectedCanonical, prepared.getCanonicalPath());
        assertEquals(329142L, prepared.length());
        assertFalse(prepared.getCanonicalPath().contains("evil"));
        assertFalse(prepared.getCanonicalPath().contains("passwd"));

        Video localVideo = VoxTestIntentHooks.buildOfflineLocalVideo(prepared);
        assertTrue("Offline QA Video must set isLocal=true to prevent YouTube network lookup", localVideo.isLocal);
        assertEquals("qa_sample_long", localVideo.videoId);
        assertNotNull("mediaUrl must not be null", localVideo.mediaUrl);
        assertTrue("Expected file: URI, got: " + localVideo.mediaUrl, localVideo.mediaUrl.startsWith("file:"));
        assertTrue("Expected /qa/sample_long.mp4, got: " + localVideo.mediaUrl,
                android.net.Uri.decode(localVideo.mediaUrl).replace('\\', '/').endsWith("/qa/sample_long.mp4"));
    }
}
