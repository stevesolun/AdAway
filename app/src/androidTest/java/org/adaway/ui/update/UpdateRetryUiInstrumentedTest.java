package org.adaway.ui.update;

import static android.view.View.GONE;
import static android.view.View.INVISIBLE;
import static android.view.View.VISIBLE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.lifecycle.ViewModelProvider;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.button.MaterialButton;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.model.update.Manifest;
import org.adaway.model.update.UpdateModel;
import org.adaway.model.update.UpdateModel.InstallState;
import org.adaway.testing.InstrumentedTestState;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Isolated UI/model-state wiring; never opens settings, an installer, or a network request. */
@RunWith(AndroidJUnit4.class)
public class UpdateRetryUiInstrumentedTest {
    private AdAwayApplication application;
    private UpdateModel previousModel;
    private RetryUpdateModel model;
    private Field modelField;

    @Before
    public void setUp() throws Exception {
        application = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(application, "set up update retry UI");
        modelField = AdAwayApplication.class.getDeclaredField("updateModel");
        modelField.setAccessible(true);
        previousModel = application.getUpdateModel();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                model = new RetryUpdateModel(application));
        modelField.set(application, model);
    }

    @After
    public void tearDown() throws Exception {
        if (modelField != null && previousModel != null) {
            modelField.set(application, previousModel);
        }
        InstrumentedTestState.resetForPassiveRootUi(application, "tear down update retry UI");
    }

    @Test
    public void failedCheckExplainsRetryInHebrew() {
        Configuration config = new Configuration(application.getResources().getConfiguration());
        config.setLocale(Locale.forLanguageTag("he-IL"));
        Context hebrew = application.createConfigurationContext(config);
        InstallDownloadStatus failed = new InstallDownloadStatus(InstallState.CHECK_FAILED);
        assertTrue(failed.canRetry());
        assertTrue(failed.format(hebrew).codePoints().anyMatch(c ->
                Character.UnicodeScript.of(c) == Character.UnicodeScript.HEBREW));
        assertTrue(hebrew.getString(failed.actionLabel()).codePoints().anyMatch(c ->
                Character.UnicodeScript.of(c) == Character.UnicodeScript.HEBREW));
        InstallDownloadStatus missing = new InstallDownloadStatus(InstallState.STABLE_FEED_UNAVAILABLE);
        assertTrue(missing.canRetry());
        assertEquals(R.string.update_check_again_button, missing.actionLabel());
        assertNotEquals(failed.format(hebrew), missing.format(hebrew));
        assertTrue(missing.format(hebrew).codePoints().anyMatch(c ->
                Character.UnicodeScript.of(c) == Character.UnicodeScript.HEBREW));
    }

    @Test
    public void missingStableFeedResetsHiddenProgressAndRetriesAfterRotation() throws Exception {
        try (ActivityScenario<UpdateActivity> scenario = ActivityScenario.launch(UpdateActivity.class)) {
            publishState(InstallState.DOWNLOADING);
            scenario.onActivity(activity -> {
                UpdateViewModel viewModel = new ViewModelProvider(activity).get(UpdateViewModel.class);
                viewModel.getDownloadProgress().setValue(new PendingDownloadStatus(3L, 4L));
                ProgressBar bar = activity.findViewById(R.id.downloadProgressBar);
                assertEquals(75, bar.getProgress());
            });
            publishState(InstallState.CHECKING);
            publishState(InstallState.STABLE_FEED_UNAVAILABLE);
            scenario.onActivity(this::assertStableUnavailable);
            scenario.recreate();
            scenario.onActivity(activity -> {
                assertStableUnavailable(activity);
                assertTrue(activity.findViewById(R.id.update_button).performClick());
            });
            assertTrue(model.refreshed.await(5, TimeUnit.SECONDS));
            assertEquals(1, model.refreshPreparations);
            assertEquals(0, model.downloadAttempts.get());
        }
    }

    private void assertStableUnavailable(UpdateActivity activity) {
        assertState(activity, InstallState.STABLE_FEED_UNAVAILABLE, VISIBLE, GONE);
        ProgressBar bar = activity.findViewById(R.id.downloadProgressBar);
        assertFalse(bar.isIndeterminate());
        assertEquals(0, bar.getProgress());
        TextView button = activity.findViewById(R.id.update_button);
        assertEquals(activity.getString(R.string.update_check_again_button), button.getText().toString());
    }

    @Test
    public void allRejectionAndUnconfirmedInstallerStatesKeepRetryVisible() throws Exception {
        try (ActivityScenario<UpdateActivity> scenario = ActivityScenario.launch(UpdateActivity.class)) {
            for (InstallState state : new InstallState[]{InstallState.DOWNLOAD_FAILED,
                    InstallState.VERIFICATION_FAILED, InstallState.PERMISSION_REQUIRED,
                    InstallState.PERMISSION_DENIED, InstallState.INSTALL_FAILED, InstallState.INSTALLER_OPENED}) {
                publishState(state);
                scenario.onActivity(activity -> assertState(activity, state, VISIBLE, GONE));
            }
        }
    }

    @Test
    public void pendingSettingsActionChecksAgainWithoutStartingAnotherTransfer() throws Exception {
        Manifest offer = model.signedOffer();
        try (ActivityScenario<UpdateActivity> scenario = ActivityScenario.launch(UpdateActivity.class)) {
            scenario.onActivity(activity -> model.publish(offer));
            publishState(InstallState.PERMISSION_REQUIRED);
            scenario.onActivity(activity -> {
                assertEquals(offer, model.getManifest().getValue());
                TextView action = activity.findViewById(R.id.update_button);
                assertEquals(activity.getString(R.string.update_check_again_button), action.getText().toString());
                assertTrue(action.performClick());
            });
            assertTrue(model.refreshed.await(5, TimeUnit.SECONDS));
            assertEquals(1, model.refreshPreparations);
            assertEquals(0, model.downloadAttempts.get());
            assertEquals(0, model.resumeAttempts);
        }
    }

    @Test
    public void verificationAndCheckingDoNotOfferConcurrentRetry() throws Exception {
        try (ActivityScenario<UpdateActivity> scenario = ActivityScenario.launch(UpdateActivity.class)) {
            for (InstallState state : new InstallState[]{InstallState.DOWNLOADING,
                    InstallState.VERIFYING, InstallState.CHECKING}) {
                publishState(state);
                scenario.onActivity(activity -> {
                    assertState(activity, state, INVISIBLE, VISIBLE);
                    assertTrue(((ProgressBar) activity.findViewById(R.id.downloadProgressBar))
                            .isIndeterminate());
                });
            }
        }
    }

    @Test
    public void expiredAuthorizationOffersRefetchWithoutCachedInstallOrDownload() throws Exception {
        try (ActivityScenario<UpdateActivity> scenario = ActivityScenario.launch(UpdateActivity.class)) {
            publishState(InstallState.METADATA_EXPIRED);
            scenario.onActivity(activity -> {
                assertState(activity, InstallState.METADATA_EXPIRED, VISIBLE, GONE);
                MaterialButton button = activity.findViewById(R.id.update_button);
                assertEquals(activity.getString(R.string.update_check_again_button),
                        button.getText().toString());
                button.performClick();
            });
            assertTrue(model.refreshed.await(5, TimeUnit.SECONDS));
            assertEquals(1, model.refreshPreparations);
            assertEquals(0, model.downloadAttempts.get());
        }
    }

    @Test
    public void retrySurvivesRecreationAndResumeWithoutAutomaticInstallerLaunch() throws Exception {
        Manifest offer = model.signedOffer();
        CountDownLatch failed = new CountDownLatch(1);
        try (ActivityScenario<UpdateActivity> scenario = ActivityScenario.launch(UpdateActivity.class)) {
            scenario.onActivity(activity -> model.publish(offer));
            publishState(InstallState.INSTALLER_OPENED);
            scenario.recreate();
            scenario.onActivity(activity ->
                    assertState(activity, InstallState.INSTALLER_OPENED, VISIBLE, GONE));
            assertEquals(0, model.downloadAttempts.get());
            assertEquals(0, model.resumeAttempts);
            scenario.onActivity(activity -> {
                model.getInstallState().observe(activity, state -> {
                    if (state == InstallState.DOWNLOAD_FAILED) failed.countDown();
                });
                TextView retry = activity.findViewById(R.id.update_button);
                assertEquals(activity.getString(R.string.update_retry_button), retry.getText().toString());
                assertTrue(retry.performClick());
            });
            assertTrue(failed.await(5, TimeUnit.SECONDS));
            assertEquals(1, model.downloadAttempts.get());
            assertEquals(0, model.refreshPreparations);
            scenario.onActivity(activity -> assertState(activity, InstallState.DOWNLOAD_FAILED, VISIBLE, GONE));
        }
    }

    @Test
    public void queuedByteProgressCannotOverwriteVerificationFailure() throws Exception {
        try (ActivityScenario<UpdateActivity> scenario = ActivityScenario.launch(UpdateActivity.class)) {
            publishState(InstallState.VERIFICATION_FAILED);
            scenario.onActivity(this::postOldProgress);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity ->
                    assertState(activity, InstallState.VERIFICATION_FAILED, VISIBLE, GONE));
        }
    }

    @Test
    public void oldProgressCannotReplaceAnotherTransfersDownloadingState() throws Exception {
        try (ActivityScenario<UpdateActivity> scenario = ActivityScenario.launch(UpdateActivity.class)) {
            publishState(InstallState.DOWNLOADING);
            Field active = UpdateModel.class.getDeclaredField("activeDownloadId");
            active.setAccessible(true);
            active.setLong(model, 43L);
            scenario.onActivity(this::postOldProgress);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity ->
                    assertState(activity, InstallState.DOWNLOADING, INVISIBLE, VISIBLE));
        }
    }

    private void postOldProgress(UpdateActivity activity) {
        UpdateViewModel viewModel = new ViewModelProvider(activity).get(UpdateViewModel.class);
        try {
            Field tracked = UpdateViewModel.class.getDeclaredField("trackedDownload");
            tracked.setAccessible(true);
            ((AtomicLong) tracked.get(viewModel)).set(42L);
            Method post = UpdateViewModel.class.getDeclaredMethod(
                    "postProgress", long.class, DownloadStatus.class);
            post.setAccessible(true);
            post.invoke(viewModel, 42L, new PendingDownloadStatus(1L, 2L));
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private void publishState(InstallState state) throws Exception {
        Method setter = UpdateModel.class.getDeclaredMethod("setInstallState", InstallState.class);
        setter.setAccessible(true);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                setter.invoke(model, state);
            } catch (ReflectiveOperationException exception) {
                throw new AssertionError(exception);
            }
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private void assertState(UpdateActivity activity, InstallState state, int button, int progress) {
        assertEquals(button, activity.findViewById(R.id.update_button).getVisibility());
        assertEquals(progress, activity.findViewById(R.id.downloadProgressBar).getVisibility());
        assertEquals(new InstallDownloadStatus(state).format(activity),
                ((TextView) activity.findViewById(R.id.progressTextView)).getText().toString());
    }
}
