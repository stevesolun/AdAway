package org.adaway.model.source

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.adaway.AdAwayApplication
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.SourceType.FILE
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.ROOT
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.error.HostError.UPDATE_IN_PROGRESS
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.PendingSourceApply.FileChange

/** Re-read a saved document without network access, a global refresh, or starting protection. */
class FileSourceImportWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val app = applicationContext as AdAwayApplication
        val id = inputData.getInt(SOURCE_ID, -1)
        val expected = inputData.getString(CONFIGURATION) ?: return Result.failure()
        return try {
            app.sourceOperations.acquire().use {
                if (isStopped) return Result.retry()
                val sources = AppDatabase.getInstance(app).hostsSourceDao()
                val source = sources.getById(id).orElse(null)
                // A delayed job must not fetch a replacement URL or clear a disabled source.
                if (source == null || !source.isEnabled || source.type != FILE ||
                    expected != SourceApplyState.fingerprint(listOf(source))
                ) return Result.success()
                // The VPN reads the new generation directly. A system hosts file does not.
                // Mark before importing so Room cannot publish the new counts first.
                if (PreferenceHelper.getAdBlockMethod(app) == ROOT) {
                    app.getPendingSourceApply().requireSeparateApply()
                }
                val receipt = app.getSourceModel().retrieveHostsSourceWithReceipt(id)
                val before = inputData.getString(BASELINE)
                val after = inputData.getString(TARGET)
                val revision = inputData.getLong(REVISION, -1L)
                val pending = app.getPendingSourceApply()
                if (!isStopped && receipt == expected && before != null && after != null && before != after &&
                    revision >= 0 && revision == pending.settledSelectionRevision() &&
                    PreferenceHelper.getAdBlockMethod(app) == VPN &&
                    after == SourceApplyState.fingerprint(sources.getAll())
                ) {
                    pending.vpnFileImport.postValue(FileChange(before, after, revision))
                }
                Result.success()
            }
        } catch (error: HostErrorException) {
            // File failures are recorded on the source. Retry only transient contention.
            if (error.getError() == UPDATE_IN_PROGRESS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val SOURCE_ID = "file_source_id"
        private const val CONFIGURATION = "file_configuration"
        private const val BASELINE = "file_baseline"
        private const val TARGET = "file_target"
        private const val REVISION = "file_selection_revision"

        internal fun enqueue(context: Context, source: HostsSource, change: FileChange?) {
            val request = OneTimeWorkRequest.Builder(FileSourceImportWorker::class.java)
                .setInputData(Data.Builder()
                    .putInt(SOURCE_ID, source.id)
                    .putString(CONFIGURATION, SourceApplyState.fingerprint(listOf(source)))
                    .putString(BASELINE, change?.before)
                    .putString(TARGET, change?.after)
                    .putLong(REVISION, change?.revision ?: -1L)
                    .build())
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("ImportDocument:${source.id}", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
