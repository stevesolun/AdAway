package org.adaway.model.update;

import static android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE;
import static android.app.DownloadManager.COLUMN_ID;
import static android.app.DownloadManager.COLUMN_STATUS;
import static android.app.DownloadManager.EXTRA_DOWNLOAD_ID;
import static android.app.DownloadManager.STATUS_FAILED;
import static android.app.DownloadManager.STATUS_PAUSED;
import static android.app.DownloadManager.STATUS_PENDING;
import static android.app.DownloadManager.STATUS_RUNNING;
import static android.app.DownloadManager.STATUS_SUCCESSFUL;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Looper;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class ApkDownloadReceiverInstrumentedTest {
    private static final long DOWNLOAD_ID = 42L;
    private static final Uri APK = Uri.parse("content://downloads/my_downloads/42");

    @Test
    public void ignoresNullWrongActionMissingIdAndOtherDownloads() {
        Fixture fixture = new Fixture();
        fixture.receiver.onReceive(fixture.context, null);
        fixture.receiver.onReceive(fixture.context,
                new Intent("untrusted.action").putExtra(EXTRA_DOWNLOAD_ID, DOWNLOAD_ID));
        fixture.receiver.onReceive(fixture.context, new Intent(ACTION_DOWNLOAD_COMPLETE));
        fixture.receiver.onReceive(fixture.context,
                new Intent(ACTION_DOWNLOAD_COMPLETE).putExtra(EXTRA_DOWNLOAD_ID, 7L));
        fixture.receiver.work.awaitIdle();
        assertEquals(0, fixture.receiver.queryCount);
        fixture.assertNoInstallOrCleanup();
    }

    @Test
    public void earlyForgedHintsKeepReceiverUntilProviderReportsSuccess() {
        Fixture fixture = new Fixture();
        for (int status : new int[]{STATUS_PENDING, STATUS_RUNNING, STATUS_PAUSED, -1}) {
            fixture.receiver.status = status;
            fixture.broadcast();
            fixture.assertNoInstallOrCleanup();
        }
        fixture.receiver.status = STATUS_SUCCESSFUL;
        fixture.broadcast();
        fixture.broadcast();
        assertFalse(fixture.receiver.handleTerminalDownload(fixture.context));
        fixture.receiver.work.awaitIdle();
        assertEquals(5, fixture.receiver.queryCount);
        fixture.assertSingleInstall();
    }

    @Test
    public void immediateFallbackAndLaterBroadcastInstallOnlyOnce() {
        Fixture fixture = new Fixture();
        assertTrue(fixture.receiver.handleTerminalDownload(fixture.context));
        fixture.receiver.work.awaitIdle();
        fixture.broadcast();
        assertEquals(1, fixture.receiver.queryCount);
        fixture.assertSingleInstall();
    }

    @Test
    public void failedDownloadCleansUpWithoutReadingOrInstallingApk() {
        Fixture fixture = new Fixture();
        fixture.receiver.status = STATUS_FAILED;
        fixture.broadcast();
        fixture.broadcast();
        assertEquals(0, fixture.receiver.uriCount);
        assertEquals(0, fixture.receiver.verificationCount);
        assertEquals(0, fixture.receiver.installCount);
        fixture.assertSingleCleanup();
    }

    @Test
    public void missingMalformedAndMismatchedRowsDoNotConsumeReceiver() {
        for (String row : new String[]{"null", "empty", "missing-id", "missing-status", "other"}) {
            Fixture fixture = new Fixture();
            fixture.receiver.row = row;
            fixture.broadcast();
            fixture.assertNoInstallOrCleanup();
            fixture.receiver.row = "valid";
            fixture.broadcast();
            fixture.assertSingleInstall();
        }
    }

    @Test
    public void providerQueryFailureIsFailClosedAndCanRetry() {
        Fixture fixture = new Fixture();
        fixture.receiver.queryThrows = true;
        fixture.broadcast();
        fixture.assertNoInstallOrCleanup();
        fixture.receiver.queryThrows = false;
        fixture.broadcast();
        fixture.assertSingleInstall();
    }

    @Test
    public void successfulRowStillRequiresVerifiedApk() {
        Fixture fixture = new Fixture();
        fixture.receiver.verified = false;
        fixture.broadcast();
        assertEquals(1, fixture.receiver.verificationCount);
        assertEquals(0, fixture.receiver.installCount);
        fixture.assertSingleCleanup();
    }

    @Test
    public void missingApkCannotInstall() {
        Fixture fixture = new Fixture();
        fixture.receiver.apkUri = null;
        fixture.broadcast();
        assertEquals(0, fixture.receiver.verificationCount);
        assertEquals(0, fixture.receiver.installCount);
        fixture.assertSingleCleanup();
    }

    @Test
    public void providerUriFailureCannotInstallOrRepeatCleanup() {
        Fixture fixture = new Fixture();
        fixture.receiver.uriThrows = true;
        fixture.broadcast();
        fixture.broadcast();
        assertEquals(1, fixture.receiver.uriCount);
        assertEquals(0, fixture.receiver.installCount);
        fixture.assertSingleCleanup();
    }

    @Test
    public void cancelledReceiverIgnoresQueuedCompletionAndFallback() {
        Fixture fixture = new Fixture();
        fixture.receiver.cancel();
        fixture.broadcast();
        assertFalse(fixture.receiver.handleTerminalDownload(fixture.context));
        fixture.receiver.work.awaitIdle();
        assertEquals(0, fixture.receiver.queryCount);
        fixture.assertNoInstallOrCleanup();
    }

    @Test(timeout = 30_000)
    public void cancellationAndDuplicateCompletionCannotRacePastVerification() throws Exception {
        Fixture fixture = new Fixture();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.receiver.duringVerification = () -> {
            entered.countDown();
            try {
                assertTrue(release.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        };
        try {
            fixture.sendHint();
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            fixture.sendHint();
            assertFalse(fixture.receiver.handleTerminalDownload(fixture.context));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(fixture.receiver::cancel);
        } finally {
            release.countDown();
            fixture.receiver.work.awaitIdle();
        }
        assertEquals(1, fixture.receiver.queryCount);
        assertEquals(1, fixture.receiver.verificationCount);
        assertEquals(0, fixture.receiver.installCount);
        fixture.assertSingleCleanup();
    }

    private static final class Fixture {
        int cleanupCount;
        int terminalCount;
        final Context context = new ContextWrapper(null) {
            @Override
            public void unregisterReceiver(BroadcastReceiver receiver) {
                cleanupCount++;
            }
        };
        final RecordingReceiver receiver = new RecordingReceiver(() -> terminalCount++);

        void sendHint() {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    receiver.onReceive(context, new Intent(ACTION_DOWNLOAD_COMPLETE)
                            .putExtra(EXTRA_DOWNLOAD_ID, DOWNLOAD_ID)));
        }

        void broadcast() {
            sendHint();
            receiver.work.awaitIdle();
        }

        void assertNoInstallOrCleanup() {
            assertEquals(0, receiver.uriCount);
            assertEquals(0, receiver.verificationCount);
            assertEquals(0, receiver.installCount);
            assertEquals(0, cleanupCount);
            assertEquals(0, terminalCount);
        }

        void assertSingleInstall() {
            assertEquals(1, receiver.uriCount);
            assertEquals(1, receiver.verificationCount);
            assertEquals(1, receiver.installCount);
            assertTrue(receiver.handedOffOnMain);
            assertSingleCleanup();
        }

        void assertSingleCleanup() {
            assertEquals(1, cleanupCount);
            assertEquals(1, terminalCount);
        }
    }

    private static final class RecordingReceiver extends ApkDownloadReceiver {
        final ApkWorkProbe work = new ApkWorkProbe();
        boolean handedOffOnMain;
        int status = STATUS_SUCCESSFUL;
        String row = "valid";
        boolean queryThrows;
        boolean uriThrows;
        boolean verified = true;
        Runnable duringVerification = () -> {};
        Uri apkUri = APK;
        int queryCount;
        int uriCount;
        int verificationCount;
        int installCount;

        RecordingReceiver(Runnable onTerminal) {
            super(DOWNLOAD_ID, "expected-sha256", "expected-certificate", onTerminal);
        }

        @Override
        protected void executeAsync(Runnable task) {
            super.executeAsync(work.record(task));
        }

        @Override
        protected Cursor queryDownload(Context context) {
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            queryCount++;
            if (queryThrows) {
                throw new SecurityException("Provider unavailable");
            }
            switch (row) {
                case "null":
                    return null;
                case "empty":
                    return new MatrixCursor(new String[]{COLUMN_ID, COLUMN_STATUS});
                case "missing-id":
                    MatrixCursor noId = new MatrixCursor(new String[]{COLUMN_STATUS});
                    noId.addRow(new Object[]{status});
                    return noId;
                case "missing-status":
                    MatrixCursor noStatus = new MatrixCursor(new String[]{COLUMN_ID});
                    noStatus.addRow(new Object[]{DOWNLOAD_ID});
                    return noStatus;
                default:
                    MatrixCursor cursor = new MatrixCursor(new String[]{COLUMN_ID, COLUMN_STATUS});
                    cursor.addRow(new Object[]{row.equals("other") ? 7L : DOWNLOAD_ID, status});
                    return cursor;
            }
        }

        @Override
        protected Uri getDownloadedApkUri(Context context) {
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            uriCount++;
            if (uriThrows) {
                throw new SecurityException("APK unavailable");
            }
            return apkUri;
        }

        @Override
        protected boolean isVerifiedApk(Context context, Uri uri) {
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            assertEquals(APK, uri);
            verificationCount++;
            duringVerification.run();
            return verified;
        }

        @Override
        protected void installApk(Context context, Uri uri) {
            assertEquals(APK, uri);
            handedOffOnMain = Looper.myLooper() == Looper.getMainLooper();
            installCount++;
        }
    }
}
