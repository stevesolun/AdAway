package org.adaway.ui.update

import android.app.DownloadManager
import android.content.Context
import androidx.lifecycle.MutableLiveData
import okhttp3.OkHttpClient
import org.adaway.model.update.Manifest
import org.adaway.model.update.UpdateModel
import org.adaway.model.update.UpdateStore
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** Exercise the button's real reservation and enqueue path without touching DownloadManager. */
internal class RetryUpdateModel(context: Context) : UpdateModel(
    context, UpdateModel.VersionInfo(1, "test"),
    OkHttpClient.Builder().addInterceptor { error("Unexpected network request") }.build(),
    null, true, UpdateStore.ADAWAY, null
) {
    @JvmField val refreshed = CountDownLatch(1)
    @JvmField val downloadAttempts = AtomicInteger()
    @JvmField var refreshPreparations = 0
    @JvmField var resumeAttempts = 0

    override fun prepareManifestRefresh() {
        refreshPreparations++
        super.prepareManifestRefresh()
    }

    override fun refreshManifest() = refreshed.countDown()
    override fun resumePendingInstall() { resumeAttempts++ }
    override fun clearUpdateNotification() = Unit
    override fun update(): Long = error("Unexpected synchronous download")

    override fun enqueue(request: DownloadManager.Request): UpdateModel.OwnedDownload? {
        downloadAttempts.incrementAndGet()
        return null
    }

    fun publish(offer: Manifest) {
        (getManifest() as MutableLiveData<Manifest?>).value = offer
    }

    fun signedOffer(): Manifest {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val payload = JSONObject().put("version", "test-update").put("versionCode", 2)
            .put("changelog", "Retry test").put("channel", "stable").put("store", "adaway")
            .put("apkSha256", "a".repeat(64)).put("signingCertificateSha256", "b".repeat(64))
            .put("expiresAt", Instant.now().plusSeconds(3600).toString()).toString()
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(keys.private)
            update(payload.toByteArray(Charsets.UTF_8))
        }.sign()
        val encoder = Base64.getEncoder()
        val signed = JSONObject().put("payload", payload).put("signature", encoder.encodeToString(signature))
        return Manifest(signed.toString(), 1L, encoder.encodeToString(keys.public.encoded), "stable", "adaway")
    }
}
