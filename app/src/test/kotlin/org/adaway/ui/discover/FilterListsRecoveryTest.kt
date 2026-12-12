package org.adaway.ui.discover

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterListsRecoveryTest {
    @Test
    fun legacyRecoveryKeepsAllIdsInFirstSeenOrderBeyondTheDialogCap() {
        val ledger = buildString {
            for (id in 6000 downTo 1) {
                append("SKIPPED_NO_URL\t$id\tRetry $id\t\n")
                append("SKIPPED_UNSUPPORTED\t${id + 6000}\tReview $id\t\n")
            }
            append("SKIPPED_NO_URL\t42\tDuplicate\t\n")
            append("SKIPPED_UNSUPPORTED\t2147483648\tOverflow\t\n")
        }
        assertArrayEquals(IntArray(6000) { 6000 - it }, DiscoverFilterListsFragment.parseRetryableNoUrlIds(ledger))
        assertArrayEquals(IntArray(6000) { 12000 - it }, DiscoverFilterListsFragment.parseUnsupportedIds(ledger))

        val message = DiscoverFilterListsFragment.formatLastRunReviewMessage(ledger, 12002, false)
        assertTrue(message.contains("Unsupported - Review 5961"))
        assertFalse(message.contains("Retry 5960"))
        assertTrue(message.endsWith("+11922 more"))
    }

    @Test
    fun trailingNewlinesDoNotConsumeHiddenOutcomeCount() {
        val ledger = "ALREADY\t9\t\thttps://example.invalid/hosts\nNEW_STATUS\t0\t\t\n\n"
        assertEquals(
            "Already - List 9\nhttps://example.invalid/hosts\nNEW_STATUS - Unknown list\n+1 more",
            DiscoverFilterListsFragment.formatLastRunReviewMessage(ledger, 3, false),
        )
    }
}
