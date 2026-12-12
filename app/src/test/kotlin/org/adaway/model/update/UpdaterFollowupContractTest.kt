package org.adaway.model.update

import org.adaway.model.update.UpdateModel.InstallState
import org.adaway.ui.update.InstallDownloadStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/** Host-only wiring guards, not a substitute for Android behavioral execution. */
class UpdaterFollowupContractTest {
    @Test
    fun productionReceiverCapturesExpiryFromSameVerifiedManifestAsHashes() {
        val receiver = updaterSource("model/update/ApkDownloadReceiver.kt")
        receiver.inOrder(
            "private val expiresAt: Instant,",
            "internal constructor( downloadId: Long, manifest: Manifest,",
            "downloadId, manifest.apkSha256, manifest.signingCertificateSha256,",
            "manifest.expiresAt, Clock.systemUTC(), onTerminal, onState, manifest",
        )
        // Kotlin enforces the non-null Instant constructor parameter. No public raw-hash path.
        val constructors = ApkDownloadReceiver::class.java.constructors
        assertTrue(constructors.isNotEmpty())
        assertTrue(constructors.all { Manifest::class.java in it.parameterTypes })
        updaterSource("model/update/UpdateModel.kt").inOrder(
            "internal fun requestDownload(offer: Manifest)",
            "val token = reserveDownload(offer)",
            "downloadIO().execute { enqueueDownload(token) }",
            "manifest == null || !manifest.updateAvailable",
            "offer != null && offer !== manifest",
            "!manifest.isAllowedOn(getChannel())",
            "manifest.isExpired()",
            "setInstallState(InstallState.DOWNLOADING)",
            "if (token != revision) return -1L",
            "download(manifest)",
            "if (token != revision || this.manifest.value !== manifest)",
            "queued?.discard()",
            "createReceiver(downloadId, manifest) { onInstallState(downloadId, it) }",
            "ApkDownloadReceiver( downloadId, manifest,",
        )
    }

    @Test
    fun expiryIsInclusiveAndDropsPendingContinuation() {
        val receiver = updaterSource("model/update/ApkDownloadReceiver.kt")
        receiver.substringAfter("private fun requireFreshAuthorization(context: Context)")
            .substringBefore("fun canRequestPackageInstalls").inOrder(
                "if (cancelled) return false",
                "!expiresAt.isAfter(clock.instant())",
                "pendingInstallUri = null",
                "InstallState.METADATA_EXPIRED",
                "return false",
                "!signedManifest.isAllowedOn(currentUpdateChannel(context))",
                "cancel()",
                "onState.accept(InstallState.IDLE)",
                "return false",
            )
        receiver.substringBefore("private fun requireFreshAuthorization(context: Context)").inOrder(
            "fun resumePendingInstall",
            "synchronized(handoffLock)",
            "pendingInstallUri = null",
            "!requireFreshAuthorization(context)",
            "if (!canRequestPackageInstalls(context))",
            "InstallState.PERMISSION_DENIED",
            "return",
            "executeAsync {",
            "verifyAndHandoff(context, { verify(context) { apkUri } })",
        )
        receiver.substringBefore("private fun reportLaunchFailure(context: Context)").inOrder(
            "@Synchronized protected open fun installApk",
            "!requireFreshAuthorization(context)",
            "Intent(ACTION_INSTALL_PACKAGE)",
        )
    }

    @Test
    fun metadataIsBoundedBeforeParsingAndCheckFailuresDoNotLogResponseDetails() {
        val model = updaterSource("model/update/UpdateModel.kt")
        model.inOrder("val verified = Manifest(", "MetadataBody.read(response.body, MetadataBody.DETAIL_BYTES)")
        model.inOrder("MetadataBody.read(response.body, MetadataBody.DIRECTORY_CATALOG_BYTES)",
            "ReleaseManifestSource.latest(JSONArray(listing)")
        assertFalse(model.contains("response.body.string()"))
        assertFalse(model.contains("Timber.w(exception,"))
        assertFalse(model.contains("exception.message"))
    }

