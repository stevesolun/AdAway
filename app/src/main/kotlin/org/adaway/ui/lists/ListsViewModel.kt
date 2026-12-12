package org.adaway.ui.lists

import android.app.Application
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.distinctUntilChanged
import androidx.lifecycle.map
import androidx.lifecycle.switchMap
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.liveData
import org.adaway.AdAwayApplication
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.db.entity.RuleKind
import org.adaway.util.AppExecutors
import timber.log.Timber
import java.util.concurrent.Callable

/**
 * Activity-scoped lists and search filter for [org.adaway.ui.lists.type.AbstractListFragment].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class ListsViewModel internal constructor(
    application: Application,
    private val database: AppDatabase,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, AppDatabase.getInstance(application))

    private val hostListItemDao = database.hostsListItemDao()
    private val hostsSourceDao = database.hostsSourceDao()
    private val filter = MutableLiveData(ListsFilter.ALL)
    private val searchQuery = filter.map { it.query }.distinctUntilChanged()
    private val pagingConfig = PagingConfig(pageSize = 50, prefetchDistance = 150, enablePlaceholders = true)
    private val blockedListItems = listItems(BLOCKED)
    private val allowedListItems = listItems(ALLOWED)
    private val redirectedListItems = listItems(REDIRECTED)
    private val modelChanged = MutableLiveData(false)
    private val failedWrite = MutableLiveData<WriteFailure?>()

    // Retain only the model operation and its inputs, never a dialog or its views.
    internal class WriteFailure(val change: () -> Boolean)
    internal val writeFailure: LiveData<WriteFailure?> = failedWrite

    private fun listItems(type: ListType): LiveData<PagingData<HostListItem>> =
        filter.switchMap { current ->
            Pager(pagingConfig) {
                hostListItemDao.loadList(type.getValue(), current.sourcesIncluded, current.sqlQuery)
            }.liveData
        }.cachedIn(this)

    open fun getBlockedListItems(): LiveData<PagingData<HostListItem>> = blockedListItems

    open fun getAllowedListItems(): LiveData<PagingData<HostListItem>> = allowedListItems

    open fun getRedirectedListItems(): LiveData<PagingData<HostListItem>> = redirectedListItems

    open fun getModelChanged(): LiveData<Boolean> = modelChanged

    internal fun beginApply() {
        // A write arriving after this handoff must still offer another Apply.
        modelChanged.value = false
    }

    internal fun applyFailed() {
        modelChanged.value = true
    }

    internal fun resolveFailure(failure: WriteFailure, retry: Boolean) {
        if (failedWrite.value !== failure) return
        failedWrite.value = null
        if (retry) writeTransaction(failure.change)
    }

    open fun setItemEnabled(item: HostListItem, enabled: Boolean) {
        updateCurrentItem(item) { current ->
            if (current.isEnabled == enabled) return@updateCurrentItem false
            current.setEnabled(enabled)
            true
        }
    }

    open fun addListItem(type: ListType, host: String, redirection: String?): Boolean =
        addListItems(type, listOf(host), redirection)

    internal fun addListItems(type: ListType, hosts: List<String>, redirection: String? = null): Boolean {
        if (hosts.isEmpty()) return false
        val names = linkedSetOf<String>()
        for (host in hosts) {
            names.add(RuleInput.validatedHost(type, RuleKind.EXACT, host, redirection) ?: return false)
        }
        writeTransaction {
            var changed = false
            for (name in names) {
                if (upsertUserRule(name, RuleKind.EXACT, type, redirection)) changed = true
            }
            if (changed) hostsSourceDao.updateActiveRuleStats(HostsSource.USER_SOURCE_ID)
            changed
        }
        return true
    }

    // An exception, its block and a personal redirect can coexist. Never repurpose
    // an opposite-type row just because it has the lowest ID for this host.
    private fun userRules(host: String, kind: RuleKind, type: ListType): List<HostListItem> {
        val entries = when (kind) {
            RuleKind.EXACT -> hostListItemDao.getExactEntriesForHost(host)
            RuleKind.SUFFIX -> hostListItemDao.getSuffixEntriesForHost(host)
        }
        return entries.filter { it.sourceId == HostsSource.USER_SOURCE_ID && it.type == type }
    }

    private fun upsertUserRule(host: String, kind: RuleKind, type: ListType, redirect: String?): Boolean {
        val matching = userRules(host, kind, type)
        if (matching.any { it.isEnabled && it.redirection == redirect }) return false
        val existing = matching.firstOrNull { it.redirection == redirect } ?: matching.firstOrNull()
        if (existing != null) {
            existing.isEnabled = true
            existing.redirection = redirect
            hostListItemDao.update(existing)
        } else {
            hostListItemDao.insert(HostListItem().also {
                it.host = host
                it.kind = kind
                it.type = type
                it.redirection = redirect
                it.isEnabled = true
                it.sourceId = HostsSource.USER_SOURCE_ID
            })
        }
        return true
    }

    open fun updateListItem(item: HostListItem, host: String, redirection: String?): Boolean {
        if (item.sourceId != HostsSource.USER_SOURCE_ID) return false
        val name = RuleInput.validatedHost(item.type, item.kind, host, redirection) ?: return false
        updateCurrentItem(item) { current ->
            if (current.type != item.type || current.kind != item.kind) return@updateCurrentItem false
            if (current.host == name && current.redirection == redirection) return@updateCurrentItem false
            current.host = name
            current.redirection = redirection
            true
        }
        return true
    }

    open fun removeListItem(list: HostListItem) {
        if (list.sourceId != HostsSource.USER_SOURCE_ID) return
        writeTransaction {
            val current = hostListItemDao.getById(list.id) ?: return@writeTransaction false
            if (current.sourceId != list.sourceId || current.host != list.host ||
                current.kind != list.kind || current.type != list.type
            ) return@writeTransaction false
            hostListItemDao.delete(current)
            hostsSourceDao.updateActiveRuleStats(current.sourceId)
            true
        }
    }

    open fun moveListItem(item: HostListItem) {
        if (!canMoveListItem(item)) return
        val newType = if (item.getType() == ALLOWED) BLOCKED else ALLOWED
        writeCurrentItem(item) { current ->
            if (current.type != item.type || !canMoveListItem(current)) return@writeCurrentItem false
            if (current.getSourceId() == HostsSource.USER_SOURCE_ID) {
                val targets = userRules(current.host, current.kind, newType)
                if (targets.isNotEmpty()) {
                    // Keep the destination ID and never turn off an already active rule.
                    if (current.isEnabled && targets.none { it.isEnabled }) {
                        val target = targets.first()
                        target.isEnabled = true
                        hostListItemDao.update(target)
                    }
                    hostListItemDao.delete(current)
                    return@writeCurrentItem true
                }
                current.setType(newType)
                current.setRedirection(null)
            } else {
                // Redirects outrank allows: disable just this row with the exact exception.
                val kind = if (current.type == REDIRECTED) RuleKind.EXACT else current.kind
                val host = RuleInput.hostname(current.host) ?: return@writeCurrentItem false
                val changed = upsertUserRule(host, kind, newType, null)
                if (changed) hostsSourceDao.updateActiveRuleStats(HostsSource.USER_SOURCE_ID)
                if (!changed && !current.isEnabled) return@writeCurrentItem false
                current.setEnabled(false)
            }
            hostListItemDao.update(current)
            true
        }
    }

    private fun updateCurrentItem(item: HostListItem, change: (HostListItem) -> Boolean) {
        writeCurrentItem(item) { current ->
            if (!change(current)) return@writeCurrentItem false
            hostListItemDao.update(current)
            true
        }
    }

    // A Paging snapshot may predate a completed edit, move or toggle. Only apply the
    // requested fields to the current Room entity, never mutate the displayed object.
    private fun writeCurrentItem(item: HostListItem, change: (HostListItem) -> Boolean) {
        val id = item.getId()
        val sourceId = item.getSourceId()
        writeTransaction {
            val current = hostListItemDao.getById(id) ?: return@writeTransaction false
            if (current.getSourceId() != sourceId || !change(current)) return@writeTransaction false
            hostsSourceDao.updateActiveRuleStats(current.getSourceId())
            true
        }
    }

    private fun writeTransaction(change: () -> Boolean) {
        val executors = AppExecutors.getInstance()
        fun reportFailure() {
            // Storage exceptions can contain the user's hostnames.
            Timber.w("Unable to save custom rules.")
            executors.mainThread().execute { failedWrite.value = WriteFailure(change) }
        }
        try {
            executors.diskIO().execute {
                val changed = try {
                    database.runInTransaction(Callable { change() })
                } catch (_: RuntimeException) {
                    reportFailure()
                    return@execute
                }
                if (changed) {
                    // Retire warm lookups after commit, even if the activity has closed.
                    getApplication<AdAwayApplication>().invalidateVpnRulesCache()
                    executors.mainThread().execute { modelChanged.value = true }
                }
            }
        } catch (_: RuntimeException) {
            reportFailure()
        }
    }

    open fun search(query: String) {
        val current = getFilter()
        if (current.query != query) setFilter(ListsFilter(current.sourcesIncluded, query))
    }

    open fun isSearching(): Boolean = !getFilter().isEmpty()

    open fun clearSearch() {
        setFilter(ListsFilter(getFilter().sourcesIncluded, ""))
    }

    open fun toggleSources() {
        val current = getFilter()
        setFilter(ListsFilter(!current.sourcesIncluded, current.query))
    }

    open fun getSearchQuery(): String = getFilter().query

    open fun getSearchQueryData(): LiveData<String> = searchQuery

    private fun getFilter(): ListsFilter = filter.value ?: ListsFilter.ALL

    private fun setFilter(value: ListsFilter) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            filter.value = value
        } else {
            filter.postValue(value)
        }
    }

    companion object {
        @JvmStatic
        fun canMoveListItem(item: HostListItem): Boolean {
            val name = RuleInput.hostname(item.host) ?: return false
            // Correct legacy Unicode rows only when the user explicitly saves an edit.
            return item.sourceId != HostsSource.USER_SOURCE_ID || (item.type != REDIRECTED && name == item.host)
        }
    }
}
