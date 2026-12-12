package org.adaway.model.backup

import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupRoundTripTest {
    @Test
    fun legacyRulesSurviveExportAndReimportWithTheirKindsAndEnabledFlags() {
        val original = BackupFormat.parseBackup(
            JSONObject(
                """
                {
                  "sources": [],
                  "blocked": [{"host":"EXAMPLE.COM","enabled":false,"kind":"\tSuFfIx "}],
                  "allowed": [{"host":"*.example.com","enabled":true}],
                  "redirected": [{"host":"other.example","enabled":true,"redirect":"8.8.8.8"}]
                }
                """.trimIndent(),
            ),
        )
        val (blocked, allowed, redirected) = original.hosts
        assertEquals(ListType.BLOCKED, blocked.type)
        assertEquals("example.com", blocked.host)
        assertEquals(RuleKind.SUFFIX, blocked.kind)
        assertFalse(blocked.isEnabled)
        assertEquals(ListType.ALLOWED, allowed.type)
        assertEquals(RuleKind.EXACT, allowed.kind)
        assertEquals("*.example.com", allowed.host)
        assertNull(allowed.redirection)
        assertEquals(ListType.REDIRECTED, redirected.type)
        assertEquals("8.8.8.8", redirected.redirection)
        assertTrue(original.hosts.all { it.sourceId == HostsSource.USER_SOURCE_ID })

        val source = HostsSource().apply {
            label = "Local \u00e9xample\nlist"
            url = "content://provider.example/document/hosts"
            isEnabled = false
            isAllowEnabled = true
            isRedirectEnabled = true
        }
        val exported = BackupExporter.makeBackup(original.hosts.reversed(), listOf(source))
        val serialized = BackupFormat.serializeBackup(exported)
        val document = JSONObject(BackupImporter.readBackup(serialized.reader()))
        assertEquals("suffix", document.getJSONArray("blocked").getJSONObject(0).getString("kind"))
        val wildcard = document.getJSONArray("allowed").getJSONObject(0)
        assertEquals("exact", wildcard.getString("kind"))
        assertFalse(wildcard.has("redirect"))
        assertTrue(document.getJSONArray("sources").getJSONObject(0).getBoolean("redirect"))

        val restored = BackupFormat.parseBackup(document)
        assertEquals(original.hosts, restored.hosts)
        val restoredSource = restored.sources.single()
        assertEquals(source.label, restoredSource.label)
        assertEquals(source.url, restoredSource.url)
        assertFalse(restoredSource.isEnabled)
        assertTrue(restoredSource.isAllowEnabled)
        assertFalse(restoredSource.isRedirectEnabled)
    }

    @Test
    fun ruleKindRetainsJavaTrimBoundaries() {
        val host = JSONObject().put("host", "example.com").put("enabled", true)
        host.put("kind", "\u00a0suffix\u00a0")
        assertThrows(JSONException::class.java) { BackupFormat.hostFromJson(host, ListType.BLOCKED) }
    }

    @Test
    fun emptyRedirectIsOmittedButPrivateRedirectIsRejectedEvenOnBlockedRules() {
        val host = JSONObject().put("host", "example.com").put("enabled", true)
        val blocked = BackupFormat.hostFromJson(host, ListType.BLOCKED)
        blocked.redirection = ""
        assertFalse(BackupFormat.hostToJson(blocked).has("redirect"))

        host.put("redirect", "127.0.0.1")
        assertThrows(JSONException::class.java) { BackupFormat.hostFromJson(host, ListType.BLOCKED) }
    }
}
