package org.adaway.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class VpnUpgradeNoticeTest {
    @Test
    fun remembersOnlyInterruptedRequests() {
        assertEquals(
            setOf(
                VpnStatus.RUNNING, VpnStatus.STARTING, VpnStatus.WAITING_FOR_NETWORK,
                VpnStatus.RECONNECTING, VpnStatus.RECONNECTING_NETWORK_ERROR,
            ),
            VpnStatus.entries.filter(VpnUpgradeNotice::wasRequested).toSet(),
        )
    }

    @Test
    fun noticeSurvivesReloadWithoutEnablingBackgroundRestarts() {
        val stored = VpnStatus.PAUSED_AFTER_UPGRADE.toCode()
        assertEquals(VpnStatus.PAUSED_AFTER_UPGRADE, VpnStatus.fromCode(stored))
        assertFalse(VpnStatus.fromCode(stored).isStarted)
        assertEquals(VpnStatus.STOPPED, VpnStatus.fromCode(-1))
        assertEquals(VpnStatus.entries.size, VpnStatus.entries.map { it.toCode() }.distinct().size)
    }
}
