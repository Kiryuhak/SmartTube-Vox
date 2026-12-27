package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.Clock
import androidx.media3.common.util.HandlerWrapper
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxMedia3SabrMediaPeriod
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxMedia3SabrMediaSource
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxSabrCdnSelector
import com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxSabrTransportPolicy
import com.newtube.sabr.SabrException
import com.newtube.sabr.SabrFixtures
import com.newtube.sabr.SabrStreamInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Collections
import java.util.PriorityQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 32])
@LooperMode(LooperMode.Mode.PAUSED)
class VoxSabrTransportClosureTest {

    @After
    fun tearDown() {
        VoxSabrCdnSelector.clearFailedNetworks()
    }

    /** Deterministic injectable Media3 Clock driving Looper-hosted HandlerWrapper tasks in milliseconds. */
    private class TestClock(initialMs: Long = 1000L) : Clock {
        private val nowMs = AtomicLong(initialMs)
        private val seq = AtomicLong(0L)
        private val tasks = PriorityQueue<ScheduledTask>(compareBy<ScheduledTask> { it.atMs }.thenBy { it.order })

        private data class ScheduledTask(val atMs: Long, val order: Long, val target: Handler, val runnable: Runnable)

        override fun currentTimeMillis(): Long = nowMs.get()
        override fun elapsedRealtime(): Long = nowMs.get()
        override fun uptimeMillis(): Long = nowMs.get()
        override fun nanoTime(): Long = nowMs.get() * 1_000_000L
        override fun onThreadBlocked() {}

        @Synchronized
        fun advanceBy(deltaMs: Long) {
            val targetTime = nowMs.get() + deltaMs
            while (true) {
                val next = tasks.peek() ?: break
                if (next.atMs > targetTime) break
                tasks.poll()
                if (next.atMs > nowMs.get()) {
                    nowMs.set(next.atMs)
                }
                next.target.post(next.runnable)
            }
            nowMs.set(targetTime)
            shadowOf(Looper.getMainLooper()).idle()
        }

        override fun createHandler(looper: Looper, callback: Handler.Callback?): HandlerWrapper {
            val delegate = Handler(looper, callback)
            return object : HandlerWrapper {
                override fun getLooper(): Looper = looper
                override fun hasMessages(what: Int): Boolean = delegate.hasMessages(what)
                override fun obtainMessage(what: Int): HandlerWrapper.Message =
                    throw UnsupportedOperationException()
                override fun obtainMessage(what: Int, obj: Any?): HandlerWrapper.Message =
                    throw UnsupportedOperationException()
                override fun obtainMessage(what: Int, arg1: Int, arg2: Int): HandlerWrapper.Message =
                    throw UnsupportedOperationException()
                override fun obtainMessage(what: Int, arg1: Int, arg2: Int, obj: Any?): HandlerWrapper.Message =
                    throw UnsupportedOperationException()
                override fun sendMessageAtFrontOfQueue(message: HandlerWrapper.Message): Boolean =
                    throw UnsupportedOperationException()
                override fun sendEmptyMessage(what: Int): Boolean = delegate.sendEmptyMessage(what)
                override fun sendEmptyMessageDelayed(what: Int, delayMs: Int): Boolean =
                    delegate.sendEmptyMessageDelayed(what, delayMs.toLong())
                override fun sendEmptyMessageAtTime(what: Int, uptimeMs: Long): Boolean =
                    delegate.sendEmptyMessageAtTime(what, uptimeMs)
                override fun removeMessages(what: Int) = delegate.removeMessages(what)
                override fun removeCallbacksAndMessages(token: Any?) {
                    synchronized(this@TestClock) {
                        if (token == null) {
                            tasks.removeAll { it.target == delegate }
                        }
                    }
                    delegate.removeCallbacksAndMessages(token)
                }
                override fun post(runnable: Runnable): Boolean = delegate.post(runnable)
                override fun postDelayed(runnable: Runnable, delayMs: Long): Boolean {
                    synchronized(this@TestClock) {
                        tasks.add(ScheduledTask(nowMs.get() + delayMs, seq.incrementAndGet(), delegate, runnable))
                    }
                    return true
                }
                override fun postAtFrontOfQueue(runnable: Runnable): Boolean = delegate.postAtFrontOfQueue(runnable)
            }
        }
    }

