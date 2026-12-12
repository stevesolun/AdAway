package org.adaway.ui.lists.type

import org.adaway.util.RegexUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostRuleInputTest {
    @Test
    fun mixedLineEndingsSkipBlankLinesAndKeepTheInputOrder() {
        val text = "  first.invalid\t\r\n \r\n\tsecond.invalid \nfirst.invalid\n"
        assertEquals(
            listOf("first.invalid", "second.invalid", "first.invalid"),
            parseHostnames(text, RegexUtils::isValidHostname),
        )
        assertNull(parseHostnames("  \t\n\r\n ", RegexUtils::isValidHostname))
    }

    @Test
    fun oneInvalidLineRejectsTheWholeBatch() {
        val input = "first.invalid\nnot a host\nlast.invalid"
        assertNull(parseHostnames(input, RegexUtils::isValidHostname))
        assertNull(parseHostnames(input, RegexUtils::isValidWildcardHostname))
    }

    @Test
    fun wildcardRulesAreAllowedOnlyUnderTheWildcardPolicyAndWithinTheRawLimit() {
        val input = "plain.invalid\r\n *.allowed.invalid "
        assertNull(parseHostnames(input, RegexUtils::isValidHostname))
        assertEquals(
            listOf("plain.invalid", "*.allowed.invalid"),
            parseHostnames(input, RegexUtils::isValidWildcardHostname),
        )
        val base = "example.invalid"
        val longPattern = base + "*".repeat(RegexUtils.MAX_HOSTNAME_LENGTH + 1 - base.length)
        assertNull(parseHostnames("plain.invalid\n$longPattern", RegexUtils::isValidWildcardHostname))
    }
}
