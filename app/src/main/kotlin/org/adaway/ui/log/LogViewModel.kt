package org.adaway.ui.log

import android.app.Application
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.adaway.AdAwayApplication
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.ui.lists.RuleInput
import org.adaway.util.AppExecutors
import timber.log.Timber
import java.util.concurrent.Callable
import java.util.stream.Collectors

/**
 * Maintains recording state and sorted DNS requests for [LogActivity].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class LogViewModel internal constructor(
    application: Application,
    private val database: AppDatabase,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, AppDatabase.getInstance(application))

    private val adBlockModel = (application as AdAwayApplication).getAdBlockModel()
    private val hostListItemDao = database.hostsListItemDao()
    private val hostEntryDao = database.hostEntryDao()
    private val logEntries = MutableLiveData<List<LogEntry>?>()
    private val recording = MutableLiveData(
        !isDnsRequestLoggingUnavailable() && adBlockModel.isRecordingLogs()
    )
    private val readFailed = MutableLiveData(false)
    private val ruleSaved = MutableLiveData<Boolean?>()
    // Unlike the last write result, this survives a failed refresh or a later failed write.
    internal val applyPending = MutableLiveData(false)
    private var sort = LogEntrySort.TOP_LEVEL_DOMAIN
    private var refreshRevision = 0L

    open fun isDnsRequestLoggingUnavailable(): Boolean {
        return adBlockModel.getMethod() == AdBlockMethod.ROOT
    }

    open fun getLogs(): LiveData<List<LogEntry>?> = logEntries

    fun getReadFailed(): LiveData<Boolean> = readFailed

    fun getRuleSaved(): LiveData<Boolean?> = ruleSaved

    fun consumeRuleResult() {
        ruleSaved.value = null
    }

    open fun clearLogs() {
        ++refreshRevision
        adBlockModel.clearLogs()
        readFailed.value = false
        logEntries.value = emptyList()
    }

    open fun updateLogs() {
        val revision = ++refreshRevision
        val requestedSort = sort
        val executors = AppExecutors.getInstance()
        try {
            executors.diskIO().execute {
                val entries = try {
                    readLogEntries(requestedSort)
                } catch (_: RuntimeException) {
                    Timber.w("Unable to refresh DNS requests.")
                    null
                }
                executors.mainThread().execute {
                    if (revision == refreshRevision) {
                        readFailed.value = entries == null
                        if (entries != null) {
                            logEntries.value = if (requestedSort == sort) entries else entries.sortedWith(sort.comparator())
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            Timber.w("Unable to schedule DNS request refresh.")
            readFailed.value = true
        }
    }

    open fun readLogEntries(order: LogEntrySort): List<LogEntry> =
        adBlockModel.getLogs().parallelStream()
            .map(::readEntry)
            .sorted(order.comparator())
            .collect(Collectors.toCollection { ArrayList<LogEntry>() })

    private fun readEntry(host: String): LogEntry {
        // Keep the recorded name for display. Fall back to the original key so a
        // legacy single-label rule can still be identified and removed.
        val key = RuleInput.hostname(host) ?: host
        val type = hostEntryDao.getTypeForHost(key)
        if (type == ListType.ALLOWED && !hostEntryDao.isAllowedByActiveRule(key)) {
            return LogEntry(host, null, false)
        }
        val removable = hostListItemDao.getExactEntriesForHost(key).any {
            it.getSourceId() == HostsSource.USER_SOURCE_ID && it.isEnabled() && it.getType() == type
        }
        return LogEntry(host, type, removable)
    }

    open fun toggleSort() {
        val next = if (sort == LogEntrySort.ALPHABETICAL) {
            LogEntrySort.TOP_LEVEL_DOMAIN
        } else {
            LogEntrySort.ALPHABETICAL
        }
        sortDnsRequests(next)
    }

    open fun isRecording(): LiveData<Boolean> = recording

    open fun toggleRecording() {
        if (isDnsRequestLoggingUnavailable()) {
            recording.postValue(false)
            return
        }
        adBlockModel.setRecordingLogs(!adBlockModel.isRecordingLogs())
        recording.postValue(adBlockModel.isRecordingLogs())
    }

    open fun addListItem(host: String, type: ListType, redirection: String?) {
        // A DNS question is always literal, even when creating an allow rule.
        val name = RuleInput.hostname(host)
        if (name == null || !RuleInput.validTarget(type, redirection)) {
            ruleSaved.postValue(false)
            return
        }
        val item = HostListItem().apply {
            setType(type)
            setHost(name)
            setRedirection(redirection)
            setEnabled(true)
            setSourceId(HostsSource.USER_SOURCE_ID)
        }
        writeRule {
            // Replace only active exact user rules, leaving disabled targets available for later.
            // An allow exception can coexist with the block it temporarily overrides.
            for (existing in hostListItemDao.getExactEntriesForHost(name)) {
                if (existing.sourceId != HostsSource.USER_SOURCE_ID || !existing.isEnabled) continue
                if (type == ListType.ALLOWED && existing.type == ListType.BLOCKED) continue
                hostListItemDao.delete(existing)
            }
            hostListItemDao.insert(item)
            true
        }
    }

    open fun removeListItem(host: String, type: ListType) {
        val key = RuleInput.hostname(host) ?: host
        writeRule {
            var removed = false
            for (rule in hostListItemDao.getExactEntriesForHost(key)) {
                if (rule.getSourceId() == HostsSource.USER_SOURCE_ID && rule.isEnabled() && rule.getType() == type) {
                    hostListItemDao.delete(rule)
                    removed = true
                }
            }
            removed
        }
    }

    private fun writeRule(change: () -> Boolean) {
        val executors = AppExecutors.getInstance()
        try {
            executors.diskIO().execute {
                val changed = try {
                    database.runInTransaction(Callable {
                        val updated = change()
                        if (updated) database.hostsSourceDao().updateActiveRuleStats(HostsSource.USER_SOURCE_ID)
                        updated
                    })
                } catch (_: RuntimeException) {
                    // An exception may contain the hostname. Never log the exception or the rule.
                    Timber.w("Unable to save DNS request rule.")
                    null
                }
                if (changed == true) getApplication<AdAwayApplication>().invalidateVpnRulesCache()
                executors.mainThread().execute {
                    if (changed == true) applyPending.value = true
                    ruleSaved.value = changed != null
                }
            }
        } catch (_: RuntimeException) {
            Timber.w("Unable to schedule DNS request rule change.")
            ruleSaved.value = false
            return
        }
        // The serial disk executor orders this snapshot after the transaction.
        updateLogs()
    }

    private fun sortDnsRequests(sort: LogEntrySort) {
        this.sort = sort
        val entries = logEntries.value
        if (entries != null) {
            val sortedEntries = ArrayList(entries)
            sortedEntries.sortWith(sort.comparator())
            logEntries.value = sortedEntries
        }
        Toast.makeText(getApplication<Application>(), sort.getName(), Toast.LENGTH_SHORT).show()
    }
}
