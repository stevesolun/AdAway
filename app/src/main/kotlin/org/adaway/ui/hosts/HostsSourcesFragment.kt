/*
 * Copyright (C) 2011-2012 Dominik Schürmann <dominik@dominikschuermann.de>
 *
 * This file is part of AdAway.
 *
 * AdAway is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AdAway is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AdAway.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.adaway.ui.hosts

import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.source.SourceUpdateService
import org.adaway.ui.adblocking.ApplyConfigurationSnackbar
import org.adaway.ui.home.HomeActivity
import org.adaway.ui.home.VpnLeakStatusObserver
import org.adaway.ui.source.SourceEditActivity
import org.adaway.util.AppExecutors
import timber.log.Timber
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.function.Supplier

/**
 * Displays and manages hosts sources in expandable categories inspired by uBlock Origin.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
@JvmSuppressWildcards
open class HostsSourcesFragment : Fragment(), HostsSourcesViewCallback {
    private lateinit var mViewModel: HostsSourcesViewModel
    private lateinit var mAdapter: CategorizedSourcesAdapter
    private lateinit var coordinatorLayout: CoordinatorLayout
    private var mAddSourceSheet: BottomSheetDialog? = null
    private var restoreAddSourceSheet = false
    private var lastSources: List<HostsSource> = ArrayList()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        restoreAddSourceSheet = savedInstanceState?.getBoolean(ADD_SHEET_OPEN) == true
        val activity = requireActivity()
        val provider = ViewModelProvider(activity)
        mViewModel = provider[HostsSourcesViewModel::class.java]
        val lifecycleOwner = viewLifecycleOwner
        val view = inflater.inflate(R.layout.hosts_sources_fragment, container, false)
        setHasOptionsMenu(true)

        coordinatorLayout = view.findViewById(R.id.coordinator)
        val applySnackbar = ApplyConfigurationSnackbar(coordinatorLayout, mViewModel)
        mViewModel.getApplyStatus().observe(lifecycleOwner) { applySnackbar.refreshSourceState() }
        mViewModel.getHostsSources().observe(lifecycleOwner, mViewModel::onSourcesChanged)
        if (PreferenceHelper.getAdBlockMethod(requireContext()) == AdBlockMethod.VPN) {
            mViewModel.vpnFileImport.observe(lifecycleOwner) { mViewModel.onVpnFileImported() }
            lifecycleOwner.lifecycle.addObserver(VpnLeakStatusObserver(requireContext(), mViewModel::onVpnStateChanged))
        }
        WorkManager.getInstance(requireContext())
            .getWorkInfosForUniqueWorkLiveData(SourceUpdateService.WORK_NAME_NOW)
            .observe(lifecycleOwner) { work ->
                // REPLACE creates a single update-now request, not an apply chain.
                if (work == null) return@observe
                val info = work.singleOrNull()
                val succeeded = info?.state == WorkInfo.State.SUCCEEDED
                val output = if (succeeded) info?.outputData else null
                mViewModel.observeAutomaticWork(
                    info?.id?.toString(), succeeded,
                    output?.getString(SourceUpdateService.APPLIED_CONFIGURATION),
                    output?.getString(SourceUpdateService.DOWNLOADED_CONFIGURATION),
                )
            }

        val recyclerView: RecyclerView = view.findViewById(R.id.hosts_sources_list)
        recyclerView.setHasFixedSize(false)
        recyclerView.layoutManager = LinearLayoutManager(activity)
        mAdapter = CategorizedSourcesAdapter(this, provider[SourceCategoryViewState::class.java])
        recyclerView.adapter = mAdapter

        val checkMessage: TextView = view.findViewById(R.id.source_metadata_check_message)
        val checkStatus: View = view.findViewById(R.id.source_metadata_check_status)
        val dismissCheck: View = view.findViewById(R.id.dismiss_source_metadata_check)
        dismissCheck.setOnClickListener { mViewModel.dismissMetadataCheck() }
        mViewModel.getMetadataCheckMessage().observe(lifecycleOwner) { message ->
            checkStatus.visibility = if (message == null) View.GONE else View.VISIBLE
            if (message != null) {
                checkMessage.setText(message)
                dismissCheck.visibility = if (message == R.string.status_check) View.GONE else View.VISIBLE
            }
        }

        val selectionError: View = view.findViewById(R.id.source_selection_error)
        mViewModel.getFailedSelections().observe(lifecycleOwner) { failed ->
            selectionError.visibility = if (failed.isEmpty()) View.GONE else View.VISIBLE
            // A rolled-back transaction does not cause Room to emit.
            if (failed.isNotEmpty()) mAdapter.updateSources(lastSources)
        }
        mViewModel.getHostsSources().observe(lifecycleOwner) { sources ->
            lastSources = ArrayList(sources.orEmpty())
            mAdapter.updateSources(sources)
        }

        return view
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(ADD_SHEET_OPEN, restoreAddSourceSheet || mAddSourceSheet?.isShowing == true)
    }

    override fun onResume() {
        super.onResume()
        if (restoreAddSourceSheet) {
            restoreAddSourceSheet = false
            showAddSourceOptions()
        }
    }

    override fun onDestroyView() {
        val sheet = mAddSourceSheet
        mAddSourceSheet = null
        sheet?.dismiss()
        super.onDestroyView()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.hosts_sources_menu, menu)
        super.onCreateOptionsMenu(menu, inflater)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        handleMenuItem(item) || super.onOptionsItemSelected(item)

    open fun handleMenuItem(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.hosts_sources_add -> showAddSourceOptions()
            R.id.action_hosts_check_updates -> mViewModel.checkForSourceUpdates()
            R.id.action_hosts_update_all -> updateAllSources()
            R.id.action_hosts_save_filter_set -> promptSaveFilterSet()
            R.id.action_hosts_apply_filter_set -> promptApplyFilterSet()
            R.id.action_hosts_schedule_filter_set -> promptScheduleFilterSet()
            R.id.action_hosts_manage_filter_sets -> promptManageFilterSets()
            R.id.action_hosts_manage_schedules -> startActivity(Intent(requireContext(), SchedulesActivity::class.java))
            else -> return false
        }
        return true
    }

    override fun requestAddCustomSource() {
        showAddSourceOptions()
    }

    private fun promptSaveFilterSet() {
        val layout = TextInputLayout(requireContext())
        layout.hint = getString(R.string.filter_set_name_hint)
        val editText = TextInputEditText(requireContext())
        layout.addView(editText)

        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.menu_save_filter_set)
            .setView(layout)
            .setPositiveButton(R.string.button_save, null)
            .setNegativeButton(R.string.button_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val rawName = editText.text?.toString().orEmpty()
                val validation = FilterSetStore.validateSetName(rawName, FilterSetStore.getSetNames(requireContext()))
                val error = getFilterSetNameError(validation)
                if (error != 0) {
                    layout.error = getString(error)
                    return@setOnClickListener
                }
                layout.error = null
                saveFilterSet(FilterSetStore.normalizeActiveProfile(rawName))
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun promptManageFilterSets() {
        val names = getManageableFilterSetNames()
        if (names.isEmpty()) {
            Toast.makeText(requireContext(), R.string.filter_set_manage_none, Toast.LENGTH_SHORT).show()
            return
        }
        val arr = names.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.filter_set_manage_title)
            .setItems(arr) { _, which -> showManageFilterSetActions(arr[which]) }
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun getManageableFilterSetNames(): List<String> = FilterSetStore.getSetNames(requireContext())
        .filterNot { name -> FilterSetStore.isReservedSetName(name) }
        .sortedBy { FilterSetStore.canonicalSetName(it) }

    private fun showManageFilterSetActions(name: String) {
        val actions = arrayOf(getString(R.string.filter_set_rename), getString(R.string.filter_set_delete))
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.filter_set_manage_actions_title, name))
            .setItems(actions) { _, which ->
                if (which == 0) promptRenameFilterSet(name) else confirmDeleteFilterSet(name)
            }
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun promptRenameFilterSet(name: String) {
        val layout = TextInputLayout(requireContext())
        layout.hint = getString(R.string.filter_set_name_hint)
        val editText = TextInputEditText(requireContext())
        editText.setText(name)
        editText.setSelectAllOnFocus(true)
        layout.addView(editText)

        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.filter_set_rename_title)
            .setView(layout)
            .setPositiveButton(R.string.filter_set_rename, null)
            .setNegativeButton(R.string.button_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val rawName = editText.text?.toString().orEmpty()
                val existingNames = HashSet(FilterSetStore.getSetNames(requireContext()))
                existingNames.remove(name)
                val validation = FilterSetStore.validateSetName(rawName, existingNames)
                val error = getFilterSetNameError(validation)
                if (error != 0) {
                    layout.error = getString(error)
                    return@setOnClickListener
                }
                layout.error = null
                val newName = FilterSetStore.normalizeActiveProfile(rawName)
                if (FilterSetStore.renameSet(requireContext(), name, newName)) {
                    Toast.makeText(requireContext(), R.string.filter_set_renamed, Toast.LENGTH_SHORT).show()
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun confirmDeleteFilterSet(name: String) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.filter_set_delete_title)
            .setMessage(getString(R.string.filter_set_delete_message, name))
            .setPositiveButton(R.string.filter_set_delete) { _, _ ->
                if (FilterSetStore.deleteSet(requireContext(), name)) {
                    Toast.makeText(requireContext(), R.string.filter_set_deleted, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun getFilterSetNameError(validation: FilterSetStore.SetNameValidation): Int = when (validation) {
        FilterSetStore.SetNameValidation.EMPTY -> R.string.filter_set_name_empty
        FilterSetStore.SetNameValidation.RESERVED -> R.string.filter_set_name_reserved
        FilterSetStore.SetNameValidation.DUPLICATE -> R.string.filter_set_name_duplicate
        FilterSetStore.SetNameValidation.OK -> 0
    }

    private fun saveFilterSet(name: String) {
        val appCtx = requireContext().applicationContext
        val anchor = coordinatorLayout
        val executors = AppExecutors.getInstance()
        // Snapshot and assign the active profile in one queue entry, after earlier switch writes.
        CompletableFuture.supplyAsync({
            val enabledUrls = AppDatabase.getInstance(appCtx).hostsSourceDao().getEnabled()
                .mapTo(HashSet()) { it.getUrl() }
            if (FilterSetStore.PROFILE_CUSTOM == name) {
                FilterSetStore.saveCustomProfile(appCtx, enabledUrls)
            } else {
                val error = getFilterSetNameError(FilterSetStore.validateSetName(name, FilterSetStore.getSetNames(appCtx)))
                if (error != 0) return@supplyAsync error
                FilterSetStore.saveSet(appCtx, name, enabledUrls)
                FilterSetStore.setActiveProfile(appCtx, name)
            }
            R.string.filter_set_saved
        }, executors.diskIO()).whenCompleteAsync({ message: Int?, failure: Throwable? ->
            if (anchor.isAttachedToWindow) {
                val result = if (failure == null) checkNotNull(message) else R.string.source_edit_save_failed
                Toast.makeText(appCtx, result, Toast.LENGTH_SHORT).show()
            }
        }, executors.mainThread())
    }

    private fun promptApplyFilterSet() {
        val names = FilterSetStore.getSetNames(requireContext())
        if (names.isEmpty()) {
            Toast.makeText(requireContext(), R.string.filter_set_none, Toast.LENGTH_SHORT).show()
            return
        }
        val arr = names.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.menu_apply_filter_set)
            .setItems(arr) { _, which -> previewApplyFilterSet(arr[which]) }
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun previewApplyFilterSet(name: String) {
        val appCtx = requireContext().applicationContext
        if (!FilterSetStore.hasSet(appCtx, name) || !FilterSetStore.hasSetUrls(appCtx, name)) {
            Toast.makeText(requireContext(), R.string.filter_set_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val targetUrls = FilterSetStore.getSetUrls(appCtx, name)
        applyFilterSet(name, targetUrls)
    }

    private fun applyFilterSet(name: String, enabledUrls: Set<String>) {
        val appCtx = requireContext().applicationContext
        // Both the first confirmation and any retry belong to the set that was previewed.
        val id = FilterSetStore.getSetIdForDisplayName(appCtx, name)
        val diff = selectionImpact(lastSources, enabledUrls)
        val active = name == FilterSetStore.getActiveProfile(appCtx)
        val exact = !diff.hasChanges() && diff.getMissingCount() == 0
        if (exact && (active || !diff.isEmptyProfile())) {
            showNoChangeFilterSetDialog(name, active) { _, _ ->
                applyConfirmedFilterSet(name, enabledUrls, id, diff, true)
            }
            return
        }
        val confirm = DialogInterface.OnClickListener { _, _ ->
            applyConfirmedFilterSet(name, enabledUrls, id, diff, false)
        }
        when {
            diff.isEmptyProfile() -> showEmptyFilterSetConfirmation(diff, confirm)
            diff.isMissingOnlyProfile() -> showMissingOnlyFilterSetConfirmation(diff, confirm)
            else -> showApplyFilterSetConfirmation(name, diff, confirm)
        }
    }

    private fun showEmptyFilterSetConfirmation(diff: FilterProfileDiff, confirm: DialogInterface.OnClickListener) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.filter_set_apply_empty_title)
            .setMessage(getString(R.string.filter_set_apply_empty_message, diff.getDisableCount()))
            .setPositiveButton(R.string.checkbox_list_context_apply, confirm)
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun showMissingOnlyFilterSetConfirmation(diff: FilterProfileDiff, confirm: DialogInterface.OnClickListener) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.filter_set_apply_missing_only_title)
            .setMessage(getString(R.string.filter_set_apply_missing_only_message, diff.getDisableCount()))
            .setPositiveButton(R.string.checkbox_list_context_apply, confirm)
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun showNoChangeFilterSetDialog(name: String, active: Boolean, confirm: DialogInterface.OnClickListener) {
        val builder = AlertDialog.Builder(requireContext())
            .setTitle(R.string.filter_set_apply_no_change_title)
        if (active) {
            builder.setMessage(R.string.filter_set_apply_no_change_active_message)
                .setPositiveButton(R.string.button_close, null)
        } else {
            builder.setMessage(getString(R.string.filter_set_apply_set_active_message, name))
                .setPositiveButton(R.string.filter_set_apply_set_active_button, confirm)
                .setNegativeButton(R.string.button_cancel, null)
        }
        builder.show()
    }

    private fun showApplyFilterSetConfirmation(
        name: String,
        diff: FilterProfileDiff,
        confirm: DialogInterface.OnClickListener,
    ) {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.filter_set_apply_preview_title, name))
            .setMessage(buildApplyFilterSetPreviewMessage(diff))
            .setPositiveButton(R.string.checkbox_list_context_apply, confirm)
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun buildApplyFilterSetPreviewMessage(diff: FilterProfileDiff): String = buildString {
        if (diff.hasChanges()) {
            append(getString(
                R.string.filter_set_apply_preview_message,
                diff.getEnableCount(), diff.getDisableCount(), diff.getKeepEnabledCount(),
            ))
        } else {
            append(getString(R.string.filter_set_apply_preview_no_changes))
        }
        if (diff.weakensProtection()) {
            append('\n').append(getString(R.string.filter_set_apply_preview_disable_warning))
        }
        if (diff.getMissingCount() > 0) {
            append('\n').append(getString(R.string.filter_set_apply_preview_missing, diff.getMissingCount()))
        }
    }

    private fun applyConfirmedFilterSet(
        name: String,
        enabledUrls: Set<String>,
        confirmedId: String?,
        reviewed: FilterProfileDiff,
        identityOnly: Boolean,
    ) {
        val appCtx = requireContext().applicationContext
        val status: View = coordinatorLayout.findViewById(R.id.filter_set_apply_status)
        val message: TextView = status.findViewById(R.id.filter_set_apply_message)
        val retry: View = status.findViewById(R.id.filter_set_apply_retry)
        // Only the latest confirmed request owns this view's progress or retry action.
        val request = Any()
        status.tag = request
        retry.setOnClickListener(null)
        retry.visibility = View.GONE
        message.setText(R.string.notification_configuration_installing)
        status.visibility = View.VISIBLE

        val executors = AppExecutors.getInstance()
        val owner = mViewModel
        // Keep the UI caller on the transaction's stack without retaining its fragment.
        val apply = enqueueConfirmedFilterSet(owner, identityOnly, executors.diskIO()) {
            commitConfirmedFilterSet(appCtx, owner, name, enabledUrls, confirmedId, reviewed, identityOnly)
        }
        apply.whenCompleteAsync({ refusalMessage: Int?, failure: Throwable? ->
            if (!identityOnly) owner.savedSetSelectionFinished()
            if (failure != null) Timber.w(failure, "Could not apply saved filter set.")
            if (!status.isAttachedToWindow || status.tag !== request) return@whenCompleteAsync
            status.tag = null
            when {
                failure != null -> {
                    message.setText(R.string.notification_configuration_failed)
                    retry.setOnClickListener {
                        applyConfirmedFilterSet(name, enabledUrls, confirmedId, reviewed, identityOnly)
                    }
                    retry.visibility = View.VISIBLE
                }
                refusalMessage != 0 -> message.setText(checkNotNull(refusalMessage))
                else -> {
                    status.visibility = View.GONE
                    Toast.makeText(appCtx, R.string.filter_set_applied, Toast.LENGTH_SHORT).show()
                }
            }
        }, executors.mainThread())
    }

    private fun promptScheduleFilterSet() {
        val names = HashSet(FilterSetStore.getSetNames(requireContext()))
        val options = ArrayList<String>()
        options.add(getString(R.string.filter_set_schedule_current_selection))
        options.addAll(names)
        val arr = options.toTypedArray()
        val picker = AlertDialog.Builder(requireContext())
            .setTitle(R.string.menu_schedule_filter_set)
            .setItems(arr, null)
            .setNegativeButton(R.string.button_cancel, null)
            .show()
        picker.listView.setOnItemClickListener { _, _, which, _ ->
            if (which != 0) {
                picker.dismiss()
                promptScheduleForOne(arr[which], null)
                return@setOnItemClickListener
            }
            // Leave Cancel available while waiting for prior writes. Nothing is saved yet.
            picker.listView.isEnabled = false
            val appCtx = requireContext().applicationContext
            val anchor = coordinatorLayout
            val executors = AppExecutors.getInstance()
            CompletableFuture.supplyAsync({
                AppDatabase.getInstance(appCtx).hostsSourceDao().getEnabled().mapTo(HashSet()) { it.getUrl() }
            }, executors.diskIO()).whenCompleteAsync({ urls: Set<String>?, failure: Throwable? ->
                if (!picker.isShowing) return@whenCompleteAsync
                picker.dismiss()
                if (!anchor.isAttachedToWindow || !isResumed) return@whenCompleteAsync
                if (failure == null) {
                    promptScheduleForOne(arr[which], urls)
                } else {
                    Toast.makeText(appCtx, R.string.source_edit_save_failed, Toast.LENGTH_SHORT).show()
                }
            }, executors.mainThread())
        }
    }

    private fun createScheduledSelectionName(): String {
        val names = FilterSetStore.getSetNames(requireContext())
        val baseName = getString(R.string.filter_set_schedule_current_selection_saved_name)
        var candidate = baseName
        var suffix = 2
        while (FilterSetStore.validateSetName(candidate, names) != FilterSetStore.SetNameValidation.OK) {
            candidate = "$baseName $suffix"
            suffix++
        }
        return candidate
    }

    private fun promptScheduleForOne(name: String, pendingUrls: Set<String>?) {
        val context = requireContext()
        val picker = if (pendingUrls == null) SchedulePicker.forSet(context, name) else SchedulePicker.unsaved()
        picker.show(context, name, R.string.filter_set_schedule_off, true) { cadence, day, hour, minute, label ->
            if (cadence == FilterSetStore.SCHEDULE_OFF) {
                if (pendingUrls == null) {
                    FilterSetStore.setSchedule(context, name, cadence)
                    FilterSetUpdateService.syncPreferences(context)
                }
            } else {
                saveConfirmedSchedule(name, pendingUrls, cadence, day, hour, minute)
            }
            showScheduleApplied(label)
        }
    }

    private fun saveConfirmedSchedule(
        name: String,
        pendingUrls: Set<String>?,
        schedule: Int,
        weekdayIso: Int,
        hour: Int,
        minute: Int,
    ) {
        if (pendingUrls != null) {
            FilterSetStore.saveScheduledSet(
                requireContext(), createScheduledSelectionName(), pendingUrls, schedule, weekdayIso, hour, minute,
            )
        } else {
            FilterSetStore.setSchedule(requireContext(), name, schedule, weekdayIso, hour, minute)
        }
        FilterSetUpdateService.syncPreferences(requireContext())
    }

    private fun showScheduleApplied(scheduleLabel: CharSequence) {
        Toast.makeText(
            requireContext(), getString(R.string.filter_set_schedule_applied, scheduleLabel), Toast.LENGTH_SHORT,
        ).show()
    }

    /** Scheduling stays in the Sources toolbar and Manage schedules screen. */
    private fun showAddSourceOptions() {
        if (!isResumed || mAddSourceSheet != null) return
        val dialog = BottomSheetDialog(requireContext())
        mAddSourceSheet = dialog
        dialog.setOnDismissListener {
            if (mAddSourceSheet === dialog) mAddSourceSheet = null
        }
        val sheetView = layoutInflater.inflate(R.layout.hosts_add_options_sheet, requireView() as ViewGroup, false)
        val catalogOption: View = sheetView.findViewById(R.id.browseCatalogOption)
        catalogOption.setOnClickListener {
            if (!consumeAddSourceSheet(dialog)) return@setOnClickListener
            val intent = Intent(requireContext(), HomeActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            intent.putExtra(HomeActivity.EXTRA_NAV_DISCOVER, true)
            startActivity(intent)
        }
        val customOption: View = sheetView.findViewById(R.id.addCustomOption)
        customOption.setOnClickListener {
            if (consumeAddSourceSheet(dialog)) startSourceEdition(null)
        }

        dialog.setContentView(sheetView)
        dialog.show()
    }

    private fun consumeAddSourceSheet(dialog: BottomSheetDialog): Boolean {
        // A queued tap may outlive its view, or arrive after a new sheet opens.
        if (mAddSourceSheet !== dialog || !isResumed || !dialog.isShowing) return false
        mAddSourceSheet = null
        dialog.dismiss()
        return true
    }

    override fun setEnabled(source: HostsSource, enabled: Boolean) {
        mViewModel.setSourceEnabled(source, enabled)
    }

    override fun setGroupEnabled(sourceIds: List<Int>, enabled: Boolean) {
        mViewModel.setGroupEnabled(sourceIds, enabled)
    }

    override fun edit(source: HostsSource) {
        startSourceEdition(source)
    }

    override fun updateSource(source: HostsSource) {
        runUpdateSources(source)
    }

    override fun updateAllSources() {
        runUpdateSources(null)
    }

    private fun startSourceEdition(source: HostsSource?) {
        val intent = Intent(requireContext(), SourceEditActivity::class.java)
        if (source != null) intent.putExtra(SourceEditActivity.SOURCE_ID, source.getId())
        startActivity(intent)
    }

    /** Download, parse and apply one source, or all enabled sources for a null selection. */
    private fun runUpdateSources(source: HostsSource?) {
        mViewModel.updateSources(source?.getId())
    }

    companion object {
        private const val ADD_SHEET_OPEN = "add_source_sheet_open"

        @JvmStatic
        private fun selectionImpact(sources: List<HostsSource>, target: Set<String>): FilterProfileDiff {
            val availableUrls = HashSet<String>()
            val enabledUrls = HashSet<String>()
            for (source in sources) {
                if (source.getId() == HostsSource.USER_SOURCE_ID) continue
                val url: String? = source.getUrl()
                if (url == null) continue
                availableUrls.add(url)
                if (source.isEnabled()) enabledUrls.add(url)
            }
            return FilterProfileDiff.resolve(enabledUrls, target, availableUrls)
        }

        @JvmStatic
        fun submitConfirmedFilterSet(
            appCtx: Context,
            owner: HostsSourcesViewModel,
            name: String,
            enabledUrls: Set<String>,
            confirmedId: String?,
            disk: Executor,
        ): CompletableFuture<Int> =
            submitConfirmedFilterSet(appCtx, owner, name, enabledUrls, confirmedId, null, false, disk)

        @JvmStatic
        private fun submitConfirmedFilterSet(
            appCtx: Context,
            owner: HostsSourcesViewModel,
            name: String,
            enabledUrls: Set<String>,
            confirmedId: String?,
            reviewed: FilterProfileDiff?,
            identityOnly: Boolean,
            disk: Executor,
        ): CompletableFuture<Int> = enqueueConfirmedFilterSet(owner, identityOnly, disk) {
            commitConfirmedFilterSet(appCtx, owner, name, enabledUrls, confirmedId, reviewed, identityOnly)
        }

        private fun enqueueConfirmedFilterSet(
            owner: HostsSourcesViewModel,
            identityOnly: Boolean,
            disk: Executor,
            task: Supplier<Int>,
        ): CompletableFuture<Int> {
            if (!identityOnly) owner.beginSavedSetSelection()
            return try {
                CompletableFuture.supplyAsync(task, disk)
            } catch (error: RejectedExecutionException) {
                if (!identityOnly) owner.finishSavedSetSelection(false)
                CompletableFuture<Int>().apply { completeExceptionally(error) }
            }
        }

        private fun commitConfirmedFilterSet(
            appCtx: Context,
            owner: HostsSourcesViewModel,
            name: String,
            enabledUrls: Set<String>,
            confirmedId: String?,
            reviewed: FilterProfileDiff?,
            identityOnly: Boolean,
        ): Int {
            var committed = false
            try {
                if (confirmedId == null) return R.string.filter_set_missing
                val db = AppDatabase.getInstance(appCtx)
                val dao = db.hostsSourceDao()
                db.beginTransaction()
                try {
                    val error = FilterSetStore.confirmedProfileError(appCtx, name, confirmedId, enabledUrls)
                    if (error != 0) return error
                    if (reviewed != null && !reviewed.hasSameImpact(selectionImpact(dao.getAll(), enabledUrls))) {
                        return R.string.filter_set_changed_since_preview
                    }
                    if (!identityOnly) dao.applySourceSelections(enabledUrls)
                    // Manage does not wait for Room writes. Roll back if an edit won before
                    // this decision, including on the identity-only path.
                    val recheck = FilterSetStore.confirmedProfileError(appCtx, name, confirmedId, enabledUrls)
                    if (recheck != 0) return recheck
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                committed = !identityOnly
                if (committed) (appCtx.applicationContext as AdAwayApplication).invalidateVpnRulesCache()
                FilterSetStore.activateCommittedProfile(appCtx, confirmedId, enabledUrls)
                return 0
            } finally {
                if (!identityOnly) owner.finishSavedSetSelection(committed)
            }
        }
    }
}
