package org.adaway.ui.hosts

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import org.adaway.helper.PreferenceHelper
import org.adaway.util.Constants.PREFS_SOURCE_SCHEDULES
import java.util.concurrent.TimeUnit

/** Schedules background updates for filter sets. */
object FilterSetUpdateService {
    const val WORK_NAME = "FilterSetUpdateWork"

    @JvmStatic
    fun enable(context: Context) {
        val wifiOnly = PreferenceHelper.getUpdateOnlyOnWifi(context)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()

        // Run periodically (best effort). The worker checks which schedules are due.
        val request = PeriodicWorkRequest.Builder(FilterSetUpdateWorker::class.java, 1, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    @JvmStatic
    fun disable(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    @JvmStatic
    fun syncPreferences(context: Context) {
        FilterSetStore.ensureGlobalDefaults(context)
        if (hasEnabledSchedule(context)) {
            enable(context)
        } else {
            disable(context)
        }
    }

    private fun hasEnabledSchedule(context: Context): Boolean {
        if (FilterSetStore.isGlobalScheduleEnabled(context) &&
            FilterSetStore.getGlobalSchedule(context) != FilterSetStore.SCHEDULE_OFF
        ) {
            return true
        }
        for (name in FilterSetStore.getSetNames(context)) {
            if (FilterSetStore.getSchedule(context, name) != FilterSetStore.SCHEDULE_OFF) return true
        }
        // Reconciliation also runs in a receiver: do not query Room on the main thread.
        // Retain configured URL schedules even while their sources are disabled or absent.
        val prefs = context.getSharedPreferences(PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE)
        return prefs.all.any { (key, value) ->
            key.startsWith("schedule_url_") &&
                (value == FilterSetStore.SCHEDULE_DAILY || value == FilterSetStore.SCHEDULE_WEEKLY)
        }
    }
}
