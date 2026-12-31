package com.ashkanrafiee.librecontactsbackup;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.*;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Entry;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Status;
import com.ashkanrafiee.librecontactsbackup.snapshot.SnapshotSelection;
import com.ashkanrafiee.librecontactsbackup.snapshot.PhoneIdentity;

import java.text.DateFormat;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Callable;

/** Contact data stays in memory, never in instance-state bundles or preferences. */
final class ComparisonDialog {
    private static final int OPEN = 40, SAVE = 41, PERMISSION = 42;
    private final MainActivity a;
    private AlertDialog sources, progress;
    private AlertDialog liveResults;
    private Runnable pending;
    private Session session = new Session();

    private static final class Session {
        final List<Source> files = new ArrayList<>();
        Source first, next;
        Status category;
        String query = "";
        AndroidContactsSnapshot output;
        char[] password;

        void clearOutput() {
            output = null;
            if (password != null) Arrays.fill(password, '\0');
            password = null;
        }
    }

    static final class Source {
        final Uri uri;
        final boolean encrypted;
        AndroidContactsSnapshot data;
        Instant date;
        String name;

        Source(Uri uri, boolean encrypted) { this.uri = uri; this.encrypted = encrypted; }

        void readName(MainActivity a) {
            String path = uri.getLastPathSegment();
            name = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
            try (Cursor cursor = a.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && !TextUtils.isEmpty(cursor.getString(0))) name = cursor.getString(0);
            } catch (RuntimeException unsupported) { /* Display names are optional. */ }
            name = name.substring(0, Math.min(name.length(), 160)).replaceAll("[\\p{Cntrl}\\u202a-\\u202e]", " ");
        }

