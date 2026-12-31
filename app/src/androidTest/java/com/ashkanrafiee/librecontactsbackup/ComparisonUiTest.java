package com.ashkanrafiee.librecontactsbackup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.database.DataSetObserver;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.SearchView;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Status;
import com.ashkanrafiee.librecontactsbackup.ComparisonDialog.Source;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class ComparisonUiTest {
    @Test public void removingUndatedSourceRestoresChronologyAndTiesKeepSelectionOrder() {
        Source unknown = new Source(Uri.parse("content://test/unknown"), false);
        Source newer = new Source(Uri.parse("content://test/newer"), false);
        Source older = new Source(Uri.parse("content://test/older"), false);
        Source tied = new Source(Uri.parse("content://test/tied"), false);
        older.date = tied.date = Instant.EPOCH;
        newer.date = Instant.EPOCH.plusSeconds(60);
        List<Source> files = new ArrayList<>(Arrays.asList(unknown, newer, older, tied));
        ComparisonDialog.sortSources(files);
        assertEquals(unknown, files.get(0));
        files.remove(unknown);
        ComparisonDialog.sortSources(files);
        assertEquals(Arrays.asList(older, tied, newer), files);
    }

    @Test public void resultsFilterMissingAndAddedWithoutMixingSources() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            Source older = new Source(Uri.parse("content://test/old"), false);
            Source newer = new Source(Uri.parse("content://test/new"), false);
            older.data = new AndroidContactsSnapshot();
            newer.data = new AndroidContactsSnapshot();
            older.data.addContact(new AndroidContactSnapshot(1, "Alice"));
            newer.data.addContact(new AndroidContactSnapshot(1, "Bob"));
            scenario.onActivity(a -> new ComparisonResults(a, a.comparison, older, newer).show(Status.MISSING, ""));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a -> {
                View root = dialogRoot(a);
                ListView list = find(root, ListView.class);
                assertEquals(1, list.getCount());
                assertEquals("Alice", ((TextView)list.getAdapter().getView(0, null, list)).getText().toString());
                assertTrue(root.findViewWithTag(Status.MISSING).isSelected());
                root.findViewWithTag(Status.ADDED).performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a -> {
                View root = dialogRoot(a);
                ListView list = find(root, ListView.class);
                assertEquals("Bob", ((TextView)list.getAdapter().getView(0, null, list)).getText().toString());
                assertTrue(root.findViewWithTag(Status.ADDED).isSelected());
                find(root, SearchView.class).setQuery("Alice", false);
                assertEquals(0, list.getCount());
                assertFalse(root.findViewById(android.R.id.button1).isEnabled());
            });
        }
    }

    @Test public void rotateAndCancelFileSelectionKeepsComparisonAvailable() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> a.findViewById(R.id.dashboard_compare).performClick());
            scenario.recreate();
            scenario.onActivity(a -> {
                assertTrue(a.comparison.result(40, null));
                assertTrue(a.comparison.result(41, null));
                assertTrue(dialogRoot(a).isShown());
            });
        }
    }

    @Test public void dashboard_opens_comparison_with_file_and_phone_actions() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> {
                TextView compare = a.findViewById(R.id.dashboard_compare);
                assertEquals(a.getString(R.string.compare_backups), compare.getText().toString());
                assertTrue(compare.performClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a -> {
                View dialog = dialogRoot(a);
                for (int id : new int[]{R.string.compare_add, R.string.compare_phone}) {
                    ArrayList<View> matches = new ArrayList<>();
                    dialog.findViewsWithText(matches, a.getString(id), View.FIND_VIEWS_WITH_TEXT);
                    assertTrue(a.getString(id), matches.stream().anyMatch(View::isShown));
                }
            });
        }
    }

    @Test public void picker_keeps_selections_across_name_and_phone_searches() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            AndroidContactsSnapshot snapshot = showPicker(scenario);
            scenario.onActivity(a -> {
                View dialog = dialogRoot(a);
                SearchView search = find(dialog, SearchView.class);
                ListView list = find(dialog, ListView.class);
                CheckBox all = find(dialog, CheckBox.class);
                TextView confirm = dialog.findViewById(android.R.id.button1);
                assertFalse(confirm.isEnabled());
                search.setQuery("bOB", false);
                assertEquals(1, list.getCount());
                View row = list.getAdapter().getView(0, null, list);
                assertTrue(list.performItemClick(row, 0, list.getItemIdAtPosition(0)));
                assertTrue(all.isChecked());
                search.setQuery("5550100", false);
                assertEquals(1, list.getCount());
                assertFalse(all.isChecked());
                all.performClick();
                search.setQuery("no match", false);
                assertEquals(0, list.getCount());
                assertFalse(all.isEnabled());
                assertTrue(confirm.isEnabled());
                assertEquals(a.getString(R.string.picker_confirm, 2), confirm.getText().toString());
                confirm.performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(Arrays.asList(snapshot.contacts.get(0), snapshot.contacts.get(1)), result.get());
        }
    }

    @Test public void picker_cancel_discards_selection() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            showPicker(scenario);
            scenario.onActivity(a -> {
                View dialog = dialogRoot(a);
                find(dialog, CheckBox.class).performClick();
                assertTrue(dialog.findViewById(android.R.id.button1).isEnabled());
                assertTrue(dialog.findViewById(android.R.id.button2).performClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertNull(result.get());
        }
    }

    private final AtomicReference<List<AndroidContactSnapshot>> result = new AtomicReference<>();

    private AndroidContactsSnapshot showPicker(ActivityScenario<MainActivity> scenario)
            throws InterruptedException {
        AndroidContactsSnapshot snapshot = new AndroidContactsSnapshot();
        AndroidContactSnapshot ada = new AndroidContactSnapshot(1, "Ada");
        RawContactSnapshot raw = new RawContactSnapshot(1);
        DataRowSnapshot phone = new DataRowSnapshot(Phone.CONTENT_ITEM_TYPE);
        phone.data1 = "+1 (202) 555-0100";
        raw.dataRows.add(phone);
        ada.addRawContact(raw);
        snapshot.addContact(ada);
        snapshot.addContact(new AndroidContactSnapshot(2, "Bob"));
        snapshot.addContact(new AndroidContactSnapshot(3, "Cara"));
        CountDownLatch loaded = new CountDownLatch(1);
        scenario.onActivity(a -> ContactPicker.show(a, snapshot, result::set));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(a -> {
            ListView list = find(dialogRoot(a), ListView.class);
            if (list.getCount() == snapshot.contacts.size()) loaded.countDown();
            else list.getAdapter().registerDataSetObserver(new DataSetObserver() {
                @Override public void onChanged() { loaded.countDown(); }
            });
        });
        assertTrue("Picker did not load", loaded.await(5, TimeUnit.SECONDS));
        return snapshot;
    }

    private static View dialogRoot(MainActivity activity) {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            if (root != activity.getWindow().getDecorView() && root.isShown()) return root;
        }
        throw new AssertionError("Missing dialog");
    }

    private static <T extends View> T find(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = find(group.getChildAt(i), type);
                if (child != null) return child;
            }
        }
        return null;
    }
}
