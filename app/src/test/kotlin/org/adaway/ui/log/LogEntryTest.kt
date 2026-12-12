package org.adaway.ui.log

import org.adaway.db.entity.ListType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogEntryTest {
    @Test
    fun inheritedAndRemovableDecisionsHaveDifferentContentButTheSameSortKey() {
        val host = "child.example.org"
        val inherited = LogEntry(host, ListType.BLOCKED, false)
        val personal = LogEntry(host, ListType.BLOCKED, true)
        val neutral = LogEntry(host, null, false)
        assertNull(neutral.getType())
        assertNotEquals(neutral, inherited)
        assertNotEquals(inherited, personal)
        assertEquals(neutral.hashCode(), LogEntry(host, null, false).hashCode())
        for (order in LogEntrySort.values()) {
            assertEquals(0, order.comparator().compare(inherited, personal))
            assertEquals(0, order.comparator().compare(neutral, inherited))
        }
    }

    @Test
    fun trailingRootDotDoesNotCreateAnExtraTopLevelLabel() {
        val plain = LogEntry("example.org", null, false)
        val absolute = LogEntry("example.org.", null, false)
        assertEquals(0, LogEntrySort.TOP_LEVEL_DOMAIN.comparator().compare(plain, absolute))
        assertNotEquals(0, LogEntrySort.ALPHABETICAL.comparator().compare(plain, absolute))
    }
}
