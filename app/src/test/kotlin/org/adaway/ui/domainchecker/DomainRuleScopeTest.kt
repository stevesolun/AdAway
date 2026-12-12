package org.adaway.ui.domainchecker

import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.RuleKind
import org.adaway.ui.domainchecker.DomainCheckResult.AllowSource
import org.adaway.ui.domainchecker.DomainCheckResult.BlockingSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainRuleScopeTest {
    private val user = HostsSource.USER_SOURCE_ID
    private val host = "child.example.org"

    @Test
    fun onlyAnExactUserExceptionForThisHostCanBeRemoved() {
        val inherited = listOf(
            AllowSource(user + 1, "Filter", host, RuleKind.EXACT),
            AllowSource(user, "User", host, RuleKind.SUFFIX),
            AllowSource(user, "User", "*.example.org", RuleKind.EXACT),
            AllowSource(user, "User", "other.example.org", RuleKind.EXACT),
        )
        fun result(sources: List<AllowSource>) = DomainCheckResult(
            host, DomainCheckResult.Status.ALLOWED, true, emptyList(), sources, "",
        )

        assertFalse(result(inherited).hasRemovableAllow())
        val exact = AllowSource(user, "User", host.uppercase(), RuleKind.EXACT)
        assertTrue(result(inherited + exact).hasRemovableAllow())
    }

    @Test
    fun aSuffixRuleIsNotDeletableEvenAtItsApex() {
        assertFalse(BlockingSource(1, "User", true, host, RuleKind.SUFFIX).canDelete())
        assertFalse(BlockingSource(2, "Filter", false, host, RuleKind.EXACT).canDelete())
        assertTrue(BlockingSource(3, "User", true, host, RuleKind.EXACT).canDelete())
    }
}