    private fun startPeriod(
        info: SabrStreamInfo,
        factory: DataSource.Factory,
        clock: Clock = Clock.DEFAULT
    ): Triple<VoxMedia3SabrMediaPeriod, Array<SampleStream?>, AtomicInteger> {
        val loadErrorCount = AtomicInteger(0)
        val source = VoxMedia3SabrMediaSource(
            info,
            factory,
            DefaultBandwidthMeter.Builder(RuntimeEnvironment.getApplication()).build(),
            clock
        )
        source.prepareSource({ _, _ -> }, null, PlayerId.UNSET)
        val periodId = MediaSource.MediaPeriodId(Any())
        val dispatcher = MediaSourceEventListener.EventDispatcher().withParameters(0, periodId)
        dispatcher.addEventListener(
            Handler(Looper.getMainLooper()),
            object : MediaSourceEventListener {
                override fun onLoadError(
                    windowIndex: Int,
                    mediaPeriodId: MediaSource.MediaPeriodId?,
                    loadEventInfo: LoadEventInfo,
                    mediaLoadData: MediaLoadData,
                    error: IOException,
                    wasCanceled: Boolean
                ) {
                    loadErrorCount.incrementAndGet()
                    assertFalse(loadEventInfo.uri.toString().contains("googlevideo.com"))
                    assertFalse(loadEventInfo.uri.toString().contains("127.0.0.1"))
                }
            }
        )
        val period = VoxMedia3SabrMediaPeriod(
            info,
            factory,
            DefaultBandwidthMeter.Builder(RuntimeEnvironment.getApplication()).build(),
            DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            dispatcher,
            PlayerId.UNSET,
            source,
            clock
        )
        val streams = arrayOfNulls<SampleStream>(period.trackGroups.length)
        period.prepare(object : MediaPeriod.Callback {
            override fun onPrepared(mediaPeriod: MediaPeriod) {}
            override fun onContinueLoadingRequested(sourcePeriod: MediaPeriod) {
                if (!period.isReleased && period.fatalError == null) {
                    period.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0L).setPlaybackSpeed(1f).build())
                }
            }
        }, 0L)
        val selections = Array<ExoTrackSelection>(period.trackGroups.length) { i ->
            FixedTrackSelection(period.trackGroups.get(i), 0)
        }
        period.selectTracks(selections, BooleanArray(selections.size), streams, BooleanArray(selections.size), 0L)
        return Triple(period, streams, loadErrorCount)
    }

    private fun await(period: VoxMedia3SabrMediaPeriod, timeoutMs: Long = 3000L, cond: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!cond() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
        }
        assertTrue("Timed out awaiting period condition (fatal=${period.fatalError})", cond())
    }

    private fun awaitClockMeasureOwnerMaxMs(
        period: VoxMedia3SabrMediaPeriod,
        clock: TestClock,
        stepMs: Long = 25L,
        maxSteps: Int = 80,
        cond: () -> Boolean
    ): Long {
        var maxOwnerBlockMs = 0L
        for (i in 0 until maxSteps) {
            val t0 = System.nanoTime()
            shadowOf(Looper.getMainLooper()).idle()
            val dt0 = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            if (dt0 > maxOwnerBlockMs) maxOwnerBlockMs = dt0
            if (cond()) return maxOwnerBlockMs
            Thread.sleep(5)
            val t1 = System.nanoTime()
            clock.advanceBy(stepMs)
            val dt1 = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1)
            if (dt1 > maxOwnerBlockMs) maxOwnerBlockMs = dt1
            if (cond()) return maxOwnerBlockMs
        }
        assertTrue("Timed out awaiting clock condition (fatal=${period.fatalError})", cond())
        return maxOwnerBlockMs
    }

    private fun readHttpRequestHeadersAndDiscardBody(input: InputStream): String {
        val buf = ByteArray(4096)
        var total = 0
        val out = StringBuilder()
        while (total < 16384) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            out.append(String(buf, 0, n, StandardCharsets.US_ASCII))
            val s = out.toString()
            val headerEnd = s.indexOf("\r\n\r\n")
            if (headerEnd >= 0) {
                var contentLen = 0
                for (line in s.substring(0, headerEnd).split("\r\n")) {
                    if (line.lowercase().startsWith("content-length:")) {
                        contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }
                val bodyAlready = s.length - (headerEnd + 4)
                var remaining = contentLen - bodyAlready
                while (remaining > 0) {
                    val r = input.read(buf, 0, Math.min(buf.size, remaining))
                    if (r <= 0) break
                    remaining -= r
                }
                break
            }
        }
        return out.toString()
    }

    @Test
    fun twoListenerLoopback_blocksAll3xxRedirectsWithoutHittingDestination() {
        val codes = listOf(301, 302, 303, 307, 308)
        for (code in codes) {
            ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { redirectServer ->
                ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { destinationServer ->
                    val targets = listOf(
                        "same_origin_path" to "http://127.0.0.1:${redirectServer.localPort}/other",
                        "cross_port" to "http://127.0.0.1:${destinationServer.localPort}/videoplayback",
                        "cross_host" to "http://localhost:${destinationServer.localPort}/videoplayback",
                        "cross_protocol" to "https://127.0.0.1:${destinationServer.localPort}/videoplayback"
                    )
                    for ((label, locationTarget) in targets) {
                        val redirectHits = AtomicInteger(0)
                        val sameOriginOtherHits = AtomicInteger(0)
                        val destinationRequestCount = AtomicInteger(0)
                        val acceptRunning = AtomicBoolean(true)

                        val destThread = Thread {
                            destinationServer.soTimeout = 50
                            while (acceptRunning.get()) {
                                try {
                                    destinationServer.accept().use { sock ->
                                        destinationRequestCount.incrementAndGet()
                                        readHttpRequestHeadersAndDiscardBody(sock.getInputStream())
                                        val body = byteArrayOf(1, 2, 3, 4)
                                        val resp = ("HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: application/vnd.yt-ump\r\n" +
                                            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                                            .toByteArray(StandardCharsets.US_ASCII)
                                        sock.getOutputStream().write(resp)
                                        sock.getOutputStream().write(body)
                                        sock.getOutputStream().flush()
                                    }
                                } catch (_: SocketTimeoutException) {
                                } catch (_: IOException) {
                                }
                            }
                        }
                        destThread.isDaemon = true
                        destThread.start()

                        val redirectThread = Thread {
                            redirectServer.soTimeout = 50
                            while (acceptRunning.get()) {
                                try {
                                    redirectServer.accept().use { sock ->
                                        val reqText = readHttpRequestHeadersAndDiscardBody(sock.getInputStream())
                                        val hitNum = redirectHits.incrementAndGet()
                                        if (reqText.contains(" /other ")) {
                                            sameOriginOtherHits.incrementAndGet()
                                            val body = byteArrayOf(5, 6)
                                            val okResp = ("HTTP/1.1 200 OK\r\n" +
                                                "Content-Type: application/vnd.yt-ump\r\n" +
                                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                                                .toByteArray(StandardCharsets.US_ASCII)
                                            sock.getOutputStream().write(okResp)
                                            sock.getOutputStream().write(body)
                                            sock.getOutputStream().flush()
                                        } else {
                                            val resp = ("HTTP/1.1 $code Redirect\r\n" +
                                                "Location: $locationTarget\r\n" +
                                                "Content-Length: 0\r\nConnection: close\r\n\r\n")
                                                .toByteArray(StandardCharsets.US_ASCII)
                                            sock.getOutputStream().write(resp)
                                            sock.getOutputStream().flush()
                                        }
                                        assertTrue(hitNum >= 1)
                                    }
                                } catch (_: SocketTimeoutException) {
                                } catch (_: IOException) {
                                }
                            }
                        }
                        redirectThread.isDaemon = true
                        redirectThread.start()

                        val factory = VoxSabrTransportPolicy.createLoopbackTestHttpFactory(1000, 1000)
                        val ds = factory.createDataSource()
                        val spec = DataSpec.Builder()
                            .setUri("http://127.0.0.1:${redirectServer.localPort}/videoplayback")
                            .setHttpMethod(DataSpec.HTTP_METHOD_POST)
                            .setHttpBody(byteArrayOf(10, 20, 30))
                            .build()
                        try {
                            ds.open(spec)
                            throw AssertionError("Expected HTTP $code ($label) redirect to fail closed")
                        } catch (e: SabrException) {
                            assertEquals("Expected http_redirect_blocked for HTTP $code ($label)", "http_redirect_blocked", e.reason)
                            assertEquals(code, e.httpStatus)
                        } finally {
                            ds.close()
                            acceptRunning.set(false)
                            redirectThread.join(1500)
                            destThread.join(1500)
                        }
                        assertEquals("Destination server MUST receive 0 requests on HTTP $code ($label)", 0, destinationRequestCount.get())
                        assertEquals("Same-origin /other MUST receive 0 follow-up requests on HTTP $code ($label)", 0, sameOriginOtherHits.get())
                    }
                }
            }
        }
    }

    @Test
    fun negativeControl_followRedirectsEnabledHitsDestinationServer() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { redirectServer ->
            ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { destinationServer ->
                val destinationRequestCount = AtomicInteger(0)
                val acceptRunning = AtomicBoolean(true)

                val destThread = Thread {
                    destinationServer.soTimeout = 50
                    while (acceptRunning.get()) {
                        try {
                            destinationServer.accept().use { sock ->
                                destinationRequestCount.incrementAndGet()
                                readHttpRequestHeadersAndDiscardBody(sock.getInputStream())
                                val body = byteArrayOf(1, 2, 3)
                                val resp = ("HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/vnd.yt-ump\r\n" +
                                    "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray(StandardCharsets.US_ASCII)
                                sock.getOutputStream().write(resp)
                                sock.getOutputStream().write(body)
                                sock.getOutputStream().flush()
                            }
                        } catch (_: SocketTimeoutException) {
                        } catch (_: IOException) {
                        }
                    }
                }
                destThread.isDaemon = true
                destThread.start()

                val redirectThread = Thread {
                    redirectServer.soTimeout = 50
                    while (acceptRunning.get()) {
                        try {
                            redirectServer.accept().use { sock ->
                                readHttpRequestHeadersAndDiscardBody(sock.getInputStream())
                                val resp = ("HTTP/1.1 302 Found\r\n" +
                                    "Location: http://127.0.0.1:${destinationServer.localPort}/videoplayback\r\n" +
                                    "Content-Length: 0\r\nConnection: close\r\n\r\n")
                                    .toByteArray(StandardCharsets.US_ASCII)
                                sock.getOutputStream().write(resp)
                                sock.getOutputStream().flush()
                            }
                        } catch (_: SocketTimeoutException) {
                        } catch (_: IOException) {
                        }
                    }
                }
                redirectThread.isDaemon = true
                redirectThread.start()

                try {
                    val conn = URL("http://127.0.0.1:${redirectServer.localPort}/videoplayback")
                        .openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = true
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.outputStream.use { it.write(byteArrayOf(1, 2, 3)) }
                    val code = conn.responseCode
                    conn.disconnect()
                    assertEquals(200, code)
                    assertTrue("Negative control with instanceFollowRedirects=true must hit destination server",
                        destinationRequestCount.get() >= 1)
                } finally {
                    acceptRunning.set(false)
                    redirectThread.join(1500)
                    destThread.join(1500)
                }
            }
        }
    }

    @Test
    fun productionPolicy_wrapProductionRejectsArbitraryAndLoopbackFactories() {
        val wrapProdMethod = VoxSabrTransportPolicy::class.java.getMethod(
            "wrapProduction",
            DataSource.Factory::class.java
        )
        val safeInterface = Class.forName(
            "com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxRedirectSafeTransportFactory"
        )
        val noRedirectFactoryClass = Class.forName(
            "com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr.VoxNoRedirectHttpDataSource\$Factory"
        )
        assertTrue(safeInterface.isAssignableFrom(noRedirectFactoryClass))

        val prodFactory = VoxSabrTransportPolicy.createDefaultHttpFactory(500, 500)
        val wrappedProd = wrapProdMethod.invoke(null, prodFactory)
        assertNotNull(wrappedProd)

        val arbitraryDefaultHttp = DefaultHttpDataSource.Factory()
        val rawArbitrary = DataSource.Factory { throw UnsupportedOperationException() }
        val loopbackPolicy = VoxSabrTransportPolicy.createLoopbackTestHttpFactory(500, 500)

        for (rejected in listOf(arbitraryDefaultHttp, rawArbitrary, loopbackPolicy)) {
            var threw = false
            try {
                wrapProdMethod.invoke(null, rejected)
            } catch (ite: InvocationTargetException) {
                assertTrue(ite.targetException is IllegalArgumentException)
                threw = true
            }
            assertTrue("wrapProduction MUST fail closed for ${rejected.javaClass.name}", threw)
        }

        var wrapRejectedDefaultHttp = false
        try {
            VoxSabrTransportPolicy.wrap(arbitraryDefaultHttp)
        } catch (_: IllegalArgumentException) {
            wrapRejectedDefaultHttp = true
        }
        assertTrue("wrap() MUST reject raw DefaultHttpDataSource.Factory", wrapRejectedDefaultHttp)
    }

    @Test
    fun watchdogF2_blockingCloseDoesNotBlockOwnerThreadAndFailsClosedWithoutRetry() {
        val base = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false, false, null, 2, 0)
        val info = base.info.withTimeouts(50L, 200L, 2000L)
        val clock = TestClock(10_000L)
        val openCalls = AtomicInteger(0)
        val closeCalls = AtomicInteger(0)
        val releaseBlockingClose = CountDownLatch(1)

        val blockingCloseFactory = DataSource.Factory {
            object : DataSource {
                @Volatile var closed = false
                override fun addTransferListener(transferListener: TransferListener) {}
                override fun open(dataSpec: DataSpec): Long {
                    openCalls.incrementAndGet()
                    while (!closed) Thread.sleep(5)
                    throw IOException("unblocked_after_close_flag")
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
                override fun getUri(): Uri? = null
                override fun getResponseHeaders(): Map<String, List<String>> =
                    Collections.singletonMap("Content-Type", Collections.singletonList("application/vnd.yt-ump"))
                override fun close() {
                    closeCalls.incrementAndGet()
                    closed = true
                    releaseBlockingClose.await(3, TimeUnit.SECONDS)
                }
            }
        }

        val (period, _, _) = startPeriod(info, blockingCloseFactory, clock)
        try {
            period.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0L).setPlaybackSpeed(1f).build())
            val maxOwnerMs = awaitClockMeasureOwnerMaxMs(period, clock, stepMs = 25L, maxSteps = 80) {
                period.fatalError != null
            }
            assertTrue("Owner/watchdog thread MUST NOT block on source.close() (maxOwnerMs=$maxOwnerMs)",
                maxOwnerMs < 350L)
            assertEquals("transport_close_blocked", period.fatalError!!.reason)
            assertTrue("Must fail closed without retrying while close blocked (openCalls=${openCalls.get()})",
                openCalls.get() <= 2)
            assertEquals("Must dispatch close at most once per active load",
                openCalls.get(), closeCalls.get())
        } finally {
            releaseBlockingClose.countDown()
            period.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun watchdogF2_nonCooperativeIgnoredCloseFailsClosedWithoutOverlappingWorker() {
        val base = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false, false, null, 2, 0)
        val info = base.info.withTimeouts(50L, 200L, 2000L)
        val clock = TestClock(20_000L)
        val openCalls = AtomicInteger(0)
        val closeCalls = AtomicInteger(0)
        val unblockZombieWorker = CountDownLatch(1)

        val nonCooperativeFactory = DataSource.Factory {
            object : DataSource {
                override fun addTransferListener(transferListener: TransferListener) {}
                override fun open(dataSpec: DataSpec): Long {
                    openCalls.incrementAndGet()
                    unblockZombieWorker.await(3, TimeUnit.SECONDS)
                    throw IOException("zombie_finally_released")
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
                override fun getUri(): Uri? = null
                override fun getResponseHeaders(): Map<String, List<String>> =
                    Collections.singletonMap("Content-Type", Collections.singletonList("application/vnd.yt-ump"))
                override fun close() {
                    closeCalls.incrementAndGet()
                }
            }
        }

        val (period, _, _) = startPeriod(info, nonCooperativeFactory, clock)
        try {
            period.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0L).setPlaybackSpeed(1f).build())
            awaitClockMeasureOwnerMaxMs(period, clock, stepMs = 25L, maxSteps = 80) {
                period.fatalError != null
            }
            assertEquals("non_cooperative_worker_alive", period.fatalError!!.reason)
            val opensAtFail = openCalls.get()
            assertFalse(period.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0L).setPlaybackSpeed(1f).build()))
            clock.advanceBy(200L)
            assertEquals("Must NEVER start overlapping worker while old worker is alive", opensAtFail, openCalls.get())
        } finally {
            unblockZombieWorker.countDown()
            period.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun watchdogF2_closeExceptionCapturedAndNotSwallowed() {
        val base = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false, false, null, 1, 0)
        val info = base.info.withTimeouts(50L, 200L, 2000L)
        val clock = TestClock(30_000L)
        val throwingCloseFactory = DataSource.Factory {
            object : DataSource {
                @Volatile var closed = false
                override fun addTransferListener(transferListener: TransferListener) {}
                override fun open(dataSpec: DataSpec): Long {
                    while (!closed) Thread.sleep(5)
                    throw IOException("unblocked")
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
                override fun getUri(): Uri? = null
                override fun getResponseHeaders(): Map<String, List<String>> =
                    Collections.singletonMap("Content-Type", Collections.singletonList("application/vnd.yt-ump"))
                override fun close() {
                    closed = true
                    throw IOException("close_boom")
                }
            }
        }

        val (period, _, _) = startPeriod(info, throwingCloseFactory, clock)
        try {
            period.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0L).setPlaybackSpeed(1f).build())
            awaitClockMeasureOwnerMaxMs(period, clock, stepMs = 25L, maxSteps = 80) {
                period.fatalError != null
            }
            val stream = period.activeStreams[0]
            val field = stream.javaClass.getDeclaredField("lastCloseException")
            field.isAccessible = true
            val captured = field.get(stream) as? Throwable
            assertNotNull("closeException MUST be captured and never silently swallowed", captured)
            assertTrue(captured!!.message!!.contains("close_boom"))
        } finally {
            period.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun watchdogF2_cancelRaceBeforeOpenAndBeforeRead_neverEntersOpenOrRead() {
        val base = SabrFixtures({ name -> javaClass.getResourceAsStream("/$name") }, false)

        val openEnteredA = AtomicInteger(0)
        val periodRefA = AtomicReference<VoxMedia3SabrMediaPeriod>()
        val raceBeforeOpenFactory = DataSource.Factory {
            for (stream in periodRefA.get().activeStreams) {
                val activeLoadField = stream.javaClass.getDeclaredField("activeLoad")
                activeLoadField.isAccessible = true
                val load = activeLoadField.get(stream)
                if (load != null) {
                    load.javaClass.getMethod("cancelLoad").invoke(load)
                }
            }
            object : DataSource {
                override fun addTransferListener(transferListener: TransferListener) {}
                override fun open(dataSpec: DataSpec): Long {
                    openEnteredA.incrementAndGet()
                    return C.LENGTH_UNSET.toLong()
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
                override fun getUri(): Uri? = Uri.parse(SabrFixtures.ENDPOINT)
                override fun getResponseHeaders(): Map<String, List<String>> =
                    Collections.singletonMap("Content-Type", Collections.singletonList("application/vnd.yt-ump"))
                override fun close() {}
            }
        }
        val (pA, _, _) = startPeriod(base.info, raceBeforeOpenFactory)
        periodRefA.set(pA)
        try {
            pA.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0L).setPlaybackSpeed(1f).build())
            await(pA) { !pA.isLoading }
            assertEquals("open() MUST NEVER be entered after cancel before open", 0, openEnteredA.get())
        } finally {
            pA.release()
        }

        val readEnteredB = AtomicInteger(0)
        val periodRefB = AtomicReference<VoxMedia3SabrMediaPeriod>()
        val raceBeforeReadFactory = DataSource.Factory {
            object : DataSource {
                override fun addTransferListener(transferListener: TransferListener) {}
                override fun open(dataSpec: DataSpec): Long {
                    for (stream in periodRefB.get().activeStreams) {
                        val activeLoadField = stream.javaClass.getDeclaredField("activeLoad")
                        activeLoadField.isAccessible = true
                        val load = activeLoadField.get(stream)
                        if (load != null) {
                            load.javaClass.getMethod("cancelLoad").invoke(load)
                        }
                    }
                    return C.LENGTH_UNSET.toLong()
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    readEnteredB.incrementAndGet()
                    return -1
                }
                override fun getUri(): Uri? = Uri.parse(SabrFixtures.ENDPOINT)
                override fun getResponseHeaders(): Map<String, List<String>> =
                    Collections.singletonMap("Content-Type", Collections.singletonList("application/vnd.yt-ump"))
                override fun close() {}
            }
        }
        val (pB, _, _) = startPeriod(base.info, raceBeforeReadFactory)
        periodRefB.set(pB)
        try {
            pB.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(0L).setPlaybackSpeed(1f).build())
            await(pB) { !pB.isLoading }
            assertEquals("read() MUST NEVER be entered after cancel before read", 0, readEnteredB.get())
        } finally {
            pB.release()
        }
    }

    @Test
    fun loopbackTransport_slowHeadersSlowBodyAndMidBodyDisconnect() {
        val factory = VoxSabrTransportPolicy.createLoopbackTestHttpFactory(150, 150)

        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { slowHeaderServer ->
            val releaseSlowHeader = CountDownLatch(1)
            val t = Thread {
                try {
                    slowHeaderServer.accept().use { sock ->
                        readHttpRequestHeadersAndDiscardBody(sock.getInputStream())
                        releaseSlowHeader.await(3, TimeUnit.SECONDS)
                    }
                } catch (_: IOException) {
                }
            }
            t.isDaemon = true
            t.start()
            val ds = factory.createDataSource()
            try {
                ds.open(
                    DataSpec.Builder()
                        .setUri("http://127.0.0.1:${slowHeaderServer.localPort}/videoplayback")
                        .setHttpMethod(DataSpec.HTTP_METHOD_POST)
                        .setHttpBody(byteArrayOf(1, 2, 3))
                        .build()
                )
                throw AssertionError("Expected timeout on slow headers")
            } catch (_: IOException) {
            } finally {
                releaseSlowHeader.countDown()
                ds.close()
                t.join(1500)
            }
        }

        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { slowBodyServer ->
            val releaseSlowBody = CountDownLatch(1)
            val t = Thread {
                try {
                    slowBodyServer.accept().use { sock ->
                        readHttpRequestHeadersAndDiscardBody(sock.getInputStream())
                        val headers = ("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/vnd.yt-ump\r\n" +
                            "Content-Length: 100\r\nConnection: close\r\n\r\n")
                            .toByteArray(StandardCharsets.US_ASCII)
                        sock.getOutputStream().write(headers)
                        sock.getOutputStream().write(byteArrayOf(1, 2, 3, 4))
                        sock.getOutputStream().flush()
                        releaseSlowBody.await(3, TimeUnit.SECONDS)
                    }
                } catch (_: IOException) {
                }
            }
            t.isDaemon = true
            t.start()
            val ds = factory.createDataSource()
            try {
                ds.open(
                    DataSpec.Builder()
                        .setUri("http://127.0.0.1:${slowBodyServer.localPort}/videoplayback")
                        .setHttpMethod(DataSpec.HTTP_METHOD_POST)
                        .setHttpBody(byteArrayOf(1, 2, 3))
                        .build()
                )
                val buf = ByteArray(100)
                var sawTimeout = false
                try {
                    while (ds.read(buf, 0, buf.size) != C.RESULT_END_OF_INPUT) {
                    }
                } catch (_: IOException) {
                    sawTimeout = true
                }
                assertTrue("Expected timeout on stalled body read", sawTimeout)
            } finally {
                releaseSlowBody.countDown()
                ds.close()
                t.join(1500)
            }
        }

        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { dropServer ->
            val t = Thread {
                try {
                    dropServer.accept().use { sock ->
                        readHttpRequestHeadersAndDiscardBody(sock.getInputStream())
                        val headers = ("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/vnd.yt-ump\r\n" +
                            "Content-Length: 64\r\nConnection: close\r\n\r\n")
                            .toByteArray(StandardCharsets.US_ASCII)
                        sock.getOutputStream().write(headers)
                        sock.getOutputStream().write(byteArrayOf(1, 2, 3, 4))
                        sock.getOutputStream().flush()
                    }
                } catch (_: IOException) {
                }
            }
            t.isDaemon = true
            t.start()
            val ds = factory.createDataSource()
            try {
                ds.open(
                    DataSpec.Builder()
                        .setUri("http://127.0.0.1:${dropServer.localPort}/videoplayback")
                        .setHttpMethod(DataSpec.HTTP_METHOD_POST)
                        .setHttpBody(byteArrayOf(1, 2, 3))
                        .build()
                )
                val buf = ByteArray(64)
                var totalRead = 0
                var sawPrematureEnd = false
                try {
                    while (true) {
                        val n = ds.read(buf, 0, buf.size)
                        if (n == C.RESULT_END_OF_INPUT) {
                            sawPrematureEnd = totalRead < 64
                            break
                        }
                        totalRead += n
                    }
                } catch (_: IOException) {
                    sawPrematureEnd = true
                }
                assertTrue("Expected mid-body disconnect to detect premature end (totalRead=$totalRead)", sawPrematureEnd)
            } finally {
                ds.close()
                t.join(1500)
            }
        }
    }

    @Test
    fun retryAfterHeaderParsing_boundedAndFailClosed() {
        // Fixed UTC epoch: Wed, 23 Dec 2026 10:00:00 GMT
        val fmt = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("GMT")
        }
        val fixedNowMs = fmt.parse("Wed, 23 Dec 2026 10:00:00 GMT")!!.time

        assertEquals(2_000L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("2")), fixedNowMs))
        assertEquals(30_000L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("30")), fixedNowMs))
        assertEquals(Long.MAX_VALUE, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("31")), fixedNowMs))
        assertEquals(Long.MAX_VALUE, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("retry-after" to listOf("120")), fixedNowMs))
        assertEquals(0L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("0")), fixedNowMs))
        assertEquals(-1L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("-5")), fixedNowMs))
        assertEquals(-1L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("not-a-number")), fixedNowMs))
        assertEquals(Long.MAX_VALUE, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("99999999999999999999999")), fixedNowMs))
        assertEquals(-1L, VoxMedia3SabrSampleStream.parseRetryAfterMs(emptyMap(), fixedNowMs))

        // Conservative max across duplicates in both orders + mixed-case header names
        assertEquals(20_000L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("ReTrY-aFtEr" to listOf("5", "20")), fixedNowMs))
        assertEquals(20_000L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("RETRY-AFTER" to listOf("20", "5")), fixedNowMs))
        assertEquals(Long.MAX_VALUE, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("2", "35")), fixedNowMs))
        assertEquals(Long.MAX_VALUE, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("35", "2")), fixedNowMs))

        // Three RFC 9110 HTTP-date formats (without comma-splitting)
        assertEquals(20_000L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("Wed, 23 Dec 2026 10:00:20 GMT")), fixedNowMs))
        assertEquals(Long.MAX_VALUE, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("Wed, 23 Dec 2026 10:00:31 GMT")), fixedNowMs))
        assertEquals(0L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("Wed, 23 Dec 2026 09:59:50 GMT")), fixedNowMs))
        assertEquals(15_000L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("Wednesday, 23-Dec-26 10:00:15 GMT")), fixedNowMs))
        assertEquals(25_000L, VoxMedia3SabrSampleStream.parseRetryAfterMs(mapOf("Retry-After" to listOf("Wed Dec 23 10:00:25 2026")), fixedNowMs))
    }

    @Test
    fun sabrSubtitleSourceFactory_disabledWithoutMutatingSharedDefaultProperties() {
        val factory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
        val format = androidx.media3.common.Format.Builder()
            .setSampleMimeType(androidx.media3.common.MimeTypes.TEXT_VTT)
            .setLanguage("en")
            .build()
        var thrown: UnsupportedOperationException? = null
        try {
            androidx.media3.exoplayer.source.SabrSubtitleSourceFactory.create(
                factory,
                format,
                android.net.Uri.parse("https://example.googlevideo.com/sub.vtt"),
                "VISITOR_INFO1_LIVE=secret_cookie"
            )
        } catch (e: UnsupportedOperationException) {
            thrown = e
        }
        assertNotNull(thrown)
        assertEquals("sabr_subtitle_sidecar_unsupported", thrown!!.message)
        // Verify shared factory was not mutated with Cookie
        val ds = factory.createDataSource()
        assertFalse(ds.responseHeaders.containsKey("Cookie"))
    }
}
