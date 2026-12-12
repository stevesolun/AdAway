package org.adaway.ui.home

import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.adaway.R
import org.adaway.databinding.FragmentHomeBinding
import org.adaway.db.AppDatabase
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.ROOT
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.error.HostError
import org.adaway.model.source.FilterOperationState
import org.adaway.ui.Animations.removeView
import org.adaway.ui.Animations.showView
import org.adaway.ui.domainchecker.DomainCheckerFragment
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.ui.hosts.FilterSetUpdateWorker
import org.adaway.ui.lists.ListsActivity
import org.adaway.ui.prefs.PrefsActivity
import org.adaway.ui.update.UpdateActivity
import org.adaway.util.AppExecutors
import org.adaway.vpn.VpnStatus
import timber.log.Timber
import java.util.Locale
import kotlin.math.pow

/** Protection, runtime rule counts and progress for the current Home view. */
class HomeFragment : Fragment() {
    private var binding: FragmentHomeBinding? = null
    private val ui get() = checkNotNull(binding).content
    private lateinit var homeViewModel: HomeViewModel
    private var downloadErrorDialog: AlertDialog? = null
    private var sessionSummary: VpnSessionSummary? = null
    private var filterListsProgress: WorkInfo? = null
    private var scheduledProgress: WorkInfo? = null
    private var lastTerminalProgressAnnouncement: String? = null
    private var vpnTunnelEstablished = false
    private var renderingSwitch = false

    private lateinit var blocked: LiveData<Int>
    private lateinit var allowed: LiveData<Int>
    private lateinit var redirected: LiveData<Int>
    private var hostCountersAttached = false
    private var hostCountersPrimedDuringImport = false
    private var counterRevision = 0L

    private val displayBlocked = Observer<Int?> { count ->
        if (count != null) ui.blockedHostCounterTextView.text = formatCount(count.toLong())
    }
    private val displayAllowed = Observer<Int?> { count ->
        if (count != null) ui.allowedHostCounterTextView.text = formatCount(count.toLong())
    }
    private val displayRedirected = Observer<Int?> { count ->
        if (count != null) ui.redirectHostCounterTextView.text = formatCount(count.toLong())
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val view = FragmentHomeBinding.inflate(inflater, container, false)
        binding = view
        return view.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        homeViewModel = ViewModelProvider(requireActivity())[HomeViewModel::class.java]
        sessionSummary = VpnSessionSummary(ui.sessionBlocks).also { viewLifecycleOwner.lifecycle.addObserver(it) }
        bindCounters()
        bindVersion()
        bindActions()
        bindProtection()
        bindFilterOperationState()
        val work = WorkManager.getInstance(requireContext())
        work.getWorkInfosForUniqueWorkLiveData(FilterListsSubscribeAllWorker.UNIQUE_WORK_NAME)
            .observe(viewLifecycleOwner, ::updateFilterListsSubscribeAllProgress)
        work.getWorkInfosForUniqueWorkLiveData(FilterSetUpdateService.WORK_NAME)
            .observe(viewLifecycleOwner, ::updateScheduledUpdateProgress)
        homeViewModel.getError().observe(viewLifecycleOwner, ::notifyError)
    }

    override fun onDestroyView() {
        dismissDownloadErrorDialog()
        detachHostCounterObservers()
        counterRevision++
        hostCountersPrimedDuringImport = false
        vpnTunnelEstablished = false
        filterListsProgress = null
        scheduledProgress = null
        lastTerminalProgressAnnouncement = null
        sessionSummary = null
        super.onDestroyView()
        binding = null
    }

    override fun onResume() {
        super.onResume()
        renderLeakStatus()
    }

    fun updateFilterListsSubscribeAllProgress(infos: List<WorkInfo>?) {
        if (binding == null) return
        filterListsProgress = keepMonotonicProgress(
            filterListsProgress, findActiveWork(infos, true),
            FilterListsSubscribeAllWorker.PROGRESS_DONE, FilterListsSubscribeAllWorker.PROGRESS_TOTAL,
        )
        renderWorkProgress()
    }

