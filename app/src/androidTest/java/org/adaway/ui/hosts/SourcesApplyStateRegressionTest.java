package org.adaway.ui.hosts;

import static org.adaway.db.entity.ListType.BLOCKED;
import static org.adaway.model.adblocking.AdBlockMethod.ROOT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.SavedStateViewModelFactory;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.ViewModelStore;
import androidx.lifecycle.ViewModelStoreOwner;
import androidx.recyclerview.widget.RecyclerView;
import androidx.savedstate.SavedStateRegistry;
import androidx.savedstate.SavedStateRegistryController;
import androidx.savedstate.SavedStateRegistryOwner;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ListenableWorker;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.testing.TestListenableWorkerBuilder;

import com.google.android.material.appbar.MaterialToolbar;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.db.entity.HostListItem;
import org.adaway.db.entity.HostsSource;
import org.adaway.db.entity.RuleKind;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.adblocking.AdBlockModel;
import org.adaway.model.error.HostError;
import org.adaway.model.error.HostErrorException;
import org.adaway.model.source.FileSourceImportWorker;
import org.adaway.model.source.SourceApplyState;
import org.adaway.model.source.SourceModel;
import org.adaway.model.source.SourceOperationCoordinator;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.testing.UiEvidence;
import org.adaway.ui.home.HomeActivity;
import org.adaway.ui.home.VpnLeakStatusObserver;
import org.adaway.ui.source.SourceEditViewModel;
import org.adaway.util.AppExecutors;
import org.adaway.util.Constants;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

@RunWith(AndroidJUnit4.class)
public class SourcesApplyStateRegressionTest {
    private static final long TIMEOUT_MS = 15_000;
    private static final int SOURCE_A = 1911;
    private static final int SOURCE_B = 1912;
    private static final int NEW_SOURCE = 1913;

    private Context context;
    private AdAwayApplication application;
    private AppDatabase database;
    private SourceModel originalSourceModel;
    private boolean replacedSourceModel;
    private boolean replacedAdBlockModel;
    private ControlledSourceModel sourceModel;
    private ControlledAdBlockModel adBlockModel;
    private ActivityScenario<HomeActivity> scenario;
    private LiveData<List<HostsSource>> sourceRows;
    private Observer<List<HostsSource>> sourceObserver;
    private final AtomicReference<List<HostsSource>> observedSources = new AtomicReference<>();
    private final AtomicInteger sourceEmissions = new AtomicInteger();

    @Before
    public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        application = (AdAwayApplication) context.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(context, "set up Sources apply regressions");
        database = AppDatabase.getInstance(context);
        database.getOpenHelper().getWritableDatabase();
        CountDownLatch diskIdle = new CountDownLatch(1);
        AppExecutors.getInstance().diskIO().execute(diskIdle::countDown);
        assertTrue(diskIdle.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        resetFixture();
        seedSource(SOURCE_A);
        seedSource(SOURCE_B);
        database.hostEntryDao().sync();
        originalSourceModel = application.getSourceModel();
        sourceModel = new ControlledSourceModel(context);
        adBlockModel = new ControlledAdBlockModel(context);
        inject("sourceModel", sourceModel);
        replacedSourceModel = true;
        inject("adBlockModel", adBlockModel);
        replacedAdBlockModel = true;
        sourceRows = database.hostsSourceDao().loadAll();
        sourceObserver = sources -> {
            observedSources.set(sources);
            sourceEmissions.incrementAndGet();
        };
        onMain(() -> sourceRows.observeForever(sourceObserver));
        await("Initial source rows", () -> observedSources.get() != null
                && observedSources.get().size() == 2);
    }

