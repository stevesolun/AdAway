package org.adaway.ui.lists

import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.db.entity.RuleKind.EXACT
import org.adaway.db.entity.RuleKind.SUFFIX
import org.adaway.ui.domainchecker.DomainNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RuleInputTest {
    @Test
    fun internationalizedNamesUseTheCheckerKeyWithoutConvertingWildcardsIntoLabels() {
        val name = "B\u00dcCHER.example"
        val ascii = "xn--bcher-kva.example"
        assertEquals(ascii, DomainNormalizer.normalize(name))
        assertEquals(ascii, RuleInput.hostname(name))
        assertEquals(ascii, RuleInput.hostname("b\u00fccher\u3002EXAMPLE"))
        assertEquals("*.$ascii", RuleInput.validatedHost(ALLOWED, EXACT, "*.$name", null))
        assertNull(RuleInput.validatedHost(ALLOWED, EXACT, "b*\u00fccher.example", null))
        assertNull(RuleInput.hostname("\u00fc".repeat(60) + ".example"))
        assertNull(RuleInput.hostname("https://$name/path"))
    }

    @Test
    fun wildcardsAreForExactAllowPatternsOnly() {
        val pattern = "*.example.invalid"
        assertEquals(pattern, RuleInput.validatedHost(ALLOWED, EXACT, pattern, null))
        assertNull(RuleInput.validatedHost(ALLOWED, SUFFIX, pattern, null))
        assertNull(RuleInput.validatedHost(BLOCKED, EXACT, pattern, null))
        assertNull(RuleInput.hostname(pattern))
        assertNull(RuleInput.hostname("printer"))
    }

    @Test
    fun nonPublicRedirectsAndMismatchedTargetsCannotBeQueued() {
        val name = "target.invalid"
        assertNull(RuleInput.validatedHost(REDIRECTED, EXACT, name, "127.0.0.1"))
        assertNull(RuleInput.validatedHost(REDIRECTED, EXACT, name, null))
        assertNull(RuleInput.validatedHost(ALLOWED, EXACT, name, "8.8.8.8"))
        assertEquals(name, RuleInput.validatedHost(REDIRECTED, EXACT, name, "8.8.8.8"))
    }
}
