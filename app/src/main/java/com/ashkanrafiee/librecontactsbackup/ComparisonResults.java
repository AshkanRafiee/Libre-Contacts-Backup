package com.ashkanrafiee.librecontactsbackup;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.*;
import android.widget.*;

import com.ashkanrafiee.librecontactsbackup.ComparisonDialog.Source;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Entry;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Status;
import com.ashkanrafiee.librecontactsbackup.snapshot.PhoneIdentity;

import java.util.*;

/** Build search keys off the main thread. Only visible rows get views. */
final class ComparisonResults extends BaseAdapter {
    private final MainActivity a;
    private final ComparisonDialog parent;
    private final Source older, newer;
    private final List<Entry> changes;
    private final List<Entry> shown = new ArrayList<>();
    private final Map<AndroidContactSnapshot, ContactPicker.Entry> labels = new HashMap<>();
    private final Set<AndroidContactSnapshot> matched = new HashSet<>();
    private final String[] categories;
    private final String iso;
    private final int[] counts = new int[Status.values().length];
    private Status category = Status.MISSING;
    private Button select;
    private AlertDialog dialog;

    ComparisonResults(MainActivity a, ComparisonDialog parent, Source older, Source newer) {
        this.a = a;
        this.parent = parent;
        this.older = older;
        this.newer = newer;
        iso = PhoneIdentity.country(a);
        changes = ContactComparison.compare(older.data, newer.data, iso);
        String unnamed = a.getString(R.string.picker_unnamed);
        for (Entry e : changes) {
            counts[e.status.ordinal()]++;
            if (e.before != null) labels.put(e.before, new ContactPicker.Entry(e.before, unnamed, iso));
            if (e.after != null) labels.put(e.after, new ContactPicker.Entry(e.after, unnamed, iso));
            if (e.before != null && e.after != null) matched.add(e.after);
        }
        categories = a.getResources().getStringArray(R.array.compare_categories);
        for (int i = 0; i < counts.length; i++) {
            categories[i] = a.getString(R.string.compare_status, categories[i], counts[i]);
        }
    }

