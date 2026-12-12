package org.adaway.model.source

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Data
import androidx.work.ListenableWorker.Result
import androidx.work.WorkInfo
import androidx.work.Worker
import androidx.work.testing.TestListenableWorkerBuilder
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.adblocking.UndefinedBlockModel
import org.adaway.model.source.SourceUpdateService.HostsSourcesImmediateUpdateWorker
import org.adaway.model.source.SourceUpdateService.HostsSourcesUpdateWorker
import org.adaway.testing.InstrumentedTestState
import org.adaway.util.Constants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceUpdateCancellationInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<AdAwayApplication>()
    private val sources = AdAwayApplication::class.java.getDeclaredField("sourceModel").apply { isAccessible = true }
    private val blocker = AdAwayApplication::class.java.getDeclaredField("adBlockModel").apply { isAccessible = true }
    private val originalSources = sources.get(app)
    private val originalBlocker = blocker.get(app)
    private var receipt: String? = null
    private var stopDuringRetrieval: Worker? = null
    private var duringCheck: () -> Unit = {}
    private var applies = 0
    private var downloads = 0

    @Before
    fun setUp() {
        InstrumentedTestState.resetForPassiveRootUi(app, "set up update cancellation")
        val prefs = app.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putBoolean(app.getString(R.string.pref_automatic_update_daily_key), true).commit())
        receipt = SourceApplyState.fingerprint(AppDatabase.getInstance(app).hostsSourceDao().getAll())
        sources.set(app, object : SourceModel(app) {
            override fun checkForUpdate(): Boolean {
                duringCheck()
                return downloads == 0 || receipt == null
            }

            override fun retrieveHostsSourcesWithReceipt(): String? {
                assertTrue(app.sourceOperations.isBusy)
                downloads++
                stopDuringRetrieval?.stop(WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY)
                return receipt
            }
        })
        blocker.set(app, object : UndefinedBlockModel(app) {
            override fun getMethod() = AdBlockMethod.ROOT
            override fun apply() {
                assertTrue(app.sourceOperations.isBusy)
                applies++
            }
        })
    }

    @After
    fun tearDown() {
        sources.set(app, originalSources)
        blocker.set(app, originalBlocker)
        InstrumentedTestState.resetForPassiveRootUi(app, "tear down update cancellation")
    }

    @Test
    fun stoppedImportWithoutReceiptNeverAppliesProtection() {
        receipt = null
        val immediate = TestListenableWorkerBuilder.from(app, HostsSourcesImmediateUpdateWorker::class.java).build()
        assertEquals(Result.retry(), immediate.doWork())
        assertFalse(app.sourceOperations.isBusy)
        // A periodic check with no completed retrieval waits for the next scheduled interval.
        val periodic = TestListenableWorkerBuilder.from(app, HostsSourcesUpdateWorker::class.java).build()
        assertEquals(Result.success(), periodic.doWork())
        assertFalse(app.sourceOperations.isBusy)
        assertEquals(0, applies)
    }

    @Test
    fun disablingAutomaticUpdatesDuringCheckCancelsRetrieval() {
        duringCheck = {
            app.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(app.getString(R.string.pref_automatic_update_daily_key), false).apply()
        }
        assertPeriodicCheckStopsBeforeRetrieval()
    }

    @Test
    fun changingProtectionModeDuringCheckCancelsRetrieval() {
        duringCheck = { PreferenceHelper.setAbBlockMethod(app, AdBlockMethod.VPN) }
        assertPeriodicCheckStopsBeforeRetrieval()
    }

    private fun assertPeriodicCheckStopsBeforeRetrieval() {
        val worker = TestListenableWorkerBuilder.from(app, HostsSourcesUpdateWorker::class.java).build()
        assertEquals(Result.success(), worker.doWork())
        assertEquals(0, downloads)
        assertEquals(0, applies)
        assertFalse(app.sourceOperations.isBusy)
    }

    @Test
    fun explicitRevertRetiresOnlyThePendingPeriodicApply() {
        val worker = TestListenableWorkerBuilder.from(app, HostsSourcesUpdateWorker::class.java).build()
        stopDuringRetrieval = worker
        assertEquals(Result.retry(), worker.doWork())
        assertEquals(1, downloads)
        val prefs = app.getSharedPreferences(Constants.PREFS_PENDING_SOURCE_APPLY, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("other_pending", true).apply()
        try {
            app.sourceOperations.acquire().use { assertTrue(SourceUpdateService.discardPendingRootApply(app)) }
            assertTrue(prefs.getBoolean("other_pending", false))
            stopDuringRetrieval = null
            assertEquals(Result.success(), TestListenableWorkerBuilder.from(app, HostsSourcesUpdateWorker::class.java)
                .build().doWork())
            assertEquals(0, applies)
            assertEquals(1, downloads)
        } finally {
            prefs.edit().remove("other_pending").apply()
        }
    }

    @Test
    fun cancelledImmediateWorkCannotApplyOrPublishAReceipt() {
        val output = Data.Builder().putString(SourceUpdateService.APPLIED_CONFIGURATION, receipt).build()
        assertStopThenRetry(HostsSourcesImmediateUpdateWorker::class.java, Result.success(output))
    }

    @Test
    fun cancelledPeriodicWorkCannotApplyAfterConstraintsAreLost() {
        assertStopThenRetry(HostsSourcesUpdateWorker::class.java, Result.success())
        assertEquals(1, downloads)
        val next = TestListenableWorkerBuilder.from(app, HostsSourcesUpdateWorker::class.java).build()
        assertEquals(Result.success(), next.doWork())
        assertEquals("The receipt must be consumed only once.", 1, applies)
        assertEquals(1, downloads)
    }

    private fun <W : Worker> assertStopThenRetry(type: Class<W>, expected: Result) {
        val first = TestListenableWorkerBuilder.from(app, type).build()
        stopDuringRetrieval = first
        assertEquals(Result.retry(), first.doWork())
        assertTrue(first.isStopped)
        assertEquals(0, applies)
        assertFalse(app.sourceOperations.isBusy)

        stopDuringRetrieval = null
        assertEquals(expected, TestListenableWorkerBuilder.from(app, type).build().doWork())
        assertEquals(1, applies)
        assertFalse(app.sourceOperations.isBusy)
    }
}
