package org.adaway.ui.update

import android.app.Application
import android.app.DownloadManager
import android.app.DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR
import android.app.DownloadManager.COLUMN_ID
import android.app.DownloadManager.COLUMN_STATUS
import android.app.DownloadManager.COLUMN_TOTAL_SIZE_BYTES
import android.app.DownloadManager.STATUS_FAILED
import android.app.DownloadManager.STATUS_RUNNING
import android.app.DownloadManager.STATUS_SUCCESSFUL
import android.database.Cursor
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import org.adaway.AdAwayApplication
import org.adaway.model.update.Manifest
import org.adaway.model.update.UpdateModel.InstallState
import org.adaway.model.update.downloadTimedOut
import org.adaway.ui.adware.AdwareViewModel
import org.adaway.util.AppExecutors
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Retains update status and download tracking across [UpdateActivity] recreation.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class UpdateViewModel(application: Application) : AdwareViewModel(application) {
    private val updateModel = (application as AdAwayApplication).getUpdateModel()
    private val canCheckForUpdates = updateModel.canCheckForUpdates()
    private val downloadProgress = MediatorLiveData<DownloadStatus?>()
    private val trackedDownload = AtomicLong(-1L)

    init {
        downloadProgress.addSource(updateModel.getInstallState()) { state ->
            if (state == InstallState.DOWNLOADING) startTracking(updateModel.getActiveDownloadId())
            downloadProgress.value = if (state == InstallState.IDLE) null else InstallDownloadStatus(state)
        }
        startTracking(updateModel.getActiveDownloadId())
    }

    open fun getAppManifest(): LiveData<Manifest?> = updateModel.getManifest()

    internal fun usableManifest(): Manifest? = getAppManifest().value?.takeIf {
        !it.isExpired() && it.isAllowedOn(updateModel.getChannel())
    }

    fun canCheckForUpdates(): Boolean = canCheckForUpdates

    internal fun expireAuthorization() = updateModel.expireAuthorization()

    open fun update() {
        val state = updateModel.getCurrentInstallState()
        if (state.isBusy()) return
        val offer = usableManifest()
        if (offer == null || state.requiresCheck() || state == InstallState.PERMISSION_REQUIRED) {
            trackedDownload.set(-1L)
            updateModel.prepareManifestRefresh()
            AppExecutors.getInstance().networkIO().execute(updateModel::refreshManifest)
            return
        }
        updateModel.requestDownload(offer)
    }

    open fun getDownloadProgress(): MutableLiveData<DownloadStatus?> = downloadProgress

    open fun resumePendingInstall() {
        if (updateModel.hasPendingInstall()) updateModel.resumePendingInstall()
    }

    private fun startTracking(downloadId: Long) {
        if (trackedDownload.getAndSet(downloadId) == downloadId || downloadId == -1L) return
        val startedAt = updateModel.getDownloadStartedAt()
        AppExecutors.getInstance().networkIO().execute { trackProgress(downloadId, startedAt) }
    }

    private fun isTracking(downloadId: Long): Boolean =
        trackedDownload.get() == downloadId && updateModel.getCurrentInstallState() == InstallState.DOWNLOADING &&
            updateModel.getActiveDownloadId() == downloadId

    private fun trackProgress(downloadId: Long, startedAt: Long) {
        try {
            val downloadManager = getApplication<Application>().getSystemService(DownloadManager::class.java)
            if (downloadManager == null) {
                Timber.w("Download service unavailable; stopping progress tracking.")
                trackingFailed(downloadId)
                return
            }
            val query = DownloadManager.Query().setFilterById(downloadId)
            val completionPending = AtomicBoolean()
            var missingCount = 0
            while (isTracking(downloadId)) {
                if (downloadTimedOut(startedAt)) {
                    Timber.w("Stopping download progress tracking (timeout).")
                    trackingFailed(downloadId)
                    return
                }

                Thread.sleep(500)
                if (!isTracking(downloadId)) return
                queryDownload(downloadManager, query).use { cursor ->
                    if (cursor == null || !cursor.moveToFirst()) {
                        // Allow about ten seconds for a newly queued download to appear.
                        if (++missingCount > 20) {
                            Timber.w("Download item was not found after repeated queries; stopping tracking.")
                            trackingFailed(downloadId)
                            return
                        }
                        return@use
                    }
                    missingCount = 0
                    val idColumnIndex = cursor.getColumnIndex(COLUMN_ID)
                    if (idColumnIndex < 0 || cursor.getLong(idColumnIndex) != downloadId) {
                        trackingFailed(downloadId)
                        return
                    }
                    val statusColumnIndex = cursor.getColumnIndex(COLUMN_STATUS)
                    if (statusColumnIndex < 0) {
                        Timber.w("Download status column missing; stopping progress tracking.")
                        trackingFailed(downloadId)
                        return
                    }
                    when (cursor.getInt(statusColumnIndex)) {
                        STATUS_FAILED, STATUS_SUCCESSFUL -> {
                            if (completionPending.compareAndSet(false, true)) {
                                AppExecutors.getInstance().mainThread().execute {
                                    try {
                                        if (isTracking(downloadId)) {
                                            updateModel.handleDownloadCompletion(downloadId)
                                        }
                                    } finally {
                                        completionPending.set(false)
                                    }
                                }
                            }
                        }
                        STATUS_RUNNING -> {
                            val totalSizeColumnIndex = cursor.getColumnIndex(COLUMN_TOTAL_SIZE_BYTES)
                            val bytesDownloadedColumnIndex = cursor.getColumnIndex(COLUMN_BYTES_DOWNLOADED_SO_FAR)
                            if (totalSizeColumnIndex < 0 || bytesDownloadedColumnIndex < 0) {
                                Timber.w("Download progress columns missing; stopping progress tracking.")
                                trackingFailed(downloadId)
                                return
                            }
                            val total = cursor.getLong(totalSizeColumnIndex)
                            if (total > 0) {
                                val downloaded = cursor.getLong(bytesDownloadedColumnIndex)
                                postProgress(downloadId, PendingDownloadStatus(downloaded, total))
                            }
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            trackingFailed(downloadId)
        } catch (exception: RuntimeException) {
            Timber.w("Unable to track APK download: %s", exception.javaClass.simpleName)
            trackingFailed(downloadId)
        }
    }

    @VisibleForTesting
    protected open fun queryDownload(downloadManager: DownloadManager, query: DownloadManager.Query): Cursor? =
        downloadManager.query(query)

    private fun postProgress(downloadId: Long, progress: DownloadStatus) {
        AppExecutors.getInstance().mainThread().execute {
            // A queued byte count must not replace a receiver outcome or a newer retry.
            if (isTracking(downloadId)) downloadProgress.value = progress
        }
    }

    private fun trackingFailed(downloadId: Long) {
        AppExecutors.getInstance().mainThread().execute {
            if (trackedDownload.get() == downloadId) updateModel.downloadTrackingFailed(downloadId)
        }
    }

    override fun onCleared() {
        trackedDownload.set(-1L)
        super.onCleared()
    }
}
