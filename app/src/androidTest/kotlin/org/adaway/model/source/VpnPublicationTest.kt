package org.adaway.model.source

import android.content.Context
import android.os.SystemClock
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.model.vpn.VpnModel
import org.adaway.util.AppExecutors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS

@RunWith(AndroidJUnit4::class)
class VpnPublicationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "vpn-publication-test.db"
    private val disk = AppExecutors.getInstance().diskIO()
    private lateinit var database: AppDatabase
    private lateinit var model: SourceModel

    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .build()

    @Before
    fun setUp() {
        context.deleteDatabase(name)
        database = open()
        val sql = database.openHelper.writableDatabase
        AppDatabase.optimizeCreatedDatabaseStorage(sql)
        sql.execSQL("INSERT INTO hosts_meta (id, active_generation) VALUES (0, 7)")
        database.hostsSourceDao().insert(HostsSource().apply {
            id = HostsSource.USER_SOURCE_ID
            label = "user"
            url = HostsSource.USER_SOURCE_URL
        })
        database.hostsSourceDao().insert(HostsSource().apply {
            id = 2
            label = "local"
            url = "content://org.adaway.test.hosts/success.txt"
        })
        database.hostsListItemDao().insert(WaTgSafetyAllowlist.REQUIRED_DOMAINS.map {
            WaTgSafetyAllowlist.buildItem(it)
        })
        database.hostEntryDao().refreshStatsFromActiveGeneration()
        model = SourceModel(context, database) { true }
    }

    private fun drain() {
        val drained = CountDownLatch(1)
        disk.execute { drained.countDown() }
        assertTrue("Pending VPN cache work", drained.await(15, SECONDS))
    }

    @After
    fun tearDown() {
        drain()
        database.close()
        context.deleteDatabase(name)
    }

    @Test
    fun newConnectionSeesCommittedCountsAndRootFallbackBeforeQueuedWork() {
        val release = CountDownLatch(1)
        val barrier = FutureTask { check(release.await(30, SECONDS)) }
        disk.execute(barrier)
        try {
            assertTrue(model.retrieveHostsSources())
            val reopened = open()
            try {
                val dao = reopened.hostEntryDao()
                assertEquals(8, dao.getActiveGeneration())
                assertEquals(2, dao.getBlockedEntryCountNow())
                assertEquals(2, dao.getBlockedExactEntryCountNow())
                assertEquals(2 + WaTgSafetyAllowlist.REQUIRED_DOMAINS.size, dao.getActiveRuntimeRuleCountNow())
                assertFalse(dao.hasMaterializedRootExportRows())
                assertEquals(0L, dao.getRootExportStageBackedEntryCountNow(8))
                assertEquals(setOf("fresh-success.example", "second-success.example"),
                    dao.getAllForRootHostsFile().map { it.host }.toSet())
            } finally {
                reopened.close()
            }
        } finally {
            release.countDown()
            barrier.get(5, SECONDS)
        }
        drain()
        val entries = database.hostEntryDao()
        assertFalse(entries.hasMaterializedRootExportRows())
        SourceModel(context, database) { false }.syncHostEntries()
        assertTrue(entries.hasMaterializedRootExportRows())
        assertEquals(2L, entries.getRootExportEntryCountNow())
    }

    @Test
    fun coldPacketReadsCommittedSnapshotWhileWriterIsStillOpen() {
        assertTrue(model.retrieveHostsSources())
        drain()
        val vpn = VpnModel(context, database.hostEntryDao())
        val lookup = FutureTask { vpn.getEntry("fresh-success.example") }
        database.runInTransaction(Runnable {
            database.hostsListItemDao().clearSourceHosts(2)
            disk.execute(lookup)
            assertEquals(BLOCKED, lookup.get(5, SECONDS)?.type)
        })
    }

    @Test
    fun coldPacketDoesNotWaitForCheckpointDuringLargeImport() {
        assertTrue(model.retrieveHostsSources())
        drain()
        val vpn = VpnModel(context, database.hostEntryDao())
        val started = CountDownLatch(1)
        val lookup = FutureTask {
            started.countDown()
            vpn.getEntry("fresh-success.example")
        }
        val db = database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE wal_pressure (payload BLOB)")
        val deduper = SqlUpdateDeduper(db, stageForRoot = false)
        try {
            database.runInTransaction(Runnable {
                // Spill into the WAL after scratch DDL, before the first packet arrives.
                db.execSQL("INSERT INTO wal_pressure VALUES (zeroblob(8388608))")
                disk.execute(lookup)
                assertTrue("VPN lookup did not start", started.await(15, SECONDS))
                // A new Android reader can spend its full 2.5 s busy timeout checkpointing.
                assertEquals(BLOCKED, lookup.get(2, SECONDS)?.type)
            })
        } finally {
            deduper.drop()
            db.execSQL("DROP TABLE wal_pressure")
        }
    }

    @Test
    fun optInFiveMillionVpnRulesWithDefaultWildcards() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("adawayVpn5M") == "true")
        val uri = TestHostsContentProvider.REFRESH_URI
        val resolver = context.contentResolver
        val rows = 5_000_000
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { out ->
                repeat(rows) { out.write("0.0.0.0 item-$it.example\n") }
            }
            database.hostsSourceDao().update(database.hostsSourceDao().getById(2).orElseThrow().apply {
                url = uri.toString()
            })
            val start = SystemClock.elapsedRealtime()
            assertTrue(model.retrieveHostsSources())
            val committed = SystemClock.elapsedRealtime()
            val entries = database.hostEntryDao()
            val vpn = VpnModel(context, entries)
            repeat(100) { index ->
                assertEquals(BLOCKED, vpn.getEntry("item-${index * 49_999}.example")?.type)
            }
            val probed = SystemClock.elapsedRealtime()
            drain()
            assertEquals(rows, entries.getBlockedEntryCountNow())
            assertFalse(entries.hasMaterializedRootExportRows())
            assertEquals(0L, entries.getRootExportEntryCountNow())
            assertEquals(0L, entries.getRootExportStageBackedEntryCountNow(entries.getActiveGeneration()))
            println("VPN rows=$rows importMs=${committed - start} cold100Ms=${probed - committed}")
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