    AlertDialog show(Status initial, String query) {
        Status[] order = {Status.MISSING, Status.ADDED, Status.MODIFIED, Status.REVIEW, Status.UNCHANGED};
        if (initial != null) category = initial;
        else for (Status status : order) {
            if (counts[status.ordinal()] != 0) { category = status; break; }
        }
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(a.dp(16), a.dp(16), a.dp(16), 0);
        boolean compact = a.getResources().getConfiguration().screenHeightDp < 480;
        TextView heading = a.label(a.getString(R.string.compare_history), 21, a.resColor(R.color.text_primary));
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (!compact) body.addView(heading, a.margins(0, 0, 0, 5));
        TextView dates = a.label(a.getString(R.string.compare_interval, older.summary(a), newer.summary(a)), 13, a.muted);
        dates.setContentDescription(a.getString(R.string.compare_interval, older.title(a), newer.title(a)));
        dates.setOnClickListener(v -> a.track(new AlertDialog.Builder(a).setMessage(dates.getContentDescription())
                .setPositiveButton(android.R.string.ok, null).show()));
        if (!compact) body.addView(dates, a.margins(0, 0, 0, 6));
        HorizontalScrollView strip = new HorizontalScrollView(a);
        LinearLayout chips = new LinearLayout(a);
        strip.addView(chips);
        body.addView(strip, a.margins(0, 0, 0, 10));
        SearchView search = new SearchView(a);
        ContactPicker.styleSearch(a, search);
        search.setQueryHint(a.getString(R.string.picker_search));
        search.setQuery(query, false);
        body.addView(search);
        TextView empty = a.label(a.getString(R.string.compare_empty), 14, a.muted);
        empty.setGravity(Gravity.CENTER);
        FrameLayout viewport = new FrameLayout(a);
        viewport.addView(empty);
        ListView list = new ListView(a);
        list.setDivider(null);
        list.setEmptyView(empty);
        list.setAdapter(this);
        list.setOnItemClickListener((p, v, i, id) -> details(getItem(i)));
        viewport.addView(list);
        int rows = Math.min(5, Arrays.stream(counts).max().orElse(0));
        body.addView(viewport, new LinearLayout.LayoutParams(-1, a.dp(Math.max(2, rows) * 72), 1));
        dialog = new AlertDialog.Builder(a).setView(body).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.compare_select, null).show();
        a.track(dialog);
        dialog.getWindow().setBackgroundDrawable(a.rounded(a.card, 24));
        dialog.setOnDismissListener(d -> parent.clearResults());
        select = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        select.setAllCaps(false);
        select.setBackgroundResource(R.drawable.btn_mint);
        select.setTextColor(a.resColor(R.color.accent_ink));
        select.setPadding(a.dp(16), 0, a.dp(16), 0);
        select.setOnClickListener(v -> pick());
        for (Status status : order) {
            Button chip = a.button(categories[status.ordinal()], a.card);
            chip.setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(6));
            chip.setMinimumHeight(a.dp(48));
            chip.setTag(status);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.setMarginEnd(a.dp(6));
            chips.addView(chip, params);
            chip.setOnClickListener(v -> {
                category = status;
                highlight(chips);
                update(search.getQuery().toString());
                list.setSelection(0);
                chip.requestRectangleOnScreen(new android.graphics.Rect(0, 0, chip.getWidth(), chip.getHeight()));
            });
            if (category == status) chip.post(() -> chip.requestRectangleOnScreen(
                    new android.graphics.Rect(0, 0, chip.getWidth(), chip.getHeight()), true));
        }
        highlight(chips);
        search.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            public boolean onQueryTextChange(String query) { update(query); return true; }
            public boolean onQueryTextSubmit(String query) { search.clearFocus(); return true; }
        });
        update(query);
        return dialog;
    }

    private void highlight(LinearLayout chips) {
        for (int i = 0; i < chips.getChildCount(); i++) {
            Button chip = (Button) chips.getChildAt(i);
            boolean active = chip.getTag() == category;
            chip.setSelected(active);
            chip.setBackground(a.rounded(a.resColor(active ? R.color.link : R.color.button_surface), 22));
            chip.setTextColor(active ? a.card : a.resColor(R.color.button_text));
        }
    }

    private void update(String query) {
        parent.remember(category, query);
        String text = query.trim().toLowerCase(Locale.ROOT);
        String digits = PhoneIdentity.search(text);
        String international = PhoneIdentity.of(text, null, iso).international;
        shown.clear();
        for (Entry e : changes) {
            if (e.status == category && (text.isEmpty() || matches(e.before, text, digits, international)
                    || matches(e.after, text, digits, international))) shown.add(e);
        }
        select.setEnabled(!shown.isEmpty() && category != Status.UNCHANGED && (category != Status.ADDED || newer.uri != null));
        select.setAlpha(select.isEnabled() ? 1f : .45f);
        notifyDataSetChanged();
    }

    private boolean matches(AndroidContactSnapshot contact, String text, String digits, String international) {
        ContactPicker.Entry entry = labels.get(contact);
        return entry != null && ContactPicker.matches(entry.search, text, digits, international);
    }

    private int reason(Entry e) {
        switch (e.reason) {
            case PHONE: return R.string.compare_reason_phone;
            case EMAIL: return R.string.compare_reason_email;
            case SOURCE: return R.string.compare_reason_source;
            case NAME: return R.string.compare_reason_name;
            case CONFLICT: return R.string.compare_reason_conflict;
            case GROUP: return R.string.compare_reason_group;
            default: return R.string.compare_reason_multiple;
        }
    }

    @Override public int getCount() { return shown.size(); }
    @Override public Entry getItem(int position) { return shown.get(position); }
    @Override public long getItemId(int position) { return position; }
    @Override public View getView(int position, View recycled, ViewGroup parent) {
        TextView row = recycled == null ? a.label("", 16, a.resColor(R.color.text_primary)) : (TextView) recycled;
        row.setPadding(a.dp(8), a.dp(12), a.dp(8), a.dp(12));
        row.setMinimumHeight(a.dp(52));
        Entry e = getItem(position);
        row.setMaxLines(e.reason == null ? 3 : 6);
        String label = labels.get(e.before == null ? e.after : e.before).label;
        if (e.reason != null) label += "\n" + a.getString(reason(e));
        row.setText(ContactPicker.styledLabel(a, label));
        return row;
    }

    private void details(Entry e) {
        if (e.status == Status.REVIEW) {
            parent.work(() -> {
                List<AndroidContactSnapshot> candidates = ContactComparison.candidates(e.before, newer.data, iso, matched);
                String[] titles = new String[candidates.size()];
                for (int i = 0; i < titles.length; i++) {
                    AndroidContactSnapshot candidate = candidates.get(i);
                    titles[i] = new ContactPicker.Entry(candidate, a.getString(R.string.picker_unnamed), iso).label;
                }
                return () -> a.track(new AlertDialog.Builder(a).setTitle(reason(e))
                        .setItems(titles, (d, i) -> review(e.before, candidates.get(i)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.compare_copy, (d, w) -> restore(older, Collections.singletonList(e.before))).show());
            });
            return;
        }
        SpannableStringBuilder text = new SpannableStringBuilder();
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
                SpannableStringBuilder text = new SpannableStringBuilder();
                section(text, R.string.compare_before, before, left);
                section(text, R.string.compare_after, candidate, right);
                text.append('\n').append(a.getString(R.string.compare_review));
                a.track(new AlertDialog.Builder(a).setMessage(text).setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.compare_copy, (d, w) -> restore(older, Collections.singletonList(before))).show());
            };
        });
    }

    private void section(SpannableStringBuilder text, int header, AndroidContactSnapshot contact, List<String> fields) {
        if (text.length() != 0) text.append('\n');
        boolean before = header == R.string.compare_before;
        int start = text.length();
        text.append(a.getString(header));
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(a.resColor(before ? R.color.amber : R.color.good)), start,
                text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        String label = labels.computeIfAbsent(contact, c -> new ContactPicker.Entry(c, a.getString(R.string.picker_unnamed), iso)).label;
        String name = label.split("\n", 2)[0];
        text.append('\n').append(ContactPicker.styledLabel(a, fields.isEmpty() ? label : name)).append('\n');
        String prefix = category == Status.MODIFIED ? (before ? "−  " : "+  ") : "•  ";
        for (String field : fields) {
            if (field.equals("Display name: " + name) || field.equals("Name: " + name)) continue;
            text.append(prefix).append(DiffFields.display(a, field)).append('\n');
        }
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
