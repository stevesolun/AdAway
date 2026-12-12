package org.adaway.model.source

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingPeriodicWorkPolicy.UPDATE
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.adaway.AdAwayApplication
import org.adaway.db.AppDatabase
import org.adaway.helper.NotificationHelper
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.ROOT
import org.adaway.model.error.HostErrorException
import org.adaway.util.Constants
import timber.log.Timber
import java.util.concurrent.TimeUnit.HOURS

/**
 * Schedules periodic hosts source checks and immediate updates with WorkManager.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object SourceUpdateService {
    const val WORK_NAME = "HostsUpdateWork"
    const val WORK_NAME_NOW = "HostsUpdateWorkNow"
    const val APPLIED_CONFIGURATION = "applied_source_configuration"
    const val DOWNLOADED_CONFIGURATION = "downloaded_source_configuration"
    private const val PERIODIC_ROOT_RECEIPT = "periodic_root_receipt"
    private const val RETRIEVING = "retrieving"

    /** Called while holding the source lease, after an explicit revert succeeds. */
    internal fun discardPendingRootApply(context: Context): Boolean =
        context.getSharedPreferences(Constants.PREFS_PENDING_SOURCE_APPLY, Context.MODE_PRIVATE)
            .edit().remove(PERIODIC_ROOT_RECEIPT).commit()

    @JvmStatic
    fun enable(context: Context, unmeteredNetworkOnly: Boolean) {
        enqueueWork(context, UPDATE, unmeteredNetworkOnly)
    }

    @JvmStatic
    fun disable(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    /** Refresh all enabled sources after a subscription or import. */
    @JvmStatic
    fun enqueueUpdateNow(context: Context) {
        val request = OneTimeWorkRequest.Builder(HostsSourcesImmediateUpdateWorker::class.java)
            .setConstraints(constraints(PreferenceHelper.getUpdateOnlyOnWifi(context)))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME_NOW, ExistingWorkPolicy.REPLACE, request)
    }

    @JvmStatic
    fun syncPreferences(context: Context) {
        if (PreferenceHelper.getUpdateCheckHostsDaily(context)) {
            enqueueWork(context, UPDATE, PreferenceHelper.getUpdateOnlyOnWifi(context))
        } else {
            disable(context)
        }
    }

    private fun enqueueWork(context: Context, workPolicy: ExistingPeriodicWorkPolicy, unmeteredNetworkOnly: Boolean) {
        val request = PeriodicWorkRequest.Builder(HostsSourcesUpdateWorker::class.java, 1, HOURS)
            .setConstraints(constraints(unmeteredNetworkOnly))
            .setInitialDelay(3, HOURS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, workPolicy, request)
    }

    private fun constraints(unmeteredNetworkOnly: Boolean): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (unmeteredNetworkOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresStorageNotLow(true)
        .build()

    /**
     * Checks for hosts source updates and installs them if requested.
     *
     * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
     */
    open class HostsSourcesUpdateWorker(context: Context, workerParams: WorkerParameters) :
        Worker(context, workerParams) {

        override fun doWork(): Result {
            Timber.i("Starting update worker")
            val application = applicationContext as AdAwayApplication
            return try {
                application.getSourceOperations().acquire().use {
                    updateWithLease(application)
                }
            } catch (exception: HostErrorException) {
                Timber.i(exception, "Source operation busy; retrying background update.")
                Result.retry()
            }
        }

        private fun updateWithLease(application: AdAwayApplication): Result {
            if (isStopped) return Result.retry()
            val automatic = PreferenceHelper.getAutomaticUpdateDaily(application)
            // VPN queries already use the committed generation, but writing a system hosts
            // file is a separate operation. A fresh timestamp cannot prove it ran.
            val method = PreferenceHelper.getAdBlockMethod(application)
            val root = automatic && method == ROOT
            val checkpoint = application.getSharedPreferences(Constants.PREFS_PENDING_SOURCE_APPLY, Context.MODE_PRIVATE)
            val receipt = checkpoint.getString(PERIODIC_ROOT_RECEIPT, null)
            if (receipt != null) {
                if (root && receipt != RETRIEVING && receipt == currentSelection(application)) {
                    return applyRootUpdate(application)
                }
                if (!root) checkpoint.edit().remove(PERIODIC_ROOT_RECEIPT).apply()
            }
            val hasUpdate = try {
                (root && receipt != null) || application.getSourceModel().checkForUpdate()
            } catch (exception: HostErrorException) {
                Timber.e(exception, "Failed to check for update. Will retry later.")
                return Result.retry()
            }
            if (isStopped) return Result.retry()
            if (!hasUpdate) return Result.success()
            // A network check can span a settings change. Never start an obsolete download.
            if (automatic != PreferenceHelper.getAutomaticUpdateDaily(application) ||
                method != PreferenceHelper.getAdBlockMethod(application)
            ) return Result.success()
            return try {
                doUpdate(application, automatic, root)
            } catch (exception: HostErrorException) {
                Timber.e(exception, "Failed to apply hosts file during background update.")
                Result.failure()
            }
        }

        @Throws(HostErrorException::class)
        private fun doUpdate(application: AdAwayApplication, automatic: Boolean, root: Boolean): Result {
            if (!automatic) {
                NotificationHelper.showUpdateHostsNotification(application)
                return Result.success()
            }
            val checkpoint = application.getSharedPreferences(Constants.PREFS_PENDING_SOURCE_APPLY, Context.MODE_PRIVATE)
            // Journal before retrieval: a process death just after DB publication must retry.
            if (root && !checkpoint.edit().putString(PERIODIC_ROOT_RECEIPT, RETRIEVING).commit()) return Result.retry()
            val receipt = application.getSourceModel().retrieveHostsSourcesWithReceipt()
            if (root && !checkpoint.edit().putString(PERIODIC_ROOT_RECEIPT, receipt).commit()) return Result.retry()
            if (isStopped) return Result.retry()
            if (receipt == null) return Result.success()
            if (root) {
                if (receipt != currentSelection(application)) return Result.retry()
                return applyRootUpdate(application)
            }
            if (PreferenceHelper.getAdBlockMethod(application) != ROOT) {
                application.getAdBlockModel().applyAfterBackgroundRefresh()
            }
            return Result.success()
        }

        private fun currentSelection(app: AdAwayApplication) =
            SourceApplyState.fingerprint(AppDatabase.getInstance(app).hostsSourceDao().getAll())

        private fun applyRootUpdate(application: AdAwayApplication): Result {
            val model = application.getAdBlockModel()
            if (isStopped || model.getMethod() != ROOT || PreferenceHelper.getAdBlockMethod(application) != ROOT ||
                !PreferenceHelper.getAutomaticUpdateDaily(application)
            ) {
                return Result.retry()
            }
            return try {
                if (!model.applyAfterBackgroundRefresh()) return Result.retry()
                application.getSharedPreferences(Constants.PREFS_PENDING_SOURCE_APPLY, Context.MODE_PRIVATE)
                    .edit().remove(PERIODIC_ROOT_RECEIPT).apply()
                Result.success()
            } catch (exception: HostErrorException) {
                Timber.w(exception, "Failed to install the periodic hosts update. Will retry.")
                Result.retry()
            }
        }
    }

    /** One-time refresh. A download alone is not proof that protection uses the new rules. */
    open class HostsSourcesImmediateUpdateWorker(context: Context, workerParams: WorkerParameters) :
        Worker(context, workerParams) {

        override fun doWork(): Result {
            Timber.i("Starting immediate update-all worker")
            val application = applicationContext as AdAwayApplication
            return try {
                application.getSourceOperations().acquire().use {
                    if (isStopped) return Result.retry()
                    val sources = AppDatabase.getInstance(application).hostsSourceDao()
                    val configuration = application.getSourceModel().retrieveHostsSourcesWithReceipt()
                        ?: return Result.retry()
                    // WorkManager can replace this request while the importer is running.
                    if (isStopped) return Result.retry()
                    val applied = application.getAdBlockModel().applyAfterBackgroundRefresh()
                    if (isStopped) return Result.retry()
                    // Do not acknowledge edits made while this update was in flight.
                    if (configuration != SourceApplyState.fingerprint(sources.getAll())) return Result.success()
                    val key = if (applied) APPLIED_CONFIGURATION else DOWNLOADED_CONFIGURATION
                    Result.success(Data.Builder().putString(key, configuration).build())
                }
            } catch (exception: HostErrorException) {
                Timber.e(exception, "Failed to update/apply during immediate update-all.")
                Result.retry()
            }
        }
    }
}
