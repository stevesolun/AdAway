package org.adaway.ui.domainchecker

import android.app.Application
import android.os.Looper
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.error.HostErrorException
import org.adaway.ui.domainchecker.DomainCheckResult.AllowSource
import org.adaway.ui.domainchecker.DomainCheckResult.BlockingSource
import org.adaway.ui.domainchecker.DomainCheckResult.Status
import org.adaway.util.AppExecutors
import org.adaway.util.RegexUtils
import timber.log.Timber
import java.util.concurrent.Callable

/** Owns checks, rule changes and undelivered completion feedback across view recreation. */
open class DomainCheckerViewModel(application: Application) : AndroidViewModel(application) {
    enum class Action { CHECK, ALLOW, BLOCK, DELETE, REMOVE_ALLOW }

    class OperationResult(
        @JvmField val action: Action,
        @JvmField val domain: String?,
        @JvmField @field:StringRes val error: Int,
    )

    @JvmField val loading = MutableLiveData<Boolean?>(false)
    @JvmField val checkResult = MutableLiveData<DomainCheckResult?>()
    private val operationResult = MutableLiveData<OperationResult?>()
    private val database = AppDatabase.getInstance(application)
    private val hostListItemDao = database.hostsListItemDao()
    private val mHostEntryDao = database.hostEntryDao()
    private val mHostsSourceDao = database.hostsSourceDao()

    // Main-thread owned. Pending reads may supersede each other, but cannot admit mutations.
    private var pendingOperations = 0
    private var checkGeneration = 0L
    private var latestDomain: String? = null

    open fun getOperationResult(): LiveData<OperationResult?> = operationResult

    open fun checkDomain(input: String?) = onMain {
        val domain = DomainNormalizer.normalize(input)
        val generation = ++checkGeneration
        latestDomain = domain
        if (domain == null) {
            checkResult.value = null
            operationResult.value = OperationResult(Action.CHECK, null, R.string.domain_checker_invalid_input)
            return@onMain
        }
        execute(Action.CHECK, domain, generation, domain, null)
    }

    open fun unblockDomain(domain: String?) = mutate(Action.ALLOW, domain)

    open fun blockDomain(domain: String?) = mutate(Action.BLOCK, domain)

    open fun deleteRule(itemId: Int, domain: String?) = mutate(Action.DELETE, domain, itemId)

    open fun removeUserAllowRule(domain: String?) = mutate(Action.REMOVE_ALLOW, domain)

    private fun mutate(action: Action, input: String?, itemId: Int = 0) = onMain {
        if (pendingOperations != 0) return@onMain
        val domain = DomainNormalizer.normalize(input)
        if (domain == null) {
            operationResult.value = OperationResult(action, null, R.string.domain_checker_invalid_input)
            return@onMain
        }
        execute(action, domain, checkGeneration, latestDomain ?: domain) {
            writeRule(action, domain, itemId)
        }
    }

    private fun execute(
        action: Action,
        domain: String,
        generation: Long,
        refreshDomain: String,
        mutation: Runnable?,
    ) {
        pendingOperations++
        operationResult.value = null
        loading.value = true
        val failure = if (action == Action.CHECK) R.string.domain_checker_check_failed
            else R.string.domain_checker_change_failed
        try {
            AppExecutors.getInstance().diskIO().execute {
                var error = 0
                val result = try {
                    if (mutation == null) {
                        readDomain(refreshDomain)
                    } else {
                        val application = getApplication<AdAwayApplication>()
                        application.getSourceOperations().acquire().use {
                            application.getSourceModel().runSourceMutation {
                                database.runInTransaction {
                                    mutation.run()
                                    mHostsSourceDao.updateActiveRuleStats(USER_SOURCE_ID)
                                }
                                application.getSourceModel().syncHostEntries()
                                readDomain(refreshDomain)
                            }
                        }
                    }
                } catch (_: HostErrorException) {
                    error = R.string.error_update_in_progress_message
                    null
                } catch (_: RuntimeException) {
                    // Database exceptions can contain the queried hostname.
                    Timber.w("Domain Checker operation failed.")
                    error = failure
                    null
                }
                onMain { complete(action, domain, generation, result, error) }
            }
        } catch (_: RuntimeException) {
            Timber.w("Could not schedule Domain Checker operation.")
            complete(action, domain, generation, null, failure)
        }
    }

    private fun complete(
        action: Action,
        domain: String,
        generation: Long,
        result: DomainCheckResult?,
        @StringRes error: Int,
    ) {
        val currentCheck = generation == checkGeneration
        // A failed refresh must hide stale protection status and mutation buttons.
        if (currentCheck) checkResult.value = result
        pendingOperations--
        loading.value = pendingOperations != 0
        if (action != Action.CHECK || (currentCheck && error != 0)) {
            operationResult.value = OperationResult(action, domain, error)
        }
    }

