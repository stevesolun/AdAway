package org.adaway.model.source

import android.content.SharedPreferences
import androidx.lifecycle.MutableLiveData

class PendingSourceApply(private val preferences: SharedPreferences) {
    internal class FileChange(val before: String, val after: String, val revision: Long)

    internal val vpnFileImport = MutableLiveData<FileChange?>()
    private var pendingSelections = 0
    private var selectionRevision = 0L
    private var removalRevision = 0L
    private var settledSelection: String? = null

    init {
        // No writer survived process death to confirm the selection.
        if (preferences.getString(SELECTION, null) == UNCONFIRMED) {
            preferences.edit().putString(FINGERPRINT, UNCONFIRMED).remove(SELECTION).apply()
        }
    }

    @Synchronized
    fun read(): String? = preferences.getString(FINGERPRINT, null)

    /** Restoring a selection fingerprint cannot prove its rules are still installed. */
    @Synchronized
    internal fun requireSeparateApply() {
        selectionRevision++
        // Mark both the next task and the current screen's next Room delivery. An old
        // receipt for an identical selection cannot prove these new rules were installed.
        preferences.edit()
            .putString(FINGERPRINT, UNCONFIRMED)
            .putString(SELECTION, UNCONFIRMED)
            .apply()
    }

    /** Discover can remove a source before the Sources screen has ever observed the old rows. */
    @Synchronized
    internal fun recordRootRemoval(before: String, after: String) {
        val baseline = read()
        val previous = pendingRootRemoval()
        val edit = preferences.edit().putString(ROOT_REMOVAL, after)
        // Only own a new checkpoint or a chain of our own consecutive removals. A local
        // rebuild cannot acknowledge unrelated edits that still need a download.
        val selection = preferences.getString(SELECTION, null)
        val continuing = previous == before && baseline == preferences.getString(REMOVAL_BASELINE, null)
        if (pendingSelections == 0 && (selection == null || selection == previous) && (baseline == null || continuing)) {
            selectionRevision++
            removalRevision = selectionRevision
            edit.putString(FINGERPRINT, baseline ?: before)
                .putString(REMOVAL_BASELINE, baseline ?: before)
                .putString(SELECTION, after)
        } else {
            edit.remove(REMOVAL_BASELINE)
        }
        edit.apply()
    }

    @Synchronized
    internal fun pendingRootRemoval(): String? {
        val checkpoint = read() ?: return null
        val baseline = preferences.getString(REMOVAL_BASELINE, null)
        if (baseline != null && baseline != checkpoint) return null
        return preferences.getString(ROOT_REMOVAL, null)
    }

    /** Return the acknowledged baseline only when Discover owned the outstanding change. */
    @Synchronized
    internal fun confirmRootRemoval(target: String, revision: Long): String? {
        if (target != pendingRootRemoval() || revision < 0 || revision != settledSelectionRevision()) return null
        val edit = preferences.edit().remove(ROOT_REMOVAL).remove(REMOVAL_BASELINE)
        val selection = preferences.getString(SELECTION, null)
        // Another selection may already have been observed by Sources and lost its temporary guard.
        val owned = preferences.getString(REMOVAL_BASELINE, null)?.takeIf {
            revision == removalRevision && (selection == null || selection == target)
        }
        if (owned != null) edit.remove(FINGERPRINT).remove(SELECTION)
        edit.apply()
        return owned
    }

    @Synchronized
    fun beginSelection(state: SourceApplyState, running: Boolean) {
        if (pendingSelections == 0) settledSelection = preferences.getString(SELECTION, null)
        pendingSelections++
        selectionRevision++
        val checkpoint = read() ?: state.pendingCheckpoint(true, running)
        preferences.edit().putString(FINGERPRINT, checkpoint).putString(SELECTION, UNCONFIRMED).apply()
    }

    @Synchronized
    fun finishSelection(configuration: String?) {
        settledSelection = configuration ?: UNCONFIRMED
        cancelSelection()
    }

    @Synchronized
    fun cancelSelection() {
        pendingSelections--
        if (pendingSelections == 0) {
            preferences.edit().putString(SELECTION, settledSelection).apply()
        }
    }

    @Synchronized
    fun settledSelectionRevision(): Long = if (pendingSelections == 0) selectionRevision else -1L

    /** A later document edit must not replay an earlier import of the same URI. */
    @Synchronized
    internal fun beginFileChange(): Long {
        selectionRevision++
        return settledSelectionRevision()
    }

    /** Keep the guard until the caller verifies the receipt against committed rows. */
    @Synchronized
    fun recordAutomaticBaseline(revision: Long, receipt: String?): Runnable? {
        val target = preferences.getString(SELECTION, null) ?: return null
        if (revision < 0 || revision != settledSelectionRevision() || receipt == null ||
            target == UNCONFIRMED || receipt == target
        ) return null

        preferences.edit().putString(FINGERPRINT, receipt).apply()
        return Runnable {
            synchronized(this) {
                if (revision == settledSelectionRevision() && receipt == read() &&
                    target == preferences.getString(SELECTION, null)
                ) {
                    // The verified baseline remains available even if its view has been cleared.
                    preferences.edit().remove(SELECTION).apply()
                }
            }
        }
    }

    @Synchronized
    fun confirmSelection(revision: Long, configuration: String?) {
        if (configuration != null && revision >= 0 && revision == settledSelectionRevision() &&
            preferences.getString(SELECTION, null) != null
        ) {
            preferences.edit().putString(SELECTION, configuration).apply()
        }
    }

    @Synchronized
    fun save(state: SourceApplyState, observedConfiguration: String?, running: Boolean): String? {
        if (running) {
            if (read() != UNCONFIRMED) preferences.edit().putString(FINGERPRINT, UNCONFIRMED).apply()
            return UNCONFIRMED
        }
        if (pendingSelections != 0) return read()
        val selection = preferences.getString(SELECTION, null)
        if (selection == UNCONFIRMED) {
            state.invalidate()
        } else if (selection != null && selection != observedConfiguration) {
            return read()
        }
        val next = state.pendingCheckpoint(false, false)
        if (selection != null || read() != next) {
            preferences.edit().putString(FINGERPRINT, next).remove(SELECTION).apply()
        }
        return next
    }

    private companion object {
        private const val FINGERPRINT = "fingerprint"
        private const val SELECTION = "selection"
        private const val ROOT_REMOVAL = "root_removal"
        private const val REMOVAL_BASELINE = "root_removal_baseline"
        private const val UNCONFIRMED = "unconfirmed"
    }
}
