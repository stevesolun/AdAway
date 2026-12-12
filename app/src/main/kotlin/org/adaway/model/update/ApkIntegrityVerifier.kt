package org.adaway.model.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManager.GET_SIGNATURES
import android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.P
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Locale

internal object ApkIntegrityVerifier {
    private const val SHA_256 = "SHA-256"
    private val SHA_256_HEX = Regex("[0-9a-f]{64}")

    @JvmStatic
    fun matchesSha256(context: Context, apkUri: Uri, expectedSha256: String): Boolean {
        return try {
            context.contentResolver.openInputStream(apkUri)?.use { input ->
                sha256Hex(input) == normalizeSha256(expectedSha256)
            } ?: false
        } catch (_: IOException) {
            false
        } catch (_: NoSuchAlgorithmException) {
            false
        }
    }

    @JvmStatic
    fun matchesSigningCertificateSha256(
        context: Context,
        apkUri: Uri,
        expectedSigningCertificateSha256: String,
    ): Boolean {
        var apkCopy: File? = null
        try {
            apkCopy = File.createTempFile("adaway-update-", ".apk", context.cacheDir)
            context.contentResolver.openInputStream(apkUri)?.use { input ->
                apkCopy.outputStream().use { output -> input.copyTo(output) }
            } ?: return false
            return hasExpectedAndInstalledSigningCertificate(
                getArchiveSigningCertificateSha256s(context, apkCopy),
                getInstalledSigningCertificateSha256s(context),
                expectedSigningCertificateSha256,
            )
        } catch (_: IOException) {
            return false
        } catch (_: NoSuchAlgorithmException) {
            return false
        } finally {
            if (apkCopy != null && !apkCopy.delete()) apkCopy.deleteOnExit()
        }
    }

    @JvmStatic
    @Throws(IOException::class, NoSuchAlgorithmException::class)
    fun sha256Hex(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance(SHA_256)
        val buffer = ByteArray(8192)
        DigestInputStream(inputStream, digest).use { input ->
            while (input.read(buffer) != -1) {
                // DigestInputStream updates the digest while bytes are read.
            }
        }
        return sha256Hex(digest.digest())
    }

    @JvmStatic
    fun hasExpectedAndInstalledSigningCertificate(
        archiveDigests: Set<String>,
        installedDigests: Set<String>,
        expectedSigningCertificateSha256: String,
    ): Boolean {
        val expected = normalizeSha256(expectedSigningCertificateSha256)
        return SHA_256_HEX.matches(expected) &&
            archiveDigests.size == 1 && expected in archiveDigests &&
            archiveDigests == installedDigests
    }

    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    @Throws(NoSuchAlgorithmException::class)
    private fun getArchiveSigningCertificateSha256s(context: Context, apkFile: File): Set<String> {
        val info = context.packageManager.getPackageArchiveInfo(
            apkFile.absolutePath, if (SDK_INT >= P) GET_SIGNING_CERTIFICATES else GET_SIGNATURES
        ) ?: return emptySet()
        if (info.packageName != context.packageName) return emptySet()
        return getSignatureSha256s(info)
    }

    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    @Throws(NoSuchAlgorithmException::class)
    private fun getInstalledSigningCertificateSha256s(context: Context): Set<String> {
        return try {
            val info = context.packageManager.getPackageInfo(
                context.packageName, if (SDK_INT >= P) GET_SIGNING_CERTIFICATES else GET_SIGNATURES
            )
            getSignatureSha256s(info)
        } catch (_: PackageManager.NameNotFoundException) {
            emptySet()
        }
    }

    @Suppress("DEPRECATION")
    @Throws(NoSuchAlgorithmException::class)
    private fun getSignatureSha256s(packageInfo: PackageInfo): Set<String> {
        // Direct releases pin the current signer, not a predecessor in the lineage.
        val signatures = if (SDK_INT >= P) {
            packageInfo.signingInfo?.apkContentsSigners
        } else {
            packageInfo.signatures
        }
        if (signatures.isNullOrEmpty()) return emptySet()
        val digest = MessageDigest.getInstance(SHA_256)
        return signatures.mapTo(HashSet()) { sha256Hex(digest.digest(it.toByteArray())) }
    }

    private fun normalizeSha256(value: String): String = value.trim { it <= ' ' }.lowercase(Locale.ROOT)

    private fun sha256Hex(hash: ByteArray): String =
        hash.joinToString("") { "%02x".format(Locale.ROOT, it) }
}
