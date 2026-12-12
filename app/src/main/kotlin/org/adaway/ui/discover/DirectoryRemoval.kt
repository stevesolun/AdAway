package org.adaway.ui.discover

import android.content.Context
import androidx.annotation.WorkerThread
import org.adaway.AdAwayApplication
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.source.SourceApplyState
import org.adaway.model.source.SqlUpdateDeduper
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.ui.source.SourceScheduleStore
import org.adaway.util.Constants.PREFS_SOURCE_SCHEDULES
import timber.log.Timber
import java.util.concurrent.Callable

/** Identity captured from the subscriptions the person reviewed, not from a later directory refresh. */
internal data class RemovalTarget(
    val sourceId: Int,
    val url: String,
    val listId: Int?,
    val selectedUrl: String?
) {
    constructor(row: HostsSource) : this(row.id, row.url, row.filterListId, row.filterListSelectedUrl)

    // Older editors could carry the originally picked URL onto an unrelated, manually edited row.
    // ID-only imports predate selectedUrl; a URL alone is never evidence of ownership.
    val fromDirectory: Boolean
        get() = sourceId != HostsSource.USER_SOURCE_ID && (listId ?: 0) > 0 && url.isNotBlank() &&
            DirectoryRemoval.matchesSelectedUrl(url, selectedUrl)

    companion object {
        /** Within the insert transaction, project only identities for this batch (at most 200 pairs). */
        fun matching(database: AppDatabase, candidates: List<Pair<Int, String?>>): List<RemovalTarget> {
            val placeholders = candidates.joinToString(",") { "?" }
            val query = "SELECT id, url, filter_list_id, filter_list_selected_url FROM hosts_sources " +
                "WHERE filter_list_id IN ($placeholders) OR url IN ($placeholders)"
            val args = arrayOfNulls<Any>(2 * candidates.size)
            candidates.forEachIndexed { index, (id, url) ->
                args[index] = id
                args[index + candidates.size] = url
            }
            return database.openHelper.writableDatabase.query(query, args).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val listId = if (cursor.isNull(2)) null else cursor.getInt(2)
                        add(RemovalTarget(cursor.getInt(0), cursor.getString(1), listId, cursor.getString(3)))
                    }
                }
            }
        }
    }
}

/** Cache entries are download hints, never subscriptions. Keep every owned row for Remove All. */
internal class DirectorySubscriptions(rows: Collection<RemovalTarget> = emptyList()) {
    val byUrl = rows.filter { it.fromDirectory }.associateBy { it.url }
    private val byListId = byUrl.values.associateBy { it.listId }

    operator fun get(listId: Int): RemovalTarget? = byListId[listId]

    fun withAdded(row: RemovalTarget): DirectorySubscriptions {
        if (!row.fromDirectory || row.url in byUrl || row.listId in byListId) return this
        return DirectorySubscriptions(byUrl.values + row)
    }

    fun without(removed: Set<RemovalTarget>): DirectorySubscriptions {
        if (removed.none { byUrl[it.url] == it }) return this
        return DirectorySubscriptions(byUrl.values.filterNot { it in removed })
    }
}

internal object DirectoryRemoval {
    class StaleSelection : IllegalStateException()

    class VpnChange(val baseline: String, val after: String, val revision: Long)

    // Legacy rows can lack a selected URL. Consistency alone does not establish ownership.
    fun hasConsistentProvenance(source: HostsSource): Boolean =
        matchesSelectedUrl(source.url, source.filterListSelectedUrl)

    fun matchesSelectedUrl(url: String, selectedUrl: String?): Boolean =
        selectedUrl.isNullOrBlank() || selectedUrl == url

    /** Called under both the application operation lease and the source model's mutation guard. */
    @WorkerThread
    fun remove(app: AdAwayApplication, targets: Set<RemovalTarget>, onCommitted: (VpnChange?) -> Unit) {
        val model = app.getSourceModel()
        model.runSourceMutation {
            val method = PreferenceHelper.getAdBlockMethod(app)
            val revision = app.getPendingSourceApply().settledSelectionRevision()
            val before = delete(AppDatabase.getInstance(app), targets) {
                FilterListsSubscribeAllWorker.recordRemovals(app, targets)
            }
            app.invalidateVpnRulesCache()
            var local: VpnChange? = null
            try {
                val removedIds = targets.mapTo(hashSetOf()) { it.sourceId }
                val baseline = SourceApplyState.fingerprint(before)
                val after = SourceApplyState.fingerprint(before.filterNot { it.id in removedIds })
                if (method == AdBlockMethod.ROOT) {
                    app.getPendingSourceApply().recordRootRemoval(baseline, after)
                } else if (method == AdBlockMethod.VPN) {
                    local = VpnChange(baseline, after, revision)
                }
            } finally {
                onCommitted(local)
            }
            clearSchedules(app, targets)
            model.syncHostEntries()
        }
    }

    private fun clearSchedules(app: AdAwayApplication, targets: Set<RemovalTarget>) {
        val prefs = app.getSharedPreferences(PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE)
        var changed = false
        for (target in targets) {
            if (!prefs.contains(SourceScheduleStore.KEY_SCHEDULE_PREFIX + target.url)) continue
            changed = true
            try {
                SourceScheduleStore.clear(app, target.url)
            } catch (error: RuntimeException) {
                Timber.w(error, "Could not retire a removed source schedule.")
            }
        }
        if (changed) {
            try {
                FilterSetUpdateService.syncPreferences(app)
            } catch (error: RuntimeException) {
                // Scheduling must not prevent the local rule rebuild after a committed removal.
                Timber.w(error, "Could not reconcile schedules after directory removal.")
            }
        }
    }

    /** A failed delete must not leave half the user's selections (or any staged rules) removed. */
    @WorkerThread
    fun delete(
        database: AppDatabase,
        targets: Set<RemovalTarget>,
        beforeCommit: () -> Unit,
    ): List<HostsSource> {
        if (targets.isEmpty()) throw StaleSelection()
        return database.runInTransaction(Callable {
            val dao = database.hostsSourceDao()
            val before = dao.getAll()
            val current = before.associateBy { it.id }
            val sql = database.openHelper.writableDatabase
            for (target in targets) {
                val source = current[target.sourceId] ?: throw StaleSelection()
                if (!target.fromDirectory || target != RemovalTarget(source)) {
                    throw StaleSelection()
                }
                // Drain the child rows in batches before the parent triggers a single cascading delete.
                database.hostsListItemDao().clearSourceHosts(source.id)
                SqlUpdateDeduper.clearRootExportStage(sql, source.id)
                dao.delete(source)
            }
            database.hostEntryDao().invalidateMaterializedRuntimeCaches()
            // The marker must survive a restart before the deletion becomes visible.
            // Let a failed preference commit roll back this entire Room transaction.
            beforeCommit()
            before
        })
    }
}
