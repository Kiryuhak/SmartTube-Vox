package com.liskovsoft.smartyoutubetv2.common.vox.ota

import java.io.File
import java.security.MessageDigest

/**
 * Resolves verified public APK test fixtures stored outside git.
 */
internal object VoxTestFixtureResolver {
    const val RC13_UNIVERSAL_FILENAME = "SmartTube_vot_32.56-vox.9.2-rc.13_universal.apk"
    const val RC13_UNIVERSAL_SHA256 = "e31ba5fe1bb8e2f49345edcb31384411d85779d798c414040fe7fecd77263e23"
    const val RC13_UNIVERSAL_SIZE = 66383180L

    fun resolvePublishedRc13UniversalApk(): File? {
        val candidates = mutableListOf<File>()
        val explicitRoot = System.getProperty("vox.private.qa.dir")
            ?: System.getenv("VOX_PRIVATE_QA_DIR")
        if (!explicitRoot.isNullOrBlank()) {
            val base = File(explicitRoot)
            candidates.add(File(base, "evidence/163-tcl-real-ota-2026-11-10/$RC13_UNIVERSAL_FILENAME"))
            candidates.add(File(base, "fixtures/$RC13_UNIVERSAL_FILENAME"))
        }
        var cur: File? = File("").canonicalFile
        for (depth in 0..5) {
            if (cur == null) break
            val privQa = File(cur, "SmartTube-VOX-Private/private-qa")
            candidates.add(File(privQa, "evidence/163-tcl-real-ota-2026-11-10/$RC13_UNIVERSAL_FILENAME"))
            candidates.add(File(privQa, "fixtures/$RC13_UNIVERSAL_FILENAME"))
            cur = cur.parentFile
        }
        candidates.addAll(
            listOf(
                File("C:/Dev/SmartTube-VOX-Private/private-qa/fixtures/$RC13_UNIVERSAL_FILENAME"),
                File("C:/Dev/SmartTube-VOX-Private/private-qa/evidence/163-tcl-real-ota-2026-11-10/$RC13_UNIVERSAL_FILENAME"),
                File("C:/Dev/_restore_staging/release-artifacts/legacy-forensic-r38/$RC13_UNIVERSAL_FILENAME"),
                File("C:/Dev/VOX-Restore-Reports/input/published-apks/9.2/$RC13_UNIVERSAL_FILENAME")
            )
        )
        return candidates.firstOrNull { file ->
            file.isFile && file.length() == RC13_UNIVERSAL_SIZE && sha256(file) == RC13_UNIVERSAL_SHA256
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            var n: Int
            while (input.read(buf).also { n = it } > 0) {
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
