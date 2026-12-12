package org.adaway.model.source

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostListItemDao
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SourceLoaderBatchTest {
    private lateinit var database: AppDatabase
    private val source = HostsSource().apply {
        id = 42
        label = "Batch fixture"
        url = "https://batch.example/hosts"
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        database.hostsSourceDao().insert(source)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun roomConsumesOneReusableBufferIncludingTheShortTail() {
        val dao = database.hostsListItemDao()
        val counts = mutableListOf<Int>()
        val progress = mutableListOf<Long>()
        val recordingDao = object : HostListItemDao by dao {
            private var firstBuffer: List<HostListItem>? = null

            override fun insert(items: List<HostListItem>) {
                if (firstBuffer == null) firstBuffer = items
                assertSame(firstBuffer, items)
                counts.add(items.size)
                dao.insert(items)
            }
        }
        val input = buildString {
            repeat(4_001) { append("0.0.0.0 row-$it.example\n") }
        }
        val skipped = SourceLoader(source, 7).parse(input.reader().buffered(), recordingDao) { progress.add(it) }

        assertEquals(0, skipped)
        assertEquals(listOf(2_000, 2_000, 1), counts)
        assertEquals(listOf(2_000L, 2_000L, 1L), progress)
        assertEquals(4_001, dao.countSourceHostsForGeneration(source.id, 7))
        assertEquals(0, dao.countSourceHostsForGeneration(source.id, 0))
    }

    @Test
    fun failingFinalCallbackRollsBackSeenKeysSoTheSameUpdateCanRetry() {
        val dao = database.hostsListItemDao()
        val db = database.openHelper.writableDatabase
        val deduper = SqlUpdateDeduper(db)
        val loader = SourceLoader(source, 8)
        val line = "0.0.0.0 retry.example\n"
        val injected = IllegalStateException("final progress callback failed")
        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                loader.parse(line.reader().buffered(), dao, db, { throw injected }, deduper)
            }
            assertSame(injected, failure.cause?.cause)
            assertEquals(0L, deduper.count())
            assertEquals(0L, deduper.pendingCount())
            assertEquals(0, dao.countSourceHostsForGeneration(source.id, 8))

            assertEquals(0, loader.parse(line.reader().buffered(), dao, db, null, deduper))
            assertEquals(1L, deduper.count())
            assertEquals(1, dao.countSourceHostsForGeneration(source.id, 8))
        } finally {
            deduper.drop()
        }
    }

    @Test
    fun cancellationSurvivesAFinalCallbackThatConsumesTheWriterInterrupt() {
        val dao = database.hostsListItemDao()
        val db = database.openHelper.writableDatabase
        val deduper = SqlUpdateDeduper(db)
        val interruptedWriter = CountDownLatch(1)
        val task = FutureTask {
            val caller = Thread.currentThread()
            val input = "0.0.0.0 cancelled.example\n".reader().buffered()
            val failure = assertThrows(IllegalStateException::class.java) {
                SourceLoader(source, 9).parse(input, dao, db, {
                    caller.interrupt()
                    try {
                        // Only shutdownNow should release this wait. Simulate a callback that
                        // handles the interrupt without propagating it or restoring the flag.
                        CountDownLatch(1).await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        interruptedWriter.countDown()
                    }
                }, deduper)
            }
            assertTrue(failure.cause is InterruptedException)
            assertTrue(caller.isInterrupted)
        }
        try {
            Thread(task).start()
            task.get(10, TimeUnit.SECONDS)
            assertEquals(0L, interruptedWriter.count)
            assertEquals(0L, deduper.count())
            assertEquals(0L, deduper.pendingCount())
            assertEquals(0, dao.countSourceHostsForGeneration(source.id, 9))
        } finally {
            task.cancel(true)
            deduper.drop()
        }
    }
}
