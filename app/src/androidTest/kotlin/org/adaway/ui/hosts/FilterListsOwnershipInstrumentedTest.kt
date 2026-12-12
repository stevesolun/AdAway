package org.adaway.ui.hosts

import org.adaway.db.DbTest
import org.adaway.db.entity.HostsSource
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker.SubscribeAllRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterListsOwnershipInstrumentedTest : DbTest() {
    private val moved = "https://directory.test/new"

    @Test
    fun disabledManualUrlIsAConflictNotAnOwnedSubscription() {
        externalHostSource.isEnabled = false
        hostsSourceDao.update(externalHostSource)
        val recorder = SubscribeAllRecorder.create(db)
        recorder.accept(56, "Manual collision", intArrayOf(1), externalHostSource.url)
        recorder.flush()
        val output = recorder.finish(false)
        assertEquals(0, output.getInt(FilterListsSubscribeAllWorker.OUTPUT_ALREADY, -1))
        assertEquals(0, output.getInt(FilterListsSubscribeAllWorker.OUTPUT_SUBSCRIBED, -1))
        assertEquals(1, output.getInt(FilterListsSubscribeAllWorker.OUTPUT_CONFLICTS, -1))
        assertTrue(recorder.getOutcomeLedger().startsWith("SKIPPED_CONFLICT\t56\t"))
        assertEquals(1, recorder.getReviewCount())
        assertTrue(recorder.copyNoUrlIds().isEmpty())
        val preserved = hostsSourceDao.getAll().single()
        assertFalse(preserved.isEnabled)
        assertNull(preserved.filterListId)
    }

    @Test
    fun manualInsertAfterResolutionWinsAndIsNotCountedAsAnAddition() {
        val recorder = SubscribeAllRecorder.create(db)
        recorder.accept(23, "Would be added", intArrayOf(1), moved)
        recorder.accept(24, "Separate", intArrayOf(1), "https://directory.test/other")
        hostsSourceDao.insert(HostsSource().apply {
            label = "My source"
            url = moved
        })
        recorder.flush()
        assertEquals(1, recorder.getSubscribed())
        assertEquals(1, recorder.getConflicts())
        assertEquals(0, recorder.getAlready())
        assertEquals(2, recorder.getOutcomeCount())
        val saved = hostsSourceDao.getByUrl(moved).get()
        assertEquals("My source", saved.label)
        assertNull(saved.filterListId)
        assertEquals(24, hostsSourceDao.getByUrl("https://directory.test/other").get().filterListId)
    }

    @Test
    fun sameIdAtAnotherUrlIsCheckedAtCommitAndDoesNotDuplicateTheSubscription() {
        val recorder = SubscribeAllRecorder.create(db)
        recorder.accept(13, "Moved", intArrayOf(1), moved)
        externalHostSource.filterListId = 13 // ID-only legacy subscription.
        hostsSourceDao.update(externalHostSource)
        recorder.flush()
        assertEquals(0, recorder.getSubscribed())
        assertEquals(1, recorder.getAlready())
        assertFalse(hostsSourceDao.getByUrl(moved).isPresent)
        assertEquals(externalHostSource.id, hostsSourceDao.getAll().single().id)
    }

    @Test
    fun staleSelectedUrlDoesNotReserveAnIdOrClaimAPersonalList() {
        externalHostSource.filterListId = 83
        externalHostSource.filterListSelectedUrl = moved
        hostsSourceDao.update(externalHostSource)
        val recorder = SubscribeAllRecorder.create(db)
        recorder.accept(83, "Original", intArrayOf(1), moved)
        recorder.accept(84, "Alias", intArrayOf(1), moved)
        recorder.flush()
        assertEquals(1, recorder.getSubscribed())
        assertEquals(1, recorder.getConflicts())
        assertEquals(83, hostsSourceDao.getByUrl(moved).get().filterListId)
        assertEquals(externalHostSource.id, hostsSourceDao.getByUrl(externalHostSource.url).get().id)
    }
}
