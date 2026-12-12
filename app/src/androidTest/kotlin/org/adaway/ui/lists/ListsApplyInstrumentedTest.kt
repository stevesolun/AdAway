package org.adaway.ui.lists

import android.os.SystemClock
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.R as MaterialR
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.entity.HostsSource.Companion.USER_SOURCE_ID
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.vpn.VpnModel
import org.adaway.testing.InstrumentedTestState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ListsApplyInstrumentedTest {
    @Test
    fun committedEditSurvivesRecreationAndBusyRetryButSuccessfulApplyIsConsumed() {
        val app = ApplicationProvider.getApplicationContext<AdAwayApplication>()
        InstrumentedTestState.resetForPassiveRootUi(app, "set up Custom Rules Apply")
        val db = AppDatabase.getInstance(app)
        val host = "list-apply-${UUID.randomUUID()}.invalid"
        val applies = AtomicInteger()
        val backend = object : VpnModel(app) {
            override fun apply() {
                applies.incrementAndGet()
            }
        }
        val field = AdAwayApplication::class.java.getDeclaredField("adBlockModel").apply { isAccessible = true }
        val previous = field.get(app)
        try {
            PreferenceHelper.setAbBlockMethod(app, VPN)
            field.set(app, backend)
            assertEquals(ALLOWED, backend.getEntry(host)?.type)
            ActivityScenario.launch(ListsActivity::class.java).use { screen ->
                screen.onActivity {
                    assertNull(it.applyButton())
                    assertTrue(it.model().addListItem(BLOCKED, host, null))
                }
                await(screen, "initial Apply") { applyButton() != null }
                screen.recreate()
                assertEquals(BLOCKED, backend.getEntry(host)?.type)
                app.getSourceOperations().acquire().use {
                    await(screen, "Apply after rotation") { applyButton()?.performClick() == true }
                    await(screen, "busy retry") {
                        val message = findViewById<TextView>(MaterialR.id.snackbar_text)
                        message?.text?.toString() == getString(R.string.error_update_in_progress_details) &&
                            applyButton() != null && model().getModelChanged().value == true
                    }
                }
                screen.recreate()
                assertEquals(0, applies.get())
                await(screen, "retry after rotation") { applyButton()?.performClick() == true }
                await(screen, "Apply completion") {
                    applies.get() == 1 && !app.getSourceOperations().isBusy() &&
                        model().getModelChanged().value == false && applyButton() == null
                }
                screen.recreate()
                screen.onActivity {
                    assertEquals(false, it.model().getModelChanged().value)
                    assertNull(it.applyButton())
                }
                assertEquals(1, applies.get())
            }
        } finally {
            field.set(app, previous)
            db.hostsListItemDao().deleteExactUserRules(host)
            db.hostsSourceDao().updateActiveRuleStats(USER_SOURCE_ID)
            db.hostEntryDao().sync()
            InstrumentedTestState.resetForPassiveRootUi(app, "tear down Custom Rules Apply")
        }
    }

    private fun ListsActivity.model() = ViewModelProvider(this)[ListsViewModel::class.java]

    private fun ListsActivity.applyButton(): TextView? =
        findViewById<TextView>(MaterialR.id.snackbar_action)?.takeIf {
            it.isShown && it.isClickable && it.text.toString() == getString(R.string.notification_configuration_changed_action)
        }

    private fun await(screen: ActivityScenario<ListsActivity>, description: String, ready: ListsActivity.() -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var found = false
        while (!found && SystemClock.uptimeMillis() < deadline) {
            screen.onActivity { found = it.ready() }
            if (!found) SystemClock.sleep(25)
        }
        assertTrue("Timed out waiting for $description", found)
    }
}
