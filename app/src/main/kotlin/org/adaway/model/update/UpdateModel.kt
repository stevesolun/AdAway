package org.adaway.model.update

import android.app.DownloadManager
import android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE
import android.app.NotificationManager
import android.content.Context
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.adaway.BuildConfig
import org.adaway.R
import org.adaway.helper.NotificationHelper
import org.adaway.helper.PreferenceHelper
import org.adaway.model.update.UpdateStore.ADAWAY
import org.adaway.util.AppExecutors
import org.adaway.util.Constants.PREFS_NAME
import org.adaway.util.MetadataBody
import org.json.JSONArray
import org.json.JSONException
import timber.log.Timber
import java.io.IOException
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.security.GeneralSecurityException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

internal fun currentUpdateChannel(context: Context): String =
    if (PreferenceHelper.getIncludeBetaReleases(context)) "beta" else "stable"

internal fun downloadTimedOut(startedAt: Long): Boolean =
    SystemClock.elapsedRealtime() - startedAt > TimeUnit.MINUTES.toMillis(15)

/**
 * Checks for signed application updates and owns the active download and installer continuation.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class UpdateModel internal constructor(
    private val context: Context,
    private val versionInfo: VersionInfo,
    private val client: OkHttpClient,
    private val manifestUrl: String?,
    private val directApkUpdatesEnabled: Boolean,
    private val storeOverride: UpdateStore?,
    private val manifestPublicKeyBase64: String?,
) : SharedPreferences.OnSharedPreferenceChangeListener {
    enum class InstallState {
        IDLE, DOWNLOADING, VERIFYING, PERMISSION_REQUIRED, INSTALLER_OPENED,
        DOWNLOAD_FAILED, VERIFICATION_FAILED, INSTALL_FAILED, METADATA_EXPIRED,
        CHECKING, CHECK_FAILED, STABLE_FEED_UNAVAILABLE, PERMISSION_DENIED;

        fun requiresCheck(): Boolean =
            this == METADATA_EXPIRED || this == CHECK_FAILED || this == STABLE_FEED_UNAVAILABLE ||
                this == PERMISSION_DENIED

        fun isBusy(): Boolean = this == CHECKING || this == DOWNLOADING || this == VERIFYING

        internal fun holdsAuthorization(): Boolean =
            this == DOWNLOADING || this == VERIFYING || this == PERMISSION_REQUIRED
    }

    private val expiryHandler = Handler(Looper.getMainLooper())
    private val onExpiry = Runnable { expireAuthorization() }
    private var providerDeadline: Runnable? = null
    private val manifest: MutableLiveData<Manifest?> = object : MutableLiveData<Manifest?>() {
        override fun onActive() {
            // Handler delays use uptime. Recheck wall time before serving a returning Home
            // or Updates observer, including after the device has been asleep.
            expireAuthorization()
        }

        override fun onInactive() {
            if (!currentInstallState.holdsAuthorization()) expiryHandler.removeCallbacks(onExpiry)
        }
    }
    private val installState = MutableLiveData(InstallState.IDLE)
    // The same receiver owns re-verification after settings, even after it unregisters.
    @Volatile private var receiver: ApkDownloadReceiver? = null
    @Volatile private var currentInstallState = InstallState.IDLE
    @Volatile private var activeDownloadId = -1L
    @Volatile private var downloadStartedAt = 0L
    private var ownedDownload: OwnedDownload? = null

    // Home, WorkManager and the update screen share this model. Never hold its monitor over HTTP.
    @Volatile private var revision = 0L
    private var explicitCheck = false
    private var requestedChannel: String? = null

    final override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        if (key == null || key == context.getString(R.string.pref_update_include_beta_releases_key)) {
            onChannelChanged()
        }
    }

    init {
        if (directApkUpdatesEnabled) {
            // SharedPreferences holds listeners weakly. R8 can remove an otherwise unread
            // listener field, so register the application-scoped model itself.
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(this)
        }
    }

    constructor(context: Context) : this(
        context, VersionInfo.get(context), OkHttpClient.Builder().build(), null,
        BuildConfig.DIRECT_APK_UPDATES_ENABLED, null, null
    ) {
        ApkUpdateService.syncPreferences(context)
    }

    open fun getVersionCode(): Int = versionInfo.code

    open fun getVersionName(): String = versionInfo.name

    open fun getManifest(): LiveData<Manifest?> = manifest

    open fun getInstallState(): LiveData<InstallState> = installState

    open fun getCurrentInstallState(): InstallState = currentInstallState

    open fun getActiveDownloadId(): Long =
        if (currentInstallState == InstallState.DOWNLOADING) activeDownloadId else -1L

    open fun getDownloadStartedAt(): Long = downloadStartedAt

    internal open fun providerTimeoutMs(): Long = 30_000L

    open fun getStore(): UpdateStore = storeOverride ?: UpdateStore.getApkStore(context)

    open fun getChannel(): String = currentUpdateChannel(context)

    @Synchronized
    private fun onChannelChanged() {
        val channel = getChannel()
        if (requestedChannel == null || requestedChannel == channel) return
        // Disabling beta does not revoke a signed stable release selected by discovery.
        val previous = manifest.value
        if (currentInstallState != InstallState.CHECKING && previous != null &&
            !previous.isExpired() && previous.isAllowedOn(channel) &&
            (channel == "stable" || currentInstallState.holdsAuthorization())
        ) return
        cancelPreviousInstall()
        requestedChannel = null
        setInstallState(InstallState.IDLE)
    }

    @Synchronized
    internal fun expireAuthorization() {
        if (currentInstallState == InstallState.CHECKING) return
        if (manifest.value?.isExpired() != true) {
            scheduleExpiry()
            return
        }
        cancelPreviousInstall()
        setInstallState(InstallState.METADATA_EXPIRED)
    }

    private fun scheduleExpiry() {
        expiryHandler.removeCallbacks(onExpiry)
        val offer = manifest.value ?: return
        if (!manifest.hasActiveObservers() && !currentInstallState.holdsAuthorization()) return
        val remaining = Duration.between(Instant.now(), offer.expiresAt).toMillis()
        expiryHandler.postDelayed(onExpiry, remaining.coerceAtLeast(1L))
    }

    private fun canSelfUpdate(): Boolean = directApkUpdatesEnabled && getStore() == ADAWAY

    fun canCheckForUpdates(): Boolean = canSelfUpdate() && versionInfo.isValid()

    private fun onMain(publish: Runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            publish.run()
        } else {
            AppExecutors.getInstance().mainThread().execute(publish)
        }
    }

    private fun setInstallState(state: InstallState): Long =
        transition(state, explicit = state == InstallState.CHECKING)

    @Synchronized
    private fun transition(
        state: InstallState,
        checked: Manifest? = null,
        explicit: Boolean = false,
    ): Long {
        val token = ++revision
        explicitCheck = explicit
        currentInstallState = state
        scheduleProviderDeadline(token, state)
        onMain {
            if (token != revision) return@onMain
            // The UI reserves an explicit check before the network executor starts it.
            if (state == InstallState.CHECKING && installState.value == state && manifest.value == null) {
                return@onMain
            }
            // Never mix queued postValue(null) with a newer successful setValue.
            if (state == InstallState.IDLE || state == InstallState.CHECKING || state.requiresCheck()) {
                if (state != InstallState.CHECKING && checked?.updateAvailable != true) {
                    clearUpdateNotification()
                }
                manifest.value = checked
            }
            // A manifest observer can itself start another check.
            if (token == revision) {
                scheduleExpiry()
                installState.value = state
            }
        }
        return token
    }

    // The progress tracker only sees assigned IDs. Bound provider enqueue and every
    // verification path (broadcast, polling and settings return) independently of the UI.
    private fun scheduleProviderDeadline(token: Long, state: InstallState) {
        providerDeadline?.let(expiryHandler::removeCallbacks)
        providerDeadline = null
        val failure = when {
            state == InstallState.DOWNLOADING && activeDownloadId <= 0 -> InstallState.DOWNLOAD_FAILED
            state == InstallState.VERIFYING -> InstallState.INSTALL_FAILED
            else -> return
        }
        val deadline = Runnable {
            synchronized(this) {
                if (revision != token) return@synchronized
                cancelPreviousInstall()
                setInstallState(failure)
            }
        }
        providerDeadline = deadline
        expiryHandler.postDelayed(deadline, providerTimeoutMs())
    }

    internal open fun clearUpdateNotification() {
        try {
            context.getSystemService(NotificationManager::class.java)
                ?.cancel(NotificationHelper.UPDATE_APP_NOTIFICATION_ID)
        } catch (exception: RuntimeException) {
            Timber.w("Unable to clear update notification: %s", exception.javaClass.simpleName)
        }
    }

    private fun onInstallState(downloadId: Long, state: InstallState) {
        onMain {
            synchronized(this) {
                if (activeDownloadId != downloadId) return@synchronized
                // Android may still need the URI after startActivity returns.
                if (state == InstallState.INSTALLER_OPENED) ownedDownload = null
                if (!state.holdsAuthorization()) cancelPreviousInstall()
                setInstallState(state)
            }
        }
    }

    /** Revoke the previous authorization immediately, before queuing the network operation. */
    @Synchronized
    open fun prepareManifestRefresh() {
        cancelPreviousInstall()
        setInstallState(InstallState.CHECKING)
    }

    open fun refreshManifest() {
        checkManifest(explicit = true)
    }

    open fun checkForUpdate() {
        checkForUpdateManifest()
    }

    open fun checkForUpdateManifest(): Manifest? = checkManifest(explicit = false)

    @Synchronized
    private fun beginCheck(explicit: Boolean): Pair<Long, String>? {
        if (!explicit && explicitCheck) return null
        val channel = getChannel()
        if (currentInstallState.holdsAuthorization()) {
            // A dismissed screen no longer polls DownloadManager or resumes the installer.
            val timedOut = currentInstallState == InstallState.DOWNLOADING &&
                activeDownloadId > 0 && downloadTimedOut(downloadStartedAt)
            val previous = manifest.value
            if (!timedOut && previous != null && !previous.isExpired() && previous.isAllowedOn(channel)) return null
            cancelPreviousInstall()
        }
        requestedChannel = channel
        return transition(InstallState.CHECKING, explicit = explicit) to channel
    }

    private class CheckResult(val state: InstallState, val manifest: Manifest? = null)

    private fun checkManifest(explicit: Boolean): Manifest? {
        val (token, channel) = beginCheck(explicit) ?: return null
        val result = try {
            downloadManifest(channel)
        } catch (exception: IOException) {
            failedCheck(exception)
        } catch (exception: JSONException) {
            failedCheck(exception)
        } catch (exception: GeneralSecurityException) {
            failedCheck(exception)
        } catch (exception: RuntimeException) {
            failedCheck(exception)
        }
        // Workers need a synchronous answer. Keep install authorization blocked until the
        // same result reaches the main thread, even if an older manifest is still observable.
        if (token != revision) return null
        onMain {
            synchronized(this) {
                if (token != revision) return@onMain
                if (channel != getChannel()) {
                    setInstallState(InstallState.IDLE)
                } else if (result.manifest?.isExpired() == true) {
                    setInstallState(InstallState.METADATA_EXPIRED)
                } else {
                    transition(result.state, result.manifest)
                }
            }
        }
        return result.manifest?.takeUnless { it.isExpired() || channel != getChannel() }
    }

    private fun failedCheck(exception: Exception): CheckResult {
        // JSON and HTTP exceptions can include the response body or a redirected URL.
        Timber.w("Unable to download or verify update manifest: %s", exception.javaClass.simpleName)
        return CheckResult(InstallState.CHECK_FAILED)
    }

    @Throws(IOException::class, JSONException::class, GeneralSecurityException::class)
    private fun downloadManifest(requestedChannel: String): CheckResult {
        if (!canCheckForUpdates()) return CheckResult(InstallState.IDLE)
        val store = getStore()
        val source = when {
            manifestUrl != null -> ReleaseManifestSource(manifestUrl, requestedChannel)
            requestedChannel == "beta" -> findReleaseManifest(true)
            else -> ReleaseManifestSource(ReleaseManifestSource.STABLE_URL, "stable")
        } ?: return CheckResult(InstallState.CHECK_FAILED)
        if (requestedChannel != getChannel()) return CheckResult(InstallState.IDLE)

        val httpUrl = source.url.toHttpUrl().newBuilder()
            .addQueryParameter("versionCode", versionInfo.code.toString())
            .addQueryParameter("sdkCode", SDK_INT.toString())
            .addQueryParameter("channel", source.channel)
            .addQueryParameter("store", store.getName())
            .build()
        val request = Request.Builder().url(httpUrl).build()
        client.newCall(request).execute().use { response ->
            // Beta discovery can also select a stable asset. Only the direct stable feed
            // has a distinct missing-feed verdict, never an implicit channel fallback.
            if (response.code == HTTP_NOT_FOUND && requestedChannel == "stable") {
                return CheckResult(InstallState.STABLE_FEED_UNAVAILABLE)
            }
            if (!response.isSuccessful) return CheckResult(InstallState.CHECK_FAILED)
            val verified = Manifest(
                MetadataBody.read(response.body, MetadataBody.DETAIL_BYTES),
                versionInfo.code.toLong(),
                manifestPublicKeyBase64 ?: context.getString(R.string.update_manifest_public_key),
                source.channel,
                store.getName(),
            )
            return CheckResult(InstallState.IDLE, verified)
        }
    }

    @Throws(IOException::class, JSONException::class)
    private fun findReleaseManifest(includeBeta: Boolean): ReleaseManifestSource? {
        val request = Request.Builder()
            .url(ReleaseManifestSource.RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val listing = MetadataBody.read(response.body, MetadataBody.DIRECTORY_CATALOG_BYTES)
            return ReleaseManifestSource.latest(JSONArray(listing), includeBeta)
        }
    }

    /** Returns the download ID, or -1 if no download was started. */
    open fun update(): Long {
        val token = reserveDownload(null)
        return if (token < 0) -1L else enqueueDownload(token)
    }

    /** Reserve the displayed offer on tap, without waiting on DownloadProvider on main. */
    internal fun requestDownload(offer: Manifest) {
        val token = reserveDownload(offer)
        if (token < 0) return
        try {
            AppExecutors.getInstance().downloadIO().execute { enqueueDownload(token) }
        } catch (_: RejectedExecutionException) {
            synchronized(this) {
                if (token == revision) setInstallState(InstallState.DOWNLOAD_FAILED)
            }
        }
    }

    private fun reserveDownload(offer: Manifest?): Long {
        if (!canSelfUpdate()) return -1L
        return synchronized(this) {
            if (currentInstallState.isBusy() || currentInstallState.requiresCheck() ||
                currentInstallState == InstallState.PERMISSION_REQUIRED
            ) return -1L
            val manifest = this.manifest.value
            if (manifest == null || !manifest.updateAvailable) return -1L
            if (offer != null && offer !== manifest) return -1L
            if (!manifest.isAllowedOn(getChannel())) {
                cancelPreviousInstall()
                setInstallState(InstallState.IDLE)
                return -1L
            }
            if (manifest.isExpired()) {
                cancelPreviousInstall()
                setInstallState(InstallState.METADATA_EXPIRED)
                return -1L
            }
            cancelPreviousInstall()
            setInstallState(InstallState.DOWNLOADING)
        }
    }

    private fun enqueueDownload(token: Long): Long {
        val manifest = synchronized(this) {
            if (token != revision) return -1L
            val offer = this.manifest.value
            if (offer == null || !offer.isAllowedOn(getChannel()) || offer.isExpired()) {
                setInstallState(if (offer?.isExpired() == true) InstallState.METADATA_EXPIRED else InstallState.IDLE)
                return -1L
            }
            offer
        }
        val queued = try {
            if (Thread.currentThread().isInterrupted) null else download(manifest)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (exception: RuntimeException) {
            Timber.w("Unable to queue APK download: %s", exception.javaClass.simpleName)
            null
        }
        val downloadId = queued?.id ?: -1L
        try {
            val receiver = synchronized(this) {
                // Enqueue can return after the authorization was revoked or replaced.
                if (token != revision || this.manifest.value !== manifest) {
                    queued?.discard()
                    return -1L
                }
                if (queued == null || Thread.currentThread().isInterrupted) {
                    queued?.discard()
                    setInstallState(InstallState.DOWNLOAD_FAILED)
                    return -1L
                }
                ownedDownload = queued
                if (manifest.isExpired() || !manifest.isAllowedOn(getChannel())) {
                    cancelPreviousInstall()
                    setInstallState(if (manifest.isExpired()) InstallState.METADATA_EXPIRED else InstallState.IDLE)
                    return -1L
                }
                downloadStartedAt = SystemClock.elapsedRealtime()
                activeDownloadId = downloadId
                val receiver = createReceiver(downloadId, manifest) { onInstallState(downloadId, it) }
                this.receiver = receiver
                // DownloadProvider can use another privileged UID. The receiver independently
                // checks the owned row and verifies the APK before acting on a broadcast.
                ContextCompat.registerReceiver(
                    context, receiver, IntentFilter(ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED
                )
                // Publish again now that tracking has an ID, including to a recreated screen.
                setInstallState(InstallState.DOWNLOADING)
                receiver
            }
            receiver.handleTerminalDownload(context)
        } catch (exception: RuntimeException) {
            Timber.w("Unable to monitor APK download: %s", exception.javaClass.simpleName)
            downloadTrackingFailed(downloadId)
            return -1L
        }
        return downloadId
    }

    private fun cancelPreviousInstall() {
        activeDownloadId = -1L
        val previous = receiver
        receiver = null
        previous?.cancel()
        previous?.unregister(context)
        val revoked = ownedDownload
        ownedDownload = null
        // A concurrent cancel can win the model lock just after startActivity but before
        // INSTALLER_OPENED is delivered. cancel() synchronizes with that handoff.
        if (previous?.installerOpened != true) revoked?.discard()
    }

    internal open fun createReceiver(
        downloadId: Long,
        manifest: Manifest,
        onState: Consumer<InstallState>,
    ) = ApkDownloadReceiver(
        downloadId, manifest, null, onState
    )

    open fun hasPendingInstall(): Boolean =
        currentInstallState == InstallState.PERMISSION_REQUIRED && receiver?.hasPendingInstall() == true

    open fun resumePendingInstall() {
        val installer = receiver ?: return
        if (currentInstallState != InstallState.PERMISSION_REQUIRED || !canSelfUpdate()) return
        installer.resumePendingInstall(context)
    }

    /** Polling is only a hint, just like the broadcast; the receiver rechecks the owned row. */
    open fun handleDownloadCompletion(downloadId: Long) {
        val current = synchronized(this) { if (downloadId == activeDownloadId) receiver else null }
        current?.handleTerminalDownload(context)
    }

    @Synchronized
    open fun downloadTrackingFailed(downloadId: Long) {
        if (downloadId > 0 && activeDownloadId == downloadId && currentInstallState == InstallState.DOWNLOADING) {
            cancelPreviousInstall()
            setInstallState(InstallState.DOWNLOAD_FAILED)
        }
    }

    private fun download(manifest: Manifest): OwnedDownload? {
        Timber.i("Downloading application update %d.", manifest.versionCode)
        val uri = Uri.parse(manifest.apkUrl ?: DOWNLOAD_URL + manifest.versionCode)
        val request = DownloadManager.Request(uri)
            .setTitle("AdAway ${manifest.version}")
            .setDescription(context.getString(R.string.update_notification_description))
        return enqueue(request)
    }

    // Only a successful enqueue can supply a removal operation. Broadcast and polling IDs
    // never flow into DownloadManager.remove, even if the receiver has already been detached.
    internal open fun enqueue(request: DownloadManager.Request): OwnedDownload? {
        val manager = context.getSystemService(DownloadManager::class.java) ?: return null
        val id = manager.enqueue(request)
        if (id <= 0) return null
        return OwnedDownload(id) { manager.remove(id) }
    }

    internal class OwnedDownload(val id: Long, private val remove: () -> Unit) {
        fun discard() {
            try {
                AppExecutors.getInstance().downloadIO().execute {
                    try {
                        remove()
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    } catch (exception: RuntimeException) {
                        Timber.w("Unable to remove revoked APK: %s", exception.javaClass.simpleName)
                    }
                }
            } catch (exception: RejectedExecutionException) {
                Timber.w("Unable to schedule revoked APK removal: %s", exception.javaClass.simpleName)
            }
        }
    }

    internal class VersionInfo(val code: Int, val name: String) {
        fun isValid(): Boolean = code > 0

        companion object {
            @JvmStatic
            @Suppress("DEPRECATION")
            fun get(context: Context): VersionInfo = try {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                VersionInfo(info.versionCode, info.versionName ?: "development")
            } catch (_: PackageManager.NameNotFoundException) {
                VersionInfo(0, "development")
            }
        }
    }

    private companion object {
        private const val DOWNLOAD_URL = "https://app.adaway.org/adaway.apk?versionCode="
    }
}
