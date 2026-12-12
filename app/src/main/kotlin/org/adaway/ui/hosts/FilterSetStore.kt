package org.adaway.ui.hosts

import android.app.backup.BackupManager
import android.content.Context
import android.content.SharedPreferences
import org.adaway.R
import org.adaway.util.Constants.PREFS_FILTER_SETS
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Collections
import java.util.Locale
import java.util.UUID

/** Stores filter sets by URL, the unique key for a source in the database. */
object FilterSetStore {
    private const val KEY_SET_NAMES = "names"
    private const val KEY_SET_PREFIX = "set_"
    private const val KEY_SET_IDS = "ids"
    private const val KEY_SET_DISPLAY_PREFIX = "display_"
    private const val KEY_SET_CANONICAL_PREFIX = "canonical_"
    private const val KEY_SET_ID_PREFIX = "set_id_"
    private const val KEY_SCHEDULE_PREFIX = "schedule_"
    private const val KEY_LAST_RUN_PREFIX = "last_run_"
    private const val KEY_SCHEDULE_HOUR_PREFIX = "schedule_hour_"
    private const val KEY_SCHEDULE_MINUTE_PREFIX = "schedule_minute_"
    private const val KEY_SCHEDULE_WEEKDAY_PREFIX = "schedule_weekday_"
    private const val KEY_SCHEDULE_ID_PREFIX = "schedule_id_"
    private const val KEY_LAST_RUN_ID_PREFIX = "last_run_id_"
    private const val KEY_SCHEDULE_HOUR_ID_PREFIX = "schedule_hour_id_"
    private const val KEY_SCHEDULE_MINUTE_ID_PREFIX = "schedule_minute_id_"
    private const val KEY_SCHEDULE_WEEKDAY_ID_PREFIX = "schedule_weekday_id_"
    private const val KEY_ACTIVE_PROFILE = "active_profile"
    private const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"

    const val PROFILE_SAFE = "safe"
    const val PROFILE_BALANCED = "balanced"
    const val PROFILE_AGGRESSIVE = "aggressive"
    const val PROFILE_CUSTOM = "custom"

    // Global schedule (update all enabled sources)
    private const val KEY_GLOBAL_ENABLED = "global_enabled"
    private const val KEY_GLOBAL_SCHEDULE = "global_schedule"
    private const val KEY_GLOBAL_WEEKDAY = "global_weekday"
    private const val KEY_GLOBAL_HOUR = "global_hour"
    private const val KEY_GLOBAL_MINUTE = "global_minute"
    private const val KEY_GLOBAL_LAST_RUN = "global_last_run"

    const val SCHEDULE_OFF = 0
    const val SCHEDULE_DAILY = 1
    const val SCHEDULE_WEEKLY = 2

    enum class SetNameValidation {
        OK,
        EMPTY,
        RESERVED,
        DUPLICATE,
    }

