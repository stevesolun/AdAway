package org.adaway.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class HostnamesTest {
    @Test
    fun onlyAsciiCapitalsTriggerRootCaseConversion() {
        val lowercase = "ads.example.test"
        val nonAscii = "\u00c4.example.test"
        assertSame(lowercase, Hostnames.normalize(lowercase))
        assertSame(nonAscii, Hostnames.normalize(nonAscii))
        assertEquals("\u00e4.i.test", Hostnames.normalize("\u00c4.I.TEST"))
    }

    @Test
    fun reverseKeysNormalizeAndSkipEmptyLabels() {
        assertEquals("test.example.ads", Hostnames.reverseLabels(".Ads..EXAMPLE.Test."))
        assertEquals("localhost", Hostnames.reverseLabels("LOCALHOST"))
        assertEquals("", Hostnames.reverseLabels("..."))
        assertEquals("", Hostnames.reverseLabels(""))
    }
}
