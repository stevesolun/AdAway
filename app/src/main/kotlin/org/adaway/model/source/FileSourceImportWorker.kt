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
import org.adaway.model.error.HostError.UPDATE_IN_PROGRESS
import org.adaway.model.error.HostErrorException

/** Re-read a saved document without network access, a global refresh, or starting protection. */
class FileSourceImportWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val app = applicationContext as AdAwayApplication
        val id = inputData.getInt(SOURCE_ID, -1)
        val expected = inputData.getString(CONFIGURATION) ?: return Result.failure()
        return try {
            app.sourceOperations.acquire().use {
                if (isStopped) return Result.retry()
                val source = AppDatabase.getInstance(app).hostsSourceDao().getById(id).orElse(null)
                // A delayed job must not fetch a replacement URL or clear a disabled source.
                if (source == null || !source.isEnabled || source.type != FILE ||
                    expected != SourceApplyState.fingerprint(listOf(source))
                ) return Result.success()
                // The VPN reads the new generation directly. A system hosts file does not.
                // Mark before importing so Room cannot publish the new counts first.
                if (PreferenceHelper.getAdBlockMethod(app) == ROOT) {
                    app.getPendingSourceApply().requireSeparateApply()
                }
                app.getSourceModel().retrieveHostsSourceWithReceipt(id)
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

        internal fun enqueue(context: Context, source: HostsSource) {
            val request = OneTimeWorkRequest.Builder(FileSourceImportWorker::class.java)
                .setInputData(Data.Builder()
                    .putInt(SOURCE_ID, source.id)
                    .putString(CONFIGURATION, SourceApplyState.fingerprint(listOf(source)))
                    .build())
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("ImportDocument:${source.id}", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
