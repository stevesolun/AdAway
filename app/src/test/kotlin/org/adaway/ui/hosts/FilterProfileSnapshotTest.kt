package org.adaway.ui.hosts

import org.adaway.db.entity.HostsSource
import org.adaway.ui.hosts.FilterSetStore.ScheduleSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class FilterProfileSnapshotTest {
    @Test
    fun consentTracksTheReviewedUrlsNotJustCountsOrMutableInputs() {
        val current = mutableSetOf("a", "b")
        val target = mutableSetOf("b", "c", "missing")
        val available = mutableSetOf("a", "b", "c", "d")
        fun impact() = FilterProfileDiff.resolve(current, target, available)

        val reviewed = impact()
        current.remove("a")
        current.add("d")
        val swapped = impact()
        assertEquals(reviewed.getDisableCount(), swapped.getDisableCount())
        assertFalse(reviewed.hasSameImpact(swapped))

        current.clear()
        target.clear()
        available.clear()
        assertTrue(
            reviewed.hasSameImpact(
                FilterProfileDiff.resolve(setOf("a", "b"), setOf("b", "c", "missing"), setOf("a", "b", "c")),
            ),
        )
    }

    @Test
    fun displaySnapshotKeepsOriginalValuesAndLiveActionTarget() {
        val source = HostsSource()
        source.setLabel("Before")
        source.setUrl("https://source.test/list")
        source.setEnabled(true)
        source.setFilterListId(4)
        source.setSkippedCount(7)
        val row = FilterListItem.SourceItem(source, true)

        source.setLabel("After")
        source.setEnabled(false)
        source.setFilterListId(null)
        source.setSkippedCount(0)

        assertSame(source, row.getSource())
        assertEquals("Before", row.getLabel())
        assertTrue(row.isEnabled())
        assertEquals(4, row.getFilterListId())
        assertEquals(7, row.getSkippedCount())
    }

    @Test
    fun weeklySlotStartsAtLocalTimeAndPriorClockParticipatesInEquality() {
        val slot = ZonedDateTime.of(2025, 1, 8, 12, 30, 0, 0, ZoneId.systemDefault())
            .toInstant().toEpochMilli()
        fun weekly(lastRun: Long) = ScheduleSnapshot(FilterSetStore.SCHEDULE_WEEKLY, 3, 12, 30, lastRun)

        val due = weekly(slot - 1)
        assertEquals(due, weekly(slot - 1))
        assertFalse(due.isDue(slot - 1))
        assertTrue(due.isDue(slot))
        assertNotEquals(due, weekly(slot))
        assertFalse(weekly(slot).isDue(slot))
        assertFalse(ScheduleSnapshot(FilterSetStore.SCHEDULE_OFF, 3, 12, 30, 0L).isDue(slot))
    }
}
