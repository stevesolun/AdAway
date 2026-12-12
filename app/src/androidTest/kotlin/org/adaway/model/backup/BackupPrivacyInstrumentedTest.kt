package org.adaway.model.backup

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import timber.log.Timber
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class BackupPrivacyInstrumentedTest {
    @Test
    fun malformedBackupContentsAndPrivateFilenameNeverReachLogs() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val fixture = File.createTempFile("backup-private-filename", ".json", app.cacheDir)
        val marker = "private-source-token-should-not-appear"
        val messages = StringBuffer()
        val failures = CountDownLatch(2)
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                messages.append(message).append(t?.stackTraceToString())
                if (message.contains("Failed to import backup")) failures.countDown()
            }
        }
        Timber.plant(tree)
        try {
            fixture.writeText("{\"url\":\"https://example.invalid/$marker\",")
            BackupImporter.importFromBackup(app, Uri.fromFile(fixture))
            BackupImporter.importFromBackup(app, Uri.fromFile(File(app.cacheDir, fixture.name + ".missing")))
            assertTrue("Both failed imports must be reported", failures.await(10, TimeUnit.SECONDS))
            assertFalse("Backup contents escaped", messages.contains(marker))
            assertFalse("Private file path escaped", messages.contains(fixture.name))
        } finally {
            Timber.uproot(tree)
            fixture.delete()
        }
    }
}
