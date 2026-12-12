package org.adaway.ui.source

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
import android.net.Uri
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.R
import org.adaway.db.entity.HostsSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SourceEditInputInstrumentedTest {
    @Test
    fun aNewDocumentNeedsBothReadAndPersistableFlags() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val file = Uri.parse("content://org.adaway.test/" + UUID.randomUUID())
        val read = FLAG_GRANT_READ_URI_PERMISSION
        val persist = FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        val write = FLAG_GRANT_WRITE_URI_PERMISSION

        assertFalse(SourceDocumentAccess.canSelect(resolver, file, read or write))
        assertFalse(SourceDocumentAccess.canSelect(resolver, file, persist or write))
        assertTrue(SourceDocumentAccess.canSelect(resolver, file, read or persist or write))
        assertFalse(SourceDocumentAccess.canSelect(resolver, file, 0))
    }

    @Test
    fun blockedDocumentPickerLeavesTheUrlDraftIntact() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val denial = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT) throw SecurityException()
                return null
            }
        }
        instrumentation.addMonitor(denial)
        try {
            ActivityScenario.launch(SourceEditActivity::class.java).use { scenario ->
                scenario.onActivity { editor ->
                    val location = editor.findViewById<TextView>(R.id.location_edit_text)
                    val url = "https://example.org/custom.txt"
                    location.text = url
                    editor.findViewById<View>(R.id.file_button).performClick()
                    val file = editor.findViewById<TextView>(R.id.file_location_text_view)
                    assertEquals(editor.getString(R.string.pref_picker_unavailable), file.error.toString())
                    editor.findViewById<View>(R.id.url_button).performClick()
                    assertTrue(location.isEnabled)
                    assertEquals(url, location.text.toString())
                }
            }
        } finally {
            instrumentation.removeMonitor(denial)
        }
    }

    @Test
    fun urlDraftKeepsExactAddressAndDirectoryDataButCannotSubstituteAPickerGrant() {
        val url = "https://example.org/list%20one?case=A%2Fb"
        val intent = Intent(ApplicationProvider.getApplicationContext<Context>(), SourceEditActivity::class.java)
            .putExtra(SourceEditActivity.EXTRA_INITIAL_URL, url)
            .putExtra(SourceEditActivity.EXTRA_FILTER_LIST_ID, 19)
            .putExtra(SourceEditActivity.EXTRA_FILTER_LIST_NAME, "Directory name")
            .putExtra(SourceEditActivity.EXTRA_FILTER_LIST_TAG_IDS, intArrayOf(5, 7))
            .putExtra(SourceEditActivity.EXTRA_FILTER_LIST_LANGUAGE_IDS, intArrayOf(8))
        // Inspect the real form without writing a subscription or enqueueing a download.
        val validate = SourceEditActivity::class.java.getDeclaredMethod("validate").apply { isAccessible = true }
        ActivityScenario.launch<SourceEditActivity>(intent).use { scenario ->
            scenario.onActivity { editor ->
                editor.findViewById<TextView>(R.id.location_edit_text).text = "  " + url + " "
                editor.findViewById<TextView>(R.id.labelEditText).text = " \u00a0draft\u00a0 "
            }
            scenario.recreate()
            scenario.onActivity { editor ->
                val source = validate.invoke(editor) as HostsSource
                assertEquals(url, source.url)
                assertEquals("\u00a0draft\u00a0", source.label)
                assertEquals(19, source.filterListId)
                assertEquals("Directory name", source.filterListName)
                assertEquals("5,7", source.filterListTagIds)
                assertEquals("8", source.filterListLanguageIds)
                assertEquals(url, source.filterListSelectedUrl)

                val location = editor.findViewById<TextView>(R.id.location_edit_text)
                location.text = "https://example.org/another-list"
                val replacement = validate.invoke(editor) as HostsSource
                assertNull(replacement.filterListId)
                assertNull(replacement.filterListSelectedUrl)
                assertNull(replacement.filterListName)
                assertNull(replacement.filterListTagIds)
                assertNull(replacement.filterListLanguageIds)
                location.text = url
                assertEquals(19, (validate.invoke(editor) as HostsSource).filterListId)
                for (invalid in listOf("content://org.adaway.test/hosts", "https://example.org/a b", "\u00a0" + url)) {
                    location.text = invalid
                    assertNull(invalid, validate.invoke(editor))
                    assertEquals(editor.getString(R.string.source_edit_location_invalid), location.error.toString())
                }
            }
        }
    }
}
