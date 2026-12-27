package com.liskovsoft.smartyoutubetv2.common.vox.ota

import android.content.Context
import com.android.apksig.ApkSigner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class VoxOtaR161SecurityTamperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var signedApk: File
    private lateinit var certSha256: String

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val ksFile = tempFolder.newFile("qa_test.p12")
        ksFile.delete()
        val keytoolExe = File(System.getProperty("java.home"), "bin/keytool").let {
            if (it.exists()) it.absolutePath else File(System.getProperty("java.home"), "bin/keytool.exe").absolutePath
        }
        val proc = ProcessBuilder(
            keytoolExe, "-genkeypair",
            "-alias", "qa",
            "-keyalg", "RSA", "-keysize", "2048", "-sigalg", "SHA256withRSA",
            "-dname", "CN=VOX-QA-Test",
            "-validity", "365",
            "-storetype", "PKCS12",
            "-keystore", ksFile.absolutePath,
            "-storepass", "voxqatest",
            "-keypass", "voxqatest"
        ).redirectErrorStream(true).start()
        val exitCode = proc.waitFor()
        assertTrue("keytool failed with exit $exitCode: ${proc.inputStream.bufferedReader().readText()}", exitCode == 0)

        val ks = KeyStore.getInstance("PKCS12")
        FileInputStream(ksFile).use { ks.load(it, "voxqatest".toCharArray()) }
        val privateKey = ks.getKey("qa", "voxqatest".toCharArray()) as PrivateKey
        val cert = ks.getCertificate("qa") as X509Certificate
        certSha256 = MessageDigest.getInstance("SHA-256")
            .digest(cert.encoded)
            .joinToString("") { "%02x".format(it) }

        val unsignedApk = tempFolder.newFile("qa_unsigned.apk")
        createMinimalApk(unsignedApk)

        signedApk = tempFolder.newFile("qa_signed_v1v2v3.apk")
        signApk(unsignedApk, signedApk, privateKey, cert)
    }

    private fun createMinimalApk(out: File) {
        val payload = "VOX_R162_CLEAN_PAYLOAD_0001".toByteArray()
        ZipOutputStream(FileOutputStream(out)).use { zos ->
            val entry = ZipEntry("assets/vox_payload.bin").apply {
                method = ZipEntry.STORED
                size = payload.size.toLong()
                compressedSize = payload.size.toLong()
                crc = CRC32().apply { update(payload) }.value
            }
            zos.putNextEntry(entry)
            zos.write(payload)
            zos.closeEntry()

            val manifestBytes = buildMinimalBinaryAndroidManifest(21)
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(manifestBytes)
            zos.closeEntry()

            val dexBytes = "dex\n035\u0000".toByteArray() + ByteArray(24)
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(dexBytes)
            zos.closeEntry()
        }
    }

    private fun signApk(input: File, output: File, key: PrivateKey, cert: X509Certificate) {
        val signerConfig = ApkSigner.SignerConfig.Builder("qa", key, listOf(cert)).build()
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(input)
            .setOutputApk(output)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setMinSdkVersion(21)
            .build()
            .sign()
    }

    @Test
    fun verifyApkSignature_acceptsValidSignedApkAndRejectsWrongCert() {
        val crypto = VoxOtaSecurityVerifier.verifyApkCryptographically(signedApk)
        assertTrue("crypto failed: errors=${crypto.errors}, linkage=${crypto.linkageError}", crypto.isVerified)
        val jarSigs = VoxOtaSecurityVerifier.verifyJarArchiveIntegrityAndCertificates(signedApk)
        assertTrue("jarSigs empty for signedApk", jarSigs.isNotEmpty())
        assertTrue(VoxOtaSecurityVerifier.verifyApkSignature(null, signedApk, certSha256))
        assertTrue(VoxOtaSecurityVerifier.verifyApkSignature(context, signedApk, certSha256))
        assertFalse(
            VoxOtaSecurityVerifier.verifyApkSignature(
                context,
                signedApk,
                "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff"
            )
        )
    }

    @Test
    fun verifyApkSignature_rejectsSameLengthMutationPreservingSigningBlock() {
        val mutated = tempFolder.newFile("qa_mutated_preserve_sigblock.apk")
        signedApk.copyTo(mutated, overwrite = true)
        val bytes = mutated.readBytes()
        val marker = "VOX_R162_CLEAN_PAYLOAD_0001".toByteArray()
        val idx = indexOfSubArray(bytes, marker)
        assertTrue("Expected stored payload marker in signed APK", idx >= 0)
        val replacement = "VOX_R162_EVIL_PAYLOAD_9999".toByteArray()
        System.arraycopy(replacement, 0, bytes, idx, replacement.size)
        mutated.writeBytes(bytes)

        val recomputedSha = VoxOtaSecurityVerifier.computeSha256(mutated)
        assertTrue(VoxOtaSecurityVerifier.verifyFileSha256(mutated, recomputedSha))
        assertFalse(VoxOtaSecurityVerifier.verifyApkSignature(context, mutated, certSha256))
    }

    @Test
    fun verifyApkSignature_rejectsTamperedApkEvenIfSha256Recomputed() {
        val tmp = tempFolder.newFile("r162_tampered.apk")
        ZipFile(signedApk).use { zin ->
            ZipOutputStream(FileOutputStream(tmp)).use { zout ->
                val entries = zin.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    zout.putNextEntry(ZipEntry(e.name))
                    zin.getInputStream(e).use { it.copyTo(zout) }
                    zout.closeEntry()
                }
                zout.putNextEntry(ZipEntry("assets/tampered_marker.txt"))
                zout.write("tampered".toByteArray())
                zout.closeEntry()
            }
        }
        val recomputedSha = VoxOtaSecurityVerifier.computeSha256(tmp)
        assertTrue(VoxOtaSecurityVerifier.verifyFileSha256(tmp, recomputedSha))
        assertFalse(VoxOtaSecurityVerifier.verifyApkSignature(context, tmp, certSha256))
    }

    @Test
    fun verifyApkSignature_rejectsStrippedUnsignedApkAndTruncatedZip() {
        val unsigned = tempFolder.newFile("r162_unsigned.apk")
        createMinimalApk(unsigned)
        assertFalse(VoxOtaSecurityVerifier.verifyApkSignature(context, unsigned, certSha256))

        val corrupt = tempFolder.newFile("r162_corrupt.apk")
        corrupt.writeBytes(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x00, 0x01))
        assertFalse(VoxOtaSecurityVerifier.verifyApkSignature(context, corrupt, certSha256))
    }

    private fun indexOfSubArray(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun buildMinimalBinaryAndroidManifest(minSdk: Int): ByteArray {
        val strings = listOf(
            "minSdkVersion",
            "http://schemas.android.com/apk/res/android",
            "manifest",
            "uses-sdk"
        )
        // StringPool chunk (UTF-16LE)
        val strData = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for (i in strings.indices) {
            offsets[i] = strData.size()
            val s = strings[i]
            val lenBuf = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(s.length.toShort()).array()
            strData.write(lenBuf)
            strData.write(s.toByteArray(Charsets.UTF_16LE))
            strData.write(byteArrayOf(0, 0))
        }
        while (strData.size() % 4 != 0) strData.write(0)
        val spHeaderSize = 28
        val stringsStart = spHeaderSize + strings.size * 4
        val spSize = stringsStart + strData.size()
        val sp = ByteBuffer.allocate(spSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0001) // RES_STRING_POOL_TYPE
            putShort(spHeaderSize.toShort())
            putInt(spSize)
            putInt(strings.size)
            putInt(0) // styleCount
            putInt(0) // flags (UTF-16)
            putInt(stringsStart)
            putInt(0) // stylesStart
            offsets.forEach { putInt(it) }
            put(strData.toByteArray())
        }.array()

        // ResourceMap chunk
        val resMap = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0180) // RES_XML_RESOURCE_MAP_TYPE
            putShort(8)
            putInt(12)
            putInt(0x0101020c) // android.R.attr.minSdkVersion
        }.array()

        fun startElem(nameIdx: Int, hasMinSdk: Boolean): ByteArray {
            val attrCount = if (hasMinSdk) 1 else 0
            val size = 36 + attrCount * 20
            return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0102) // RES_XML_START_ELEMENT_TYPE
                putShort(16)
                putInt(size)
                putInt(1) // lineNumber
                putInt(-1) // comment
                putInt(-1) // ns
                putInt(nameIdx)
                putShort(20) // attributeStart
                putShort(20) // attributeSize
                putShort(attrCount.toShort())
                putShort(0) // idIndex
                putShort(0) // classIndex
                putShort(0) // styleIndex
                if (hasMinSdk) {
                    putInt(1) // ns: android
                    putInt(0) // name: minSdkVersion
                    putInt(-1) // rawValue
                    putShort(8) // typedValue size
                    put(0) // res0
                    put(0x10) // TYPE_INT_DEC
                    putInt(minSdk)
                }
            }.array()
        }

        fun endElem(nameIdx: Int): ByteArray = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0103) // RES_XML_END_ELEMENT_TYPE
            putShort(16)
            putInt(24)
            putInt(1)
            putInt(-1)
            putInt(-1)
            putInt(nameIdx)
        }.array()

        val body = ByteArrayOutputStream().apply {
            write(sp)
            write(resMap)
            write(startElem(2, false))
            write(startElem(3, true))
            write(endElem(3))
            write(endElem(2))
        }.toByteArray()

        return ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0003) // RES_XML_TYPE
            putShort(8)
            putInt(8 + body.size)
            put(body)
        }.array()
    }
}
