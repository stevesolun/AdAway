package org.adaway.ui.hosts

import android.content.Context
import androidx.work.Data
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.adaway.AdAwayApplication
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.SourceType
import org.adaway.model.error.HostErrorException
import org.adaway.ui.source.SourceScheduleStore
import timber.log.Timber

/** Periodic worker that updates sources for scheduled filter sets. */
open class FilterSetUpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val context = applicationContext
        val now = System.currentTimeMillis()
        val app = context as AdAwayApplication
        val sourceModel = app.getSourceModel()
        val adBlockModel = app.getAdBlockModel()
        val dao = AppDatabase.getInstance(context).hostsSourceDao()

        // Only the global schedule updates all enabled sources. Keep individual schedules
        // separate from the union of URLs so a set cannot advance an unrelated URL's clock.
        val dueSets = FilterSetStore.dueSets(context, now)
        val dueSetNames = ArrayList<String>(dueSets.size)
        val dueSourceUrls = LinkedHashSet<String>()
        for (set in dueSets) {
            dueSetNames.add(set.name)
            dueSourceUrls.addAll(set.urls)
        }

        val dueIndividualSchedules = ArrayList<SourceScheduleStore.DueSchedule>()
        val enabledSourcesByUrl = LinkedHashMap<String, HostsSource>()
        for (source in dao.getAll()) {
            if (source.getId() == HostsSource.USER_SOURCE_ID || !source.isEnabled() ||
                source.type == SourceType.UNSUPPORTED
            ) continue
            val url = source.getUrl()
            enabledSourcesByUrl[url] = source
            val schedule = SourceScheduleStore.due(context, url, now)
            if (schedule != null) {
                dueIndividualSchedules.add(schedule)
                dueSourceUrls.add(url)
            }
        }

        val global = FilterSetStore.dueGlobal(context, now)
        val dueSources = dueSourceUrls.mapNotNull { enabledSourcesByUrl[it] }
        if (global == null && dueSources.isEmpty()) return Result.success()
        // Worker-level progress; per-source percent is handled by SourceModel.getProgress().
        val status = if (global != null) "Updating all enabled sources" else "Updating scheduled sources"
        setProgressAsync(progressData(0, status))
        Timber.i(
            "Scheduled update due (global=%b, sets=%d, sources=%d)",
            global != null, dueSetNames.size, dueSources.size,
        )
        try {
            app.getSourceOperations().acquire().use {
                val taskName = if (dueSetNames.isEmpty()) "Scheduled Update" else dueSetNames.joinToString(", ")
                sourceModel.setSchedulerTaskName(taskName)

                // Edits keep the row ID. A global run can also satisfy individual schedules,
                // but only for the same enabled rows on both sides of retrieval.
                val selections = app.getPendingSourceApply()
                val revision = selections.settledSelectionRevision()
                fun currentTargets(): List<HostsSource> {
                    if (dueSources.isEmpty()) return emptyList()
                    return dao.getEnabled().filter { row ->
                        val expected = enabledSourcesByUrl[row.url]
                        row.url in dueSourceUrls && expected != null && row.id == expected.id &&
                            row.isAllowEnabled == expected.isAllowEnabled &&
                            row.isRedirectEnabled == expected.isRedirectEnabled
                    }
                }
                val before = currentTargets().mapTo(HashSet()) { it.url }
                if (global != null) {
                    if (!sourceModel.checkAndRetrieveHostsSources()) return Result.failure()
                } else {
                    if (revision < 0 || before.size != dueSources.size) return Result.retry()
                    val dueSourceIds = ArrayList<Int>(dueSources.size)
                    for (source in dueSources) {
                        if (isStopped) return Result.failure()
                        setProgressAsync(progressData(0, source.getLabel()))
                        dueSourceIds.add(source.getId())
                    }
                    sourceModel.retrieveHostsSources(dueSourceIds)
                }
                // The importer silently skips missing or disabled IDs. Switches do not take
                // the lease, so a disable/re-enable can even restore the same ID and URL.
                val after = currentTargets()
                val completedUrls = HashSet<String>()
                if (revision >= 0 && revision == selections.settledSelectionRevision()) {
                    for (source in after) {
                        // A successful global update can carry forward a failed source's old rules.
                        if (source.url in before && source.lastDownloadError == null) {
                            completedUrls.add(source.url)
                        }
                    }
                }
                // Constraints can be lost during retrieval. Leave schedules due for the next run.
                if (isStopped || (global == null && completedUrls.isEmpty())) return Result.retry()
                adBlockModel.applyAfterBackgroundRefresh()

                // A set needs at least one target and every target selected for this run.
                for (set in dueSets) {
                    val targets = set.urls.filter { it in enabledSourcesByUrl }
                    if (targets.isNotEmpty() && completedUrls.containsAll(targets)) {
                        FilterSetStore.completeDueSet(context, set, now)
                    }
                }
                for (schedule in dueIndividualSchedules) {
                    if (schedule.url in completedUrls) SourceScheduleStore.complete(context, schedule, now)
                }
                if (global != null) {
                    FilterSetStore.completeGlobal(context, global, now)
                }
            }
        } catch (e: HostErrorException) {
            Timber.w(e, "Failed scheduled source update")
            return Result.retry()
        }

        setProgressAsync(progressData(1, "Done"))
        return Result.success()
    }

    companion object {
        const val PROGRESS_DONE = "done"
        const val PROGRESS_TOTAL = "total"
        const val PROGRESS_CURRENT = "current"

        @JvmStatic
        @JvmName("progressData")
        internal fun progressData(done: Int, current: String): Data =
            Data.Builder()
                .putInt(PROGRESS_DONE, done)
                .putInt(PROGRESS_TOTAL, 1)
                .putString(PROGRESS_CURRENT, current)
                .build()
    }
}
