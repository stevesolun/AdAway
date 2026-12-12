package org.adaway.ui.hosts

import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import org.adaway.R
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/** The values shown by one edit; the store is only called after the final choice. */
@JvmRecord
data class SchedulePicker(val cadence: Int, val weekday: Int, val hour: Int, val minute: Int) {
    fun interface OnChange {
        fun save(cadence: Int, weekday: Int, hour: Int, minute: Int, label: CharSequence)
    }

    fun show(context: Context, title: CharSequence, @StringRes offLabel: Int, enabled: Boolean, change: OnChange) {
        val choices = arrayOf(
            context.getString(offLabel),
            context.getString(R.string.filter_set_schedule_daily),
            context.getString(R.string.filter_set_schedule_weekly),
        )
        val checked = if (enabled) cadence else FilterSetStore.SCHEDULE_OFF
        AlertDialog.Builder(context)
            .setTitle(title)
            .setSingleChoiceItems(choices, checked) { dialog, next ->
                dialog.dismiss()
                when (next) {
                    FilterSetStore.SCHEDULE_OFF -> {
                        if (checked != next) change.save(next, 1, 3, 0, choices[next])
                    }
                    FilterSetStore.SCHEDULE_DAILY ->
                        pickTime(context, checked, next, weekday, choices[next], change)
                    else -> {
                        val days = Array(7) { index ->
                            DayOfWeek.of(index + 1).getDisplayName(TextStyle.FULL, Locale.getDefault())
                        }
                        val selectedDay = if (cadence == FilterSetStore.SCHEDULE_WEEKLY) weekday - 1 else -1
                        AlertDialog.Builder(context)
                            .setTitle(R.string.filter_set_schedule_pick_day)
                            .setSingleChoiceItems(days, selectedDay) { dayDialog, day ->
                                dayDialog.dismiss()
                                pickTime(context, checked, next, day + 1, choices[next], change)
                            }
                            .setNegativeButton(R.string.button_cancel, null)
                            .show()
                    }
                }
            }
            .setNegativeButton(R.string.button_cancel, null)
            .show()
    }

    private fun pickTime(context: Context, checked: Int, next: Int, day: Int, label: String, change: OnChange) {
        val scheduled = cadence == FilterSetStore.SCHEDULE_DAILY || cadence == FilterSetStore.SCHEDULE_WEEKLY
        val now = LocalTime.now()
        TimePickerDialog(
            context,
            { _, h, m ->
                // An unchanged confirmation must not reset global or per-source last-run clocks.
                if (checked != next || day != weekday || h != hour || m != minute) {
                    change.save(next, day, h, m, label)
                }
            },
            if (scheduled) hour else now.hour,
            if (scheduled) minute else now.minute,
            DateFormat.is24HourFormat(context),
        ).show()
    }

    companion object {
        @JvmStatic
        fun forSet(context: Context, name: String): SchedulePicker = SchedulePicker(
            FilterSetStore.getSchedule(context, name),
            FilterSetStore.getScheduleWeekdayIso(context, name),
            FilterSetStore.getScheduleHour(context, name),
            FilterSetStore.getScheduleMinute(context, name),
        )

        @JvmStatic
        fun unsaved(): SchedulePicker = SchedulePicker(-1, 1, 3, 0)
    }
}
