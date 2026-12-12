package org.adaway.ui.lists

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.AdAwayApplication
import org.adaway.db.DbTest
import org.adaway.db.entity.HostsSource.Companion.USER_SOURCE_ID
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.db.entity.RuleKind.SUFFIX
import org.adaway.model.backup.BackupExporter
import org.adaway.model.backup.BackupFormat
import org.adaway.model.backup.BackupImporter
import org.adaway.model.vpn.VpnModel
import org.adaway.ui.domainchecker.DomainNormalizer
import org.adaway.ui.log.LogViewModel
import org.adaway.util.AppExecutors
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RuleWritesInstrumentedTest : DbTest() {
    private lateinit var rules: ListsViewModel
    private lateinit var log: LogViewModel
    private lateinit var vpn: VpnModel
    private var invalidations = 0
    private val host = "rules.invalid"

    @Before
    fun createModels() {
        vpn = object : VpnModel(ApplicationProvider.getApplicationContext(), hostEntryDao) {
            override fun apply() = error("A rule write must not request VPN startup")
        }
        val app = object : AdAwayApplication() {
            override fun getAdBlockModel() = vpn
            override fun invalidateVpnRulesCache() {
                invalidations++
                vpn.invalidateRulesCache()
            }
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            rules = ListsViewModel(app, db)
            log = LogViewModel(app, db)
        }
    }

    @Test
    fun addingAnExceptionAgainUsesItsOwnRowRegardlessOfRestoreOrder() {
        insertBlockedHost(host, USER_SOURCE_ID)
        insertAllowedHost(host, USER_SOURCE_ID)
        BackupImporter.importBackup(db, backup())
        val reverse = "reversed.invalid"
        insertAllowedHost(reverse, USER_SOURCE_ID)
        insertBlockedHost(reverse, USER_SOURCE_ID)
        for (name in listOf(host, reverse)) {
            val original = hostListItemDao.getExactEntriesForHost(name).associateBy { it.type }
            val exception = original.getValue(ALLOWED)
            exception.isEnabled = false
            hostListItemDao.update(exception)
            settle { assertTrue(rules.addListItem(ALLOWED, name, null)) }
            settle { assertTrue(rules.addListItem(ALLOWED, name, null)) }
            val after = hostListItemDao.getExactEntriesForHost(name)
            assertEquals(2, after.size)
            assertEquals(original.getValue(BLOCKED), after.single { it.type == BLOCKED })
            assertEquals(exception.id, after.single { it.type == ALLOWED && it.isEnabled }.id)
            assertEquals(ALLOWED, vpn.getEntry(name)?.type)
            settle { rules.removeListItem(after.single { it.type == ALLOWED }) }
            assertEquals(BLOCKED, vpn.getEntry(name)?.type)
        }
    }

    @Test
    fun moveOntoExistingPersonalRuleKeepsDestinationAndCombinesEnabledState() {
        for (from in listOf(ALLOWED, BLOCKED)) {
            for ((moving, existing) in listOf(true to true, true to false, false to true, false to false)) {
                val name = "move-${from.name.lowercase()}-$moving-$existing.invalid"
                insertBlockedHost(name, USER_SOURCE_ID)
                insertAllowedHost(name, USER_SOURCE_ID)
                val pair = hostListItemDao.getExactEntriesForHost(name)
                val source = pair.single { it.type == from }
                val destination = pair.single { it.type != from }
                source.isEnabled = moving
                destination.isEnabled = existing
                hostListItemDao.update(source)
                hostListItemDao.update(destination)

                val before = invalidations
                settle { rules.moveListItem(source) }
                val merged = hostListItemDao.getExactEntriesForHost(name).single()
                assertEquals(destination.id, merged.id)
                assertEquals(destination.type, merged.type)
                assertEquals(moving || existing, merged.isEnabled)
                assertNull(hostListItemDao.getById(source.id))
                assertEquals(before + 1, invalidations)
                val active = hostsSourceDao.getById(USER_SOURCE_ID).get().activeRuleCount
                assertEquals(if (merged.isEnabled) 1 else 0, active)
                assertEquals(if (merged.isEnabled) merged.type else ALLOWED, vpn.getEntry(name)?.type)
                settle { rules.removeListItem(merged) }
                assertTrue(hostListItemDao.getExactEntriesForHost(name).isEmpty())
                assertEquals(ALLOWED, vpn.getEntry(name)?.type)
            }
        }
    }

    @Test
    fun moveDoesNotMergeIntoDownloadedOrSuffixSiblings() {
        insertAllowedHost(host, USER_SOURCE_ID)
        insertBlockedHost(host, EXTERNAL_SOURCE_ID)
        insertSuffixBlockedHost(host, USER_SOURCE_ID, 0)
        val exact = hostListItemDao.getExactEntriesForHost(host)
        val personal = exact.single { it.sourceId == USER_SOURCE_ID }
        val downloaded = exact.single { it.sourceId == EXTERNAL_SOURCE_ID }
        val suffix = hostListItemDao.getSuffixEntriesForHost(host).single()

        settle { rules.moveListItem(personal) }
        assertEquals(BLOCKED, hostListItemDao.getById(personal.id)?.type)
        assertEquals(downloaded, hostListItemDao.getById(downloaded.id))
        assertEquals(suffix, hostListItemDao.getById(suffix.id))
    }

    @Test
    fun overridingDownloadedRedirectLeavesPersonalTargetAndIdentityUntouched() {
        insertRedirectedHost(host, "8.8.8.8", USER_SOURCE_ID)
        insertRedirectedHost(host, "1.1.1.1", EXTERNAL_SOURCE_ID)
        val personal = hostListItemDao.getUserList().single()
        val downloaded = hostListItemDao.getExactEntriesForHost(host).single { it.sourceId == EXTERNAL_SOURCE_ID }
        settle { rules.moveListItem(downloaded) }
        assertFalse(requireNotNull(hostListItemDao.getById(downloaded.id)).isEnabled)
        assertEquals(personal, hostListItemDao.getById(personal.id))
        assertEquals(setOf(REDIRECTED, ALLOWED), hostListItemDao.getUserList().map { it.type }.toSet())
        assertEquals("8.8.8.8", vpn.getEntry(host)?.redirection)
    }

    @Test
    fun suffixOverrideRejectsWildcardEditAndExactSiblingDeletionPreservesChildren() {
        insertSuffixBlockedHost(host, EXTERNAL_SOURCE_ID, 0)
        val downloaded = hostListItemDao.getSuffixEntriesForHost(host).single()
        settle { rules.moveListItem(downloaded) }
        val suffix = hostListItemDao.getUserList().single()
        assertEquals(SUFFIX, suffix.kind)
        assertEquals(ALLOWED, suffix.type)
        settle { assertFalse(rules.updateListItem(suffix, "*.$host", null)) }
        assertEquals(suffix, hostListItemDao.getById(suffix.id))
        assertEquals(host, BackupFormat.parseBackup(backup()).hosts.single().host)
        settle { rules.moveListItem(suffix) }
        settle { assertTrue(rules.addListItem(BLOCKED, host, null)) }
        val exact = hostListItemDao.getExactEntriesForHost(host).single()
        settle { rules.removeListItem(exact) }
        assertEquals(suffix.id, hostListItemDao.getUserList().single().id)
        assertEquals(BLOCKED, vpn.getEntry("child.$host")?.type)
    }

    @Test
    fun failedPasteRollsBackRowsAndCountersThenRetriesOnceWithoutReparsing() {
        val connection = db.openHelper.writableDatabase
        val names = listOf(host, "second.invalid", "RULES.invalid")
        val warm = requireNotNull(vpn.getEntry(host))
        connection.execSQL(
            "CREATE TRIGGER reject_second BEFORE INSERT ON hosts_lists WHEN NEW.host = 'second.invalid' " +
                "BEGIN SELECT RAISE(ABORT, 'test write failure'); END",
        )
        try {
            settle { assertTrue(rules.addListItems(BLOCKED, names)) }
            assertTrue(hostListItemDao.getUserList().isEmpty())
            assertEquals(0, hostsSourceDao.getById(USER_SOURCE_ID).get().activeRuleCount)
            assertEquals(false, rules.getModelChanged().value)
            assertEquals(0, invalidations)
            assertSame(warm, vpn.getEntry(host))
        } finally {
            connection.execSQL("DROP TRIGGER reject_second")
        }
        val failure = requireNotNull(rules.writeFailure.value)
        settle {
            rules.resolveFailure(failure, retry = true)
            rules.resolveFailure(failure, retry = true)
        }
        assertNull(rules.writeFailure.value)
        assertEquals(2, hostListItemDao.getUserList().size)
        assertEquals(2, hostsSourceDao.getById(USER_SOURCE_ID).get().activeRuleCount)
        assertEquals(1, invalidations)
        assertEquals(true, rules.getModelChanged().value)
        assertEquals(BLOCKED, vpn.getEntry(host)?.type)
    }

    @Test
    fun failedStatsUpdateRestoresDeletedRuleAndDoesNotConsumeAnEarlierApply() {
        settle { assertTrue(rules.addListItem(BLOCKED, host, null)) }
        val original = hostListItemDao.getUserList().single()
        val warm = requireNotNull(vpn.getEntry(host))
        val connection = db.openHelper.writableDatabase
        connection.execSQL(
            "CREATE TRIGGER reject_stats BEFORE UPDATE OF active_rule_count ON hosts_sources " +
                "WHEN OLD.id = $USER_SOURCE_ID BEGIN SELECT RAISE(ABORT, 'test stats failure'); END",
        )
        try {
            settle { rules.removeListItem(original) }
            assertEquals(listOf(original), hostListItemDao.getUserList())
            assertEquals(1, hostsSourceDao.getById(USER_SOURCE_ID).get().activeRuleCount)
            assertSame(warm, vpn.getEntry(host))
            assertEquals(1, invalidations)
            assertEquals(true, rules.getModelChanged().value)
        } finally {
            connection.execSQL("DROP TRIGGER reject_stats")
        }
        val failure = requireNotNull(rules.writeFailure.value)
        settle {
            rules.resolveFailure(failure, retry = false)
            rules.resolveFailure(failure, retry = true)
        }
        assertEquals(listOf(original), hostListItemDao.getUserList())
        assertNull(rules.writeFailure.value)
        assertEquals(true, rules.getModelChanged().value)
        settle {
            rules.beginApply()
            assertEquals(false, rules.getModelChanged().value)
            rules.setItemEnabled(original, false)
        }
        assertEquals(true, rules.getModelChanged().value)
        assertEquals(ALLOWED, vpn.getEntry(host)?.type)
    }

    @Test
    fun logRejectsNonRulesBeforeReplacementAndRefreshesWarmDecisionsWithoutAnActivity() {
        insertBlockedHost(host, USER_SOURCE_ID)
        val original = hostListItemDao.getUserList().single()
        val warm = requireNotNull(vpn.getEntry(host))
        assertEquals(BLOCKED, warm.type)
        settle {
            log.addListItem("printer", BLOCKED, null)
            log.addListItem("*.$host", ALLOWED, null)
            log.addListItem(host, REDIRECTED, "127.0.0.1")
        }
        assertEquals(false, log.getRuleSaved().value)
        assertEquals(false, log.applyPending.value)
        assertEquals(listOf(original), hostListItemDao.getUserList())
        assertSame(warm, vpn.getEntry(host))
        assertEquals(host, BackupFormat.parseBackup(backup()).hosts.single().host)
        settle { log.addListItem(host, ALLOWED, null) }
        assertEquals(ALLOWED, vpn.getEntry(host)?.type)
        settle { log.removeListItem(host, ALLOWED) }
        assertEquals(BLOCKED, vpn.getEntry(host)?.type)
        assertEquals(listOf(original), hostListItemDao.getUserList())
        assertEquals(2, invalidations)
    }

    @Test
    fun logOverrideAndUndoLeaveDisabledPersonalRulesIntact() {
        insertRedirectedHost(host, "8.8.8.8", USER_SOURCE_ID)
        insertAllowedHost(host, USER_SOURCE_ID)
        val disabled = hostListItemDao.getUserList()
        for (rule in disabled) {
            rule.isEnabled = false
            hostListItemDao.update(rule)
        }

        settle { log.addListItem(host, REDIRECTED, "1.1.1.1") }
        assertEquals("1.1.1.1", vpn.getEntry(host)?.redirection)
        settle { log.addListItem(host, BLOCKED, null) }
        assertEquals(BLOCKED, vpn.getEntry(host)?.type)
        val block = hostListItemDao.getUserList().single { it.isEnabled }
        settle { log.addListItem(host, ALLOWED, null) }
        assertEquals(ALLOWED, vpn.getEntry(host)?.type)
        settle { log.removeListItem(host, ALLOWED) }
        assertEquals(BLOCKED, vpn.getEntry(host)?.type)
        assertEquals(block, hostListItemDao.getById(block.id))
        settle { log.removeListItem(host, BLOCKED) }
        assertEquals(ALLOWED, vpn.getEntry(host)?.type)
        assertEquals(disabled.size, hostListItemDao.getUserList().size)
        for (rule in disabled) assertEquals(rule, hostListItemDao.getById(rule.id))
    }

    @Test
    fun logRemovalUsesTheCanonicalNameButStillPermitsLegacySingleLabels() {
        val unicode = "b\u00fccher.example"
        val key = requireNotNull(DomainNormalizer.normalize(unicode))
        insertBlockedHost("printer", USER_SOURCE_ID)
        vpn.setRecordingLogs(true)
        vpn.getEntry(unicode)
        vpn.getEntry("printer")
        vpn.setRecordingLogs(false)
        settle { log.addListItem(unicode, BLOCKED, null) }
        val rows = requireNotNull(log.getLogs().value)
        assertEquals(setOf(unicode, "printer"), rows.map { it.getHost() }.toSet())
        assertTrue(rows.all { it.getType() == BLOCKED && it.isRemovable() })
        assertEquals(BLOCKED, vpn.getEntry(key)?.type)
        settle {
            log.removeListItem(unicode, BLOCKED)
            log.removeListItem("printer", BLOCKED)
        }
        assertTrue(hostListItemDao.getUserList().isEmpty())
        assertEquals(ALLOWED, vpn.getEntry(key)?.type)
        assertEquals(ALLOWED, vpn.getEntry("printer")?.type)
    }

    @Test
    fun internationalizedInputAndAsciiAliasShareOneBackupAndRuntimeKey() {
        val unicode = "b\u00fccher.example"
        val key = requireNotNull(DomainNormalizer.normalize(unicode))
        settle { assertTrue(rules.addListItems(BLOCKED, listOf(unicode, key))) }
        assertEquals(BLOCKED, vpn.getEntry(key)?.type)
        assertEquals(key, BackupFormat.parseBackup(backup()).hosts.single().host)
        val rule = hostListItemDao.getUserList().single()
        settle { assertTrue(rules.updateListItem(rule, "shop.$unicode", null)) }
        assertEquals(ALLOWED, vpn.getEntry(key)?.type)
        assertEquals(BLOCKED, vpn.getEntry("shop.$key")?.type)
        assertEquals("shop.$key", BackupFormat.parseBackup(backup()).hosts.single().host)
    }

    private fun backup() = JSONObject(BackupFormat.serializeBackup(
        BackupExporter.makeBackup(hostListItemDao.getUserList(), emptyList()),
    ))

    private fun settle(action: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { action() }
        val done = CountDownLatch(1)
        val executors = AppExecutors.getInstance()
        executors.diskIO().execute { executors.mainThread().execute { done.countDown() } }
        assertTrue("Rule operation did not finish", done.await(10, TimeUnit.SECONDS))
    }
}
