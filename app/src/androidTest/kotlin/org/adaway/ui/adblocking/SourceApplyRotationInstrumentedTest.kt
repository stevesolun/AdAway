package org.adaway.ui.adblocking

import android.os.SystemClock
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.entity.HostsSource
import org.adaway.model.source.SourceApplyState
import org.adaway.testing.InstrumentedTestState
import org.adaway.ui.hosts.HostsSourcesViewModel
import org.adaway.ui.hosts.HostsSourcesViewModel.ApplyStatus
import org.adaway.ui.lists.ListsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import com.google.android.material.R as MaterialR

@RunWith(AndroidJUnit4::class)
class SourceApplyRotationInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<AdAwayApplication>()

    @Before
    fun setUp() = InstrumentedTestState.resetForPassiveRootUi(app, "set up source feedback recreation")

    @After
    fun tearDown() = InstrumentedTestState.resetForPassiveRootUi(app, "tear down source feedback recreation")

    @Test
    fun matchingReceiptReplaysAppliedConfirmation() {
        assertRecreatedFeedback(ApplyStatus.SUCCEEDED, R.string.notification_configuration_applied) { model, rows ->
            model.observeAutomaticWork("import", true, SourceApplyState.fingerprint(rows))
        }
    }

    @Test
    fun outdatedReceiptReplaysPendingApplyDespiteSuccessfulWork() {
        assertRecreatedFeedback(ApplyStatus.SUCCEEDED, R.string.notification_configuration_changed) { model, _ ->
            // A worker that finds an edit after import succeeds without output data.
            model.observeAutomaticWork("import", true, null)
        }
    }

    @Test
    fun busyRetryRemainsActionableAfterRecreation() {
        app.getSourceOperations().acquire().use {
            assertRecreatedFeedback(ApplyStatus.BUSY, R.string.error_update_in_progress_details) { model, rows ->
                model.updateSources(rows.single().id)
            }
        }
    }

    private fun assertRecreatedFeedback(
        status: ApplyStatus,
        message: Int,
        complete: (HostsSourcesViewModel, List<HostsSource>) -> Unit,
    ) {
        // Use a real activity store without the Sources fragment's independent Room emissions.
        ActivityScenario.launch(ListsActivity::class.java).use { scenario ->
            lateinit var retained: HostsSourcesViewModel
            scenario.onActivity { activity ->
                retained = ViewModelProvider(activity)[HostsSourcesViewModel::class.java]
                val rows = listOf(HostsSource().apply {
                    id = 42
                    url = "content://files/42"
                })
                retained.onSourcesChanged(emptyList())
                retained.observeAutomaticWork("import", false, null)
                retained.onSourcesChanged(rows)
                assertTrue(retained.getApplyState().isPending())
                complete(retained, rows)
            }
            scenario.recreate()
            val emitted = mutableListOf<ApplyStatus>()
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[HostsSourcesViewModel::class.java]
                assertSame(retained, model)
                val bar = ApplyConfigurationSnackbar(activity.findViewById(R.id.coordinator), model)
                model.getApplyStatus().observe(activity) {
                    emitted.add(it)
                    bar.refreshSourceState()
                }
                assertEquals(listOf(status), emitted)
                assertEquals(message != R.string.notification_configuration_applied, model.getApplyState().isPending())
            }
            val deadline = SystemClock.uptimeMillis() + 5_000
            do {
                var shown = false
                scenario.onActivity { activity ->
                    val text = activity.findViewById<TextView>(MaterialR.id.snackbar_text)
                    if (text?.isShown != true || text.text.toString() != activity.getString(message)) return@onActivity
                    val action = activity.findViewById<TextView>(MaterialR.id.snackbar_action)
                    assertEquals(message != R.string.notification_configuration_applied, action.isShown)
                    if (status == ApplyStatus.BUSY) {
                        assertTrue(action.performClick())
                        assertEquals(listOf(ApplyStatus.BUSY, ApplyStatus.BUSY), emitted)
                        assertTrue(retained.getApplyState().isPending())
                    }
                    shown = true
                }
                if (shown) return
                SystemClock.sleep(25)
            } while (SystemClock.uptimeMillis() < deadline)
            throw AssertionError("Missing recreated feedback: ${app.getString(message)}")
        }
    }
}
