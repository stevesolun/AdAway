package org.adaway.db.entity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class HostEntityTest {
    @Test
    fun bothHostSettersRefreshTheReverseKeyAndAllowAnExplicitStoredKey() {
        val item = HostListItem()
        item.setHost("A.B.Example")
        assertEquals("a.b.example", item.host)
        assertEquals("example.b.a", item.reverseHost)
        item.reverseHost = "stored"
        item.host = "Ad.Example"
        assertEquals("example.ad", item.getReverseHost())

        val entry = HostEntry()
        entry.host = "A.B.Example"
        assertEquals("a.b.example", entry.getHost())
        assertEquals("example.b.a", entry.getReverseHost())
        entry.setReverseHost("Stored.Key")
        assertEquals("Stored.Key", entry.reverseHost)
    }

    @Test
    fun stagedKeysAreDerivedButMaterializedKeysAreLowercasedIndependently() {
        val stage = RootHostStageEntry().apply { host = "A.B.Example" }
        assertEquals("example.b.a", stage.reverseHost)
        val row = RootHostEntry().apply {
            reverseHost = "Stored.Key"
            host = "A.B.Example"
        }
        assertEquals("a.b.example", row.host)
        assertEquals("stored.key", row.reverseHost)
    }

    @Test
    fun listItemEqualityIncludesGenerationAndTheStoredReverseKey() {
        fun rule() = HostListItem().apply {
            host = "ads.example"
            type = ListType.BLOCKED
            setEnabled(true)
        }
        val first = rule()
        val second = rule()
        assertTrue(first.isEnabled)
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        second.generation++
        assertNotEquals(first, second)
        second.generation = first.generation
        second.reverseHost = ""
        assertNotEquals(first, second)
    }

    @Test
    fun sourceFlagsAndFreshnessUseTheSameStateThroughBothApis() {
        val source = HostsSource()
        assertTrue(source.isEnabled())
        assertFalse(source.isAllowEnabled)
        assertFalse(source.isRedirectEnabled)
        source.isEnabled = false
        source.setAllowEnabled(true)
        source.isRedirectEnabled = true
        assertFalse(source.isEnabled())
        assertTrue(source.isAllowEnabled)
        assertTrue(source.isRedirectEnabled())

        val online = ZonedDateTime.parse("2026-01-01T12:00Z")
        source.setOnlineModificationDate(online)
        assertFalse(source.hasNewerOnlineCopy())
        source.localModificationDate = online
        assertFalse(source.hasNewerOnlineCopy())
        source.localModificationDate = online.minusSeconds(1)
        assertTrue(source.hasNewerOnlineCopy())
        source.onlineModificationDate = null
        assertFalse(source.hasNewerOnlineCopy())
    }
}
