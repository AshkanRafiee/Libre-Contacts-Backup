package com.ashkanrafiee.librecontactsbackup;

import android.app.AlertDialog;
import android.view.*;
import android.widget.*;

import com.ashkanrafiee.librecontactsbackup.ComparisonDialog.Source;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Entry;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Status;

import java.util.*;

/** Build search keys off the main thread. Only visible rows get views. */
final class ComparisonResults extends BaseAdapter {
    private final MainActivity a;
    private final ComparisonDialog parent;
    private final Source older, newer;
    private final List<Entry> changes;
    private final List<Entry> shown = new ArrayList<>();
    private final Map<AndroidContactSnapshot, ContactPicker.Entry> labels = new HashMap<>();
    private final String[] categories;
    private Status category = Status.MISSING;
    private Button select;
    private AlertDialog dialog;

    ComparisonResults(MainActivity a, ComparisonDialog parent, Source older, Source newer) {
        this.a = a;
        this.parent = parent;
        this.older = older;
        this.newer = newer;
        changes = ContactComparison.compare(older.data, newer.data);
        String unnamed = a.getString(R.string.picker_unnamed);
        int[] counts = new int[Status.values().length];
        for (Entry e : changes) {
            counts[e.status.ordinal()]++;
            if (e.before != null) labels.put(e.before, new ContactPicker.Entry(e.before, unnamed));
            if (e.after != null) labels.put(e.after, new ContactPicker.Entry(e.after, unnamed));
        }
        categories = a.getResources().getStringArray(R.array.compare_categories);
        for (int i = 0; i < counts.length; i++) {
            categories[i] = a.getString(R.string.compare_status, categories[i], counts[i]);
        }
    }