        String summary(MainActivity a) {
            if (uri == null) return a.getString(R.string.compare_live);
            String time = date == null ? a.getString(R.string.compare_unknown)
                    : DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date.from(date));
            return time + " · " + a.getResources().getQuantityString(R.plurals.contacts_count, data.contacts.size(), data.contacts.size());
        }

        String title(MainActivity a) {
            return TextUtils.isEmpty(name) ? summary(a) : name + "\n" + summary(a);
        }
    }

    ComparisonDialog(MainActivity activity) { a = activity; }

    Object retain() { return sources != null && sources.isShowing() ? session : null; }

    void resume(Object state) {
        if (!(state instanceof Session)) return;
        session = (Session) state;
        open();
        if (session.first != null && session.output == null) {
            Source first = session.first, next = session.next;
            work(() -> results(first, next));
        }
    }

    void remember(Status category, String query) {
        session.category = category;
        session.query = query;
    }

    void clearResults() {
        liveResults = null;
        if (a.isChangingConfigurations()) return;
        session.first = session.next = null;
        remember(null, "");
    }

    void invalidatePhone() {
        if (liveResults != null) liveResults.dismiss();
    }

    void close() {
        if (progress != null) progress.dismiss();
        if (sources != null) sources.dismiss();
        if (!a.isChangingConfigurations()) session.clearOutput();
        pending = null;
    }

    void open() {
        sortSources(session.files);
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(a.dp(20), a.dp(6), a.dp(20), a.dp(8));
        TextView intro = a.label(a.getString(R.string.compare_intro), 14, a.muted);
        intro.setLineSpacing(a.dp(2), 1);
        panel.addView(intro, a.margins(0, 0, 0, 8));
        for (Source file : session.files) {
            Button remove = button(panel, R.string.compare_remove, false, () -> a.track(new AlertDialog.Builder(a)
                    .setMessage(R.string.compare_remove).setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, (d, w) -> { session.files.remove(file); open(); }).show()));
            remove.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            remove.setText(ContactPicker.styledLabel(a, file.title(a)));
            remove.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, android.R.drawable.ic_menu_close_clear_cancel, 0);
            remove.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(a.muted));
            remove.setCompoundDrawablePadding(a.dp(6));
            remove.setMaxLines(3);
            remove.setEllipsize(TextUtils.TruncateAt.END);
            remove.setContentDescription(file.title(a) + ". " + a.getString(R.string.compare_remove));
        }
        button(panel, R.string.compare_add, session.files.isEmpty(), () -> launch(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN));
        Button phone = button(panel, R.string.compare_phone, session.files.size() == 1, this::chooseForPhone);
        phone.setEnabled(!session.files.isEmpty());
        if (!phone.isEnabled()) phone.setAlpha(.55f);
        if (session.files.size() > 1) button(panel, R.string.compare_history, true, this::history);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(panel);
        if (sources != null) sources.dismiss();
        sources = new AlertDialog.Builder(a).setTitle(R.string.compare_backups).setView(scroll)
                .setNegativeButton(android.R.string.cancel, (d, w) -> reset()).setOnCancelListener(d -> reset()).show();
        sources.getWindow().setBackgroundDrawable(a.rounded(a.card, 24));
    }

    private void reset() {
        session.clearOutput();
        session = new Session();
        pending = null;
        sources = null;
    }

    private Button button(LinearLayout panel, int text, boolean primary, Runnable action) {
        Button button = a.button(a.getString(text), primary ? a.mint : a.resColor(R.color.button_surface));
        button.setTextColor(a.resColor(primary ? R.color.accent_ink : R.color.button_text));
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        button.setMinimumHeight(a.dp(48));
        button.setOnClickListener(v -> action.run());
        panel.addView(button, a.margins(0, 8, 0, 0));
        return button;
    }

    private void launch(Intent intent, int request) {
        try { a.startActivityForResult(intent, request); }
        catch (RuntimeException error) { session.clearOutput(); message(R.string.compare_failed); }
    }

    boolean result(int request, Uri uri) {
        if (request != OPEN && request != SAVE) return false;
        if (uri == null) { session.clearOutput(); return true; }
        if (sources == null || !"content".equals(uri.getScheme())) {
            session.clearOutput(); message(R.string.compare_failed); return true;
        }
        for (Source file : session.files) {
            if (uri.equals(file.uri)) { session.clearOutput(); message(R.string.compare_same); return true; }
        }
        if (request == OPEN) {
            work(() -> {
                boolean encrypted = BackupManager.isEncrypted(a, uri);
                Source source = new Source(uri, encrypted);
                return () -> {
                    if (encrypted) a.passwordDialog(a.getString(R.string.password_unlock_title), false,
                            password -> read(source, password.toCharArray()), true);
                    else read(source, null);
                };
            });
        } else if (session.output != null) {
            AndroidContactsSnapshot output = session.output;
            char[] password = session.password;
            session.output = null;
            session.password = null;
            work(R.string.compare_saving, () -> {
                ComparisonFiles.write(a, uri, output, password);
                return () -> message(R.string.compare_saved);
            });
        }
        return true;
    }

    private void read(Source file, char[] password) {
        work(() -> {
            file.data = ComparisonFiles.read(a, file.uri, password, date -> {
                if (date != null) file.date = Instant.parse(date);
            });
            file.readName(a);
            return () -> {
                session.files.add(file);
                open();
            };
        });
    }

    private void chooseForPhone() {
        if (session.files.size() == 1) { phone(session.files.get(0)); return; }
        String[] labels = new String[session.files.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = session.files.get(i).title(a);
        new AlertDialog.Builder(a).setTitle(R.string.compare_phone)
                .setItems(labels, (d, i) -> phone(session.files.get(i))).show();
    }

    private void phone(Source file) {
        withContacts(false, () -> work(() -> {
            Source phone = new Source(null, false);
            phone.data = ComparisonFiles.phone(a);
            return results(file, phone);
        }));
    }

    void withContacts(boolean write, Runnable action) {
        boolean readGranted = granted(Manifest.permission.READ_CONTACTS);
        if (readGranted && (!write || granted(Manifest.permission.WRITE_CONTACTS))) { action.run(); return; }
        pending = action;
        needsWrite = write;
        a.requestPermissions(write ? new String[]{Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS}
                : new String[]{Manifest.permission.READ_CONTACTS}, PERMISSION);
    }

    private boolean granted(String permission) {
        return a.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    boolean permissionResult(int request) {
        if (request != PERMISSION) return false;
        Runnable action = pending;
        pending = null;
        if (action != null && granted(Manifest.permission.READ_CONTACTS)
                && (!needsWrite || granted(Manifest.permission.WRITE_CONTACTS))) action.run();
        else message(R.string.compare_permission);
        return true;
    }

    private boolean needsWrite;

    static void sortSources(List<Source> files) {
        if (files.stream().allMatch(f -> f.date != null)) files.sort(Comparator.comparing(f -> f.date));
    }

    private void history() {
        List<Source> files = new ArrayList<>(session.files);
        for (int i = 1; i < files.size(); i++) {
            Instant date = files.get(i).date;
            if (date == null || files.get(i - 1).date == null || !date.isAfter(files.get(i - 1).date)) {
                new AlertDialog.Builder(a).setMessage(R.string.compare_order).setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, (d, w) -> timeline(files)).show();
                return;
            }
        }
        timeline(files);
    }

    private void timeline(List<Source> files) {
        work(() -> {
            if (files.size() == 2) return results(files.get(0), files.get(1));
            String[] intervals = new String[files.size() - 1];
            String iso = PhoneIdentity.country(a);
            for (int i = 0; i < intervals.length; i++) {
                Source first = files.get(i), next = files.get(i + 1);
                int[] counts = new int[Status.values().length];
                for (Entry e : ContactComparison.compare(first.data, next.data, iso)) counts[e.status.ordinal()]++;
                intervals[i] = a.getString(R.string.compare_interval, first.title(a), next.title(a)) + "\n"
                        + a.getString(R.string.compare_summary, counts[Status.MISSING.ordinal()], counts[Status.ADDED.ordinal()],
                        counts[Status.MODIFIED.ordinal()], counts[Status.REVIEW.ordinal()]);
            }
            return () -> {
                AlertDialog dialog = new AlertDialog.Builder(a).setTitle(R.string.compare_history).setItems(intervals, null).show();
                a.track(dialog);
                dialog.getListView().setOnItemClickListener((p, v, i, id) -> work(() -> results(files.get(i), files.get(i + 1))));
            };
        });
    }

    private Runnable results(Source first, Source next) {
        ComparisonResults results = new ComparisonResults(a, this, first, next);
        return () -> {
            session.first = first;
            session.next = next;
            AlertDialog shown = results.show(session.category, session.query);
            if (next.uri == null) liveResults = shown;
        };
    }

    void save(Source base, Source older, List<AndroidContactSnapshot> copies, Entry recover) {
        AlertDialog.Builder prompt = new AlertDialog.Builder(a).setTitle(R.string.compare_save)
                .setMessage(recover != null ? a.getString(R.string.compare_merge_fields)
                        : a.getString(R.string.compare_save_note, copies.size()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.compare_encrypt, (d, w) -> a.passwordDialog(a.getString(R.string.password_set_title),
                        true, password -> merge(base, older, copies, recover, password), true));
        if (!base.encrypted && !older.encrypted) prompt.setNeutralButton(R.string.compare_plain,
                (d, w) -> merge(base, older, copies, recover, null));
        prompt.show();
    }

    private void merge(Source base, Source older, List<AndroidContactSnapshot> copies, Entry recover, String password) {
        work(() -> {
            AndroidContactsSnapshot merged = SnapshotSelection.merge(base.data, older.data, copies);
            merged.simContacts.subList(base.data.simContacts.size(), merged.simContacts.size()).clear();
            if (recover != null) {
                int index = base.data.contacts.indexOf(recover.after);
                merged.contacts.set(index, ContactComparison.recoverMissing(recover.before, recover.after, merged, PhoneIdentity.country(a)));
            }
            return () -> {
                session.output = merged;
                session.password = password == null ? null : password.toCharArray();
                launch(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,
                                password == null ? "Merged.lcb" : "Merged.lcb.enc"), SAVE);
            };
        });
    }

    void work(Callable<Runnable> task) { work(R.string.compare_wait, task); }

    private void work(int title, Callable<Runnable> task) {
        if (progress != null || a.isDestroyed() || a.isFinishing()) return;
        progress = new AlertDialog.Builder(a).setTitle(title).setView(new ProgressBar(a)).setCancelable(false).show();
        new Thread(() -> {
            Runnable done;
            try { done = task.call(); }
            catch (OutOfMemoryError limit) { done = () -> message(R.string.compare_memory); }
            catch (javax.crypto.BadPaddingException wrong) { done = () -> message(R.string.error_wrong_password); }
            catch (Exception failure) { done = () -> message(R.string.compare_failed); }
            Runnable callback = done;
            a.runOnUiThread(() -> {
                if (a.isDestroyed() || a.isFinishing()) {
                    if (title == R.string.compare_saving) callback.run();
                    return;
                }
                progress.dismiss();
                progress = null;
                callback.run();
            });
        }, "contacts-compare").start();
    }

    private void message(int text) { Toast.makeText(a.getApplicationContext(), a.getString(text), Toast.LENGTH_LONG).show(); }
}
