package org.adaway.ui.discover

import android.app.Application
import android.view.View
import androidx.fragment.app.Fragment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.snackbar.Snackbar
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.SourceApplyState
import org.adaway.ui.adblocking.ApplyConfigurationSnackbar
import org.adaway.ui.hosts.HostsSourcesViewModel
import org.adaway.util.AppExecutors
import timber.log.Timber

/** A confirmed mutation belongs to the activity, not to the view that showed the dialog. */
internal class DirectoryRemovalViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AdAwayApplication
    private val running = MutableLiveData(false)
    private var committed = emptySet<RemovalTarget>()
    private var error = 0
    private var installingRemoval = false
    private var sources: HostsSourcesViewModel? = null
    private var localChange: DirectoryRemoval.VpnChange? = null

    fun remove(targets: Set<RemovalTarget>) {
        perform(targets, null)
    }

    private fun perform(targets: Set<RemovalTarget>, retry: DirectoryRemoval.VpnChange?) {
        if (running.value == true) return
        localChange = retry
        committed = if (retry == null) emptySet() else targets
        val lease = app.getSourceOperations().tryAcquire()
        if (lease == null) {
            finish(R.string.error_update_in_progress_message)
            return
        }
        try {
            running.value = true
            val executors = AppExecutors.getInstance()
            executors.diskIO().execute {
                val failure = try {
                    lease.use {
                        if (retry != null) {
                            // Do not repeat a committed delete or start a stopped VPN on Retry.
                            val model = app.getSourceModel()
                            model.runSourceMutation { model.syncHostEntries() }
                        } else {
                            DirectoryRemoval.remove(app, targets) { change ->
                                // Room's projection may be queued behind the rebuild on this executor.
                                executors.mainThread().execute {
                                    committed = targets
                                    localChange = change
                                    running.value = true
                                }
                            }
                        }
                    }
                    0
                } catch (_: HostErrorException) {
                    R.string.error_update_in_progress_message
                } catch (_: DirectoryRemoval.StaleSelection) {
                    R.string.filterlists_selection_changed
                } catch (failure: RuntimeException) {
                    Timber.w(failure, "Directory removal or rule rebuild failed.")
                    R.string.filterlists_update_subscription_failed
                }
                executors.mainThread().execute { finish(failure) }
            }
        } catch (failure: RuntimeException) {
            lease.close()
            finish(R.string.filterlists_update_subscription_failed)
            Timber.w(failure, "Could not schedule directory removal.")
        }
    }

    private fun finish(failure: Int) {
        if (failure == 0) localChange?.let {
            sources?.onVpnRemovalRebuilt(it.baseline, it.after, it.revision)
        }
        error = failure
        running.value = false
    }

    fun bind(fragment: Fragment, anchor: View, update: (Boolean, Set<RemovalTarget>) -> Unit) {
        val owner = fragment.viewLifecycleOwner
        val models = ViewModelProvider(fragment.requireActivity())
        sources = models[HostsSourcesViewModel::class.java]
        var banner: Snackbar? = null
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                banner?.dismiss()
            }
        })
        running.observe(owner) { busy ->
            update(busy, committed)
            banner?.dismiss()
            if (busy || installingRemoval) return@observe
            // Consume transient outcomes only with a live view. Root guidance also survives a new task.
            val removed = committed
            val count = removed.size
            val failure = error
            val local = localChange
            // Keep an unsuccessful local rebuild actionable across view replacement.
            if (local == null || failure == 0) {
                committed = emptySet()
                localChange = null
                error = 0
            }
            val pending = app.getPendingSourceApply().pendingRootRemoval()
                ?.takeIf { PreferenceHelper.getAdBlockMethod(app) == AdBlockMethod.ROOT }
            val message = when {
                count > 0 && failure != 0 -> app.getString(R.string.filterlists_rebuild_failed)
                count > 0 -> app.getString(R.string.filterlists_unsubscribe_all_done, count)
                failure != 0 -> app.getString(failure)
                pending != null -> app.getString(R.string.notification_configuration_changed)
                else -> return@observe
            }
            val actionable = pending != null || (count > 0 && (local == null || failure != 0))
            val duration = if (actionable) Snackbar.LENGTH_INDEFINITE else Snackbar.LENGTH_LONG
            banner = Snackbar.make(anchor, message, duration).apply {
                if (actionable) {
                    setAction(R.string.notification_configuration_changed_action) {
                        if (!anchor.isAttachedToWindow || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            return@setAction
                        }
                        if (local != null) {
                            perform(removed, local)
                        } else {
                            applyRemoval(anchor, pending, sources?.getApplyState())
                        }
                    }
                }
                show()
            }
        }
    }

    private fun applyRemoval(anchor: View, pending: String?, state: SourceApplyState?) {
        val checkpoint = app.getPendingSourceApply()
        object : ApplyConfigurationSnackbar(anchor, false, false) {
            private var revision = -1L

            override fun apply() {
                if (running.value == true || !anchor.isAttachedToWindow) return
                installingRemoval = true
                running.value = true
                revision = if (PreferenceHelper.getAdBlockMethod(app) == AdBlockMethod.ROOT) {
                    checkpoint.settledSelectionRevision()
                } else {
                    -1L
                }
                super.apply()
            }

            override fun endLoading(outcome: ApplyOutcome) {
                if (pending != null && outcome == ApplyOutcome.APPLIED &&
                    PreferenceHelper.getAdBlockMethod(app) == AdBlockMethod.ROOT
                ) {
                    val baseline = checkpoint.confirmRootRemoval(pending, revision)
                    // Sources may still retain the pre-removal baseline when its tab is off screen.
                    if (baseline != null && state != null && state.getAppliedConfiguration() == baseline &&
                        !state.isUncertainOnRestore()
                    ) {
                        state.applied(pending)
                    }
                }
                // Only the original attached view gets the base class's result or Retry banner.
                // A replacement view must re-read the durable checkpoint instead.
                if (!anchor.isAttachedToWindow) installingRemoval = false
                running.value = false
                installingRemoval = false
                super.endLoading(outcome)
            }
        }.apply()
    }
}
