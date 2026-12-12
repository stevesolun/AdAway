package org.adaway.db

import android.database.sqlite.SQLiteException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import org.adaway.db.dao.HostEntryDao
import org.adaway.db.entity.HostsSource.Companion.USER_SOURCE_ID
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.model.root.RootModel
import org.adaway.model.source.SqlUpdateDeduper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DatabasePublicationTest : DbTest() {
    @Test
    fun lateSeedFailureRollsBackDefaultsAllowlistAndUserStats() {
        hostsSourceDao.delete(externalHostSource)
        // Run the deferred initializer against this database, not the process singleton.
        val initialize = AppDatabase.Companion::class.java
            .getDeclaredMethod("initialize", AppDatabase::class.java).apply { isAccessible = true }
        val sql = db.openHelper.writableDatabase
        sql.execSQL(
            "CREATE TRIGGER fail_seed BEFORE INSERT ON hosts_stats " +
                "BEGIN SELECT RAISE(ABORT, 'late seed failure'); END"
        )
        try {
            initialize.invoke(AppDatabase.Companion, db)
            fail("The final stats write must fail")
        } catch (e: InvocationTargetException) {
            assertTrue(e.cause is SQLiteException && e.cause?.message.orEmpty().contains("late seed failure"))
        } finally {
            sql.execSQL("DROP TRIGGER fail_seed")
        }
        assertTrue(hostsSourceDao.getAll().isEmpty())
        assertTrue(hostListItemDao.getUserList().isEmpty())
        assertEquals(0, hostsSourceDao.getById(USER_SOURCE_ID).get().size)

        initialize.invoke(AppDatabase.Companion, db)
        assertTrue(hostsSourceDao.getAll().isNotEmpty())
        val rules = hostListItemDao.getUserList()
        assertTrue(rules.isNotEmpty())
        assertEquals(rules.size, hostsSourceDao.getById(USER_SOURCE_ID).get().size)
    }

    @Test
    fun reenabledSourceIsExportedAfterMetadataOnlyRefresh() {
        val b = 3
        val url = "https://b.invalid/hosts"
        insertSource(b, url)
        insertBlockedHost("b.invalid", b)
        hostsSourceDao.applyGroupSelection(listOf(b), false)
        insertBlockedHost("updated-a.invalid", EXTERNAL_SOURCE_ID)
        hostsSourceDao.updateSizeForGeneration(EXTERNAL_SOURCE_ID, 0)
        hostEntryDao.sync()
        assertTrue(hostEntryDao.hasMaterializedRootExportRows())
        assertEquals(listOf("updated-a.invalid"), exportedHosts())

        // A 304 clears download errors but does not promote a generation or schedule a rebuild.
        hostsSourceDao.applySourceSelections(setOf(externalHostSource.url, url))
        hostsSourceDao.clearDownloadError(EXTERNAL_SOURCE_ID)
        hostsSourceDao.clearDownloadError(b)
        assertFalse(hostEntryDao.hasMaterializedRootExportRows())
        assertEquals(listOf("b.invalid", "updated-a.invalid"), exportedHosts())
        assertEquals(2, hostEntryDao.getBlockedEntryCountNow())
        assertEquals(2, hostEntryDao.getBlockedExactEntryCountNow())

        hostEntryDao.sync()
        hostsSourceDao.applyGroupSelection(listOf(b), true)
        assertTrue("No selection changed", hostEntryDao.hasMaterializedRootExportRows())
        hostsSourceDao.applyGroupSelection(listOf(b), false)
        assertFalse(hostEntryDao.hasMaterializedRootExportRows())
        assertEquals(listOf("updated-a.invalid"), exportedHosts())
        assertEquals(1, hostEntryDao.getBlockedEntryCountNow())
    }

    @Test
    fun savedProfilePublishesOnlyTheFinalTotalsAndSkipsAnUnchangedReplay() {
        val otherId = 3
        val otherUrl = "https://other.invalid/hosts"
        insertSource(otherId, otherUrl)
        insertBlockedHost("old.invalid", EXTERNAL_SOURCE_ID)
        insertBlockedHost("new.invalid", otherId)
        insertBlockedHost("extra.invalid", otherId)
        hostsSourceDao.updateSizeForGeneration(EXTERNAL_SOURCE_ID, 0)
        hostsSourceDao.applySourceSelection(otherId, false)
        hostsSourceDao.updateSizeForGeneration(otherId, 0)

        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TABLE published_totals (blocked INTEGER NOT NULL)")
        sql.execSQL(
            "CREATE TRIGGER count_profile_totals AFTER INSERT ON hosts_stats " +
                "BEGIN INSERT INTO published_totals VALUES (NEW.blocked_count); END"
        )
        hostsSourceDao.applySourceSelections(setOf(otherUrl))
        hostsSourceDao.applySourceSelections(setOf(otherUrl))

        sql.query("SELECT blocked FROM published_totals").use {
            assertEquals(1, it.count)
            assertTrue(it.moveToFirst())
            assertEquals(2, it.getInt(0))
        }
        assertEquals(2, getSourceFromId(otherId).activeRuleCount)
        assertEquals(listOf("extra.invalid", "new.invalid"), exportedHosts())
    }

    @Test
    fun disabledAtImportThenReenabledRejectsAnIncompleteLargeStage() {
        val sql = db.openHelper.writableDatabase
        val b = 3
        insertSource(b, "https://b.invalid/hosts")
        insertBlockedHost("a.invalid", EXTERNAL_SOURCE_ID)
        SqlUpdateDeduper.stageRootExportCandidates(sql, EXTERNAL_SOURCE_ID, 0)
        val count = HostEntryDao.MATERIALIZED_RUNTIME_CACHE_MAX_ROWS.toInt() + 1
        hostsSourceDao.updateRuleStats(EXTERNAL_SOURCE_ID, count, count, 1, 1, 0, 0)
        insertBlockedHost("b.invalid", b)
        insertRedirectedHost("redirect.invalid", "1.1.1.1", b)
        insertBlockedHost("future.invalid", b, 1)
        hostsSourceDao.applyGroupSelection(listOf(b), false)
        hostsSourceDao.updateSizeForGeneration(b, 0)
        assertEquals(0, SqlUpdateDeduper.stageRootExportCandidates(sql, b, 0))
        assertEquals(0, getSourceFromId(b).activeRuleCount)

        hostsSourceDao.applyGroupSelection(listOf(b), true)
        assertEquals(2, getSourceFromId(b).activeRuleCount)
        assertEquals(1, hostEntryDao.getRedirectedEntryCountNow())
        assertEquals(BLOCKED, hostEntryDao.resolveEntry("b.invalid").type)
        hostEntryDao.rebuildFromActiveGeneration(sql)
        assertTrue(hostEntryDao.hasMaterializedRootExportRows())
        assertFalse(hostEntryDao.hasStageMaterializedRootExportRows())
        assertEquals(listOf("a.invalid", "b.invalid", "redirect.invalid"), exportedHosts())
    }

    @Test
    fun stageRevokedMidExportRetriesFromActiveRowsAndRepeatedChangesAbort() {
        insertSource(3, "https://b.invalid/hosts")
        insertBlockedHost("kept.invalid", EXTERNAL_SOURCE_ID)
        insertBlockedHost("removed.invalid", 3)
        val sql = db.openHelper.writableDatabase
        for (id in listOf(EXTERNAL_SOURCE_ID, 3)) {
            hostsSourceDao.updateSizeForGeneration(id, 0)
            SqlUpdateDeduper.stageRootExportCandidates(sql, id, 0)
        }
        hostEntryDao.refreshStatsFromSourceMetadata()
        hostEntryDao.setRootExportStageMaterialized(true)
        assertEquals(0L, hostEntryDao.getRootExportEntryCountNow())
        val attempts = mutableListOf<Boolean>()
        var output = emptyList<String>()
        RootModel.writeStableExport(hostEntryDao) { snapshot ->
            attempts.add(snapshot.stageBacked)
            if (attempts.size == 1) {
                output = hostEntryDao.getAllForRootHostsFileStageMaterialized(snapshot.generation).map { it.host }
                assertTrue(output.contains("removed.invalid"))
                hostsSourceDao.applySourceSelection(3, false)
            } else {
                assertFalse(snapshot.materialized)
                output = exportedHosts()
            }
        }
        assertEquals(listOf(true, false), attempts)
        assertEquals(listOf("kept.invalid"), output)
        assertThrows(IOException::class.java) {
            RootModel.writeStableExport(hostEntryDao) {
                hostsSourceDao.applySourceSelection(3, !getSourceFromId(3).isEnabled)
            }
        }
    }

    @Test
    fun committedUserEditRevokesCopiedProjectionBeforeAnyRebuild() {
        insertBlockedHost("old.invalid", EXTERNAL_SOURCE_ID)
        hostsSourceDao.updateSizeForGeneration(EXTERNAL_SOURCE_ID, 0)
        hostEntryDao.sync()
        assertTrue(hostEntryDao.hasMaterializedRootExportRows())
        db.runInTransaction(Runnable {
            insertAllowedHost("old.invalid", USER_SOURCE_ID)
            insertBlockedHost("new.invalid", USER_SOURCE_ID)
            hostsSourceDao.updateActiveRuleStats(USER_SOURCE_ID)
        })
        assertFalse(hostEntryDao.hasMaterializedRootExportRows())
        assertEquals(listOf("new.invalid"), exportedHosts())
        assertEquals(3, hostEntryDao.getActiveRuntimeRuleCountNow())
    }

    @Test
    fun failedSelectionRollsBackBothFlagsAndTheToggle() {
        insertBlockedHost("keep.invalid", EXTERNAL_SOURCE_ID)
        hostEntryDao.refreshStatsFromActiveGeneration()
        hostEntryDao.setRootExportStageMaterialized(true)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_selection BEFORE INSERT ON hosts_stats " +
                "WHEN NEW.root_export_materialized = 0 AND NEW.root_export_stage_materialized = 0 " +
                "BEGIN SELECT RAISE(ABORT, 'selection failure'); END"
        )
        try {
            hostsSourceDao.toggleEnabled(externalHostSource)
            fail("Selection must revoke the export inside the transaction")
        } catch (e: SQLiteException) {
            assertTrue(e.message.orEmpty().contains("selection failure"))
        }
        assertTrue(externalHostSource.isEnabled)
        assertTrue(getSourceFromId(EXTERNAL_SOURCE_ID).isEnabled)
        assertTrue(hostListItemDao.getAll().single().isEnabled)
        assertTrue(hostEntryDao.hasMaterializedRootExportRows())
        assertTrue(hostEntryDao.hasStageMaterializedRootExportRows())
    }

    private fun exportedHosts() = hostEntryDao.getAllForRootHostsFile().map { it.host }.sorted()
}
