package org.adaway.ui.source

import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import org.adaway.R
import org.adaway.databinding.SourceEditActivityBinding
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostsSourceDao
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.SourceType
import org.adaway.helper.ThemeHelper
import org.adaway.model.source.FilterListsSourceMetadata
import org.adaway.ui.Animations.hideView
import org.adaway.ui.Animations.setHidden
import org.adaway.ui.Animations.setShown
import org.adaway.ui.Animations.showView
import org.adaway.ui.discover.DirectoryRemoval
import org.adaway.ui.hosts.FilterSetUpdateService
import org.adaway.util.AppExecutors
import org.adaway.util.SourceHttpPolicy
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale

/**
 * Creates, edits and deletes a hosts source.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class SourceEditActivity : AppCompatActivity() {
    private lateinit var binding: SourceEditActivityBinding
    private lateinit var hostsSourceDao: HostsSourceDao
    private lateinit var mViewModel: SourceEditViewModel
    private lateinit var startActivityLauncher: ActivityResultLauncher<Intent>
    private var editing = false
    private var formInitialized = false
    private var restoringState = false
    private var filePicked = false
    private var edited: HostsSource? = null
    private var initialFilterListId = 0
    private var initialFilterListSyntaxIds: IntArray? = null
    private var initialFilterListTagIds: IntArray? = null
    private var initialFilterListLanguageIds: IntArray? = null
    private var initialFilterListName: String? = null
    private var initialFilterListSelectedUrl: String? = null
    private var syncRetry: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        binding = SourceEditActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        hostsSourceDao = AppDatabase.getInstance(this).hostsSourceDao()
        mViewModel = ViewModelProvider(this)[SourceEditViewModel::class.java]
        registerForStartActivity()
        checkInitialValueFromIntent(savedInstanceState?.getBundle(STATE_DRAFT))
        mViewModel.status.observe(this, ::renderMutationStatus)
    }

    override fun onDestroy() {
        syncRetry?.dismiss()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!formInitialized) return
        val draft = Bundle().apply {
            putString("label", checkNotNull(binding.labelEditText.text).toString())
            putString("url", checkNotNull(binding.locationEditText.text).toString())
            putString("file", binding.fileLocationTextView.text.toString())
            putBoolean("filePicked", filePicked)
            putBoolean("isFile", binding.typeButtonGroup.checkedButtonId == R.id.file_button)
            putBoolean("allow", binding.allowFormatButton.isChecked)
            putBoolean("redirect", binding.redirectedHostsCheckbox.isChecked)
        }
        outState.putBundle(STATE_DRAFT, draft)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        // Restoring a checked type is not a request to launch the document picker.
        restoringState = true
        try {
            super.onRestoreInstanceState(savedInstanceState)
        } finally {
            restoringState = false
        }
        renderMutationStatus(checkNotNull(mViewModel.status.value))
    }

    private fun registerForStartActivity() {
        startActivityLauncher = registerForActivityResult(StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            val uri = data.data ?: return@registerForActivityResult
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                binding.fileLocationTextView.error = getString(R.string.source_edit_location_invalid)
                return@registerForActivityResult
            }
            if (!SourceDocumentAccess.canSelect(contentResolver, uri, data.flags)) {
                binding.fileLocationTextView.error = getString(R.string.source_edit_file_grant_denied)
                return@registerForActivityResult
            }
            binding.fileLocationTextView.text = uri.toString()
            filePicked = true
            binding.fileLocationTextView.error = null
        }
    }

    private fun checkInitialValueFromIntent(draft: Bundle?) {
        val sourceId = intent.getIntExtra(SOURCE_ID, -1)
        editing = sourceId != -1
        if (draft != null) {
            filePicked = draft.getBoolean("filePicked")
            binding.labelEditText.setText(draft.getString("label"))
            binding.locationEditText.setText(draft.getString("url"))
            binding.fileLocationTextView.text = draft.getString("file")
            binding.typeButtonGroup.check(if (draft.getBoolean("isFile")) R.id.file_button else R.id.url_button)
            binding.formatButtonGroup.check(
                if (draft.getBoolean("allow")) R.id.allow_format_button else R.id.block_format_button,
            )
            binding.redirectedHostsCheckbox.isChecked = draft.getBoolean("redirect")
            initializeForm()
        }
        if (editing) {
            renderFormState()
            val executors = AppExecutors.getInstance()
            executors.diskIO().execute {
                val source = hostsSourceDao.getById(sourceId).orElse(null)
                executors.mainThread().execute load@{
                    if (isFinishing || isDestroyed) return@load
                    if (source == null) {
                        if (mViewModel.isMutationBlocked) return@load
                        Toast.makeText(this, R.string.source_edit_missing, Toast.LENGTH_SHORT).show()
                        finish()
                        return@load
                    }
                    edited = source
                    if (!formInitialized) {
                        // Material buttons ignore setChecked while disabled. Bind listeners
                        // after the source has supplied its initial type and format.
                        setFormEnabled(true)
                        applyInitialValues(source)
                        initializeForm()
                    }
                    invalidateOptionsMenu()
                }
            }
            return
        }

        setTitle(R.string.source_edit_add_title)
        initialFilterListId = intent.getIntExtra(EXTRA_FILTER_LIST_ID, 0)
        initialFilterListName = intent.getStringExtra(EXTRA_FILTER_LIST_NAME)
        initialFilterListSyntaxIds = intent.getIntArrayExtra(EXTRA_FILTER_LIST_SYNTAX_IDS)
        initialFilterListTagIds = intent.getIntArrayExtra(EXTRA_FILTER_LIST_TAG_IDS)
        initialFilterListLanguageIds = intent.getIntArrayExtra(EXTRA_FILTER_LIST_LANGUAGE_IDS)
        initialFilterListSelectedUrl = intent.getStringExtra(EXTRA_FILTER_LIST_SELECTED_URL)
            ?: intent.getStringExtra(EXTRA_INITIAL_URL)
        if (draft == null) {
            intent.getStringExtra(EXTRA_INITIAL_LABEL)?.let { binding.labelEditText.setText(it) }
            intent.getStringExtra(EXTRA_INITIAL_URL)?.let {
                binding.typeButtonGroup.check(R.id.url_button)
                binding.locationEditText.setText(it)
            }
            val initialAllow = intent.getBooleanExtra(EXTRA_INITIAL_ALLOW, false)
            val initialRedirect = intent.getBooleanExtra(EXTRA_INITIAL_REDIRECT, false)
            binding.blockFormatButton.isChecked = !initialAllow
            binding.allowFormatButton.isChecked = initialAllow
            binding.redirectedHostsCheckbox.isChecked = !initialAllow && initialRedirect
            initializeForm()
        }
        hideAddSourceAdvancedControls()
    }

    private fun initializeForm() {
        formInitialized = true
        bindLocation()
        bindFormats()
        renderFormState()
    }

    private fun renderFormState() {
        val isFile = binding.typeButtonGroup.checkedButtonId == R.id.file_button
        setFormEnabled(formInitialized && !mViewModel.isMutationBlocked)
        binding.urlTextInputLayout.visibility = if (isFile) INVISIBLE else VISIBLE
        binding.fileLocationTextView.visibility = if (isFile) VISIBLE else INVISIBLE
        val redirectVisibility = if (binding.allowFormatButton.isChecked) View.GONE else VISIBLE
        binding.redirectedHostsCheckbox.visibility = redirectVisibility
        binding.redirectedHostsWarningTextView.visibility = redirectVisibility
        if (!editing) hideAddSourceAdvancedControls()
    }

    private fun setFormEnabled(enabled: Boolean) {
        val isFile = binding.typeButtonGroup.checkedButtonId == R.id.file_button
        binding.labelEditText.isEnabled = enabled
        binding.urlButton.isEnabled = enabled
        binding.fileButton.isEnabled = enabled
        binding.blockFormatButton.isEnabled = enabled
        binding.allowFormatButton.isEnabled = enabled
        binding.redirectedHostsCheckbox.isEnabled = enabled
        binding.locationEditText.isEnabled = enabled && !isFile
        binding.fileLocationTextView.isEnabled = enabled
    }

    private fun hideAddSourceAdvancedControls() {
        binding.formatTextView.visibility = View.GONE
        binding.formatButtonGroup.visibility = View.GONE
        binding.redirectedHostsCheckbox.visibility = View.GONE
        binding.redirectedHostsWarningTextView.visibility = View.GONE
    }

    private fun applyInitialValues(source: HostsSource) {
        binding.labelEditText.setText(source.label)
        binding.blockFormatButton.isChecked = !source.isAllowEnabled
        binding.allowFormatButton.isChecked = source.isAllowEnabled
        when (source.type) {
            SourceType.URL -> {
                binding.typeButtonGroup.check(R.id.url_button)
                binding.locationEditText.setText(source.url)
            }
            SourceType.FILE -> {
                binding.typeButtonGroup.check(R.id.file_button)
                binding.fileLocationTextView.text = source.url
                binding.fileLocationTextView.visibility = VISIBLE
                binding.urlTextInputLayout.visibility = INVISIBLE
            }
            SourceType.UNSUPPORTED -> Unit
        }
        binding.redirectedHostsCheckbox.isChecked = source.isRedirectEnabled
        if (source.isAllowEnabled) {
            setHidden(binding.redirectedHostsCheckbox)
            setHidden(binding.redirectedHostsWarningTextView)
        } else {
            setShown(binding.redirectedHostsCheckbox)
            setShown(binding.redirectedHostsWarningTextView)
        }
    }

    private fun bindLocation() {
        binding.typeButtonGroup.addOnButtonCheckedListener { group, checkedId, isChecked ->
            if (restoringState) return@addOnButtonCheckedListener
            // Keep one type checked without clearing the other draft.
            if (group.checkedButtonId == View.NO_ID) {
                group.check(checkedId)
                return@addOnButtonCheckedListener
            }
            if (isChecked) {
                val isFile = checkedId == R.id.file_button
                binding.locationEditText.isEnabled = !isFile
                if (isFile) openDocument()
                binding.urlTextInputLayout.visibility = if (isFile) INVISIBLE else VISIBLE
                binding.fileLocationTextView.visibility = if (isFile) VISIBLE else INVISIBLE
            }
        }
        binding.fileLocationTextView.setOnClickListener { openDocument() }
    }

    private fun bindFormats() {
        binding.blockFormatButton.addOnCheckedChangeListener { _, isChecked ->
            if (restoringState) return@addOnCheckedChangeListener
            if (isChecked) {
                showView(binding.redirectedHostsCheckbox)
                showView(binding.redirectedHostsWarningTextView)
            } else {
                hideView(binding.redirectedHostsCheckbox)
                hideView(binding.redirectedHostsWarningTextView)
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.source_edit_menu, menu)
        menu.findItem(R.id.delete_action).isVisible = editing
        menu.findItem(R.id.auto_update_action).isVisible = editing
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val ready = !mViewModel.isMutationBlocked && (!editing || edited != null)
        menu.findItem(R.id.apply_action).isEnabled = ready
        menu.findItem(R.id.delete_action).isEnabled = ready
        menu.findItem(R.id.auto_update_action).isEnabled = ready
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val id = item.itemId
        if (id != R.id.apply_action && id != R.id.delete_action && id != R.id.auto_update_action) {
            return false
        }
        val current = edited
        if (mViewModel.isMutationBlocked || (editing && current == null)) return true
        when (id) {
            R.id.delete_action -> confirmDeleteSource()
            R.id.apply_action -> {
                val source = validate() ?: return true
                mViewModel.saveSource(if (editing) checkNotNull(current).id else -1, source, filePicked)
            }
            R.id.auto_update_action -> {
                if (!editing) return false
                val source = validate() ?: return true
                val savedUrl = checkNotNull(current).url
                if (savedUrl != source.url) {
                    locationField().error = getString(R.string.source_edit_schedule_save_first)
                    return true
                }
                promptAutoUpdateSchedule(savedUrl)
            }
        }
        return true
    }

    private fun confirmDeleteSource() {
        val source = edited ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.source_edit_delete_confirm_title)
            .setMessage(getString(R.string.source_edit_delete_confirm_message, source.label))
            .setNegativeButton(R.string.button_cancel, null)
            .setPositiveButton(R.string.source_edit_delete_confirm_action) { _, _ ->
                mViewModel.deleteSource(source.id)
            }
            .show()
    }

    private fun locationField(): TextView =
        if (binding.typeButtonGroup.checkedButtonId == R.id.url_button) {
            binding.locationEditText
        } else {
            binding.fileLocationTextView
        }

    private fun renderMutationStatus(status: SourceEditViewModel.Status) {
        if (isFinishing || isDestroyed) return
        renderFormState()
        invalidateOptionsMenu()
        if (status == SourceEditViewModel.Status.SYNC_FAILED) {
            if (syncRetry?.isShowing != true) {
                syncRetry = AlertDialog.Builder(this)
                    .setMessage(status.mError)
                    .setPositiveButton(R.string.lists_state_retry) { _, _ -> mViewModel.retrySync() }
                    .setNegativeButton(R.string.button_close) { _, _ -> finish() }
                    .setOnCancelListener { finish() }
                    .show()
            }
            return
        }
        syncRetry?.dismiss()
        syncRetry = null
        if (status == SourceEditViewModel.Status.SUCCEEDED) {
            finish()
            return
        }
        if (status != SourceEditViewModel.Status.IDLE) {
            binding.locationEditText.error = null
            binding.fileLocationTextView.error = null
        }
        if (status.mError != 0) locationField().error = getString(status.mError)
    }

    private fun promptAutoUpdateSchedule(url: String) {
        val scheduleOptions = arrayOf(
            getString(R.string.filter_set_schedule_off),
            getString(R.string.filter_set_schedule_daily),
            getString(R.string.filter_set_schedule_weekly),
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.source_edit_auto_update)
            .setItems(scheduleOptions) { _, which ->
                when (which) {
                    SCHEDULE_OFF -> {
                        SourceScheduleStore.save(this, url, SCHEDULE_OFF, 1, 3, 0)
                        FilterSetUpdateService.syncPreferences(this)
                    }
                    SCHEDULE_DAILY -> pickTime { hour, minute ->
                        SourceScheduleStore.save(this, url, SCHEDULE_DAILY, 1, hour, minute)
                        FilterSetUpdateService.syncPreferences(this)
                    }
                    else -> pickDayOfWeek { day ->
                        pickTime { hour, minute ->
                            SourceScheduleStore.save(this, url, SCHEDULE_WEEKLY, day, hour, minute)
                            FilterSetUpdateService.syncPreferences(this)
                        }
                    }
                }
            }
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun interface TimePicked {
        fun onPicked(hour24: Int, minute: Int)
    }

    private fun pickTime(picked: TimePicked) {
        val now = Calendar.getInstance()
        TimePickerDialog(
            this,
            { _, hour, minute -> picked.onPicked(hour, minute) },
            now.get(Calendar.HOUR_OF_DAY),
            now.get(Calendar.MINUTE),
            DateFormat.is24HourFormat(this),
        ).show()
    }

    private fun interface DayPicked {
        fun onPicked(isoDay: Int)
    }

    private fun pickDayOfWeek(picked: DayPicked) {
        AlertDialog.Builder(this)
            .setTitle(R.string.filter_set_schedule_pick_day)
            .setItems(getWeekdayLabels()) { _, which -> picked.onPicked(which + 1) }
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun getWeekdayLabels(): Array<String> =
        Array(DayOfWeek.values().size) { index ->
            DayOfWeek.of(index + 1).getDisplayName(TextStyle.FULL, Locale.getDefault())
        }

    private fun validate(): HostsSource? {
        var label = checkNotNull(binding.labelEditText.text).toString().trim { it <= ' ' }
        val url: String
        if (binding.typeButtonGroup.checkedButtonId == R.id.url_button) {
            url = checkNotNull(binding.locationEditText.text).toString().trim { it <= ' ' }
            if (url.isEmpty()) {
                binding.locationEditText.error = getString(R.string.source_edit_url_location_required)
                return null
            }
            if (' ' in url || !SourceHttpPolicy.isRemoteUrl(url)) {
                binding.locationEditText.error = getString(R.string.source_edit_location_invalid)
                return null
            }
        } else {
            url = binding.fileLocationTextView.text.toString()
            if (!HostsSource.isValidUrl(url)) {
                binding.fileLocationTextView.error = getString(R.string.source_edit_location_invalid)
                return null
            }
        }
        if (label.isEmpty()) {
            label = Uri.parse(url).host?.takeIf { it.isNotEmpty() } ?: url
        }
        val source = HostsSource()
        source.label = label
        source.url = url
        val allowFormat = binding.allowFormatButton.isChecked
        source.isAllowEnabled = allowFormat
        source.isRedirectEnabled = !allowFormat && binding.redirectedHostsCheckbox.isChecked
        val current = edited
        // A typed replacement is a custom source, not the directory subscription we opened.
        if (!editing && initialFilterListId > 0 && url == initialFilterListSelectedUrl) {
            FilterListsSourceMetadata.apply(
                source, initialFilterListId, initialFilterListName, initialFilterListSyntaxIds,
                initialFilterListTagIds, initialFilterListLanguageIds, url,
            )
        } else if (editing && current != null &&
            DirectoryRemoval.hasConsistentProvenance(current) && url == current.url) {
            FilterListsSourceMetadata.copy(current, source)
        }
        return source
    }

    private fun openDocument() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(ANY_MIME_TYPE)
        try {
            startActivityLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            binding.fileLocationTextView.error = getString(R.string.pref_picker_unavailable)
        } catch (_: SecurityException) {
            binding.fileLocationTextView.error = getString(R.string.pref_picker_unavailable)
        }
    }

    companion object {
        /** The source identifier extra. */
        const val SOURCE_ID = "sourceId"

        /** Optional extras to prefill fields when adding a new source. */
        const val EXTRA_INITIAL_LABEL = "initialLabel"
        const val EXTRA_INITIAL_URL = "initialUrl"
        const val EXTRA_INITIAL_ALLOW = "initialAllow"
        const val EXTRA_INITIAL_REDIRECT = "initialRedirect"
        const val EXTRA_FILTER_LIST_ID = "filterListId"
        const val EXTRA_FILTER_LIST_NAME = "filterListName"
        const val EXTRA_FILTER_LIST_SYNTAX_IDS = "filterListSyntaxIds"
        const val EXTRA_FILTER_LIST_TAG_IDS = "filterListTagIds"
        const val EXTRA_FILTER_LIST_LANGUAGE_IDS = "filterListLanguageIds"
        const val EXTRA_FILTER_LIST_SELECTED_URL = "filterListSelectedUrl"

        private const val ANY_MIME_TYPE = "*/*"
        private const val STATE_DRAFT = "sourceDraft"
        private const val SCHEDULE_OFF = 0
        private const val SCHEDULE_DAILY = 1
        private const val SCHEDULE_WEEKLY = 2
    }
}
