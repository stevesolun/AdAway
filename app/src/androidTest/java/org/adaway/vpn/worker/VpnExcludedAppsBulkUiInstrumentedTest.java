package org.adaway.vpn.worker;

import static android.content.pm.ApplicationInfo.FLAG_SYSTEM;
import static org.adaway.model.adblocking.AdBlockMethod.VPN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.accessibilityservice.AccessibilityService;
import android.annotation.SuppressLint;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;
import androidx.appcompat.widget.Toolbar;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.platform.view.inspector.WindowInspectorCompat;

import org.adaway.R;
import org.adaway.helper.PreferenceHelper;
import org.adaway.ui.prefs.exclusion.PrefsVpnExcludedAppsActivity;
import org.adaway.util.Constants;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** Requires a second installed user fixture named by adawaySecondExclusionFixture. No tunnel. */
@RunWith(AndroidJUnit4.class)
public class VpnExcludedAppsBulkUiInstrumentedTest {
    private static final String ABSENT = "org.adaway.fixture.not_visible";
    private static final long TIMEOUT_MS = 10_000;

    @Test
    public void selectAllExcludesVisibleAppsAndPreservesHiddenEntriesOnReopen() {
        exerciseBulkAction(true);
    }

    @Test
    public void deselectAllIncludesVisibleAppsAndPreservesHiddenEntriesOnReopen() {
        exerciseBulkAction(false);
    }

