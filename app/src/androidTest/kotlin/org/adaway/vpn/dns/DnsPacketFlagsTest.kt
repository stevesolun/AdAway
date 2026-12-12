package org.adaway.vpn.dns

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Record
import org.xbill.DNS.Section
import org.xbill.DNS.Type

@RunWith(AndroidJUnit4::class)
class DnsPacketFlagsTest {
    @Test
    fun localRepliesPreserveRequestFlagsButNeverClaimAuthenticationOrAuthority() {
        for (rd in listOf(false, true)) {
            for (cd in listOf(false, true)) {
                val query = Message(42).apply {
                    val question = Record.newRecord(Name("test.invalid."), Type.A, DClass.IN)
                    addRecord(question, Section.QUESTION)
                    if (rd) header.setFlag(Flags.RD.toInt())
                    if (cd) header.setFlag(Flags.CD.toInt())
                    header.setFlag(Flags.AD.toInt())
                    header.setFlag(Flags.AA.toInt())
                }
                for (reply in listOf(
                    DnsPacketProxy.createBlockedResponse(query),
                    DnsPacketProxy.createRedirectResponse(query, "192.0.2.9"),
                )) {
                    val header = Message(reply.toWire()).header
                    assertTrue(header.getFlag(Flags.QR.toInt()))
                    assertTrue(header.getFlag(Flags.RA.toInt()))
                    assertEquals(rd, header.getFlag(Flags.RD.toInt()))
                    assertEquals(cd, header.getFlag(Flags.CD.toInt()))
                    assertFalse(header.getFlag(Flags.AD.toInt()))
                    assertFalse(header.getFlag(Flags.AA.toInt()))
                }
            }
        }
    }
}
