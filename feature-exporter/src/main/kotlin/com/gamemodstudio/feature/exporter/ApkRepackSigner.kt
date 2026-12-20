package com.gamemodstudio.feature.exporter

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Repacks modified APK directories with Android-compliant zip alignment (`resources.arsc` 4-byte,
 * `.so` native libs 4096-byte) and signs APKs using Google's official `apksig` (v1, v2, v3).
 */
class ApkRepackSigner {

    data class VerificationSummary(
        val verified: Boolean,
        val v1: Boolean,
        val v2: Boolean,
        val v3: Boolean,
        val errors: List<String>
    )

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.close()
        }
    }

    fun repackDirectoryToAlignedApk(unpackedDir: File, unsignedApk: File) {
        unsignedApk.parentFile?.mkdirs()
        val originalStoredEntries = loadOriginalStoredManifest(unpackedDir)
        val files = unpackedDir.walkTopDown()
            .filter { it.isFile }
            .map { it to it.relativeTo(unpackedDir).path.replace('\\', '/') }
            .filter { (_, rel) -> !isSignatureMetadata(rel) && !isInternalToolMetadata(rel) }
            .sortedBy { it.second }
            .toList()

        // Measure the exact written byte count with CountingOutputStream so STORED entries
        // (16KB-aligned .so libs & 4-byte-aligned resources.arsc / Unity assets/bin/Data / Godot assets) never drift.
        val countingOut = CountingOutputStream(unsignedApk.outputStream().buffered())
        ZipOutputStream(countingOut).use { zos ->
            for ((file, relPath) in files) {
                val bytes = file.readBytes()
                val shouldStore = relPath in originalStoredEntries || shouldStoreUncompressed(relPath)
                val entry = ZipEntry(relPath)

                if (shouldStore) {
                    zos.flush()
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value

                    // 16384 (16 KB) is also a multiple of 4096 (4 KB), satisfying Android 11-16 page alignment.
                    val alignment = if (relPath.endsWith(".so", ignoreCase = true)) 16384 else 4
                    val nameBytesLen = relPath.toByteArray(Charsets.UTF_8).size
                    val baseHeaderLen = 30L + nameBytesLen
                    val unalignedDataPos = countingOut.bytesWritten + baseHeaderLen
                    val mod = (unalignedDataPos % alignment).toInt()
                    val pad = if (mod == 0) 0 else alignment - mod
                    if (pad > 0) {
                        entry.extra = ByteArray(pad)
                    }
                    zos.putNextEntry(entry)
                    zos.write(bytes)
                    zos.closeEntry()
                } else {
                    entry.method = ZipEntry.DEFLATED
                    zos.putNextEntry(entry)
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }
    }

    fun signApk(
        inputApk: File,
        outputApk: File,
        keystoreFile: File,
        storePassword: String,
        keyAlias: String,
        keyPassword: String,
        minSdkVersion: Int = 24
    ) {
        val ks = KeyStore.getInstance("PKCS12").apply {
            keystoreFile.inputStream().use { load(it, storePassword.toCharArray()) }
        }
        val privateKey = ks.getKey(keyAlias, keyPassword.toCharArray()) as? PrivateKey
            ?: error("Không tìm thấy PrivateKey cho alias '$keyAlias'")
        val certs = ks.getCertificateChain(keyAlias)?.map { it as X509Certificate }
            ?: error("Không tìm thấy CertificateChain cho alias '$keyAlias'")

        @Suppress("DEPRECATION")
        val signerConfig = ApkSigner.SignerConfig.Builder(
            "GAMEMODSTUDIO",
            privateKey,
            certs
        ).build()

        outputApk.parentFile?.mkdirs()
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputApk)
            .setOutputApk(outputApk)
            .setMinSdkVersion(minSdkVersion)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
    }

    fun verifyApk(apkFile: File, minSdkVersion: Int = 21): VerificationSummary {
        val result = ApkVerifier.Builder(apkFile)
            .setMinCheckedPlatformVersion(minSdkVersion)
            .build()
            .verify()
        return VerificationSummary(
            verified = result.isVerified,
            v1 = result.isVerifiedUsingV1Scheme,
            v2 = result.isVerifiedUsingV2Scheme,
            v3 = result.isVerifiedUsingV3Scheme,
            errors = result.allErrors.map { it.toString() }
        )
    }

    /**
     * Generates a pure-Java PKCS12 debug keystore using standard `KeyPairGenerator` +
     * ASN.1 DER X.509 v3 certificate encoding (works on both JVM and Android ART).
     */
    fun ensureOrCreateLocalKeystore(
        keystoreFile: File,
        storePassword: String = DEFAULT_PASS,
        keyAlias: String = DEFAULT_ALIAS,
        keyPassword: String = DEFAULT_PASS
    ) {
        if (keystoreFile.isFile) return
        keystoreFile.parentFile?.mkdirs()

        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom())
        }.generateKeyPair()

        val now = System.currentTimeMillis()
        val certBytes = buildSelfSignedX509Der(
            publicKeyEncoded = keyPair.public.encoded,
            privateKey = keyPair.private,
            commonName = "GameModStudio Local Signer",
            notBefore = Date(now - 86_400_000L),
            notAfter = Date(now + 10L * 365 * 86_400_000L)
        )
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(certBytes.inputStream()) as X509Certificate

        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, storePassword.toCharArray())
            setKeyEntry(keyAlias, keyPair.private, keyPassword.toCharArray(), arrayOf(cert))
        }
        keystoreFile.outputStream().use { ks.store(it, storePassword.toCharArray()) }
    }

    private fun loadOriginalStoredManifest(unpackedDir: File): Set<String> {
        val manifest = File(unpackedDir, ".gms_stored_entries.txt")
        if (!manifest.isFile) return emptySet()
        return runCatching {
            manifest.readLines(Charsets.UTF_8)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toHashSet()
        }.getOrDefault(emptySet())
    }

    private fun isInternalToolMetadata(relPath: String): Boolean =
        relPath == ".gms_stored_entries.txt" || relPath.startsWith("_gms_pck_extracted/")

    private fun isSignatureMetadata(relPath: String): Boolean {
        val upper = relPath.uppercase(Locale.US)
        return upper.startsWith("META-INF/") &&
            (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") ||
                upper.endsWith(".EC") || upper == "META-INF/MANIFEST.MF")
    }

    private fun shouldStoreUncompressed(relPath: String): Boolean {
        val lower = relPath.lowercase(Locale.US)
        // Unity core runtime data (globalgamemanagers, level0, *.assets, *.resS, Addressables)
        // MUST remain uncompressed (STORED) or Unity stalls on a permanent black screen on Android!
        if (lower.startsWith("assets/bin/data/") || lower.startsWith("assets/aa/")) {
            return true
        }
        return lower == "resources.arsc" ||
            lower.endsWith(".so") ||
            lower.endsWith(".dex") ||
            lower.endsWith(".unity3d") ||
            lower.endsWith(".assets") ||
            lower.endsWith(".ress") ||
            lower.endsWith(".resource") ||
            lower.endsWith(".bundle") ||
            lower.endsWith(".raw") ||
            lower.endsWith(".obb") ||
            lower.endsWith(".dat") ||
            lower.endsWith(".bank") ||
            lower.endsWith(".fsb") ||
            lower.endsWith(".pak") ||
            lower.endsWith(".rpa") ||
            lower.endsWith(".wolf") ||
            lower.endsWith(".pck") ||
            lower.endsWith(".gdc") ||
            lower.endsWith(".binary") ||
            lower.endsWith(".scn") ||
            lower.endsWith(".res") ||
            lower.endsWith(".ctex") ||
            lower.endsWith(".sample") ||
            lower.endsWith(".png") ||
            lower.endsWith(".jpg") ||
            lower.endsWith(".jpeg") ||
            lower.endsWith(".webp") ||
            lower.endsWith(".ogg") ||
            lower.endsWith(".wav") ||
            lower.endsWith(".m4a") ||
            lower.endsWith(".mp3") ||
            lower.endsWith(".mp4") ||
            lower.endsWith(".ogv") ||
            lower.endsWith(".ttf") ||
            lower.endsWith(".otf") ||
            lower.endsWith(".wasm")
    }

    private fun buildSelfSignedX509Der(
        publicKeyEncoded: ByteArray,
        privateKey: PrivateKey,
        commonName: String,
        notBefore: Date,
        notAfter: Date
    ): ByteArray {
        // OIDs: sha256WithRSAEncryption = 1.2.840.113549.1.1.11, commonName = 2.5.4.3
        val algIdSha256Rsa = derSeq(
            derOid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)),
            byteArrayOf(0x05, 0x00) // NULL
        )
        val cnAttr = derSet(
            derSeq(
                derOid(byteArrayOf(0x55, 0x04, 0x03)),
                derUtf8String(commonName)
            )
        )
        val nameSeq = derSeq(cnAttr)
        val validity = derSeq(derUtcTime(notBefore), derUtcTime(notAfter))
        val version = derExplicit(0, derInteger(BigInteger.valueOf(2)))
        val serial = derInteger(BigInteger(63, SecureRandom()).abs().max(BigInteger.ONE))

        val tbsCert = derSeq(
            version,
            serial,
            algIdSha256Rsa,
            nameSeq,
            validity,
            nameSeq,
            publicKeyEncoded
        )

        val signatureBytes = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(tbsCert)
        }.sign()

        return derSeq(
            tbsCert,
            algIdSha256Rsa,
            derBitString(signatureBytes)
        )
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun derSeq(vararg parts: ByteArray): ByteArray =
        derTag(0x30, ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray())

    private fun derSet(vararg parts: ByteArray): ByteArray =
        derTag(0x31, ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray())

    private fun derExplicit(tagNum: Int, inner: ByteArray): ByteArray =
        derTag(0xA0 or tagNum, inner)

    private fun derOid(encodedBody: ByteArray): ByteArray = derTag(0x06, encodedBody)
    private fun derUtf8String(text: String): ByteArray = derTag(0x0C, text.toByteArray(Charsets.UTF_8))
    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray =
        derTag(0x03, byteArrayOf(0x00) + bytes)

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    companion object {
        const val DEFAULT_PASS = "gamemodstudio"
        const val DEFAULT_ALIAS = "gmsdebug"
    }
}