    private fun writeRule(action: Action, domain: String, itemId: Int) {
        when (action) {
            Action.ALLOW, Action.BLOCK -> {
                // Disabled rules are saved choices, not part of the decision being replaced.
                for (existing in hostListItemDao.getExactEntriesForHost(domain)) {
                    if (existing.sourceId != USER_SOURCE_ID || !existing.isEnabled) continue
                    if (action == Action.BLOCK) {
                        hostListItemDao.delete(existing)
                    } else if (existing.type == ListType.ALLOWED) {
                        // Retry reuses the active exception and leaves its underlying block intact.
                        return
                    }
                }
                val item = HostListItem().apply {
                    setHost(domain)
                    setType(if (action == Action.ALLOW) ListType.ALLOWED else ListType.BLOCKED)
                    setEnabled(true)
                    setSourceId(USER_SOURCE_ID)
                }
                hostListItemDao.insert(item)
            }
            Action.REMOVE_ALLOW -> hostListItemDao.removeExactUserAllow(domain)
            Action.DELETE -> {
                val item = hostListItemDao.getExactEntriesForHost(domain).firstOrNull {
                    it.getSourceId() == USER_SOURCE_ID && it.getId() == itemId &&
                        it.getType() != ListType.ALLOWED
                } ?: error("No matching exact user block or redirect to delete")
                hostListItemDao.deleteById(item.getId())
            }
            Action.CHECK -> error("A domain check cannot write rules")
        }
    }

    internal fun isRootMode(): Boolean =
        PreferenceHelper.getAdBlockMethod(getApplication<Application>()) == AdBlockMethod.ROOT

    private fun readDomain(domain: String): DomainCheckResult {
        val rootMode = isRootMode()
        return database.runInTransaction(Callable { readDomainSnapshot(domain, rootMode) })
    }

    private fun readDomainSnapshot(domain: String, rootMode: Boolean): DomainCheckResult {
        val entries = if (rootMode) hostListItemDao.getRootEntriesForHost(domain)
            else hostListItemDao.getEntriesForHost(domain)
        val sources = mHostsSourceDao.getAll()
        val winner = if (rootMode) mHostEntryDao.resolveRootEntry(domain) else mHostEntryDao.resolveEntry(domain)
        val runtimeType = winner.type
        val blocked = runtimeType == ListType.BLOCKED || runtimeType == ListType.REDIRECTED
        val blockingSources = entries.mapNotNull { item ->
            if (!blocked || !item.isEnabled() ||
                (item.getType() != ListType.BLOCKED && item.getType() != ListType.REDIRECTED)
            ) return@mapNotNull null
            BlockingSource(
                item.getId(), resolveSourceName(sources, item.getSourceId()),
                item.getSourceId() == USER_SOURCE_ID, item.getHost(), item.getKind(),
                item.type, item.redirection,
                item.type != runtimeType || (item.type == ListType.REDIRECTED && item.redirection != winner.redirection),
            )
        }
        val allows = hostListItemDao.getMatchingAllowRules(domain).map { match ->
            AllowSource(match.sourceId, resolveSourceName(sources, match.sourceId), match.host, match.kind)
        }
        val userAllowed = allows.any { it.sourceId == USER_SOURCE_ID }
        val status = when (runtimeType) {
            ListType.BLOCKED -> Status.BLOCKED
            ListType.REDIRECTED -> if (!rootMode && winner.redirection?.let(RegexUtils::isValidRedirectIp) != true) {
                Status.REJECTED_REDIRECT
            } else Status.REDIRECTED
            else -> if (allows.isNotEmpty()) Status.ALLOWED else Status.UNKNOWN
        }
        return DomainCheckResult(
            domain, status, userAllowed, blockingSources, allows, buildAdvice(blocked, userAllowed),
        )
    }

    private fun resolveSourceName(sources: List<HostsSource>, sourceId: Int): String {
        if (sourceId == USER_SOURCE_ID) return getApplication<Application>().getString(R.string.hosts_user_source)
        val source = sources.firstOrNull { it.getId() == sourceId } ?: return "Source $sourceId"
        val label: String? = source.getLabel()
        if (!label.isNullOrEmpty()) return label
        val url: String? = source.getUrl()
        return url ?: sourceId.toString()
    }

    companion object {
        private const val USER_SOURCE_ID = HostsSource.USER_SOURCE_ID

        @JvmStatic
        fun buildAdvice(blocked: Boolean, userAllowed: Boolean): String = when {
            !blocked -> "This domain is not blocked by any active filter list."
            userAllowed -> "You have already added an allow-list exception for this domain."
            else -> "Tap \"Add to Allow List\" to create a user exception for this domain."
        }

        private fun onMain(action: Runnable) {
            if (Looper.myLooper() == Looper.getMainLooper()) action.run()
            else AppExecutors.getInstance().mainThread().execute(action)
        }
    }
}
