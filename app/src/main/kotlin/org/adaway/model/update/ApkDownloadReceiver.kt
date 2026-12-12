package org.adaway.model.update

import android.app.DownloadManager
import android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE
import android.app.DownloadManager.COLUMN_ID
import android.app.DownloadManager.COLUMN_STATUS
import android.app.DownloadManager.STATUS_FAILED
import android.app.DownloadManager.STATUS_SUCCESSFUL
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_INSTALL_PACKAGE
import android.database.Cursor
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import org.adaway.model.update.UpdateModel.InstallState
import org.adaway.util.AppExecutors
import timber.log.Timber
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * Receives DownloadManager completion hints and verifies downloaded application updates.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class ApkDownloadReceiver private constructor(
    private val downloadId: Long,
    private val expectedSha256: String,
    private val expectedSigningCertificateSha256: String,
    private val expiresAt: Instant,
    private val clock: Clock,
    private val onTerminal: Runnable?,
    private val onState: Consumer<InstallState>,
    private val signedManifest: Manifest?,
) : BroadcastReceiver() {
    @Volatile private var pendingInstallUri: Uri? = null
    private val probeLock = Any()
    private val probeQueued = AtomicBoolean()
    private val terminalHandled = AtomicBoolean()
    private val unregistered = AtomicBoolean()
    @Volatile private var cancelled = false
    private val handoffLock = Any()
    internal var installerOpened = false
        private set

    // Only the isolated receiver fixtures omit signed metadata. Production binds expiry
    // and both hashes to the same verified manifest.
    @VisibleForTesting
    protected constructor(
        downloadId: Long,
        expectedSha256: String,
        expectedSigningCertificateSha256: String,
        expiresAt: Instant,
        clock: Clock,
        onTerminal: Runnable?,
        onState: Consumer<InstallState>,
    ) : this(downloadId, expectedSha256, expectedSigningCertificateSha256, expiresAt, clock, onTerminal, onState, null)

    @VisibleForTesting
    protected constructor(
        downloadId: Long,
        expectedSha256: String,
        expectedSigningCertificateSha256: String,
    ) : this(downloadId, expectedSha256, expectedSigningCertificateSha256, null)

    @VisibleForTesting
    protected constructor(
        downloadId: Long,
        expectedSha256: String,
        expectedSigningCertificateSha256: String,
        onTerminal: Runnable?,
    ) : this(
        downloadId, expectedSha256, expectedSigningCertificateSha256,
        Instant.MAX, Clock.systemUTC(), onTerminal, Consumer { }
    )

    internal constructor(
        downloadId: Long,
        manifest: Manifest,
        onTerminal: Runnable?,
        onState: Consumer<InstallState>,
    ) : this(
        downloadId, manifest.apkSha256, manifest.signingCertificateSha256,
        manifest.expiresAt, Clock.systemUTC(), onTerminal, onState, manifest
    )

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_DOWNLOAD_COMPLETE && downloadId > 0 &&
            downloadId == intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        ) {
            // An exported broadcast is only a hint; the provider owns completion state.
            val pending = goAsync()
            handleTerminalDownload(context, Runnable { pending?.finish() }, BROADCAST_BUDGET_MS)
        }
    }

    /** True means a probe was accepted, not that the provider has completed the download. */
    fun handleTerminalDownload(context: Context): Boolean = handleTerminalDownload(context, null, 0L)

    @VisibleForTesting
    internal fun handleTerminalDownload(context: Context, finishBroadcast: Runnable?, budgetMs: Long): Boolean {
        if (cancelled || terminalHandled.get() || downloadId <= 0 || !probeQueued.compareAndSet(false, true)) {
            finishBroadcast?.run()
            return false
        }
        val probe = Probe(context, finishBroadcast, budgetMs)
        try {
            probe.arm()
            executeAsync {
                var completionPosted = false
                try {
                    // Keep at most one follow-up hint while a nonterminal query is in flight.
                    // Neither cancellation nor the calling thread waits for the provider.
                    val status = synchronized(probeLock) {
                        probeQueued.set(false)
                        if (cancelled || terminalHandled.get() || probe.finished) return@executeAsync
                        val status = getDownloadStatus(context)
                        if (status != STATUS_SUCCESSFUL && status != STATUS_FAILED) return@executeAsync
                        if (!probe.claimTerminal()) return@executeAsync
                        status
                    }
                    verifyAndHandoff(context, {
                        if (status == STATUS_FAILED) {
                            onState.accept(InstallState.DOWNLOAD_FAILED)
                            null
                        } else {
                            onState.accept(InstallState.VERIFYING)
                            verify(context) { getDownloadedApkUri(context) }
                        }
                    }, probe)
                    completionPosted = true
                } finally {
                    if (!completionPosted) probe.finish()
                }
            }
        } catch (exception: RuntimeException) {
            probeQueued.set(false)
            probe.finish()
            Timber.w("Unable to schedule download check: %s", exception.javaClass.simpleName)
            return false
        }
        return true
    }

    // A blocked provider, verifier or main queue must not hold Android's PendingResult.
    // Only the winning probe can hand off or report failure, never a duplicate hint.
    private inner class Probe(
        private val context: Context,
        private val finishBroadcast: Runnable?,
        budgetMs: Long,
    ) {
        private val deadline = SystemClock.elapsedRealtime() + budgetMs
        @Volatile var finished = false
            private set
        private var ownsTerminal = false
        private var timeout: ScheduledFuture<*>? = null

        fun arm() {
            if (finishBroadcast != null) {
                val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)
                timeout = deadlines.schedule(Runnable { finish(timedOut = true) }, remaining, MILLISECONDS)
            }
        }

        private fun expired() = finishBroadcast != null && SystemClock.elapsedRealtime() >= deadline

        @Synchronized
        fun claimTerminal(): Boolean {
            if (cancelled || finished || expired()) return false
            ownsTerminal = terminalHandled.compareAndSet(false, true)
            return ownsTerminal
        }

        fun finish(timedOut: Boolean = false): Boolean {
            val terminal = synchronized(this) {
                if (finished) return false
                finished = true
                ownsTerminal
            }
            if (!timedOut) timeout?.cancel(false)
            finishBroadcast?.run()
            if (!timedOut && !expired()) return true

            // A hint alone cannot revoke an active transfer. A later probe must query it afresh.
            if (terminal) {
                AppExecutors.getInstance().mainThread().execute {
                    if (!cancelled) onState.accept(InstallState.INSTALL_FAILED)
                    finishTerminal(context)
                }
            }
            return false
        }
    }

    private fun finishTerminal(context: Context) {
        unregister(context)
        onTerminal?.run()
    }

    protected open fun executeAsync(task: Runnable) {
        AppExecutors.getInstance().downloadIO().execute(task)
    }

    private fun verify(context: Context, readUri: () -> Uri?): Uri? {
        if (!requireFreshAuthorization(context)) return null
        val apkUri = readUri()
        if (apkUri != null && isVerifiedApk(context, apkUri)) return apkUri
        onState.accept(InstallState.VERIFICATION_FAILED)
        return null
    }

    // Both provider reads and permission-return verification run off main. Revocation never
    // waits on these reads, and the installer rechecks the signed authorization on main.
    private fun verifyAndHandoff(context: Context, work: () -> Uri?, probe: Probe? = null) {
        val verified = try {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val uri = work()
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            uri
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            onState.accept(InstallState.INSTALL_FAILED)
            null
        } catch (exception: RuntimeException) {
            Timber.w("Unable to verify downloaded APK: %s", exception.javaClass.simpleName)
            onState.accept(InstallState.INSTALL_FAILED)
            null
        }
        AppExecutors.getInstance().mainThread().execute {
            if (probe != null && !probe.finish()) return@execute
            try {
                if (!cancelled && verified != null) installApk(context, verified)
            } catch (exception: RuntimeException) {
                Timber.w("Unable to open APK: %s", exception.javaClass.simpleName)
                pendingInstallUri = null
                onState.accept(InstallState.INSTALL_FAILED)
            } finally {
                if (probe != null) finishTerminal(context)
            }
        }
    }

    protected open fun queryDownload(context: Context): Cursor? {
        val downloadManager = context.getSystemService(DownloadManager::class.java)
        if (downloadManager == null) {
            Timber.w("Download service unavailable for id: %s.", downloadId)
            return null
        }
        return downloadManager.query(DownloadManager.Query().setFilterById(downloadId))
    }

    private fun getDownloadStatus(context: Context): Int {
        return try {
            queryDownload(context).use { cursor ->
                if (cursor == null || !cursor.moveToFirst()) return -1
                val idColumn = cursor.getColumnIndex(COLUMN_ID)
                val statusColumn = cursor.getColumnIndex(COLUMN_STATUS)
                if (idColumn < 0 || statusColumn < 0 || cursor.getLong(idColumn) != downloadId) {
                    Timber.w("Download row does not match id: %s.", downloadId)
                    return -1
                }
                cursor.getInt(statusColumn)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            -1
        } catch (exception: RuntimeException) {
            Timber.w("Unable to query download: %s", exception.javaClass.simpleName)
            -1
        }
    }

    protected open fun getDownloadedApkUri(context: Context): Uri? =
        context.getSystemService(DownloadManager::class.java)?.getUriForDownloadedFile(downloadId)

    fun cancel() {
        // Revocation must not wait for a background APK read while holding the model lock.
        synchronized(handoffLock) {
            cancelled = true
            pendingInstallUri = null
        }
    }

    internal fun unregister(context: Context) {
        if (!unregistered.compareAndSet(false, true)) return
        try {
            context.unregisterReceiver(this)
        } catch (exception: RuntimeException) {
            Timber.d("Unable to unregister APK receiver: %s", exception.javaClass.simpleName)
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    protected open fun installApk(context: Context, apkUri: Uri) {
        if (!requireFreshAuthorization(context)) return
        if (!canRequestPackageInstalls(context)) {
            val settings = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!startActivityIfResolvable(context, settings, "install-permission settings")) {
                pendingInstallUri = null
                reportLaunchFailure(context)
                return
            }
            synchronized(handoffLock) {
                if (cancelled) return
                pendingInstallUri = apkUri
            }
            onState.accept(InstallState.PERMISSION_REQUIRED)
            Timber.w("APK install permission is disabled; opened install-permission settings.")
            return
        }

        val install = Intent(ACTION_INSTALL_PACKAGE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // Avoid querying DownloadProvider for a MIME type during main-thread resolution.
            .setDataAndType(apkUri, "application/vnd.android.package-archive")
        pendingInstallUri = null
        if (startActivityIfResolvable(context, install, "APK installer")) {
            // Opening another app is not evidence that the update was installed.
            onState.accept(InstallState.INSTALLER_OPENED)
        } else {
            reportLaunchFailure(context)
        }
    }

    private fun reportLaunchFailure(context: Context) {
        if (requireFreshAuthorization(context)) onState.accept(InstallState.INSTALL_FAILED)
    }

    fun hasPendingInstall(): Boolean = !cancelled && pendingInstallUri != null

    fun resumePendingInstall(context: Context) {
        val apkUri = synchronized(handoffLock) {
            val uri = pendingInstallUri ?: return
            pendingInstallUri = null
            uri
        }
        if (!requireFreshAuthorization(context)) return
        try {
            if (!canRequestPackageInstalls(context)) {
                // A denied return ends this attempt. A later resume is not a new user request.
                onState.accept(InstallState.PERMISSION_DENIED)
                return
            }
            onState.accept(InstallState.VERIFYING)
            executeAsync {
                verifyAndHandoff(context, { verify(context) { apkUri } })
            }
        } catch (exception: RuntimeException) {
            Timber.w("Unable to resume APK installation: %s", exception.javaClass.simpleName)
            onState.accept(InstallState.INSTALL_FAILED)
        }
    }

    private fun requireFreshAuthorization(context: Context): Boolean {
        if (cancelled) return false
        if (!expiresAt.isAfter(clock.instant())) {
            pendingInstallUri = null
            onState.accept(InstallState.METADATA_EXPIRED)
            return false
        }
        if (signedManifest != null && !signedManifest.isAllowedOn(currentUpdateChannel(context))) {
            cancel()
            onState.accept(InstallState.IDLE)
            return false
        }
        return true
    }

    protected open fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    protected open fun isVerifiedApk(context: Context, apkUri: Uri): Boolean =
        ApkIntegrityVerifier.matchesSha256(context, apkUri, expectedSha256) &&
            ApkIntegrityVerifier.matchesSigningCertificateSha256(
                context, apkUri, expectedSigningCertificateSha256
            )

    protected open fun startActivityIfResolvable(
        context: Context,
        intent: Intent,
        target: String,
    ): Boolean {
        if (intent.resolveActivity(context.packageManager) == null) {
            Timber.w("No activity available to open %s.", target)
            return false
        }
        return try {
            // Resolution and APK verification can take time. Check again at the handoff.
            if (!requireFreshAuthorization(context)) return false
            synchronized(handoffLock) {
                if (cancelled) return false
                context.startActivity(intent)
                if (intent.action == ACTION_INSTALL_PACKAGE) installerOpened = true
            }
            true
        } catch (exception: ActivityNotFoundException) {
            Timber.w("No activity to open %s.", target)
            false
        } catch (exception: SecurityException) {
            Timber.w("Permission prevented opening %s.", target)
            false
        }
    }

    private companion object {
        const val BROADCAST_BUDGET_MS = 8_000L
        val deadlines = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "ApkBroadcastDeadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
