package com.liskovsoft.smartyoutubetv2.common.vox.playback

import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import io.reactivex.Observable
import io.reactivex.subjects.PublishSubject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class VoxMediaServiceFastStartResolverTest {

    private fun stubFormatInfo(id: String): MediaItemFormatInfo {
        return Proxy.newProxyInstance(
            MediaItemFormatInfo::class.java.classLoader,
            arrayOf(MediaItemFormatInfo::class.java)
        ) { proxy, method, _ ->
            when (method.name) {
                "getVideoId" -> id
                "toString" -> "StubFormatInfo($id)"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> false
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as MediaItemFormatInfo
    }

    @Test
    fun defaultOff_isNoOpAndPreservesFallbackParity() {
        val resolver = VoxMediaServiceFastStartResolver()
        assertFalse(resolver.isEnabled)

        val info = stubFormatInfo("vid_off")
        val prefetchCalls = AtomicInteger(0)
        val fallbackCalls = AtomicInteger(0)

        resolver.prefetchIfEnabled("vid_off") {
            prefetchCalls.incrementAndGet()
            Observable.just(info)
        }
        assertEquals(0, prefetchCalls.get())

        val resolved = resolver.resolveFormatInfoObserve("vid_off") {
            fallbackCalls.incrementAndGet()
            Observable.just(info)
        }.blockingFirst()

        assertSame(info, resolved)
        assertEquals(1, fallbackCalls.get())
        assertEquals(2L, resolver.getStats().offNoOps)
    }

    @Test
    fun immediateSyncEmission_andSingleFlightDedup_zeroDuplicateRequests() {
        val resolver = VoxMediaServiceFastStartResolver()
        resolver.isEnabled = true

        val info = stubFormatInfo("vid_sync")
        val networkCalls = AtomicInteger(0)
        val fallbackCalls = AtomicInteger(0)

        resolver.prefetchIfEnabled("vid_sync") {
            networkCalls.incrementAndGet()
            Observable.just(info)
        }
        resolver.prefetchIfEnabled("vid_sync") {
            networkCalls.incrementAndGet()
            Observable.just(info)
        }

        val resolved = resolver.resolveFormatInfoObserve("vid_sync") {
            fallbackCalls.incrementAndGet()
            Observable.just(info)
        }.blockingFirst()

        assertSame(info, resolved)
        assertEquals(1, networkCalls.get())
        assertEquals(0, fallbackCalls.get())
        assertEquals(1L, resolver.getStats().hits)
        assertEquals(1L, resolver.getStats().dedupSkips)
    }

    @Test
    fun inFlightJoin_andEpochCancellation_preventsStalePublicationAndCancelLeaks() {
        val resolver = VoxMediaServiceFastStartResolver()
        resolver.isEnabled = true

        val infoA = stubFormatInfo("vid_A")
        val infoB = stubFormatInfo("vid_B")
        val disposedA = AtomicBoolean(false)
        val subjectA = PublishSubject.create<MediaItemFormatInfo>()
        val subjectB = PublishSubject.create<MediaItemFormatInfo>()

        resolver.prefetchIfEnabled("vid_A") {
            subjectA.doOnDispose { disposedA.set(true) }
        }
        resolver.prefetchIfEnabled("vid_B") { subjectB }
        assertTrue("Expected vid_A disposable to be cancelled", disposedA.get())

        subjectA.onNext(infoA)

        val fallbackCalls = AtomicInteger(0)
        val obsB = resolver.resolveFormatInfoObserve("vid_B") {
            fallbackCalls.incrementAndGet()
            Observable.just(infoB)
        }
        val testObs = obsB.test()
        subjectB.onNext(infoB)
        subjectB.onComplete()

        testObs.assertValue { it === infoB }
        testObs.assertComplete()
        assertEquals(0, fallbackCalls.get())
        assertEquals(1L, resolver.getStats().inFlightJoins)
        assertEquals(1L, resolver.getStats().cancels)
    }

    @Test
    fun timeoutFallback_recoversCleanlyToFallbackObservable() {
        val resolver = VoxMediaServiceFastStartResolver(timeoutMs = 50L)
        resolver.isEnabled = true

        val fallbackInfo = stubFormatInfo("vid_timeout")
        val neverSubject = PublishSubject.create<MediaItemFormatInfo>()
        resolver.prefetchIfEnabled("vid_timeout") { neverSubject }

        val fallbackCalls = AtomicInteger(0)
        val resolved = resolver.resolveFormatInfoObserve("vid_timeout") {
            fallbackCalls.incrementAndGet()
            Observable.just(fallbackInfo)
        }.timeout(2, TimeUnit.SECONDS).blockingFirst()

        assertSame(fallbackInfo, resolved)
        assertEquals(1, fallbackCalls.get())
    }

    @Test
    fun scopeKeyMismatch_andResultVideoIdMismatch_fallBackCleanly() {
        val resolver = VoxMediaServiceFastStartResolver()
        resolver.isEnabled = true

        val scopeDefault = VoxMediaServiceFastStartResolver.ScopeKey("vid_scope", childModeEnabled = false, transportPreference = 0, accountKey = "acc1")
        val scopeChild = VoxMediaServiceFastStartResolver.ScopeKey("vid_scope", childModeEnabled = true, transportPreference = 0, accountKey = "acc1")
        val infoDefault = stubFormatInfo("vid_scope")
        val infoChild = stubFormatInfo("vid_scope")

        resolver.prefetchIfEnabled(scopeDefault) { Observable.just(infoDefault) }
        val childCalls = AtomicInteger(0)
        val resolvedChild = resolver.resolveFormatInfoObserve(scopeChild) {
            childCalls.incrementAndGet()
            Observable.just(infoChild)
        }.blockingFirst()

        assertSame(infoChild, resolvedChild)
        assertEquals(1, childCalls.get())

        // Mismatched videoId in result must be dropped -> fallback invoked
        val wrongInfo = stubFormatInfo("other_vid")
        val expectedInfo = stubFormatInfo("vid_mismatch")
        val mismatchCalls = AtomicInteger(0)
        resolver.prefetchIfEnabled("vid_mismatch") { Observable.just(wrongInfo) }
        val resolvedMismatch = resolver.resolveFormatInfoObserve("vid_mismatch") {
            mismatchCalls.incrementAndGet()
            Observable.just(expectedInfo)
        }.blockingFirst()

        assertSame(expectedInfo, resolvedMismatch)
        assertEquals(1, mismatchCalls.get())
    }

    @Test
    fun benchmark_coldVsWarmAlternatingTrials_reportsMonotonicTtffDelta() {
        val resolver = VoxMediaServiceFastStartResolver(timeoutMs = 2000L)
        val simulatedResolveDelayMs = 15L
        val trials = 20
        val coldNs = mutableListOf<Long>()
        val warmNs = mutableListOf<Long>()

        fun runCold(idx: Int): Long {
            val info = stubFormatInfo("bench_$idx")
            resolver.resetForTesting()
            val t0 = System.nanoTime()
            val out = resolver.resolveFormatInfoObserve("bench_$idx") {
                Observable.timer(simulatedResolveDelayMs, TimeUnit.MILLISECONDS).map { info }
            }.blockingFirst()
            assertSame(info, out)
            return System.nanoTime() - t0
        }

        fun runWarm(idx: Int): Long {
            val info = stubFormatInfo("bench_$idx")
            resolver.resetForTesting()
            resolver.isEnabled = true
            resolver.prefetchIfEnabled("bench_$idx") { Observable.just(info) }
            val t0 = System.nanoTime()
            val out = resolver.resolveFormatInfoObserve("bench_$idx") {
                Observable.timer(simulatedResolveDelayMs, TimeUnit.MILLISECONDS).map { info }
            }.blockingFirst()
            assertSame(info, out)
            return System.nanoTime() - t0
        }

        for (i in 0 until trials) {
            if (i % 2 == 0) {
                coldNs += runCold(i)
                warmNs += runWarm(i)
            } else {
                warmNs += runWarm(i)
                coldNs += runCold(i)
            }
        }

        val coldMedianMs = coldNs.sorted()[trials / 2] / 1_000_000.0
        val warmMedianMs = warmNs.sorted()[trials / 2] / 1_000_000.0
        println(
            "FASTSTART_BENCH N=$trials coldMedianMs=${"%.3f".format(coldMedianMs)} " +
                "warmMedianMs=${"%.3f".format(warmMedianMs)}"
        )
        assertTrue(
            "Expected warmMedianMs ($warmMedianMs) < coldMedianMs ($coldMedianMs)",
            warmMedianMs < coldMedianMs
        )
    }
}
