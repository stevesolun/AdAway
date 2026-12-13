package org.adaway.ui.hosts

import android.app.Application
import android.os.Bundle
import androidx.annotation.UiThread
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import org.adaway.AdAwayApplication
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.error.HostError.VPN_PERMISSION_REQUIRED
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.PendingSourceApply.FileChange
import org.adaway.model.source.SourceApplyState
import org.adaway.util.AppExecutors
import org.adaway.vpn.VpnServiceControls
import timber.log.Timber
import java.util.concurrent.RejectedExecutionException

/**
 * [AndroidViewModel] for [HostsSourcesFragment].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class HostsSourcesViewModel(application: Application, state: SavedStateHandle) :
    AndroidViewModel(application) {

    constructor(application: Application) : this(application, SavedStateHandle())

    enum class ApplyStatus { IDLE, BUSY, RUNNING, FAILED, APPROVAL_REQUIRED, SUCCEEDED }

    private val hostsSourceDao = AppDatabase.getInstance(application).hostsSourceDao()
    private val mPendingApply = (application as AdAwayApplication).getPendingSourceApply()
    private var mCheckpoint: String? = mPendingApply.read()
    private var mCleared = false
    private val mApplyState: SourceApplyState
    private val mApplyStatus = MutableLiveData(ApplyStatus.IDLE)
    private val failedSelections = MutableLiveData<Set<Int>>(emptySet())
    private var mUpdateSourceId: Int? = null
    private var mObservedConfiguration: String? = null
    private var mConfigurationRevision = 0L
    private var mAutomaticWork: String? = null
    private var mAutomaticSelectionRevision = -1L

    init {
        val baseline = state.get<Bundle>(APPLY_BASELINE)
        mApplyState = if (baseline != null && mCheckpoint == baseline.getString(CHECKPOINT)) {
            SourceApplyState(
                baseline.getString(FINGERPRINT), baseline.getBoolean(UNCERTAIN), baseline.getString(DOWNLOADED_WORK),
            )
        } else {
            SourceApplyState.fromPendingCheckpoint(mCheckpoint)
        }
        state.setSavedStateProvider(APPLY_BASELINE) {
            val running = mApplyStatus.value == ApplyStatus.RUNNING
            Bundle().apply {
                putString(CHECKPOINT, mCheckpoint)
                putString(FINGERPRINT, mApplyState.getAppliedConfiguration())
                putBoolean(UNCERTAIN, mApplyState.isUncertainOnRestore() || running)
                if (!running) putString(DOWNLOADED_WORK, mApplyState.getDownloadedWorkToRestore())
            }
        }
    }

    private fun checkpoint(status: ApplyStatus) {
        if (mCleared) return
        mCheckpoint = mPendingApply.save(mApplyState, mObservedConfiguration, status == ApplyStatus.RUNNING)
    }

    private fun publishStatus(status: ApplyStatus) {
        checkpoint(status)
        mApplyStatus.value = status
    }

    override fun onCleared() {
        mCleared = true // A late completion must not overwrite the next task's checkpoint.
        super.onCleared()
    }

    open fun getHostsSources(): LiveData<List<HostsSource>> = hostsSourceDao.loadAll()

    open fun getMetadataCheckMessage(): LiveData<Int?> =
        getApplication<AdAwayApplication>().getSourceModel().getMetadataCheckMessage()

    @UiThread
    open fun dismissMetadataCheck() {
        getApplication<AdAwayApplication>().getSourceModel().dismissMetadataCheck()
    }

    @UiThread
    open fun checkForSourceUpdates() {
        getApplication<AdAwayApplication>().getSourceModel().checkForSourceUpdates()
    }

    open fun getApplyState(): SourceApplyState = mApplyState

    open fun getApplyStatus(): LiveData<ApplyStatus> = mApplyStatus

    internal val vpnFileImport: LiveData<FileChange?> get() = mPendingApply.vpnFileImport

    @UiThread
    internal fun onVpnFileImported() {
        if (consumeFileImport()) publishStatus(currentStatus())
    }

    private fun consumeFileImport(): Boolean {
        val change = vpnFileImport.value ?: return false
        if (mObservedConfiguration != change.after) return false
        // Do not replay an old completion if the same rows are restored later.
        mPendingApply.vpnFileImport.value = null
        return acknowledgeVpnChange(change.before, change.after, change.revision)
    }

    @UiThread
    @JvmSuppressWildcards
    open fun onSourcesChanged(sources: List<HostsSource>?) {
        var status = currentStatus()
        if (sources != null) {
            val target = mUpdateSourceId
            if (target != null && sources.none { it.id == target && it.isEnabled }) {
                // A row retry must neither outlive its target nor turn into Update all.
                mUpdateSourceId = null
                if (status == ApplyStatus.BUSY || status == ApplyStatus.FAILED) status = ApplyStatus.IDLE
            }
            val failed = failedSelections.value
            if (!failed.isNullOrEmpty()) {
                val remaining = HashSet<Int>()
                for (source in sources) {
                    if (source.getId() in failed) remaining.add(source.getId())
                }
                if (remaining.size != failed.size) failedSelections.value = remaining
            }
            val configuration = SourceApplyState.fingerprint(sources)
            if (configuration != mObservedConfiguration) {
                if (mObservedConfiguration != null) mConfigurationRevision++
                mObservedConfiguration = configuration
            }
        }
        mApplyState.updateSources(sources)
        if (status == ApplyStatus.APPROVAL_REQUIRED && !mApplyState.hasMatchingDownload()) status = ApplyStatus.IDLE
        // Room may deliver the edited rows after the worker finishes or the tab reopens.
        consumeFileImport()
        publishStatus(if (acknowledgeEstablishedDownload()) ApplyStatus.SUCCEEDED else status)
    }

    private fun currentStatus(): ApplyStatus = checkNotNull(mApplyStatus.value)

    @UiThread
    internal fun onVpnRemovalRebuilt(baseline: String, after: String, revision: Long) {
        // Only Room can tell us what is currently selected, especially after a delayed retry.
        if (acknowledgeVpnChange(baseline, after, revision) && mObservedConfiguration == after) {
            publishStatus(currentStatus())
        }
    }

    /** Local VPN edits need no tunnel restart. Only advance their own clean baseline. */
    private fun acknowledgeVpnChange(baseline: String, after: String, revision: Long): Boolean {
        if (mCleared || currentStatus() == ApplyStatus.RUNNING || revision < 0 ||
            revision != mPendingApply.settledSelectionRevision() ||
            mApplyState.getAppliedConfiguration() != baseline || mApplyState.isUncertainOnRestore() ||
            mApplyState.getDownloadedWorkToRestore() != null ||
            PreferenceHelper.getAdBlockMethod(getApplication()) != AdBlockMethod.VPN
        ) return false
        if (mPendingApply.read()?.let { it != baseline } == true) return false
        mApplyState.applied(after)
        return true
    }

    @UiThread
    open fun observeAutomaticWork(workId: String?, successful: Boolean, configuration: String?) {
        observeAutomaticWork(workId, successful, configuration, null)
    }

    @UiThread
    open fun observeAutomaticWork(workId: String?, successful: Boolean, configuration: String?, downloaded: String?) {
        if (workId != null && workId != mAutomaticWork) {
            mAutomaticWork = workId
            mAutomaticSelectionRevision = mPendingApply.settledSelectionRevision()
        }
        val completed = mApplyState.observeAutomaticWork(workId, successful, configuration, downloaded)
        var status = currentStatus()
        if (completed && status != ApplyStatus.RUNNING) {
            if (configuration != null) reconcileAutomaticSelection(configuration)
            status = if (downloaded == null || acknowledgeEstablishedDownload()) {
                ApplyStatus.SUCCEEDED
            } else {
                ApplyStatus.IDLE
            }
        }
        publishStatus(status)
    }

    @UiThread
    open fun onVpnStateChanged() {
        if (acknowledgeEstablishedDownload()) publishStatus(ApplyStatus.SUCCEEDED)
    }

    private fun acknowledgeEstablishedDownload(): Boolean {
        if (mApplyStatus.value == ApplyStatus.RUNNING || !mApplyState.hasMatchingDownload()) return false
        val work = mApplyState.getDownloadedWorkToRestore()
        if (!mApplyState.acknowledgeDownload(isVpnTunnelEstablished())) return false
        if (work != null && work == mAutomaticWork) {
            mApplyState.getAppliedConfiguration()?.let { reconcileAutomaticSelection(it) }
        }
        return true
    }

    private fun reconcileAutomaticSelection(configuration: String) {
        if (mCleared) return
        val revision = mAutomaticSelectionRevision
        val retireGuard = mPendingApply.recordAutomaticBaseline(revision, configuration) ?: return
        val work = mAutomaticWork
        // A late WorkInfo and stale LiveData can agree despite a newer committed selection.
        val executors = AppExecutors.getInstance()
        val verify = Runnable {
            try {
                if (configuration != SourceApplyState.fingerprint(hostsSourceDao.getAll())) return@Runnable
            } catch (error: RuntimeException) {
                Timber.w(error, "Could not verify automatic source selection.")
                return@Runnable
            }
            retireGuard.run()
            executors.mainThread().execute {
                if (mCleared || work != mAutomaticWork || mApplyStatus.value == ApplyStatus.RUNNING ||
                    mApplyState.isUncertainOnRestore() || revision != mPendingApply.settledSelectionRevision() ||
                    configuration != mApplyState.getAppliedConfiguration()
                ) return@execute
                checkpoint(currentStatus())
            }
        }
        try {
            executors.diskIO().execute(verify)
        } catch (error: RejectedExecutionException) {
            Timber.w(error, "Could not schedule automatic source selection verification.")
        }
    }

    protected open fun isVpnTunnelEstablished(): Boolean =
        PreferenceHelper.getAdBlockMethod(getApplication()) == AdBlockMethod.VPN &&
            VpnServiceControls.isTunnelEstablished(getApplication())

    @UiThread
    open fun beginSavedSetSelection() {
        mConfigurationRevision++
        mPendingApply.beginSelection(mApplyState, mApplyStatus.value == ApplyStatus.RUNNING)
        checkpoint(currentStatus())
    }

    open fun finishSavedSetSelection(committed: Boolean) {
        if (!committed) {
            mPendingApply.cancelSelection()
            return
        }
        val configuration = try {
            SourceApplyState.fingerprint(hostsSourceDao.getAll())
        } catch (error: RuntimeException) {
            Timber.w(error, "Could not read committed saved-set selection.")
            null
        }
        mPendingApply.finishSelection(configuration)
    }

    @UiThread
    open fun savedSetSelectionFinished() {
        if (!mCleared) publishStatus(currentStatus())
    }

    @UiThread
    open fun retry() {
        if (currentStatus() != ApplyStatus.BUSY && currentStatus() != ApplyStatus.FAILED) return
        updateSources(mUpdateSourceId)
    }

    @UiThread
    open fun updateSources(sourceId: Int?) {
        if (mApplyStatus.value == ApplyStatus.RUNNING) return
        mUpdateSourceId = sourceId
        val revision = mConfigurationRevision
        val application = getApplication<AdAwayApplication>()
        val lease = application.getSourceOperations().tryAcquire()
        if (lease == null) {
            mApplyStatus.value = ApplyStatus.BUSY
            return
        }
        publishStatus(ApplyStatus.RUNNING)
        try {
            AppExecutors.getInstance().networkIO().execute {
                val selectionRevision = mPendingApply.settledSelectionRevision()
                var imported = false
                var successful = false
                var requiresTunnel = false
                var needsApproval = false
                var targetUnavailable = false
                var appliedSources: List<HostsSource>? = null
                try {
                    lease.use {
                        val snapshot = hostsSourceDao.getAll()
                        val configuration = SourceApplyState.fingerprint(snapshot)
                        val sourceModel = application.getSourceModel()
                        val adBlockModel = application.getAdBlockModel()
                        var expectedConfiguration: String? = configuration
                        val importedConfiguration: String?
                        if (sourceId == null) {
                            importedConfiguration = sourceModel.retrieveHostsSourcesWithReceipt()
                        } else {
                            // The adapter or a queued retry can predate a disable/delete. The
                            // importer's disabled-row path intentionally clears downloaded rules.
                            val target = snapshot.firstOrNull { it.id == sourceId && it.isEnabled }
                            if (target == null) {
                                targetUnavailable = true
                                return@use
                            }
                            expectedConfiguration = SourceApplyState.fingerprint(listOf(target))
                            importedConfiguration = sourceModel.retrieveHostsSourceWithReceipt(sourceId)
                        }
                        imported = importedConfiguration != null
                        val method = adBlockModel.getMethod()
                        val shouldApply = imported && method != AdBlockMethod.UNDEFINED
                        if (shouldApply) {
                            requiresTunnel = method == AdBlockMethod.VPN
                            try {
                                adBlockModel.apply()
                            } catch (error: HostErrorException) {
                                if (!requiresTunnel || error.getError() != VPN_PERMISSION_REQUIRED) throw error
                                // The download is valid; Home must obtain consent before activation.
                                needsApproval = true
                            }
                            if (importedConfiguration == expectedConfiguration &&
                                configuration == SourceApplyState.fingerprint(hostsSourceDao.getAll())
                            ) {
                                appliedSources = snapshot
                            }
                        }
                        successful = shouldApply
                    }
                } catch (exception: HostErrorException) {
                    Timber.w(exception, "Failed to update and apply sources.")
                } catch (exception: RuntimeException) {
                    Timber.w(exception, "Failed to update and apply sources.")
                }
                val snapshot = appliedSources
                AppExecutors.getInstance().mainThread().execute {
                    if (snapshot != null && revision == mConfigurationRevision) {
                        if (!mCleared && sourceId == null) {
                            mPendingApply.confirmSelection(selectionRevision, SourceApplyState.fingerprint(snapshot))
                        }
                        if (requiresTunnel) {
                            mApplyState.downloadedSources(snapshot, sourceId)
                        } else {
                            mApplyState.appliedSources(snapshot, sourceId)
                        }
                    } else if (imported) {
                        // The import may already have replaced rules even if protection failed.
                        mApplyState.invalidate()
                    }
                    if (targetUnavailable) mUpdateSourceId = null
                    val status = when {
                        !successful && sourceId != null && mUpdateSourceId == null -> ApplyStatus.IDLE
                        !successful -> ApplyStatus.FAILED
                        needsApproval && mApplyState.hasMatchingDownload() -> ApplyStatus.APPROVAL_REQUIRED
                        requiresTunnel -> ApplyStatus.IDLE
                        else -> ApplyStatus.SUCCEEDED
                    }
                    publishStatus(status)
                    if (successful && requiresTunnel) onVpnStateChanged()
                }
            }
        } catch (exception: RuntimeException) {
            lease.close()
            publishStatus(ApplyStatus.FAILED)
            Timber.w(exception, "Failed to schedule source update.")
        }
    }

    open fun setSourceEnabled(source: HostsSource, enabled: Boolean) {
        setGroupEnabled(listOf(source.getId()), enabled)
    }

    open fun getFailedSelections(): LiveData<Set<Int>> = failedSelections

    @UiThread
    private fun selectionFinished(ids: List<Int>, succeeded: Boolean) {
        val next = HashSet(checkNotNull(failedSelections.value))
        val changed = if (succeeded) next.removeAll(ids) else next.addAll(ids)
        if (changed || !succeeded) failedSelections.value = next
        publishStatus(currentStatus())
    }

    @UiThread
    open fun setGroupEnabled(sourceIds: List<Int>, enabled: Boolean) {
        if (sourceIds.isEmpty()) return
        val ids = ArrayList(sourceIds)
        mConfigurationRevision++
        mPendingApply.beginSelection(mApplyState, mApplyStatus.value == ApplyStatus.RUNNING)
        checkpoint(currentStatus())
        try {
            AppExecutors.getInstance().diskIO().execute {
                var succeeded = false
                try {
                    hostsSourceDao.applyGroupSelection(ids, enabled)
                    succeeded = true
                    getApplication<AdAwayApplication>().invalidateVpnRulesCache()
                    FilterSetStore.markCustomProfile(getApplication())
                } catch (error: RuntimeException) {
                    Timber.w(error, "Could not save source selection.")
                } finally {
                    val configuration = try {
                        SourceApplyState.fingerprint(hostsSourceDao.getAll())
                    } catch (error: RuntimeException) {
                        Timber.w(error, "Could not read settled source selection.")
                        null
                    }
                    mPendingApply.finishSelection(configuration)
                }
                AppExecutors.getInstance().mainThread().execute { selectionFinished(ids, succeeded) }
            }
        } catch (error: RejectedExecutionException) {
            mPendingApply.cancelSelection()
            Timber.w(error, "Could not schedule source selection.")
            selectionFinished(ids, false)
        }
    }

    private companion object {
        private const val APPLY_BASELINE = "sources_apply_baseline"
        private const val FINGERPRINT = "fingerprint"
        private const val UNCERTAIN = "uncertain"
        private const val DOWNLOADED_WORK = "downloaded_work"
        private const val CHECKPOINT = "checkpoint"
    }
}
