package org.adaway.ui.log

import android.database.sqlite.SQLiteException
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
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.vpn.VpnModel
import org.adaway.testing.InstrumentedTestState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class LogApplyInstrumentedTest {
    @Test
    fun committedRuleStillOffersApplyAfterReadRetryAndRecreation() {
        val app = ApplicationProvider.getApplicationContext<AdAwayApplication>()
        InstrumentedTestState.resetForPassiveRootUi(app, "set up log Apply")
        val db = AppDatabase.getInstance(app)
        val host = "log-apply-${UUID.randomUUID()}.invalid"
        val failReads = AtomicBoolean()
        val applies = AtomicInteger()
        val backend = object : VpnModel(app) {
            override fun getLogs(): MutableList<String> {
                if (failReads.get()) throw SQLiteException("test log read failure")
                return mutableListOf(host)
            }

            override fun apply() {
                applies.incrementAndGet()
            }
        }
        val field = AdAwayApplication::class.java.getDeclaredField("adBlockModel").apply { isAccessible = true }
        val previous = field.get(app)
        try {
            PreferenceHelper.setAbBlockMethod(app, VPN)
            field.set(app, backend)
            ActivityScenario.launch(LogActivity::class.java).use { screen ->
                await(screen, "initial log") { model().getLogs().value?.singleOrNull()?.getHost() == host }
                assertEquals(ALLOWED, backend.getEntry(host)?.type)
                failReads.set(true)
                screen.onActivity { it.addListItem(host, BLOCKED) }
                await(screen, "Retry after successful write") {
                    val retry = action(R.string.lists_state_retry) ?: return@await false
                    assertEquals(true, model().getReadFailed().value)
                    failReads.set(false)
                    retry.performClick()
                }
                assertEquals(BLOCKED, db.hostsListItemDao().getExactEntriesForHost(host).single().type)
                assertEquals(BLOCKED, backend.getEntry(host)?.type)
                assertEquals(0, applies.get())
                await(screen, "refreshed decision and Apply") {
                    model().getReadFailed().value == false &&
                        model().getLogs().value?.singleOrNull()?.getType() == BLOCKED &&
                        action(R.string.notification_configuration_changed_action) != null
                }
                app.getSourceOperations().acquire().use {
                    screen.onActivity { activity ->
                        assertTrue(requireNotNull(activity.action(R.string.notification_configuration_changed_action))
                            .performClick())
                    }
                    await(screen, "busy Apply offers retry") {
                        val message = findViewById<TextView>(MaterialR.id.snackbar_text)
                        message?.text?.toString() == getString(R.string.error_update_in_progress_details) &&
                            action(R.string.notification_configuration_changed_action) != null
                    }
                }
                screen.recreate()
                await(screen, "Apply after recreation") {
                    val apply = action(R.string.notification_configuration_changed_action) ?: return@await false
                    assertEquals(0, applies.get())
                    apply.performClick()
                }
                await(screen, "Apply completion") {
                    applies.get() == 1 && !app.getSourceOperations().isBusy() &&
                        action(R.string.notification_configuration_changed_action) == null
                }
                screen.recreate()
                screen.onActivity { assertEquals(false, it.model().applyPending.value) }
                assertEquals(1, applies.get())
            }
        } finally {
            field.set(app, previous)
            db.hostsListItemDao().deleteExactUserRules(host)
            db.hostsSourceDao().updateActiveRuleStats(HostsSource.USER_SOURCE_ID)
            db.hostEntryDao().sync()
            InstrumentedTestState.resetForPassiveRootUi(app, "tear down log Apply")
        }
    }

    private fun LogActivity.model() = ViewModelProvider(this)[LogViewModel::class.java]

    private fun LogActivity.action(label: Int): TextView? =
        findViewById<TextView>(MaterialR.id.snackbar_action)?.takeIf {
            it.isShown && it.isClickable && it.text.toString() == getString(label)
        }

    private fun await(screen: ActivityScenario<LogActivity>, description: String, ready: LogActivity.() -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var found = false
        while (!found && SystemClock.uptimeMillis() < deadline) {
            screen.onActivity { found = it.ready() }
            if (!found) SystemClock.sleep(25)
        }
        assertTrue("Timed out waiting for $description", found)
    }
}
