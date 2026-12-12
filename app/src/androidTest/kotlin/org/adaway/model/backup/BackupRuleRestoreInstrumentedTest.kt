package org.adaway.model.backup

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.adaway.R
import org.adaway.db.DbTest
import org.adaway.db.entity.HostsSource.Companion.USER_SOURCE_ID
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.IOException

class BackupRuleRestoreInstrumentedTest : DbTest() {
    @Test
    fun exportIdentifiesInvalidDisabledRuleWithoutTruncatingPreviousBackup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("adaway-legacy", ".json", context.cacheDir)
        try {
            file.writeText("previous backup")
            val uri = Uri.fromFile(file)
            val legacy = "intranet"
            insertBlockedHost(legacy, USER_SOURCE_ID)
            val row = hostListItemDao.getUserList().single()
            row.isEnabled = false
            hostListItemDao.update(row)

            val failure = assertThrows(IOException::class.java) {
                BackupExporter.exportBackup(context, uri, db)
            }
            assertEquals(
                context.getString(R.string.export_invalid_rule, context.getString(R.string.lists_tab_blocked)),
                BackupExporter.exportErrorMessage(context, uri, failure),
            )
            assertFalse(failure.stackTraceToString().contains(legacy))
            assertEquals("previous backup", file.readText())
            assertFalse(hostListItemDao.getUserList().single().isEnabled)
        } finally {
            file.delete()
        }
    }

    @Test
    fun repeatedRestoreKeepsTheUserBlockUnderAnExactException() {
        val host = "exception-restore.invalid"
        insertBlockedHost(host, USER_SOURCE_ID)
        insertAllowedHost(host, USER_SOURCE_ID)
        val document = BackupFormat.serializeBackup(
            BackupExporter.makeBackup(hostListItemDao.getUserList(), emptyList()),
        )
        hostListItemDao.deleteExactUserRules(host)
        insertRedirectedHost(host, "8.8.8.8", USER_SOURCE_ID)
        insertBlockedHost(host, EXTERNAL_SOURCE_ID)
        val downloaded = hostListItemDao.getExactEntriesForHost(host).single { it.sourceId == EXTERNAL_SOURCE_ID }
        downloaded.isEnabled = false
        hostListItemDao.update(downloaded)

        repeat(2) { BackupImporter.importBackup(db, JSONObject(document)) }
        val restored = hostListItemDao.getUserList()
        assertEquals(2, restored.size)
        assertEquals(setOf(BLOCKED, ALLOWED), restored.map { it.type }.toSet())
        assertEquals(downloaded, hostListItemDao.getById(downloaded.id))
        hostEntryDao.sync()
        assertEquals(ALLOWED, hostEntryDao.getTypeForHost(host))

        hostListItemDao.removeExactUserAllow(host)
        hostEntryDao.sync()
        assertEquals(BLOCKED, hostListItemDao.getUserList().single().type)
        assertEquals(BLOCKED, hostEntryDao.getTypeForHost(host))
    }
}
