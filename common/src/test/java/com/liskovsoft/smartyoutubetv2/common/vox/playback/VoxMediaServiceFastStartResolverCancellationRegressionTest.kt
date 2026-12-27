package com.liskovsoft.smartyoutubetv2.common.vox.playback

import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import io.reactivex.Observable
import io.reactivex.subjects.PublishSubject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Proposed RED tests for the exported v42 resolver. Run against the exact base in
 * the real Gradle worktree. Adapt only if policy/API changes, preserve assertions.
 * Existing foreground request keeps its own subscription/fallback while still live;
 * a disposed playback subscriber must never start fallback or publish stale data.
 */
class VoxMediaServiceFastStartResolverCancellationRegressionTest {
    private fun info(id: String): MediaItemFormatInfo =
        Proxy.newProxyInstance(
            MediaItemFormatInfo::class.java.classLoader,
            arrayOf(MediaItemFormatInfo::class.java)
        ) { p, m, a ->
            when (m.name) {
                "getVideoId" -> id
                "toString" -> "FixtureInfo($id)"
                "hashCode" -> System.identityHashCode(p)
                "equals" -> p === a?.get(0)
                else -> when (m.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as MediaItemFormatInfo

    @Test fun joinedForegroundRequestTerminatesWhenSpeculativeEntryReplaced() {
        val r = VoxMediaServiceFastStartResolver().apply { isEnabled = true }
        val a = PublishSubject.create<MediaItemFormatInfo>()
        val value = info("fixture_A")
        val fallbackCalls = AtomicInteger()
        try {
            r.prefetchIfEnabled("fixture_A") { a }
            val joined = r.resolveFormatInfoObserve("fixture_A") {
                fallbackCalls.incrementAndGet()
                Observable.just(value)
            }.test()
            r.prefetchIfEnabled("fixture_B") { Observable.never<MediaItemFormatInfo>() }
            joined.assertValue { it === value }.assertComplete().assertNoErrors()
            assertEquals(1, fallbackCalls.get())
        } finally {
            r.invalidate()
        }
    }

    @Test fun emptyUpstreamImmediatelyFallsBackInsteadOfHangingJoin() {
        val r = VoxMediaServiceFastStartResolver().apply { isEnabled = true }
        val empty = PublishSubject.create<MediaItemFormatInfo>()
        val value = info("fixture_empty")
        val calls = AtomicInteger()
        try {
            r.prefetchIfEnabled("fixture_empty") { empty }
            val result = r.resolveFormatInfoObserve("fixture_empty") {
                calls.incrementAndGet()
                Observable.just(value)
            }.test()
            empty.onComplete()
            result.assertValue { it === value }.assertComplete().assertNoErrors()
            assertEquals(1, calls.get())
        } finally {
            r.invalidate()
        }
    }

    @Test fun featureOffCancelsSpeculationAndDoesNotReuseOldCache() {
        val r = VoxMediaServiceFastStartResolver().apply { isEnabled = true }
        val disposed = AtomicBoolean(false)
        try {
            r.prefetchIfEnabled("fixture_cancel") {
                Observable.never<MediaItemFormatInfo>().doOnDispose { disposed.set(true) }
            }
            r.isEnabled = false
            assertTrue("OFF must cancel outstanding speculation", disposed.get())
            val before = info("fixture_cached")
            val after = info("fixture_cached")
            r.isEnabled = true
            r.prefetchIfEnabled("fixture_cached") { Observable.just(before) }
            r.isEnabled = false
            r.isEnabled = true
            val calls = AtomicInteger()
            r.resolveFormatInfoObserve("fixture_cached") {
                calls.incrementAndGet()
                Observable.just(after)
            }.test().assertValue { it === after }.assertComplete()
            assertEquals(1, calls.get())
        } finally {
            r.invalidate()
        }
    }

    @Test fun clockRollbackDoesNotReviveExpiredOrInvalidCache() {
        var now = 10_000L
        val r = VoxMediaServiceFastStartResolver(clockMs = { now }).apply { isEnabled = true }
        val cached = info("fixture_clock")
        val fresh = info("fixture_clock")
        try {
            r.prefetchIfEnabled("fixture_clock") { Observable.just(cached) }
            now = 9_999L
            val calls = AtomicInteger()
            r.resolveFormatInfoObserve("fixture_clock") {
                calls.incrementAndGet()
                Observable.just(fresh)
            }.test().assertValue { it === fresh }.assertComplete()
            assertEquals(1, calls.get())
        } finally {
            r.invalidate()
        }
    }

    @Test fun disposedForegroundSubscriberCannotLaunchFallbackOnReplacement() {
        val r = VoxMediaServiceFastStartResolver().apply { isEnabled = true }
        val calls = AtomicInteger()
        try {
            r.prefetchIfEnabled("fixture_disposed") { Observable.never<MediaItemFormatInfo>() }
            val joined = r.resolveFormatInfoObserve("fixture_disposed") {
                calls.incrementAndGet()
                Observable.just(info("fixture_disposed"))
            }.test()
            joined.dispose()
            r.prefetchIfEnabled("fixture_next") { Observable.just(info("fixture_next")) }
            assertEquals(0, calls.get())
            joined.assertNoValues()
        } finally {
            r.invalidate()
        }
    }

    @Test fun wrongOrBlankVideoIdOnActiveJoinImmediatelyFallsBackOnce() {
        val r = VoxMediaServiceFastStartResolver(timeoutMs = 5_000L).apply { isEnabled = true }
        val upstream = PublishSubject.create<MediaItemFormatInfo>()
        val fallbackCalls = AtomicInteger()
        val expected = info("fixture_expected")
        try {
            r.prefetchIfEnabled("fixture_expected") { upstream }
            val joined = r.resolveFormatInfoObserve("fixture_expected") {
                fallbackCalls.incrementAndGet()
                Observable.just(expected)
            }.test()
            upstream.onNext(info("fixture_wrong_id"))
            joined.assertValue { it === expected }.assertComplete()
            assertEquals(1, fallbackCalls.get())

            val upstreamBlank = PublishSubject.create<MediaItemFormatInfo>()
            val fallbackCalls2 = AtomicInteger()
            r.prefetchIfEnabled("fixture_expected2") { upstreamBlank }
            val joined2 = r.resolveFormatInfoObserve("fixture_expected2") {
                fallbackCalls2.incrementAndGet()
                Observable.just(info("fixture_expected2"))
            }.test()
            upstreamBlank.onNext(info(""))
            joined2.assertValue { it.videoId == "fixture_expected2" }.assertComplete()
            assertEquals(1, fallbackCalls2.get())
        } finally {
            r.invalidate()
        }
    }

    @Test fun resolveScopeNullContextFailsClosedToFallback() {
        val r = VoxMediaServiceFastStartResolver().apply { isEnabled = true }
        try {
            assertEquals(null, r.resolveScope(null, "fixture_null_ctx"))
            val calls = AtomicInteger()
            val fresh = info("fixture_null_ctx")
            r.resolveFormatInfoObserve(r.resolveScope(null, "fixture_null_ctx")) {
                calls.incrementAndGet()
                Observable.just(fresh)
            }.test().assertValue { it === fresh }.assertComplete()
            assertEquals(1, calls.get())
        } finally {
            r.invalidate()
        }
    }
}
