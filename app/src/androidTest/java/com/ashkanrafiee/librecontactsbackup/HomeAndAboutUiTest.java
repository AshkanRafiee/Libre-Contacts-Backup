package com.ashkanrafiee.librecontactsbackup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inspector.WindowInspector;
import android.widget.Button;
import android.widget.Switch;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@RunWith(AndroidJUnit4.class)
public class HomeAndAboutUiTest {

    @Test public void home_dock_keeps_two_labeled_actions_outside_the_scroll_view()
            throws InterruptedException {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            awaitLayout(scenario, R.id.dashboard_action_dock);
            scenario.onActivity(activity -> {
                ScrollView scroll = activity.findViewById(R.id.dashboard_scroll);
                ViewGroup dock = activity.findViewById(R.id.dashboard_action_dock);
                assertNotNull(scroll);
                assertNotNull(dock);
                assertSame("the dock should be a sibling of the scrolling content",
                        scroll.getParent(), dock.getParent());
                assertTrue("the dock should sit below the scrolling content",
                        scroll.getBottom() <= dock.getTop());
                assertFalse(scroll.isVerticalScrollBarEnabled());
                assertFalse(scroll.isHorizontalScrollBarEnabled());
                assertEquals(2, dock.getChildCount());

                Button display = assertDockButton(activity, dock, R.id.dashboard_display,
                        R.string.display_menu);
                Button about = assertDockButton(activity, dock, R.id.dashboard_about,
                        R.string.footer_about);
                assertTrue("equal widths may differ by one pixel after rounding",
                        Math.abs(display.getWidth() - about.getWidth()) <= 1);
                assertEquals(display.getHeight(), about.getHeight());

                int minTouchSize = Math.round(48 * activity.getResources().getDisplayMetrics().density);
                assertTrue("the dock should have at least a 48dp touch target",
                        display.getHeight() >= minTouchSize && display.getWidth() >= minTouchSize
                                && about.getWidth() >= minTouchSize);
                if (activity.getResources().getConfiguration().fontScale == 1f) {
                    int actionHeight = activity.findViewById(R.id.dashboard_backup).getHeight();
                    for (int id : new int[]{R.id.dashboard_restore, R.id.dashboard_csv, R.id.dashboard_vcf}) {
                        assertEquals(activity.getResources().getResourceEntryName(id),
                                actionHeight, activity.findViewById(id).getHeight());
                    }
                }

                // Re-layout the dashboard in a shorter window and exercise the overflow.
                View root = (View) scroll.getParent();
                int shortHeight = Math.min(root.getHeight(), 6 * minTouchSize);
                root.measure(View.MeasureSpec.makeMeasureSpec(root.getWidth(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(shortHeight, View.MeasureSpec.EXACTLY));
                root.layout(root.getLeft(), root.getTop(), root.getRight(), root.getTop() + shortHeight);
                assertTrue(scroll.canScrollVertically(1));
                int dockTop = dock.getTop();
                scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
                assertEquals(dockTop, dock.getTop());
                assertFalse(scroll.canScrollVertically(1));
                assertTrue(activity.findViewById(R.id.dashboard_restore).getGlobalVisibleRect(new Rect()));
            });
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void display_opens_theme_and_language_settings() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity ->
                    assertTrue(activity.findViewById(R.id.dashboard_display).performClick()));
            scenario.onActivity(activity -> {
                assertDialogText(activity, activity.getString(R.string.display_theme));
                assertDialogText(activity, activity.getString(R.string.display_language));
                assertTrue(assertDialogText(activity, activity.getString(R.string.action_cancel))
                        .performClick());
            });
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void notification_choices_require_confirmation_only_for_alerts() {
        String[] keys = {NotificationSettings.SUCCESS, NotificationSettings.WARNING, NotificationSettings.ERROR};
        int[] titles = {R.string.notifications_success, R.string.notifications_warning, R.string.notifications_error};
        int[] details = {R.string.notifications_success_detail, R.string.notifications_warning_detail, R.string.notifications_error_detail};
        android.content.Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.SharedPreferences prefs = BackupManager.prefs(context);
        java.util.Map<String, ?> original = prefs.getAll();
        for (String key : keys) prefs.edit().remove(key).apply();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> a.findViewById(R.id.dashboard_notifications).performClick());
            for (int i = 0; i < keys.length; i++) {
                String key = keys[i];
                int title = titles[i], detail = details[i];
                scenario.onActivity(a -> {
                    assertTrue(NotificationSettings.enabled(a, key));
                    Switch toggle = (Switch) assertDialogText(a, a.getString(title) + "\n" + a.getString(detail));
                    assertTrue(toggle.isChecked());
                    toggle.performClick();
                });
                if (i > 0) {
                    scenario.onActivity(a -> {
                        assertTrue(NotificationSettings.enabled(a, key));
                        assertDialogText(a, a.getString(R.string.notifications_keep)).performClick();
                    });
                    scenario.onActivity(a -> {
                        assertTrue(NotificationSettings.enabled(a, key));
                        Switch toggle = (Switch) assertDialogText(a, a.getString(title) + "\n" + a.getString(detail));
                        assertTrue(toggle.isChecked());
                        toggle.performClick();
                    });
                    scenario.onActivity(a -> assertDialogText(a, a.getString(R.string.notifications_disable)).performClick());
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                }
                assertFalse(key, NotificationSettings.enabled(context, key));
            }
        } finally {
            android.content.SharedPreferences.Editor restore = prefs.edit();
            for (String key : keys) {
                if (original.containsKey(key)) restore.putBoolean(key, (boolean) original.get(key));
                else restore.remove(key);
            }
            assertTrue(restore.commit());
        }
    }