    private fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_FILTER_SETS, Context.MODE_PRIVATE)

    /** Enable daily updates at 03:00 by default, starting with the next slot. */
    @JvmStatic
    @Synchronized
    fun ensureGlobalDefaults(context: Context) {
        val prefs = preferences(context)
        if (!prefs.contains(KEY_GLOBAL_ENABLED)) {
            val now = System.currentTimeMillis()
            prefs.edit()
                .putBoolean(KEY_GLOBAL_ENABLED, true)
                .putInt(KEY_GLOBAL_SCHEDULE, SCHEDULE_DAILY)
                .putInt(KEY_GLOBAL_WEEKDAY, 1)
                .putInt(KEY_GLOBAL_HOUR, 3)
                .putInt(KEY_GLOBAL_MINUTE, 0)
                .putLong(KEY_GLOBAL_LAST_RUN, now)
                .apply()
        }
    }

    @JvmStatic
    fun isGlobalScheduleEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_GLOBAL_ENABLED, true)

    @JvmStatic
    @Synchronized
    fun setGlobalEnabled(context: Context, enabled: Boolean) {
        val prefs = preferences(context)
        if (enabled == isGlobalScheduleEnabled(context)) return
        prefs.edit().putBoolean(KEY_GLOBAL_ENABLED, enabled).apply()
        BackupManager(context).dataChanged()
    }

    @JvmStatic
    fun getGlobalSchedule(context: Context): Int =
        preferences(context).getInt(KEY_GLOBAL_SCHEDULE, SCHEDULE_DAILY)

    @JvmStatic
    fun getGlobalWeekdayIso(context: Context): Int = preferences(context).getInt(KEY_GLOBAL_WEEKDAY, 1)

    @JvmStatic
    fun getGlobalHour(context: Context): Int = preferences(context).getInt(KEY_GLOBAL_HOUR, 3)

    @JvmStatic
    fun getGlobalMinute(context: Context): Int = preferences(context).getInt(KEY_GLOBAL_MINUTE, 0)

    @JvmStatic
    fun getGlobalLastRun(context: Context): Long = preferences(context).getLong(KEY_GLOBAL_LAST_RUN, 0L)

    @JvmStatic
    @Synchronized
    fun setGlobalLastRun(context: Context, epochMs: Long) {
        preferences(context).edit().putLong(KEY_GLOBAL_LAST_RUN, epochMs).apply()
    }

    @JvmStatic
    @Synchronized
    fun setGlobalSchedule(context: Context, schedule: Int, weekdayIso: Int, hour24: Int, minute: Int) {
        val prefs = preferences(context)
        val weekday = weekdayIso.coerceIn(1, 7)
        val hour = hour24.coerceIn(0, 23)
        val minutes = minute.coerceIn(0, 59)
        if (isGlobalScheduleEnabled(context) == (schedule != SCHEDULE_OFF) &&
            getGlobalSchedule(context) == schedule &&
            (schedule != SCHEDULE_WEEKLY || getGlobalWeekdayIso(context) == weekday) &&
            (schedule == SCHEDULE_OFF || (getGlobalHour(context) == hour && getGlobalMinute(context) == minutes))
        ) {
            return
        }

        val editor = prefs.edit()
            .putBoolean(KEY_GLOBAL_ENABLED, schedule != SCHEDULE_OFF)
            .putInt(KEY_GLOBAL_SCHEDULE, schedule)
            .putInt(KEY_GLOBAL_WEEKDAY, weekday)
            .putInt(KEY_GLOBAL_HOUR, hour)
            .putInt(KEY_GLOBAL_MINUTE, minutes)
        if (schedule == SCHEDULE_OFF) {
            editor.remove(KEY_GLOBAL_LAST_RUN)
        } else {
            editor.putLong(KEY_GLOBAL_LAST_RUN, System.currentTimeMillis())
        }
        editor.apply()
        BackupManager(context).dataChanged()
    }

    @JvmStatic
    fun getSetNames(context: Context): Set<String> {
        val prefs = preferences(context)
        migrateLegacySets(prefs)
        return getSetIds(prefs).mapNotNullTo(HashSet()) { getProfileDisplayName(prefs, it) }
    }

    @JvmStatic
    @Synchronized
    fun saveSet(context: Context, name: String, urls: Set<String>) {
        val prefs = preferences(context)
        val id = resolveOrCreateSetId(prefs, normalizeActiveProfile(name))
        val key = profileValueKey(KEY_SET_ID_PREFIX, id)
        if (urls == prefs.getStringSet(key, null)) return
        prefs.edit().putStringSet(key, HashSet(urls)).apply()
        BackupManager(context).dataChanged()
    }

    /** Save a confirmed selection and its schedule together without changing active identity. */
    @JvmStatic
    @JvmName("saveScheduledSet")
    @Synchronized
    internal fun saveScheduledSet(
        context: Context,
        name: String,
        urls: Set<String>,
        schedule: Int,
        weekdayIso: Int,
        hour24: Int,
        minute: Int,
    ) {
        val prefs = preferences(context)
        val displayName = normalizeActiveProfile(name)
        val existingId = resolveSetId(prefs, displayName)
        if (existingId != null && displayName == getProfileDisplayName(prefs, existingId) &&
            urls == prefs.getStringSet(profileValueKey(KEY_SET_ID_PREFIX, existingId), null) &&
            sameSetSchedule(context, name, schedule, weekdayIso, hour24, minute)
        ) {
            return
        }
        val ids = getSetIds(prefs)
        val id = existingId ?: newUniqueOpaqueProfileId(ids, displayName)
        val editor = prefs.edit()
        putProfileMetadata(prefs, editor, ids, id, displayName)
        editor.putStringSet(KEY_SET_IDS, ids)
            .putStringSet(profileValueKey(KEY_SET_ID_PREFIX, id), HashSet(urls))
        putSchedule(editor, id, schedule, weekdayIso, hour24, minute)
        editor.apply()
        BackupManager(context).dataChanged()
    }

    @JvmStatic
    @Synchronized
    fun renameSet(context: Context, oldName: String, newName: String): Boolean {
        val prefs = preferences(context)
        val id = resolveSetId(prefs, oldName) ?: return false
        if (isReservedProfileId(id)) return false
        val displayName = normalizeActiveProfile(newName)
        if (isReservedSetName(displayName)) return false
        val canonicalName = canonicalSetName(displayName)
        val existingId = prefs.getString(KEY_SET_CANONICAL_PREFIX + canonicalName, null)
        if (existingId != null && existingId != id) return false

        val oldDisplayName = getProfileDisplayName(prefs, id) ?: normalizeActiveProfile(oldName)
        if (oldDisplayName == displayName) return true
        val editor = prefs.edit()
            .putString(KEY_SET_DISPLAY_PREFIX + id, displayName)
            .remove(KEY_SET_CANONICAL_PREFIX + canonicalSetName(oldDisplayName))
            .putString(KEY_SET_CANONICAL_PREFIX + canonicalName, id)
        if (id == prefs.getString(KEY_ACTIVE_PROFILE_ID, null)) {
            editor.putString(KEY_ACTIVE_PROFILE, displayName)
        }
        editor.apply()
        BackupManager(context).dataChanged()
        return true
    }

    @JvmStatic
    @Synchronized
    fun deleteSet(context: Context, name: String): Boolean {
        val prefs = preferences(context)
        val id = resolveSetId(prefs, name) ?: return false
        if (isReservedProfileId(id)) return false
        val displayName = getProfileDisplayName(prefs, id) ?: normalizeActiveProfile(name)
        val ids = getSetIds(prefs)
        ids.remove(id)
        val editor = prefs.edit()
            .putStringSet(KEY_SET_IDS, ids)
            .remove(KEY_SET_DISPLAY_PREFIX + id)
            .remove(KEY_SET_CANONICAL_PREFIX + canonicalSetName(displayName))
            .remove(profileValueKey(KEY_SET_ID_PREFIX, id))
            .remove(profileValueKey(KEY_SCHEDULE_ID_PREFIX, id))
            .remove(profileValueKey(KEY_LAST_RUN_ID_PREFIX, id))
            .remove(profileValueKey(KEY_SCHEDULE_HOUR_ID_PREFIX, id))
            .remove(profileValueKey(KEY_SCHEDULE_MINUTE_ID_PREFIX, id))
            .remove(profileValueKey(KEY_SCHEDULE_WEEKDAY_ID_PREFIX, id))
        if (id == prefs.getString(KEY_ACTIVE_PROFILE_ID, null)) {
            editor.putString(KEY_ACTIVE_PROFILE, PROFILE_CUSTOM)
                .putString(KEY_ACTIVE_PROFILE_ID, "profile_custom")
        }
        editor.apply()
        BackupManager(context).dataChanged()
        return true
    }

    @JvmStatic
    fun canonicalSetName(name: String?): String =
        normalizeActiveProfile(name).replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    @JvmStatic
    fun isReservedSetName(name: String?): Boolean = reservedProfileId(name) != null

    @JvmStatic
    fun hasCanonicalSetName(existingNames: Set<String>, candidateName: String?): Boolean {
        val candidate = canonicalSetName(candidateName)
        return existingNames.any { canonicalSetName(it) == candidate }
    }

    @JvmStatic
    fun validateSetName(name: String?, existingNames: Set<String>): SetNameValidation = when {
        name == null || name.trim { it <= ' ' }.isEmpty() -> SetNameValidation.EMPTY
        isReservedSetName(name) -> SetNameValidation.RESERVED
        hasCanonicalSetName(existingNames, name) -> SetNameValidation.DUPLICATE
        else -> SetNameValidation.OK
    }

    @JvmStatic
    fun hasSet(context: Context, name: String): Boolean = resolveSetId(preferences(context), name) != null

    @JvmStatic
    @JvmName("getSetIdForDisplayName")
    internal fun getSetIdForDisplayName(context: Context, name: String): String? {
        val prefs = preferences(context)
        val id = resolveSetId(prefs, name) ?: return null
        return id.takeIf { name == getProfileDisplayName(prefs, id) }
    }

    // This monitor orders preference changes only; the caller never holds it while doing Room work.
    @JvmStatic
    @JvmName("confirmedProfileError")
    @Synchronized
    internal fun confirmedProfileError(context: Context, name: String, id: String, urls: Set<String>): Int {
        if (id != getSetIdForDisplayName(context, name) || !hasSetUrls(context, name)) {
            return R.string.filter_set_missing
        }
        return if (urls == getSetUrls(context, name)) 0 else R.string.filter_set_changed_since_preview
    }

    @JvmStatic
    @JvmName("activateCommittedProfile")
    @Synchronized
    internal fun activateCommittedProfile(context: Context, id: String, urls: Set<String>) {
        val name = getProfileDisplayName(preferences(context), id)
        // Follow a late rename by ID. Deletion or changed membership means a custom selection,
        // never a name-based replacement.
        val profile = if (name != null && confirmedProfileError(context, name, id, urls) == 0) {
            name
        } else {
            PROFILE_CUSTOM
        }
        setActiveProfile(context, profile)
    }

    @JvmStatic
    fun hasSetUrls(context: Context, name: String): Boolean {
        val prefs = preferences(context)
        val id = resolveSetId(prefs, name)
        return (id != null && prefs.contains(profileValueKey(KEY_SET_ID_PREFIX, id))) ||
            prefs.contains(KEY_SET_PREFIX + normalizeActiveProfile(name))
    }

    @JvmStatic
    fun savePresetProfile(context: Context, preset: String, urls: Set<String>) {
        val profile = normalizePresetProfile(preset)
        saveSet(context, profile, urls)
        setActiveProfile(context, profile)
    }

    @JvmStatic
    fun saveCustomProfile(context: Context, urls: Set<String>) {
        saveSet(context, PROFILE_CUSTOM, urls)
        setActiveProfile(context, PROFILE_CUSTOM)
    }

    @JvmStatic
    fun markCustomProfile(context: Context) {
        setActiveProfile(context, PROFILE_CUSTOM)
    }

    @JvmStatic
    @Synchronized
    fun setActiveProfile(context: Context, profile: String) {
        val prefs = preferences(context)
        val displayName = normalizeActiveProfile(profile)
        val id = resolveSetId(prefs, displayName) ?: reservedProfileId(displayName)
        val editor = prefs.edit().putString(KEY_ACTIVE_PROFILE, displayName)
        if (id != null) {
            editor.putString(KEY_ACTIVE_PROFILE_ID, id)
        } else {
            editor.remove(KEY_ACTIVE_PROFILE_ID)
        }
        editor.apply()
    }

    @JvmStatic
    fun getActiveProfile(context: Context): String {
        val prefs = preferences(context)
        migrateLegacySets(prefs)
        val id = prefs.getString(KEY_ACTIVE_PROFILE_ID, null)
        if (id != null) {
            getProfileDisplayName(prefs, id)?.let { return it }
        }
        return normalizeActiveProfile(prefs.getString(KEY_ACTIVE_PROFILE, PROFILE_CUSTOM))
    }

    @JvmStatic
    fun reconcileActiveProfile(context: Context, enabledUrls: Set<String>): String {
        val activeProfile = getActiveProfile(context)
        if (getSetUrls(context, activeProfile) == enabledUrls) return activeProfile
        val exactProfile = findExactProfileForUrls(context, enabledUrls) ?: return activeProfile
        setActiveProfile(context, exactProfile)
        return exactProfile
    }

    @JvmStatic
    fun normalizePresetProfile(preset: String?): String =
        when (val normalized = normalizeActiveProfile(preset).lowercase(Locale.ROOT)) {
            PROFILE_SAFE, PROFILE_BALANCED, PROFILE_AGGRESSIVE -> normalized
            else -> PROFILE_CUSTOM
        }

    @JvmStatic
    fun normalizeActiveProfile(profile: String?): String {
        // Match String.trim() in the legacy preference keys, including control characters.
        val normalized = profile?.trim { it <= ' ' }?.replace(Regex("\\s+"), " ")
        return if (normalized.isNullOrEmpty()) PROFILE_CUSTOM else normalized
    }

    @JvmStatic
    fun getSetUrls(context: Context, name: String): Set<String> {
        val prefs = preferences(context)
        // resolveSetId migrates indexed legacy sets. Name-only leftovers may belong to a deleted set.
        val id = resolveSetId(prefs, name) ?: return emptySet()
        return HashSet(prefs.getStringSet(profileValueKey(KEY_SET_ID_PREFIX, id), null).orEmpty())
    }

    private fun findExactProfileForUrls(context: Context, enabledUrls: Set<String>): String? {
        val names = getSetNames(context).sortedWith(
            compareBy<String> { canonicalSetName(it) == PROFILE_CUSTOM }.thenBy { canonicalSetName(it) },
        )
        return names.firstOrNull { getSetUrls(context, it) == enabledUrls }
    }

    @JvmStatic
    @Synchronized
    fun setSchedule(context: Context, name: String, schedule: Int) {
        if (getSchedule(context, name) == schedule) return
        val prefs = preferences(context)
        val id = resolveOrCreateSetId(prefs, name)
        prefs.edit().putInt(profileValueKey(KEY_SCHEDULE_ID_PREFIX, id), schedule).apply()
        BackupManager(context).dataChanged()
    }

    private fun sameSetSchedule(
        context: Context,
        name: String,
        schedule: Int,
        weekdayIso: Int,
        hour24: Int,
        minute: Int,
    ): Boolean =
        getSchedule(context, name) == schedule &&
            (schedule != SCHEDULE_WEEKLY || getScheduleWeekdayIso(context, name) == weekdayIso.coerceIn(1, 7)) &&
            (schedule == SCHEDULE_OFF || (getScheduleHour(context, name) == hour24.coerceIn(0, 23) &&
                getScheduleMinute(context, name) == minute.coerceIn(0, 59)))

    /** Set a preferred local time and, for weekly schedules, ISO weekday 1..7 (Mon..Sun). */
    @JvmStatic
    @Synchronized
    fun setSchedule(context: Context, name: String, schedule: Int, weekdayIso: Int, hour24: Int, minute: Int) {
        if (sameSetSchedule(context, name, schedule, weekdayIso, hour24, minute)) return
        val prefs = preferences(context)
        val id = resolveOrCreateSetId(prefs, name)
        val editor = prefs.edit()
        putSchedule(editor, id, schedule, weekdayIso, hour24, minute)
        editor.apply()
        BackupManager(context).dataChanged()
    }

    private fun putSchedule(
        editor: SharedPreferences.Editor,
        id: String,
        schedule: Int,
        weekdayIso: Int,
        hour24: Int,
        minute: Int,
    ) {
        editor.putInt(profileValueKey(KEY_SCHEDULE_ID_PREFIX, id), schedule)
            .putInt(profileValueKey(KEY_SCHEDULE_WEEKDAY_ID_PREFIX, id), weekdayIso.coerceIn(1, 7))
            .putInt(profileValueKey(KEY_SCHEDULE_HOUR_ID_PREFIX, id), hour24.coerceIn(0, 23))
            .putInt(profileValueKey(KEY_SCHEDULE_MINUTE_ID_PREFIX, id), minute.coerceIn(0, 59))
    }

    @JvmStatic
    fun getSchedule(context: Context, name: String): Int =
        scheduleInt(context, name, KEY_SCHEDULE_ID_PREFIX, SCHEDULE_OFF)

    @JvmStatic
    fun getScheduleHour(context: Context, name: String): Int =
        scheduleInt(context, name, KEY_SCHEDULE_HOUR_ID_PREFIX, 3)

    @JvmStatic
    fun getScheduleMinute(context: Context, name: String): Int =
        scheduleInt(context, name, KEY_SCHEDULE_MINUTE_ID_PREFIX, 0)

    @JvmStatic
    fun getScheduleWeekdayIso(context: Context, name: String): Int =
        scheduleInt(context, name, KEY_SCHEDULE_WEEKDAY_ID_PREFIX, DayOfWeek.MONDAY.value)

    private fun scheduleInt(context: Context, name: String, idPrefix: String, default: Int): Int {
        val prefs = preferences(context)
        val id = resolveSetId(prefs, name) ?: return default
        return prefs.getInt(profileValueKey(idPrefix, id), default)
    }

    @JvmStatic
    @Synchronized
    fun setLastRun(context: Context, name: String, epochMs: Long) {
        val prefs = preferences(context)
        val id = resolveSetId(prefs, name) ?: return
        prefs.edit().putLong(profileValueKey(KEY_LAST_RUN_ID_PREFIX, id), epochMs).apply()
    }

    @JvmRecord
    data class ScheduleSnapshot(
        val cadence: Int,
        val weekday: Int,
        val hour: Int,
        val minute: Int,
        val lastRun: Long,
    ) {
        fun isDue(now: Long): Boolean = cadence != SCHEDULE_OFF &&
            (lastRun <= 0L || isDueByWallClock(now, lastRun, cadence, weekday, hour, minute))
    }

    private fun globalSnapshot(context: Context): ScheduleSnapshot = ScheduleSnapshot(
        getGlobalSchedule(context), getGlobalWeekdayIso(context),
        getGlobalHour(context), getGlobalMinute(context), getGlobalLastRun(context),
    )

    @JvmStatic
    @JvmName("dueGlobal")
    @Synchronized
    internal fun dueGlobal(context: Context, now: Long): ScheduleSnapshot? {
        ensureGlobalDefaults(context)
        if (!isGlobalScheduleEnabled(context)) return null
        val schedule = globalSnapshot(context)
        if (schedule.lastRun <= 0L) {
            setGlobalLastRun(context, now)
            return null
        }
        return schedule.takeIf { it.isDue(now) }
    }

    @JvmStatic
    @JvmName("completeGlobal")
    @Synchronized
    internal fun completeGlobal(context: Context, schedule: ScheduleSnapshot, now: Long) {
        if (isGlobalScheduleEnabled(context) && schedule == globalSnapshot(context)) {
            setGlobalLastRun(context, now)
        }
    }

    @JvmRecord
    internal data class DueSet(
        val id: String,
        val name: String,
        val urls: Set<String>,
        val schedule: ScheduleSnapshot,
    )

    private fun namedSnapshot(context: Context, name: String): ScheduleSnapshot = ScheduleSnapshot(
        getSchedule(context, name), getScheduleWeekdayIso(context, name),
        getScheduleHour(context, name), getScheduleMinute(context, name), getLastRun(context, name),
    )

    @JvmStatic
    @JvmName("dueSets")
    @Synchronized
    internal fun dueSets(context: Context, now: Long): List<DueSet> {
        val prefs = preferences(context)
        migrateLegacySets(prefs)
        val due = ArrayList<DueSet>()
        for (id in getSetIds(prefs)) {
            val name = getProfileDisplayName(prefs, id) ?: continue
            val schedule = namedSnapshot(context, name)
            if (schedule.isDue(now)) {
                due.add(DueSet(id, name, Collections.unmodifiableSet(getSetUrls(context, name)), schedule))
            }
        }
        return due
    }

    // A rename keeps the original identity. Never create a name or credit unreviewed URLs or a new slot.
    @JvmStatic
    @JvmName("completeDueSet")
    @Synchronized
    internal fun completeDueSet(context: Context, run: DueSet, startedAt: Long) {
        val prefs = preferences(context)
        val name = getProfileDisplayName(prefs, run.id) ?: return
        if (run.id != resolveSetId(prefs, name) ||
            run.schedule != namedSnapshot(context, name) ||
            run.urls != getSetUrls(context, name)
        ) {
            return
        }
        prefs.edit().putLong(profileValueKey(KEY_LAST_RUN_ID_PREFIX, run.id), startedAt).apply()
    }

    @JvmStatic
    fun getLastRun(context: Context, name: String): Long {
        val prefs = preferences(context)
        val id = resolveSetId(prefs, name) ?: return 0L
        return prefs.getLong(profileValueKey(KEY_LAST_RUN_ID_PREFIX, id), 0L)
    }

    @JvmStatic
    fun isDue(context: Context, name: String, nowMs: Long): Boolean = namedSnapshot(context, name).isDue(nowMs)

    /** Run once after the chosen local time each day, or the chosen weekday and time each week. */
    @JvmStatic
    fun isDueByWallClock(
        nowMs: Long,
        lastRunMs: Long,
        schedule: Int,
        weekdayIso: Int,
        hour24: Int,
        minute: Int,
    ): Boolean {
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val last = Instant.ofEpochMilli(lastRunMs).atZone(zone)
        val time = LocalTime.of(hour24.coerceIn(0, 23), minute.coerceIn(0, 59))
        val mostRecent = when (schedule) {
            SCHEDULE_DAILY -> {
                val candidate = LocalDateTime.of(now.toLocalDate(), time).atZone(zone)
                if (now.isBefore(candidate)) candidate.minusDays(1) else candidate
            }
            SCHEDULE_WEEKLY -> {
                val day = DayOfWeek.of(weekdayIso.coerceIn(1, 7))
                val diff = day.value - now.dayOfWeek.value
                val thisWeekTarget = now.toLocalDate().plusDays(diff.toLong())
                val candidate = LocalDateTime.of(thisWeekTarget, time).atZone(zone)
                if (now.isBefore(candidate)) candidate.minusWeeks(1) else candidate
            }
            else -> return false
        }
        return last.isBefore(mostRecent)
    }

    @JvmStatic
    @JvmName("reservedProfileId")
    internal fun reservedProfileId(name: String?): String? = when (canonicalSetName(name)) {
        PROFILE_SAFE, "safe mode" -> "profile_safe"
        PROFILE_BALANCED, "balanced mode" -> "profile_balanced"
        PROFILE_AGGRESSIVE, "aggressive mode" -> "profile_aggressive"
        PROFILE_CUSTOM, "current selection" -> "profile_custom"
        else -> null
    }

    private fun isReservedProfileId(id: String): Boolean = when (id) {
        "profile_safe", "profile_balanced", "profile_aggressive", "profile_custom" -> true
        else -> false
    }

    @JvmStatic
    @JvmName("newOpaqueProfileIdForTest")
    internal fun newOpaqueProfileIdForTest(displayName: String): String = newOpaqueProfileId(displayName)

    @JvmStatic
    @JvmName("profileValueKeyForTest")
    internal fun profileValueKeyForTest(prefix: String, id: String): String = profileValueKey(prefix, id)

    @JvmStatic
    @Synchronized
    private fun migrateLegacySets(prefs: SharedPreferences) {
        val legacyNames = prefs.getStringSet(KEY_SET_NAMES, null)
        val activeProfile = prefs.getString(KEY_ACTIVE_PROFILE, null)
        if (legacyNames.isNullOrEmpty() && activeProfile == null && !prefs.contains(KEY_ACTIVE_PROFILE_ID)) {
            return
        }

        val ids = getSetIds(prefs)
        val migratedIdsByCanonicalName = HashMap<String, String>()
        val migratedIdsByLegacyCanonicalName = HashMap<String, String>()
        val editor = prefs.edit()
        var changed = false

        if (legacyNames != null) {
            for (legacyName in legacyNames) {
                val legacyDisplayName = normalizeActiveProfile(legacyName)
                val displayName = normalizeLegacySetDisplayName(prefs, migratedIdsByCanonicalName, legacyDisplayName)
                val canonicalName = canonicalSetName(displayName)
                val id = prefs.getString(KEY_SET_CANONICAL_PREFIX + canonicalName, null)
                    ?: reservedProfileId(displayName)
                    ?: newUniqueOpaqueProfileId(ids, displayName)

                putProfileMetadata(prefs, editor, ids, id, displayName)
                migratedIdsByCanonicalName[canonicalName] = id
                migratedIdsByLegacyCanonicalName.putIfAbsent(canonicalSetName(legacyDisplayName), id)

                var legacySetUrls = prefs.getStringSet(KEY_SET_PREFIX + legacyDisplayName, null)
                if (legacySetUrls == null && legacyDisplayName != legacyName) {
                    legacySetUrls = prefs.getStringSet(KEY_SET_PREFIX + legacyName, null)
                }
                val idSetKey = profileValueKey(KEY_SET_ID_PREFIX, id)
                if (legacySetUrls != null && !prefs.contains(idSetKey)) {
                    editor.putStringSet(idSetKey, HashSet(legacySetUrls))
                }

                // Stage every available field in this edit before removing the legacy index.
                fun legacyKey(legacyPrefix: String, idKey: String): String? {
                    if (prefs.contains(idKey)) return null
                    val normalized = legacyPrefix + legacyDisplayName
                    if (prefs.contains(normalized)) return normalized
                    if (legacyDisplayName == legacyName) return null
                    return (legacyPrefix + legacyName).takeIf { prefs.contains(it) }
                }

                fun migrateLegacyInt(legacyPrefix: String, idPrefix: String, fallback: Int) {
                    val idKey = profileValueKey(idPrefix, id)
                    val key = legacyKey(legacyPrefix, idKey) ?: return
                    editor.putInt(idKey, prefs.getInt(key, fallback))
                }

                migrateLegacyInt(KEY_SCHEDULE_PREFIX, KEY_SCHEDULE_ID_PREFIX, SCHEDULE_OFF)
                migrateLegacyInt(KEY_SCHEDULE_HOUR_PREFIX, KEY_SCHEDULE_HOUR_ID_PREFIX, 3)
                migrateLegacyInt(KEY_SCHEDULE_MINUTE_PREFIX, KEY_SCHEDULE_MINUTE_ID_PREFIX, 0)
                migrateLegacyInt(KEY_SCHEDULE_WEEKDAY_PREFIX, KEY_SCHEDULE_WEEKDAY_ID_PREFIX, DayOfWeek.MONDAY.value)
                val lastRunKey = profileValueKey(KEY_LAST_RUN_ID_PREFIX, id)
                legacyKey(KEY_LAST_RUN_PREFIX, lastRunKey)?.let { key ->
                    editor.putLong(lastRunKey, prefs.getLong(key, 0L))
                }
            }
            editor.remove(KEY_SET_NAMES)
            changed = true
        }

        if (activeProfile != null && !prefs.contains(KEY_ACTIVE_PROFILE_ID)) {
            val activeCanonicalName = canonicalSetName(activeProfile)
            val id = migratedIdsByLegacyCanonicalName[activeCanonicalName]
                ?: prefs.getString(KEY_SET_CANONICAL_PREFIX + activeCanonicalName, null)
                ?: reservedProfileId(activeProfile)
            if (id != null) {
                editor.putString(KEY_ACTIVE_PROFILE_ID, id)
                changed = true
            }
        }

        if (changed) {
            editor.putStringSet(KEY_SET_IDS, ids)
            editor.apply()
        }
    }

    private fun resolveSetId(prefs: SharedPreferences, name: String?): String? {
        migrateLegacySets(prefs)
        val displayName = normalizeActiveProfile(name)
        return prefs.getString(KEY_SET_CANONICAL_PREFIX + canonicalSetName(displayName), null)
            ?: reservedProfileId(displayName)?.takeIf { it in getSetIds(prefs) }
    }

    @JvmStatic
    @Synchronized
    private fun resolveOrCreateSetId(prefs: SharedPreferences, name: String): String {
        migrateLegacySets(prefs)
        val displayName = normalizeActiveProfile(name)
        prefs.getString(KEY_SET_CANONICAL_PREFIX + canonicalSetName(displayName), null)?.let { return it }
        val ids = getSetIds(prefs)
        val id = reservedProfileId(displayName) ?: newUniqueOpaqueProfileId(ids, displayName)
        val editor = prefs.edit()
        putProfileMetadata(prefs, editor, ids, id, displayName)
        editor.putStringSet(KEY_SET_IDS, ids)
        editor.apply()
        return id
    }

    private fun getSetIds(prefs: SharedPreferences): MutableSet<String> =
        HashSet(prefs.getStringSet(KEY_SET_IDS, null).orEmpty())

    private fun getProfileDisplayName(prefs: SharedPreferences, id: String): String? =
        prefs.getString(KEY_SET_DISPLAY_PREFIX + id, null) ?: when (id) {
            "profile_safe" -> PROFILE_SAFE
            "profile_balanced" -> PROFILE_BALANCED
            "profile_aggressive" -> PROFILE_AGGRESSIVE
            "profile_custom" -> PROFILE_CUSTOM
            else -> null
        }

    private fun putProfileMetadata(
        prefs: SharedPreferences,
        editor: SharedPreferences.Editor,
        ids: MutableSet<String>,
        id: String,
        displayName: String,
    ) {
        ids.add(id)
        val displayKey = KEY_SET_DISPLAY_PREFIX + id
        if (displayName != prefs.getString(displayKey, null)) {
            editor.putString(displayKey, displayName)
        }
        val canonicalKey = KEY_SET_CANONICAL_PREFIX + canonicalSetName(displayName)
        if (id != prefs.getString(canonicalKey, null)) {
            editor.putString(canonicalKey, id)
        }
    }

    private fun normalizeLegacySetDisplayName(
        prefs: SharedPreferences,
        migratedIdsByCanonicalName: Map<String, String>,
        legacyDisplayName: String,
    ): String {
        val baseName = if (canonicalSetName(legacyDisplayName) == "current selection") {
            "Scheduled selection"
        } else {
            legacyDisplayName
        }
        var candidate = baseName
        var suffix = 2
        while (true) {
            val canonicalName = canonicalSetName(candidate)
            if (canonicalName !in migratedIdsByCanonicalName &&
                !prefs.contains(KEY_SET_CANONICAL_PREFIX + canonicalName)
            ) {
                return candidate
            }
            candidate = "$baseName (legacy $suffix)"
            suffix++
        }
    }

    private fun newUniqueOpaqueProfileId(existingIds: Set<String>, displayName: String): String {
        var id = newOpaqueProfileId(displayName)
        var suffix = 2
        while (id in existingIds) {
            id = newOpaqueProfileId("$displayName\n$suffix")
            suffix++
        }
        return id
    }

    private fun newOpaqueProfileId(displayName: String): String = "profile_" + UUID.randomUUID()

    private fun profileValueKey(prefix: String, id: String): String = prefix + id
}
