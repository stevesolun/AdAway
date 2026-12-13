package org.adaway.ui.home

import android.app.Application
import androidx.annotation.MainThread
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostEntryDao
import org.adaway.db.dao.HostListItemDao
import org.adaway.db.dao.HostsSourceDao
import org.adaway.db.entity.HostsSource
import org.adaway.helper.PreferenceHelper
import org.adaway.model.OperationStatus
import org.adaway.model.adblocking.AdBlockMethod.ROOT
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.adblocking.AdBlockModel
import org.adaway.model.error.HostError
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.FilterOperationState
import org.adaway.model.source.SourceModel
import org.adaway.model.source.SourceOperationCoordinator
import org.adaway.model.update.Manifest
import org.adaway.model.update.UpdateModel
import org.adaway.model.vpn.VpnModel
import org.adaway.util.AppExecutors
import org.adaway.vpn.VpnServiceControls
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [AndroidViewModel] for the [HomeActivity] cards.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val sourceModel: SourceModel
    private val adBlockModel: AdBlockModel
    private val updateModel: UpdateModel
    private val sourceOperations: SourceOperationCoordinator
    private val hostsSourceDao: HostsSourceDao
    private val hostListItemDao: HostListItemDao
    private val hostEntryDao: HostEntryDao

    private val pending = MutableLiveData(false)
    private val homeApplied = MediatorLiveData<Boolean?>()
    private val state = MediatorLiveData<OperationStatus?>()
    private val error = MutableLiveData<HostError?>()
    private val filterOperationState: LiveData<FilterOperationState>
    private val operationPending = AtomicBoolean()
    private val vpnConsentPending = MutableLiveData(false)
    // Retain through rotation only. A saved task can predate a later pause.
    private var authorizedVpnEnable = false
    private val protectionControlPending = MutableLiveData(false)
    private val operationObserver = Observer<Boolean?> { busy ->
        if (busy == true) retireMetadataCheck()
        resumeDeferredOperations()
    }
    private val progressObserver = Observer<FilterOperationState?> { resumeDeferredOperations() }
    private var initialSourcesPreparing = false
    private var initialUpdateRequested = false
    private var checkingSources = false
    private var cleared = false

    // Keep the initial count across view recreation during an import.
    private var cachedInitialBlockedCount = -1L

    init {
        val app = application as AdAwayApplication
        sourceModel = app.getSourceModel()
        adBlockModel = app.getAdBlockModel()
        updateModel = app.getUpdateModel()
        sourceOperations = app.getSourceOperations()

        val database = AppDatabase.getInstance(application)
        hostsSourceDao = database.hostsSourceDao()
        hostListItemDao = database.hostsListItemDao()
        hostEntryDao = database.hostEntryDao()

        homeApplied.addSource(adBlockModel.isApplied()) { homeApplied.value = it }
        state.addSource(sourceModel.getState(), ::showStatus)
        state.addSource(adBlockModel.getState(), ::showStatus)
        state.addSource(sourceModel.getMetadataCheckMessage()) { message ->
            if (checkingSources) {
                checkingSources = message == R.string.status_check
                state.value = message?.let { OperationStatus(it) }
            }
        }
        filterOperationState = sourceModel.getFilterOperationState()
        sourceOperations.getBusy().observeForever(operationObserver)
        filterOperationState.observeForever(progressObserver)
    }

    open fun isAdBlocked(): LiveData<Boolean?> = homeApplied

    // Reopening Home replays both models in observer order, not publication order.
    private fun showStatus(status: OperationStatus?) {
        val current = state.value
        if (status == null || current == null || status.sequence > current.sequence) state.value = status
    }

    @MainThread
    open fun reconcileVpnProtection() {
        if (adBlockModel !is VpnModel) return
        // Preparing a VPN can revoke someone else's VPN. Only the enable flow may do it.
        val enabled = VpnServiceControls.isEnabled(getApplication<Application>())
        if (homeApplied.value != enabled) homeApplied.value = enabled
    }

    open fun isUpdateAvailable(): LiveData<Boolean> = sourceModel.isUpdateAvailable()

    open fun getVersionName(): String = updateModel.getVersionName()

    open fun getAppManifest(): LiveData<Manifest?> = updateModel.getManifest()

    open fun getBlockedHostCount(): LiveData<Int> {
        // Use the active stats table; direct DISTINCT counts can stall on huge lists.
        return if (adBlockModel.getMethod() == ROOT) {
            hostEntryDao.getBlockedExactEntryCount()
        } else {
            hostEntryDao.getBlockedEntryCount()
        }
    }

    open fun getAllowedHostCount(): LiveData<Int> = hostListItemDao.getAllowedHostCount()

    open fun getRedirectHostCount(): LiveData<Int> = hostListItemDao.getRedirectHostCount()

    open fun getHosts(): LiveData<List<HostsSource>> = hostsSourceDao.loadAll()

    open fun getUpToDateSourceCount(): LiveData<Int> = hostsSourceDao.countUpToDate()

    open fun getOutdatedSourceCount(): LiveData<Int> = hostsSourceDao.countOutdated()

    open fun getPending(): LiveData<Boolean> = pending

    open fun getState(): LiveData<OperationStatus?> = state

    open fun getError(): LiveData<HostError?> = error

    @MainThread
    open fun acknowledgeError(displayed: HostError?) {
        if (error.value === displayed) error.value = null
    }

    open fun getFilterOperationState(): LiveData<FilterOperationState> = filterOperationState

    open fun getCachedInitialBlockedCount(): Long = cachedInitialBlockedCount

    open fun setCachedInitialBlockedCount(count: Long) {
        cachedInitialBlockedCount = count
    }

    open fun pauseUpdate() {
        sourceModel.requestPause()
    }

    open fun resumeUpdate() {
        sourceModel.requestResume()
    }

    open fun stopUpdate() {
        sourceModel.requestStop()
    }

    open fun checkForAppUpdate() {
        AppExecutors.getInstance().networkIO().execute(updateModel::checkForUpdate)
    }

    open fun getProtectionControlPending(): LiveData<Boolean> = protectionControlPending

    @MainThread
    open fun setVpnConsentPending(pending: Boolean) {
        vpnConsentPending.value = pending
        notifyProtectionControl()
    }

    @MainThread
    open fun onVpnConsentResult(authorized: Boolean) {
        vpnConsentPending.value = false
        authorizedVpnEnable =
            authorized && PreferenceHelper.getAdBlockMethod(getApplication<Application>()) == VPN
        resumeDeferredOperations()
    }

    open fun hasAuthorizedVpnEnableRequest(): Boolean = authorizedVpnEnable

    @MainThread
    open fun beginInitialSources() {
        initialSourcesPreparing = true
        notifyProtectionControl()
    }

    @MainThread
    open fun endInitialSources() {
        initialSourcesPreparing = false
        resumeDeferredOperations()
    }

    private fun isImporting(): Boolean {
        val progress = filterOperationState.value ?: return false
        return progress.kind == FilterOperationState.Kind.SOURCE_UPDATE &&
            progress.phase != FilterOperationState.Phase.IDLE &&
            progress.phase != FilterOperationState.Phase.COMPLETE &&
            progress.phase != FilterOperationState.Phase.STOPPED
    }

    open fun canChangeProtection(): Boolean =
        canStartOperation() && !initialUpdateRequested && !hasAuthorizedVpnEnableRequest()

    private fun canStartOperation(): Boolean =
        !operationPending.get() && !sourceOperations.isBusy() &&
            !isTrue(vpnConsentPending) && !initialSourcesPreparing && !isImporting()

    @MainThread
    open fun setProtectionEnabled(enabled: Boolean) {
        if (!canChangeProtection()) return
        startProtectionOperation(enabled)
    }

    private fun startProtectionOperation(enabled: Boolean) {
        val lease = beginOperation() ?: return
        // Consume authorization only after exclusive execution is accepted.
        authorizedVpnEnable = false
        try {
            AppExecutors.getInstance().diskIO().execute {
                try {
                    if (enabled) adBlockModel.apply() else adBlockModel.revert()
                } catch (exception: HostErrorException) {
                    Timber.w(exception, "Failed to toggle ad blocking.")
                    error.postValue(exception.getError())
                } finally {
                    finishOperation(lease)
                }
            }
        } catch (exception: RuntimeException) {
            finishOperation(lease)
            throw exception
        }
    }

    @MainThread
    fun checkForSourceUpdates() {
        // The shared checker coalesces taps. Do not adopt a superseded in-flight result.
        if (!canStartOperation() || sourceModel.getMetadataCheckMessage().value == R.string.status_check) return
        checkingSources = true
        sourceModel.checkForSourceUpdates()
    }

    private fun retireMetadataCheck() {
        if (!checkingSources) return
        checkingSources = false
        state.value = null
    }

    @MainThread
    open fun update() {
        if (initialSourcesPreparing) {
            initialUpdateRequested = true
            notifyProtectionControl()
            return
        }
        startUpdate(false)
    }

    private fun startUpdate(initialDownload: Boolean) {
        val lease = beginOperation() ?: return
        initialUpdateRequested = false
        try {
            AppExecutors.getInstance().networkIO().execute {
                try {
                    if (sourceModel.checkAndRetrieveHostsSources()) {
                        if (initialDownload) {
                            // Onboarding already enabled protection. A delayed download must not.
                            adBlockModel.applyAfterBackgroundRefresh()
                        } else {
                            adBlockModel.apply()
                        }
                    }
                } catch (exception: HostErrorException) {
                    Timber.w(exception, "Failed to update.")
                    error.postValue(exception.getError())
                } finally {
                    finishOperation(lease)
                }
            }
        } catch (exception: RuntimeException) {
            finishOperation(lease)
            throw exception
        }
    }

    @MainThread
    open fun sync() {
        update()
    }

    open fun enableAllSources() {
        AppExecutors.getInstance().diskIO().execute {
            if (sourceModel.enableAllSources()) {
                AppExecutors.getInstance().mainThread().execute(this::sync)
            }
        }
    }

    private fun beginOperation(): SourceOperationCoordinator.Lease? {
        // Claim before dispatch: LiveData.postValue does not exclude same-frame taps.
        if (!operationPending.compareAndSet(false, true)) return null
        val lease = sourceOperations.tryAcquire()
        if (lease == null) {
            operationPending.set(false)
            return null
        }
        // The shared busy notification is posted; retire Home's callback synchronously.
        retireMetadataCheck()
        pending.value = true
        error.value = null
        notifyProtectionControl()
        return lease
    }

    private fun finishOperation(lease: SourceOperationCoordinator.Lease) {
        lease.close()
        AppExecutors.getInstance().mainThread().execute {
            operationPending.set(false)
            pending.value = false
            resumeDeferredOperations()
        }
    }

    @MainThread
    open fun resumeDeferredOperations() {
        if (cleared) return
        if (PreferenceHelper.getAdBlockMethod(getApplication<Application>()) != VPN) {
            authorizedVpnEnable = false
        }
        if (canStartOperation()) {
            if (initialUpdateRequested) {
                startUpdate(true)
            } else if (hasAuthorizedVpnEnableRequest()) {
                val alreadyRunning = if (adBlockModel is VpnModel) {
                    VpnServiceControls.isRunning(getApplication<Application>())
                } else {
                    isTrue(adBlockModel.isApplied())
                }
                if (alreadyRunning) {
                    authorizedVpnEnable = false
                } else {
                    startProtectionOperation(true)
                }
            }
        }
        notifyProtectionControl()
    }

    private fun notifyProtectionControl() {
        protectionControlPending.value = !canChangeProtection()
    }

    override fun onCleared() {
        cleared = true
        sourceOperations.getBusy().removeObserver(operationObserver)
        filterOperationState.removeObserver(progressObserver)
        super.onCleared()
    }

    private companion object {
        @JvmStatic
        private fun isTrue(liveData: LiveData<Boolean>): Boolean = liveData.value == true
    }
}
