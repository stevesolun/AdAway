package org.adaway.ui.discover;

import static org.adaway.model.adblocking.AdBlockMethod.ROOT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import org.adaway.AdAwayApplication;
import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.model.source.SourceApplyState;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostsSource;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.adblocking.AdBlockModel;
import org.adaway.model.source.FilterListCatalog;
import org.adaway.model.source.SourceModel;
import org.adaway.model.source.SourceOperationCoordinator;
import org.adaway.model.source.SourceUpdateService;
import org.adaway.testing.DiscoverDirectoryFixture;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.testing.UiEvidence;
import org.adaway.ui.home.HomeActivity;
import org.adaway.ui.hosts.FilterSetStore;
import org.adaway.ui.source.SourceScheduleStore;
import org.adaway.util.AppExecutors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(AndroidJUnit4.class)
public class DiscoverQuickPresetInstrumentedTest {
    private static final int TIMEOUT_SECONDS = 10;

    private Context context;
    private AppDatabase database;
    private HostsSourceDao hostsSourceDao;
    private WorkManager workManager;
    private AdAwayApplication application;
    private SourceModel originalSourceModel;
    private AdBlockModel originalAdBlockModel;
    private RecordingSourceModel sourceModel;
    private RecordingAdBlockModel adBlockModel;
    private boolean modelsInjected;

