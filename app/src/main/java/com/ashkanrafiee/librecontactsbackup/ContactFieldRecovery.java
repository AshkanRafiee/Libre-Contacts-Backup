package com.ashkanrafiee.librecontactsbackup;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.Context;
import android.content.OperationApplicationException;
import android.content.pm.PackageManager;
import android.os.RemoteException;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.Data;
import android.provider.ContactsContract.RawContacts;
import android.text.TextUtils;
import android.util.Patterns;
import android.widget.Toast;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.PhoneIdentity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

final class ContactFieldRecovery {
    private ContactFieldRecovery() {}

    static void show(MainActivity activity, AndroidContactSnapshot older, AndroidContactSnapshot current) {
        show(activity, older, current, null);
    }

    static void show(MainActivity activity, AndroidContactSnapshot older, AndroidContactSnapshot current,
                     Runnable onSuccess) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        String iso = PhoneIdentity.country(activity);
        List<DataRowSnapshot> choices = missing(older, current, iso);
        if (choices.isEmpty()) {
            new AlertDialog.Builder(activity).setMessage(R.string.field_recovery_unavailable)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        if (!permitted(activity)) {
            new AlertDialog.Builder(activity).setMessage(R.string.field_recovery_permission)
                    .setPositiveButton(android.R.string.ok, (d, which) -> activity.requestPermissions(
                            new String[]{Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS}, 52))
                    .setNegativeButton(android.R.string.cancel, null).show();
            return;
        }
        String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = choices.get(i).data1;
        boolean[] checked = new boolean[labels.length];
        AlertDialog picker = new AlertDialog.Builder(activity).setTitle(R.string.field_recovery_pick)
                .setMultiChoiceItems(labels, checked, (dialog, index, on) -> {
                    AlertDialog list = (AlertDialog) dialog;
                    list.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(list.getListView().getCheckedItemCount() > 0);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.field_recovery_review, (dialog, which) -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    ArrayList<DataRowSnapshot> selected = new ArrayList<>();
                    StringBuilder values = new StringBuilder();
                    for (int i = 0; i < checked.length; i++) {
                        if (!checked[i]) continue;
                        selected.add(choices.get(i));
                        values.append('\n').append(labels[i]);
                    }
                    if (!selected.isEmpty()) confirm(activity, current, selected, values, iso, onSuccess);
                }).show();
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }

