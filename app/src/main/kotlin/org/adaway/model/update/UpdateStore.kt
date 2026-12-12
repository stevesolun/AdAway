package org.adaway.model.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PackageManager.GET_SIGNATURES
import android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.P
import org.adaway.BuildConfig
import org.adaway.R
import timber.log.Timber
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Locale

/**
 * The stores used to distribute AdAway updates.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
enum class UpdateStore(@JvmField val storeName: String, @JvmField val sign: String) {
    /** The legacy digest identifies upstream builds only. */
    ADAWAY("adaway", "D647FDAC42961502AC78F99919B8E1901747E8DA78FE13E1EABA688FECC4C99E"),
    F_DROID("fdroid", "42203F1AC857426D1496E971DB96FBE1F88C25C9E1F895A5C98D703891292277"),
    UNKNOWN("unknown", "");

    fun getName(): String = storeName

    companion object {
        private val FINGERPRINT_SEPARATOR = Regex("[:\\s]")
        private val SHA_256_HEX = Regex("[0-9A-F]{64}")

        @JvmStatic
        @SuppressLint("PackageManagerGetSignatures")
        @Suppress("DEPRECATION")
        fun getApkStore(context: Context): UpdateStore {
            val packageManager = context.packageManager
            val packageName = context.packageName
            val directRelease = BuildConfig.DIRECT_APK_UPDATES_ENABLED
            val signatures = try {
                if (SDK_INT >= P) {
                    val info = packageManager.getPackageInfo(packageName, GET_SIGNING_CERTIFICATES)
                        .signingInfo ?: return UNKNOWN
                    if (directRelease || info.hasMultipleSigners()) {
                        info.apkContentsSigners
                    } else {
                        info.signingCertificateHistory
                    }
                } else {
                    packageManager.getPackageInfo(packageName, GET_SIGNATURES).signatures
                }
            } catch (e: PackageManager.NameNotFoundException) {
                Timber.w(e, "Failed to get application package info.")
                return UNKNOWN
            }
            if (signatures.isNullOrEmpty()) return UNKNOWN
            val digests = try {
                val digest = MessageDigest.getInstance("SHA-256")
                signatures.mapTo(HashSet()) { signature ->
                    digest.digest(signature.toByteArray()).joinToString("") {
                        "%02X".format(Locale.ROOT, it)
                    }
                }
            } catch (e: NoSuchAlgorithmException) {
                Timber.w(e, "SHA-256 algorithm is not supported.")
                return UNKNOWN
            }
            return fromCertificateDigests(
                digests, directRelease, context.getString(R.string.release_signing_certificate_sha256)
            )
        }

        @JvmStatic
        fun fromCertificateDigests(
            digests: Set<String>,
            directRelease: Boolean,
            configuredCertificate: String,
        ): UpdateStore {
            if (F_DROID.sign in digests) return F_DROID
            if (!directRelease) return if (ADAWAY.sign in digests) ADAWAY else UNKNOWN

            val expected = configuredCertificate.replace(FINGERPRINT_SEPARATOR, "").uppercase(Locale.ROOT)
            return if (digests.size == 1 && SHA_256_HEX.matches(expected) && expected in digests) {
                ADAWAY
            } else {
                UNKNOWN
            }
        }
    }
}
