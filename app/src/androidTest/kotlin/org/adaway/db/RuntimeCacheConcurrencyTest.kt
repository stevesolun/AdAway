package org.adaway.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.adaway.db.dao.HostEntryDao
import org.adaway.db.entity.HostsSource.Companion.USER_SOURCE_ID
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.model.source.SourceModel
import org.adaway.model.vpn.VpnModel
import org.adaway.util.AppExecutors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeCacheConcurrencyTest : DbTest() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val disk = AppExecutors.getInstance().diskIO()
    private val paused = CountDownLatch(1)
    private val resume = CountDownLatch(1)
    private val passes = AtomicInteger()
    @Volatile private var pauseBefore: (String) -> Boolean = { false }

    override fun createDb() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, _ ->
                if (pauseBefore(sql.replace("`", "")) && passes.incrementAndGet() == 1) {
                    paused.countDown()
                    check(resume.await(10, SECONDS)) { "Timed out waiting for publication" }
                }
            }, Runnable::run)
            .build()
        AppDatabase.optimizeCreatedDatabaseStorage(db.openHelper.writableDatabase)
        setActiveGeneration(1)
    }

    @Test
    fun coldLookupUsesOneSnapshotWhenPublicationPurgesTheOldGeneration() {
        val host = "always-blocked.invalid"
        insertBlockedHost(host, EXTERNAL_SOURCE_ID, 1)
        insertBlockedHost(host, EXTERNAL_SOURCE_ID, 2)
        val vpn = VpnModel(context, hostEntryDao)
        pauseBefore = { it.contains("INDEXED BY index_hosts_lists_kind_host") }
        val lookup = FutureTask { vpn.getEntry(host) }
        disk.execute(lookup)
        try {
            assertTrue("Lookup did not reach its first probe", paused.await(5, SECONDS))
            activateNextGeneration()
            vpn.invalidateRulesCache()
        } finally {
            resume.countDown()
            drainDisk()
        }
        assertEquals("The in-flight packet must not be forwarded", BLOCKED, lookup.get()?.type)
        assertEquals(BLOCKED, vpn.getEntry(host)?.type)
    }

    @Test
    fun targetedSuffixToExactPromotionCannotSplitAnInFlightPacket() {
        val host = "child.parent.invalid"
        insertSuffixBlockedHost("parent.invalid", EXTERNAL_SOURCE_ID, 1)
        insertBlockedHost(host, EXTERNAL_SOURCE_ID, 2)
        assertEquals("parent.invalid", hostEntryDao.resolveEntry(host).host)
        assertEquals(ALLOWED, hostEntryDao.resolveRootEntry(host).type)
        val vpn = VpnModel(context, hostEntryDao)
        val reader = AtomicReference<Thread>()
        val statements = mutableListOf<String>()
        pauseBefore = { sql ->
            if (Thread.currentThread() === reader.get()) statements.add(sql)
            sql.contains("INDEXED BY index_hosts_lists_kind_host")
        }
        val lookup = FutureTask {
            reader.set(Thread.currentThread())
            try {
                vpn.getEntry(host)
            } finally {
                reader.set(null)
            }
        }
        disk.execute(lookup)
        try {
            assertTrue("Lookup did not reach the winner query", paused.await(5, SECONDS))
            db.runInTransaction(Runnable {
                hostListItemDao.replaceSourceGeneration(EXTERNAL_SOURCE_ID, 2, 1)
                hostsSourceDao.updateSizeForGeneration(EXTERNAL_SOURCE_ID, 1)
                hostEntryDao.invalidateRootExportMaterializedCache()
            })
            vpn.invalidateRulesCache()
        } finally {
            resume.countDown()
            drainDisk()
        }
        val winner = requireNotNull(lookup.get())
        assertEquals(BLOCKED, winner.type)
        assertEquals(host, winner.host)
        assertEquals(1, hostEntryDao.getActiveGeneration())
        assertEquals("No split probes or writer transaction on the packet path", 1, statements.size)
        assertTrue(statements.single().contains("NOT EXISTS"))
        assertEquals(BLOCKED, vpn.getEntry(host)?.type)
    }

    @Test
    fun winnerUsesClosestSuffixWithoutInheritingExactParentOrRedirect() {
        val host = "a.b.example.invalid"
        insertBlockedHost("b.example.invalid", EXTERNAL_SOURCE_ID, 1)
        insertRedirectedHost("b.example.invalid", "1.1.1.1", EXTERNAL_SOURCE_ID, 1)
        assertEquals(ALLOWED, hostEntryDao.resolveEntry(host).type)
        insertSuffixBlockedHost("example.invalid", USER_SOURCE_ID, 0)
        insertSuffixBlockedHost("b.example.invalid", EXTERNAL_SOURCE_ID, 1)
        assertEquals("b.example.invalid", hostEntryDao.resolveEntry(host).host)
        insertBlockedHost(host, EXTERNAL_SOURCE_ID, 1)
        assertEquals(host, hostEntryDao.resolveEntry(host).host)
        insertAllowedHost("*.example.invalid", USER_SOURCE_ID)
        assertEquals(ALLOWED, hostEntryDao.resolveEntry(host).type)
        insertRedirectedHost(host, "1.1.1.1", EXTERNAL_SOURCE_ID, 1)
        insertRedirectedHost(host, "9.9.9.9", USER_SOURCE_ID)
        assertEquals(REDIRECTED, hostEntryDao.resolveEntry(host).type)
        assertEquals("9.9.9.9", hostEntryDao.resolveRootEntry(host).redirection)
    }

    @Test
    fun vpnSkipsRootWorkAboveThresholdAndDowngradesToSmallEffectiveCounts() {
        insertBlockedHost("kept.invalid", EXTERNAL_SOURCE_ID, 1)
        insertBlockedHost("child.allowed.invalid", EXTERNAL_SOURCE_ID, 1)
        insertAllowedHost("*.allowed.invalid", USER_SOURCE_ID)
        hostsSourceDao.updateSizeForGeneration(EXTERNAL_SOURCE_ID, 1)
        hostEntryDao.sync()
        assertTrue(hostEntryDao.hasMaterializedRootExportRows())
        val count = HostEntryDao.MATERIALIZED_RUNTIME_CACHE_MAX_ROWS.toInt() + 1
        hostsSourceDao.updateRuleStats(EXTERNAL_SOURCE_ID, count, count, count, count, 0, 0)
        val model = SourceModel(context, db) { true }
        val unexpected = mutableListOf<String>()
        pauseBefore = { sql ->
            if (sql.startsWith("DROP INDEX", ignoreCase = true) ||
                sql.startsWith("CREATE INDEX", ignoreCase = true) ||
                sql.contains("root_host_entries_stage") ||
                sql.contains("root_export_skip_stage_ids") ||
                sql.contains("INSERT INTO root_host_entries ") ||
                sql.contains("INSERT OR REPLACE INTO root_host_entries ")
            ) unexpected.add(sql)
            false
        }
        model.syncHostEntries()
        assertTrue(unexpected.toString(), unexpected.isEmpty())
        assertFalse(hostEntryDao.hasMaterializedRootExportRows())
        assertFalse(hostEntryDao.hasStageMaterializedRootExportRows())
        assertEquals(count, hostEntryDao.getBlockedEntryCountNow())
        assertTrue(hostEntryDao.getAll().isEmpty())
        assertEquals(BLOCKED, hostEntryDao.resolveEntry("kept.invalid").type)
        assertEquals(ALLOWED, hostEntryDao.resolveEntry("child.allowed.invalid").type)
        assertEquals(listOf("kept.invalid"), hostEntryDao.getAllForRootHostsFile().map { it.host })

        hostsSourceDao.updateSizeForGeneration(EXTERNAL_SOURCE_ID, 1)
        model.syncHostEntries()
        assertEquals(1, hostEntryDao.getBlockedEntryCountNow())
        assertEquals(listOf("kept.invalid"), hostEntryDao.getAll().map { it.host })
        assertFalse(hostEntryDao.hasMaterializedRootExportRows())
        assertTrue(unexpected.toString(), unexpected.isEmpty())
        pauseBefore = { false }
        SourceModel(context, db) { false }.syncHostEntries()
        assertTrue(hostEntryDao.hasMaterializedRootExportRows())
        assertEquals(listOf("kept.invalid"), hostEntryDao.getAllForRootHostsFile().map { it.host })
    }

    @Test
    fun vpnRepairsMissingRuntimeIndexesBeforeApplyingAllowRules() {
        insertBlockedHost("kept.invalid", EXTERNAL_SOURCE_ID, 1)
        insertBlockedHost("child.allowed.invalid", EXTERNAL_SOURCE_ID, 1)
        insertAllowedHost("*.allowed.invalid", USER_SOURCE_ID)
        hostsSourceDao.updateSizeForGeneration(EXTERNAL_SOURCE_ID, 1)
        val sql = db.openHelper.writableDatabase
        val indexes = listOf(HostEntryDao.RUNTIME_SUFFIX_INDEX_NAME, HostEntryDao.ROOT_EXPORT_INDEX_NAME)
        for (name in indexes) sql.execSQL("DROP INDEX `$name`")

        SourceModel(context, db) { true }.syncHostEntries()

        assertEquals(listOf("kept.invalid"), hostEntryDao.getAll().map { it.host })
        assertEquals(1, hostEntryDao.getBlockedEntryCountNow())
        for (name in indexes) {
            sql.query("SELECT host FROM host_entries INDEXED BY `$name`").use {
                assertTrue(name, it.moveToFirst())
                assertEquals("kept.invalid", it.getString(0))
            }
        }
    }

    @Test
    fun largeRebuildCannotRepublishAfterActivationAndBurstQueuesOneFollowUp() {
        prepareLargeRebuild()
        insertBlockedHost("next.invalid", EXTERNAL_SOURCE_ID, 2)
        val model = SourceModel(context, db) { false }
        val refresh = SourceModel::class.java.getDeclaredMethod("scheduleRuntimeCacheRefresh")
            .apply { isAccessible = true }
        val betweenPasses = FutureTask { hostEntryDao.hasMaterializedRootExportRows() }
        refresh.invoke(model)
        try {
            assertTrue("Large rebuild did not start", paused.await(5, SECONDS))
            activateNextGeneration()
            // Observe the first build before a successful retry can hide a stale publication.
            disk.execute(betweenPasses)
            repeat(3) { refresh.invoke(model) }
        } finally {
            resume.countDown()
            drainDisk()
        }
        assertFalse(betweenPasses.get())
        assertEquals(2, passes.get())
        assertTrue(hostEntryDao.hasMaterializedRootExportRows())
        assertEquals(listOf("next.invalid"), hostEntryDao.getAllForRootHostsFile().map { it.host })
    }

    @Test
    fun selectionRevokesLargeRebuildEvenWithoutGenerationChange() {
        prepareLargeRebuild()
        val rebuild = FutureTask { hostEntryDao.rebuildFromActiveGeneration(db.openHelper.writableDatabase) }
        disk.execute(rebuild)
        try {
            assertTrue("Large rebuild did not start", paused.await(5, SECONDS))
            assertFalse(hostEntryDao.hasMaterializedRootExportRows())
            assertFalse(hostEntryDao.hasStageMaterializedRootExportRows())
            hostsSourceDao.applySourceSelection(EXTERNAL_SOURCE_ID, false)
        } finally {
            resume.countDown()
            drainDisk()
        }
        rebuild.get()
        assertEquals(1, hostEntryDao.getActiveGeneration())
        assertFalse(hostEntryDao.hasMaterializedRootExportRows())
        assertTrue(hostEntryDao.getAllForRootHostsFile().isEmpty())
    }

    private fun prepareLargeRebuild() {
        insertBlockedHost("old.invalid", EXTERNAL_SOURCE_ID, 1)
        // Select the production streaming path without allocating half a million test rows.
        val count = HostEntryDao.MATERIALIZED_RUNTIME_CACHE_MAX_ROWS.toInt() + 1
        hostsSourceDao.updateRuleStats(EXTERNAL_SOURCE_ID, count, count, 1, 1, 0, 0)
        pauseBefore = { it.startsWith("INSERT INTO root_host_entries ") && it.contains("entry.generation = ") }
    }

    private fun activateNextGeneration() {
        db.runInTransaction(Runnable {
            setActiveGeneration(2)
            hostListItemDao.clearSourceHostsForGeneration(EXTERNAL_SOURCE_ID, 1)
            hostEntryDao.invalidateRootExportMaterializedCache()
        })
    }

    private fun drainDisk() {
        val barrier = CountDownLatch(1)
        disk.execute { barrier.countDown() }
        assertTrue("A refresh outlived the database fixture", barrier.await(15, SECONDS))
    }
}