    private static void confirm(MainActivity activity, AndroidContactSnapshot current,
                                List<DataRowSnapshot> selected, CharSequence values, String iso, Runnable onSuccess) {
        new AlertDialog.Builder(activity).setTitle(R.string.field_recovery_add)
                .setMessage(activity.getString(R.string.field_recovery_confirm, current.displayName, values))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.field_recovery_add, (d, button) -> {
                    if (activity.isDestroyed() || activity.isFinishing()) return;
                    Context app = activity.getApplicationContext();
                    new Thread(() -> {
                        boolean ok = permitted(app) && add(app.getContentResolver(), current, selected, iso);
                        activity.runOnUiThread(() -> {
                            Toast.makeText(app, ok ? R.string.field_recovery_done : R.string.field_recovery_failed,
                                    Toast.LENGTH_LONG).show();
                            if (ok && onSuccess != null && !activity.isFinishing() && !activity.isDestroyed())
                                onSuccess.run();
                        });
                    }, "contact-field-recovery").start();
                }).show();
    }

    private static boolean permitted(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean local(AndroidContactSnapshot contact) {
        if (contact == null || contact.contactId <= 0 || TextUtils.isEmpty(contact.displayName)
                || contact.rawContacts.size() != 1) return false;
        RawContactSnapshot raw = contact.rawContacts.get(0);
        return raw.rawContactId > 0 && raw.accountName == null && raw.accountType == null
                && raw.dataSet == null && raw.sourceId == null && !raw.dataRows.isEmpty();
    }

    static List<DataRowSnapshot> missing(AndroidContactSnapshot older, AndroidContactSnapshot current) {
        return missing(older, current, "");
    }

    static List<DataRowSnapshot> missing(AndroidContactSnapshot older, AndroidContactSnapshot current, String iso) {
        ArrayList<DataRowSnapshot> result = new ArrayList<>();
        if (older == null || !local(current)) return result;
        SeenValues seen = new SeenValues(current, iso);
        for (RawContactSnapshot raw : older.rawContacts) {
            for (DataRowSnapshot row : raw.dataRows) {
                if (seen.accept(row)) result.add(row);
            }
        }
        return result;
    }

    private static final class SeenValues {
        private final HashSet<String> emails = new HashSet<>();
        private final HashSet<String> phones = new HashSet<>();
        private final String iso;

        SeenValues(AndroidContactSnapshot current, String iso) {
            this.iso = iso;
            for (DataRowSnapshot row : current.rawContacts.get(0).dataRows) {
                if (Phone.CONTENT_ITEM_TYPE.equals(row.mimeType)) {
                    PhoneIdentity phone = PhoneIdentity.of(row.data1, row.data4, iso);
                    remember(phone.conflict ? PhoneIdentity.of(row.data1, null, iso) : phone);
                } else if (Email.CONTENT_ITEM_TYPE.equals(row.mimeType) && row.data1 != null)
                    emails.add(row.data1.trim().toLowerCase(Locale.ROOT));
            }
        }

        boolean accept(DataRowSnapshot row) {
            if (row.data1 == null || row.data1.length() > 254 || row.isReadOnly != 0) return false;
            if (Email.CONTENT_ITEM_TYPE.equals(row.mimeType))
                return Patterns.EMAIL_ADDRESS.matcher(row.data1).matches()
                        && emails.add(row.data1.toLowerCase(Locale.ROOT));
            // Never insert service codes, post-dial instructions or hidden controls from archives.
            if (!Phone.CONTENT_ITEM_TYPE.equals(row.mimeType) || row.data1.length() > 64
                    || !row.data1.matches("\\p{Zs}*[+＋]?[\\p{Nd}\\p{Zs}().（）\\p{Pd}]+")) return false;
            PhoneIdentity phone = PhoneIdentity.of(row.data1, row.data4, iso);
            return phone.ordinary && !phone.conflict && remember(phone);
        }

        private boolean remember(PhoneIdentity phone) {
            // Inserting identical dial strings twice is unsafe even if their provider aliases differ.
            boolean fresh = phones.add(phone.local);
            if (!phone.international.isEmpty() && !phone.international.equals(phone.local))
                fresh &= phones.add(phone.international);
            return fresh;
        }
    }

    static boolean add(ContentResolver resolver, AndroidContactSnapshot current, List<DataRowSnapshot> selected) {
        return add(resolver, current, selected, "");
    }

    static boolean add(ContentResolver resolver, AndroidContactSnapshot current, List<DataRowSnapshot> selected, String iso) {
        if (!local(current) || selected.isEmpty()) return false;
        RawContactSnapshot raw = current.rawContacts.get(0);
        // Stay below ContactsProvider's 500-operation limit without yielding mid-transaction.
        if (raw.dataRows.size() + selected.size() > 495) return false;
        String contactId = String.valueOf(current.contactId);
        String rawId = String.valueOf(raw.rawContactId);
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        ops.add(ContentProviderOperation.newAssertQuery(Contacts.CONTENT_URI)
                .withSelection(Contacts._ID + "=?", new String[]{contactId})
                .withValue(Contacts.DISPLAY_NAME_PRIMARY, current.displayName).withExpectedCount(1).build());
        ops.add(ContentProviderOperation.newAssertQuery(RawContacts.CONTENT_URI)
                .withSelection(RawContacts.CONTACT_ID + "=?", new String[]{contactId})
                .withValue(RawContacts._ID, raw.rawContactId).withValue(RawContacts.DELETED, 0)
                .withValue(RawContacts.ACCOUNT_NAME, null).withValue(RawContacts.ACCOUNT_TYPE, null)
                .withValue(RawContacts.DATA_SET, null).withValue(RawContacts.SOURCE_ID, null)
                .withExpectedCount(1).build());
        // Some providers allow this column in selection only, not in projection.
        ops.add(ContentProviderOperation.newAssertQuery(RawContacts.CONTENT_URI)
                .withSelection(RawContacts._ID + "=? AND " + RawContacts.RAW_CONTACT_IS_READ_ONLY + "=0",
                        new String[]{rawId}).withValue(RawContacts._ID, raw.rawContactId).withExpectedCount(1).build());
        // Count catches additions; IDs and versions catch edits or substitutions since comparison.
        ops.add(ContentProviderOperation.newAssertQuery(Data.CONTENT_URI)
                .withSelection(Data.RAW_CONTACT_ID + "=?", new String[]{rawId})
                .withValue(Data.RAW_CONTACT_ID, raw.rawContactId).withExpectedCount(raw.dataRows.size()).build());
        HashSet<Long> ids = new HashSet<>();
        for (DataRowSnapshot row : raw.dataRows) {
            if (row.dataId <= 0 || !ids.add(row.dataId)) return false;
            ContentProviderOperation.Builder check = ContentProviderOperation.newAssertQuery(Data.CONTENT_URI)
                    .withSelection(Data._ID + "=? AND " + Data.RAW_CONTACT_ID + "=?",
                            new String[]{String.valueOf(row.dataId), rawId})
                    .withValue(Data.DATA_VERSION, row.dataVersion).withValue(Data.MIMETYPE, row.mimeType);
            if (Phone.CONTENT_ITEM_TYPE.equals(row.mimeType) || Email.CONTENT_ITEM_TYPE.equals(row.mimeType))
                check.withValue(Data.DATA1, row.data1);
            if (Phone.CONTENT_ITEM_TYPE.equals(row.mimeType)) check.withValue(Phone.NORMALIZED_NUMBER, row.data4);
            ops.add(check.withExpectedCount(1).build());
        }
        SeenValues seen = new SeenValues(current, iso);
        for (DataRowSnapshot row : selected) {
            if (!seen.accept(row)) return false;
            ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI)
                    .withValue(Data.RAW_CONTACT_ID, raw.rawContactId).withValue(Data.MIMETYPE, row.mimeType)
                    .withValue(Data.DATA1, row.data1).withValue(Data.DATA2,
                            Phone.CONTENT_ITEM_TYPE.equals(row.mimeType) ? Phone.TYPE_OTHER : Email.TYPE_OTHER).build());
        }
        try {
            resolver.applyBatch(ContactsContract.AUTHORITY, ops);
            return true;
        } catch (OperationApplicationException | RemoteException | RuntimeException e) {
            return false;
        }
    }
}