    void show(Status initial, String query) {
        category = initial;
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(a.dp(12), a.dp(8), a.dp(12), 0);
        body.addView(a.label(a.getString(R.string.compare_interval, older.title(a), newer.title(a)), 13, a.muted));
        Spinner filter = new Spinner(a);
        ArrayAdapter<String> choices = new ArrayAdapter<>(a, android.R.layout.simple_spinner_item, categories);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        filter.setAdapter(choices);
        filter.setSelection(initial.ordinal());
        body.addView(filter, new LinearLayout.LayoutParams(-1, a.dp(48)));
        SearchView search = new SearchView(a);
        search.setIconifiedByDefault(false);
        search.setQueryHint(a.getString(R.string.picker_search));
        search.setQuery(query, false);
        body.addView(search);
        TextView empty = a.label(a.getString(R.string.compare_empty), 14, a.muted);
        empty.setGravity(Gravity.CENTER);
        body.addView(empty, new LinearLayout.LayoutParams(-1, a.dp(80), 1));
        ListView list = new ListView(a);
        list.setEmptyView(empty);
        list.setAdapter(this);
        list.setOnItemClickListener((p, v, i, id) -> details(getItem(i)));
        body.addView(list, new LinearLayout.LayoutParams(-1, a.dp(400), 1));
        dialog = new AlertDialog.Builder(a).setView(body).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.compare_select, null).show();
        a.track(dialog);
        dialog.setOnDismissListener(d -> parent.clearResults());
        select = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        select.setOnClickListener(v -> pick());
        filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                category = Status.values()[i];
                update(search.getQuery().toString());
                list.setSelection(0);
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        search.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            public boolean onQueryTextChange(String query) { update(query); return true; }
            public boolean onQueryTextSubmit(String query) { search.clearFocus(); return true; }
        });
        update(query);
    }

    private void update(String query) {
        parent.remember(category, query);
        String text = query.trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Entry e : changes) {
            if (e.status == category && (text.isEmpty() || matches(e.before, text) || matches(e.after, text))) shown.add(e);
        }
        select.setEnabled(!shown.isEmpty() && category != Status.UNCHANGED && (category != Status.ADDED || newer.uri != null));
        notifyDataSetChanged();
    }

    private boolean matches(AndroidContactSnapshot contact, String text) {
        return contact != null && labels.get(contact).search.contains(text);
    }

    @Override public int getCount() { return shown.size(); }
    @Override public Entry getItem(int position) { return shown.get(position); }
    @Override public long getItemId(int position) { return position; }
    @Override public View getView(int position, View recycled, ViewGroup parent) {
        TextView row = recycled == null ? a.label("", 16, a.resColor(R.color.text_primary)) : (TextView) recycled;
        row.setPadding(a.dp(8), a.dp(12), a.dp(8), a.dp(12));
        row.setMinimumHeight(a.dp(52));
        row.setMaxLines(3);
        Entry e = getItem(position);
        row.setText(labels.get(e.before == null ? e.after : e.before).label);
        return row;
    }

    private void details(Entry e) {
        if (e.status == Status.REVIEW) {
            parent.work(() -> {
                List<AndroidContactSnapshot> candidates = ContactComparison.candidates(e.before, newer.data);
                String[] titles = new String[candidates.size()];
                for (int i = 0; i < titles.length; i++) {
                    AndroidContactSnapshot candidate = candidates.get(i);
                    titles[i] = new ContactPicker.Entry(candidate, a.getString(R.string.picker_unnamed)).label;
                }
                return () -> a.track(new AlertDialog.Builder(a).setTitle(R.string.compare_review)
                        .setItems(titles, (d, i) -> review(e.before, candidates.get(i)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.compare_copy, (d, w) -> restore(older, Collections.singletonList(e.before))).show());
            });
            return;
        }
        StringBuilder text = new StringBuilder();
        if (e.before != null) section(text, R.string.compare_before, e.before, e.removed);
        if (e.after != null) section(text, R.string.compare_after, e.after, e.added);
        AlertDialog.Builder dialog = new AlertDialog.Builder(a).setMessage(text).setNegativeButton(android.R.string.cancel, null);
        if (e.status != Status.UNCHANGED && (e.before != null || newer.uri != null)) {
            Source source = e.before == null ? newer : older;
            List<AndroidContactSnapshot> one = Collections.singletonList(e.before == null ? e.after : e.before);
            dialog.setPositiveButton(R.string.compare_copy, (d, w) -> restore(source, one));
        }
        if (e.status == Status.MODIFIED) {
            if (newer.uri == null) dialog.setNeutralButton(R.string.compare_fields, (d, w) ->
                    parent.withContacts(true, () -> ContactFieldRecovery.show(a, e.before, e.after, this.dialog::dismiss)));
            else dialog.setNeutralButton(R.string.compare_save, (d, w) -> parent.save(newer, older, Collections.emptyList(), e));
        }
        a.track(dialog.show());
    }

    private void review(AndroidContactSnapshot before, AndroidContactSnapshot candidate) {
        parent.work(() -> {
            List<String> left = ContactComparison.describe(before, older.data);
            List<String> right = ContactComparison.describe(candidate, newer.data);
            return () -> {
                StringBuilder text = new StringBuilder();
                section(text, R.string.compare_before, before, left);
                section(text, R.string.compare_after, candidate, right);
                a.track(new AlertDialog.Builder(a).setMessage(text).setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.compare_copy, (d, w) -> restore(older, Collections.singletonList(before))).show());
            };
        });
    }

    private void section(StringBuilder text, int header, AndroidContactSnapshot contact, List<String> fields) {
        text.append(a.getString(header)).append("\n").append(labels.computeIfAbsent(contact,
                c -> new ContactPicker.Entry(c, a.getString(R.string.picker_unnamed))).label).append("\n");
        for (String field : fields) text.append("• ").append(DiffFields.display(a, field)).append('\n');
        text.append('\n');
    }

    private void pick() {
        Source source = category == Status.ADDED ? newer : older;
        AndroidContactsSnapshot visible = new AndroidContactsSnapshot();
        for (Entry e : shown) visible.addContact(e.before == null ? e.after : e.before);
        ContactPicker.show(a, visible, selected -> {
            if (newer.uri == null || source == newer) { restore(source, selected); return; }
            new AlertDialog.Builder(a).setTitle(R.string.compare_select)
                    .setItems(new String[]{a.getString(R.string.compare_copy), a.getString(R.string.compare_save)},
                            (d, i) -> {
                                if (i == 0) restore(source, selected);
                                else parent.save(newer, older, selected, null);
                            }).show();
        });
    }

    private void restore(Source source, List<AndroidContactSnapshot> selected) {
        parent.withContacts(true, () -> a.reviewSelection(source.data, selected));
    }
}
