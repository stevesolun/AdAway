package org.adaway.ui.hosts

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.helper.ThemeHelper
import org.adaway.ui.source.SourceScheduleStore
import org.adaway.util.AppExecutors
import org.adaway.util.Constants.PREFS_SOURCE_SCHEDULES
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/** View and edit global, per-filter-set and per-source schedules. */
open class SchedulesActivity : AppCompatActivity() {
    private lateinit var globalStatus: TextView
    private lateinit var filterSetSummary: TextView
    private lateinit var sourceSummary: TextView
    private var mScreenGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        setContentView(R.layout.schedules_activity)
        supportActionBar?.apply {
            setTitle(R.string.menu_manage_schedules)
            setDisplayHomeAsUpEnabled(true)
        }

        globalStatus = checkNotNull(findViewById(R.id.globalStatus))
        filterSetSummary = checkNotNull(findViewById(R.id.filterSetSchedulesSummary))
        sourceSummary = checkNotNull(findViewById(R.id.sourceSchedulesSummary))

        checkNotNull(findViewById<MaterialButton>(R.id.globalEditButton))
            .setOnClickListener { editGlobalSchedule() }
        checkNotNull(findViewById<MaterialButton>(R.id.editFilterSetSchedulesButton))
            .setOnClickListener { editFilterSetSchedules() }
        checkNotNull(findViewById<MaterialButton>(R.id.editSourceSchedulesButton))
            .setOnClickListener { editSourceSchedules() }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onResume() {
        super.onResume()
        refreshSummary()
    }

    override fun onPause() {
        // Work queued for a screen being left must not reopen its picker on return.
        mScreenGeneration++
        super.onPause()
    }

    private fun canDeliverResult(generation: Int): Boolean =
        generation == mScreenGeneration && !isFinishing && !isDestroyed &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun refreshSummary() {
        val type = FilterSetStore.getGlobalSchedule(this)
        globalStatus.text = if (!FilterSetStore.isGlobalScheduleEnabled(this) || type == FilterSetStore.SCHEDULE_OFF) {
            getString(R.string.schedule_off)
        } else {
            val time = formatTime(FilterSetStore.getGlobalHour(this), FilterSetStore.getGlobalMinute(this))
            if (type == FilterSetStore.SCHEDULE_DAILY) {
                getString(R.string.schedule_daily_at, time)
            } else {
                getString(R.string.schedule_weekly_at, dayName(FilterSetStore.getGlobalWeekdayIso(this)), time)
            }
        }

        val scheduledSets = FilterSetStore.getSetNames(this).count {
            FilterSetStore.getSchedule(this, it) != FilterSetStore.SCHEDULE_OFF
        }
        filterSetSummary.text = if (scheduledSets == 0) {
            getString(R.string.schedule_off)
        } else {
            resources.getQuantityString(R.plurals.schedule_filter_sets_count, scheduledSets, scheduledSets)
        }

        val appContext = applicationContext
        val generation = mScreenGeneration
        val executors = AppExecutors.getInstance()
        executors.diskIO().execute {
            val prefs = appContext.getSharedPreferences(PREFS_SOURCE_SCHEDULES, MODE_PRIVATE)
            val dao = AppDatabase.getInstance(appContext).hostsSourceDao()
            val scheduledSources = dao.getAll().count {
                it.getId() != HostsSource.USER_SOURCE_ID &&
                    prefs.getInt(KEY_SCHEDULE_PREFIX + it.getUrl(), SCHEDULE_OFF) != SCHEDULE_OFF
            }
            executors.mainThread().execute deliver@{
                if (!canDeliverResult(generation)) return@deliver
                sourceSummary.text = if (scheduledSources == 0) {
                    getString(R.string.schedule_off)
                } else {
                    resources.getQuantityString(R.plurals.schedule_sources_count, scheduledSources, scheduledSources)
                }
            }
        }
    }

