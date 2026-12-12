package org.adaway.ui.discover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.materialswitch.MaterialSwitch;

import org.adaway.R;
import org.adaway.db.AppDatabase;
import org.adaway.model.source.FilterListsDirectoryApi;
import org.adaway.testing.InstrumentedTestState;
import org.adaway.testing.DiscoverDirectoryFixture;
import org.adaway.testing.UiEvidence;
import org.adaway.ui.home.HomeActivity;
import org.adaway.util.AppExecutors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
public class DiscoverFilterListsFiltersInstrumentedTest {
    private static final int TIMEOUT_SECONDS = 10;
    private static final String PREFS = "filterlists_cache";

    private Context context;

    @Before
    public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        InstrumentedTestState.resetForPassiveRootUi(context, "set up FilterLists filters");
        AppDatabase.getInstance(context).hostsSourceDao().deleteAll();
        DiscoverDirectoryFixture.seed(context);
        drainDiskIo();
    }

    @After
    public void tearDown() throws Exception {
        if (context != null) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
            AppDatabase.getInstance(context).hostsSourceDao().deleteAll();
            InstrumentedTestState.resetForPassiveRootUi(context, "tear down FilterLists filters");
        }
    }

    @Test
    public void accessibleDescriptionSearchAndRowLabelsSurviveRecreation() throws Exception {
        String query = "  BrOwSeR-OnLy  ";
        String name = "Regional Browser Unsupported";
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            waitForAdapterIds(scenario, 101, 102, 103, 104);
            scenario.onActivity(activity -> {
                EditText search = activity.findViewById(R.id.filterlistsSearchEditText);
                AccessibilityNodeInfo node = search.createAccessibilityNodeInfo();
                try {
                    assertTrue(node.isEditable() && node.isEnabled());
                    assertEquals(activity.getString(R.string.filter_search_hint),
                            node.getHintText().toString());
                    assertTrue(node.getActionList().contains(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT));
                } finally {
                    node.recycle();
                }
                Bundle arguments = new Bundle();
                arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query);
                assertTrue(search.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments));
            });
            waitForAdapterIds(scenario, 102);
            scenario.recreate();
            waitForAdapterIds(scenario, 102);
            waitForVisibleFilterName(scenario, name);
            scenario.onActivity(activity -> {
                EditText search = activity.findViewById(R.id.filterlistsSearchEditText);
                assertEquals(query, search.getText().toString());
                RecyclerView rows = activity.findViewById(R.id.filterlistsRecyclerView);
                RecyclerView.ViewHolder holder = rows.findViewHolderForAdapterPosition(0);
                assertNotNull(holder);
                View row = holder.itemView;
                String details = activity.getString(R.string.filter_support_domains);
                String state = activity.getString(R.string.source_status_browser_rules) + ". " + details;
                assertTrue(((TextView) row.findViewById(R.id.filterlistsItemDesc))
                        .getText().toString().contains(details));
                assertEquals(activity.getString(R.string.filterlists_source_row_description, name, state),
                        row.getContentDescription());
                assertEquals(activity.getString(R.string.filterlists_source_select_description, name),
                        row.findViewById(R.id.filterlistsItemSelectionCheckBox).getContentDescription());
                assertEquals(activity.getString(R.string.filterlists_source_toggle_description, name),
                        row.findViewById(R.id.filterlistsItemSwitch).getContentDescription());
            });
        }
    }

    @Test
    public void directorySearchTagLanguageAndDnsSafeControlsUpdateVisibleScope()
            throws Exception {
        try (ActivityScenario<HomeActivity> scenario = ActivityScenario.launch(HomeActivity.class)) {
            scenario.onActivity(activity -> activity.navigateTo(R.id.nav_discover));
            waitForAdapterIds(scenario, 101, 102, 103, 104);

            scenario.onActivity(activity -> {
                EditText search = activity.findViewById(R.id.filterlistsSearchEditText);
                assertNotNull(search);
                search.setText("regional");
            });
            waitForAdapterIds(scenario, 101, 102, 103);

            scenario.onActivity(activity -> ((EditText) activity.findViewById(
                    R.id.filterlistsSearchEditText)).setText(""));
            waitForAdapterIds(scenario, 101, 102, 103, 104);

            scenario.onActivity(activity -> clickChip(activity.findViewById(R.id.tagChipGroup),
                    "Regional"));
            waitForAdapterIds(scenario, 101, 102, 103);

            scenario.onActivity(activity -> {
                Spinner spinner = activity.findViewById(R.id.languageSpinner);
                assertNotNull(spinner);
                spinner.setSelection(1);
            });
            waitForAdapterIds(scenario, 101, 102);

            scenario.onActivity(activity -> {
                MaterialSwitch compatibleOnly =
                        activity.findViewById(R.id.filterlistsCompatibleOnlySwitch);
                assertNotNull(compatibleOnly);
                compatibleOnly.setChecked(true);
            });
            waitForAdapterIds(scenario, 101);
            waitForVisibleFilterName(scenario, "Regional Ads Safe");
            UiEvidence.capture(this.context, "discover-filtered-directory");

            scenario.onActivity(activity -> {
                EditText search = activity.findViewById(R.id.filterlistsSearchEditText);
                assertNotNull(search);
                search.setText("no such list");
            });
            waitForAdapterIds(scenario);
            scenario.onActivity(activity -> {
                View state = activity.findViewById(R.id.filterlistsStateContainer);
                assertNotNull(state);
                assertEquals(View.VISIBLE, state.getVisibility());
            });
        }
    }


    private static void clickChip(ChipGroup chipGroup, String text) {
        assertNotNull(chipGroup);
        for (int i = 0; i < chipGroup.getChildCount(); i++) {
            View child = chipGroup.getChildAt(i);
            if (child instanceof Chip && text.contentEquals(((Chip) child).getText())) {
                child.performClick();
                return;
            }
        }
        throw new AssertionError("Missing chip " + text);
    }

    private static void waitForAdapterIds(ActivityScenario<HomeActivity> scenario,
                                          Integer... expectedIds) throws Exception {
        Set<Integer> expected = new TreeSet<>(Arrays.asList(expectedIds));
        Field filtered = DiscoverFilterListsFragment.class.getDeclaredField("filtered");
        filtered.setAccessible(true);
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        Set<Integer> last = null;
        while (SystemClock.elapsedRealtime() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            AtomicReference<Set<Integer>> ids = new AtomicReference<>();
            scenario.onActivity(activity -> {
                RecyclerView recycler = activity.findViewById(R.id.filterlistsRecyclerView);
                Fragment discover = activity.getSupportFragmentManager()
                        .findFragmentById(R.id.nav_fragment_container);
                if (recycler == null || recycler.getAdapter() == null || discover == null) {
                    return;
                }
                Fragment browser = discover.getChildFragmentManager()
                        .findFragmentById(R.id.discoverBrowserContainer);
                if (!(browser instanceof DiscoverFilterListsFragment)) {
                    return;
                }
                try {
                    @SuppressWarnings("unchecked")
                    List<FilterListsDirectoryApi.ListSummary> rows =
                            (List<FilterListsDirectoryApi.ListSummary>) filtered.get(browser);
                    Set<Integer> actual = new TreeSet<>();
                    for (FilterListsDirectoryApi.ListSummary row : rows) actual.add(row.id);
                    assertEquals("Adapter must expose every filtered identity exactly once",
                            actual.size(), recycler.getAdapter().getItemCount());
                    ids.set(actual);
                } catch (IllegalAccessException exception) {
                    throw new AssertionError(exception);
                }
            });
            last = ids.get();
            if (expected.equals(last)) {
                return;
            }
            SystemClock.sleep(100);
        }
        assertEquals("Timed out waiting for FilterLists row identities", expected, last);
    }

    private static void drainDiskIo() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AppExecutors.getInstance().diskIO().execute(latch::countDown);
        assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    private static void waitForVisibleFilterName(ActivityScenario<HomeActivity> scenario,
                                                 String expectedName) {
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (SystemClock.elapsedRealtime() < deadline) {
            AtomicReference<Boolean> visible = new AtomicReference<>(false);
            scenario.onActivity(activity -> {
                RecyclerView recycler = activity.findViewById(R.id.filterlistsRecyclerView);
                if (recycler == null) return;
                RecyclerView.ViewHolder holder = recycler.findViewHolderForAdapterPosition(0);
                if (holder == null) return;
                TextView name = holder.itemView.findViewById(R.id.filterlistsItemName);
                Rect bounds = new Rect();
                visible.set(name != null && expectedName.contentEquals(name.getText())
                        && name.isShown() && name.getGlobalVisibleRect(bounds)
                        && bounds.width() > 0 && bounds.height() > 0);
            });
            if (visible.get()) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError("Filtered directory row must be visibly rendered: " + expectedName);
    }
}