    @Test public void about_opens_the_about_screen() {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            Instrumentation.ActivityMonitor monitor =
                    instrumentation.addMonitor(AboutActivity.class.getName(), null, false);
            try {
                scenario.onActivity(activity ->
                        assertTrue(activity.findViewById(R.id.dashboard_about).performClick()));
                Activity about = monitor.waitForActivityWithTimeout(5000);
                assertNotNull("About did not open its screen", about);
                instrumentation.runOnMainSync(() -> {
                    try {
                        assertNotNull(about.findViewById(R.id.about_hero));
                    } finally {
                        about.finish();
                    }
                });
            } finally {
                instrumentation.removeMonitor(monitor);
            }
        }
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void about_hero_opens_the_packaged_release_notes() {
        try (ActivityScenario<AboutActivity> scenario = ActivityScenario.launch(AboutActivity.class)) {
            scenario.onActivity(activity -> {
                View hero = activity.findViewById(R.id.about_hero);
                assertNotNull(hero);
                assertTrue(hero.isShown());
                assertTrue(hero.performClick());
            });
            scenario.onActivity(activity -> {
                String notes;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        activity.getResources().openRawResource(R.raw.release_notes), StandardCharsets.UTF_8))) {
                    notes = reader.lines().collect(Collectors.joining("\n")).trim();
                } catch (IOException e) {
                    throw new AssertionError("Could not read the packaged release notes", e);
                }
                assertFalse("the packaged release notes should have content", notes.isEmpty());
                assertDialogText(activity, notes);
                assertTrue(assertDialogText(activity, activity.getString(android.R.string.ok))
                        .performClick());
            });
        }
    }

    @Test public void about_can_scroll_to_the_final_report_action_without_scrollbars()
            throws InterruptedException {
        try (ActivityScenario<AboutActivity> scenario = ActivityScenario.launch(AboutActivity.class)) {
            awaitLayout(scenario, R.id.about_scroll);
            scenario.onActivity(activity -> {
                ScrollView scroll = activity.findViewById(R.id.about_scroll);
                ViewGroup body = (ViewGroup) scroll.getChildAt(0);
                View report = scroll.findViewById(R.id.about_report_issue);
                assertNotNull(report);
                assertSame(body, report.getParent());
                assertTrue(report.isShown());
                assertTrue(report.isClickable());
                assertNotNull(findText(report, activity.getString(R.string.about_report_issue_label)));
                for (int i = body.indexOfChild(report) + 1; i < body.getChildCount(); i++) {
                    assertFalse("Report a problem should be the last action", body.getChildAt(i).isClickable());
                }
                assertFalse(scroll.isVerticalScrollBarEnabled());
                assertFalse(scroll.isHorizontalScrollBarEnabled());

                // Force a short viewport without relying on the test device's display size.
                int shortHeight = Math.min(scroll.getHeight(),
                        Math.round(160 * activity.getResources().getDisplayMetrics().density));
                scroll.measure(View.MeasureSpec.makeMeasureSpec(scroll.getWidth(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(shortHeight, View.MeasureSpec.EXACTLY));
                scroll.layout(scroll.getLeft(), scroll.getTop(), scroll.getRight(), scroll.getTop() + shortHeight);
                scroll.scrollTo(0, 0);
                assertTrue("short windows must allow reaching hidden content", scroll.canScrollVertically(1));
                scroll.scrollTo(0, body.getHeight());
                assertFalse("the scroll should reach the bottom", scroll.canScrollVertically(1));
                Rect visibleBounds = new Rect();
                assertTrue("the report action must be reachable", report.getGlobalVisibleRect(visibleBounds));
                assertEquals(report.getHeight(), visibleBounds.height());
            });
        }
    }

    private static <A extends Activity> void awaitLayout(ActivityScenario<A> scenario, int id)
            throws InterruptedException {
        CountDownLatch laidOut = new CountDownLatch(1);
        scenario.onActivity(activity -> {
            View view = activity.findViewById(id);
            assertNotNull(view);
            if (view.isLaidOut()) {
                laidOut.countDown();
            } else {
                view.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> laidOut.countDown());
            }
        });
        assertTrue("The screen did not lay out", laidOut.await(5, TimeUnit.SECONDS));
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    public void report_prompts_for_diagnostics_consent_and_can_be_canceled() {
        try (ActivityScenario<AboutActivity> scenario = ActivityScenario.launch(AboutActivity.class)) {
            scenario.onActivity(activity ->
                    assertTrue(activity.findViewById(R.id.about_report_issue).performClick()));
            scenario.onActivity(activity -> {
                assertDialogText(activity, activity.getString(R.string.report_issue_consent_message));
                assertDialogText(activity, activity.getString(R.string.report_issue_with_diagnostics));
                assertDialogText(activity, activity.getString(R.string.report_issue_without_diagnostics));
                assertTrue(assertDialogText(activity, activity.getString(R.string.action_cancel))
                        .performClick());
            });
        }
    }

    private static Button assertDockButton(Activity activity, ViewGroup dock, int id, int label) {
        Button button = dock.findViewById(id);
        assertNotNull(button);
        assertSame(dock, button.getParent());
        assertEquals(activity.getString(label), button.getText().toString());
        assertTrue("the button should show an icon with its label",
                Arrays.stream(button.getCompoundDrawablesRelative()).anyMatch(Objects::nonNull));
        assertTrue(button.isShown());
        Rect visibleBounds = new Rect();
        assertTrue(button.getGlobalVisibleRect(visibleBounds));
        assertEquals(button.getWidth(), visibleBounds.width());
        assertEquals(button.getHeight(), visibleBounds.height());
        int inset = Math.round(8 * activity.getResources().getDisplayMetrics().density);
        assertTrue(button.getPaddingTop() >= inset && button.getPaddingBottom() >= inset);
        assertTrue("icon and label must fit without clipping", button.getHeight() >=
                button.getCompoundPaddingTop() + button.getLayout().getHeight() + button.getCompoundPaddingBottom());
        assertTrue(button.isImportantForAccessibility());
        AccessibilityNodeInfo node = button.createAccessibilityNodeInfo();
        assertTrue(node.isEnabled());
        assertTrue(node.isClickable());
        assertTrue(node.isFocusable());
        assertEquals(Button.class.getName(), node.getClassName().toString());
        CharSequence spokenLabel = node.getContentDescription();
        assertEquals(activity.getString(label),
                (spokenLabel == null ? node.getText() : spokenLabel).toString());
        return button;
    }

    private static TextView assertDialogText(Activity activity, String text) {
        View activityDecor = activity.getWindow().getDecorView();
        for (View window : WindowInspector.getGlobalWindowViews()) {
            if (window == activityDecor || !window.isShown()) continue;
            TextView match = findText(window, text);
            if (match != null) return match;
        }
        fail("No open dialog contains: " + text);
        return null;
    }

    static TextView findText(View root, String text) {
        ArrayList<View> matches = new ArrayList<>();
        root.findViewsWithText(matches, text, View.FIND_VIEWS_WITH_TEXT);
        for (View match : matches) {
            if (match instanceof TextView && text.contentEquals(((TextView) match).getText())) {
                return (TextView) match;
            }
        }
        return null;
    }
}
