package org.adaway.ui.discover

import org.adaway.db.entity.HostsSource
import org.adaway.model.source.FilterListsDirectoryApi.ListSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectorySubscriptionsTest {
    private val url = "https://example.test/hosts"
    private val owned = RemovalTarget(7, url, 42, url)

    @Test
    fun lateResolutionCannotPublishAfterOffOrConsumeTheNextOn() {
        val first = DiscoverFilterListsFragment.PendingAddition()
        assertTrue(first.cancel())
        val second = DiscoverFilterListsFragment.PendingAddition()
        second.publish(owned)
        assertThrows(DiscoverFilterListsFragment.PendingAddition.Cancelled::class.java) {
            first.publish(owned.copy(sourceId = 8))
        }
        assertNull(first.saved)
        assertFalse(second.cancel())
        assertEquals(owned, second.saved)
    }

    @Test
    fun manualAndEditedRowsCannotClaimAnIdOrItsPreviouslySelectedUrl() {
        val ambiguous = listOf(
            owned.copy(listId = null, selectedUrl = null),
            owned.copy(listId = null),
            owned.copy(listId = 0),
            owned.copy(url = "https://example.test/other"),
            owned.copy(url = "https://example.test/Hosts"),
            owned.copy(sourceId = HostsSource.USER_SOURCE_ID),
            owned.copy(url = "", selectedUrl = null),
        )
        for (target in ambiguous) assertFalse(target.fromDirectory)
        val subscriptions = DirectorySubscriptions(ambiguous)
        assertNull(subscriptions[42])
        assertTrue(subscriptions.byUrl.isEmpty())
    }

    @Test
    fun anAliasDoesNotInheritSubscriptionAndLegacyIdOnlyRowsRemainManageable() {
        val legacy = owned.copy(selectedUrl = null)
        val subscriptions = DirectorySubscriptions(listOf(legacy))
        assertEquals(legacy, subscriptions[42])
        assertNull(subscriptions[43])
        val summaries = listOf(42, 43).map { ListSummary(it, null, null, intArrayOf(1), null, null) }
        assertEquals(
            FilterListsSubscriptionState.PARTIAL,
            FilterListsSubscriptionState.resolve(summaries, { subscriptions[it]?.url }, subscriptions.byUrl.keys),
        )
    }

    @Test
    fun committedAdditionIsReversibleButCannotDisplaceANewerOwner() {
        val subscriptions = DirectorySubscriptions().withAdded(owned)
        assertEquals(owned, subscriptions[42])
        assertNull(subscriptions.without(setOf(owned))[42])
        val moved = "https://example.test/new"
        val replacement = owned.copy(sourceId = 8, url = moved, selectedUrl = moved)
        val newer = DirectorySubscriptions(listOf(replacement)).withAdded(owned)
        assertEquals(replacement, newer[42])
        assertNull(newer.byUrl[url])
        assertNull(subscriptions.withAdded(owned.copy(listId = 43))[43])
    }

    @Test
    fun delayedCommitCannotHideAReplacementAtTheSameUrl() {
        val replacement = owned.copy(sourceId = 8)
        val subscriptions = DirectorySubscriptions(listOf(replacement))
        assertEquals(replacement, subscriptions.without(setOf(owned))[42])
        assertNull(subscriptions.without(setOf(replacement))[42])
    }

    @Test
    fun removeAllRetainsEveryOwnedRowEvenWhenTheDirectoryReusesAnId() {
        val other = "https://example.test/second"
        val another = owned.copy(sourceId = 8, url = other, selectedUrl = other)
        val subscriptions = DirectorySubscriptions(listOf(owned, another))
        assertEquals(setOf(owned, another), subscriptions.byUrl.values.toSet())
        assertEquals(owned, subscriptions.without(setOf(another))[42])
    }
}