    private fun editGlobalSchedule() {
        val picker = SchedulePicker(
            FilterSetStore.getGlobalSchedule(this), FilterSetStore.getGlobalWeekdayIso(this),
            FilterSetStore.getGlobalHour(this), FilterSetStore.getGlobalMinute(this),
        )
        picker.show(
            this, getString(R.string.schedule_global_title), R.string.schedule_off,
            FilterSetStore.isGlobalScheduleEnabled(this),
        ) { cadence, day, hour, minute, _ ->
            FilterSetStore.setGlobalSchedule(this, cadence, day, hour, minute)
            FilterSetUpdateService.syncPreferences(this)
            refreshSummary()
        }
    }

    private fun editFilterSetSchedules() {
        val names = FilterSetStore.getSetNames(this).toTypedArray()
        if (names.isEmpty()) {
            AlertDialog.Builder(this)
                .setMessage(R.string.filter_set_none)
                .setPositiveButton(R.string.button_close, null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.menu_schedule_filter_set)
            .setItems(names) { _, which -> promptScheduleForSet(names[which]) }
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun promptScheduleForSet(name: String) {
        SchedulePicker.forSet(this, name).show(
            this, name, R.string.filter_set_schedule_off, true,
        ) { cadence, day, hour, minute, _ ->
            if (cadence == SCHEDULE_OFF) {
                FilterSetStore.setSchedule(this, name, cadence)
            } else {
                FilterSetStore.setSchedule(this, name, cadence, day, hour, minute)
            }
            FilterSetUpdateService.syncPreferences(this)
            refreshSummary()
        }
    }

    private fun editSourceSchedules() {
        val appContext = applicationContext
        val generation = mScreenGeneration
        val executors = AppExecutors.getInstance()
        executors.diskIO().execute {
            val dao = AppDatabase.getInstance(appContext).hostsSourceDao()
            val pickable = dao.getAll().filter { it.getId() != HostsSource.USER_SOURCE_ID }
            if (pickable.isEmpty()) return@execute
            val labels = Array(pickable.size) { pickable[it].getLabel() }

            executors.mainThread().execute deliver@{
                if (!canDeliverResult(generation)) return@deliver
                AlertDialog.Builder(this)
                    .setTitle(R.string.source_edit_auto_update)
                    .setItems(labels) { _, which -> promptScheduleForUrl(pickable[which].getUrl()) }
                    .setNegativeButton(R.string.button_cancel, null)
                    .show()
            }
        }
    }

    private fun promptScheduleForUrl(url: String) {
        val prefs = getSharedPreferences(PREFS_SOURCE_SCHEDULES, MODE_PRIVATE)
        val picker = SchedulePicker(
            prefs.getInt(KEY_SCHEDULE_PREFIX + url, SCHEDULE_OFF),
            prefs.getInt(KEY_WEEKDAY_PREFIX + url, 1),
            prefs.getInt(KEY_HOUR_PREFIX + url, 3),
            prefs.getInt(KEY_MINUTE_PREFIX + url, 0),
        )
        picker.show(this, url, R.string.filter_set_schedule_off, true) { cadence, day, hour, minute, _ ->
            SourceScheduleStore.save(this, url, cadence, day, hour, minute)
            FilterSetUpdateService.syncPreferences(this)
            refreshSummary()
        }
    }

    private fun dayName(iso: Int): String =
        DayOfWeek.of(iso.coerceIn(1, 7)).getDisplayName(TextStyle.FULL, Locale.getDefault())

    private fun formatTime(hour24: Int, minute: Int): String =
        String.format(Locale.ROOT, "%02d:%02d", hour24, minute)

    private companion object {
        private const val KEY_SCHEDULE_PREFIX = "schedule_url_"
        private const val KEY_HOUR_PREFIX = "hour_url_"
        private const val KEY_MINUTE_PREFIX = "minute_url_"
        private const val KEY_WEEKDAY_PREFIX = "weekday_url_"
        private const val SCHEDULE_OFF = 0
    }
}
