package com.ashkanrafiee.librecontactsbackup;

import android.Manifest;
import android.app.UiAutomation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.*;
import android.provider.ContactsContract.Data;
import android.provider.ContactsContract.RawContacts;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static java.util.Arrays.asList;
import static java.util.Collections.singletonList;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ContactFieldRecoveryTest {
    private final String name = "Recovery" + UUID.randomUUID().toString().replace("-", "");
    private final String email = name + "@example.invalid";
    private final UiAutomation ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
    private final ContentResolver resolver = InstrumentationRegistry.getInstrumentation()
            .getTargetContext().getContentResolver();
    private Uri rawUri;
    private Uri emailUri;

    @Before public void seed() {
        ui.adoptShellPermissionIdentity(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS);
        ContentValues local = new ContentValues();
        local.putNull(RawContacts.ACCOUNT_NAME);
        local.putNull(RawContacts.ACCOUNT_TYPE);
        rawUri = resolver.insert(RawContacts.CONTENT_URI, local);
        insert(StructuredName.CONTENT_ITEM_TYPE, name);
        emailUri = insert(Email.CONTENT_ITEM_TYPE, email);
    }

    @After public void cleanup() {
        try {
            if (rawUri != null) assertEquals(1, resolver.delete(rawUri, null, null));
        } finally {
            ui.dropShellPermissionIdentity();
        }
    }

    private Uri insert(String mime, String value) {
        ContentValues values = new ContentValues();
        values.put(Data.RAW_CONTACT_ID, ContentUris.parseId(rawUri));
        values.put(Data.MIMETYPE, mime);
        values.put(Data.DATA1, value);
        Uri uri = resolver.insert(Data.CONTENT_URI, values);
        assertNotNull(uri);
        return uri;
    }

    private static DataRowSnapshot row(String mime, String value) {
        DataRowSnapshot row = new DataRowSnapshot(mime);
        row.data1 = value;
        return row;
    }

    private AndroidContactSnapshot current() {
        RawContactSnapshot raw = new RawContactSnapshot(ContentUris.parseId(rawUri));
        String[] columns = {Data.CONTACT_ID, Data.DISPLAY_NAME, Data._ID, Data.DATA_VERSION,
                Data.MIMETYPE, Data.DATA1, Data.DATA4};
        try (Cursor c = resolver.query(Data.CONTENT_URI, columns, Data.RAW_CONTACT_ID + "=?",
                new String[]{Long.toString(raw.rawContactId)}, null)) {
            assertTrue(c.moveToFirst());
            AndroidContactSnapshot contact = new AndroidContactSnapshot(c.getLong(0), c.getString(1));
            assertTrue(contact.contactId > 0);
            assertEquals(name, contact.displayName);
            raw.displayName = contact.displayName;
            contact.addRawContact(raw);
            do {
                DataRowSnapshot row = row(c.getString(4), c.getString(5));
                row.rawContactId = raw.rawContactId;
                row.dataId = c.getLong(2);
                row.dataVersion = c.getInt(3);
                row.data4 = c.getString(6);
                assertTrue(row.dataId > 0 && row.dataVersion >= 0);
                raw.addDataRow(row);
            } while (c.moveToNext());
            return contact;
        }
    }

    private void assertEmails(String... expected) {
        AndroidContactSnapshot contact = current();
        assertEquals(1 + expected.length, contact.getDataRowCount());
        List<String> emails = new ArrayList<>();
        for (DataRowSnapshot row : contact.rawContacts.get(0).dataRows) {
            if (Email.CONTENT_ITEM_TYPE.equals(row.mimeType)) emails.add(row.data1);
        }
        assertTrue(emails.containsAll(asList(expected)));
    }

    @Test public void onlySelectedFieldAddedAndReplayRejected() {
        AndroidContactSnapshot before = current();
        AndroidContactSnapshot older = current();
        String extra = "extra-" + email;
        older.rawContacts.get(0).dataRows.addAll(asList(
                row(Email.CONTENT_ITEM_TYPE, email.toUpperCase(java.util.Locale.ROOT)),
                row(Email.CONTENT_ITEM_TYPE, extra),
                row(Phone.CONTENT_ITEM_TYPE, "+1 (202) 555-0112"),
                row(Phone.CONTENT_ITEM_TYPE, "+12025550112"),
                row(Note.CONTENT_ITEM_TYPE, "ignored")));
        List<DataRowSnapshot> missing = ContactFieldRecovery.missing(older, before);
        assertEquals(2, missing.size());
        int index = Email.CONTENT_ITEM_TYPE.equals(missing.get(0).mimeType) ? 0 : 1;
        assertEquals(Phone.CONTENT_ITEM_TYPE, missing.get(1 - index).mimeType);
        List<DataRowSnapshot> selected = singletonList(missing.get(index));
        assertEquals(extra, selected.get(0).data1);
        assertTrue(ContactFieldRecovery.add(resolver, before, selected));
        assertFalse(ContactFieldRecovery.add(resolver, before, selected));
        assertFalse(ContactFieldRecovery.add(resolver, current(), selected));
        assertEmails(email, extra);
    }

    @Test public void recoveredPhoneStoredOnceAndFormattedReplayRejected() {
        DataRowSnapshot phone = row(Phone.CONTENT_ITEM_TYPE, "+1 (202) 555-0112");
        assertTrue(ContactFieldRecovery.add(resolver, current(), singletonList(phone)));
        AndroidContactSnapshot after = current();
        assertEquals(3, after.getDataRowCount());
        for (DataRowSnapshot stored : after.rawContacts.get(0).dataRows) {
            if (!Phone.CONTENT_ITEM_TYPE.equals(stored.mimeType)) continue;
            assertEquals(phone.data1, stored.data1);
            assertFalse(ContactFieldRecovery.add(resolver, after,
                    singletonList(row(Phone.CONTENT_ITEM_TYPE, "+12025550112"))));
            assertEquals(3, current().getDataRowCount());
            assertTrue(ContactFieldRecovery.add(resolver, after,
                    singletonList(row(Phone.CONTENT_ITEM_TYPE, "+12025550113"))));
            assertEquals(4, current().getDataRowCount());
            return;
        }
        fail("Missing recovered phone");
    }

    @Test public void normalizedPhoneMatchesNationalAndInternationalForms() {
        DataRowSnapshot national = row(Phone.CONTENT_ITEM_TYPE, "202-555-0112");
        national.data4 = "+12025550112";
        assertDuplicatePhones(national, row(Phone.CONTENT_ITEM_TYPE, national.data4), "");
    }

    @Test public void knownCountryMatchesTrunkPrefixWithoutNormalizedNumber() {
        assertDuplicatePhones(row(Phone.CONTENT_ITEM_TYPE, "020 7946 0123"),
                row(Phone.CONTENT_ITEM_TYPE, "+44 20 7946 0123"), "GB");
    }

    @Test public void unknownCountryDoesNotGuessFromSuffix() {
        AndroidContactSnapshot older = current();
        List<DataRowSnapshot> phones = asList(row(Phone.CONTENT_ITEM_TYPE, "020 7946 0123"),
                row(Phone.CONTENT_ITEM_TYPE, "+44 20 7946 0123"), row(Phone.CONTENT_ITEM_TYPE, "9460123"));
        older.rawContacts.get(0).dataRows.addAll(phones);
        assertEquals(phones, ContactFieldRecovery.missing(older, current()));
    }

    @Test public void unicodeFormattingPreservedAndReplayRejected() {
        DataRowSnapshot phone = row(Phone.CONTENT_ITEM_TYPE, "+۱ (۲۰۲) ۵۵۵-۰۱۱۲");
        assertTrue(ContactFieldRecovery.add(resolver, current(), singletonList(phone)));
        AndroidContactSnapshot after = current();
        for (DataRowSnapshot stored : after.rawContacts.get(0).dataRows)
            if (Phone.CONTENT_ITEM_TYPE.equals(stored.mimeType)) assertEquals(phone.data1, stored.data1);
        assertFalse(ContactFieldRecovery.add(resolver, after,
                singletonList(row(Phone.CONTENT_ITEM_TYPE, "+12025550112"))));
        assertEquals(3, current().getDataRowCount());
    }

    @Test public void unsafeAndContradictoryPhonesRejectedBeforeWrite() {
        AndroidContactSnapshot older = current();
        AndroidContactSnapshot before = current();
        for (String value : asList("*123#", "123;456", "123,456", "123 x456", "123\n456", "---", "+12025550112")) {
            DataRowSnapshot phone = row(Phone.CONTENT_ITEM_TYPE, value);
            phone.data4 = "+12025550113";
            older.rawContacts.get(0).addDataRow(phone);
            assertFalse(ContactFieldRecovery.add(resolver, before, singletonList(phone)));
        }
        assertTrue(ContactFieldRecovery.missing(older, before).isEmpty());
        assertEmails(email);
    }

    private void assertDuplicatePhones(DataRowSnapshot national, DataRowSnapshot international, String iso) {
        for (List<DataRowSnapshot> pair : asList(asList(national, international),
                asList(international, national))) {
            AndroidContactSnapshot before = current();
            AndroidContactSnapshot older = current();
            older.rawContacts.get(0).dataRows.addAll(pair);
            assertEquals(singletonList(pair.get(0)), ContactFieldRecovery.missing(older, before, iso));
            assertFalse(ContactFieldRecovery.add(resolver, before, pair, iso));
            assertEmails(email);

            DataRowSnapshot existing = pair.get(0);
            Uri uri = insert(Phone.CONTENT_ITEM_TYPE, existing.data1);
            AndroidContactSnapshot target = current();
            for (DataRowSnapshot stored : target.rawContacts.get(0).dataRows) {
                // Keep provider country detection out of the comparison.
                if (Phone.CONTENT_ITEM_TYPE.equals(stored.mimeType)) stored.data4 = existing.data4;
            }
            older.rawContacts.get(0).dataRows.remove(existing);
            assertTrue(ContactFieldRecovery.missing(older, target, iso).isEmpty());
            assertFalse(ContactFieldRecovery.add(resolver, target, singletonList(pair.get(1)), iso));
            assertEquals(1, resolver.delete(uri, null, null));
            assertEmails(email);
        }
    }

    @Test public void sameRowCountAfterEditStillInvalidatesSelection() {
        AndroidContactSnapshot before = current();
        ContentValues edit = new ContentValues();
        edit.put(Email.ADDRESS, "edited-" + email);
        assertEquals(1, resolver.update(emailUri, edit, null, null));
        List<DataRowSnapshot> selected = singletonList(row(Email.CONTENT_ITEM_TYPE, "extra-" + email));
        assertFalse(ContactFieldRecovery.add(resolver, before, selected));
        assertEmails("edited-" + email);
        assertTrue(ContactFieldRecovery.add(resolver, current(), selected));
    }

    @Test public void unsupportedFieldRejectsWholeSelection() {
        assertFalse(ContactFieldRecovery.add(resolver, current(), asList(
                row(Email.CONTENT_ITEM_TYPE, "extra-" + email), row(Note.CONTENT_ITEM_TYPE, "ignored"))));
        assertEmails(email);
    }

    @Test public void accountOrWrongContactRejected() {
        AndroidContactSnapshot target = current();
        List<DataRowSnapshot> selected = singletonList(row(Phone.CONTENT_ITEM_TYPE, "+12025550112"));
        target.rawContacts.get(0).accountType = "example.invalid";
        assertFalse(ContactFieldRecovery.add(resolver, target, selected));
        target.rawContacts.get(0).accountType = null;
        target.contactId++;
        assertFalse(ContactFieldRecovery.add(resolver, target, selected));
        assertEmails(email);
    }
}
