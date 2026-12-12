package org.adaway.model.vpn

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.lang.reflect.Proxy
import org.adaway.db.dao.HostEntryDao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VpnModelCacheIsolationTest {
    @Test
    fun ruleCachesAndLogsAreIsolatedPerModel() {
        val first = newModel()
        val second = newModel()
        val host = "shared.invalid"
        val original = requireNotNull(first.getEntry(host))
        val other = requireNotNull(second.getEntry(host))
        assertNotSame(original, other)

        first.setRecordingLogs(true)
        assertSame(original, first.getEntry(host))
        assertEquals(listOf(host), first.getLogs())
        first.invalidateRulesCache()
        assertEquals(listOf(host), first.getLogs())
        val refreshed = requireNotNull(first.getEntry(host))
        assertNotSame(original, refreshed)
        assertSame(refreshed, first.getEntry(host))
        assertSame(other, second.getEntry(host))
        assertTrue(second.getLogs().isEmpty())
    }

    @Test
    fun duplicateAtCapacityKeepsFirstSeenOrderAndSnapshotsAreIndependent() {
        val model = newModel()
        model.setRecordingLogs(true)
        val hosts = List(1_000) { "host-$it.invalid" }
        hosts.forEach { model.getEntry(it) }
        model.getEntry(hosts.first())
        val snapshot = model.getLogs()
        assertEquals(hosts, snapshot)

        model.getEntry("new.invalid")
        assertEquals(hosts, snapshot)
        snapshot.clear()
        assertEquals(hosts.drop(1) + "new.invalid", model.getLogs())
    }

    private fun newModel(): VpnModel {
        // Each cache miss returns a distinct entry without touching the application database.
        val dao = Proxy.newProxyInstance(
            HostEntryDao::class.java.classLoader,
            arrayOf(HostEntryDao::class.java),
        ) { _, method, args ->
            check(method.name == "resolveEntry")
            HostEntryDao.createAllowedEntry(args[0] as String)
        } as HostEntryDao
        return VpnModel(ApplicationProvider.getApplicationContext(), dao)
    }
}