    fun updateScheduledUpdateProgress(infos: List<WorkInfo>?) {
        if (binding == null) return
        scheduledProgress = keepMonotonicProgress(
            scheduledProgress, findActiveWork(infos, false),
            FilterSetUpdateWorker.PROGRESS_DONE, FilterSetUpdateWorker.PROGRESS_TOTAL,
        )
        renderWorkProgress()
    }

    private fun findActiveWork(infos: List<WorkInfo>?, includeQueued: Boolean): WorkInfo? =
        infos?.firstOrNull { it.state == WorkInfo.State.RUNNING }
            ?: infos?.firstOrNull { includeQueued && it.state == WorkInfo.State.ENQUEUED }

    private fun keepMonotonicProgress(
        previous: WorkInfo?, current: WorkInfo?, doneKey: String, totalKey: String,
    ): WorkInfo? {
        if (previous != null && current != null && previous.id == current.id &&
            previous.runAttemptCount == current.runAttemptCount && previous.generation == current.generation &&
            previous.progress.getInt(totalKey, 0) == current.progress.getInt(totalKey, 0) &&
            previous.progress.getInt(doneKey, 0) > current.progress.getInt(doneKey, 0)
        ) return previous
        return current
    }

    // Only this renderer owns the single progress surface shared by both jobs.
    private fun renderWorkProgress() {
        val subscribing = filterListsProgress != null
        val info = filterListsProgress ?: scheduledProgress
        val text = ui.filterListsSubscribeProgressTextView
        val bar = ui.filterListsSubscribeProgressBar
        val context = text.context
        if (info == null) {
            text.text = ""
            text.setOnClickListener(null)
            text.isClickable = false
            text.visibility = View.GONE
            bar.visibility = View.GONE
            return
        }

        val done = info.progress.getInt(
            if (subscribing) FilterListsSubscribeAllWorker.PROGRESS_DONE else FilterSetUpdateWorker.PROGRESS_DONE, 0,
        )
        val total = info.progress.getInt(
            if (subscribing) FilterListsSubscribeAllWorker.PROGRESS_TOTAL else FilterSetUpdateWorker.PROGRESS_TOTAL, 0,
        )
        val current = info.progress.getString(
            if (subscribing) FilterListsSubscribeAllWorker.PROGRESS_CURRENT_NAME else FilterSetUpdateWorker.PROGRESS_CURRENT,
        )
        val percent = if (total > 0) (done * 100L / total).toInt() else 0
        val message = if (subscribing && total <= 0) {
            context.getString(R.string.home_subscriptions_preparing)
        } else {
            val format = if (subscribing) R.string.home_subscription_progress else R.string.home_schedule_progress
            context.getString(format, done, total, percent)
        }
        text.text = if (current.isNullOrEmpty()) message else "$message \u2022 $current"
        text.setOnClickListener(if (subscribing) View.OnClickListener { navigateTo(R.id.nav_discover) } else null)
        text.isClickable = subscribing
        text.visibility = View.VISIBLE
        bar.isIndeterminate = total <= 0
        if (total > 0) {
            bar.max = 100
            bar.setProgressCompat(percent, true)
        }
        bar.visibility = View.VISIBLE
    }

    private fun bindFilterOperationState() {
        ui.pauseResumeButton.setOnClickListener {
            val progress = homeViewModel.getFilterOperationState().value ?: return@setOnClickListener
            if (progress.kind != FilterOperationState.Kind.SOURCE_UPDATE) return@setOnClickListener
            if (progress.paused) homeViewModel.resumeUpdate() else homeViewModel.pauseUpdate()
            renderPause(!progress.paused)
        }
        ui.stopButton.setOnClickListener { homeViewModel.stopUpdate() }
        homeViewModel.getFilterOperationState().observe(viewLifecycleOwner, ::renderOperation)
    }

