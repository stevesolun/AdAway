package org.adaway.ui.source

import android.app.backup.BackupManager
import android.content.Context
import android.content.SharedPreferences
import org.adaway.ui.hosts.FilterSetStore.SCHEDULE_OFF
import org.adaway.ui.hosts.FilterSetStore.SCHEDULE_WEEKLY
import org.adaway.ui.hosts.FilterSetStore.ScheduleSnapshot
import org.adaway.util.Constants.PREFS_SOURCE_SCHEDULES
import java.util.UUID

/** User edits to URL schedules, shared by the source editor and schedule manager. */
object SourceScheduleStore {
    internal const val KEY_SCHEDULE_PREFIX = "schedule_url_"
    internal const val KEY_LAST_RUN_PREFIX = "last_run_url_"
    internal const val KEY_HOUR_PREFIX = "hour_url_"
    internal const val KEY_MINUTE_PREFIX = "minute_url_"
    internal const val KEY_WEEKDAY_PREFIX = "weekday_url_"
    private const val KEY_EDIT_TOKEN_PREFIX = "edit_token_url_"

    @JvmStatic
    @Synchronized
    fun save(context: Context, url: String, schedule: Int, weekday: Int, hour: Int, minute: Int) {
        val prefs = context.getSharedPreferences(PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE)
        val day = weekday.coerceIn(1, 7)
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val changed = prefs.getInt(KEY_SCHEDULE_PREFIX + url, SCHEDULE_OFF) != schedule ||
            (schedule == SCHEDULE_WEEKLY && prefs.getInt(KEY_WEEKDAY_PREFIX + url, 1) != day) ||
            (schedule != SCHEDULE_OFF && (prefs.getInt(KEY_HOUR_PREFIX + url, 3) != h ||
                prefs.getInt(KEY_MINUTE_PREFIX + url, 0) != m))
        if (!changed) {
            // The editor records an explicit Off even when this URL had no schedule.
            if (!prefs.contains(KEY_SCHEDULE_PREFIX + url)) {
                prefs.edit().putInt(KEY_SCHEDULE_PREFIX + url, SCHEDULE_OFF).apply()
            }
            return
        }
        val edit = prefs.edit()
            .putInt(KEY_SCHEDULE_PREFIX + url, schedule)
            .putInt(KEY_WEEKDAY_PREFIX + url, day)
            .putInt(KEY_HOUR_PREFIX + url, h)
            .putInt(KEY_MINUTE_PREFIX + url, m)
            .remove(KEY_LAST_RUN_PREFIX + url)
        // Only active schedules need identity. A fresh token distinguishes even a delete/re-add.
        if (schedule == SCHEDULE_OFF) {
            edit.remove(KEY_EDIT_TOKEN_PREFIX + url)
        } else {
            edit.putString(KEY_EDIT_TOKEN_PREFIX + url, UUID.randomUUID().toString())
        }
        edit.apply()
        BackupManager(context).dataChanged()
    }

    @JvmStatic
    private fun snapshot(prefs: SharedPreferences, url: String): ScheduleSnapshot? {
        val cadence = prefs.getInt(KEY_SCHEDULE_PREFIX + url, SCHEDULE_OFF)
        if (cadence == SCHEDULE_OFF) return null
        return ScheduleSnapshot(
            cadence,
            prefs.getInt(KEY_WEEKDAY_PREFIX + url, 1),
            prefs.getInt(KEY_HOUR_PREFIX + url, 3),
            prefs.getInt(KEY_MINUTE_PREFIX + url, 0),
            prefs.getLong(KEY_LAST_RUN_PREFIX + url, 0L),
        )
    }

    @JvmRecord
    data class DueSchedule(val url: String, val schedule: ScheduleSnapshot, val editToken: String?) {
        // Keep explicit Java record accessor calls available to Kotlin callers as well.
        @JvmSynthetic @JvmName("urlCompat")
        fun url() = url

        @JvmSynthetic @JvmName("scheduleCompat")
        fun schedule() = schedule

        @JvmSynthetic @JvmName("editTokenCompat")
        fun editToken() = editToken
    }

    @JvmStatic
    @Synchronized
    fun due(context: Context, url: String, now: Long): DueSchedule? {
        val prefs = context.getSharedPreferences(PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE)
        val run = snapshot(prefs, url) ?: return null
        if (!run.isDue(now)) return null
        // Legacy schedules have no token until their first effective edit.
        return DueSchedule(url, run, prefs.getString(KEY_EDIT_TOKEN_PREFIX + url, null))
    }

    @JvmStatic
    @Synchronized
    fun complete(context: Context, run: DueSchedule, now: Long) {
        val prefs = context.getSharedPreferences(PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE)
        val url = run.url
        if (run.schedule == snapshot(prefs, url) &&
            run.editToken == prefs.getString(KEY_EDIT_TOKEN_PREFIX + url, null)
        ) {
            prefs.edit().putLong(KEY_LAST_RUN_PREFIX + url, now).apply()
        }
    }

    @JvmStatic
    @JvmName("clear")
    @Synchronized
    internal fun clear(context: Context, url: String) {
        val prefs = context.getSharedPreferences(PREFS_SOURCE_SCHEDULES, Context.MODE_PRIVATE)
        val scheduled = prefs.getInt(KEY_SCHEDULE_PREFIX + url, SCHEDULE_OFF) != SCHEDULE_OFF
        prefs.edit()
            .remove(KEY_SCHEDULE_PREFIX + url)
            .remove(KEY_WEEKDAY_PREFIX + url)
            .remove(KEY_HOUR_PREFIX + url)
            .remove(KEY_MINUTE_PREFIX + url)
            .remove(KEY_LAST_RUN_PREFIX + url)
            .remove(KEY_EDIT_TOKEN_PREFIX + url)
            .apply()
        if (scheduled) BackupManager(context).dataChanged()
    }
}
