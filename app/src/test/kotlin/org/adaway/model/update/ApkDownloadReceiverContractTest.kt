package org.adaway.model.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** Source guards complement the receiver's Android behavioral tests. */
class ApkDownloadReceiverContractTest {
    @Test
    @Throws(IOException::class)
    fun completionRegistrationAcceptsProviderUidAndCancelsOldReceiver() {
        val model = updaterSource("model/update/UpdateModel.kt")
        assertTrue(model.contains("ContextCompat.RECEIVER_EXPORTED"))
        assertFalse(model.contains("ContextCompat.RECEIVER_NOT_EXPORTED"))
        model.inOrder(
            "ContextCompat.registerReceiver(",
            "IntentFilter(ACTION_DOWNLOAD_COMPLETE)",
            "receiver.handleTerminalDownload(context)",
        )
        model.substringAfter("private fun cancelPreviousInstall()").inOrder(
            "activeDownloadId = -1L",
            "val previous = receiver",
            "receiver = null",
            "previous?.cancel()",
            "previous?.unregister(context)",
            "if (previous?.installerOpened != true) revoked?.discard()",
        )
        model.inOrder("val installer = receiver ?: return", "InstallState.PERMISSION_REQUIRED",
            "!canSelfUpdate()", "installer.resumePendingInstall(context)")
        model.inOrder("val id = manager.enqueue(request)", "if (id <= 0) return null",
            "return OwnedDownload(id) { manager.remove(id) }")
        val receiver = updaterSource("model/update/ApkDownloadReceiver.kt")
        receiver.inOrder("internal fun unregister(context: Context)", "unregistered.compareAndSet(false, true)",
            "context.unregisterReceiver(this)")
    }

    @Test
    @Throws(IOException::class)
    fun exportedHintsStillRequireOwnedSuccessfulDownloadAndBothIntegrityChecks() {
        val receiver = updaterSource("model/update/ApkDownloadReceiver.kt")
        receiver.inOrder(
            "intent?.action == ACTION_DOWNLOAD_COMPLETE",
            "downloadId > 0",
            "downloadId == intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)",
            "val pending = goAsync()",
            "handleTerminalDownload(context, Runnable { pending?.finish() }, BROADCAST_BUDGET_MS)",
        )
        assertTrue(receiver.contains("DownloadManager.Query().setFilterById(downloadId)"))
        assertTrue(receiver.contains("cursor.getLong(idColumn) != downloadId"))
        receiver.substringBefore("fun queryDownload").inOrder(
            "internal fun handleTerminalDownload(context: Context, finishBroadcast: Runnable?, budgetMs: Long)",
            "probe.arm()",
            "executeAsync {",
            "getDownloadStatus(context)",
            "status != STATUS_SUCCESSFUL && status != STATUS_FAILED",
            "if (!probe.claimTerminal()) return@executeAsync",
            "verifyAndHandoff(context,",
            "if (status == STATUS_FAILED)",
            "onState.accept(InstallState.DOWNLOAD_FAILED)",
            "null } else {",
            "getDownloadedApkUri(context)",
            "if (!completionPosted) probe.finish()",
            "if (cancelled || finished || expired()) return false",
            "terminalHandled.compareAndSet(false, true)",
            "if (finished) return false",
            "finished = true",
            "finishBroadcast?.run()",
            "unregister(context)",
            "onTerminal?.run()",
        )
        receiver.inOrder(
            "private fun verify(context:",
            "if (!requireFreshAuthorization(context)) return null",
            "isVerifiedApk(context, apkUri)",
            "return apkUri",
            "InstallState.VERIFICATION_FAILED",
            "private fun verifyAndHandoff",
            "val uri = work()",
            "AppExecutors.getInstance().mainThread().execute",
            "if (probe != null && !probe.finish()) return@execute",
            "if (!cancelled && verified != null) installApk(context, verified)",
            "if (probe != null) finishTerminal(context)",
        )
        receiver.inOrder(
            "ApkIntegrityVerifier.matchesSha256(context, apkUri, expectedSha256)",
            "&& ApkIntegrityVerifier.matchesSigningCertificateSha256(",
            "context, apkUri, expectedSigningCertificateSha256",
        )
    }
}

internal val updaterApp: File
    get() = File("app").takeIf { it.isDirectory } ?: File(".")

internal fun updaterSource(path: String): String =
    updaterApp.resolve("src/main/kotlin/org/adaway/$path").readText().replace(Regex("\\s+"), " ")

/** Require every marker, including the first one: a missing guard must not pass as index -1. */
internal fun String.inOrder(vararg markers: String) {
    var start = 0
    for (marker in markers) {
        val index = indexOf(marker, start)
        assertTrue("Missing or out-of-order updater guard: $marker", index >= 0)
        start = index + marker.length
    }
}
