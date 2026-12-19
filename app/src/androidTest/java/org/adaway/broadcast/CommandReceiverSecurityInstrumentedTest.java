package org.adaway.broadcast;

import static android.content.pm.PackageManager.PERMISSION_DENIED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ResolveInfo;
import android.os.ParcelFileDescriptor;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.adaway.AdAwayApplication;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.adblocking.AdBlockModel;
import org.adaway.model.error.HostErrorException;
import org.adaway.util.AppExecutors;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class CommandReceiverSecurityInstrumentedTest {
    private static final String SEND_COMMAND_PERMISSION = "org.adaway.permission.SEND_COMMAND";

    @Test
    public void installedCommandReceiverIsExportedAndSignaturePermissionProtected()
            throws PackageManager.NameNotFoundException {
        Context context = ApplicationProvider.getApplicationContext();
        PackageManager packageManager = context.getPackageManager();

        ActivityInfo receiver = packageManager.getReceiverInfo(
                new ComponentName(context, CommandReceiver.class),
                0
        );
        PermissionInfo permission = packageManager.getPermissionInfo(SEND_COMMAND_PERMISSION, 0);

        assertTrue("CommandReceiver is the intentional external command API.",
                receiver.exported);
        assertEquals("Exported command receiver must require the custom permission.",
                SEND_COMMAND_PERMISSION, receiver.permission);
        assertEquals("Command permission must be owned by the app package.",
                context.getPackageName(), permission.packageName);
        assertEquals("Command permission must only grant to same-signature callers.",
                PermissionInfo.PROTECTION_SIGNATURE,
                permission.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE);
    }

    @Test
    public void sendCommandActionResolvesOnlyToProtectedCommandReceiver() {
        Context context = ApplicationProvider.getApplicationContext();
        Intent intent = new Intent(CommandReceiver.SEND_COMMAND_ACTION)
                .setPackage(context.getPackageName());

        List<ResolveInfo> receivers = context.getPackageManager()
                .queryBroadcastReceivers(intent, 0);

        assertEquals("Exactly one installed receiver should handle the command action.",
                1, receivers.size());
        ActivityInfo receiver = receivers.get(0).activityInfo;
        assertEquals(context.getPackageName(), receiver.packageName);
        assertEquals(CommandReceiver.class.getName(), receiver.name);
        assertTrue("Resolved command receiver must be exported for the public API.",
                receiver.exported);
        assertEquals("Resolved command receiver must require the signature permission.",
                SEND_COMMAND_PERMISSION, receiver.permission);
    }

    @Test
    public void instrumentationPackageDoesNotHoldCommandPermissionByDefault() {
        Context context = ApplicationProvider.getApplicationContext();

        assertEquals("The instrumentation package should not hold the app command permission.",
                PERMISSION_DENIED,
                context.getPackageManager().checkPermission(
                        SEND_COMMAND_PERMISSION,
                        InstrumentationRegistry.getInstrumentation().getContext().getPackageName()
                ));
    }

    @Test(timeout = 30_000)
    public void packageWithoutCommandPermissionCannotDeliverCommandBroadcast()
            throws Exception {
        Context targetContext = ApplicationProvider.getApplicationContext();
        AdAwayApplication application =
                (AdAwayApplication) targetContext.getApplicationContext();
        AdBlockModel originalAdBlockModel = application.getAdBlockModel();
        RecordingAdBlockModel recordingAdBlockModel =
                new RecordingAdBlockModel(targetContext, originalAdBlockModel.getMethod());
        injectAdBlockModel(application, recordingAdBlockModel);
        try {
            assertSame(recordingAdBlockModel, application.getAdBlockModel());
            // Give both controls foreground delivery priority while boot broadcasts are queued.
            Intent intent = new Intent(CommandReceiver.SEND_COMMAND_ACTION)
                    .setComponent(new ComponentName(targetContext, CommandReceiver.class))
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            Command.START.appendToIntent(intent);

            // Instrumentation runs as the target UID, even when using the test package context.
            int senderUid = Integer.parseInt(shell("id -u").trim());
            assertTrue(senderUid != targetContext.getApplicationInfo().uid);
            assertEquals(PERMISSION_DENIED,
                    targetContext.checkPermission(SEND_COMMAND_PERMISSION, -1, senderUid));
            String output = shell("am broadcast --user current --receiver-foreground -a " + intent.getAction()
                    + " -n " + intent.getComponent().flattenToShortString()
                    + " --es COMMAND START");
            assertTrue("Ordered external broadcast did not finish: " + output,
                    output.contains("Broadcast completed:"));
            drainCommandExecutor();
            assertEquals("An unpermitted sender must not apply ad blocking.",
                    0, recordingAdBlockModel.applies);
            assertEquals("An unpermitted sender must not revert ad blocking.",
                    0, recordingAdBlockModel.reverts);

            // Let the test timeout bound Android delivery, not the executor drain timeout.
            CountDownLatch broadcastFinished = new CountDownLatch(1);
            targetContext.sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    broadcastFinished.countDown();
                }
            }, null, 0, null, null);
            broadcastFinished.await();
            drainCommandExecutor();
            assertEquals("Target UID must reach the same receiver and recording model.",
                    1, recordingAdBlockModel.applies);
            assertEquals("START must not revert ad blocking.", 0, recordingAdBlockModel.reverts);
        } finally {
            injectAdBlockModel(application, originalAdBlockModel);
        }
    }

    private static void drainCommandExecutor() throws InterruptedException {
        // CommandReceiver queues work on the serial disk executor before onReceive returns.
        CountDownLatch drained = new CountDownLatch(1);
        AppExecutors.getInstance().diskIO().execute(drained::countDown);
        assertTrue("Command executor did not drain.", drained.await(5, TimeUnit.SECONDS));
    }

    private static String shell(String command) throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry
                        .getInstrumentation().getUiAutomation().executeShellCommand(command)),
                StandardCharsets.UTF_8))) {
            return reader.lines().collect(java.util.stream.Collectors.joining("\n"));
        }
    }

    private static void injectAdBlockModel(
            AdAwayApplication application,
            AdBlockModel adBlockModel) throws Exception {
        Field field = AdAwayApplication.class.getDeclaredField("adBlockModel");
        field.setAccessible(true);
        field.set(application, adBlockModel);
    }

    private static final class RecordingAdBlockModel extends AdBlockModel {
        private final AdBlockMethod method;
        private int applies;
        private int reverts;

        private RecordingAdBlockModel(Context context, AdBlockMethod method) {
            super(context);
            this.method = method;
        }

        @Override
        public AdBlockMethod getMethod() {
            return this.method;
        }

        @Override
        public void apply() throws HostErrorException {
            this.applies++;
        }

        @Override
        public void revert() throws HostErrorException {
            this.reverts++;
        }

        @Override
        public boolean isRecordingLogs() {
            return false;
        }

        @Override
        public void setRecordingLogs(boolean recording) {
            // No-op for the test model.
        }

        @Override
        public List<String> getLogs() {
            return Collections.emptyList();
        }

        @Override
        public void clearLogs() {
            // No-op for the test model.
        }
    }
}
