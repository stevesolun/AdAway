package org.adaway.model.update

import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.Locale

/** Verified application update manifest. */
open class Manifest @Throws(JSONException::class, GeneralSecurityException::class) constructor(
    manifest: String,
    currentVersionCode: Long,
    publicKeyBase64: String,
    expectedChannel: String?,
    expectedStore: String?,
) {
    @JvmField val version: String
    @JvmField val versionCode: Int
    @JvmField val changelog: String
    @JvmField val apkSha256: String
    @JvmField val signingCertificateSha256: String
    @JvmField val apkUrl: String?
    @JvmField val channel: String?
    @JvmField val store: String?
    @JvmField val expiresAt: Instant
    @JvmField val updateAvailable: Boolean

    @Throws(JSONException::class, GeneralSecurityException::class)
    constructor(manifest: String, currentVersionCode: Long, publicKeyBase64: String) :
        this(manifest, currentVersionCode, publicKeyBase64, null, null)

    init {
        if (publicKeyBase64.isBlank()) {
            throw GeneralSecurityException("Missing update manifest public key.")
        }

        val envelope = JSONObject(manifest)
        val payload = envelope.getString("payload")
        verifyPayloadSignature(payload, envelope.getString("signature"), publicKeyBase64)

        val data = JSONObject(payload)
        version = data.getString("version")
        versionCode = data.getInt("versionCode")
        changelog = data.getString("changelog")
        apkSha256 = normalizeSha256(data.getString("apkSha256"))
        signingCertificateSha256 = normalizeSha256(data.getString("signingCertificateSha256"))
        apkUrl = normalizeOptionalUrl(data.optionalString("apkUrl"))
        channel = normalizeOptionalToken(data.optionalString("channel"))
        store = normalizeOptionalToken(data.optionalString("store"))
        requireExpectedToken("channel", channel, expectedChannel)
        requireExpectedToken("store", store, expectedStore)
        expiresAt = parseAndValidateExpiry(data.optionalString("expiresAt"))
        if (versionCode < currentVersionCode) {
            throw JSONException("Manifest version is older than current version.")
        }
        updateAvailable = versionCode > currentVersionCode
    }

    open fun isExpired(): Boolean = isExpiredAt(Instant.now())

    fun isExpiredAt(now: Instant): Boolean = !expiresAt.isAfter(now)

    // Beta discovery may legitimately select a signed stable release.
    internal fun isAllowedOn(requestedChannel: String): Boolean =
        channel == "stable" || (channel == "beta" && requestedChannel == "beta")

    private companion object {
        private const val MAX_VALIDITY_SECONDS = 14L * 24L * 60L * 60L
        private val SHA_256_HEX_PATTERN = Regex("[0-9a-f]{64}")
        private val ALLOWED_APK_HOSTS = setOf("app.adaway.org", "github.com")
        private const val GITHUB_RELEASE_APK_PATH_PREFIX = "/stevesolun/AdAway/releases/download/"

        // Android optString can stringify JSONObject.NULL as the literal text "null".
        private fun JSONObject.optionalString(key: String): String? =
            if (isNull(key)) null else getString(key)

        @Throws(GeneralSecurityException::class)
        private fun verifyPayloadSignature(
            payload: String,
            signatureBase64: String,
            publicKeyBase64: String,
        ) {
            val keyBytes: ByteArray
            val signatureBytes: ByteArray
            try {
                keyBytes = Base64.getDecoder().decode(publicKeyBase64)
                signatureBytes = Base64.getDecoder().decode(signatureBase64)
            } catch (e: IllegalArgumentException) {
                throw GeneralSecurityException("Invalid manifest signature encoding.", e)
            }

            val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(publicKey)
            verifier.update(payload.toByteArray(Charsets.UTF_8))
            if (!verifier.verify(signatureBytes)) {
                throw GeneralSecurityException("Invalid update manifest signature.")
            }
        }

        @Throws(JSONException::class)
        private fun normalizeSha256(value: String): String {
            val normalized = value.trim { it <= ' ' }.lowercase(Locale.ROOT)
            if (!SHA_256_HEX_PATTERN.matches(normalized)) {
                throw JSONException("Manifest apkSha256 must be a 64-character hex SHA-256.")
            }
            return normalized
        }

        @Throws(JSONException::class)
        private fun normalizeOptionalUrl(value: String?): String? {
            val trimmed = value?.trim { it <= ' ' }?.takeIf { it.isNotEmpty() } ?: return null
            val uri = try {
                URI(trimmed)
            } catch (_: URISyntaxException) {
                throw JSONException("Manifest apkUrl is invalid.")
            }
            if (!"https".equals(uri.scheme, ignoreCase = true)) {
                throw JSONException("Manifest apkUrl must use HTTPS.")
            }
            val host = uri.host?.lowercase(Locale.ROOT)
            if (uri.isOpaque || host.isNullOrBlank()) {
                throw JSONException("Manifest apkUrl must include a host.")
            }
            if (host !in ALLOWED_APK_HOSTS) {
                throw JSONException("Manifest apkUrl host is not allowed.")
            }
            if (uri.port != -1 && uri.port != 443) {
                throw JSONException("Manifest apkUrl must use the default HTTPS port.")
            }
            if (host == "github.com") {
                val path = uri.path
                if (path == null || !path.startsWith(GITHUB_RELEASE_APK_PATH_PREFIX) ||
                    !path.lowercase(Locale.ROOT).endsWith(".apk")
                ) {
                    throw JSONException("Manifest apkUrl must point to the fork GitHub APK release.")
                }
            }
            if (uri.userInfo != null) throw JSONException("Manifest apkUrl must not include user info.")
            if (uri.fragment != null) throw JSONException("Manifest apkUrl must not include a fragment.")
            return trimmed
        }

        private fun normalizeOptionalToken(value: String?): String? =
            value?.trim { it <= ' ' }?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)

        @Throws(JSONException::class)
        private fun requireExpectedToken(name: String, actual: String?, expected: String?) {
            val normalized = normalizeOptionalToken(expected) ?: return
            if (normalized != actual) throw JSONException("Manifest $name does not match request.")
        }

        @Throws(JSONException::class)
        private fun parseAndValidateExpiry(expiresAt: String?): Instant {
            if (expiresAt.isNullOrBlank()) throw JSONException("Manifest expiresAt is required.")
            val expiry = try {
                Instant.parse(expiresAt)
            } catch (_: DateTimeParseException) {
                throw JSONException("Manifest expiresAt must be an ISO-8601 instant.")
            }
            val now = Instant.now()
            if (!expiry.isAfter(now)) throw JSONException("Update manifest is expired.")
            if (expiry.isAfter(now.plusSeconds(MAX_VALIDITY_SECONDS))) {
                throw JSONException("Manifest expiresAt is too far in the future.")
            }
            return expiry
        }
    }
}
