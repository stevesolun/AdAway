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

package org.adaway.ui.log

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.adaway.R
import org.adaway.databinding.LogActivityBinding
import org.adaway.databinding.LogRedirectDialogBinding
import org.adaway.db.entity.ListType
import org.adaway.helper.ThemeHelper
import org.adaway.ui.Animations.hideView
import org.adaway.ui.Animations.showView
import org.adaway.ui.adblocking.ApplyConfigurationSnackbar
import org.adaway.ui.adblocking.ApplyConfigurationSnackbar.ApplyOutcome
import org.adaway.ui.dialog.AlertDialogValidator
import org.adaway.util.Clipboard
import org.adaway.util.RegexUtils
import timber.log.Timber

/**
 * Shows recorded DNS requests and offers actions for individual hosts.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class LogActivity : AppCompatActivity(), LogViewCallback {
    private lateinit var binding: LogActivityBinding
    private lateinit var model: LogViewModel
    private var redirectDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        binding = LogActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.apply {
            setDisplayShowTitleEnabled(true)
            setDisplayHomeAsUpEnabled(true)
        }
        model = ViewModelProvider(this)[LogViewModel::class.java]
        binding.swipeRefresh.setOnRefreshListener(model::updateLogs)
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ -> binding.logList.canScrollVertically(-1) }
        binding.logList.setHasFixedSize(true)
        binding.logList.layoutManager = LinearLayoutManager(this)
        val adapter = LogAdapter(this)
        binding.logList.adapter = adapter

        val loggingAvailable = !model.isDnsRequestLoggingUnavailable()
        binding.toggleLogRecording.isEnabled = loggingAvailable
        if (loggingAvailable) {
            binding.toggleLogRecording.setOnClickListener { model.toggleRecording() }
        } else {
            binding.toggleLogRecording.contentDescription = getString(R.string.log_root_recording_unavailable)
        }
        model.isRecording().observe(this) { recording: Boolean? ->
            val active = recording == true
            binding.toggleLogRecording.setImageResource(
                if (active) R.drawable.ic_pause_24dp else R.drawable.ic_record_24dp
            )
            if (loggingAvailable) {
                binding.toggleLogRecording.contentDescription =
                    getString(if (active) R.string.log_pause_action else R.string.log_record_action)
            }
            updateEmptyText()
        }

        model.getLogs().observe(this) { entries ->
            if (entries.isNullOrEmpty()) showView(binding.emptyTextView) else hideView(binding.emptyTextView)
            adapter.submitList(entries)
            binding.swipeRefresh.isRefreshing = false
        }
        observeRuleFeedback()
    }

    private fun observeRuleFeedback() {
        val applySnackbar = object : ApplyConfigurationSnackbar(binding.swipeRefresh, false, false) {
            override fun apply() {
                // Any write committed after this handoff still needs its own Apply.
                model.applyPending.value = false
                super.apply()
            }

            override fun endLoading(outcome: ApplyOutcome) {
                super.endLoading(outcome)
                if (outcome == ApplyOutcome.BUSY || outcome == ApplyOutcome.FAILED) {
                    model.applyPending.value = true
                }
            }
        }
        val readError = Snackbar.make(binding.root, R.string.lists_state_load_failed_message, Snackbar.LENGTH_LONG)
            .setAction(R.string.lists_state_retry) { refresh() }
        val writeError = Snackbar.make(binding.root, R.string.domain_checker_change_failed, Snackbar.LENGTH_LONG)
        fun showPendingApply() {
            if (canAct() && model.applyPending.value == true &&
                !readError.isShownOrQueued && !writeError.isShownOrQueued
            ) {
                applySnackbar.notifyUpdateAvailable()
            }
        }
        val restoreApply = object : Snackbar.Callback() {
            override fun onDismissed(bar: Snackbar, event: Int) {
                if (event != DISMISS_EVENT_CONSECUTIVE) showPendingApply()
            }
        }
        readError.addCallback(restoreApply)
        writeError.addCallback(restoreApply)
        model.getReadFailed().observe(this) { failed ->
            updateEmptyText()
            if (failed) {
                binding.swipeRefresh.isRefreshing = false
                readError.show()
            } else {
                readError.dismiss()
                showPendingApply()
            }
        }
        model.getRuleSaved().observe(this) { saved ->
            if (saved == null || isFinishing) return@observe
            if (!saved) writeError.show()
            model.consumeRuleResult()
        }
        model.applyPending.observe(this) { pending ->
            if (pending) showPendingApply()
        }
    }

    private fun updateEmptyText() {
        binding.emptyTextView.setText(
            when {
                model.isDnsRequestLoggingUnavailable() -> R.string.log_root_recording_unavailable
                model.getReadFailed().value == true -> R.string.lists_state_load_failed_title
                model.isRecording().value == true -> R.string.log_recording_empty
                else -> R.string.log_start_recording
            }
        )
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        binding.swipeRefresh.isRefreshing = true
        model.updateLogs()
    }

    override fun onDestroy() {
        redirectDialog?.dismiss()
        redirectDialog = null
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.log_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.sort -> model.toggleSort()
            R.id.delete -> model.clearLogs()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun canAct(): Boolean = ::model.isInitialized && !isFinishing && !isDestroyed &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    override fun addListItem(hostName: String, type: ListType) {
        if (!canAct()) return
        if (type != ListType.REDIRECTED) {
            model.addListItem(hostName, type, null)
            return
        }
        if (redirectDialog != null) return
        val redirect = LogRedirectDialogBinding.inflate(layoutInflater)
        val alertDialog = MaterialAlertDialogBuilder(this)
            .setCancelable(true)
            .setTitle(R.string.log_redirect_dialog_title)
            .setView(redirect.root)
            .setPositiveButton(R.string.button_add) { dialog, _ ->
                if (dialog !== redirectDialog || !canAct()) return@setPositiveButton
                val ip = redirect.redirectIp.text.toString()
                if (RegexUtils.isValidRedirectIp(ip)) model.addListItem(hostName, type, ip)
            }
            .setNegativeButton(R.string.button_cancel, null)
            .create()
        alertDialog.setOnDismissListener { if (redirectDialog === it) redirectDialog = null }
        try {
            alertDialog.show()
        } catch (_: WindowManager.BadTokenException) {
            // The window may have been detached between the row click and show().
            return
        }
        redirectDialog = alertDialog
        redirect.redirectIp.addTextChangedListener(
            AlertDialogValidator(alertDialog, RegexUtils::isValidRedirectIp, false)
        )
    }

    override fun removeListItem(hostName: String, type: ListType) {
        if (canAct()) model.removeListItem(hostName, type)
    }

    override fun openHostInBrowser(hostName: String) {
        if (!canAct()) return
        if (RegexUtils.isValidHostname(hostName)) {
            val uri = Uri.Builder().scheme("https").authority(hostName).build()
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
                return
            } catch (_: ActivityNotFoundException) {
                // No browser is installed.
            } catch (_: SecurityException) {
                // Managed devices may have no permitted browser.
            }
        }
        Snackbar.make(binding.root, R.string.update_support_link_unavailable, Snackbar.LENGTH_LONG).show()
    }

    override fun copyHostToClipboard(hostName: String) {
        if (!canAct()) return
        try {
            Clipboard.copyHostToClipboard(this, hostName)
        } catch (_: RuntimeException) {
            Timber.w("Unable to access the clipboard.")
        }
    }
}