    private fun renderOperation(progress: FilterOperationState?) {
        renderProtectionControl()
        if (progress == null || progress.kind == FilterOperationState.Kind.IDLE ||
            progress.phase == FilterOperationState.Phase.IDLE
        ) {
            removeView(ui.multiPhaseProgressContainer)
            resetImportCounterGuards()
            lastTerminalProgressAnnouncement = null
            attachHostCounterObservers()
            return
        }

        val isStopped = progress.phase == FilterOperationState.Phase.STOPPED || progress.stopped
        val isFinalizing = progress.phase == FilterOperationState.Phase.FINALIZE
        val isComplete = progress.phase == FilterOperationState.Phase.COMPLETE
        showView(ui.multiPhaseProgressContainer)
        if (isStopped || isComplete) {
            resetImportCounterGuards()
            attachHostCounterObservers()
            refreshHostCountersOnce()
        } else {
            detachHostCounterObservers()
            primeCountersOnceDuringImport()
        }

        val percent = progress.overallPercent.coerceIn(0, 100)
        val parsed = progress.parsedHostCount
        val progressText = when {
            isStopped -> getString(R.string.update_progress_stopped)
            isFinalizing && parsed > 0 -> getString(R.string.update_progress_finalizing_with_rules, parsed)
            isFinalizing -> getString(R.string.update_progress_finalizing)
            isComplete -> getString(R.string.update_progress_complete)
            parsed > 0 -> getString(R.string.update_progress_with_rules, percent.toDouble(), parsed)
            else -> getString(R.string.update_progress_percent, percent.toDouble())
        }
        ui.overallProgressText.text = progressText
        if (isComplete || isStopped) {
            if (progressText != lastTerminalProgressAnnouncement) {
                @Suppress("DEPRECATION")
                ui.overallProgressText.announceForAccessibility(progressText)
                lastTerminalProgressAnnouncement = progressText
            }
        } else {
            lastTerminalProgressAnnouncement = null
        }

        val bar = ui.overallProgressBar
        val icon = ui.birdProgressIcon
        bar.max = 100
        bar.progress = percent
        ui.overallProgressFrame.post {
            val position = bar.width * percent / 100f
            val end = if (bar.layoutDirection == View.LAYOUT_DIRECTION_RTL) bar.right - position else bar.left + position
            icon.x = end - icon.width / 2f
        }
        ui.checkProgressBar.visibility = View.GONE
        ui.checkPhasePercent.visibility = View.GONE
        ui.checkPhaseLabel.visibility = View.GONE
        ui.downloadProgressBar.visibility = View.GONE
        ui.downloadPhasePercent.visibility = View.GONE
        ui.downloadPhaseLabel.visibility = View.GONE
        ui.parseProgressBar.visibility = View.GONE
        ui.parsePhasePercent.visibility = View.GONE
        ui.parsePhaseLabel.visibility = View.GONE

        val task = progress.schedulerTaskName
        ui.schedulerTaskContainer.visibility = View.VISIBLE
        ui.schedulerTaskName.visibility = if (task.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
        ui.schedulerTaskName.text = if (task.isNullOrEmpty()) "" else getString(R.string.scheduled_update_task_label, task)
        renderPause(progress.paused)
        val controlsEnabled = !isFinalizing && !isStopped && !isComplete
        ui.pauseResumeButton.isEnabled = controlsEnabled
        ui.stopButton.isEnabled = controlsEnabled
        val visibility = if (isStopped || isComplete) View.GONE else View.VISIBLE
        ui.pauseResumeButton.visibility = visibility
        ui.stopButton.visibility = visibility
    }

    private fun renderPause(paused: Boolean) {
        ui.pauseResumeButton.setImageResource(if (paused) R.drawable.ic_play_24dp else R.drawable.ic_pause_24dp)
        ui.pauseResumeButton.contentDescription = getString(if (paused) R.string.resume_update else R.string.pause_update)
    }

    private fun bindVersion() {
        val version = ui.versionTextView
        val typeface = version.typeface
        version.text = homeViewModel.getVersionName()
        version.setOnClickListener { startActivity(Intent(requireContext(), UpdateActivity::class.java)) }
        homeViewModel.getAppManifest().observe(viewLifecycleOwner) { manifest ->
            if (manifest?.updateAvailable == true) {
                version.setTypeface(typeface, Typeface.BOLD)
                version.setText(R.string.update_available)
            } else {
                version.setTypeface(typeface, Typeface.NORMAL)
                version.text = homeViewModel.getVersionName()
            }
        }
    }

    private fun bindCounters() {
        blocked = homeViewModel.getBlockedHostCount()
        allowed = homeViewModel.getAllowedHostCount()
        redirected = homeViewModel.getRedirectHostCount()
        // Status always follows the active table, even when the labels are frozen during import.
        blocked.observe(viewLifecycleOwner) { renderProtectionStatus() }
        attachHostCounterObservers()
        homeViewModel.getUpToDateSourceCount().observe(viewLifecycleOwner) { count ->
            ui.upToDateSourcesTextView.text = resources.getQuantityString(R.plurals.up_to_date_source_label, count, count)
        }
        homeViewModel.getOutdatedSourceCount().observe(viewLifecycleOwner) { count ->
            ui.outdatedSourcesTextView.text = resources.getQuantityString(R.plurals.outdated_source_label, count, count)
        }
        homeViewModel.getPending().observe(viewLifecycleOwner) { pending ->
            renderProtectionControl()
            if (pending) {
                showView(ui.sourcesProgressBar)
                removeView(ui.stateTextView)
            } else {
                removeView(ui.sourcesProgressBar)
            }
        }
        homeViewModel.getState().observe(viewLifecycleOwner) { status ->
            ui.stateTextView.text = status?.resolve(requireContext())
            if (status == null) removeView(ui.stateTextView) else showView(ui.stateTextView)
        }
    }

    private fun resetImportCounterGuards() {
        counterRevision++
        homeViewModel.setCachedInitialBlockedCount(-1)
        hostCountersPrimedDuringImport = false
    }

    private fun attachHostCounterObservers() {
        if (hostCountersAttached) return
        blocked.observe(viewLifecycleOwner, displayBlocked)
        allowed.observe(viewLifecycleOwner, displayAllowed)
        redirected.observe(viewLifecycleOwner, displayRedirected)
        hostCountersAttached = true
    }

    private fun detachHostCounterObservers() {
        if (!hostCountersAttached) return
        blocked.removeObserver(displayBlocked)
        allowed.removeObserver(displayAllowed)
        redirected.removeObserver(displayRedirected)
        hostCountersAttached = false
    }

    private fun primeCountersOnceDuringImport() {
        if (hostCountersPrimedDuringImport) return
        hostCountersPrimedDuringImport = true
        val initial = homeViewModel.getCachedInitialBlockedCount().takeIf { it >= 0 }
            ?: blocked.value?.toLong()
        if (initial != null) {
            homeViewModel.setCachedInitialBlockedCount(initial)
            ui.blockedHostCounterTextView.text = formatCount(initial)
        }
        displayAllowed.onChanged(allowed.value)
        displayRedirected.onChanged(redirected.value)
        if (initial == null || allowed.value == null || redirected.value == null) {
            refreshHostCountersOnce()
        } else {
            counterRevision++
        }
    }

    private fun refreshHostCountersOnce() {
        val context = requireContext().applicationContext
        val revision = ++counterRevision
        val oldBlocked = blocked.value
        val oldAllowed = allowed.value
        val oldRedirected = redirected.value
        val executors = AppExecutors.getInstance()
        executors.diskIO().execute {
            try {
                val db = AppDatabase.getInstance(context)
                val entries = db.hostEntryDao()
                val blockedNow = if (PreferenceHelper.getAdBlockMethod(context) == ROOT) {
                    entries.getBlockedExactEntryCountNow()
                } else {
                    entries.getBlockedEntryCountNow()
                }
                val allowedNow = db.hostsListItemDao().getAllowedHostCountNow()
                val redirectedNow = db.hostsListItemDao().getRedirectHostCountNow()
                executors.mainThread().execute render@{
                    // Room, the next import or a new view may already have superseded this snapshot.
                    if (revision != counterRevision || binding == null) return@render
                    if (!hostCountersAttached && homeViewModel.getCachedInitialBlockedCount() < 0) {
                        homeViewModel.setCachedInitialBlockedCount(blockedNow.toLong())
                        displayBlocked.onChanged(blockedNow)
                    } else if (hostCountersAttached && blocked.value == oldBlocked) {
                        displayBlocked.onChanged(blockedNow)
                    }
                    if (allowed.value == oldAllowed) displayAllowed.onChanged(allowedNow)
                    if (redirected.value == oldRedirected) displayRedirected.onChanged(redirectedNow)
                }
            } catch (error: RuntimeException) {
                Timber.w(error, "Unable to refresh rule counts")
            }
        }
    }

    private fun bindActions() {
        val discover = checkNotNull(binding).discoverCta
        discover.setOnClickListener { navigateTo(R.id.nav_discover) }
        homeViewModel.getHosts().observe(viewLifecycleOwner) { sources ->
            discover.visibility = if (sources.isNullOrEmpty()) View.VISIBLE else View.GONE
        }
        ui.checkDomainButton.setOnClickListener {
            if (!parentFragmentManager.isStateSaved) {
                parentFragmentManager.beginTransaction()
                    .replace(R.id.nav_fragment_container, DomainCheckerFragment())
                    .addToBackStack(null)
                    .commit()
            }
        }
        ui.blockedHostCardView.setOnClickListener { openRules(ListsActivity.BLOCKED_HOSTS_TAB) }
        ui.allowedHostCardView.setOnClickListener { openRules(ListsActivity.ALLOWED_HOSTS_TAB) }
        ui.redirectHostCardView.setOnClickListener { openRules(ListsActivity.REDIRECTED_HOSTS_TAB) }
        ui.sourcesCardView.setOnClickListener { navigateTo(R.id.nav_sources) }
        ui.checkForUpdateImageView.setOnClickListener { homeViewModel.checkForSourceUpdates() }
        ui.updateImageView.setOnClickListener { homeViewModel.sync() }
        ui.leakStatusCardView.setOnClickListener { startActivity(Intent(requireContext(), PrefsActivity::class.java)) }
        ui.leakPrivateDnsButton.setOnClickListener { openNetworkSettings("android.settings.PRIVATE_DNS_SETTINGS") }
        ui.leakVpnSettingsButton.setOnClickListener { openNetworkSettings(Settings.ACTION_VPN_SETTINGS) }
    }

    private fun navigateTo(destination: Int) {
        (activity as? HomeActivity)?.navigateTo(destination)
    }

    private fun openRules(tab: Int) {
        startActivity(Intent(requireContext(), ListsActivity::class.java).putExtra(ListsActivity.TAB, tab))
    }

    private fun openNetworkSettings(action: String) {
        if (!launchExternal(Intent(action)) && !launchExternal(Intent(Settings.ACTION_WIRELESS_SETTINGS))) {
            showUnavailable()
        }
    }

    private fun launchExternal(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun showUnavailable() {
        val root = binding?.root ?: return
        Snackbar.make(root, R.string.home_external_unavailable, Snackbar.LENGTH_LONG).show()
    }

    private fun bindProtection() {
        ui.protectionSwitch.setOnCheckedChangeListener { _, enabled ->
            if (renderingSwitch) return@setOnCheckedChangeListener
            renderProtectionControl()
            (activity as? HomeActivity)?.setProtectionEnabled(enabled)
        }
        homeViewModel.isAdBlocked().observe(viewLifecycleOwner) {
            renderProtectionControl()
            renderLeakStatus()
        }
        homeViewModel.getProtectionControlPending().observe(viewLifecycleOwner) { renderProtectionControl() }
        if (PreferenceHelper.getAdBlockMethod(requireContext()) == VPN) {
            viewLifecycleOwner.lifecycle.addObserver(VpnLeakStatusObserver(requireContext(), ::onVpnStateChanged))
        }
        renderProtectionControl()
        renderLeakStatus()
    }

    private fun renderProtectionControl() {
        val applied = homeViewModel.isAdBlocked().value
        renderingSwitch = true
        try {
            ui.protectionSwitch.isChecked = applied == true
        } finally {
            renderingSwitch = false
        }
        ui.protectionSwitch.isEnabled = applied != null && homeViewModel.canChangeProtection()
    }

    private fun renderProtectionStatus() {
        if (binding == null) return
        val applied = homeViewModel.isAdBlocked().value == true
        val vpn = PreferenceHelper.getAdBlockMethod(requireContext()) == VPN
        val vpnStatus = if (vpn) PreferenceHelper.getVpnServiceStatus(requireContext()) else null
        sessionSummary?.setConnected(vpn && applied && vpnTunnelEstablished)
        val status = if (!applied && vpnStatus == VpnStatus.PAUSED_AFTER_UPGRADE) {
            R.string.home_protection_status_after_upgrade
        } else {
            protectionStatus(applied, vpn, vpnTunnelEstablished, vpnStatus == VpnStatus.WAITING_FOR_NETWORK, blocked.value)
        }
        val color = when {
            !applied -> R.color.home_protection_off_text
            status == R.string.home_protection_status_active -> R.color.home_protection_on_text
            else -> R.color.ui_text_primary
        }
        if (ui.protectionStatusTextView.text != getString(status)) ui.protectionStatusTextView.setText(status)
        ui.protectionStatusTextView.setTextColor(requireContext().getColor(color))
    }

    private fun notifyError(error: HostError?) {
        dismissDownloadErrorDialog()
        if (error == null) return
        removeView(ui.stateTextView)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setIcon(android.R.drawable.ic_dialog_alert)
            .setTitle(error.getMessageKey())
        if (error == HostError.DOWNLOAD_FAILED) {
            downloadErrorDialog = dialog.setMessage(error.getDetailsKey())
                .setPositiveButton(R.string.nav_sources) { current, _ ->
                    if (acknowledgeDownloadError(current)) navigateTo(R.id.nav_sources)
                }
                .setNegativeButton(R.string.button_close) { current, _ -> acknowledgeDownloadError(current) }
                .setOnCancelListener { acknowledgeDownloadError(it) }
                .show()
        } else {
            downloadErrorDialog = dialog
                .setMessage(getString(error.getDetailsKey()) + "\n\n" + getString(R.string.error_dialog_help))
                .setPositiveButton(R.string.button_close) { _, _ -> homeViewModel.acknowledgeError(error) }
                .setOnCancelListener { homeViewModel.acknowledgeError(error) }
                .setNegativeButton(R.string.button_help) { _, _ ->
                    homeViewModel.acknowledgeError(error)
                    if (!launchExternal(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/AdAway/AdAway/wiki")))) {
                        showUnavailable()
                    }
                }
                .show()
        }
    }

    private fun dismissDownloadErrorDialog() {
        downloadErrorDialog?.dismiss()
        downloadErrorDialog = null
    }

    private fun acknowledgeDownloadError(dialog: DialogInterface): Boolean {
        // A queued callback can belong to a replaced dialog or a previous view.
        if (dialog !== downloadErrorDialog) return false
        homeViewModel.acknowledgeError(HostError.DOWNLOAD_FAILED)
        return true
    }

    private fun onVpnStateChanged() {
        if (binding == null) return
        homeViewModel.reconcileVpnProtection()
        renderLeakStatus()
    }

    private fun renderLeakStatus() {
        val status = LeakStatus.from(requireContext())
        onVpnTunnelObserved(status.vpnRunning)
        val count = status.riskCount()
        ui.leakStatusSummaryTextView.text = if (status.hasRisks()) {
            resources.getQuantityString(R.plurals.leak_status_summary_risky, count, count)
        } else {
            getString(R.string.leak_status_summary_clean)
        }
        ui.leakStatusDetailTextView.text = buildLeakStatusDetails(status)
        val dns = status.hasPrivateDnsRisk()
        val vpn = status.method == VPN
        ui.leakPrivateDnsButton.visibility = if (dns) View.VISIBLE else View.GONE
        ui.leakVpnSettingsButton.visibility = if (vpn) View.VISIBLE else View.GONE
        ui.leakStatusActions.visibility = if (dns || vpn) View.VISIBLE else View.GONE
    }

    fun onVpnTunnelObserved(established: Boolean) {
        vpnTunnelEstablished = established
        renderProtectionStatus()
    }

    private fun buildLeakStatusDetails(status: LeakStatus): String = buildList {
        val mode = when (status.method) {
            ROOT -> R.string.leak_status_mode_root
            VPN -> if (status.vpnRunning) R.string.leak_status_mode_vpn_running else R.string.leak_status_mode_vpn_stopped
            else -> R.string.leak_status_mode_unconfigured
        }
        add(getString(mode))
        add(getPrivateDnsLine(status))
        add(getString(if (status.hasCommonDohRouteCoverage()) R.string.leak_status_doh_limited else R.string.leak_status_doh_risk))
        add(getVpnBypassLine(status))
        if (status.method == VPN) add(getString(R.string.leak_status_strict_hint))
    }.joinToString("\n")

    private fun getPrivateDnsLine(status: LeakStatus): String = when {
        status.isPrivateDnsUnknown() -> getString(R.string.leak_status_private_dns_unknown)
        !status.isPrivateDnsActive() -> getString(R.string.leak_status_private_dns_off)
        status.privateDnsMode == LeakStatus.PRIVATE_DNS_MODE_HOSTNAME && !status.privateDnsSpecifier.isNullOrEmpty() ->
            getString(R.string.leak_status_private_dns_provider, status.privateDnsSpecifier)
        else -> getString(R.string.leak_status_private_dns_auto)
    }

    private fun getVpnBypassLine(status: LeakStatus): String {
        if (status.method != VPN) return getString(R.string.leak_status_excluded_none)
        return buildList {
            if (status.vpnBypassAllowed) add(getString(R.string.leak_status_app_bypass_allowed))
            val count = status.excludedUserAppCount
            if (count > 0) add(resources.getQuantityString(R.plurals.leak_status_excluded_user_apps, count, count))
            if (isEmpty()) add(getString(R.string.leak_status_excluded_none))
            when (status.excludedSystemApps) {
                LeakStatus.VPN_EXCLUDED_SYSTEM_NONE -> Unit
                "all" -> add(getString(R.string.leak_status_excluded_system_all))
                else -> add(getString(R.string.leak_status_excluded_system_browsers))
            }
        }.joinToString(" \u00b7 ")
    }

    companion object {
        @JvmStatic
        fun protectionStatus(applied: Boolean, vpn: Boolean, established: Boolean, waiting: Boolean, blocked: Int?): Int =
            when {
                !applied -> R.string.home_protection_status_inactive
                vpn && waiting -> R.string.home_protection_status_vpn_waiting
                vpn && !established -> R.string.home_protection_status_vpn_disconnected
                blocked == null -> if (vpn) R.string.home_protection_status_vpn_checking_rules
                    else R.string.home_protection_status_checking_rules
                blocked <= 0 -> if (vpn) R.string.home_protection_status_vpn_no_rules
                    else R.string.home_protection_status_no_rules
                else -> R.string.home_protection_status_active
            }

        private fun formatCount(value: Long): String {
            if (value < 1_000) return value.toString()
            val power = (value.toString().length - 1) / 3
            return String.format(Locale.ROOT, "%.1f%s", value / 1_000.0.pow(power), "kMGTPE"[power - 1])
        }
    }
}
