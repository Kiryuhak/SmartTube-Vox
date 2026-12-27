package com.liskovsoft.smartyoutubetv2.common.vox.ota

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression test verifying that debug/test OTA and VOT hooks are physically isolated
 * from src/main and src/release source sets.
 */
class VoxReleaseIsolationTest {

    private fun resolveRepoRoot(): File {
        var cur: File? = File(".").canonicalFile
        while (cur != null) {
            if (File(cur, "smarttubetv").isDirectory && File(cur, "common").isDirectory) {
                return cur
            }
            cur = cur.parentFile
        }
        error("Could not locate repository root containing smarttubetv and common")
    }

    @Test
    fun mainAndReleaseSourcesExcludeTestReceiversAndOverrides() {
        val root = resolveRepoRoot()
        val forbiddenTokens = listOf(
            "YandexVotTestReceiver",
            "TEST_YANDEX_VOT",
            "TEST_OTA",
            "TEST_VOT_BADGE",
            "installLocalApk",
            "debug.vox.ota_base_url",
            "vox.ota.test_base_url",
            "testSpeedE2E"
        )
        val sourceDirs = listOf(
            File(root, "smarttubetv/src/main"),
            File(root, "smarttubetv/src/release"),
            File(root, "common/src/main"),
            File(root, "common/src/release")
        )

        val violations = mutableListOf<String>()
        for (dir in sourceDirs) {
            if (!dir.exists()) continue
            dir.walkTopDown()
                .filter { it.isFile && (it.extension == "java" || it.extension == "kt" || it.extension == "xml") }
                .forEach { file ->
                    val text = file.readText()
                    for (token in forbiddenTokens) {
                        if (text.contains(token)) {
                            violations += "${file.relativeTo(root)}: contains '$token'"
                        }
                    }
                }
        }

        assertTrue("Forbidden test tokens found in main/release: $violations", violations.isEmpty())
    }

    @Test
    fun debugAndReleaseHookPairsExist() {
        val root = resolveRepoRoot()
        assertFalse(
            "YandexVotTestReceiver must not exist in src/main",
            File(root, "smarttubetv/src/main/java/com/liskovsoft/smartyoutubetv2/tv/vot/YandexVotTestReceiver.java").exists()
        )
        assertTrue(
            "YandexVotTestReceiver must exist in src/debug",
            File(root, "smarttubetv/src/debug/java/com/liskovsoft/smartyoutubetv2/tv/vot/YandexVotTestReceiver.java").exists()
        )
        assertTrue(
            File(root, "smarttubetv/src/release/java/com/liskovsoft/smartyoutubetv2/tv/vot/VoxTestIntentHooks.java").exists()
        )
        assertTrue(
            File(root, "smarttubetv/src/debug/java/com/liskovsoft/smartyoutubetv2/tv/vot/VoxTestIntentHooks.java").exists()
        )
        assertTrue(
            File(root, "common/src/release/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaTestHooks.kt").exists()
        )
        assertTrue(
            File(root, "common/src/debug/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaTestHooks.kt").exists()
        )
    }
}
