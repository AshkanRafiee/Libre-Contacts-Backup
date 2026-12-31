package com.ashkanrafiee.librecontactsbackup;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SearchView;
import android.widget.TextView;
import android.widget.Toast;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.PhoneIdentity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;

final class ContactPicker extends BaseAdapter {
    private static final Pattern PHONE_QUERY = Pattern.compile("[\\p{Nd}\\p{Zs}+＋().-]+");

    static final class Entry {
        final AndroidContactSnapshot contact;
        final String label, search;
        boolean checked;

        Entry(AndroidContactSnapshot contact, String unnamed) {
            this(contact, unnamed, "");
        }

        Entry(AndroidContactSnapshot contact, String unnamed, String iso) {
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
                        if (phone) {
                            fields.append(PhoneIdentity.search(row.data1)).append('\n');
                            PhoneIdentity id = PhoneIdentity.of(row.data1, row.data4, iso);
                            if (!id.conflict && !id.international.isEmpty())
                                fields.append(id.international).append('\n');
                        }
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

    static void styleSearch(MainActivity a, SearchView search) {
        search.setIconifiedByDefault(false);
        search.setMinimumHeight(a.dp(48));
        search.setBackground(a.rounded(a.resColor(R.color.bg), 16));
        search.setImeOptions(search.getImeOptions() | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        styleSearchChildren(a, search);
    }

    private static void styleSearchChildren(MainActivity a, ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof EditText) {
                EditText field = (EditText) child;
                if (!(group instanceof SearchView)) group.setBackground(null);
                field.setTextSize(16);
                field.setTextColor(a.resColor(R.color.text_primary));
                field.setHintTextColor(a.resColor(R.color.muted));
            } else if (child instanceof ImageView) {
                ((ImageView) child).setImageTintList(ColorStateList.valueOf(a.resColor(R.color.muted)));
            } else if (child instanceof ViewGroup) {
                styleSearchChildren(a, (ViewGroup) child);
            }
        }
    }

    static CharSequence styledLabel(MainActivity a, String label) {
        SpannableString text = new SpannableString(label);
        int split = label.indexOf('\n');
        int flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        text.setSpan(new StyleSpan(Typeface.BOLD), 0, split < 0 ? label.length() : split, flags);
        if (split >= 0) {
            text.setSpan(new RelativeSizeSpan(.875f), split + 1, label.length(), flags);
            text.setSpan(new ForegroundColorSpan(a.resColor(R.color.muted)), split + 1, label.length(), flags);
        }
        return text;
    }

    private final MainActivity activity;
    private final String iso;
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
        this.activity = activity;
        iso = PhoneIdentity.country(activity);
        Configuration config = activity.getResources().getConfiguration();
        boolean wide = config.screenWidthDp >= 520 && config.screenHeightDp < 480;
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(config.getLayoutDirection());
        int inset = activity.dp(16);
        content.setPaddingRelative(inset, activity.dp(8), inset, 0);
        LinearLayout controls = new LinearLayout(activity);
        controls.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        content.addView(controls);
        SearchView search = new SearchView(activity);
        styleSearch(activity, search);
        search.setQueryHint(activity.getString(R.string.picker_search));
        controls.addView(search, new LinearLayout.LayoutParams(wide ? 0 : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, wide ? 1 : 0));
        all = new CheckBox(activity);
        all.setMinHeight(activity.dp(48));
        all.setTextSize(14);
        all.setTextColor(activity.resColor(R.color.subtitle));
        ColorStateList checks = new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{activity.resColor(R.color.good), activity.resColor(R.color.muted)});
        all.setButtonTintList(checks);
        all.setText(R.string.picker_loading);
        all.setEnabled(false);
        controls.addView(all, new LinearLayout.LayoutParams(wide ? 0 : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, wide ? 1 : 0));
        ListView list = new ListView(activity);
        list.setDivider(new ColorDrawable(activity.resColor(R.color.button_surface)));
        list.setDividerHeight(activity.dp(1));
        list.setFastScrollEnabled(true);
        content.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, activity.dp(72 * Math.max(2, Math.min(5, snapshot.contacts.size()))), 1));
        TextView title = activity.label(activity.getString(R.string.picker_title), 20,
                activity.resColor(R.color.text_primary));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutDirection(config.getLayoutDirection());
        title.setPaddingRelative(inset, wide ? activity.dp(8) : inset, inset, 0);
        AlertDialog dialog = new AlertDialog.Builder(activity).setCustomTitle(title)
                .setView(content).setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(activity.getString(R.string.picker_confirm, 0), (d, which) -> {
                    List<AndroidContactSnapshot> result = new ArrayList<>(selected);
                    for (Entry entry : entries) if (entry.checked) result.add(entry.contact);
                    onSelected.accept(result);
                }).show();
        dialog.getWindow().setBackgroundDrawable(activity.rounded(activity.resColor(R.color.panel), 24));
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        cancel.setAllCaps(false);
        cancel.setTextColor(activity.resColor(R.color.button_text));
        confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        confirm.setAllCaps(false);
        confirm.setBackgroundResource(R.drawable.btn_mint);
        confirm.setPaddingRelative(inset, 0, inset, 0);
        confirm.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_enabled}, {}},
                new int[]{activity.resColor(R.color.accent_ink), activity.resColor(R.color.subtitle)}));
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
                    entries.add(new Entry(contact, unnamed, iso));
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

    static boolean matches(String search, String text, String normalized, String international) {
        return search.contains(text) || (!international.isEmpty() && search.contains(international))
                || (!normalized.isEmpty() && search.contains(normalized) && PHONE_QUERY.matcher(text).matches());
    }

    private void filter(String query) {
        String text = query.trim().toLowerCase(Locale.ROOT);
        String digits = PhoneIdentity.search(text);
        String international = PhoneIdentity.of(text, null, iso).international;
        shown.clear();
        shownSelected = 0;
        for (Entry entry : entries) {
            if (matches(entry.search, text, digits, international)) {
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
        CheckedTextView row = (CheckedTextView) view;
        if (row == null) {
            row = (CheckedTextView) LayoutInflater.from(activity)
                    .inflate(android.R.layout.simple_list_item_multiple_choice, parent, false);
            row.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
            row.setTextSize(16);
            row.setTextColor(activity.resColor(R.color.text_primary));
            row.setCheckMarkTintList(all.getButtonTintList());
            row.setSingleLine(false);
            row.setMinHeight(activity.dp(52));
            int pad = activity.dp(10);
            row.setPaddingRelative(pad, pad, pad, pad);
            StateListDrawable background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_pressed},
                    activity.rounded(activity.resColor(R.color.button_surface_pressed), 12));
            background.addState(new int[]{android.R.attr.state_checked},
                    activity.rounded(activity.resColor(R.color.button_surface), 12));
            row.setBackground(background);
        }
        Entry entry = getItem(position);
        row.setText(styledLabel(activity, entry.label));
        row.setChecked(entry.checked);
        return row;
    }
}