    @Before
    public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(context, "set up quick preset");
        // The embedded directory can otherwise finish a network refresh in the next test.
        DiscoverDirectoryFixture.seed(context);
        clearProfiles();
        database = AppDatabase.getInstance(context);
        drainDiskIo();
        hostsSourceDao = database.hostsSourceDao();
        hostsSourceDao.deleteAll();
        workManager = WorkManager.getInstance(context);
        resetImmediateUpdateWork();
        application = (AdAwayApplication) context.getApplicationContext();
        Field sourceField = modelField("sourceModel");
        Field adBlockField = modelField("adBlockModel");
        originalSourceModel = (SourceModel) sourceField.get(application);
        originalAdBlockModel = (AdBlockModel) adBlockField.get(application);
        sourceModel = new RecordingSourceModel(context);
        adBlockModel = new RecordingAdBlockModel(context);
        adBlockField.set(application, adBlockModel);
        sourceField.set(application, sourceModel);
        modelsInjected = true;
    }

    @After
    public void tearDown() throws Exception {
        if (context != null) {
            drainDiskIo();
            if (modelsInjected) {
                // Do not restore real models while an update/apply still owns the operation.
                try (SourceOperationCoordinator.Lease ignored = awaitIdleOperation()) {
                    resetImmediateUpdateWork();
                    modelField("sourceModel").set(application, originalSourceModel);
                    modelField("adBlockModel").set(application, originalAdBlockModel);
                    modelsInjected = false;
                }
            } else if (workManager != null) {
                resetImmediateUpdateWork();
            }
            if (hostsSourceDao != null) {
                hostsSourceDao.deleteAll();
            }
            clearProfiles();
            assertTrue(context.getSharedPreferences("filterlists_cache", Context.MODE_PRIVATE)
                    .edit().clear().commit());
            InstrumentedTestState.resetForPassiveRootUi(context, "tear down quick preset");
        }
    }

    @Test(timeout = 60_000)
    public void safePresetChipAddsPresetSourcesPersistsProfileAndQueuesImmediateUpdate()
            throws Exception {
        List<FilterListCatalog.CatalogEntry> safePreset = FilterListCatalog.getDefaults();
        assertFalse(safePreset.isEmpty());

        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();

            scenario.onActivity(activity -> {
                View chip = activity.findViewById(R.id.chipDiscoverSafe);
                assertNotNull(chip);
                chip.performClick();
            });
        }

        drainDiskIo();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        Set<String> expectedUrls = new HashSet<>();
        for (FilterListCatalog.CatalogEntry entry : safePreset) {
            expectedUrls.add(entry.url);
            HostsSource source = hostsSourceDao.getByUrl(entry.url).orElse(null);
            assertNotNull("Missing preset source " + entry.url, source);
            assertTrue("Preset source must be enabled " + entry.url, source.isEnabled());
        }

        assertEquals(FilterSetStore.PROFILE_SAFE, FilterSetStore.getActiveProfile(context));
        assertEquals(expectedUrls, FilterSetStore.getSetUrls(context, FilterSetStore.PROFILE_SAFE));
        assertFalse(getImmediateUpdateWork().isEmpty());
        waitForSuccessfulImmediateWork();
        assertSame(sourceModel, application.getSourceModel());
        assertSame(adBlockModel, application.getAdBlockModel());
        assertEquals(1, sourceModel.updateCount.get());
        assertEquals(1, adBlockModel.applyCount.get());
    }

    @Test(timeout = 60_000)
    public void balancedUpdatesKnownOutdatedSourceAndPreservesUnrelatedSource() throws Exception {
        List<FilterListCatalog.CatalogEntry> entries = FilterListCatalog.getBalancedPreset();
        seedDownloaded(entries, true);
        String extra = addUnrelatedSource();
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            tapPreset(scenario, R.id.chipDiscoverBalanced);
            waitForMessage(scenario, context.getResources().getQuantityString(
                    R.plurals.filter_preset_existing_updating, 1, 1));
            UiEvidence.capture(context, "discover-balanced-known-newer-update");
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_home));
        }
        drainDiskIo();
        assertPreset(FilterSetStore.PROFILE_BALANCED, entries);
        assertTrue(hostsSourceDao.getByUrl(extra).get().isEnabled());
        waitForSuccessfulImmediateWork();
        assertEquals(1, sourceModel.updateCount.get());
        assertEquals(1, adBlockModel.applyCount.get());
        System.out.println("Balanced preset recording-model evidence: activeProfile="
                + FilterSetStore.getActiveProfile(context) + ", unrelatedSourceEnabled="
                + hostsSourceDao.getByUrl(extra).get().isEnabled() + ", updateCalls="
                + sourceModel.updateCount.get() + ", applyCalls=" + adBlockModel.applyCount.get());
    }

    @Test(timeout = 60_000)
    public void balancedAddsMissingReenablesDisabledAndKeepsCustomSource() throws Exception {
        List<FilterListCatalog.CatalogEntry> entries = FilterListCatalog.getBalancedPreset();
        HostsSource disabled = entries.get(0).toHostsSource();
        disabled.setEnabled(false);
        hostsSourceDao.insert(disabled);
        String extra = addUnrelatedSource();
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            tapPreset(scenario, R.id.chipDiscoverBalanced);
            int added = entries.size() - 1;
            waitForMessage(scenario, context.getResources().getQuantityString(
                    R.plurals.filter_preset_added_updating, added, added));
            assertPreset(FilterSetStore.PROFILE_BALANCED, entries);
            assertTrue(hostsSourceDao.getByUrl(extra).get().isEnabled());
            waitForSuccessfulImmediateWork();
        }
    }

    @Test(timeout = 60_000)
    public void reapplyingBalancedReusesTheOldPresetRowAndProfileKey() throws Exception {
        String old = "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/hosts/light.txt";
        String current = "https://raw.githubusercontent.com/hagezi/dns-blocklists-legacy/main/hosts/light.txt";
        HostsSource existing = new HostsSource();
        existing.setLabel("HaGeZi Light");
        existing.setUrl(old);
        existing.setEnabled(false);
        existing.setLastDownloadError("HTTP 403");
        existing.setEntityTag("\"cdn-etag\"");
        existing.setLocalModificationDate(ZonedDateTime.now().minusDays(1));
        existing.setOnlineModificationDate(existing.getLocalModificationDate());
        hostsSourceDao.insert(existing);
        int id = hostsSourceDao.getByUrl(old).get().getId();
        FilterSetStore.saveSet(context, "Travel", Collections.singleton(old));
        assertEquals(old, SourceModel.getRequestFor(existing, context).build().url().toString());
        FilterSetStore.savePresetProfile(context, FilterSetStore.PROFILE_BALANCED, Collections.singleton(old));
        FilterSetStore.setSchedule(context, FilterSetStore.PROFILE_BALANCED,
                FilterSetStore.SCHEDULE_WEEKLY, 4, 17, 23);
        SourceScheduleStore.save(context, old, FilterSetStore.SCHEDULE_DAILY, 1, 9, 30);
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            tapPreset(scenario, R.id.chipDiscoverBalanced);
            waitForSuccessfulImmediateWork();
            tapPreset(scenario, R.id.chipDiscoverBalanced);
            drainDiskIo();
            assertEquals(FilterSetStore.SCHEDULE_DAILY, context.getSharedPreferences(
                    "source_schedules", Context.MODE_PRIVATE).getInt("schedule_url_" + old, -1));
        } finally {
            SourceScheduleStore.clear(context, old);
        }
        HostsSource selected = hostsSourceDao.getById(id).get();
        assertTrue(selected.isEnabled());
        selected.setLabel("Renamed");
        selected.setLastDownloadError(null);
        var request = SourceModel.getRequestFor(selected, context).build();
        assertEquals(current, request.url().toString());
        assertNull(request.header("If-None-Match"));
        assertNull(request.header("If-Modified-Since"));
        selected.setFilterListId(37);
        assertEquals(old, SourceModel.getRequestFor(selected, context).build().url().toString());
        assertFalse(hostsSourceDao.getByUrl(current).isPresent());
        assertEquals(FilterListCatalog.getBalancedPreset().size(), hostsSourceDao.getAll().size());
        assertTrue(FilterSetStore.getSetUrls(context, FilterSetStore.PROFILE_BALANCED).contains(old));
        assertEquals(FilterSetStore.SCHEDULE_WEEKLY,
                FilterSetStore.getSchedule(context, FilterSetStore.PROFILE_BALANCED));
        assertEquals(23, FilterSetStore.getScheduleMinute(context, FilterSetStore.PROFILE_BALANCED));
        assertEquals(Collections.singleton(old), FilterSetStore.getSetUrls(context, "Travel"));
    }

    @Test(timeout = 60_000)
    public void incompatibleManualRowStopsPresetBeforeAnyChange() throws Exception {
        HostsSource conflict = new HostsSource();
        conflict.setUrl("https://raw.githubusercontent.com/hagezi/dns-blocklists-legacy/main/hosts/light.txt");
        conflict.setLabel("Manual");
        conflict.setAllowEnabled(true);
        conflict.setEnabled(false);
        hostsSourceDao.insert(conflict);
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            tapPreset(scenario, R.id.chipDiscoverBalanced);
            waitForMessage(scenario, context.getString(R.string.filter_preset_conflict, "Manual"));
        }
        assertEquals(1, hostsSourceDao.getAll().size());
        assertFalse(hostsSourceDao.getByUrl(conflict.getUrl()).get().isEnabled());
        assertTrue(FilterSetStore.getSetUrls(context, FilterSetStore.PROFILE_BALANCED).isEmpty());
        assertTrue(getImmediateUpdateWork().isEmpty());
    }

    @Test(timeout = 60_000)
    public void savedOldAddressCannotHideRedirectAtReplacementAddress() throws Exception {
        String old = "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/hosts/light.txt";
        HostsSource previous = new HostsSource();
        previous.setUrl(old);
        previous.setLabel("HaGeZi Light");
        previous.setEnabled(false);
        hostsSourceDao.insert(previous);
        FilterSetStore.savePresetProfile(context, FilterSetStore.PROFILE_BALANCED, Collections.singleton(old));
        HostsSource current = new HostsSource();
        current.setUrl("https://raw.githubusercontent.com/hagezi/dns-blocklists-legacy/main/hosts/light.txt");
        current.setLabel("My redirects");
        current.setRedirectEnabled(true);
        current.setEnabled(true);
        hostsSourceDao.insert(current);
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            tapPreset(scenario, R.id.chipDiscoverBalanced);
            waitForMessage(scenario, context.getString(R.string.filter_preset_conflict, "My redirects"));
        }
        assertEquals(2, hostsSourceDao.getAll().size());
        assertFalse(hostsSourceDao.getByUrl(old).get().isEnabled());
        assertTrue(hostsSourceDao.getByUrl(current.getUrl()).get().isRedirectEnabled());
        assertEquals(Collections.singleton(old),
                FilterSetStore.getSetUrls(context, FilterSetStore.PROFILE_BALANCED));
        assertTrue(getImmediateUpdateWork().isEmpty());
    }

    @Test(timeout = 60_000)
    public void aggressivePreservesSavedRetiredFeedAndOffersRecoveryOnFailure() throws Exception {
        String retired = "https://zerodot1.gitlab.io/CoinBlockerLists/hosts_browser";
        HostsSource saved = new HostsSource();
        saved.setUrl(retired);
        saved.setLabel("CoinBlocker Lists");
        saved.setEnabled(true);
        hostsSourceDao.insert(saved);
        String preset = FilterSetStore.PROFILE_AGGRESSIVE;
        FilterSetStore.savePresetProfile(context, preset, Collections.singleton(retired));
        FilterSetStore.setSchedule(context, preset, FilterSetStore.SCHEDULE_DAILY, 1, 9, 30);
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            tapPreset(scenario, R.id.chipDiscoverAggressive);
            waitForSuccessfulImmediateWork();
            Set<String> urls = FilterSetStore.getSetUrls(context, preset);
            assertTrue(urls.contains(retired));
            assertEquals(FilterListCatalog.getAggressivePreset().size() + 1, urls.size());
            HostsSource row = hostsSourceDao.getByUrl(retired).get();
            row.setLastDownloadError("HTTP 403");
            hostsSourceDao.update(row);
            tapPreset(scenario, R.id.chipDiscoverAggressive);
            waitForMessage(scenario, context.getString(R.string.filter_preset_unavailable));
            assertEquals(urls, FilterSetStore.getSetUrls(context, preset));
            assertEquals(FilterSetStore.SCHEDULE_DAILY, FilterSetStore.getSchedule(context, preset));
            assertTrue(hostsSourceDao.getByUrl(retired).get().isEnabled());
            assertEquals(1, sourceModel.updateCount.get());
        }
    }

    @Test(timeout = 60_000)
    public void currentAggressiveThenSafePreservesExtrasWithoutQueuingAnotherUpdate()
            throws Exception {
        List<FilterListCatalog.CatalogEntry> aggressive = FilterListCatalog.getAggressivePreset();
        seedDownloaded(aggressive, false);
        String extra = addUnrelatedSource();
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            tapPreset(scenario, R.id.chipDiscoverAggressive);
            waitForMessage(scenario, context.getString(R.string.filter_preset_already_subscribed));
            assertPreset(FilterSetStore.PROFILE_AGGRESSIVE, aggressive);
            tapPreset(scenario, R.id.chipDiscoverAggressive);
            tapPreset(scenario, R.id.chipDiscoverSafe);
            drainDiskIo();
            assertPreset(FilterSetStore.PROFILE_SAFE, FilterListCatalog.getDefaults());
        }
        assertEquals(aggressive.size() + 1, hostsSourceDao.getEnabled().size());
        assertTrue(hostsSourceDao.getByUrl(extra).get().isEnabled());
        assertTrue(getImmediateUpdateWork().isEmpty());
        assertEquals(0, sourceModel.updateCount.get());
    }

    private void seedDownloaded(List<FilterListCatalog.CatalogEntry> entries, boolean outdated) {
        ZonedDateTime local = ZonedDateTime.parse("2026-01-10T12:00:00Z");
        for (FilterListCatalog.CatalogEntry entry : entries) {
            HostsSource source = entry.toHostsSource();
            source.setEnabled(true);
            source.setSize(20);
            source.setLocalModificationDate(local);
            source.setOnlineModificationDate(outdated ? local.plusDays(1) : local);
            outdated = false;
            hostsSourceDao.insert(source);
        }
    }

    private void clearProfiles() {
        assertTrue(context.getSharedPreferences("filter_sets", Context.MODE_PRIVATE)
                .edit().clear().commit());
    }

    private void waitForMessage(ActivityScenario<HomeActivity> scenario, String expected) {
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (SystemClock.elapsedRealtime() < deadline) {
            boolean[] found = {false};
            scenario.onActivity(activity -> {
                TextView message = activity.findViewById(com.google.android.material.R.id.snackbar_text);
                if (message == null || !message.isShown() || !expected.contentEquals(message.getText())) {
                    return;
                }
                Rect notice = new Rect();
                Rect navigation = new Rect();
                View bar = activity.findViewById(R.id.bottom_navigation);
                found[0] = message.getGlobalVisibleRect(notice) && bar.getGlobalVisibleRect(navigation)
                        && notice.bottom <= navigation.top;
            });
            if (found[0]) return;
            SystemClock.sleep(30);
        }
        throw new AssertionError("Did not see preset feedback above navigation: " + expected);
    }

    private String addUnrelatedSource() {
        HostsSource source = new HostsSource();
        source.setLabel("Unrelated hosts");
        source.setUrl("https://lists.example.org/extra");
        source.setEnabled(true);
        hostsSourceDao.insert(source);
        return source.getUrl();
    }

    private void assertPreset(String profile, List<FilterListCatalog.CatalogEntry> entries) {
        assertEquals(profile, FilterSetStore.getActiveProfile(context));
        Set<String> urls = new HashSet<>();
        for (FilterListCatalog.CatalogEntry entry : entries) {
            urls.add(entry.url);
            assertTrue(hostsSourceDao.getByUrl(entry.url).get().isEnabled());
        }
        assertEquals(urls, FilterSetStore.getSetUrls(context, profile));
    }

    private void tapPreset(ActivityScenario<HomeActivity> scenario, int id) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Rect target = new Rect();
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        do {
            scenario.onActivity(activity -> {
                View chip = activity.findViewById(id);
                if (!activity.hasWindowFocus() || chip == null || !chip.isShown()
                        || !chip.isEnabled() || !chip.getGlobalVisibleRect(target)) {
                    target.setEmpty();
                    return;
                }
                // Visible bounds are root-relative; injected touch coordinates are screen-relative.
                int[] origin = new int[2];
                chip.getRootView().getLocationOnScreen(origin);
                target.offset(origin[0], origin[1]);
            });
            if (!target.isEmpty()) break;
            SystemClock.sleep(30);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertFalse("Preset chip must be in a focused window", target.isEmpty());
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    target.centerX(), target.centerY(), 0);
            try {
                InstrumentationRegistry.getInstrumentation().sendPointerSync(event);
            } finally {
                event.recycle();
            }
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private void waitForSuccessfulImmediateWork() throws Exception {
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (SystemClock.elapsedRealtime() < deadline) {
            List<WorkInfo> work = getImmediateUpdateWork();
            if (!work.isEmpty() && work.get(0).getState().isFinished()) {
                assertEquals(1, work.size());
                assertEquals(WorkInfo.State.SUCCEEDED, work.get(0).getState());
                return;
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError("Immediate preset work did not finish with the inert models.");
    }

    private SourceOperationCoordinator.Lease awaitIdleOperation() {
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (SystemClock.elapsedRealtime() < deadline) {
            SourceOperationCoordinator.Lease lease = application.getSourceOperations().tryAcquire();
            if (lease != null) {
                return lease;
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError("Refusing to restore real models while preset work is active.");
    }

    private static Field modelField(String name) throws Exception {
        Field field = AdAwayApplication.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private void resetImmediateUpdateWork() throws Exception {
        workManager.cancelUniqueWork(SourceUpdateService.WORK_NAME_NOW)
                .getResult()
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        workManager.pruneWork()
                .getResult()
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private List<WorkInfo> getImmediateUpdateWork() throws Exception {
        return workManager.getWorkInfosForUniqueWork(SourceUpdateService.WORK_NAME_NOW)
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private static void drainDiskIo() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AppExecutors.getInstance().diskIO().execute(latch::countDown);
        assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    private static final class RecordingSourceModel extends SourceModel {
        private final AppDatabase database;
        final AtomicInteger updateCount = new AtomicInteger();

        RecordingSourceModel(Context context) {
            super(context);
            this.database = AppDatabase.getInstance(context);
        }

        @Override
        public String retrieveHostsSourcesWithReceipt() {
            updateCount.incrementAndGet();
            return SourceApplyState.fingerprint(database.hostsSourceDao().getAll());
        }
    }

    private static final class RecordingAdBlockModel extends AdBlockModel {
        final AtomicInteger applyCount = new AtomicInteger();

        RecordingAdBlockModel(Context context) {
            super(context);
        }

        @Override public AdBlockMethod getMethod() { return ROOT; }
        @Override public void apply() { applyCount.incrementAndGet(); }
        @Override public void revert() { throw new AssertionError("Unexpected preset revert."); }
        @Override public boolean isRecordingLogs() { return false; }
        @Override public void setRecordingLogs(boolean recording) { }
        @Override public List<String> getLogs() { return Collections.emptyList(); }
        @Override public void clearLogs() { }
    }
}
