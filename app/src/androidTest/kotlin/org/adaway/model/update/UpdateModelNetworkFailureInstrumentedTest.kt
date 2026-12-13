/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.model.update

import android.app.DownloadManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.View.GONE
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import android.widget.ProgressBar
import android.widget.TextView
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.helper.NotificationHelper
import org.adaway.model.update.UpdateModel.InstallState
import org.adaway.testing.InstrumentedTestState
import org.adaway.testing.UiEvidence
import org.adaway.ui.update.UpdateActivity
import org.adaway.util.Constants
import org.adaway.util.MetadataBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import timber.log.Timber
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MINUTES
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import java.util.zip.GZIPOutputStream

@RunWith(AndroidJUnit4::class)
class UpdateModelNetworkFailureInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = ApplicationProvider.getApplicationContext<AdAwayApplication>()
    private val server = MockWebServer()
    private lateinit var keyPair: KeyPair
    private val publicKey get() = Base64.getEncoder().encodeToString(keyPair.public.encoded)
    private lateinit var model: UpdateModel
    private var enqueueApk: (() -> UpdateModel.OwnedDownload?)? = null
    private var missingDownloadService = false
    private var providerBudgetMs = 30_000L
    private var providerStatus = DownloadManager.STATUS_SUCCESSFUL
    private lateinit var activeInstaller: RecordingInstaller
    private val removed = LinkedBlockingQueue<Long>()
    private val clearedAlerts = AtomicInteger()
    private val observed = AtomicReference<Manifest?>()
    private val observer = Observer<Manifest?> { observed.set(it) }

    @Before
    fun setUp() {
        InstrumentedTestState.resetForPassiveRootUi(app, "set up update network test")
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder()
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .addInterceptor { chain ->
                // Exercise real release selection, paths and parameters without external traffic.
                val request = chain.request()
                val url = request.url.newBuilder().host("localhost").port(server.port).build()
                chain.proceed(request.newBuilder().url(url).build())
            }.build()
        keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val context = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? {
                if (name == Context.DOWNLOAD_SERVICE) {
                    if (missingDownloadService) return null
                    throw AssertionError("Unexpected APK download")
                }
                return super.getSystemService(name)
            }
        }
        model = object : UpdateModel(
            context, UpdateModel.VersionInfo(CURRENT_VERSION_CODE, "13.5-test"), client,
            null, true, UpdateStore.ADAWAY, publicKey
        ) {
            override fun clearUpdateNotification() {
                clearedAlerts.incrementAndGet()
            }

            override fun providerTimeoutMs() = providerBudgetMs

            override fun enqueue(request: DownloadManager.Request): UpdateModel.OwnedDownload? {
                if (missingDownloadService) return super.enqueue(request)
                val fake = enqueueApk ?: throw AssertionError("Unexpected APK download")
                return fake()
            }

            override fun createReceiver(
                downloadId: Long,
                manifest: Manifest,
                onState: Consumer<InstallState>,
            ): ApkDownloadReceiver = RecordingInstaller(
                manifest, downloadId, onState
            ).also {
                it.status = providerStatus
                activeInstaller = it
            }
        }
        instrumentation.runOnMainSync { model.getManifest().observeForever(observer) }
    }

    @After
    fun tearDown() {
        try {
            if (::model.isInitialized) {
                instrumentation.runOnMainSync {
                    app.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
                        .unregisterOnSharedPreferenceChangeListener(model)
                    model.getManifest().removeObserver(observer)
                    model.prepareManifestRefresh()
                }
                if (::activeInstaller.isInitialized) activeInstaller.work.awaitIdle()
            }
            server.close()
        } finally {
            InstrumentedTestState.resetForPassiveRootUi(app, "tear down update network test")
        }
    }

    @Test(timeout = 60_000)
    fun coldNotificationEntryCanCheckAndRetryUntilCurrent() {
        server.enqueue(response(503))
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE)))
        withActivity { scenario ->
            scenario.onActivity { activity ->
                assertFalse(model.getManifest().isInitialized)
                assertText(activity, R.id.headerTextView, R.string.update_title)
                assertNoProgress(activity)
                assertEquals(GONE, activity.findViewById<View>(R.id.changelogTitleTextView).visibility)
                assertEquals(0, server.requestCount)
            }
            UiEvidence.capture(app, "update-cold-entry-check-action")
            tapCheck(scenario, R.string.menu_check_updates, InstallState.CHECK_FAILED)
            scenario.recreate()
            scenario.onActivity { activity ->
                assertFailedUi(activity, R.string.update_unavailable_header)
                assertEquals(1, server.requestCount)
            }
            UiEvidence.capture(app, "update-failure-retry-after-recreation")
            tapCheck(scenario, R.string.update_check_again_button, InstallState.IDLE)
            scenario.onActivity { activity ->
                assertCurrentUi(activity)
                assertEquals(2, server.requestCount)
            }
            UiEvidence.capture(app, "update-signed-current-after-retry")
        }
    }

    @Test(timeout = 60_000)
    fun stable404ClearsAvailableUpdateAndRetriesSameChannelAcrossRotation() {
        val signed = envelope(CURRENT_VERSION_CODE + 1)
        server.enqueue(response(200, signed))
        server.enqueue(response(404, signed)) // Even a signed body on an HTTP error is not usable.
        server.enqueue(response(404))
        server.enqueue(response(200, JSONObject(signed).put("signature", "not-base64").toString()))
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE)))
        val oldManifest = checkNotNull(model.checkForUpdateManifest())
        assertTrue(oldManifest.updateAvailable)
        instrumentation.waitForIdleSync()
        withActivity { scenario ->
            scenario.onActivity { activity ->
                assertText(activity, R.id.headerTextView, R.string.update_update_available_header)
                assertText(activity, R.id.update_button, R.string.update_update_button)
            }
            // The same explanation must be available after Home/WorkManager checks and manual checks.
            model.checkForUpdate()
            instrumentation.waitForIdleSync()
            assertEquals(InstallState.STABLE_FEED_UNAVAILABLE, model.getCurrentInstallState())
            assertNull(observed.get())
            assertEquals(-1L, model.update())
            scenario.onActivity { assertFailedUi(it, R.string.update_stable_unavailable_label) }
            scenario.recreate()
            scenario.onActivity { assertFailedUi(it, R.string.update_stable_unavailable_label) }
            assertEquals(2, server.requestCount)
            scenario.onActivity { activity ->
                // Simulate a stale LiveData delivery independent of the model's request ordering.
                (model.getManifest() as MutableLiveData<Manifest?>).value = oldManifest
                assertText(activity, R.id.headerTextView, R.string.update_title)
                assertText(activity, R.id.progressTextView, R.string.update_stable_unavailable_label)
                assertText(activity, R.id.update_button, R.string.update_check_again_button)
                assertEquals(GONE, activity.findViewById<View>(R.id.changelogTextView).visibility)
                assertEquals(-1L, model.update())
            }
            tapCheck(scenario, R.string.update_check_again_button, InstallState.STABLE_FEED_UNAVAILABLE)
            scenario.onActivity { assertFailedUi(it, R.string.update_stable_unavailable_label) }
            tapCheck(scenario, R.string.update_check_again_button, InstallState.CHECK_FAILED)
            scenario.onActivity { assertFailedUi(it, R.string.update_unavailable_header) }
            assertEquals(-1L, model.update())
            tapCheck(scenario, R.string.update_check_again_button, InstallState.IDLE)
            scenario.onActivity { assertCurrentUi(it) }
            assertEquals("stable", model.getChannel())
            assertEquals(5, server.requestCount)
            repeat(5) { assertStableRequest(nextUrl()) }
        }
    }

    @Test(timeout = 60_000)
    fun betaOptInClearsStableFailureBeforeExplicitRetry() {
        server.enqueue(response(404))
        server.enqueue(releaseListing(beta = true))
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE, "beta")))
        assertNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        assertEquals(InstallState.STABLE_FEED_UNAVAILABLE, model.getCurrentInstallState())
        assertStableRequest(nextUrl())

        // Change channels with no Updates screen to own a temporary listener.
        setBeta(true)
        assertEquals(InstallState.IDLE, model.getCurrentInstallState())
        withActivity { scenario ->
            scenario.onActivity { activity ->
                assertEquals("", activity.findViewById<TextView>(R.id.progressTextView).text.toString())
                assertNoProgress(activity)
                assertEquals(1, server.requestCount)
            }
            tapCheck(scenario, R.string.update_check_again_button, InstallState.IDLE)
            scenario.onActivity { assertCurrentUi(it) }
        }
        assertEquals("/repos/stevesolun/AdAway/releases", nextUrl().encodedPath)
        assertEquals("beta", nextUrl().queryParameter("channel"))
        assertEquals(3, server.requestCount)
    }

    @Test(timeout = 60_000)
    fun betaDiscoveryAndSelectedStableAsset404RemainGenericFailures() {
        setBeta(true)
        server.enqueue(response(404))
        server.enqueue(releaseListing(beta = false))
        server.enqueue(response(404))
        repeat(2) {
            assertNull(model.checkForUpdateManifest())
            instrumentation.waitForIdleSync()
            assertEquals(InstallState.CHECK_FAILED, model.getCurrentInstallState())
            assertEquals("beta", model.getChannel())
            assertNull(observed.get())
            assertEquals(-1L, model.update())
            assertEquals("/repos/stevesolun/AdAway/releases", nextUrl().encodedPath)
        }
        val selected = nextUrl()
        assertEquals(ASSET_PATH, selected.encodedPath)
        assertEquals("stable", selected.queryParameter("channel"))
        assertEquals(3, server.requestCount)
    }

    @Test(timeout = 60_000)
    fun optingOutWhileBetaResponseIsDelayedRevokesBothWorkerAndUiResult() {
        setBeta(true)
        withDelayedCheck(
            response(200, envelope(CURRENT_VERSION_CODE + 1, "beta")),
            response(200, envelope(CURRENT_VERSION_CODE)),
            discovery = releaseListing(beta = true),
        ) {
            assertEquals("/repos/stevesolun/AdAway/releases", nextUrl().encodedPath)
            assertEquals("beta", nextUrl().queryParameter("channel"))
            setBeta(false)
            assertEquals(InstallState.IDLE, model.getCurrentInstallState())
        }
        assertNull(observed.get())
        assertEquals(-1L, model.update())
        assertEquals("stable", checkNotNull(model.checkForUpdateManifest()).channel)
        assertStableRequest(nextUrl())
    }

    @Test(timeout = 60_000)
    fun optingOutClearsVisibleBetaAndRejectsEvenARedeliveredOffer() {
        val beta = checkedRelease(beta = true)
        withActivity { scenario ->
            scenario.onActivity { assertText(it, R.id.update_button, R.string.update_update_button) }
            setBeta(false)
            scenario.onActivity { activity ->
                assertNull(observed.get())
                assertEquals(GONE, activity.findViewById<View>(R.id.changelogTextView).visibility)
                assertText(activity, R.id.update_button, R.string.update_check_again_button)
                (model.getManifest() as MutableLiveData<Manifest?>).value = beta
                assertEquals(GONE, activity.findViewById<View>(R.id.changelogTextView).visibility)
                assertText(activity, R.id.update_button, R.string.update_check_again_button)
                assertEquals(-1L, model.update())
                assertNull(observed.get())
            }
            server.enqueue(response(200, envelope(CURRENT_VERSION_CODE)))
            tapCheck(scenario, R.string.update_check_again_button, InstallState.IDLE)
            scenario.onActivity { assertCurrentUi(it) }
            assertStableRequest(nextUrl())
        }
    }

    @Test(timeout = 60_000)
    fun optingOutRevokesPendingBetaButKeepsStableSelectedThroughDiscovery() {
        val beta = stagePermission(checkedRelease(beta = true))
        setBeta(false)
        assertNull(observed.get())
        assertFalse(model.hasPendingInstall())
        setBeta(true)
        beta.granted = true
        beta.resumePendingInstall(app)
        beta.work.awaitIdle()
        assertFalse(beta.hasPendingInstall())
        assertEquals(1, beta.verifications)
        assertEquals(42L, awaitRemoval())
        assertEquals(listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), beta.launches)

        val stableOffer = checkedRelease(beta = false)
        setBeta(false)
        assertSame(stableOffer, observed.get())
        setBeta(true)
        val stable = stagePermission(stableOffer)
        setBeta(false)
        assertTrue(model.hasPendingInstall())
        stable.granted = true
        model.resumePendingInstall()
        stable.work.awaitIdle()
        assertEquals(2, stable.verifications)
        assertEquals(Intent.ACTION_INSTALL_PACKAGE, stable.launches.last())
        assertFalse(model.hasPendingInstall())
        assertEquals(InstallState.INSTALLER_OPENED, model.getCurrentInstallState())
        assertTrue(removed.isEmpty())
    }

    @Test(timeout = 60_000)
    fun deniedReturnOffersOnlyACheckAndDoesNotBlockDiscovery() {
        val installer = stagePermission(checkedRelease(beta = false))
        enqueueApk = null
        server.enqueue(releaseListing(beta = true))
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE + 2, "beta")))
        withActivity { scenario ->
            scenario.onActivity { activity ->
                assertEquals(InstallState.PERMISSION_DENIED, model.getCurrentInstallState())
                assertFailedUi(activity, R.string.update_permission_required_label)
                assertFalse(model.hasPendingInstall())
                assertEquals(-1L, model.update())
            }
            assertEquals(42L, awaitRemoval())
            installer.granted = true
            scenario.recreate()
            scenario.onActivity { assertFailedUi(it, R.string.update_permission_required_label) }
            assertEquals(2, server.requestCount)
            assertEquals(listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), installer.launches)
            // Exercise the worker/Home entry point, not an explicit override of a busy state.
            assertEquals(CURRENT_VERSION_CODE + 2, checkNotNull(model.checkForUpdateManifest()).versionCode)
            instrumentation.waitForIdleSync()
            scenario.onActivity { assertText(it, R.id.update_button, R.string.update_update_button) }
            assertEquals(4, server.requestCount)
        }
    }

    @Test(timeout = 60_000)
    fun deniedReturnCheckAgainRequiresAnotherExplicitTapBeforeDownloading() {
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE + 1)))
        val offer = checkNotNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        stagePermission(offer)
        enqueueApk = null
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE + 2)))
        withActivity { scenario ->
            scenario.onActivity { assertFailedUi(it, R.string.update_permission_required_label) }
            tapCheck(scenario, R.string.update_check_again_button, InstallState.IDLE)
            scenario.onActivity { assertText(it, R.id.update_button, R.string.update_update_button) }
            assertEquals(CURRENT_VERSION_CODE + 2, checkNotNull(observed.get()).versionCode)
            assertEquals(2, server.requestCount)
            assertEquals(1, activeInstaller.verifications)
        }
    }

    @Test(timeout = 60_000)
    fun missingDownloadServiceLeavesARetryWithoutRegisteringOrRemovingAnything() {
        val offer = checkedRelease(beta = false)
        missingDownloadService = true
        instrumentation.runOnMainSync { assertEquals(-1L, model.update()) }
        assertSame(offer, observed.get())
        assertEquals(InstallState.DOWNLOAD_FAILED, model.getCurrentInstallState())
        assertEquals(-1L, model.getActiveDownloadId())
        assertFalse(::activeInstaller.isInitialized)
        assertTrue(removed.isEmpty())
    }

    @Test(timeout = 60_000)
    fun revocationRemovesOnlyTheEnqueuedBetaAndPreservesActiveStable() {
        providerStatus = DownloadManager.STATUS_RUNNING
        for (beta in listOf(true, false)) {
            val id = if (beta) 71L else 72L
            checkedRelease(beta)
            enqueueApk = { UpdateModel.OwnedDownload(id) { removed.add(id) } }
            instrumentation.runOnMainSync { assertEquals(id, model.update()) }
            activeInstaller.work.awaitIdle()
            model.handleDownloadCompletion(99L)
            model.downloadTrackingFailed(99L)
            assertEquals(id, model.getActiveDownloadId())
            setBeta(false)
            if (beta) {
                assertEquals(-1L, model.getActiveDownloadId())
                assertEquals(id, awaitRemoval())
                activeInstaller.status = DownloadManager.STATUS_SUCCESSFUL
                assertFalse(activeInstaller.handleTerminalDownload(app))
                assertTrue(activeInstaller.launches.isEmpty())
            } else {
                assertEquals(id, model.getActiveDownloadId())
                assertTrue(removed.isEmpty())
                model.downloadTrackingFailed(id)
                assertEquals(id, awaitRemoval())
            }
            assertEquals(0, activeInstaller.verifications)
        }
        assertTrue(removed.isEmpty())
    }

    @Test(timeout = 60_000)
    fun stalledEnqueueReleasesOfferBeforeLateDownloadArrives() {
        val offer = checkedRelease(beta = false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        providerBudgetMs = 1_000L
        enqueueApk = {
            entered.countDown()
            check(release.await(15, SECONDS))
            UpdateModel.OwnedDownload(78L) { removed.add(78L) }
        }
        val failed = CountDownLatch(1)
        val watch = Observer<InstallState> { if (it == InstallState.DOWNLOAD_FAILED) failed.countDown() }
        instrumentation.runOnMainSync { model.getInstallState().observeForever(watch) }
        try {
            instrumentation.runOnMainSync { model.requestDownload(offer) }
            assertTrue(entered.await(5, SECONDS))
            assertTrue("Stalled enqueue kept the offer busy", failed.await(5, SECONDS))
            assertSame(offer, model.getManifest().value)
            assertTrue(removed.isEmpty())
            startReplacementDownload()
        } finally {
            release.countDown()
            instrumentation.runOnMainSync { model.getInstallState().removeObserver(watch) }
        }
        assertEquals(78L, awaitRemoval())
        assertReplacementStillActive()
    }

    @Test(timeout = 60_000)
    fun stalledPollingVerificationCannotLaunchAfterRetry() = assertVerificationTimeout(false)

    @Test(timeout = 60_000)
    fun stalledPermissionVerificationCannotLaunchAfterRetry() = assertVerificationTimeout(true)

    private fun assertVerificationTimeout(afterPermission: Boolean) {
        val offer = checkedRelease(beta = false)
        val installer = if (afterPermission) {
            stagePermission(offer)
        } else {
            providerStatus = DownloadManager.STATUS_RUNNING
            enqueueApk = { UpdateModel.OwnedDownload(42L) { removed.add(42L) } }
            assertEquals(42L, model.update())
            activeInstaller.work.awaitIdle()
            activeInstaller
        }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val previousLaunches = installer.launches.toList()
        installer.status = DownloadManager.STATUS_SUCCESSFUL
        installer.granted = true
        installer.duringVerification = {
            entered.countDown()
            check(release.await(15, SECONDS))
        }
        providerBudgetMs = 1_000L
        try {
            instrumentation.runOnMainSync {
                if (afterPermission) model.resumePendingInstall() else model.handleDownloadCompletion(42L)
            }
            assertTrue(entered.await(5, SECONDS))
            assertEquals(42L, awaitRemoval())
            instrumentation.waitForIdleSync()
            assertEquals(InstallState.INSTALL_FAILED, model.getCurrentInstallState())
            assertSame(offer, model.getManifest().value)
            assertFalse(model.hasPendingInstall())
            startReplacementDownload()
        } finally {
            release.countDown()
            installer.work.awaitIdle()
        }
        assertEquals(previousLaunches, installer.launches)
        assertReplacementStillActive()
    }

    private fun startReplacementDownload() {
        providerBudgetMs = 30_000L
        providerStatus = DownloadManager.STATUS_RUNNING
        enqueueApk = { UpdateModel.OwnedDownload(79L) { removed.add(79L) } }
        assertEquals(79L, model.update())
        activeInstaller.work.awaitIdle()
    }

    private fun assertReplacementStillActive() {
        assertEquals(79L, model.getActiveDownloadId())
        assertTrue(removed.isEmpty())
        model.downloadTrackingFailed(79L)
        assertEquals(79L, awaitRemoval())
    }

    @Test(timeout = 60_000)
    fun broadcastDeadlineReleasesBlockedQueryAndRejectsLateSuccess() = assertBroadcastTimeout(false)

    @Test(timeout = 60_000)
    fun broadcastDeadlineReleasesBlockedVerificationAndRejectsLateHandoff() = assertBroadcastTimeout(true)

    private fun assertBroadcastTimeout(duringVerification: Boolean) {
        checkedRelease(beta = false)
        providerStatus = DownloadManager.STATUS_RUNNING
        enqueueApk = { UpdateModel.OwnedDownload(77L) { removed.add(77L) } }
        assertEquals(77L, model.update())
        activeInstaller.work.awaitIdle()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val finishes = AtomicInteger()
        val block = {
            entered.countDown()
            check(release.await(10, SECONDS))
        }
        val installer = activeInstaller
        installer.status = DownloadManager.STATUS_SUCCESSFUL
        if (duringVerification) installer.duringVerification = block else installer.duringQuery = block
        try {
            assertTrue(installer.handleTerminalDownload(app, Runnable {
                finishes.incrementAndGet()
                finished.countDown()
            }, 2_000L))
            assertTrue(entered.await(5, SECONDS))
            assertTrue(finished.await(5, SECONDS))
            if (duringVerification) {
                assertEquals(77L, awaitRemoval())
                instrumentation.waitForIdleSync()
                assertEquals(InstallState.INSTALL_FAILED, model.getCurrentInstallState())
                assertFalse(installer.handleTerminalDownload(app))
            }
        } finally {
            release.countDown()
            installer.work.awaitIdle()
        }
        assertEquals(1, finishes.get())
        assertEquals(if (duringVerification) 1 else 0, installer.verifications)
        assertTrue(installer.launches.isEmpty())
        assertFalse(model.hasPendingInstall())
        assertTrue(removed.isEmpty())
        if (!duringVerification) {
            assertEquals(77L, model.getActiveDownloadId())
            installer.duringQuery = {}
            installer.status = DownloadManager.STATUS_FAILED
            model.handleDownloadCompletion(77L)
            installer.work.awaitIdle()
            assertEquals(InstallState.DOWNLOAD_FAILED, model.getCurrentInstallState())
            assertEquals(77L, awaitRemoval())
        }
    }

    @Test(timeout = 60_000)
    fun duplicateBroadcastFinishesWithoutCancellingTheVerifyingProbe() {
        val installer = RecordingInstaller(checkedRelease(beta = false))
        val finishes = AtomicInteger()
        installer.duringVerification = {
            assertFalse(installer.handleTerminalDownload(app, Runnable { finishes.incrementAndGet() }, 0L))
            assertEquals(1, finishes.get())
        }
        assertTrue(installer.handleTerminalDownload(app, Runnable { finishes.incrementAndGet() }, 8_000L))
        installer.work.awaitIdle()
        assertEquals(2, finishes.get())
        assertEquals(1, installer.verifications)
        assertEquals(listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), installer.launches)
    }

    @Test(timeout = 60_000)
    fun interruptedEnqueueDiscardsOnlyTheReturnedIdAndReleasesTheAttempt() {
        checkedRelease(beta = true)
        enqueueApk = {
            Thread.currentThread().interrupt()
            UpdateModel.OwnedDownload(75L) { removed.add(75L) }
        }
        val attempt = FutureTask {
            assertEquals(-1L, model.update())
            Thread.currentThread().isInterrupted
        }
        Thread(attempt, "interrupted-apk-enqueue").start()
        assertTrue(attempt.get(10, SECONDS))
        assertEquals(75L, awaitRemoval())
        assertEquals(InstallState.DOWNLOAD_FAILED, model.getCurrentInstallState())
        assertEquals(-1L, model.getActiveDownloadId())
        assertFalse(::activeInstaller.isInitialized)
    }

    @Test(timeout = 60_000)
    fun updateTapReservesTheDisplayedOfferWithoutBlockingRotationOrRevocation() {
        checkedRelease(beta = true)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val offMain = AtomicBoolean()
        enqueueApk = {
            offMain.set(Looper.myLooper() != Looper.getMainLooper())
            entered.countDown()
            check(release.await(10, SECONDS))
            UpdateModel.OwnedDownload(76L) { removed.add(76L) }
        }
        withActivity { scenario ->
            try {
                scenario.onActivity { activity ->
                    assertText(activity, R.id.update_button, R.string.update_update_button)
                    assertTrue(activity.findViewById<View>(R.id.update_button).performClick())
                    assertText(activity, R.id.progressTextView, R.string.update_downloading_label)
                    assertEquals(INVISIBLE, activity.findViewById<View>(R.id.update_button).visibility)
                }
                assertTrue(entered.await(10, SECONDS))
                assertTrue(offMain.get())
                assertEquals(-1L, model.update())
                assertNull(model.checkForUpdateManifest())
                scenario.recreate()
                scenario.onActivity { assertText(it, R.id.progressTextView, R.string.update_downloading_label) }
                setBeta(false)
                scenario.onActivity { assertText(it, R.id.update_button, R.string.update_check_again_button) }
            } finally {
                release.countDown()
            }
            assertEquals(76L, awaitRemoval())
            assertFalse(::activeInstaller.isInitialized)
            assertEquals(InstallState.IDLE, model.getCurrentInstallState())
            assertEquals(2, server.requestCount)
        }
    }

    @Test(timeout = 60_000)
    fun optOutWhileEnqueueIsBlockedDiscardsLateIdWithoutRegistering() {
        checkedRelease(beta = true)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        enqueueApk = {
            entered.countDown()
            assertTrue(release.await(10, SECONDS))
            UpdateModel.OwnedDownload(73L) { removed.add(73L) }
        }
        val queued = FutureTask { model.update() }
        Thread(queued, "blocked-apk-enqueue").start()
        try {
            assertTrue(entered.await(10, SECONDS))
            setBeta(false)
        } finally {
            release.countDown()
        }
        assertEquals(-1L, queued.get(10, SECONDS))
        assertEquals(73L, awaitRemoval())
        assertFalse(::activeInstaller.isInitialized)
        assertEquals(InstallState.IDLE, model.getCurrentInstallState())
        assertNull(observed.get())
    }

    @Test(timeout = 60_000)
    fun optOutWhilePermissionReturnIsVerifyingDoesNotWaitOrLaunch() {
        val installer = stagePermission(checkedRelease(beta = true))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        installer.granted = true
        installer.duringVerification = {
            entered.countDown()
            assertTrue(release.await(10, SECONDS))
        }
        try {
            instrumentation.runOnMainSync { model.resumePendingInstall() }
            assertTrue(entered.await(10, SECONDS))
            assertEquals(InstallState.VERIFYING, model.getCurrentInstallState())
            setBeta(false)
            assertEquals(InstallState.IDLE, model.getCurrentInstallState())
        } finally {
            release.countDown()
            installer.work.awaitIdle()
        }
        assertEquals(42L, awaitRemoval())
        assertEquals(listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), installer.launches)
        assertNull(observed.get())
    }

    @Test(timeout = 60_000)
    fun permissionReturnRechecksBetaAfterVerificationWithoutRelyingOnListener() {
        // Keep this receiver independent of model cancellation to exercise the handoff guard.
        val installer = RecordingInstaller(checkedRelease(beta = true))
        installer.requestPermission(app)
        installer.granted = true
        installer.duringVerification = { setBeta(false) }
        installer.resumePendingInstall(app)
        installer.work.awaitIdle()
        assertEquals(1, installer.verifications)
        assertFalse(installer.hasPendingInstall())
        assertEquals(listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), installer.launches)
        assertEquals(InstallState.IDLE, installer.states.last())
    }

    @Test(timeout = 60_000)
    fun androidJsonNullIsAbsentOnlyForOptionalSignedFields() {
        val current = CURRENT_VERSION_CODE.toLong()
        fun parse(data: JSONObject) = Manifest(sign(data), current, publicKey, "stable", "adaway")

        // put(key, null) removes the field; JSONObject.NULL serializes an explicit JSON null.
        for (value in arrayOf<Any?>(null, JSONObject.NULL, "", "  ")) {
            assertNull(parse(payload(CURRENT_VERSION_CODE).put("apkUrl", value)).apkUrl)
            val optional = payload(CURRENT_VERSION_CODE).put("channel", value).put("store", value)
            val parsed = Manifest(sign(optional), current, publicKey)
            assertNull(parsed.channel)
            assertNull(parsed.store)
            for (key in listOf("channel", "store", "expiresAt")) {
                assertThrows(JSONException::class.java) {
                    parse(payload(CURRENT_VERSION_CODE).put(key, value))
                }
            }
        }
        for (key in listOf("apkUrl", "channel", "store", "expiresAt")) {
            assertThrows(JSONException::class.java) {
                parse(payload(CURRENT_VERSION_CODE).put(key, "null"))
            }
        }
        val literal = payload(CURRENT_VERSION_CODE).put("channel", "null").put("store", "null")
        val parsed = Manifest(sign(literal), current, publicKey)
        assertEquals("null", parsed.channel)
        assertEquals("null", parsed.store)
    }

    @Test(timeout = 60_000)
    fun oversizedSignedMetadataAndPrivateErrorBodiesAreRejectedWithoutDisclosure() {
        val marker = "PRIVATE-UPDATE-BODY-417"
        val captured = StringBuffer()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                captured.append(message).append(t)
            }
        }
        val signed = envelope(CURRENT_VERSION_CODE + 1)
        server.enqueue(response(200, signed.padEnd(MetadataBody.DETAIL_BYTES, ' ')))
        server.enqueue(response(200, signed.padEnd(MetadataBody.DETAIL_BYTES + 1, ' ')))
        server.enqueue(response(200, "{\"invalid\":\"$marker\""))
        Timber.plant(tree)
        try {
            assertTrue(checkNotNull(model.checkForUpdateManifest()).updateAvailable)
            instrumentation.waitForIdleSync()
            repeat(2) {
                assertNull(model.checkForUpdateManifest())
                instrumentation.waitForIdleSync()
                assertNull(observed.get())
                assertEquals(InstallState.CHECK_FAILED, model.getCurrentInstallState())
            }
        } finally {
            Timber.uproot(tree)
        }
        assertTrue(captured.contains("JSONException"))
        assertFalse(captured.contains(marker))
    }

    @Test(timeout = 60_000)
    fun decodedReleaseListingIsBoundedBeforeSelectingOrRequestingAnAsset() {
        setBeta(true)
        val compressed = Buffer()
        GZIPOutputStream(compressed.outputStream()).use { gzip ->
            gzip.write(releaseJson(beta = true).toByteArray())
            val padding = ByteArray(8192) { 32 }
            repeat(MetadataBody.DIRECTORY_CATALOG_BYTES / padding.size) { gzip.write(padding) }
        }
        server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(compressed).build())
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE + 1, "beta")))
        assertNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        assertEquals(InstallState.CHECK_FAILED, model.getCurrentInstallState())
        assertNull(observed.get())
        assertEquals(1, server.requestCount)
        assertEquals("/repos/stevesolun/AdAway/releases", nextUrl().encodedPath)
    }

    @Test(timeout = 60_000)
    fun stoppedOrDisabledWorkerDoesNotNotifyAfterASignedResponse() {
        val preferences = app.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        val key = app.getString(R.string.pref_update_check_app_daily_key)
        val field = AdAwayApplication::class.java.getDeclaredField("updateModel").apply { isAccessible = true }
        val previous = app.getUpdateModel()
        val signed = envelope(CURRENT_VERSION_CODE + 1)
        field.set(app, model)
        try {
            for (mode in listOf("stopped", "disabled", "enabled")) {
                preferences.edit().putBoolean(key, true).apply()
                val worker = TestListenableWorkerBuilder.from(app, RecordingWorker::class.java).build()
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (mode == "stopped") worker.stop(WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY)
                        if (mode == "disabled") preferences.edit().putBoolean(key, false).apply()
                        return response(200, signed)
                    }
                }
                worker.doWork()
                instrumentation.waitForIdleSync()
                assertStableRequest(nextUrl())
                assertTrue(checkNotNull(observed.get()).updateAvailable)
                assertEquals(mode, if (mode == "enabled") 1 else 0, worker.notifications)
            }
        } finally {
            field.set(app, previous)
            preferences.edit().putBoolean(key, false).apply()
        }
    }

    class RecordingWorker(context: Context, params: WorkerParameters) :
        ApkUpdateService.ApkUpdateWorker(context, params) {
        var notifications = 0
        override fun notifyUpdate(offer: Manifest) { notifications++ }
    }

    @Test(timeout = 60_000)
    fun appAlertIsLimitedToSignedLifetimeAndKeepsTheUpdateAction() {
        val offer = checkedRelease(beta = false)
        val expiry = offer.expiresAt
        val alert = checkNotNull(ApkUpdateService.buildNotification(app, offer, expiry.minusMillis(1_250)))
        assertEquals(1_250L, alert.timeoutAfter)
        assertEquals(NotificationHelper.UPDATE_NOTIFICATION_CHANNEL, alert.channelId)
        assertEquals(NotificationHelper.buildUpdateApplicationNotification(app).contentIntent, alert.contentIntent)
        assertNull(ApkUpdateService.buildNotification(app, offer, expiry.minusNanos(1)))
        assertNull(ApkUpdateService.buildNotification(app, offer, expiry))
        assertNull(ApkUpdateService.buildNotification(app, offer, expiry.plusSeconds(1)))
        assertEquals(0, clearedAlerts.get())
    }

    @Test(timeout = 60_000)
    fun onlyCurrentNegativeChecksWithdrawTheAppAlert() {
        val available = response(200, envelope(CURRENT_VERSION_CODE + 1))
        withDelayedCheck(response(404), available) {
            assertTrue(checkNotNull(model.checkForUpdateManifest()).updateAvailable)
            instrumentation.waitForIdleSync()
        }
        assertEquals(0, clearedAlerts.get())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = response(200, envelope(CURRENT_VERSION_CODE))
        }
        val current = checkNotNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        assertFalse(current.updateAvailable)
        assertNull(ApkUpdateService.buildNotification(app, current))
        assertEquals(1, clearedAlerts.get())
    }

    @Test(timeout = 60_000)
    fun failedManifestDownloadClearsPreviouslyAvailableUpdate() {
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE + 1)))
        val checked = model.checkForUpdateManifest()
        assertNotNull("Workers must receive the freshly downloaded manifest directly.", checked)
        instrumentation.waitForIdleSync()
        val available = checkNotNull(observed.get())
        assertSame(checked, available)
        assertEquals(CURRENT_VERSION_CODE + 1, available.versionCode)
        assertTrue(available.updateAvailable)
        assertEquals("Network failure regression test", available.changelog)
        assertStableRequest(nextUrl())

        server.enqueue(response(500, "server unavailable"))
        assertNull("A failed check must not return a previous update.", model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        assertNull("A failed check must clear stale update availability.", observed.get())
        assertEquals(1, clearedAlerts.get())
        assertStableRequest(nextUrl())
    }

    @Test(timeout = 60_000)
    fun currentSignedVersionIsPublishedButCannotStartDownload() {
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE)))
        val checked = checkNotNull(model.checkForUpdateManifest())
        assertFalse(checked.updateAvailable)
        instrumentation.waitForIdleSync()
        assertSame(checked, observed.get())
        assertEquals("Current metadata cannot authorize a reinstall.", -1L, model.update())
        assertEquals(1, server.requestCount)
    }

    @Test(timeout = 60_000)
    fun lateAvailableResultCannotUndoNewerStable404() {
        withDelayedCheck(response(200, envelope(CURRENT_VERSION_CODE + 1)), response(404)) {
            assertNull(model.checkForUpdateManifest())
            instrumentation.waitForIdleSync()
            assertEquals(InstallState.STABLE_FEED_UNAVAILABLE, model.getCurrentInstallState())
        }
        assertEquals(InstallState.STABLE_FEED_UNAVAILABLE, model.getInstallState().value)
        assertNull(observed.get())
        assertEquals(-1L, model.update())
    }

    @Test(timeout = 60_000)
    fun late404CannotEraseExplicitRetryAndPassiveCheckCannotStealIt() {
        withDelayedCheck(response(404), response(200, envelope(CURRENT_VERSION_CODE))) {
            instrumentation.runOnMainSync { model.prepareManifestRefresh() }
            assertNull(model.checkForUpdateManifest())
            assertEquals(1, server.requestCount)
            model.refreshManifest()
        }
        assertEquals(InstallState.IDLE, model.getInstallState().value)
        assertEquals(CURRENT_VERSION_CODE, checkNotNull(observed.get()).versionCode)
        assertEquals(2, server.requestCount)
    }

    @Test(timeout = 60_000)
    fun previousOffersExpiryCannotCancelAFreshCheckInFlight() {
        val expired = AtomicBoolean()
        val previous = expiringOffer(expired)
        val version = CURRENT_VERSION_CODE + 2
        withDelayedCheck(response(200, envelope(version)), response(500), expectedVersion = version) {
            expired.set(true)
            instrumentation.runOnMainSync {
                // A stale delivery can outlive the timer that was posted for that offer.
                (model.getManifest() as MutableLiveData<Manifest?>).value = previous
                model.expireAuthorization()
            }
            assertEquals(InstallState.CHECKING, model.getCurrentInstallState())
        }
        assertEquals(InstallState.IDLE, model.getCurrentInstallState())
        assertEquals(version, checkNotNull(observed.get()).versionCode)
        assertEquals(1, server.requestCount)
    }

    @Test(timeout = 60_000)
    fun delayedResponseExpiredInTransitIsRejectedByTheRealCheck() {
        val expiry = Instant.now().plusSeconds(1)
        val expiring = sign(payload(CURRENT_VERSION_CODE + 1).put("expiresAt", expiry.toString()))
        withDelayedCheck(response(200, expiring), response(200, envelope(CURRENT_VERSION_CODE))) {
            // The old offer's timer must not supersede CHECKING. The signed response must
            // still be checked against the time at which the delayed body actually arrives.
            val remaining = expiry.toEpochMilli() - Instant.now().toEpochMilli()
            if (remaining >= 0L) SystemClock.sleep(remaining + 1L)
            instrumentation.runOnMainSync { model.expireAuthorization() }
            assertEquals(InstallState.CHECKING, model.getCurrentInstallState())
        }
        assertEquals(InstallState.CHECK_FAILED, model.getCurrentInstallState())
        assertNull(observed.get())
        assertEquals(-1L, model.update())
        assertFalse(checkNotNull(model.checkForUpdateManifest()).updateAvailable)
    }

    @Test(timeout = 60_000)
    fun activeManifestObserverLosesExpiredOfferWithoutAnUpdateActivity() {
        val expired = CountDownLatch(1)
        val states = Observer<InstallState> { if (it == InstallState.METADATA_EXPIRED) expired.countDown() }
        instrumentation.runOnMainSync { model.getInstallState().observeForever(states) }
        try {
            val data = payload(CURRENT_VERSION_CODE + 1)
                .put("expiresAt", Instant.now().plusSeconds(3).toString())
            server.enqueue(response(200, sign(data)))
            val checked = checkNotNull(model.checkForUpdateManifest())
            instrumentation.waitForIdleSync()
            assertSame(checked, observed.get())
            assertTrue(expired.await(10, SECONDS))
            assertNull(observed.get())
            assertEquals(1, clearedAlerts.get())
            assertEquals(1, server.requestCount)
            assertEquals(-1L, model.update())
        } finally {
            instrumentation.runOnMainSync { model.getInstallState().removeObserver(states) }
        }
    }

    @Test(timeout = 60_000)
    fun reactivationExpiresTransferBeforeRedeliveringTheOffer() {
        val expired = AtomicBoolean()
        val offer = expiringOffer(expired)
        providerStatus = DownloadManager.STATUS_RUNNING
        enqueueApk = { UpdateModel.OwnedDownload(74L) { removed.add(74L) } }
        instrumentation.runOnMainSync {
            assertEquals(74L, model.update())
            model.getManifest().removeObserver(observer)
        }
        activeInstaller.work.awaitIdle()
        assertSame(offer, observed.get())
        expired.set(true)
        val deliveries = mutableListOf<Manifest?>()
        val returning = Observer<Manifest?> { deliveries.add(it) }
        instrumentation.runOnMainSync {
            model.getManifest().observeForever(returning)
            model.getManifest().removeObserver(returning)
        }
        assertEquals(listOf<Manifest?>(null), deliveries)
        assertEquals(InstallState.METADATA_EXPIRED, model.getCurrentInstallState())
        assertEquals(74L, awaitRemoval())
        assertEquals(-1L, model.getActiveDownloadId())
        assertEquals(0, activeInstaller.verifications)
    }

    @Test(timeout = 60_000)
    fun supersedingStateInvalidatesAnInFlightCheck() {
        withDelayedCheck(response(200, envelope(CURRENT_VERSION_CODE + 1)), response(500)) {
            publishState(InstallState.METADATA_EXPIRED)
        }
        assertEquals(InstallState.METADATA_EXPIRED, model.getInstallState().value)
        assertNull(observed.get())
        assertEquals(-1L, model.update())
        assertEquals(1, server.requestCount)
    }

    @Test(timeout = 60_000)
    fun passiveChecksLeaveActiveDownloadAndPermissionReturnAlone() {
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE + 1)))
        server.enqueue(response(404))
        val available = checkNotNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        for (state in listOf(InstallState.DOWNLOADING, InstallState.VERIFYING, InstallState.PERMISSION_REQUIRED)) {
            publishState(state)
            model.checkForUpdate()
            assertNull(model.checkForUpdateManifest())
            instrumentation.waitForIdleSync()
            assertEquals(state, model.getInstallState().value)
            assertSame(available, observed.get())
            assertEquals(1, server.requestCount)
        }
    }

    @Test(timeout = 60_000)
    fun passiveCheckReplacesExpiredPermissionReturnWithoutAnActivity() {
        val expired = AtomicBoolean()
        val installer = stageExpiringPermission(expired)
        // Settings is still open. A check must not steal a live continuation.
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE)))
        assertNull(model.checkForUpdateManifest())
        assertTrue(model.hasPendingInstall())
        assertEquals(0, server.requestCount)

        expired.set(true)
        val replacement = checkNotNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        assertSame(replacement, observed.get())
        assertStableRequest(nextUrl())
        assertFalse(model.hasPendingInstall())
        installer.granted = true
        installer.resumePendingInstall(app)
        installer.work.awaitIdle()
        assertEquals(1, installer.verifications)
        assertEquals(listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), installer.launches)
    }

    @Test(timeout = 60_000)
    fun reopeningUpdatesExpiresPermissionBeforeAttemptingToResume() {
        val expired = AtomicBoolean()
        val installer = stageExpiringPermission(expired)
        installer.granted = true
        expired.set(true)
        withActivity { scenario ->
            scenario.onActivity { activity ->
                assertEquals(InstallState.METADATA_EXPIRED, model.getCurrentInstallState())
                assertFalse(installer.hasPendingInstall())
                assertEquals(1, installer.verifications)
                assertFailedUi(activity, R.string.update_metadata_expired_label)
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test(timeout = 60_000)
    fun passiveCheckRecoversAnUnobservedDownloadOnlyAfterTrackingTimeout() {
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE + 1)))
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE)))
        checkNotNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        val id = UpdateModel::class.java.getDeclaredField("activeDownloadId").apply { isAccessible = true }
        val start = UpdateModel::class.java.getDeclaredField("downloadStartedAt").apply { isAccessible = true }
        id.setLong(model, 42L)
        start.setLong(model, SystemClock.elapsedRealtime())
        publishState(InstallState.DOWNLOADING)
        assertNull(model.checkForUpdateManifest())
        assertEquals(1, server.requestCount)

        start.setLong(model, SystemClock.elapsedRealtime() - MINUTES.toMillis(15) - 1)
        val replacement = checkNotNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        assertEquals(-1L, id.getLong(model))
        assertSame(replacement, observed.get())
        assertFalse(replacement.updateAvailable)
        assertEquals(2, server.requestCount)
    }

    private fun stageExpiringPermission(expired: AtomicBoolean): RecordingInstaller =
        stagePermission(expiringOffer(expired))

    private fun expiringOffer(expired: AtomicBoolean): Manifest {
        val manifest = object : Manifest(
            envelope(CURRENT_VERSION_CODE + 1), CURRENT_VERSION_CODE.toLong(), publicKey, "stable", "adaway"
        ) {
            override fun isExpired() = expired.get() || super.isExpired()
        }
        instrumentation.runOnMainSync { (model.getManifest() as MutableLiveData<Manifest?>).value = manifest }
        return manifest
    }

    private fun setBeta(enabled: Boolean) {
        instrumentation.runOnMainSync {
            app.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(app.getString(R.string.pref_update_include_beta_releases_key), enabled)
                .apply()
        }
        assertEquals(if (enabled) "beta" else "stable", model.getChannel())
    }

    private fun checkedRelease(beta: Boolean): Manifest {
        setBeta(true)
        val channel = if (beta) "beta" else "stable"
        server.enqueue(releaseListing(beta))
        server.enqueue(response(200, envelope(CURRENT_VERSION_CODE + 1, channel)))
        val manifest = checkNotNull(model.checkForUpdateManifest())
        instrumentation.waitForIdleSync()
        assertSame(manifest, observed.get())
        assertEquals(channel, manifest.channel)
        assertEquals("/repos/stevesolun/AdAway/releases", nextUrl().encodedPath)
        assertEquals(channel, nextUrl().queryParameter("channel"))
        return manifest
    }

    private class RecordingInstaller(
        manifest: Manifest,
        private val id: Long = 42L,
        onState: Consumer<InstallState>? = null,
        val states: MutableList<InstallState> = mutableListOf(),
    ) : ApkDownloadReceiver(id, manifest, null, { states.add(it); onState?.accept(it) }) {
        val work = ApkWorkProbe()
        var status = DownloadManager.STATUS_SUCCESSFUL
        var granted = false
        var verifications = 0
        var duringQuery: () -> Unit = {}
        var duringVerification: () -> Unit = {}
        val launches = mutableListOf<String>()

        override fun executeAsync(task: Runnable) = super.executeAsync(work.record(task))

        override fun queryDownload(context: Context) =
            MatrixCursor(arrayOf(DownloadManager.COLUMN_ID, DownloadManager.COLUMN_STATUS)).apply {
                duringQuery()
                addRow(arrayOf<Any>(id, status))
            }

        override fun getDownloadedApkUri(context: Context): Uri = Uri.parse("content://downloads/test")

        fun requestPermission(context: Context) = installApk(context, Uri.parse("content://downloads/test"))

        override fun canRequestPackageInstalls(context: Context) = granted

        override fun isVerifiedApk(context: Context, apkUri: Uri): Boolean {
            verifications++
            duringVerification()
            return true
        }

        override fun startActivityIfResolvable(context: Context, intent: Intent, target: String): Boolean {
            launches.add(checkNotNull(intent.action))
            return true
        }
    }

    private fun awaitRemoval(): Long = checkNotNull(removed.poll(5, SECONDS))

    private fun stagePermission(manifest: Manifest): RecordingInstaller {
        assertSame(manifest, model.getManifest().value)
        enqueueApk = { UpdateModel.OwnedDownload(42L) { removed.add(42L) } }
        instrumentation.runOnMainSync { assertEquals(42L, model.update()) }
        activeInstaller.work.awaitIdle()
        assertTrue(model.hasPendingInstall())
        assertEquals(InstallState.PERMISSION_REQUIRED, model.getCurrentInstallState())
        return activeInstaller
    }

    private fun publishState(state: InstallState) {
        val setter = UpdateModel::class.java.getDeclaredMethod("setInstallState", InstallState::class.java)
        setter.isAccessible = true
        instrumentation.runOnMainSync { setter.invoke(model, state) }
    }

    private fun withDelayedCheck(
        first: MockResponse,
        later: MockResponse,
        discovery: MockResponse? = null,
        expectedVersion: Int? = null,
        during: () -> Unit,
    ) {
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstRequest = AtomicBoolean(true)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (discovery != null && request.url.encodedPath == "/repos/stevesolun/AdAway/releases") {
                    return discovery
                }
                if (!firstRequest.getAndSet(false)) return later
                waiting.countDown()
                return if (release.await(10, SECONDS)) first else response(500)
            }
        }
        val older = FutureTask { model.checkForUpdateManifest() }
        Thread(older, "older-manifest-check").start()
        try {
            assertTrue("The first request did not reach the server", waiting.await(10, SECONDS))
            during()
        } finally {
            release.countDown()
        }
        val result = older.get(10, SECONDS)
        instrumentation.waitForIdleSync()
        if (expectedVersion == null) {
            assertNull("A superseded or expired check must not notify through the worker", result)
        } else {
            assertEquals(expectedVersion.toInt(), checkNotNull(result).versionCode)
            assertSame(result, observed.get())
        }
    }

    private fun withActivity(test: (ActivityScenario<UpdateActivity>) -> Unit) {
        val field = AdAwayApplication::class.java.getDeclaredField("updateModel").apply { isAccessible = true }
        val previous = app.getUpdateModel()
        val intent = Intent(app, UpdateActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        field.set(app, model)
        try {
            ActivityScenario.launch<UpdateActivity>(intent).use(test)
        } finally {
            field.set(app, previous)
        }
    }

    private fun tapCheck(scenario: ActivityScenario<UpdateActivity>, label: Int, expected: InstallState) {
        val completed = CountDownLatch(1)
        val observer = Observer<InstallState> { if (it == expected) completed.countDown() }
        try {
            scenario.onActivity { activity ->
                val button = activity.findViewById<TextView>(R.id.update_button)
                assertEquals(VISIBLE, button.visibility)
                assertText(activity, R.id.update_button, label)
                assertTrue(button.performClick())
                assertText(activity, R.id.progressTextView, R.string.update_checking_label)
                assertEquals(INVISIBLE, button.visibility)
                val bar = activity.findViewById<ProgressBar>(R.id.downloadProgressBar)
                assertEquals(VISIBLE, bar.visibility)
                assertTrue(bar.isIndeterminate)
                // Attach after CHECKING, so a repeated 404 cannot satisfy this with the old result.
                model.getInstallState().observeForever(observer)
            }
            assertTrue("Check did not finish with $expected", completed.await(10, SECONDS))
            instrumentation.waitForIdleSync()
        } finally {
            instrumentation.runOnMainSync { model.getInstallState().removeObserver(observer) }
        }
    }

    private fun assertFailedUi(activity: UpdateActivity, label: Int) {
        assertTrue(model.getManifest().isInitialized)
        assertNull(model.getManifest().value)
        assertText(activity, R.id.headerTextView, R.string.update_title)
        assertText(activity, R.id.progressTextView, label)
        assertEquals(VISIBLE, activity.findViewById<View>(R.id.progressTextView).visibility)
        assertEquals(GONE, activity.findViewById<View>(R.id.changelogTitleTextView).visibility)
        assertEquals(GONE, activity.findViewById<View>(R.id.changelogTextView).visibility)
        assertEquals("", activity.findViewById<TextView>(R.id.changelogTextView).text.toString())
        assertEquals(VISIBLE, activity.findViewById<View>(R.id.update_button).visibility)
        assertText(activity, R.id.update_button, R.string.update_check_again_button)
        assertNoProgress(activity)
    }

    private fun assertCurrentUi(activity: UpdateActivity) {
        assertText(activity, R.id.headerTextView, R.string.update_up_to_date_header)
        assertEquals(VISIBLE, activity.findViewById<View>(R.id.changelogTitleTextView).visibility)
        assertEquals(GONE, activity.findViewById<View>(R.id.update_button).visibility)
        assertEquals("", activity.findViewById<TextView>(R.id.progressTextView).text.toString())
        assertNoProgress(activity)
    }

    private fun assertNoProgress(activity: UpdateActivity) {
        val bar = activity.findViewById<ProgressBar>(R.id.downloadProgressBar)
        assertEquals(GONE, bar.visibility)
        assertFalse(bar.isIndeterminate)
        assertEquals(0, bar.progress)
    }

    private fun assertText(activity: UpdateActivity, id: Int, expected: Int) {
        assertEquals(activity.getString(expected), activity.findViewById<TextView>(id).text.toString())
    }

    private fun assertStableRequest(url: HttpUrl) {
        assertEquals("/stevesolun/AdAway/releases/latest/download/manifest.json", url.encodedPath)
        assertEquals(CURRENT_VERSION_CODE.toString(), url.queryParameter("versionCode"))
        assertEquals(Build.VERSION.SDK_INT.toString(), url.queryParameter("sdkCode"))
        assertEquals("stable", url.queryParameter("channel"))
        assertEquals("adaway", url.queryParameter("store"))
    }

    private fun nextUrl(): HttpUrl = checkNotNull(server.takeRequest(5, SECONDS)).url

    private fun response(code: Int, body: String = ""): MockResponse =
        MockResponse.Builder().code(code).body(body).build()

    private fun releaseListing(beta: Boolean): MockResponse = response(200, releaseJson(beta))

    private fun releaseJson(beta: Boolean): String {
        val asset = JSONObject().put("name", "manifest.json")
            .put("browser_download_url", "https://github.com$ASSET_PATH")
        val release = JSONObject().put("tag_name", "v13.5.1")
            .put("draft", false).put("prerelease", beta)
            .put("published_at", "2026-10-03T00:00:00Z")
            .put("assets", JSONArray().put(asset))
        return JSONArray().put(release).toString()
    }

    private fun envelope(versionCode: Int, channel: String = "stable"): String =
        sign(payload(versionCode, channel))

    private fun payload(versionCode: Int, channel: String = "stable"): JSONObject =
        JSONObject()
            .put("version", "13.5.1-test")
            .put("versionCode", versionCode)
            .put("changelog", "Network failure regression test")
            .put("apkSha256", SHA256)
            .put("signingCertificateSha256", SHA256)
            .put("apkUrl", "https://app.adaway.org/adaway.apk?versionCode=$versionCode")
            .put("channel", channel)
            .put("store", "adaway")
            .put("expiresAt", Instant.now().plusSeconds(3600).toString())

    private fun sign(data: JSONObject): String {
        val payload = data.toString()
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(payload.toByteArray(Charsets.UTF_8))
        return JSONObject().put("payload", payload)
            .put("signature", Base64.getEncoder().encodeToString(signer.sign())).toString()
    }

    private companion object {
        private const val CURRENT_VERSION_CODE = 100
        private const val ASSET_PATH = "/stevesolun/AdAway/releases/download/v13.5.1/manifest.json"
        private const val SHA256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }
}
