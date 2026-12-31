package com.ashkanrafiee.librecontactsbackup;

import android.app.AlertDialog;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import android.telephony.PhoneNumberUtils;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CheckedTextView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SearchView;
import android.widget.Toast;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

final class ContactPicker extends BaseAdapter {
    static final class Entry {
        final AndroidContactSnapshot contact;
        final String label, search;
        boolean checked;

        Entry(AndroidContactSnapshot contact, String unnamed) {
            this.contact = contact;
            String name = contact.displayName;
            String detail = null;
            StringBuilder fields = new StringBuilder();
            for (RawContactSnapshot raw : contact.rawContacts) {
                if (!TextUtils.isEmpty(raw.displayName)) {
                    fields.append(raw.displayName).append('\n');
                    if (TextUtils.isEmpty(name)) name = raw.displayName;
                }
                for (DataRowSnapshot row : raw.dataRows) {
                    if (TextUtils.isEmpty(row.data1)) continue;
                    boolean phone = Phone.CONTENT_ITEM_TYPE.equals(row.mimeType);
                    if (phone || Email.CONTENT_ITEM_TYPE.equals(row.mimeType)) {
                        if (detail == null) detail = row.data1;
                        if (phone) fields.append(PhoneNumberUtils.normalizeNumber(row.data1)).append('\n');
                    } else if (StructuredName.CONTENT_ITEM_TYPE.equals(row.mimeType)) {
                        if (TextUtils.isEmpty(name)) name = row.data1;
                    } else continue;
                    fields.append(row.data1).append('\n');
                }
            }
            if (TextUtils.isEmpty(name)) name = unnamed;
            label = detail == null || detail.equals(name) ? name : name + "\n\u2066" + detail + "\u2069";
            search = fields.append(name).toString().toLowerCase(Locale.ROOT);
        }
    }

    private final ArrayList<Entry> entries = new ArrayList<>();
    private final ArrayList<Entry> shown = new ArrayList<>();
    private final CheckBox all;
    private final Button confirm;
    private int selected, shownSelected;

    static void show(MainActivity activity, AndroidContactsSnapshot snapshot,
                     Consumer<List<AndroidContactSnapshot>> onSelected) {
        new ContactPicker(activity, snapshot, onSelected);
    }

    private ContactPicker(MainActivity activity, AndroidContactsSnapshot snapshot,
                          Consumer<List<AndroidContactSnapshot>> onSelected) {
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(activity.getResources().getConfiguration().getLayoutDirection());
        int inset = activity.dp(16);
        content.setPaddingRelative(inset, 0, inset, 0);
        SearchView search = new SearchView(activity);
        search.setIconifiedByDefault(false);
        search.setQueryHint(activity.getString(R.string.picker_search));
        content.addView(search);
        all = new CheckBox(activity);
        all.setMinHeight(activity.dp(48));
        all.setText(R.string.picker_loading);
        all.setEnabled(false);
        content.addView(all);
        ListView list = new ListView(activity);
        list.setFastScrollEnabled(true);
        content.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, activity.dp(360), 1));
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.picker_title)
                .setView(content).setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(activity.getString(R.string.picker_confirm, 0), (d, which) -> {
                    List<AndroidContactSnapshot> result = new ArrayList<>(selected);
                    for (Entry entry : entries) if (entry.checked) result.add(entry.contact);
                    onSelected.accept(result);
                }).show();
        confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        confirm.setEnabled(false);
        list.setAdapter(this);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Entry entry = getItem(position);
            entry.checked = !entry.checked;
            selected += entry.checked ? 1 : -1;
            shownSelected += entry.checked ? 1 : -1;
            ((CheckedTextView) view).setChecked(entry.checked);
            updateButtons();
        });
        all.setOnClickListener(v -> {
            for (Entry entry : shown) entry.checked = all.isChecked();
            selected -= shownSelected;
            shownSelected = all.isChecked() ? shown.size() : 0;
            selected += shownSelected;
            notifyDataSetChanged();
            updateButtons();
        });
        String unnamed = activity.getString(R.string.picker_unnamed);
        Thread index = new Thread(() -> {
            try {
                for (AndroidContactSnapshot contact : snapshot.contacts) {
                    if (Thread.currentThread().isInterrupted()) return;
                    entries.add(new Entry(contact, unnamed));
                }
            } catch (OutOfMemoryError exhausted) {
                entries.clear();
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isDestroyed()) return;
                    dialog.dismiss();
                    Toast.makeText(activity, R.string.compare_memory, Toast.LENGTH_LONG).show();
                });
                return;
            }
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing() || activity.isDestroyed()) return;
                search.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
                    @Override public boolean onQueryTextSubmit(String query) { return false; }
                    @Override public boolean onQueryTextChange(String query) {
                        filter(query);
                        list.setSelection(0);
                        return true;
                    }
                });
                filter(search.getQuery().toString());
            });
        }, "contacts-picker");
        dialog.setOnDismissListener(d -> index.interrupt());
        activity.track(dialog);
        index.start();
    }

    private void filter(String query) {
        String text = query.trim().toLowerCase(Locale.ROOT);
        String digits = text.matches("[\\p{Nd} +().-]+") ? PhoneNumberUtils.normalizeNumber(text) : "";
        shown.clear();
        shownSelected = 0;
        for (Entry entry : entries) {
            if (entry.search.contains(text) || (!digits.isEmpty() && entry.search.contains(digits))) {
                shown.add(entry);
                if (entry.checked) shownSelected++;
            }
        }
        all.setText(shown.isEmpty() ? all.getContext().getString(R.string.picker_empty)
                : all.getContext().getString(R.string.picker_all, shown.size()));
        all.setEnabled(!shown.isEmpty());
        notifyDataSetChanged();
        updateButtons();
    }

    private void updateButtons() {
        all.setChecked(!shown.isEmpty() && shownSelected == shown.size());
        confirm.setText(confirm.getContext().getString(R.string.picker_confirm, selected));
        confirm.setEnabled(selected > 0);
    }

    @Override public int getCount() { return shown.size(); }
    @Override public Entry getItem(int position) { return shown.get(position); }
    @Override public long getItemId(int position) { return position; }

    @Override public View getView(int position, View view, ViewGroup parent) {
        if (view == null) view = LayoutInflater.from(parent.getContext())
                .inflate(android.R.layout.simple_list_item_multiple_choice, parent, false);
        CheckedTextView row = (CheckedTextView) view;
        Entry entry = getItem(position);
        row.setText(entry.label);
        row.setChecked(entry.checked);
        return row;
    }
}
