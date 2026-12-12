package org.adaway.model.source

import org.adaway.db.entity.HostsSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceApplySnapshotTest {
    @Test
    fun downloadedSnapshotMatchesPersistedJavaFingerprintAfterEntitiesChange() {
        val first = HostsSource().apply {
            id = 2
            url = "https://a.test/\uD834\uDD1E?v=\u00e9"
            isRedirectEnabled = true
        }
        val second = HostsSource().apply {
            id = 10
            url = "content://files/10"
            isEnabled = false
            isAllowEnabled = true
        }
        val rows = mutableListOf(second, first)
        // The persisted format orders numeric ids and prefixes each UTF-8 URL with its UTF-16 length.
        val original = "ceb5df292e806ffc7fb36acee44f3a649c586672883ea871aab02658d51c2937"
        assertEquals(original, SourceApplyState.fingerprint(rows))
        val state = SourceApplyState()
        state.updateSources(rows)
        state.downloadedSources(rows, null)

        first.isAllowEnabled = true
        second.url = "content://files/edited"
        rows.reverse()
        state.updateSources(null)
        assertTrue(state.acknowledgeDownload(true))
        assertEquals(original, state.getAppliedConfiguration())
        assertNotEquals(original, SourceApplyState.fingerprint(rows))
        state.updateSources(rows)
        assertTrue(state.isPending())
    }

    @Test
    fun restoredTargetedRemovalIsReplayedWhenBaselineRowsFinallyArrive() {
        val kept = HostsSource().apply {
            id = 2
            url = "content://files/2"
        }
        val removed = HostsSource().apply {
            id = 3
            url = "content://files/3"
        }
        val baseline = listOf(kept, removed)
        val state = SourceApplyState(SourceApplyState.fingerprint(baseline), false)
        kept.isEnabled = false
        state.updateSources(listOf(kept))
        state.appliedSources(listOf(kept), removed.id)
        assertTrue(state.isUncertainOnRestore())

        kept.isEnabled = true
        state.updateSources(baseline)
        assertTrue("Re-adding the removed row must require Apply", state.isPending())
        assertEquals(SourceApplyState.fingerprint(listOf(kept)), state.getAppliedConfiguration())
        state.updateSources(listOf(kept))
        assertFalse(state.isPending())
        assertFalse(state.isUncertainOnRestore())
    }
}
