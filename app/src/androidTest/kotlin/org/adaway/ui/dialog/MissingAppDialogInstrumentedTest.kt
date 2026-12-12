package org.adaway.ui.dialog

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.ui.about.AboutActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29) // WindowInspector is only used to click the actual dialog buttons.
class MissingAppDialogInstrumentedTest {
    @Test
    fun decliningDoesNothingAndBlockedStoresDoNotCrashAfterConfirmation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val attempts = mutableListOf<Intent>()
        ActivityScenario.launch(AboutActivity::class.java).use { scenario ->
            for (button in listOf(android.R.id.button2, android.R.id.button1)) {
                scenario.onActivity { activity ->
                    val context = object : ContextWrapper(activity) {
                        override fun startActivity(intent: Intent) {
                            attempts.add(intent)
                            if (intent.action == Intent.ACTION_VIEW) throw ActivityNotFoundException()
                            throw SecurityException("Store disabled")
                        }
                    }
                    MissingAppDialog.showFileManagerMissingDialog(context)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(attempts.isEmpty())
                    val action = WindowInspector.getGlobalWindowViews()
                        .mapNotNull { it.findViewById<View>(button) }
                        .single { it.isShown }
                    assertTrue(action.performClick())
                }
                instrumentation.waitForIdleSync()
            }
        }
        assertEquals(2, attempts.size)
        assertEquals("market://details?id=org.openintents.filemanager", attempts[0].dataString)
        assertEquals(Intent.ACTION_SEARCH, attempts[1].action)
        assertEquals("org.fdroid.fdroid", attempts[1].component?.packageName)
        assertEquals("OI File Manager", attempts[1].getStringExtra(SearchManager.QUERY))
    }
}
