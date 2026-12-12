package org.adaway.util

import org.adaway.db.entity.ListType
import org.adaway.model.backup.BackupFormat
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegexUtilsRedirectTest {
    @Test
    fun uniqueLocalAddressesAreValidLiteralsButNeverRedirectTargets() {
        for (ip in listOf("fc00::", "FC80::1", "fd00::1", "fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff")) {
            assertTrue(ip, RegexUtils.isValidIP(ip))
            assertTrue(ip, RegexUtils.isPrivateOrReservedIp(ip))
            assertFalse(ip, RegexUtils.isValidRedirectIp(ip))
            assertThrows(JSONException::class.java) { restore(ip) }
        }
    }

    @Test
    fun specialUseAndPrivateTranslatedAddressesAreNeverRedirectTargets() {
        for (ip in listOf("0.0.0.3", "100.64.0.1", "100.127.255.255", "198.18.0.1", "192.0.2.1",
            "255.255.255.255", "::ffff:127.0.0.2", "2001:db8::50", "64:ff9b::c0a8:101")) {
            assertTrue(ip, RegexUtils.isValidIP(ip))
            assertTrue(ip, RegexUtils.isPrivateOrReservedIp(ip))
            assertFalse(ip, RegexUtils.isValidRedirectIp(ip))
            assertThrows(JSONException::class.java) { restore(ip) }
        }
    }

    @Test
    fun publicRedirectsStillRoundTripThroughBackupValidation() {
        for (ip in listOf("2606:4700:4700::1111", "1.1.1.1", "64:ff9b::808:808", "100.128.0.1")) {
            assertFalse(ip, RegexUtils.isPrivateOrReservedIp(ip))
            assertTrue(ip, RegexUtils.isValidRedirectIp(ip))
            assertEquals(ip, restore(ip).redirection)
        }
    }

    private fun restore(ip: String) = BackupFormat.hostFromJson(
        JSONObject().put("host", "ads.example").put("redirect", ip).put("enabled", true),
        ListType.REDIRECTED,
    )
}