    @Test
    fun finalHandoffChecksAuthorizationAfterActivityResolution() {
        updaterSource("model/update/ApkDownloadReceiver.kt").inOrder(
            "fun startActivityIfResolvable",
            "resolveActivity(context.packageManager)",
            "!requireFreshAuthorization(context)",
            "synchronized(handoffLock)",
            "if (cancelled) return false",
            "context.startActivity(intent)",
        )
    }

    @Test
    fun pollingCannotClaimInstallSuccessOrClobberReceiverOutcome() {
        val viewModel = updaterSource("ui/update/UpdateViewModel.kt")
        assertFalse(viewModel.contains("CompleteDownloadStatus("))
        assertTrue(viewModel.contains("updateModel.getInstallState()"))
        viewModel.inOrder(
            "private fun isTracking",
            "trackedDownload.get() == downloadId",
            "getCurrentInstallState() == InstallState.DOWNLOADING",
            "updateModel.getActiveDownloadId() == downloadId",
            "if (isTracking(downloadId)) { updateModel.handleDownloadCompletion(downloadId)",
            "private fun postProgress",
            "if (isTracking(downloadId)) downloadProgress.value = progress",
        )
    }

    @Test
    fun retryAndRefetchAreExplicitAndAllNewStatusStringsExist() {
        val activity = updaterSource("ui/update/UpdateActivity.kt")
        activity.inOrder("retry -> VISIBLE", "progress != null -> INVISIBLE")
        activity.inOrder("val active = progress != null && !retry", "visibility = if (active) VISIBLE else GONE")
        val status = updaterSource("ui/update/InstallDownloadStatus.kt")
        assertTrue(status.contains("R.string.update_check_again_button"))
        updaterSource("ui/update/UpdateViewModel.kt").inOrder(
            "state.requiresCheck()",
            "updateModel.prepareManifestRefresh()",
            "updateModel::refreshManifest",
            "return",
            "updateModel.requestDownload(offer)",
        )

        val names = attributes("values/strings_update.xml", "string", "name")
        val references = Regex("""R\.string\.(update_[a-z_]+)""").findAll(status)
        for (match in references) {
            assertTrue("Missing string: " + match.value, match.groupValues[1] in names)
        }
        assertTrue("update_stable_unavailable_label" in names)
        assertTrue("update_stable_unavailable_label" in attributes("values-iw/strings_update.xml", "string", "name"))
    }

    @Test
    fun installerOpenedRetainsRetryWithoutAutomaticRelaunch() {
        val receiver = updaterSource("model/update/ApkDownloadReceiver.kt")
        assertFalse(receiver.contains("InstallState.INSTALLED"))
        receiver.substringBefore("private fun reportLaunchFailure(context: Context)").inOrder(
            "val install = Intent(ACTION_INSTALL_PACKAGE)",
            "pendingInstallUri = null",
            "startActivityIfResolvable",
            "onState.accept(InstallState.INSTALLER_OPENED)",
        )
        assertTrue(InstallDownloadStatus(InstallState.INSTALLER_OPENED).canRetry())
    }

    @Test
    fun retryUiTestUsesActualLayoutIdsNotBindingPropertyNames() {
        val ids = attributes("layout/update_actity.xml", "*", "android:id")
            .filter { it.startsWith("@+id/") }.map { it.removePrefix("@+id/") }.toSet()
        val uiTest = updaterApp.resolve(
            "src/androidTest/java/org/adaway/ui/update/UpdateRetryUiInstrumentedTest.java"
        ).readText()
        val references = Regex("""R\.id\.([a-zA-Z0-9_]+)""").findAll(uiTest)
        for (match in references) {
            assertTrue("Missing layout ID: " + match.value, match.groupValues[1] in ids)
        }
    }

    private fun attributes(path: String, tag: String, name: String): Set<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(updaterApp.resolve("src/main/res/$path"))
        val nodes = document.getElementsByTagName(tag)
        return (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute(name) }.toSet()
    }
}
