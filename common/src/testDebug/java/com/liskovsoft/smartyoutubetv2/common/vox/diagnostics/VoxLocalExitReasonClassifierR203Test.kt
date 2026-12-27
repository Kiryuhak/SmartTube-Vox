package com.liskovsoft.smartyoutubetv2.common.vox.diagnostics

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class VoxLocalExitReasonClassifierR203Test {

    @Test
    fun `returns UNKNOWN on API 29 and below without querying provider`() {
        val queried = AtomicBoolean(false)
        val result = VoxLocalExitReasonClassifier.classifyLatestExit(
            sdkInt = 29,
            isMainThread = false,
            ownPackageName = "com.teamsmart.videomanager.tv",
            sessionEndMs = 1_000_000L,
            exitProvider = {
                queried.set(true)
                emptyList()
            }
        )

        assertFalse("Provider must never be queried on API <= 29", queried.get())
        assertEquals(VoxLocalExitReason.UNKNOWN, result.reason)
        assertEquals(VoxExitDeltaBucket.UNKNOWN, result.deltaBucket)
    }

    @Test(expected = IllegalStateException::class)
    fun `rejects main thread execution`() {
        VoxLocalExitReasonClassifier.classifyLatestExit(
            sdkInt = 30,
            isMainThread = true,
            ownPackageName = "com.teamsmart.videomanager.tv",
            sessionEndMs = 1_000_000L,
            exitProvider = { emptyList() }
        )
    }

    @Test
    fun `filters to own package and maps safe enum and coarse delta without retaining description or trace`() {
        val records = listOf(
            VoxLocalExitRecord(
                packageName = "com.other.app",
                reasonCode = ApplicationExitInfo.REASON_ANR,
                timestampMs = 1_010_000L
            ),
            VoxLocalExitRecord(
                packageName = "com.teamsmart.videomanager.tv",
                reasonCode = ApplicationExitInfo.REASON_LOW_MEMORY,
                timestampMs = 1_120_000L // +2m after sessionEndMs
            )
        )

        val result = VoxLocalExitReasonClassifier.classifyLatestExit(
            sdkInt = 30,
            isMainThread = false,
            ownPackageName = "com.teamsmart.videomanager.tv",
            sessionEndMs = 1_000_000L,
            exitProvider = { records }
        )

        assertEquals(VoxLocalExitReason.LOW_MEMORY, result.reason)
        assertEquals(VoxExitDeltaBucket.ONE_TO_FIVE_MIN, result.deltaBucket)
        val summary = result.toSafeSummary()
        assertFalse(summary.contains("com.teamsmart"))
        assertTrue(summary.contains("LOW_MEMORY"))
        assertTrue(summary.contains("ONE_TO_FIVE_MIN"))
        val fieldNames = VoxLocalExitRecord::class.java.declaredFields.map { it.name }.toSet()
        assertFalse(fieldNames.contains("rawDescription"))
        assertFalse(fieldNames.contains("description"))
        assertFalse(fieldNames.contains("traceInputStream"))
    }

    @Test
    fun `maps standard exit reasons and coarse delta buckets`() {
        val cases = listOf(
            ApplicationExitInfo.REASON_CRASH to VoxLocalExitReason.CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE to VoxLocalExitReason.CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR to VoxLocalExitReason.ANR,
            ApplicationExitInfo.REASON_USER_REQUESTED to VoxLocalExitReason.USER_REQUESTED,
            ApplicationExitInfo.REASON_EXIT_SELF to VoxLocalExitReason.EXIT_SELF,
            9999 to VoxLocalExitReason.OTHER
        )

        for ((code, expected) in cases) {
            val res = VoxLocalExitReasonClassifier.classifyLatestExit(
                sdkInt = 31,
                isMainThread = false,
                ownPackageName = "pkg.test",
                sessionEndMs = 1_000_000L,
                exitProvider = {
                    listOf(VoxLocalExitRecord("pkg.test", code, 1_020_000L))
                }
            )
            assertEquals(expected, res.reason)
            assertEquals(VoxExitDeltaBucket.UNDER_ONE_MIN, res.deltaBucket)
        }
    }

    @Test
    fun `maps exact coarse delta buckets including negative and over 30m`() {
        val deltas = listOf(
            -1L to VoxExitDeltaBucket.UNKNOWN,
            0L to VoxExitDeltaBucket.UNDER_ONE_MIN,
            59_999L to VoxExitDeltaBucket.UNDER_ONE_MIN,
            60_000L to VoxExitDeltaBucket.ONE_TO_FIVE_MIN,
            299_999L to VoxExitDeltaBucket.ONE_TO_FIVE_MIN,
            300_000L to VoxExitDeltaBucket.FIVE_TO_THIRTY_MIN,
            1_799_999L to VoxExitDeltaBucket.FIVE_TO_THIRTY_MIN,
            1_800_000L to VoxExitDeltaBucket.OVER_THIRTY_MIN
        )

        val sessionEnd = 1_000_000L
        for ((delta, expectedBucket) in deltas) {
            val res = VoxLocalExitReasonClassifier.classifyLatestExit(
                sdkInt = 30,
                isMainThread = false,
                ownPackageName = "pkg.test",
                sessionEndMs = sessionEnd,
                exitProvider = {
                    listOf(VoxLocalExitRecord("pkg.test", ApplicationExitInfo.REASON_EXIT_SELF, sessionEnd + delta))
                }
            )
            assertEquals("delta=$delta", expectedBucket, res.deltaBucket)
        }
    }
}
