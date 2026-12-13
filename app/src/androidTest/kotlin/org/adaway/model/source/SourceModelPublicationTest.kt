package org.adaway.model.source

import android.content.Context
import androidx.lifecycle.Observer
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.model.OperationStatus
import org.adaway.model.error.HostError.DOWNLOAD_FAILED
import org.adaway.model.error.HostError.UPDATE_IN_PROGRESS
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.FilterOperationState.Phase
import org.adaway.util.AppExecutors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import timber.log.Timber
import java.time.ZonedDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SourceModelPublicationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var afterSelection: (() -> Unit)? = null
    private var afterCheckValidation: (() -> Unit)? = null
    @Volatile private var onWriterSql: ((String) -> Unit)? = null
    private val cleanupSql = CopyOnWriteArrayList<String>()
    private val selectionSql = CopyOnWriteArrayList<String>()
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .setQueryCallback({ sql, _ ->
            onWriterSql?.invoke(sql)
            if (sql.startsWith("DELETE FROM")) cleanupSql.add(sql.replace("`", ""))
            if (sql.startsWith("UPDATE hosts_lists SET enabled")) selectionSql.add(sql)
            if (sql.startsWith("DROP TABLE IF EXISTS update_seen_hosts")) {
                val action = afterSelection
                afterSelection = null
                action?.invoke()
            } else if (sql.startsWith("UPDATE hosts_sources SET last_modified_online")) {
                val action = afterCheckValidation
                afterCheckValidation = null
                action?.invoke()
            }
        }, Runnable::run)
        .build()
    private val db get() = database.openHelper.writableDatabase
    private val model = SourceModel(context, database) { false }
    private val sourceId = 935321
    private val file = "content://org.adaway.test.hosts/success.txt?token=private-token"

    @Before
    fun setUp() {
        db.execSQL("INSERT OR REPLACE INTO hosts_meta (id, active_generation) VALUES (0, 7)")
        database.hostsSourceDao().insert(HostsSource().apply {
            id = sourceId
            url = file
            label = file
            entityTag = "previous"
            localModificationDate = ZonedDateTime.parse("2026-02-01T00:00:00Z")
            onlineModificationDate = localModificationDate
            lastDownloadError = "previous failure"
            size = 1
            skippedCount = 9
        })
        database.hostsListItemDao().insert(HostListItem().apply {
            sourceId = this@SourceModelPublicationTest.sourceId
            host = "previous.example"
            type = BLOCKED
            isEnabled = true
            generation = 7
        })
        SqlUpdateDeduper.stageRootExportCandidates(db, sourceId, 7)
    }

    @After
    fun tearDown() {
        awaitRefresh()
        database.close()
    }

    private fun awaitRefresh() {
        val drained = CountDownLatch(1)
        AppExecutors.getInstance().diskIO().execute { drained.countDown() }
        assertTrue(drained.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun standaloneRebuildClearsSyncMessageOnSuccessAndFailure() {
        model.runSourceMutation { model.syncHostEntries() }
        instrumentation.waitForIdleSync()
        assertNull(model.getState().value)

        val failing = SourceModel(context, database) { error("injected rebuild failure") }
        val failure = runCatching { failing.syncHostEntries() }.exceptionOrNull()
        assertEquals("injected rebuild failure", failure?.message)
        instrumentation.waitForIdleSync()
        assertNull(failing.getState().value)
    }

    @Test
    fun endingRebuildDoesNotEraseANewerMetadataResult() {
        lateinit var overlapping: SourceModel
        var expected = 0
        overlapping = SourceModel(context, database) {
            expected = if (overlapping.checkForUpdate()) {
                R.string.status_update_available
            } else {
                R.string.status_no_update_found
            }
            false
        }
        overlapping.syncHostEntries()
        instrumentation.waitForIdleSync()
        assertEquals(context.getString(expected), overlapping.getState().value?.resolve(context))
    }

    @Test
    fun newerEditRetiresAnAlreadyValidatedCheck() {
        database.hostsSourceDao().update(source().apply { localModificationDate = null })
        afterCheckValidation = { model.runSourceMutation { Unit } }
        val failure = runCatching { model.checkForUpdate() }.exceptionOrNull()
        assertNull("The check must reach the observation write", afterCheckValidation)
        assertEquals(UPDATE_IN_PROGRESS, (failure as? HostErrorException)?.getError())
        instrumentation.waitForIdleSync()
        assertNull(model.getState().value)
        assertEquals(false, model.isUpdateAvailable().value)
    }

    @Test
    fun failedMetadataWriteDoesNotLeaveAnActiveCheck() {
        val before = source().onlineModificationDate
        db.execSQL(
            "CREATE TRIGGER reject_check BEFORE UPDATE OF last_modified_online ON hosts_sources " +
                "BEGIN SELECT RAISE(ABORT, 'reject observation'); END"
        )
        val failure = runCatching { model.checkForUpdate() }.exceptionOrNull()
        assertTrue(failure is android.database.sqlite.SQLiteConstraintException)
        instrumentation.waitForIdleSync()
        assertEquals(before, source().onlineModificationDate)
        assertNull(model.getState().value)
        assertEquals(false, model.isUpdateAvailable().value)
    }

    @Test
    fun cancellationAndTargetFailureDoNotReplayBusyStatus() {
        afterSelection = { model.requestStop() }
        assertNull(model.retrieveHostsSourcesWithReceipt())
        assertNull(afterSelection)
        instrumentation.waitForIdleSync()
        assertNull(model.getState().value)
        database.hostsSourceDao().update(source().apply {
            url = "content://org.adaway.test.hosts/private-document"
        })
        expectFailure { model.retrieveHostsSource(sourceId) }
        instrumentation.waitForIdleSync()
        assertNull(model.getState().value)
    }

    @Test
    fun pauseDuringInsertReleasesWriterAndResumesOnce() {
        val committed = firstWriterTransaction(onInsert = model::requestPause)
        withFullUpdate { receipt ->
            assertFalse("Paused source committed", committed.get(5, TimeUnit.SECONDS))
            assertFalse(receipt.isDone)
            model.requestResume()
            assertNotNull(receipt.get(10, TimeUnit.SECONDS))
        }
        assertEquals(8, database.hostEntryDao().getActiveGeneration())
        assertEquals(2, database.hostsListItemDao().countSourceHostsForGeneration(sourceId, 8))
        assertNull(source().lastDownloadError)
    }

    @Test
    fun stopDuringInsertRollsBackBeforeCleanup() {
        val committed = firstWriterTransaction(onInsert = {
            model.requestStop()
            model.requestResume()
        })
        withFullUpdate { receipt ->
            assertFalse("Stopped source committed before cleanup", committed.get(5, TimeUnit.SECONDS))
            assertNull(receipt.get(10, TimeUnit.SECONDS))
        }
        assertEquals(7, database.hostEntryDao().getActiveGeneration())
        assertEquals("previous failure", source().lastDownloadError)
        assertEquals("previous", source().entityTag)
        assertEquals(0, database.hostsListItemDao().countSourceHostsForGeneration(sourceId, 8))
        assertEquals(BLOCKED, database.hostEntryDao().resolveEntry("previous.example").type)
    }

    @Test
    fun pauseAfterLastBatchBlocksPublication() {
        val paused = CountDownLatch(1)
        val publishing = CountDownLatch(1)
        val observer = Observer<FilterOperationState> {
            if (it.paused && it.parsedCount == 1) paused.countDown()
            if (it.phase == Phase.FINALIZE || it.phase == Phase.COMPLETE) publishing.countDown()
        }
        val operations = model.getFilterOperationState()
        instrumentation.runOnMainSync { operations.observeForever(observer) }
        try {
            val committed = firstWriterTransaction(onCommit = model::requestPause)
            withFullUpdate { receipt ->
                assertTrue(committed.get(5, TimeUnit.SECONDS))
                assertTrue("Last source did not finish paused", paused.await(5, TimeUnit.SECONDS))
                assertFalse("Published while paused", publishing.await(500, TimeUnit.MILLISECONDS))
                model.requestStop()
                assertNull(receipt.get(10, TimeUnit.SECONDS))
            }
            assertEquals(7, database.hostEntryDao().getActiveGeneration())
            assertEquals(0, database.hostsListItemDao().countSourceHostsForGeneration(sourceId, 8))
        } finally {
            instrumentation.runOnMainSync { operations.removeObserver(observer) }
        }
    }

    // Room invokes this callback inline. Track only the source writer, not subsequent cleanup.
    private fun firstWriterTransaction(
        onInsert: () -> Unit = {},
        onCommit: () -> Unit = {}
    ): CompletableFuture<Boolean> {
        val committed = CompletableFuture<Boolean>()
        var writer: Thread? = null
        var successful = false
        onWriterSql = { sql ->
            if (writer == null && sql.startsWith("INSERT OR IGNORE INTO update_pending_hosts")) {
                writer = Thread.currentThread()
                onInsert()
            } else if (writer === Thread.currentThread()) {
                when (sql) {
                    "TRANSACTION SUCCESSFUL" -> {
                        successful = true
                        onCommit()
                    }
                    "END TRANSACTION" -> {
                        onWriterSql = null
                        committed.complete(successful)
                    }
                }
            }
        }
        return committed
    }

    private fun withFullUpdate(check: (Future<String?>) -> Unit) {
        val worker = Executors.newSingleThreadExecutor()
        try {
            check(worker.submit<String?> { model.retrieveHostsSourcesWithReceipt() })
        } finally {
            model.requestStop()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun fullAndTargetedUpdatesDoNotLeaveBusyMessagesOnHome() {
        assertNotNull(model.retrieveHostsSourcesWithReceipt())
        instrumentation.waitForIdleSync()
        assertNull(model.getState().value)
        model.retrieveHostsSource(sourceId)
        instrumentation.waitForIdleSync()
        assertNull(model.getState().value)
        model.retrieveHostsSources(listOf(sourceId))
        instrumentation.waitForIdleSync()
        assertNull(model.getState().value)
    }

    @Test
    fun fullUpdateReturnsToIdleEvenWhenAnUnrelatedEditHoldsTheWriter() {
        val operations = model.getFilterOperationState()
        val returnedToIdle = CountDownLatch(1)
        var completed = false
        val observer = Observer<FilterOperationState> {
            if (it.phase == Phase.COMPLETE) completed = true
            if (completed && it.phase == Phase.IDLE) returnedToIdle.countDown()
        }
        instrumentation.runOnMainSync { operations.observeForever(observer) }
        try {
            assertNotNull(model.retrieveHostsSourcesWithReceipt())
            model.runSourceMutation {
                assertTrue("Completion bar never disappeared", returnedToIdle.await(4, TimeUnit.SECONDS))
                assertEquals(Phase.IDLE, operations.value?.phase)
                assertEquals(0, model.getMultiPhaseProgress().value?.totalToCheck)
            }
        } finally {
            instrumentation.runOnMainSync { operations.removeObserver(observer) }
        }
    }

    @Test
    fun previousCompletionCannotClearTheNextFullUpdate() {
        assertNotNull(model.retrieveHostsSourcesWithReceipt())
        var checked = false
        afterSelection = {
            val afterPreviousDeadline = CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                afterPreviousDeadline.countDown()
            }, 1000)
            assertTrue(afterPreviousDeadline.await(5, TimeUnit.SECONDS))
            assertEquals(Phase.CHECK, model.getFilterOperationState().value?.phase)
            checked = true
        }
        assertNotNull(model.retrieveHostsSourcesWithReceipt())
        assertTrue(checked)
    }

    @Test
    fun fullRefreshCannotEraseASourceReenabledAfterSelection() {
        val otherId = sourceId + 1
        val sources = database.hostsSourceDao()
        sources.insert(HostsSource().apply {
            id = otherId
            label = "previously disabled"
            url = "https://disabled.invalid/hosts"
            entityTag = "keep-tag"
            isEnabled = false
        })
        database.hostsListItemDao().insert(HostListItem().apply {
            sourceId = otherId
            host = "keep.invalid"
            type = BLOCKED
            isEnabled = false
            generation = 7
        })
        sources.updateSizeForGeneration(otherId, 7)
        afterSelection = { sources.applyGroupSelection(listOf(otherId), true) }
        try {
            model.retrieveHostsSourcesWithReceipt()
            fail("An obsolete selection must not be acknowledged")
        } catch (error: HostErrorException) {
            assertEquals(UPDATE_IN_PROGRESS, error.getError())
        }
        assertNull(afterSelection)
        assertEquals(7, database.hostEntryDao().getActiveGeneration())
        assertEquals("keep-tag", sources.getById(otherId).orElseThrow().entityTag)
        assertEquals("previous", source().entityTag)
        assertEquals(BLOCKED, database.hostEntryDao().resolveEntry("keep.invalid").type)
        assertEquals(BLOCKED, database.hostEntryDao().resolveEntry("previous.example").type)
        for (table in listOf("hosts_lists", "root_host_entries_stage")) {
            db.query("SELECT COUNT(*) FROM $table WHERE generation = 8").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }

    private fun seedOldRules() {
        database.hostsSourceDao().insert(HostsSource().apply {
            id = 1
            url = "content://org.adaway.test.hosts/user"
            label = "Personal rules"
        })
        database.hostsListItemDao().insert(HostListItem().apply {
            sourceId = 1
            host = "personal.example"
            type = BLOCKED
            isEnabled = false
            generation = 6
        })
        db.execSQL(
            """WITH RECURSIVE rows(n) AS (VALUES(1) UNION ALL SELECT n + 1 FROM rows WHERE n < 4097)
               INSERT INTO hosts_lists (source_id, generation, host, reverse_host, type, kind, enabled)
               SELECT $sourceId, 6, n || '.old.example', 'example.old.' || n, 0, 0, 1 FROM rows"""
        )
        assertEquals(4097, SqlUpdateDeduper.stageRootExportCandidates(db, sourceId, 6))
    }

    @Test
    fun sourceToggleBoundsWritesAndRollsBackLateFailure() {
        seedOldRules()
        val sources = database.hostsSourceDao()
        fun enabled(id: Int) = db.compileStatement(
            "SELECT COUNT(*) FROM hosts_lists WHERE source_id = $id AND enabled = 1"
        ).use { it.simpleQueryForLong() }

        // One active rule, 4,097 older rules and a disabled personal rule interleaved by id.
        db.execSQL(
            "CREATE TRIGGER reject_tail BEFORE UPDATE OF enabled ON hosts_lists " +
                "WHEN OLD.host = '4097.old.example' BEGIN SELECT RAISE(ABORT, 'reject tail'); END"
        )
        val failure = runCatching { sources.applySourceSelection(sourceId, false) }.exceptionOrNull()
        assertTrue(failure is android.database.sqlite.SQLiteConstraintException)
        assertTrue(source().isEnabled)
        assertEquals(4098L, enabled(sourceId))
        assertEquals("Expected a failure in the third bounded write", 3, selectionSql.size)
        db.execSQL("DROP TRIGGER reject_tail")

        selectionSql.clear()
        sources.applySourceSelection(sourceId, false)
        assertFalse(source().isEnabled)
        assertEquals(0L, enabled(sourceId))
        assertEquals(3, selectionSql.size)
        sources.applySourceSelection(sourceId, false)
        assertEquals("An unchanged selection must not rewrite rules", 3, selectionSql.size)
        sources.applyGroupSelection(listOf(sourceId), true)
        assertTrue(source().isEnabled)
        assertEquals(4098L, enabled(sourceId))
        assertEquals(0L, enabled(1))
        assertEquals(6, selectionSql.size)
    }

    @Test
    fun warmPublicationBatchesCleanupAndRollsBackAllBatches() {
        seedOldRules()
        val tables = listOf("hosts_lists", "root_host_entries_stage")
        fun count(table: String, generation: Int) = db.compileStatement(
            "SELECT COUNT(*) FROM $table WHERE source_id = $sourceId AND generation = $generation"
        ).use { it.simpleQueryForLong() }

        val vpn = SourceModel(context, database) { true }
        db.execSQL(
            "CREATE TRIGGER reject_totals BEFORE INSERT ON hosts_stats " +
                "WHEN NEW.blocked_count = 2 BEGIN SELECT RAISE(ABORT, 'totals failed'); END"
        )
        expectFailure { vpn.retrieveHostsSourcesWithReceipt() }
        assertEquals(7, database.hostEntryDao().getActiveGeneration())
        assertEquals("previous", source().entityTag)
        for (table in tables) {
            assertEquals(4097L, count(table, 6))
            assertEquals(1L, count(table, 7))
            assertEquals(0L, count(table, 8))
        }

        db.execSQL("DROP TRIGGER reject_totals")
        cleanupSql.clear()
        assertNotNull(vpn.retrieveHostsSourcesWithReceipt())
        awaitRefresh()
        assertEquals(8, database.hostEntryDao().getActiveGeneration())
        assertEquals(1, database.hostsListItemDao().countSourceHostsForGeneration(1, 6))
        assertEquals(2L, count("hosts_lists", 8))
        for (table in tables) {
            assertEquals(0L, count(table, 6))
            assertEquals(0L, count(table, 7))
            val deletes = cleanupSql.filter { it.startsWith("DELETE FROM $table ") }
            assertTrue("Expected bounded deletes on $table: $deletes",
                deletes.size >= 3 && deletes.all { it.contains("LIMIT") })
        }
    }

    @Test
    fun promotionAndDisablingDrainEveryBatchWithoutChangingPersonalRules() {
        seedOldRules()
        val items = database.hostsListItemDao()
        items.replaceSourceGeneration(sourceId, 6, 7)
        assertEquals(0, items.countSourceHostsForGeneration(sourceId, 6))
        assertEquals(4097, items.countSourceHostsForGeneration(sourceId, 7))
        assertEquals(1, items.countSourceHostsForGeneration(1, 6))
        database.hostsSourceDao().setSourceEnabled(sourceId, false)
        cleanupSql.clear()
        assertNotNull(model.retrieveHostsSourcesWithReceipt())
        awaitRefresh()
        assertEquals(7, database.hostEntryDao().getActiveGeneration())
        assertEquals(1, items.countSourceHostsForGeneration(1, 6))
        assertEquals(0, items.countSourceHostsForGeneration(sourceId, 7))
        db.query("SELECT COUNT(*) FROM root_host_entries_stage WHERE source_id = $sourceId").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
        for (table in listOf("hosts_lists", "root_host_entries_stage")) {
            val deletes = cleanupSql.filter { it.startsWith("DELETE FROM $table ") && it.contains("source_id =") }
            assertTrue("Expected per-source batches on $table: $deletes",
                deletes.size >= 3 && deletes.all { it.contains("LIMIT") })
        }
    }

    @Test
    fun sourceTotalsFailureRollsBackActivationAndLeavesPreviousExportReadable() {
        val entries = database.hostEntryDao()
        database.hostsSourceDao().updateSizeForGeneration(sourceId, 7)
        entries.sync()
        db.execSQL(
            "CREATE TRIGGER reject_totals BEFORE INSERT ON hosts_stats " +
                "WHEN NEW.blocked_count = 2 BEGIN SELECT RAISE(ABORT, 'totals failed'); END"
        )
        expectFailure { model.retrieveHostsSourcesWithReceipt() }
        assertEquals(7, entries.getActiveGeneration())
        assertEquals(1, entries.getBlockedEntryCountNow())
        assertEquals(1, source().size)
        assertEquals("previous", source().entityTag)
        assertTrue(entries.hasMaterializedRootExportRows())
        assertEquals(listOf("previous.example"), entries.getAllForRootHostsFile().map { it.host })
        assertEquals(0, database.hostsListItemDao().countSourceHostsForGeneration(sourceId, 8))
    }

    @Test
    fun changedImportOptionsWithholdTheReceiptUntilAFreshRetry() {
        afterSelection = {
            database.hostsSourceDao().update(source().apply { isRedirectEnabled = true })
        }
        assertNull(model.retrieveHostsSourceWithReceipt(sourceId))
        assertNull(afterSelection)
        val edited = source()
        assertTrue(edited.isEnabled)
        assertTrue(edited.isRedirectEnabled)
        assertEquals("previous", edited.entityTag)
        assertEquals("previous failure", edited.lastDownloadError)
        assertEquals(0, database.hostsListItemDao().countSourceHostsForGeneration(sourceId, 8))
        assertEquals(BLOCKED, database.hostEntryDao().resolveEntry("previous.example").type)

        assertEquals(SourceApplyState.fingerprint(listOf(edited)), model.retrieveHostsSourceWithReceipt(sourceId))
        assertEquals(BLOCKED, database.hostEntryDao().resolveEntry("fresh-success.example").type)
        assertEquals(ALLOWED, database.hostEntryDao().resolveEntry("previous.example").type)
    }

    @Test
    fun disableAfterParsingPreservesTheActiveFileAndDiscardsOnlyStaging() {
        val sources = database.hostsSourceDao()
        sources.updateSizeForGeneration(sourceId, 7)
        val before = source()
        // Commit a disable in the writer transaction, after the loader sampled enabled.
        db.execSQL(
            "CREATE TRIGGER disable_before_publication AFTER INSERT ON root_host_entries_stage " +
                "WHEN NEW.generation = 8 AND NEW.source_id = $sourceId BEGIN " +
                "UPDATE hosts_sources SET enabled = 0 WHERE id = NEW.source_id; " +
                "UPDATE hosts_lists SET enabled = 0 WHERE source_id = NEW.source_id; END"
        )

        assertNull(model.retrieveHostsSourceWithReceipt(sourceId))
        val after = source()
        assertFalse(after.isEnabled)
        assertEquals(before.entityTag, after.entityTag)
        assertEquals(before.localModificationDate, after.localModificationDate)
        assertEquals(before.onlineModificationDate, after.onlineModificationDate)
        assertEquals(before.skippedCount, after.skippedCount)
        assertEquals(before.lastDownloadError, after.lastDownloadError)
        for (table in listOf("hosts_lists", "root_host_entries_stage")) {
            db.query("SELECT host, generation FROM $table WHERE source_id = $sourceId").use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals("previous.example", it.getString(0))
                assertEquals(7, it.getInt(1))
            }
        }
        val entries = database.hostEntryDao()
        assertEquals(ALLOWED, entries.resolveEntry("previous.example").type)
        sources.applySourceSelection(sourceId, true)
        assertEquals(BLOCKED, entries.resolveEntry("previous.example").type)
        assertEquals(ALLOWED, entries.resolveEntry("fresh-success.example").type)
    }

    @Test
    fun targetedVpnPromotionRollsBackBothProjectionsThenRetiresTheOldStage() {
        val vpn = SourceModel(context, database) { true }
        val entries = database.hostEntryDao()
        database.hostsSourceDao().updateSizeForGeneration(sourceId, 7)
        entries.sync()
        db.execSQL(
            "CREATE TRIGGER no_vpn_stage BEFORE INSERT ON root_host_entries_stage " +
                "BEGIN SELECT RAISE(ABORT, 'unexpected stage'); END"
        )
        db.execSQL(
            "CREATE TRIGGER reject_promotion BEFORE INSERT ON hosts_stats " +
                "WHEN NEW.blocked_count = 2 BEGIN SELECT RAISE(ABORT, 'promotion failed'); END"
        )
        expectFailure { vpn.retrieveHostsSource(sourceId) }
        assertEquals(7, entries.getActiveGeneration())
        assertTrue(entries.hasMaterializedRootExportRows())
        assertEquals(1L, entries.getRootExportStageBackedEntryCountNow(7))
        assertEquals(1, entries.getBlockedEntryCountNow())
        assertEquals(BLOCKED, entries.resolveEntry("previous.example").type)
        assertEquals("previous", source().entityTag)
        assertEquals(0, database.hostsListItemDao().countSourceHostsForGeneration(sourceId, 8))

        db.execSQL("DROP TRIGGER reject_promotion")
        assertNotNull(vpn.retrieveHostsSourceWithReceipt(sourceId))
        awaitRefresh()
        assertEquals(7, entries.getActiveGeneration())
        assertFalse(entries.hasMaterializedRootExportRows())
        assertEquals(0L, entries.getRootExportStageBackedEntryCountNow(7))
        assertEquals(2, entries.getBlockedEntryCountNow())
        assertEquals(setOf("fresh-success.example", "second-success.example"),
            entries.getAllForRootHostsFile().map { it.host }.toSet())
    }

    @Test
    fun failedActivationRollsBackMetadataAndBothTablesThenRetryCompletesOnce() {
        val before = source()
        db.execSQL(
            "CREATE TRIGGER reject_activation AFTER UPDATE OF active_generation ON hosts_meta " +
                "WHEN NEW.active_generation = 8 BEGIN SELECT RAISE(ABORT, 'reject publication'); END"
        )
        val phases = CopyOnWriteArrayList<Phase>()
        val staleAtIdle = CopyOnWriteArrayList<OperationStatus>()
        val observer = Observer<FilterOperationState> {
            if (it.phase == Phase.IDLE && phases.contains(Phase.FINALIZE)) {
                model.getState().value?.let(staleAtIdle::add)
            }
            phases.add(it.phase)
        }
        val operations = model.getFilterOperationState()
        instrumentation.runOnMainSync { operations.observeForever(observer) }
        try {
            expectFailure { model.retrieveHostsSourcesWithReceipt() }
            instrumentation.waitForIdleSync()
            assertTrue(phases.contains(Phase.FINALIZE))
            assertFalse(phases.contains(Phase.COMPLETE))
            assertEquals(Phase.IDLE, phases.last())
            assertTrue("Idle was delivered before the sync status cleared", staleAtIdle.isEmpty())
            assertNull(model.getState().value)
            assertEquals(7, database.hostEntryDao().getActiveGeneration())
            for (table in listOf("hosts_lists", "root_host_entries_stage")) {
                db.query("SELECT host, generation FROM $table WHERE source_id = $sourceId").use {
                    assertEquals(1, it.count)
                    assertTrue(it.moveToFirst())
                    assertEquals("previous.example", it.getString(0))
                    assertEquals(7, it.getInt(1))
                }
            }
            val after = source()
            assertEquals(before.entityTag, after.entityTag)
            assertEquals(before.localModificationDate, after.localModificationDate)
            assertEquals(before.onlineModificationDate, after.onlineModificationDate)
            assertEquals(before.lastDownloadError, after.lastDownloadError)
            assertEquals(before.size, after.size)
            assertEquals(before.skippedCount, after.skippedCount)

            db.execSQL("DROP TRIGGER reject_activation")
            assertNotNull(model.retrieveHostsSourcesWithReceipt())
            awaitRefresh()
            instrumentation.waitForIdleSync()
            assertEquals(1, phases.count { it == Phase.COMPLETE })
            assertEquals(8, database.hostEntryDao().getActiveGeneration())
            assertEquals(2, source().size)
            assertEquals(0, source().skippedCount)
            assertNull(source().lastDownloadError)
            // A targeted parse must not replay the completed full update's progress.
            model.retrieveHostsSource(sourceId)
            instrumentation.waitForIdleSync()
            assertEquals(1, phases.count { it == Phase.COMPLETE })
        } finally {
            instrumentation.runOnMainSync { operations.removeObserver(observer) }
        }
    }

    @Test
    fun privateFileLabelAndProviderExceptionStayOutOfLogsStatusProgressAndStoredError() {
        val captured = StringBuffer()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                captured.append(message).append(t)
            }
        }
        val status = Observer<OperationStatus?> { captured.append(it?.resolve(context)) }
        val progress = Observer<SourceModel.Progress> { captured.append(it.currentLabel) }
        val operation = Observer<FilterOperationState> { captured.append(it.currentLabel) }
        instrumentation.runOnMainSync {
            model.getState().observeForever(status)
            model.getProgress().observeForever(progress)
            model.getFilterOperationState().observeForever(operation)
        }
        Timber.plant(tree)
        try {
            assertTrue(model.retrieveHostsSources())
            awaitRefresh()
            database.hostsSourceDao().update(source().apply {
                url = "content://org.adaway.test.hosts/private-document"
            })
            expectFailure { model.retrieveHostsSource(sourceId) }
            captured.append(requireNotNull(source().lastDownloadError))
        } finally {
            Timber.uproot(tree)
            instrumentation.runOnMainSync {
                model.getState().removeObserver(status)
                model.getProgress().removeObserver(progress)
                model.getFilterOperationState().removeObserver(operation)
            }
        }
        val output = captured.toString()
        assertTrue(output.contains("#$sourceId"))
        assertFalse(output.contains("private-token"))
        assertFalse(output.contains("private-document"))
        assertFalse(output.contains("org.adaway.test.hosts"))
    }

    private fun source() = database.hostsSourceDao().getById(sourceId).orElseThrow()

    private fun expectFailure(update: () -> Unit) {
        try {
            update()
            fail("Expected a checked source update failure")
        } catch (expected: HostErrorException) {
            assertEquals(DOWNLOAD_FAILED, expected.getError())
        }
    }
}
