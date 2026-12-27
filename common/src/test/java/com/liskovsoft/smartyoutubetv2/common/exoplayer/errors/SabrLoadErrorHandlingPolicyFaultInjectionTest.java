package com.liskovsoft.smartyoutubetv2.common.exoplayer.errors;

import android.content.Context;
import android.net.Uri;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ParserException;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrBackoffError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrPoTokenError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrReloadPlayerError;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.ErrorFixerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VideoLoaderController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.listener.PlayerEventListener;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.EOFException;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic fault-injection tests for SABR load error handling policy and UI terminal state.
 * Covers transient network failures, 5xx, 429 (with Retry-After), 401/403 terminal stop,
 * wrapped SABR control exceptions, and spinner clearing on terminal failure.
 */
@RunWith(RobolectricTestRunner.class)
public class SabrLoadErrorHandlingPolicyFaultInjectionTest {

    private static final DataSpec DUMMY_SPEC = new DataSpec(Uri.parse("https://rr1---sn-primary.googlevideo.com/videoplayback"));

    private static InvalidResponseCodeException httpError(int code, Map<String, List<String>> headers) {
        return new InvalidResponseCodeException(code, "HTTP " + code, headers, DUMMY_SPEC);
    }

    @Test
    public void transientSocketTimeoutAndEof_areBounded() {
        SabrDefaultLoadErrorHandlingPolicy policy = new SabrDefaultLoadErrorHandlingPolicy();
        IOException timeout = new SocketTimeoutException("connect timed out");
        IOException eof = new EOFException("unexpected EOF");
        IOException reset = new ConnectException("Connection reset by peer");

        for (int attempt = 1; attempt <= DashDefaultLoadErrorHandlingPolicy.MAX_GENERIC_RETRIES; attempt++) {
            assertTrue("Timeout attempt " + attempt + " should retry",
                    policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, timeout, attempt) >= 0);
            assertTrue("EOF attempt " + attempt + " should retry",
                    policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, eof, attempt) >= 0);
            assertTrue("Reset attempt " + attempt + " should retry",
                    policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, reset, attempt) >= 0);
        }

        int exhausted = DashDefaultLoadErrorHandlingPolicy.MAX_GENERIC_RETRIES + 1;
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, timeout, exhausted));
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, eof, exhausted));
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, reset, exhausted));
    }

    @Test
    public void transient5xx_areBoundedAndNeverBlacklistTrack() {
        SabrDefaultLoadErrorHandlingPolicy policy = new SabrDefaultLoadErrorHandlingPolicy();
        InvalidResponseCodeException err503 = httpError(503, Collections.emptyMap());

        assertEquals(C.TIME_UNSET, policy.getBlacklistDurationMsFor(C.DATA_TYPE_MEDIA, 50L, err503, 1));
        for (int attempt = 1; attempt <= DashDefaultLoadErrorHandlingPolicy.MAX_SERVER_ERROR_RETRIES; attempt++) {
            assertTrue(policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err503, attempt) > 0);
        }
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(
                C.DATA_TYPE_MEDIA, 50L, err503, DashDefaultLoadErrorHandlingPolicy.MAX_SERVER_ERROR_RETRIES + 1));
    }

    @Test
    public void http401And403_stopTerminallyWithoutRetries() {
        SabrDefaultLoadErrorHandlingPolicy policy = new SabrDefaultLoadErrorHandlingPolicy();
        InvalidResponseCodeException err401 = httpError(401, Collections.emptyMap());
        InvalidResponseCodeException err403 = httpError(403, Collections.emptyMap());

        assertEquals("HTTP 401 must stop terminally on first failure",
                C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err401, 1));
        assertEquals("HTTP 403 must stop terminally on first failure",
                C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err403, 1));
    }

    @Test
    public void http429_honorsBoundedRetryAfterAndStopsOnExcessiveOrExhausted() {
        SabrDefaultLoadErrorHandlingPolicy policy = new SabrDefaultLoadErrorHandlingPolicy();

        InvalidResponseCodeException err429WithRetryAfter = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("6")));
        assertEquals(6_000L, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err429WithRetryAfter, 1));

        InvalidResponseCodeException err429HugeRetryAfter = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("120")));
        assertEquals("Excessive Retry-After must stop terminally instead of hanging",
                C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err429HugeRetryAfter, 1));

        InvalidResponseCodeException err429OverflowRetryAfter = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("18446744073709552")));
        assertEquals("Overflowing Retry-After must stop terminally",
                C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err429OverflowRetryAfter, 1));

        InvalidResponseCodeException err429Plain = httpError(429, Collections.emptyMap());
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(
                C.DATA_TYPE_MEDIA, 50L, err429Plain, DashDefaultLoadErrorHandlingPolicy.MAX_RATE_LIMIT_RETRIES + 1));
    }

    @Test
    public void gapA_dashAndSabr_honor20sDelta_30vs31_hugeDigits_httpDates_503_andWait5SecPriority() {
        final long fixedNowMs = 1798020000_000L; // 2026-12-23T10:00:00Z
        DashDefaultLoadErrorHandlingPolicy dash = new DashDefaultLoadErrorHandlingPolicy(() -> fixedNowMs);
        SabrDefaultLoadErrorHandlingPolicy sabr = new SabrDefaultLoadErrorHandlingPolicy(() -> fixedNowMs);

        // 1. 20s delta on both DASH and SABR
        InvalidResponseCodeException err20 = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("20")));
        assertEquals(20_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err20, 1));
        assertEquals(20_000L, sabr.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err20, 1));

        // 2. 30s accepted, 31s terminal
        InvalidResponseCodeException err30 = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("30")));
        InvalidResponseCodeException err31 = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("31")));
        assertEquals(30_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err30, 1));
        assertEquals(C.TIME_UNSET, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err31, 1));
        assertEquals(30_000L, sabr.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err30, 1));
        assertEquals(C.TIME_UNSET, sabr.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err31, 1));

        // 3. Zero / absent / malformed -> conservative 1s/2s/4s/8s backoff
        InvalidResponseCodeException errZero = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("0")));
        InvalidResponseCodeException errMalformed = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("not-a-date")));
        InvalidResponseCodeException errNegative = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("-5")));
        assertEquals(1_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errZero, 1));
        assertEquals(1_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errMalformed, 1));
        assertEquals(1_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errNegative, 1));

        // 4. Huge all-digit string outside Long.MAX_VALUE -> terminal
        InvalidResponseCodeException errHugeDigits = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("99999999999999999999999")));
        assertEquals(C.TIME_UNSET, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errHugeDigits, 1));
        assertEquals(C.TIME_UNSET, sabr.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errHugeDigits, 1));

        // 5. UTC HTTP-date (with comma, must not split on comma)
        InvalidResponseCodeException errDate20 = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("Wed, 23 Dec 2026 10:00:20 GMT")));
        InvalidResponseCodeException errDate31 = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("Wed, 23 Dec 2026 10:00:31 GMT")));
        InvalidResponseCodeException errDatePast = httpError(429,
                Collections.singletonMap("Retry-After", Collections.singletonList("Wed, 23 Dec 2026 09:59:50 GMT")));
        assertEquals(20_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errDate20, 1));
        assertEquals(20_000L, sabr.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errDate20, 1));
        assertEquals(C.TIME_UNSET, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errDate31, 1));
        assertEquals(1_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errDatePast, 1));

        // 6. Duplicate/conflicting headers -> conservative max, or terminal if any > 30s
        InvalidResponseCodeException errDup = httpError(429,
                Collections.singletonMap("Retry-After", java.util.Arrays.asList("5", "20")));
        InvalidResponseCodeException errDupOver = httpError(429,
                Collections.singletonMap("Retry-After", java.util.Arrays.asList("5", "45")));
        assertEquals(20_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errDup, 1));
        assertEquals(C.TIME_UNSET, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, errDupOver, 1));

        // 7. HTTP 503 with Retry-After
        InvalidResponseCodeException err503WithDelay = httpError(503,
                Collections.singletonMap("Retry-After", Collections.singletonList("12")));
        InvalidResponseCodeException err503Over = httpError(503,
                Collections.singletonMap("Retry-After", Collections.singletonList("35")));
        assertEquals(12_000L, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err503WithDelay, 1));
        assertEquals(C.TIME_UNSET, dash.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, err503Over, 1));

        // 8. "Wait 5 sec" must NOT bypass 401/403, SabrPropagationError, or exhausted retries
        IOException wait5With403 = new IOException("Wait 5 sec", httpError(403, Collections.emptyMap()));
        IOException wait5WithReload = new IOException("Wait 5 sec", new SabrReloadPlayerError("tok"));
        IOException wait5Plain = new IOException("Wait 5 sec");
        assertEquals(C.TIME_UNSET, sabr.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, wait5With403, 1));
        assertEquals(C.TIME_UNSET, sabr.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, wait5WithReload, 1));
        assertEquals(5_000L, sabr.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 50L, wait5Plain, 1));
        assertEquals(C.TIME_UNSET, sabr.getRetryDelayMsFor(
                C.DATA_TYPE_MEDIA, 50L, wait5Plain, DashDefaultLoadErrorHandlingPolicy.MAX_GENERIC_RETRIES + 1));
    }

    @Test
    public void wrappedSabrControlErrorsAndParserErrors_stopTerminally() {
        SabrDefaultLoadErrorHandlingPolicy policy = new SabrDefaultLoadErrorHandlingPolicy();
        IOException deepReload = new IOException("wrapper",
                new RuntimeException("inner", new SabrReloadPlayerError("tok_123")));
        IOException deepBackoff = new IOException("wrapper",
                new RuntimeException("inner", new SabrBackoffError(30_000)));
        IOException deepPoToken = new IOException("wrapper",
                new RuntimeException("inner", new SabrPoTokenError("pot_err")));
        IOException deepParser = new IOException("wrapper", new ParserException("bad ump"));

        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 10L, deepReload, 1));
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 10L, deepBackoff, 1));
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 10L, deepPoToken, 1));
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(C.DATA_TYPE_MEDIA, 10L, deepParser, 1));
    }

    @Test
    public void terminal403InErrorFixer_clearsBufferingSpinnerAndStopsPlayback() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicBoolean spinnerShown = new AtomicBoolean(true);
        AtomicBoolean playWhenReady = new AtomicBoolean(true);
        AtomicInteger reloadCalls = new AtomicInteger(0);
        Video video = new Video();
        video.videoId = "v120_403_vid";

        PlaybackView player = (PlaybackView) Proxy.newProxyInstance(
                PlaybackView.class.getClassLoader(),
                new Class<?>[]{PlaybackView.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "showProgressBar":
                            spinnerShown.set((Boolean) args[0]);
                            return null;
                        case "setPlayWhenReady":
                            playWhenReady.set((Boolean) args[0]);
                            return null;
                        case "getPlayWhenReady":
                            return playWhenReady.get();
                        case "getPositionMs":
                            return 15_000L;
                        case "isEmbed":
                            return false;
                        default:
                            Class<?> ret = method.getReturnType();
                            if (ret == boolean.class) return false;
                            if (ret == int.class) return 0;
                            if (ret == long.class) return 0L;
                            if (ret == float.class) return 0f;
                            return null;
                    }
                }
        );

        ErrorFixerController controller = new ErrorFixerController() {
            @Override
            public Context getContext() {
                return context;
            }

            @Override
            public PlaybackView getPlayer() {
                return player;
            }

            @Override
            public Video getVideo() {
                return video;
            }
        };

        VideoLoaderController loader = new VideoLoaderController() {
            @Override
            public void reloadVideo() {
                reloadCalls.incrementAndGet();
            }

            @Override
            public void restartEngine() {
                reloadCalls.incrementAndGet();
            }
        };

        Field fLoader = ErrorFixerController.class.getDeclaredField("mVideoLoaderController");
        fLoader.setAccessible(true);
        fLoader.set(controller, loader);

        InvalidResponseCodeException err403 = httpError(403, Collections.emptyMap());
        Method runAction = ErrorFixerController.class.getDeclaredMethod(
                "runEngineErrorAction", int.class, int.class, Throwable.class);
        runAction.setAccessible(true);

        // First 403 triggers recoverable cache reset; second 403 is terminal
        runAction.invoke(controller, PlayerEventListener.ERROR_TYPE_SOURCE, PlayerEventListener.RENDERER_INDEX_UNKNOWN, err403);
        runAction.invoke(controller, PlayerEventListener.ERROR_TYPE_SOURCE, PlayerEventListener.RENDERER_INDEX_UNKNOWN, err403);

        assertFalse("Terminal 403 must clear buffering spinner", spinnerShown.get());
        assertFalse("Terminal 403 must stop playWhenReady", playWhenReady.get());
        assertEquals("Terminal 403 must not trigger another reload", 1, reloadCalls.get());
    }
}
