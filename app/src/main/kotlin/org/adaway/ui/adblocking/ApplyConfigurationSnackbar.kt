package org.adaway.ui.adblocking

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import androidx.annotation.StringRes
import androidx.annotation.UiThread
import androidx.core.view.updatePadding
import androidx.lifecycle.Observer
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.snackbar.Snackbar.LENGTH_INDEFINITE
import com.google.android.material.snackbar.Snackbar.LENGTH_LONG
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.error.HostError.VPN_PERMISSION_REQUIRED
import org.adaway.model.error.HostErrorException
import org.adaway.ui.home.HomeActivity
import org.adaway.ui.hosts.HostsSourcesViewModel
import org.adaway.ui.hosts.HostsSourcesViewModel.ApplyStatus
import org.adaway.util.AppExecutors
import org.adaway.vpn.VpnServiceControls
import timber.log.Timber

/**
 * Presents pending configuration changes and apply results in a [Snackbar].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class ApplyConfigurationSnackbar private constructor(
    private val view: View,
    private val syncSources: Boolean,
    private val ignoreEventDuringInstall: Boolean,
    private val sourceViewModel: HostsSourcesViewModel?,
) {
    constructor(view: View, syncSources: Boolean, ignoreEventDuringInstall: Boolean) :
        this(view, syncSources, ignoreEventDuringInstall, null)

    constructor(view: View, sourceViewModel: HostsSourcesViewModel) :
        this(view, true, false, sourceViewModel)

    enum class ApplyOutcome { APPLIED, VPN_REQUESTED, APPROVAL_REQUIRED, NO_METHOD, BUSY, FAILED }

    private val content = view.findViewById<View>(R.id.hosts_sources_list)
        ?: view.findViewById<View>(R.id.lists_view_pager)
    private val basePadding = content?.paddingBottom ?: 0
    private var currentBar: Snackbar? = null
    private var notifySnackbar = createNotifySnackbar()
    private val waitSnackbar = createBar(R.string.notification_configuration_installing, LENGTH_INDEFINITE)
        .also { appendViewToSnackbar(it, ProgressBar(view.context)) }
    private var update = false
    private var skipUpdate = false
    private var applying = false
    private var lastSourceStatus: ApplyStatus? = null
    private var resultSnackbar: Snackbar? = null
    private var appliedSnackbar: Snackbar? = null

    @UiThread
    open fun refreshSourceState() {
        val model = sourceViewModel ?: return
        val status = model.getApplyStatus().value
        val changed = status != lastSourceStatus
        lastSourceStatus = status
        if (status == ApplyStatus.RUNNING) {
            if (changed) showLoading()
            return
        }
        waitSnackbar.dismiss()
        if (status == ApplyStatus.APPROVAL_REQUIRED) {
            if (changed || resultSnackbar?.isShownOrQueued != true) showApprovalRequired()
            return
        }
        if (status == ApplyStatus.BUSY || status == ApplyStatus.FAILED) {
            if (changed || resultSnackbar == null) {
                showUnapplied(status == ApplyStatus.BUSY, model::retry)
            }
            return
        }
        if (changed) dismissResult()
        if (model.getApplyState().isPending()) {
            notifyUpdateAvailable()
        } else {
            dismissNotifySnackbar()
            if (changed && status == ApplyStatus.SUCCEEDED) showApplied()
        }
    }

    private fun createBar(@StringRes message: Int, duration: Int): Snackbar {
        val bar = Snackbar.make(view, message, duration)
        val list = content ?: return bar
        // The Sources list and Rules pager each end at the bottom of their coordinator.
        // Measure the real bar: translations and larger fonts can add a second line.
        fun resize() {
            val margin = (bar.view.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
            list.updatePadding(bottom = basePadding + bar.view.height + margin)
        }
        bar.view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (currentBar === bar) resize()
        }
        return bar.addCallback(object : Snackbar.Callback() {
            override fun onShown(sb: Snackbar) {
                currentBar = sb
                resize()
            }
            override fun onDismissed(sb: Snackbar, event: Int) {
                if (currentBar === sb) {
                    currentBar = null
                    list.updatePadding(bottom = basePadding)
                }
            }
        })
    }

    private fun createNotifySnackbar(): Snackbar =
        createBar(R.string.notification_configuration_changed, LENGTH_INDEFINITE)
            .setAction(R.string.notification_configuration_changed_action) { apply() }

    private fun dismissNotifySnackbar() {
        if (notifySnackbar.isShownOrQueued) {
            // A dismissing snackbar still reports shown; a new request needs its own callback.
            val previous = notifySnackbar
            notifySnackbar = createNotifySnackbar()
            previous.dismiss()
        }
    }

    /** Ignore the first non-null event, which initializes the observer. */
    open fun <T> createObserver(): Observer<T> {
        var firstUpdate = true
        return Observer { value ->
            if (value == null) return@Observer
            if (firstUpdate) firstUpdate = false else notifyUpdateAvailable()
        }
    }

    open fun notifyUpdateAvailable(message: CharSequence) {
        notifySnackbar.setText(message)
        notifyUpdateAvailable()
    }

    open fun notifyUpdateAvailable() {
        // An edit arriving during an explicit Apply may need another Apply.
        if (applying) {
            update = true
            return
        }
        // The failure/busy banner already offers Apply; keep its explanation visible.
        if (sourceViewModel == null && resultSnackbar?.isShownOrQueued == true) return
        if (notifySnackbar.isShownOrQueued) return
        if (skipUpdate) {
            skipUpdate = false
            return
        }
        notifySnackbar.show()
        update = false
    }

    @UiThread
    open fun apply() {
        if (sourceViewModel != null) {
            sourceViewModel.updateSources(null)
            return
        }
        if (applying) return
        applying = true
        update = false
        showLoading()
        val application = view.context.applicationContext as AdAwayApplication
        val lease = application.getSourceOperations().tryAcquire()
        if (lease == null) {
            endLoading(ApplyOutcome.BUSY)
            return
        }
        try {
            val executors = AppExecutors.getInstance()
            executors.diskIO().execute {
                val outcome = try {
                    lease.use { applyConfiguration(application) }
                } catch (exception: HostErrorException) {
                    if (exception.getError() == VPN_PERMISSION_REQUIRED) {
                        ApplyOutcome.APPROVAL_REQUIRED
                    } else {
                        Timber.w("Failed to apply configuration (%s).", exception.getError())
                        ApplyOutcome.FAILED
                    }
                } catch (exception: RuntimeException) {
                    Timber.w("Failed to apply configuration (%s).", exception.javaClass.simpleName)
                    ApplyOutcome.FAILED
                }
                executors.mainThread().execute { endLoading(outcome) }
            }
        } catch (exception: RuntimeException) {
            lease.close()
            endLoading(ApplyOutcome.FAILED)
            Timber.w(exception, "Failed to schedule configuration apply.")
        }
    }

    @Throws(HostErrorException::class)
    private fun applyConfiguration(application: AdAwayApplication): ApplyOutcome {
        val source = application.getSourceModel()
        if (syncSources) {
            if (!source.checkAndRetrieveHostsSources()) return ApplyOutcome.FAILED
        } else {
            source.syncHostEntries()
        }
        val model = application.getAdBlockModel()
        val method = model.getMethod()
        if (method == AdBlockMethod.UNDEFINED) return ApplyOutcome.NO_METHOD
        model.apply()
        // VPN apply returns once Android accepts the request, before a tunnel necessarily exists.
        return if (method == AdBlockMethod.VPN && !isTunnelEstablished(application)) {
            ApplyOutcome.VPN_REQUESTED
        } else {
            ApplyOutcome.APPLIED
        }
    }

    protected open fun isTunnelEstablished(context: Context): Boolean = VpnServiceControls.isTunnelEstablished(context)

    private fun showLoading() {
        dismissResult()
        dismissNotifySnackbar()
        if (sourceViewModel != null) waitSnackbar.setText(R.string.sources_apply_installing)
        waitSnackbar.show()
    }

    @UiThread
    protected open fun endLoading(outcome: ApplyOutcome) {
        applying = false
        waitSnackbar.dismiss()
        if (!view.isAttachedToWindow) return
        if (update && outcome != ApplyOutcome.FAILED && outcome != ApplyOutcome.BUSY &&
            outcome != ApplyOutcome.APPROVAL_REQUIRED
        ) {
            if (!ignoreEventDuringInstall) {
                notifyUpdateAvailable()
                return
            }
            skipUpdate = true
        }
        when (outcome) {
            ApplyOutcome.APPLIED -> showApplied()
            ApplyOutcome.VPN_REQUESTED -> showCompletion(R.string.notification_configuration_vpn_requested)
            ApplyOutcome.APPROVAL_REQUIRED -> showApprovalRequired()
            ApplyOutcome.NO_METHOD -> showCompletion(R.string.leak_status_mode_unconfigured)
            ApplyOutcome.FAILED, ApplyOutcome.BUSY -> showUnapplied(outcome == ApplyOutcome.BUSY, ::apply)
        }
    }

    private fun showApplied() = showCompletion(R.string.notification_configuration_applied)

    private fun showCompletion(@StringRes message: Int) {
        // The queue holds callbacks weakly while the previous snackbar is dismissing.
        appliedSnackbar = createBar(message, LENGTH_LONG)
        appliedSnackbar?.show()
    }

    private fun showApprovalRequired() {
        dismissResult()
        dismissNotifySnackbar()
        resultSnackbar = createBar(R.string.notification_configuration_vpn_permission, LENGTH_INDEFINITE)
            .setAction(R.string.nav_home) {
                dismissResult()
                var owner = view.context
                while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
                if (owner is HomeActivity) {
                    owner.navigateTo(R.id.nav_home)
                } else {
                    val intent = Intent(view.context, HomeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(HomeActivity.EXTRA_NAV_HOME, true)
                    view.context.startActivity(intent)
                }
            }
        resultSnackbar?.show()
    }

    @UiThread
    private fun showUnapplied(busy: Boolean, retry: () -> Unit) {
        dismissResult()
        dismissNotifySnackbar()
        val message = if (busy) {
            R.string.error_update_in_progress_details
        } else {
            R.string.notification_configuration_failed
        }
        val result = createBar(message, LENGTH_INDEFINITE)
        resultSnackbar = result
        result.setAction(R.string.notification_configuration_changed_action) {
            dismissResult()
            retry()
        }
        if (!busy) {
            val icon = ImageView(view.context)
            icon.setImageResource(R.drawable.ic_error_outline_24dp)
            appendViewToSnackbar(result, icon)
        }
        result.show()
    }

    private fun dismissResult() {
        resultSnackbar?.dismiss()
        resultSnackbar = null
    }

    private fun appendViewToSnackbar(snackbar: Snackbar, child: View) {
        val text = snackbar.view.findViewById<View>(com.google.android.material.R.id.snackbar_text)
        (text.parent as ViewGroup).addView(child)
    }
}