    @After
    public void tearDown() throws Exception {
        if (adBlockModel != null) {
            adBlockModel.releaseApply();
            if (adBlockModel.entered.getCount() == 0) {
                assertTrue(adBlockModel.completed.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            }
        }
        onMain(() -> {
            if (sourceRows != null && sourceObserver != null) {
                sourceRows.removeObserver(sourceObserver);
            }
            for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)) {
                activity.finish();
            }
        });
        if (scenario != null) scenario.close();
        if (replacedAdBlockModel) inject("adBlockModel", null);
        if (replacedSourceModel) inject("sourceModel", originalSourceModel);
        if (database != null) resetFixture();
        if (context != null) {
            InstrumentedTestState.resetForPassiveRootUi(context,
                    "tear down Sources apply regressions");
        }
    }

    @Test(timeout = 90_000)
    public void pendingApplyLeavesLastDownloadButtonTouchable() throws Exception {
        int last = SOURCE_B + 10;
        for (int id = SOURCE_B + 1; id <= last; id++) seedSource(id);
        database.hostsSourceDao().updateModificationDates(last, null, null);
        HomeActivity activity = launchSources();
        clickSourceSwitch(activity, SOURCE_A, true);
        waitForText(activity, R.string.notification_configuration_changed);
        Rect target = new Rect();
        await("Last download button above Apply bar", () -> onMainBoolean(() -> {
            RecyclerView list = activity.findViewById(R.id.hosts_sources_list);
            if (list.isComputingLayout() || list.isAnimating()) return false;
            list.scrollBy(0, 10000);
            View bar = activity.findViewById(com.google.android.material.R.id.snackbar_text);
            Rect message = new Rect();
            if (bar == null || !bar.getGlobalVisibleRect(message)) return false;
            RecyclerView.ViewHolder row = list.findViewHolderForAdapterPosition(
                    list.getAdapter().getItemCount() - 1);
            if (row == null || !hasText(row.itemView, "Apply regression source " + last)) return false;
            View button = row.itemView.findViewById(R.id.updateIndicator);
            if (!button.getGlobalVisibleRect(target) || target.height() != button.getHeight()
                    || target.bottom > message.top) return false;
            int[] origin = new int[2];
            button.getLocationOnScreen(origin);
            target.offsetTo(origin[0], origin[1]);
            return true;
        }));
        InstrumentationRegistry.getInstrumentation().getUiAutomation().waitForIdle(250, TIMEOUT_MS);
        long time = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent tap = MotionEvent.obtain(time, SystemClock.uptimeMillis(),
                    action, target.centerX(), target.centerY(), 0);
            tap.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try {
                InstrumentationRegistry.getInstrumentation().sendPointerSync(tap);
            } finally {
                tap.recycle();
            }
        }
        await("Targeted download after real tap", () -> sourceModel.targetedUpdates.get() == 1);
        assertEquals(0, sourceModel.fullUpdates.get());
    }

    @Test(timeout = 90_000)
    public void pendingApplySurvivesMoreThenSourcesOnSameActivity() throws Exception {
        HomeActivity activity = launchSources();
        AtomicReference<HostsSourcesFragment> first = new AtomicReference<>();
        onMain(() -> {
            first.set(sourcesFragment(activity));
            RecyclerView list = activity.findViewById(R.id.hosts_sources_list);
            for (int i = 0; i < list.getChildCount(); i++) {
                View row = list.getChildAt(i);
                if (hasText(row, "Apply regression source " + SOURCE_A)) {
                    row.findViewById(R.id.sourceSwitch).performClick();
                    return;
                }
            }
            throw new AssertionError("Missing source switch");
        });
        waitForText(activity, R.string.notification_configuration_changed);
        onMain(() -> assertTrue(activity.findViewById(R.id.nav_more).performClick()));
        await("More replaced Sources", () -> onMainBoolean(() -> {
            Fragment tab = activity.getSupportFragmentManager()
                    .findFragmentById(R.id.nav_fragment_container);
            return tab != null && "more".equals(tab.getTag()) && !first.get().isAdded();
        }));
        onMain(() -> assertTrue(activity.findViewById(R.id.nav_sources).performClick()));
        assertSame(activity, waitForActivity(null));
        onMain(() -> assertNotSame(first.get(), sourcesFragment(activity)));
        waitForText(activity, R.string.notification_configuration_changed);
        assertFalse(database.hostsSourceDao().getById(SOURCE_A).orElseThrow().isEnabled());
        assertEquals(0, adBlockModel.applyCount.get());
        Handler mainHandler = new Handler(Looper.getMainLooper());
        CountDownLatch collected = new CountDownLatch(1);
        AtomicBoolean collectionScheduled = new AtomicBoolean();
        Runnable collectQueuedFeedback = () -> {
            System.gc();
            System.runFinalization();
            System.gc();
            collected.countDown();
        };
        Observer<HostsSourcesViewModel.ApplyStatus> collectOnCompletion = status -> {
            if (status == HostsSourcesViewModel.ApplyStatus.SUCCEEDED
                    && collectionScheduled.compareAndSet(false, true)) {
                // Let construction unwind, then collect during the outgoing banner's animation.
                mainHandler.postDelayed(collectQueuedFeedback, 100);
            }
        };
        onMain(() -> viewModelOnMain(activity).getApplyStatus().observeForever(collectOnCompletion));
        try {
            adBlockModel.blockApply();
            clickApplyAction(activity);
            waitForText(activity, R.string.sources_apply_installing);
            adBlockModel.releaseApply();
            assertTrue("Queued feedback collection",
                    collected.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            waitForText(activity, R.string.notification_configuration_applied);
        } finally {
            onMain(() -> {
                viewModelOnMain(activity).getApplyStatus().removeObserver(collectOnCompletion);
                mainHandler.removeCallbacks(collectQueuedFeedback);
            });
        }
        waitForTextAbsent(activity, R.string.notification_configuration_changed);
        assertEquals(1, adBlockModel.applyCount.get());
    }

    @Test
    public void savedTaskRestoresDirtyBaselineIntoFreshStoreWithoutSourceUrls() {
        onMain(() -> {
            SavedTask first = new SavedTask(null);
            HostsSourcesViewModel original = first.model(application);
            HostsSource source = new HostsSource();
            source.setId(SOURCE_A);
            source.setUrl("https://fixture.example/"
                    + String.join("", Collections.nCopies(1024, "0123456789abcdef")));
            source.setEnabled(true);
            List<HostsSource> rows = Collections.singletonList(source);
            original.onSourcesChanged(rows);
            source.setEnabled(false);
            original.onSourcesChanged(rows);
            assertTrue(original.getApplyState().isPending());

            SavedTask second = new SavedTask(first.saveAndDiscard());
            HostsSourcesViewModel restored = second.model(application);
            assertNotSame(original, restored);
            restored.observeAutomaticWork("historical", true, SourceApplyState.fingerprint(rows));
            restored.onSourcesChanged(rows);
            assertTrue(restored.getApplyState().isPending());
            source.setEnabled(true);
            restored.onSourcesChanged(rows);
            assertFalse(restored.getApplyState().isPending());
            restored.observeAutomaticWork("new", true, null);

            SavedTask third = new SavedTask(second.saveAndDiscard());
            HostsSourcesViewModel uncertain = third.model(application);
            uncertain.onSourcesChanged(rows);
            assertTrue(uncertain.getApplyState().isPending());
            third.discard();
        });
    }

    @Test(timeout = 60_000)
    public void freshTaskRetainsUnappliedSwitchUntilMatchingFullApply() throws Exception {
        sourceModel.realUpdates = true;
        selectSource(SOURCE_B, false);
        SharedPreferences checkpoint = context.getSharedPreferences(
                Constants.PREFS_PENDING_SOURCE_APPLY, Context.MODE_PRIVATE);
        String disabled = SourceApplyState.fingerprint(observedSources.get());
        AtomicReference<HostsSourcesViewModel> model = new AtomicReference<>();
        SavedTask[] tasks = new SavedTask[3];
        onMain(() -> {
            tasks[0] = new SavedTask(null);
            model.set(tasks[0].model(application));
            model.get().onSourcesChanged(observedSources.get());
            assertFalse(model.get().getApplyState().isPending());
            model.get().updateSources(null);
        });
        await("Disabled selection applied", () -> onMainBoolean(() ->
                model.get().getApplyStatus().getValue() == HostsSourcesViewModel.ApplyStatus.SUCCEEDED));
        assertEquals(0, sourceRuleCount(SOURCE_B));
        CountDownLatch diskBlocked = new CountDownLatch(1);
        CountDownLatch releaseSelection = new CountDownLatch(1);
        AppExecutors.getInstance().diskIO().execute(() -> {
            diskBlocked.countDown();
            try {
                assertTrue(releaseSelection.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError(exception);
            }
        });
        try {
            assertTrue(diskBlocked.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
            onMain(() -> {
                model.get().setSourceEnabled(observedSource(SOURCE_B), true);
                tasks[0].discard();
                SavedTask intermediate = new SavedTask(null);
                try {
                    HostsSourcesViewModel replacement = intermediate.model(application);
                    assertFalse(observedSource(SOURCE_B).isEnabled());
                    replacement.onSourcesChanged(observedSources.get());
                    assertEquals(disabled, checkpoint.getString("fingerprint", null));
                } finally {
                    intermediate.discard();
                }
            });
        } finally {
            releaseSelection.countDown();
        }
        await("Switch committed", () -> observedSource(SOURCE_B).isEnabled());
        assertEquals(disabled, checkpoint.getString("fingerprint", null));
        onMain(() -> {
            tasks[1] = new SavedTask(null);
            HostsSourcesViewModel fresh = tasks[1].model(application);
            assertNotSame(model.get(), fresh);
            model.set(fresh);
            fresh.observeAutomaticWork("historical", true,
                    SourceApplyState.fingerprint(observedSources.get()));
            fresh.onSourcesChanged(observedSources.get());
            assertTrue("Checking a source did not import it", fresh.getApplyState().isPending());
            fresh.updateSources(SOURCE_A);
        });
        await("Other row updated", () -> onMainBoolean(() ->
                model.get().getApplyStatus().getValue() == HostsSourcesViewModel.ApplyStatus.SUCCEEDED));
        assertEquals(0, sourceRuleCount(SOURCE_B));
        onMain(() -> {
            assertTrue("A row refresh is not Update all", model.get().getApplyState().isPending());
            model.get().updateSources(null);
        });
        await("Full apply confirmed", () -> onMainBoolean(() ->
                model.get().getApplyStatus().getValue() == HostsSourcesViewModel.ApplyStatus.SUCCEEDED));
        assertTrue(sourceRuleCount(SOURCE_B) > 0);
        assertTrue(checkpoint.getAll().isEmpty());
        onMain(() -> {
            assertFalse(model.get().getApplyState().isPending());
            tasks[1].discard();
            tasks[2] = new SavedTask(null);
            HostsSourcesViewModel clean = tasks[2].model(application);
            assertNotSame(model.get(), clean);
            clean.onSourcesChanged(observedSources.get());
            assertFalse("Confirmed selection should reopen quietly", clean.getApplyState().isPending());
            tasks[2].discard();
        });
    }

    @Test(timeout = 90_000)
    public void removedTaskShowsPendingSelectionUntilApplyThenReopensQuietly() {
        // Exercise real task removal and rendering, with local source data and a controlled
        // apply model. This checks the Sources journey, not a live VPN or signed APK.
        sourceModel.realUpdates = true;
        HomeActivity original = launchSources();
        clickSourceSwitch(original, SOURCE_B, true);
        waitForText(original, R.string.notification_configuration_changed);
        clickApplyAction(original);
        waitForText(original, R.string.notification_configuration_applied);
        assertEquals(0, sourceRuleCount(SOURCE_B));

        clickSourceSwitch(original, SOURCE_B, false);
        await("Checked source committed", () -> observedSource(SOURCE_B).isEnabled());
        waitForText(original, R.string.notification_configuration_changed);
        assertEquals(0, sourceRuleCount(SOURCE_B));
        HostsSourcesViewModel oldModel = viewModel(original);
        int oldTaskId = original.getTaskId();
        removeSourcesTask(original);

        HomeActivity pending = launchSources();
        assertTrue("Task removal must create a new task", oldTaskId != pending.getTaskId());
        assertNotSame(oldModel, viewModel(pending));
        waitForText(pending, R.string.notification_configuration_changed);
        assertSourceSwitch(pending, SOURCE_B, true);
        assertEquals("Checking and reopening must not import", 0, sourceRuleCount(SOURCE_B));
        assertEquals("Reopening must not apply automatically", 1, adBlockModel.applyCount.get());
        UiEvidence.capture(context, "removed-task-checked-source-still-needs-apply");

        clickApplyAction(pending);
        waitForText(pending, R.string.notification_configuration_applied);
        waitForTextAbsent(pending, R.string.notification_configuration_changed);
        assertTrue("Apply imports the checked source", sourceRuleCount(SOURCE_B) > 0);
        assertTrue(context.getSharedPreferences(Constants.PREFS_PENDING_SOURCE_APPLY,
                Context.MODE_PRIVATE).getAll().isEmpty());
        UiEvidence.capture(context, "removed-task-matching-source-applied");
        HostsSourcesViewModel appliedModel = viewModel(pending);
        int pendingTaskId = pending.getTaskId();
        removeSourcesTask(pending);

        HomeActivity settled = launchSources();
        assertTrue("Settled reopen must also use a new task",
                pendingTaskId != settled.getTaskId());
        assertNotSame(appliedModel, viewModel(settled));
        assertSourceSwitch(settled, SOURCE_B, true);
        waitForTextAbsent(settled, R.string.notification_configuration_changed);
        assertFalse(onMainBoolean(() -> viewModelOnMain(settled).getApplyState().isPending()));
        assertTrue(sourceRuleCount(SOURCE_B) > 0);
        assertEquals(2, adBlockModel.applyCount.get());
        UiEvidence.capture(context, "removed-task-settled-selection-reopens-quietly");
    }

    @Test(timeout = 60_000)
    public void manualVpnApplyWaitsForTunnelAfterSuccessfulLocalImport() {
        assertManualVpnAcknowledgement(null);
    }

    @Test(timeout = 60_000)
    public void targetedManualVpnApplyRetainsUnrelatedPendingSelection() {
        assertManualVpnAcknowledgement(SOURCE_A);
    }

    @Test(timeout = 60_000)
    public void approvalAfterDownloadSurvivesRotationAndRoutesHomeWithoutDownloadingAgain() {
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
        adBlockModel.method = AdBlockMethod.VPN;
        adBlockModel.approvalRequired = true;
        HomeActivity original = launchSources();
        onMain(() -> viewModelOnMain(original).updateSources(null));
        waitForStatus(original, HostsSourcesViewModel.ApplyStatus.APPROVAL_REQUIRED);
        waitForText(original, R.string.notification_configuration_vpn_permission);
        scenario.recreate();
        HomeActivity restored = waitForActivity(original);
        waitForText(restored, R.string.notification_configuration_vpn_permission);
        onMain(() -> {
            HostsSourcesViewModel model = viewModelOnMain(restored);
            assertTrue(model.getApplyState().isPending());
            assertTrue(model.getApplyState().hasMatchingDownload());
            TextView action = restored.findViewById(com.google.android.material.R.id.snackbar_action);
            assertTrue(action.isShown());
            assertEquals(context.getString(R.string.nav_home), action.getText().toString());
            assertTrue(action.performClick());
        });
        await("Recovery returned to Home", () -> onMainBoolean(() ->
                restored.getSupportFragmentManager().findFragmentById(R.id.nav_fragment_container)
                        instanceof org.adaway.ui.home.HomeFragment));
        assertEquals(1, sourceModel.fullUpdates.get());
        assertEquals(1, adBlockModel.applyCount.get());
    }

    private void assertManualVpnAcknowledgement(Integer sourceId) {
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
        adBlockModel.method = AdBlockMethod.VPN;
        sourceModel.realUpdates = true;
        AtomicBoolean established = new AtomicBoolean();
        AtomicReference<HostsSourcesViewModel> model = new AtomicReference<>();
        onMain(() -> {
            model.set(new HostsSourcesViewModel(application) {
                @Override protected boolean isVpnTunnelEstablished() { return established.get(); }
            });
            model.get().onSourcesChanged(observedSources.get());
        });
        if (sourceId != null) setRedirectRules(SOURCE_A, true);
        selectSource(SOURCE_B, false);
        onMain(() -> {
            model.get().onSourcesChanged(observedSources.get());
            model.get().updateSources(sourceId);
        });
        await("Manual import waiting for tunnel", () -> onMainBoolean(() ->
                model.get().getApplyStatus().getValue() == HostsSourcesViewModel.ApplyStatus.IDLE));
        assertEquals(1, adBlockModel.applyCount.get());
        onMain(() -> {
            assertTrue(model.get().getApplyState().isPending());
            assertTrue(model.get().getApplyState().hasMatchingDownload());
            model.get().onVpnStateChanged();
            assertEquals(HostsSourcesViewModel.ApplyStatus.IDLE,
                    model.get().getApplyStatus().getValue());
            established.set(true);
            model.get().onVpnStateChanged();
            assertEquals(HostsSourcesViewModel.ApplyStatus.SUCCEEDED,
                    model.get().getApplyStatus().getValue());
            assertEquals(sourceId != null, model.get().getApplyState().isPending());
        });
        if (sourceId != null) {
            selectSource(SOURCE_B, true);
            onMain(() -> {
                model.get().onSourcesChanged(observedSources.get());
                assertFalse(model.get().getApplyState().isPending());
            });
            assertEquals(1, sourceModel.targetedUpdates.get());
            assertEquals(0, sourceModel.fullUpdates.get());
        } else {
            assertEquals(1, sourceModel.fullUpdates.get());
        }
    }

    @Test
    public void returningSourcesViewResamplesTunnelWithoutAnotherRoomOrWorkEvent() {
        AtomicBoolean established = new AtomicBoolean();
        AtomicReference<HostsSourcesViewModel> retained = new AtomicReference<>();
        AtomicReference<SavedTask> replacement = new AtomicReference<>();
        List<HostsSource> rows = observedSources.get();
        try {
            onMain(() -> {
                HostsSourcesViewModel model = new HostsSourcesViewModel(application) {
                    @Override protected boolean isVpnTunnelEstablished() { return established.get(); }
                };
                retained.set(model);
                model.onSourcesChanged(rows);
                model.observeAutomaticWork("off", false, null, null);
                model.observeAutomaticWork("off", true, null, SourceApplyState.fingerprint(rows));
                SavedTask oldView = new SavedTask(null);
                oldView.lifecycle.addObserver(new VpnLeakStatusObserver(context, model::onVpnStateChanged));
                oldView.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START);
                oldView.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP);
                oldView.discard();
                established.set(true);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            onMain(() -> {
                assertTrue("Stopped view must cancel queued refresh", retained.get().getApplyState().isPending());
                SavedTask next = new SavedTask(null);
                replacement.set(next);
                next.lifecycle.addObserver(new VpnLeakStatusObserver(context, retained.get()::onVpnStateChanged));
                next.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            onMain(() -> {
                assertFalse(retained.get().getApplyState().isPending());
                assertEquals(HostsSourcesViewModel.ApplyStatus.SUCCEEDED,
                        retained.get().getApplyStatus().getValue());
            });
        } finally {
            onMain(() -> { if (replacement.get() != null) replacement.get().discard(); });
        }
    }

    // A new registry and store cannot retain the old ViewModel as activity.recreate() can.
    private static final class SavedTask implements SavedStateRegistryOwner, ViewModelStoreOwner {
        private final LifecycleRegistry lifecycle = new LifecycleRegistry(this);
        private final SavedStateRegistryController registry = SavedStateRegistryController.create(this);
        private final ViewModelStore store = new ViewModelStore();

        SavedTask(Bundle saved) {
            registry.performRestore(saved);
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE);
        }

        @NonNull @Override public Lifecycle getLifecycle() { return lifecycle; }
        @NonNull @Override public ViewModelStore getViewModelStore() { return store; }
        @NonNull @Override public SavedStateRegistry getSavedStateRegistry() {
            return registry.getSavedStateRegistry();
        }

        HostsSourcesViewModel model(AdAwayApplication app) {
            return new ViewModelProvider(this, new SavedStateViewModelFactory(app, this))
                    .get(HostsSourcesViewModel.class);
        }

        Bundle saveAndDiscard() {
            Bundle saved = new Bundle();
            registry.performSave(saved);
            Parcel parcel = Parcel.obtain();
            try {
                parcel.writeBundle(saved);
                assertTrue("Task state must not contain the 16 KiB URL", parcel.dataSize() < 4096);
                parcel.setDataPosition(0);
                return parcel.readBundle(getClass().getClassLoader());
            } finally {
                parcel.recycle();
                discard();
            }
        }

        void discard() {
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY);
            store.clear();
        }
    }

    @Test(timeout = 90_000)
    public void targetedUpdateLeavesReenabledUnrelatedSourcePending() {
        sourceModel.realUpdates = true;
        HomeActivity activity = launchSources();
        selectSource(SOURCE_B, false);
        waitForText(activity, R.string.notification_configuration_changed);
        clickApplyAction(activity);
        waitForText(activity, R.string.notification_configuration_applied);
        assertEquals(0, sourceRuleCount(SOURCE_B));

        selectSource(SOURCE_B, true);
        waitForText(activity, R.string.notification_configuration_changed);
        HostsSource sourceA = database.hostsSourceDao().getById(SOURCE_A).orElseThrow();
        onMain(() -> sourcesFragment(activity).updateSource(sourceA));
        waitForStatus(activity, HostsSourcesViewModel.ApplyStatus.SUCCEEDED);

        waitForText(activity, R.string.notification_configuration_changed);
        assertTrue(onMainBoolean(() -> viewModelOnMain(activity).getApplyState().isPending()));
        assertEquals(1, sourceModel.targetedUpdates.get());
        assertEquals(0, sourceRuleCount(SOURCE_B));
        assertTrue(sourceRuleCount(SOURCE_A) > 0);
        assertTrue(database.hostsSourceDao().getById(SOURCE_B).orElseThrow().isEnabled());
    }

    @Test(timeout = 90_000)
    public void firstApplyDuringNewSourceWorkerDoesNotReportFailure() throws Exception {
        sourceModel.realUpdates = true;
        HomeActivity activity = launchSources();
        HostsSource added = new HostsSource();
        added.setId(NEW_SOURCE);
        added.setLabel("Named Hebrew fixture");
        added.setUrl("content://org.adaway.test.hosts/success.txt?source=" + NEW_SOURCE);
        added.setEnabled(true);
        database.hostsSourceDao().insert(added);
        waitForText(activity, R.string.notification_configuration_changed);
        adBlockModel.blockApply();
        SourceUpdateService.enqueueUpdateNow(context);
        assertTrue(adBlockModel.entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));

        clickApplyAction(activity);
        assertFalse("A held worker lease is not an Apply failure", onMainBoolean(() ->
                viewModelOnMain(activity).getApplyStatus().getValue()
                        == HostsSourcesViewModel.ApplyStatus.FAILED));
        waitForText(activity, R.string.error_update_in_progress_details);
        assertTrue(onMainBoolean(() -> viewModelOnMain(activity).getApplyState().isPending()));
        adBlockModel.releaseApply();

        waitForText(activity, R.string.notification_configuration_applied);
        assertFalse(onMainBoolean(() -> viewModelOnMain(activity).getApplyState().isPending()));
        assertEquals(2, sourceRuleCount(NEW_SOURCE));
        assertEquals(1, sourceModel.fullUpdates.get());
        assertEquals(1, adBlockModel.applyCount.get());
    }

    @Test(timeout = 90_000)
    public void busyTargetedRefreshCanRetryWithoutApplyingUnrelatedSelections() throws Exception {
        HomeActivity activity = launchSources();
        selectSource(SOURCE_B, false);
        waitForText(activity, R.string.notification_configuration_changed);
        HostsSource sourceA = database.hostsSourceDao().getById(SOURCE_A).orElseThrow();
        try (SourceOperationCoordinator.Lease ignored = application.getSourceOperations().acquire()) {
            onMain(() -> sourcesFragment(activity).updateSource(sourceA));
            waitForText(activity, R.string.error_update_in_progress_details);
            AtomicReference<View> firstAction = new AtomicReference<>();
            onMain(() -> firstAction.set(activity.findViewById(
                    com.google.android.material.R.id.snackbar_action)));
            clickApplyAction(activity);
            await("First busy banner dismissed", () -> onMainBoolean(() ->
                    !firstAction.get().isAttachedToWindow()));
            waitForText(activity, R.string.error_update_in_progress_details);
            assertEquals(0, sourceModel.targetedUpdates.get());
        }
        clickApplyAction(activity);
        waitForStatus(activity, HostsSourcesViewModel.ApplyStatus.SUCCEEDED);
        waitForText(activity, R.string.notification_configuration_changed);
        assertEquals(1, sourceModel.targetedUpdates.get());
        assertEquals(0, sourceModel.fullUpdates.get());
    }

    @Test(timeout = 90_000)
    public void staleTargetedUpdateCannotClearDisabledOfflineRulesOrApplyProtection() {
        HomeActivity activity = launchSources();
        HostsSource stale = database.hostsSourceDao().getById(SOURCE_A).orElseThrow();
        database.hostsSourceDao().updateOnlineModificationDate(SOURCE_A, ZonedDateTime.now());
        selectSource(SOURCE_A, false);
        waitForText(activity, R.string.notification_configuration_changed);
        assertTrue(observedSource(SOURCE_A).hasNewerOnlineCopy());
        assertEquals(1, sourceRuleCount(SOURCE_A));
        onMain(() -> sourcesFragment(activity).updateSource(stale));
        waitForStatus(activity, HostsSourcesViewModel.ApplyStatus.IDLE);
        assertEquals(0, sourceModel.targetedUpdates.get());
        assertEquals(0, adBlockModel.applyCount.get());
        assertEquals(1, sourceRuleCount(SOURCE_A));
        assertNotNull(database.hostsSourceDao().getById(SOURCE_A).orElseThrow().getLocalModificationDate());
        assertFalse(application.getSourceOperations().isBusy());
        waitForText(activity, R.string.notification_configuration_changed);
        selectSource(SOURCE_A, true);
        assertEquals(BLOCKED, database.hostEntryDao().resolveEntry("apply-regression-" + SOURCE_A + ".example")
                .getType());
    }

    @Test(timeout = 90_000)
    public void deletingFailedTargetRetiresRetryAndRevealsPendingFullApply() {
        HomeActivity activity = launchSources();
        selectSource(SOURCE_B, false);
        waitForText(activity, R.string.notification_configuration_changed);
        sourceModel.failUpdate.set(true);
        onMain(() -> sourcesFragment(activity).updateSource(observedSource(SOURCE_A)));
        waitForText(activity, R.string.notification_configuration_failed);
        assertEquals(1, sourceModel.targetedUpdates.get());
        database.hostsSourceDao().delete(observedSource(SOURCE_A));
        waitForStatus(activity, HostsSourcesViewModel.ApplyStatus.IDLE);
        waitForText(activity, R.string.notification_configuration_changed);
        waitForTextAbsent(activity, R.string.notification_configuration_failed);
        onMain(() -> viewModelOnMain(activity).retry());
        assertEquals(HostsSourcesViewModel.ApplyStatus.IDLE, viewModel(activity).getApplyStatus().getValue());
        sourceModel.failUpdate.set(false);
        clickApplyAction(activity);
        waitForStatus(activity, HostsSourcesViewModel.ApplyStatus.SUCCEEDED);
        assertEquals(1, sourceModel.fullUpdates.get());
        assertEquals(1, sourceModel.targetedUpdates.get());
        assertEquals(1, adBlockModel.applyCount.get());
    }

    @Test(timeout = 90_000)
    public void disablingBusyTargetRetiresOnlyThatRetry() throws Exception {
        HomeActivity activity = launchSources();
        try (SourceOperationCoordinator.Lease ignored = application.getSourceOperations().acquire()) {
            onMain(() -> sourcesFragment(activity).updateSource(observedSource(SOURCE_A)));
            waitForText(activity, R.string.error_update_in_progress_details);
            selectSource(SOURCE_A, false);
            waitForStatus(activity, HostsSourcesViewModel.ApplyStatus.IDLE);
            waitForText(activity, R.string.notification_configuration_changed);
        }
        onMain(() -> viewModelOnMain(activity).retry());
        assertEquals(0, sourceModel.targetedUpdates.get());
        assertEquals(0, sourceModel.fullUpdates.get());
        assertEquals(1, sourceRuleCount(SOURCE_A));
    }

    @Test(timeout = 90_000)
    public void failureWithUnchangedSelectionSurvivesLateMetadataUntilRetrySucceeds() {
        HomeActivity activity = launchSources();
        assertFalse(onMainBoolean(() -> viewModelOnMain(activity).getApplyState().isPending()));
        sourceModel.failUpdate.set(true);
        clickUpdateAll(activity);
        waitForText(activity, R.string.notification_configuration_failed);

        database.hostsSourceDao().updateDownloadError(SOURCE_B, "Late download failure metadata");
        await("Late Room metadata", () -> "Late download failure metadata".equals(
                observedSource(SOURCE_B).getLastDownloadError()));
        assertTextRemains(activity, R.string.notification_configuration_failed);
        assertFalse(onMainBoolean(() -> viewModelOnMain(activity).getApplyState().isPending()));

        sourceModel.failUpdate.set(false);
        clickApplyAction(activity);
        waitForText(activity, R.string.notification_configuration_applied);
        waitForTextAbsent(activity, R.string.notification_configuration_failed);
        waitForTextAbsent(activity, R.string.notification_configuration_changed);
        assertEquals(2, sourceModel.fullUpdates.get());
        assertEquals(1, adBlockModel.applyCount.get());
    }

    @Test(timeout = 90_000)
    public void manualApplyCompletionRefreshesRecreatedViewWithoutAnotherSourceEmission()
            throws Exception {
        assertCompletionAfterRecreation(false);
    }

    @Test(timeout = 90_000)
    public void toolbarCompletionRefreshesRecreatedViewWithoutAnotherSourceEmission()
            throws Exception {
        assertCompletionAfterRecreation(true);
    }

    @Test(timeout = 90_000)
    public void returningToOriginalSelectionDuringApplyRemainsPendingAfterCompletion()
            throws Exception {
        sourceModel.realUpdates = true;
        HomeActivity activity = launchSources();
        selectSource(SOURCE_B, false);
        waitForText(activity, R.string.notification_configuration_changed);
        adBlockModel.blockApply();
        clickApplyAction(activity);
        assertTrue(adBlockModel.entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        assertEquals(0, sourceRuleCount(SOURCE_B));

        selectSource(SOURCE_B, true);
        adBlockModel.releaseApply();
        waitForStatus(activity, HostsSourcesViewModel.ApplyStatus.SUCCEEDED);

        waitForText(activity, R.string.notification_configuration_changed);
        assertTrue(onMainBoolean(() -> viewModelOnMain(activity).getApplyState().isPending()));
        assertEquals(0, sourceRuleCount(SOURCE_B));
    }

    @Test(timeout = 90_000)
    public void selectionChangedAndRestoredDuringApplyStillRequiresAcknowledgement()
            throws Exception {
        HomeActivity activity = launchSources();
        selectSource(SOURCE_B, false);
        waitForText(activity, R.string.notification_configuration_changed);
        adBlockModel.blockApply();
        clickApplyAction(activity);
        assertTrue(adBlockModel.entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));

        HostsSource sourceA = database.hostsSourceDao().getById(SOURCE_A).orElseThrow();
        onMain(() -> sourcesFragment(activity).setEnabled(sourceA, false));
        await("First concurrent selection", () -> !observedSource(SOURCE_A).isEnabled());
        onMain(() -> sourcesFragment(activity).setEnabled(sourceA, true));
        await("Restored concurrent selection", () -> observedSource(SOURCE_A).isEnabled());
        adBlockModel.releaseApply();
        waitForStatus(activity, HostsSourcesViewModel.ApplyStatus.SUCCEEDED);

        waitForText(activity, R.string.notification_configuration_changed);
        assertTrue(onMainBoolean(() -> viewModelOnMain(activity).getApplyState().isPending()));
    }

    @Test(timeout = 90_000)
    public void uncertainAutomaticCompletionKeepsReenabledSourcePendingAfterRecreation()
            throws Exception {
        sourceModel.realUpdates = true;
        HomeActivity original = launchSources();
        HostsSourcesViewModel retained = viewModel(original);
        onMain(() -> retained.observeAutomaticWork(null, false, null));
        assertFalse(onMainBoolean(() -> retained.getApplyState().isPending()));
        selectSource(SOURCE_B, false);
        waitForText(original, R.string.notification_configuration_changed);
        adBlockModel.blockApply();
        WorkManager manager = WorkManager.getInstance(context);
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(
                SourceUpdateService.HostsSourcesImmediateUpdateWorker.class).build();
        manager.enqueueUniqueWork(SourceUpdateService.WORK_NAME_NOW,
                ExistingWorkPolicy.REPLACE, request).getResult()
                .get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        assertTrue(adBlockModel.entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        assertEquals(0, sourceRuleCount(SOURCE_B));

        selectSource(SOURCE_B, true);
        waitForTextAbsent(original, R.string.notification_configuration_changed);
        assertFalse(onMainBoolean(() -> retained.getApplyState().isPending()));
        onMain(original::recreate);
        HomeActivity recreated = waitForActivity(original);
        assertSame(retained, viewModel(recreated));
        waitForTextAbsent(recreated, R.string.notification_configuration_changed);
        int emissionsBeforeCompletion = sourceEmissions.get();

        adBlockModel.releaseApply();

        WorkInfo completed = waitForSuccessfulWork(manager, request);
        assertNull(completed.getOutputData().getString(SourceUpdateService.APPLIED_CONFIGURATION));
        assertNull(completed.getOutputData().getString(SourceUpdateService.DOWNLOADED_CONFIGURATION));
        waitForStatus(recreated, HostsSourcesViewModel.ApplyStatus.SUCCEEDED);
        waitForText(recreated, R.string.notification_configuration_changed);
        assertTrue(onMainBoolean(() -> retained.getApplyState().isPending()));
        assertEquals(0, sourceRuleCount(SOURCE_B));
        assertTrue(sourceRuleCount(SOURCE_A) > 0);
        assertTrue(database.hostsSourceDao().getById(SOURCE_B).orElseThrow().isEnabled());
        assertEquals(emissionsBeforeCompletion, sourceEmissions.get());
    }

    @Test(timeout = 90_000)
    public void updateBeforeFirstSourceObservationAcknowledgesUnchangedSelection()
            throws Exception {
        AtomicReference<HostsSourcesViewModel> model = new AtomicReference<>();
        adBlockModel.blockApply();
        onMain(() -> {
            model.set(new HostsSourcesViewModel(application));
            model.get().updateSources(null);
        });
        assertTrue(adBlockModel.entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        List<HostsSource> initialRows = database.hostsSourceDao().getAll();
        onMain(() -> model.get().onSourcesChanged(initialRows));

        adBlockModel.releaseApply();

        await("Apply before initial source observation", () -> onMainBoolean(() ->
                model.get().getApplyStatus().getValue()
                        == HostsSourcesViewModel.ApplyStatus.SUCCEEDED));
        assertFalse(onMainBoolean(() -> model.get().getApplyState().isPending()));
        assertEquals(1, sourceModel.fullUpdates.get());
        assertEquals(1, adBlockModel.applyCount.get());
    }

    @Test(timeout = 90_000)
    public void selectionEditedAndRestoredBeforeFirstObservationRemainsPending()
            throws Exception {
        AtomicReference<HostsSourcesViewModel> model = new AtomicReference<>();
        adBlockModel.blockApply();
        onMain(() -> {
            model.set(new HostsSourcesViewModel(application));
            model.get().updateSources(null);
        });
        assertTrue(adBlockModel.entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        HostsSource source = database.hostsSourceDao().getById(SOURCE_B).orElseThrow();
        onMain(() -> model.get().setSourceEnabled(source, false));
        await("Selection before initial observation", () -> !observedSource(SOURCE_B).isEnabled());
        onMain(() -> model.get().setSourceEnabled(source, true));
        await("Restored selection before initial observation",
                () -> observedSource(SOURCE_B).isEnabled());
        List<HostsSource> initialRows = database.hostsSourceDao().getAll();
        onMain(() -> model.get().onSourcesChanged(initialRows));

        adBlockModel.releaseApply();

        await("Apply with edits before initial source observation", () -> onMainBoolean(() ->
                model.get().getApplyStatus().getValue()
                        == HostsSourcesViewModel.ApplyStatus.SUCCEEDED));
        assertTrue(onMainBoolean(() -> model.get().getApplyState().isPending()));
    }

    private void assertCompletionAfterRecreation(boolean toolbar) throws Exception {
        HomeActivity original = launchSources();
        HostsSourcesViewModel retained = viewModel(original);
        selectSource(SOURCE_B, false);
        waitForText(original, R.string.notification_configuration_changed);
        adBlockModel.blockApply();
        if (toolbar) clickUpdateAll(original);
        else clickApplyAction(original);
        assertTrue(adBlockModel.entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
        await("Final update metadata before recreation",
                () -> observedSource(SOURCE_A).getSkippedCount() == 1);
        onMain(original::recreate);
        HomeActivity recreated = waitForActivity(original);
        assertSame(retained, viewModel(recreated));
        waitForStatus(recreated, HostsSourcesViewModel.ApplyStatus.RUNNING);
        int emissionsBeforeCompletion = sourceEmissions.get();

        adBlockModel.releaseApply();

        waitForText(recreated, R.string.notification_configuration_applied);
        waitForTextAbsent(recreated, R.string.notification_configuration_changed);
        assertFalse(onMainBoolean(() -> viewModelOnMain(recreated).getApplyState().isPending()));
        assertEquals(1, sourceModel.fullUpdates.get());
        assertEquals(1, adBlockModel.applyCount.get());
        assertEquals("Completion must update the view without another source emission",
                emissionsBeforeCompletion, sourceEmissions.get());
    }

    private HomeActivity launchSources() {
        scenario = ActivityScenario.launch(HomeActivity.class);
        scenario.onActivity(activity -> activity.navigateTo(R.id.nav_sources));
        HomeActivity activity = waitForActivity(null);
        await("Initial source row", () -> onMainBoolean(() ->
                hasText(activity.getWindow().getDecorView(), "Apply regression source " + SOURCE_A)));
        return activity;
    }

    private void removeSourcesTask(HomeActivity activity) {
        onMain(activity::finishAndRemoveTask);
        await("Removed Sources task destroyed", () -> onMainBoolean(activity::isDestroyed));
        scenario.close();
        scenario = null;
    }

    private void assertSourceSwitch(HomeActivity activity, int sourceId, boolean checked) {
        await("Rendered source switch " + sourceId, () -> onMainBoolean(() -> {
            CompoundButton toggle = sourceSwitch(activity, sourceId);
            return toggle != null && toggle.isShown() && toggle.isChecked() == checked;
        }));
    }

    private void clickSourceSwitch(HomeActivity activity, int sourceId, boolean checked) {
        assertSourceSwitch(activity, sourceId, checked);
        onMain(() -> sourceSwitch(activity, sourceId).performClick());
        assertSourceSwitch(activity, sourceId, !checked);
    }

    private static CompoundButton sourceSwitch(HomeActivity activity, int sourceId) {
        RecyclerView list = activity.findViewById(R.id.hosts_sources_list);
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            if (hasText(row, "Apply regression source " + sourceId)) {
                return row.findViewById(R.id.sourceSwitch);
            }
        }
        return null;
    }

    private static WorkInfo waitForSuccessfulWork(WorkManager manager, OneTimeWorkRequest request)
            throws Exception {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            WorkInfo info = manager.getWorkInfoById(request.getId())
                    .get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (info != null && info.getState().isFinished()) {
                assertEquals(WorkInfo.State.SUCCEEDED, info.getState());
                return info;
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError("Immediate update did not succeed");
    }

    private HomeActivity waitForActivity(HomeActivity previous) {
        AtomicReference<HomeActivity> current = new AtomicReference<>();
        await("Resumed Sources activity", () -> {
            onMain(() -> {
                for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)) {
                    if (activity instanceof HomeActivity && activity != previous) {
                        Fragment tab = ((HomeActivity) activity).getSupportFragmentManager()
                                .findFragmentById(R.id.nav_fragment_container);
                        if (tab != null && tab.getChildFragmentManager()
                                .findFragmentById(R.id.hosts_sources_child_container)
                                instanceof HostsSourcesFragment
                                && activity.findViewById(R.id.hosts_sources_toolbar) != null) {
                            current.set((HomeActivity) activity);
                        }
                    }
                }
            });
            return current.get() != null;
        });
        return current.get();
    }

    private static HostsSourcesFragment sourcesFragment(HomeActivity activity) {
        Fragment tab = activity.getSupportFragmentManager()
                .findFragmentById(R.id.nav_fragment_container);
        assertNotNull(tab);
        return (HostsSourcesFragment) tab.getChildFragmentManager()
                .findFragmentById(R.id.hosts_sources_child_container);
    }

    private static HostsSourcesViewModel viewModelOnMain(HomeActivity activity) {
        return new ViewModelProvider(activity).get(HostsSourcesViewModel.class);
    }

    private static HostsSourcesViewModel viewModel(HomeActivity activity) {
        AtomicReference<HostsSourcesViewModel> model = new AtomicReference<>();
        onMain(() -> model.set(viewModelOnMain(activity)));
        return model.get();
    }

    private static void waitForStatus(HomeActivity activity,
            HostsSourcesViewModel.ApplyStatus status) {
        await("Apply status " + status, () -> onMainBoolean(() ->
                viewModelOnMain(activity).getApplyStatus().getValue() == status));
    }

    private void selectSource(int sourceId, boolean enabled) {
        database.hostsSourceDao().applySourceSelection(sourceId, enabled);
        await("Source selection " + sourceId, () -> observedSource(sourceId).isEnabled() == enabled);
    }

    private void setRedirectRules(int sourceId, boolean enabled) {
        HostsSource source = database.hostsSourceDao().getById(sourceId).orElseThrow();
        source.setRedirectEnabled(enabled);
        database.hostsSourceDao().update(source);
        await("Redirect rules " + sourceId, () -> observedSource(sourceId).isRedirectEnabled() == enabled);
    }

    private HostsSource observedSource(int sourceId) {
        return observedSources.get().stream().filter(source -> source.getId() == sourceId)
                .findFirst().orElseThrow();
    }

    private static void clickUpdateAll(HomeActivity activity) {
        onMain(() -> {
            MaterialToolbar toolbar = activity.findViewById(R.id.hosts_sources_toolbar);
            assertNotNull(toolbar);
            assertTrue(toolbar.getMenu().performIdentifierAction(R.id.action_hosts_update_all, 0));
        });
    }

    private void clickApplyAction(HomeActivity activity) {
        onMain(() -> {
            TextView action = activity.findViewById(com.google.android.material.R.id.snackbar_action);
            assertNotNull(action);
            assertTrue(action.isShown());
            assertEquals(context.getString(R.string.notification_configuration_changed_action),
                    action.getText().toString());
            assertTrue(action.performClick());
        });
    }

    private void waitForText(HomeActivity activity, int resource) {
        try {
            await(context.getString(resource), () -> hasText(activity, resource));
        } catch (AssertionError failure) {
            AtomicReference<String> state = new AtomicReference<>();
            onMain(() -> {
                HostsSourcesViewModel model = viewModelOnMain(activity);
                TextView snackbar = activity.findViewById(
                        com.google.android.material.R.id.snackbar_text);
                state.set("applyStatus=" + model.getApplyStatus().getValue()
                        + ", pending=" + model.getApplyState().isPending()
                        + ", snackbar=" + (snackbar == null ? "absent"
                        : snackbar.getText() + " (shown=" + snackbar.isShown() + ")"));
            });
            throw new AssertionError(failure.getMessage() + "; " + state.get(), failure);
        }
    }

    private void waitForTextAbsent(HomeActivity activity, int resource) {
        await("Dismissed " + context.getString(resource), () -> !hasText(activity, resource));
        long deadline = SystemClock.uptimeMillis() + 750;
        while (SystemClock.uptimeMillis() < deadline) {
            assertFalse(context.getString(resource), hasText(activity, resource));
            SystemClock.sleep(50);
        }
    }

    private void assertTextRemains(HomeActivity activity, int resource) {
        long deadline = SystemClock.uptimeMillis() + 750;
        while (SystemClock.uptimeMillis() < deadline) {
            assertTrue(context.getString(resource), hasText(activity, resource));
            SystemClock.sleep(50);
        }
    }

    private boolean hasText(HomeActivity activity, int resource) {
        return onMainBoolean(() -> hasText(activity.getWindow().getDecorView(),
                context.getString(resource)));
    }

    private static boolean hasText(View view, String text) {
        if (view instanceof TextView && view.isShown()
                && text.contentEquals(((TextView) view).getText())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasText(group.getChildAt(i), text)) return true;
            }
        }
        return false;
    }

    private static void await(String description, BooleanSupplier ready) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (ready.getAsBoolean()) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static void onMain(Runnable runnable) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(runnable);
    }

    private static boolean onMainBoolean(BooleanSupplier ready) {
        AtomicBoolean value = new AtomicBoolean();
        onMain(() -> value.set(ready.getAsBoolean()));
        return value.get();
    }

    @Test(timeout = 60_000)
    public void restoredSelectionCannotAcknowledgeDifferentImportWithTunnel() throws Exception {
        assertDifferentImportHasNoReceipt(true);
    }

    @Test(timeout = 60_000)
    public void restoredSelectionCannotAcknowledgeDifferentImportWithoutTunnel() throws Exception {
        assertDifferentImportHasNoReceipt(false);
    }

    @Test(timeout = 60_000)
    public void singleRowRefreshCannotAcknowledgeDifferentImportedSelection() throws Exception {
        var sources = database.hostsSourceDao();
        inject("sourceModel", new SourceModel(context) {
            // The queued refresh must import a live row, but its parsing options can
            // differ from both snapshots seen by the caller.
            @Override public String retrieveHostsSourceWithReceipt(int id) throws HostErrorException {
                setRedirectRules(id, true);
                try {
                    return super.retrieveHostsSourceWithReceipt(id);
                } finally {
                    setRedirectRules(id, false);
                }
            }
        });
        List<HostsSource> initial = sources.getAll();
        assertEquals(1, sourceRuleCount(SOURCE_B));
        AtomicReference<HostsSourcesViewModel> model = new AtomicReference<>();
        onMain(() -> {
            model.set(new HostsSourcesViewModel(application));
            model.get().onSourcesChanged(initial);
            model.get().updateSources(SOURCE_B);
        });
        await("Targeted import completed", () -> onMainBoolean(() ->
                model.get().getApplyStatus().getValue() == HostsSourcesViewModel.ApplyStatus.SUCCEEDED));
        List<HostsSource> restored = sources.getAll();
        assertEquals(SourceApplyState.fingerprint(initial), SourceApplyState.fingerprint(restored));
        assertTrue(sources.getById(SOURCE_B).orElseThrow().isEnabled());
        assertEquals(2, sourceRuleCount(SOURCE_B));
        assertEquals(1, sourceRuleCount(SOURCE_A));
        assertEquals(1, adBlockModel.applyCount.get());
        onMain(() -> {
            model.get().onSourcesChanged(restored);
            assertTrue("Equal endpoints cannot confirm different import options", model.get().getApplyState().isPending());
        });
    }

    @Test(timeout = 60_000)
    public void failedProtectionAfterFullImportKeepsUndoPendingInFreshTask() {
        assertUnprotectedImportRemainsPending(null, ROOT);
    }

    @Test(timeout = 60_000)
    public void failedProtectionAfterRowImportKeepsUndoPendingInFreshTask() {
        assertUnprotectedImportRemainsPending(SOURCE_B, ROOT);
    }

    @Test(timeout = 60_000)
    public void undefinedMethodCannotConfirmManualImport() {
        assertUnprotectedImportRemainsPending(null, AdBlockMethod.UNDEFINED);
    }

    private void assertUnprotectedImportRemainsPending(Integer sourceId, AdBlockMethod method) {
        PreferenceHelper.setAbBlockMethod(context, method);
        adBlockModel.method = method;
        adBlockModel.failApply.set(method != AdBlockMethod.UNDEFINED);
        sourceModel.realUpdates = true;
        SavedTask[] task = new SavedTask[1];
        AtomicReference<HostsSourcesViewModel> model = new AtomicReference<>();
        try {
            onMain(() -> {
                task[0] = new SavedTask(null);
                model.set(task[0].model(application));
                model.get().onSourcesChanged(observedSources.get());
                assertFalse(model.get().getApplyState().isPending());
            });
            assertEquals(1, sourceRuleCount(SOURCE_B));
            if (sourceId == null) selectSource(SOURCE_B, false);
            else setRedirectRules(SOURCE_B, true);
            onMain(() -> {
                model.get().onSourcesChanged(observedSources.get());
                model.get().updateSources(sourceId);
            });
            await("Protection decision after import", () -> onMainBoolean(() ->
                    model.get().getApplyStatus().getValue() != HostsSourcesViewModel.ApplyStatus.RUNNING));
            assertTrue(onMainBoolean(() ->
                    model.get().getApplyStatus().getValue() == HostsSourcesViewModel.ApplyStatus.FAILED));
            assertEquals(method == AdBlockMethod.UNDEFINED ? 0 : 1, adBlockModel.applyCount.get());
            int importedRows = sourceId == null ? 0 : 2;
            assertEquals(importedRows, sourceRuleCount(SOURCE_B));

            if (sourceId == null) selectSource(SOURCE_B, true);
            else setRedirectRules(SOURCE_B, false);
            assertEquals(importedRows, sourceRuleCount(SOURCE_B));
            onMain(() -> {
                model.get().onSourcesChanged(observedSources.get());
                task[0].discard();
                task[0] = new SavedTask(null);
                model.set(task[0].model(application));
                model.get().onSourcesChanged(observedSources.get());
                assertTrue("Undo did not restore the imported rules", model.get().getApplyState().isPending());
            });
            PreferenceHelper.setAbBlockMethod(context, ROOT);
            adBlockModel.method = ROOT;
            adBlockModel.failApply.set(false);
            onMain(() -> model.get().updateSources(null));
            await("Matching retry applied", () -> onMainBoolean(() ->
                    model.get().getApplyStatus().getValue() == HostsSourcesViewModel.ApplyStatus.SUCCEEDED));
            assertTrue(sourceRuleCount(SOURCE_B) > 0);
            assertFalse(onMainBoolean(() -> model.get().getApplyState().isPending()));
            assertTrue(context.getSharedPreferences(Constants.PREFS_PENDING_SOURCE_APPLY,
                    Context.MODE_PRIVATE).getAll().isEmpty());
        } finally {
            onMain(() -> { if (task[0] != null) task[0].discard(); });
        }
    }

    @Test(timeout = 60_000)
    public void manualRestoredSelectionCannotAcknowledgeDifferentImportWithTunnel() throws Exception {
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
        adBlockModel.method = AdBlockMethod.VPN;
        var sources = database.hostsSourceDao();
        inject("sourceModel", new SourceModel(context) {
            @Override
            public String retrieveHostsSourcesWithReceipt() throws HostErrorException {
                sources.setSourceEnabled(SOURCE_B, false);
                try {
                    return super.retrieveHostsSourcesWithReceipt();
                } finally {
                    sources.setSourceEnabled(SOURCE_B, true);
                }
            }
        });
        AtomicReference<HostsSourcesViewModel> model = new AtomicReference<>();
        List<HostsSource> initialRows = sources.getAll();
        assertEquals(1, sourceRuleCount(SOURCE_B));
        onMain(() -> {
            model.set(new HostsSourcesViewModel(application) {
                @Override protected boolean isVpnTunnelEstablished() { return true; }
            });
            model.get().onSourcesChanged(initialRows);
            model.get().updateSources(null);
        });
        await("Manual import completed", () -> onMainBoolean(() ->
                model.get().getApplyStatus().getValue() != HostsSourcesViewModel.ApplyStatus.RUNNING));
        assertEquals(1, adBlockModel.applyCount.get());
        assertTrue(sources.getById(SOURCE_B).orElseThrow().isEnabled());
        assertEquals(0, sourceRuleCount(SOURCE_B));
        System.out.println("Manual import receipt evidence: source " + SOURCE_B
                + " enabled=true, importedRuleCount=0, controlledTunnelEstablished=true");
        List<HostsSource> finalRows = sources.getAll();
        onMain(() -> {
            // A returning view can observe only the restored selection, as with the worker race.
            model.get().onSourcesChanged(finalRows);
            System.out.println("Manual import receipt evidence: applyStatus="
                    + model.get().getApplyStatus().getValue() + ", pending="
                    + model.get().getApplyState().isPending());
            assertTrue("An established tunnel cannot acknowledge a selection omitted from the import",
                    model.get().getApplyState().isPending());
            assertFalse(model.get().getApplyState().hasMatchingDownload());
        });
    }

    private void assertDifferentImportHasNoReceipt(boolean established) throws Exception {
        adBlockModel.backgroundEstablished = established;
        var sources = database.hostsSourceDao();
        inject("sourceModel", new SourceModel(context) {
            @Override
            public String retrieveHostsSourcesWithReceipt() throws HostErrorException {
                sources.setSourceEnabled(SOURCE_B, false);
                try {
                    return super.retrieveHostsSourcesWithReceipt();
                } finally {
                    sources.setSourceEnabled(SOURCE_B, true);
                }
            }
        });
        assertEquals(1, sourceRuleCount(SOURCE_B));
        ListenableWorker.Result result = TestListenableWorkerBuilder
                .from(context, SourceUpdateService.HostsSourcesImmediateUpdateWorker.class)
                .build().doWork();
        assertTrue(database.hostsSourceDao().getById(SOURCE_B).orElseThrow().isEnabled());
        assertEquals(0, sourceRuleCount(SOURCE_B));
        assertEquals(ListenableWorker.Result.success(), result);
    }

    @Test(timeout = 90_000)
    public void newVpnFileImportClearsApplyAcrossHome() {
        HomeActivity activity = launchVpnSources();
        Data input = addVpnFileSource(activity);
        assertVpnFileImport(activity, input, false, false);
    }

    @Test(timeout = 90_000)
    public void newVpnFileImportFinishesWhileViewingHome() {
        HomeActivity activity = launchVpnSources();
        Data input = addVpnFileSource(activity);
        assertVpnFileImport(activity, input, false, true);
    }

    @Test(timeout = 90_000)
    public void newVpnFileImportKeepsEarlierSwitchPending() {
        HomeActivity activity = launchVpnSources();
        clickSourceSwitch(activity, SOURCE_B, true);
        await("Settled switch before file addition", () -> !observedSource(SOURCE_B).isEnabled()
                && application.getPendingSourceApply().settledSelectionRevision() >= 0);
        waitForText(activity, R.string.notification_configuration_changed);
        Data input = addVpnFileSource(activity);
        assertVpnFileImport(activity, input, true, false);
    }

    @Test(timeout = 90_000)
    public void newVpnFileImportKeepsEditAfterEnqueuePending() {
        HomeActivity activity = launchVpnSources();
        Data input = addVpnFileSource(activity);
        // Change the committed target without advancing the switch revision.
        setRedirectRules(SOURCE_B, true);
        assertVpnFileImport(activity, input, true, false);
    }

    @Test(timeout = 90_000)
    public void restoredDisabledSourceFormatStillNeedsItsClearedRules() {
        // HTTPS exercises the same format change without needing an OS document grant.
        var sources = database.hostsSourceDao();
        HostsSource original = sources.getById(SOURCE_B).orElseThrow();
        original.setUrl("https://example.org/disabled.txt");
        sources.update(original);
        HomeActivity activity = launchVpnSources();
        clickSourceSwitch(activity, SOURCE_B, true);
        await("Disabled", () -> !observedSource(SOURCE_B).isEnabled());
        assertEquals(1, sourceRuleCount(SOURCE_B));
        for (boolean redirect : new boolean[]{true, false}) {
            HostsSource edit = sources.getById(SOURCE_B).orElseThrow();
            edit.setRedirectEnabled(redirect);
            SourceEditViewModel editor = new SourceEditViewModel(application);
            onMain(() -> editor.saveSource(SOURCE_B, edit, false));
            await("Saved format", () -> editor.getStatus().getValue() == SourceEditViewModel.Status.SUCCEEDED
                    && observedSource(SOURCE_B).isRedirectEnabled() == redirect);
        }
        clickSourceSwitch(activity, SOURCE_B, false);
        await("Re-enabled", () -> observedSource(SOURCE_B).isEnabled());
        assertEquals(0, sourceRuleCount(SOURCE_B));
        assertFileApplyState(activity, viewModel(activity), true);
    }

    private HomeActivity launchVpnSources() {
        PreferenceHelper.setAbBlockMethod(context, AdBlockMethod.VPN);
        adBlockModel.method = AdBlockMethod.VPN;
        sourceModel.realUpdates = true;
        HomeActivity activity = launchSources();
        String clean = SourceApplyState.fingerprint(database.hostsSourceDao().getAll());
        onMain(() -> {
            SourceApplyState state = viewModelOnMain(activity).getApplyState();
            assertEquals(clean, state.getAppliedConfiguration());
            assertFalse(state.isPending());
        });
        return activity;
    }

    private Data addVpnFileSource(HomeActivity activity) {
        var sources = database.hostsSourceDao();
        String baseline = SourceApplyState.fingerprint(sources.getAll());
        long revision = application.getPendingSourceApply().settledSelectionRevision();
        assertTrue(revision >= 0);
        HostsSource added = new HostsSource();
        added.setId(NEW_SOURCE);
        added.setLabel("Apply regression source " + NEW_SOURCE);
        added.setUrl("content://org.adaway.test.hosts/success.txt?source=" + NEW_SOURCE);
        added.setEnabled(true);
        sources.insert(added);
        Data input = new Data.Builder()
                .putInt("file_source_id", NEW_SOURCE)
                .putString("file_configuration", SourceApplyState.fingerprint(Collections.singletonList(added)))
                .putString("file_baseline", baseline)
                .putLong("file_selection_revision", revision)
                .putString("file_target", SourceApplyState.fingerprint(sources.getAll()))
                .build();
        assertSourceSwitch(activity, NEW_SOURCE, true);
        waitForText(activity, R.string.notification_configuration_changed);
        return input;
    }

    private void assertVpnFileImport(HomeActivity activity, Data input, boolean pending, boolean away) {
        HostsSourcesViewModel retained = viewModel(activity);
        if (away) openHomeDuringImport(activity);
        ListenableWorker.Result result = TestListenableWorkerBuilder.from(context, FileSourceImportWorker.class)
                .setInputData(input).build().doWork();
        assertEquals(ListenableWorker.Result.success(), result);
        assertEquals(2, sourceRuleCount(NEW_SOURCE));
        assertEquals(1, sourceModel.targetedUpdates.get());
        assertEquals(0, sourceModel.fullUpdates.get());
        await("Imported file metadata", () -> observedSources.get().stream()
                .anyMatch(source -> source.getId() == NEW_SOURCE && source.getSize() == 2));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        if (!away) {
            assertFileApplyState(activity, retained, pending);
            openHomeDuringImport(activity);
        }
        onMain(() -> activity.navigateTo(R.id.nav_sources));
        assertSame(activity, waitForActivity(null));
        assertSame(retained, viewModel(activity));
        assertSourceSwitch(activity, NEW_SOURCE, true);
        assertFileApplyState(activity, retained, pending);
        assertEquals("File import must not restart VPN protection", 0, adBlockModel.applyCount.get());
    }

    private void openHomeDuringImport(HomeActivity activity) {
        onMain(() -> activity.navigateTo(R.id.nav_home));
        await("Home replaced Sources", () -> onMainBoolean(() ->
                activity.getSupportFragmentManager().findFragmentById(R.id.nav_fragment_container)
                        instanceof org.adaway.ui.home.HomeFragment));
    }

    private void assertFileApplyState(HomeActivity activity, HostsSourcesViewModel model, boolean pending) {
        await("VPN file import pending and Apply visible = " + pending, () -> onMainBoolean(() -> {
            View root = activity.getWindow().getDecorView();
            return model.getApplyState().isPending() == pending
                    && hasText(root, context.getString(R.string.notification_configuration_changed)) == pending
                    && hasText(root, context.getString(R.string.notification_configuration_changed_action)) == pending;
        }));
    }

    @Test
    public void changedDocumentAtSameAddressKeepsSeparateHostsApplyPending() {
        assertSameAddressFileRefresh(ROOT);
    }

    @Test
    public void changedDocumentAtSameAddressDoesNotRestartOrPromptVpn() {
        assertSameAddressFileRefresh(AdBlockMethod.VPN);
    }

    private void assertSameAddressFileRefresh(AdBlockMethod method) {
        PreferenceHelper.setAbBlockMethod(context, method);
        adBlockModel.method = method;
        sourceModel.realUpdates = true;
        AtomicReference<HostsSourcesViewModel> retained = new AtomicReference<>();
        onMain(() -> {
            retained.set(new HostsSourcesViewModel(application));
            retained.get().onSourcesChanged(observedSources.get());
            assertFalse(retained.get().getApplyState().isPending());
        });
        assertEquals(1, sourceRuleCount(SOURCE_A));
        String before = SourceApplyState.fingerprint(observedSources.get());
        Data input = new Data.Builder().putInt("file_source_id", SOURCE_A)
                .putString("file_configuration", SourceApplyState.fingerprint(Collections.singletonList(observedSource(SOURCE_A))))
                .build();
        ListenableWorker.Result result = TestListenableWorkerBuilder.from(context, FileSourceImportWorker.class)
                .setInputData(input).build().doWork();
        assertEquals(ListenableWorker.Result.success(), result);
        assertEquals(2, sourceRuleCount(SOURCE_A));
        assertEquals("Reading a document never starts protection", 0, adBlockModel.applyCount.get());
        List<HostsSource> after = database.hostsSourceDao().getAll();
        assertEquals(before, SourceApplyState.fingerprint(after));
        onMain(() -> {
            retained.get().onSourcesChanged(after);
            assertEquals(method == ROOT, retained.get().getApplyState().isPending());
            HostsSourcesViewModel reopened = new HostsSourcesViewModel(application);
            reopened.onSourcesChanged(after);
            assertEquals(method == ROOT, reopened.getApplyState().isPending());
        });
    }

    private void seedSource(int sourceId) {
        HostsSource source = new HostsSource();
        source.setId(sourceId);
        source.setLabel("Apply regression source " + sourceId);
        source.setUrl("content://org.adaway.test.hosts/success.txt?source=" + sourceId);
        source.setEnabled(true);
        source.setLocalModificationDate(ZonedDateTime.now().minusDays(1));
        source.setOnlineModificationDate(source.getLocalModificationDate());
        source.setSize(1);
        source.setActiveRuleCount(1);
        source.setBlockedCount(1);
        source.setBlockedExactCount(1);
        database.hostsSourceDao().insert(source);
        HostListItem item = new HostListItem();
        item.setHost("apply-regression-" + sourceId + ".example");
        item.setType(BLOCKED);
        item.setKind(RuleKind.EXACT);
        item.setSourceId(sourceId);
        item.setEnabled(true);
        item.setGeneration(0);
        database.hostsListItemDao().insert(item);
    }

    private int sourceRuleCount(int sourceId) {
        try (Cursor cursor = database.getOpenHelper().getReadableDatabase().query(
                "SELECT COUNT(*) FROM hosts_lists WHERE source_id = ?",
                new Object[]{sourceId})) {
            assertTrue(cursor.moveToFirst());
            return cursor.getInt(0);
        }
    }

    private void resetFixture() {
        database.getOpenHelper().getWritableDatabase().execSQL("DELETE FROM hosts_lists");
        database.hostEntryDao().clear();
        database.hostEntryDao().clearRootExport();
        database.hostsSourceDao().deleteAll();
        database.getOpenHelper().getWritableDatabase().execSQL(
                "INSERT OR REPLACE INTO hosts_meta (id, active_generation) VALUES (0, 0)");
        database.getOpenHelper().getWritableDatabase().execSQL(
                "INSERT OR REPLACE INTO hosts_stats "
                        + "(id, blocked_count, blocked_exact_count, allowed_count, "
                        + "redirected_count, active_rule_count) VALUES (0, 0, 0, 0, 0, 0)");
    }

    private void inject(String name, Object value) throws Exception {
        Field field = AdAwayApplication.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(application, value);
    }

    private static final class ControlledSourceModel extends SourceModel {
        private final AppDatabase database;
        private final AtomicInteger fullUpdates = new AtomicInteger();
        private final AtomicInteger targetedUpdates = new AtomicInteger();
        private final AtomicBoolean failUpdate = new AtomicBoolean();
        private boolean realUpdates;

        private ControlledSourceModel(Context context) {
            super(context);
            database = AppDatabase.getInstance(context);
        }

        @Override
        public String retrieveHostsSourcesWithReceipt() throws HostErrorException {
            int count = fullUpdates.incrementAndGet();
            if (realUpdates) return super.retrieveHostsSourcesWithReceipt();
            if (failUpdate.get()) {
                database.hostsSourceDao().updateDownloadError(SOURCE_A, "Download failed");
                throw new HostErrorException(HostError.DOWNLOAD_FAILED);
            }
            database.hostsSourceDao().clearDownloadError(SOURCE_A);
            database.hostsSourceDao().clearDownloadError(SOURCE_B);
            database.hostsSourceDao().updateSkippedCount(SOURCE_A, count);
            database.hostEntryDao().sync();
            return SourceApplyState.fingerprint(database.hostsSourceDao().getAll());
        }

        @Override
        public String retrieveHostsSourceWithReceipt(int sourceId) throws HostErrorException {
            targetedUpdates.incrementAndGet();
            if (failUpdate.get()) throw new HostErrorException(HostError.DOWNLOAD_FAILED);
            return super.retrieveHostsSourceWithReceipt(sourceId);
        }
    }

    private static final class ControlledAdBlockModel extends AdBlockModel {
        private Boolean backgroundEstablished;
        private AdBlockMethod method = ROOT;

        @Override
        public boolean applyAfterBackgroundRefresh() throws HostErrorException {
            return backgroundEstablished != null ? backgroundEstablished : super.applyAfterBackgroundRefresh();
        }

        private final AtomicInteger applyCount = new AtomicInteger();
        private final AtomicBoolean failApply = new AtomicBoolean();
        private volatile boolean approvalRequired;
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch completed = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(0);

        private ControlledAdBlockModel(Context context) {
            super(context);
        }

        private void blockApply() {
            release = new CountDownLatch(1);
        }

        private void releaseApply() {
            release.countDown();
        }

        @Override
        public AdBlockMethod getMethod() {
            return method;
        }

        @Override
        public void apply() throws HostErrorException {
            applyCount.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) {
                    throw new HostErrorException(HostError.COPY_FAIL);
                }
                if (approvalRequired) throw new HostErrorException(HostError.VPN_PERMISSION_REQUIRED);
                if (failApply.get()) throw new HostErrorException(HostError.COPY_FAIL);
                applied.postValue(true);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new HostErrorException(HostError.COPY_FAIL);
            } finally {
                completed.countDown();
            }
        }

        @Override public void revert() { applied.postValue(false); }
        @Override public boolean isRecordingLogs() { return false; }
        @Override public void setRecordingLogs(boolean recording) { }
        @Override public List<String> getLogs() { return Collections.emptyList(); }
        @Override public void clearLogs() { }
    }
}