    @SuppressLint("QueryPermissionsNeeded")
    private void exerciseBulkAction(boolean select) {
        String second = InstrumentationRegistry.getArguments().getString("adawaySecondExclusionFixture");
        assumeTrue("Install a second visible user fixture and pass -e adawaySecondExclusionFixture PACKAGE",
                second != null && !second.isEmpty());
        Context context = ApplicationProvider.getApplicationContext();
        String first = InstrumentationRegistry.getInstrumentation().getContext().getPackageName();
        Set<String> visible = new HashSet<>();
        boolean foundSystemPackage = false;
        for (ApplicationInfo app : context.getPackageManager().getInstalledApplications(0)) {
            assertFalse("The unavailable fixture name must not be visible to AdAway",
                    ABSENT.equals(app.packageName));
            if ((app.flags & FLAG_SYSTEM) != 0) {
                foundSystemPackage |= "android".equals(app.packageName);
            } else if (!context.getPackageName().equals(app.packageName)) {
                visible.add(app.packageName);
            }
        }
        assertTrue("Missing system package for hidden-entry check", foundSystemPackage);
        assertFalse("Need two distinct fixture packages", first.equals(second));
        assertTrue("Expected selectable fixture: " + first, visible.contains(first));
        assertTrue("Expected selectable fixture: " + second, visible.contains(second));

        Set<String> hidden = new HashSet<>(Arrays.asList(context.getPackageName(), "android", ABSENT));
        Set<String> initiallyChecked = new HashSet<>(visible);
        if (select) {
            initiallyChecked.remove(first);
            initiallyChecked.remove(second);
        }
        Set<String> finallyChecked = select ? visible : Collections.emptySet();
        Set<String> seed = new HashSet<>(hidden);
        seed.addAll(initiallyChecked);
        Set<String> expectedSaved = new HashSet<>(hidden);
        expectedSaved.addAll(finallyChecked);

        SharedPreferences prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE);
        String method = context.getString(R.string.pref_ad_block_method_key);
        String system = context.getString(R.string.pref_vpn_excluded_system_apps_key);
        String user = context.getString(R.string.pref_vpn_excluded_user_apps_key);
        SharedPreferences.Editor restore = prefs.edit().remove(method).remove(system).remove(user);
        if (prefs.contains(method)) restore.putInt(method, prefs.getInt(method, 0));
        if (prefs.contains(system)) restore.putString(system, prefs.getString(system, null));
        if (prefs.contains(user)) restore.putStringSet(user,
                new HashSet<>(PreferenceHelper.getVpnExcludedApps(context)));
        try {
            assertTrue(prefs.edit().putInt(method, VPN.toCode()).putString(system, "none")
                    .putStringSet(user, seed).commit());
            PrefsVpnExcludedAppsActivity[] previous = new PrefsVpnExcludedAppsActivity[1];
            withPicker(context, picker -> {
                assertSwitches(picker, visible, initiallyChecked);
                clickBulkAction(picker, select);
                assertEquals("Saved exclusions immediately after the menu action", expectedSaved,
                        prefs.getStringSet(user, null));
                assertSwitches(picker, visible, finallyChecked);
                picker.onActivity(activity -> previous[0] = activity);
            });
            withPicker(context, reopened -> {
                reopened.onActivity(activity -> assertNotSame("Must reopen a fresh picker", previous[0], activity));
                assertSwitches(reopened, visible, finallyChecked);
                assertEquals("Saved exclusions after reopen", expectedSaved, prefs.getStringSet(user, null));
                Set<String> disallowed = new HashSet<>();
                VpnBuilder.excludeApplicationsFromVpn(context, disallowed::add);
                assertEquals("Builder disallow calls (not UID traffic)", finallyChecked, disallowed);
            });
        } finally {
            assertTrue("Could not restore picker preferences", restore.commit());
        }
    }

    private static void withPicker(Context context,
            Consumer<ActivityScenario<PrefsVpnExcludedAppsActivity>> checks) {
        try (ActivityScenario<PrefsVpnExcludedAppsActivity> picker =
                     ActivityScenario.launchActivityForResult(
                             new Intent(context, PrefsVpnExcludedAppsActivity.class))) {
            try {
                checks.accept(picker);
            } catch (AssertionError | RuntimeException failure) {
                // An unsuccessful label lookup can leave the popup above the picker.
                try {
                    boolean[] overflow = new boolean[1];
                    picker.onActivity(activity -> {
                        Toolbar bar = activity.findViewById(androidx.appcompat.R.id.action_bar);
                        overflow[0] = bar != null && bar.isOverflowMenuShowing();
                    });
                    if (overflow[0]) pressBack();
                    leavePickerWithBack(picker);
                } catch (AssertionError | RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
            leavePickerWithBack(picker);
        }
    }

    private static void pressBack() {
        assertTrue("System Back was not dispatched", InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
    }

    private static void leavePickerWithBack(ActivityScenario<PrefsVpnExcludedAppsActivity> picker) {
        awaitFocusedPicker(picker);
        pressBack();
        // Closing an unfinished child makes ActivityScenario launch an EmptyActivity during Back.
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        while (picker.getState() != Lifecycle.State.DESTROYED
                && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50);
        assertFalse("System Back left the focused child picker RESUMED",
                picker.getState() == Lifecycle.State.RESUMED);
        assertEquals("System Back did not finish the child picker",
                Lifecycle.State.DESTROYED, picker.getState());
    }

    static void awaitFocusedPicker(ActivityScenario<PrefsVpnExcludedAppsActivity> picker) {
        boolean[] state = new boolean[4];
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        do {
            if (picker.getState() == Lifecycle.State.RESUMED) {
                picker.onActivity(activity -> {
                    Toolbar bar = activity.findViewById(androidx.appcompat.R.id.action_bar);
                    WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(bar);
                    state[0] = activity.hasWindowFocus();
                    state[1] = bar.isOverflowMenuShowing();
                    state[2] = bar.isOverflowMenuShowPending();
                    state[3] = insets == null || insets.isVisible(WindowInsetsCompat.Type.ime());
                });
                if (state[0] && !state[1] && !state[2] && !state[3]) return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Picker not ready: lifecycle=" + picker.getState() + " focus=" + state[0]
                + " overflow=" + state[1] + " pending=" + state[2] + " IME visible/unknown=" + state[3]);
    }

    static void clickBulkAction(ActivityScenario<PrefsVpnExcludedAppsActivity> picker, boolean select) {
        UiAutomation automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        awaitFocusedPicker(picker);
        String[] menuLabel = new String[1];
        picker.onActivity(activity -> {
            Toolbar bar = activity.findViewById(androidx.appcompat.R.id.action_bar);
            assertNotNull("Missing picker toolbar", bar);
            MenuItem item = bar.getMenu().findItem(select ? R.id.select_all : R.id.deselect_all);
            assertNotNull("Bulk action missing from menu", item);
            assertTrue("Bulk action unavailable", item.isVisible() && item.isEnabled());
            menuLabel[0] = activity.getString(select
                    ? R.string.pref_vpn_exclude_user_apps_select_all
                    : R.string.pref_vpn_exclude_user_apps_deselect_all);
            assertEquals(menuLabel[0], item.getTitle().toString());
            assertTrue("Could not open the displayed overflow menu", bar.showOverflowMenu());
        });
        // The popup gets focus before its enter animation finishes. During that
        // interval an input event at the final row position can dismiss it instead.
        awaitOverflowLabel(picker, menuLabel[0]);
        try {
            automation.waitForIdle(350, TIMEOUT_MS);
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw new AssertionError("Picker overflow did not settle", timeout);
        }
        Rect target = awaitOverflowLabel(picker, menuLabel[0]);
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    target.centerX(), target.centerY(), 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                assertTrue("Could not tap " + menuLabel[0], automation.injectInputEvent(event, true));
            } finally {
                event.recycle();
            }
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        // ListView can post the click after touch-up. Wait for dismissal, never repeat the tap.
        awaitFocusedPicker(picker);
    }

    private static Rect awaitOverflowLabel(ActivityScenario<PrefsVpnExcludedAppsActivity> picker,
                                           String label) {
        Rect target = new Rect();
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        do {
            picker.onActivity(activity -> {
                Toolbar bar = activity.findViewById(androidx.appcompat.R.id.action_bar);
                if (!bar.isOverflowMenuShowing()) return;
                // The popup is a separate window and need not be the active accessibility root.
                try {
                    for (View root : WindowInspectorCompat.getGlobalWindowViews()) {
                        if (root == bar.getRootView() || !root.hasWindowFocus()) continue;
                        ArrayList<View> matches = new ArrayList<>();
                        root.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
                        for (View match : matches) {
                            Rect bounds = new Rect();
                            if (!(match instanceof TextView text) || !label.contentEquals(text.getText())
                                    || !text.isEnabled() || !text.isShown()
                                    || !text.getGlobalVisibleRect(bounds)) continue;
                            int[] origin = new int[2];
                            root.getLocationOnScreen(origin);
                            target.set(bounds);
                            target.offset(origin[0], origin[1]);
                            return;
                        }
                    }
                } catch (WindowInspectorCompat.ViewRetrievalException e) {
                    throw new AssertionError("Could not inspect picker overflow", e);
                }
            });
            if (!target.isEmpty()) return target;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("No visible enabled picker overflow label: " + label);
    }

    static void assertSwitches(ActivityScenario<PrefsVpnExcludedAppsActivity> picker,
                                       Set<String> visible, Set<String> checked) {
        int[] start = new int[1];
        picker.onActivity(activity -> {
            RecyclerView rows = activity.findViewById(R.id.vpn_excluded_app_list);
            assertEquals("Selectable row count", visible.size(), rows.getAdapter().getItemCount());
            // Inspect currently displayed switches before scrolling can recycle any stale ones.
            LinearLayoutManager layout = (LinearLayoutManager) rows.getLayoutManager();
            start[0] = Math.max(0, layout.findFirstCompletelyVisibleItemPosition());
        });
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < visible.size(); i++) {
            int position = (start[0] + i) % visible.size();
            String[] observed = new String[1];
            long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
            do {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                picker.onActivity(activity -> {
                    RecyclerView rows = activity.findViewById(R.id.vpn_excluded_app_list);
                    if (rows.hasPendingAdapterUpdates() || rows.isAnimating()) return;
                    RecyclerView.ViewHolder holder = rows.findViewHolderForAdapterPosition(position);
                    SwitchCompat toggle = holder == null ? null : holder.itemView.findViewById(R.id.excludedSwitch);
                    if (toggle == null || !toggle.isShown() || !toggle.getGlobalVisibleRect(new Rect())) {
                        rows.scrollToPosition(position);
                        return;
                    }
                    TextView label = holder.itemView.findViewById(R.id.packageTextView);
                    String pkg = label.getText().toString();
                    assertEquals("Rendered switch for " + pkg, checked.contains(pkg), toggle.isChecked());
                    observed[0] = pkg;
                });
                if (observed[0] == null) SystemClock.sleep(50);
            } while (observed[0] == null && SystemClock.uptimeMillis() < deadline);
            assertNotNull("No visible switch at position " + position, observed[0]);
            assertTrue("Duplicate package row: " + observed[0], seen.add(observed[0]));
        }
        assertEquals("Only visible non-system packages other than AdAway have switches", visible, seen);
    }
}
