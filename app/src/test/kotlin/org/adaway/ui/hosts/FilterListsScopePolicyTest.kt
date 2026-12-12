package org.adaway.ui.hosts

import android.content.SharedPreferences
import androidx.work.Data
import org.adaway.db.entity.HostsSource
import org.adaway.model.source.FilterListsDirectoryApi.ListSummary
import org.adaway.ui.hosts.FilterListsSubscribeAllWorker.CandidateOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class FilterListsScopePolicyTest {
    @Test
    fun explicitIdsNeverFallBackToDirectoryAndStillRespectCompatibility() {
        val safe = ListSummary(1, "Safe", null, intArrayOf(1), intArrayOf(), intArrayOf())
        val mixed = ListSummary(2, "Mixed", null, intArrayOf(1, 3), intArrayOf(), intArrayOf())
        val lists = listOf(safe, mixed)

        fun selected(ids: IntArray?) =
            FilterListsSubscribeAllWorker.filterListsForScope(lists, null, 0, 0, true, ids)

        assertEquals(listOf(safe), selected(null))
        assertTrue(selected(intArrayOf()).isEmpty())
        assertTrue(selected(intArrayOf(2, 99)).isEmpty())
        assertEquals(listOf(safe), selected(intArrayOf(2, 1, 1)))
    }

    @Test
    fun malformedStoredSelectionCannotBecomeAPartialOrInlineSubscription() {
        val input = Data.Builder()
            .putString(FilterListsSubscribeAllWorker.INPUT_SCOPE_TOKEN, "scope")
            .putIntArray(FilterListsSubscribeAllWorker.INPUT_LIST_IDS, intArrayOf(12))
            .build()
        for (invalid in listOf("0", "-1", " 2", "2x", "2147483648")) {
            val prefs = Proxy.newProxyInstance(
                SharedPreferences::class.java.classLoader,
                arrayOf(SharedPreferences::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "getString" -> "scope"
                    "contains" -> true
                    "getStringSet" -> setOf("7", invalid)
                    else -> error(method.name)
                }
            } as SharedPreferences
            val failure = assertThrows(IllegalStateException::class.java) {
                FilterListsSubscribeAllWorker.readScopeIds(prefs, input)
            }
            assertTrue(failure.cause is NumberFormatException)
        }
    }

    @Test
    fun bulkCandidatesCannotBypassRemoteUrlOrSyntaxPolicy() {
        val existing = mutableSetOf<String>()
        val pending = mutableListOf<HostsSource>()
        for (url in listOf(
            "content://documents.test/document/list",
            "http://source.test/list",
            "https://127.0.0.1/list",
            "https://[::1]/list",
            "https://source.test@192.168.1.2/list",
        )) {
            assertEquals(
                CandidateOutcome.SKIPPED_NO_URL,
                FilterListsSubscribeAllWorker.applyCandidate(existing, pending, null, intArrayOf(1), url),
            )
        }
        for (syntax in listOf(null, intArrayOf(), intArrayOf(1, 3))) {
            assertEquals(
                CandidateOutcome.SKIPPED_UNSUPPORTED,
                FilterListsSubscribeAllWorker.applyCandidate(
                    existing, pending, null, syntax, "https://source.test/list",
                ),
            )
        }
        assertTrue(existing.isEmpty())
        assertTrue(pending.isEmpty())
    }
}
