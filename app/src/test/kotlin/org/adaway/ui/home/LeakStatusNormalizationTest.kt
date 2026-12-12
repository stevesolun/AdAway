package org.adaway.ui.home

import org.adaway.model.adblocking.AdBlockMethod.UNDEFINED
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeakStatusNormalizationTest {
    @Test
    fun blankDnsIsKnownButMissingDnsRemainsUnknown() {
        val blank = LeakStatus.create(VPN, true, " \t\n", null, false, -1, "  ")
        assertEquals("", blank.privateDnsMode)
        assertNull(blank.privateDnsSpecifier)
        assertFalse(blank.isPrivateDnsUnknown())
        assertFalse(blank.isPrivateDnsActive())
        assertEquals(0, blank.excludedUserAppCount)
        assertEquals(LeakStatus.VPN_EXCLUDED_SYSTEM_NONE, blank.excludedSystemApps)
        assertFalse(blank.hasRisks())

        val missing = LeakStatus.create(VPN, true, null, null, false, 0, null)
        assertNull(missing.privateDnsMode)
        assertTrue(missing.hasPrivateDnsRisk())
        assertFalse(missing.hasVpnBypassRisk())
        assertEquals(1, missing.riskCount())
    }

    @Test
    fun normalizationKeepsJavaTrimBoundaries() {
        val status = LeakStatus.create(VPN, true, "\u0000off\u001f", " dns.example\t", false, 0, " none ")
        assertEquals(LeakStatus.PRIVATE_DNS_MODE_OFF, status.privateDnsMode)
        assertEquals("dns.example", status.privateDnsSpecifier)
        assertFalse(status.hasRisks())

        val nonBreakingSpace = LeakStatus.create(VPN, true, "off\u00a0", null, false, 0, null)
        assertTrue(nonBreakingSpace.hasPrivateDnsRisk())
    }

    @Test
    fun multipleBypassReasonsCountOnceAndOnlyForVpn() {
        val stopped = LeakStatus.create(VPN, false, "hostname", "dns.example", true, 2, " all ")
        assertEquals("all", stopped.excludedSystemApps)
        assertTrue(stopped.hasVpnBypassRisk())
        assertEquals(4, stopped.riskCount())

        val unconfigured = LeakStatus.create(UNDEFINED, false, "hostname", "dns.example", true, 2, "all")
        assertTrue(unconfigured.hasProtectionModeRisk())
        assertTrue(unconfigured.hasDohRisk())
        assertFalse(unconfigured.hasVpnBypassRisk())
        assertEquals(2, unconfigured.riskCount())
    }
}
