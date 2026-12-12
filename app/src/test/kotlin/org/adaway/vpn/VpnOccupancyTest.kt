package org.adaway.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnOccupancyTest {
    @Test
    fun disappearingSecondaryNetworkAllowsRestoreOnlyAfterAClearSnapshot() {
        var reads = 0
        assertTrue(VpnServiceControls.noActiveVpn {
            if (++reads == 1) sequenceOf(false, null) else sequenceOf(false)
        })
        assertEquals(2, reads)
    }

    @Test
    fun vpnOnEitherSnapshotBlocksRestoreEvenAlongsideUnknownNetworks() {
        var reads = 0
        assertFalse(VpnServiceControls.noActiveVpn {
            reads++
            sequenceOf(null, false, true)
        })
        assertEquals(1, reads)
        reads = 0
        assertFalse(VpnServiceControls.noActiveVpn {
            if (++reads == 1) sequenceOf(null) else sequenceOf(false, true)
        })
        assertEquals(2, reads)
    }

    @Test
    fun unresolvedOccupancyFailsClosedAfterOneRetry() {
        var reads = 0
        assertFalse(VpnServiceControls.noActiveVpn {
            if (++reads <= 2) sequenceOf(null, false) else emptySequence()
        })
        assertEquals(2, reads)
    }

    @Test
    fun completeSnapshotsIncludingOfflineDoNotNeedARetry() {
        for (snapshot in listOf(emptySequence(), sequenceOf(false, false))) {
            var reads = 0
            assertTrue(VpnServiceControls.noActiveVpn {
                reads++
                snapshot
            })
            assertEquals(1, reads)
        }
    }
}
