package org.adaway.model.adblocking

import org.adaway.model.adblocking.AdBlockMethod.ROOT
import org.adaway.model.adblocking.AdBlockMethod.UNDEFINED
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AdBlockMethodTest {
    @Test
    fun persistedCodesRoundTripWithoutDependingOnEnumOrder() {
        for ((code, method) in mapOf(0 to UNDEFINED, 1 to ROOT, 2 to VPN)) {
            assertEquals(code, method.toCode())
            assertSame(method, AdBlockMethod.fromCode(code))
        }
    }

    @Test
    fun unknownPreferencesDoNotEnableProtection() {
        for (code in listOf(Int.MIN_VALUE, -1, 3, Int.MAX_VALUE)) {
            assertSame(UNDEFINED, AdBlockMethod.fromCode(code))
        }
    }
}
