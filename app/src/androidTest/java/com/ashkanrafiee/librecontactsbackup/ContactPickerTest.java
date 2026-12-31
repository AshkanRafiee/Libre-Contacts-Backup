package com.ashkanrafiee.librecontactsbackup;

import android.provider.ContactsContract.CommonDataKinds.Phone;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.PhoneIdentity;

import org.junit.Test;

import static org.junit.Assert.*;

public class ContactPickerTest {
    private static ContactPicker.Entry entry(String number, String normalized) {
        AndroidContactSnapshot contact = new AndroidContactSnapshot(1, "Ada");
        RawContactSnapshot raw = new RawContactSnapshot(2);
        DataRowSnapshot phone = new DataRowSnapshot(Phone.CONTENT_ITEM_TYPE);
        phone.data1 = number;
        phone.data4 = normalized;
        raw.addDataRow(phone);
        contact.addRawContact(raw);
        return new ContactPicker.Entry(contact, "Unnamed", "GB");
    }

    private static boolean matches(ContactPicker.Entry entry, String text) {
        return ContactPicker.matches(entry.search, text, PhoneIdentity.search(text),
                PhoneIdentity.of(text, null, "GB").international);
    }

    @Test public void searchBothDirectionsWithoutChangingLabel() {
        ContactPicker.Entry national = entry("۰۲۰ ۷۹۴۶ ۰۱۲۳", null);
        assertEquals("Ada\n\u2066۰۲۰ ۷۹۴۶ ۰۱۲۳\u2069", national.label);
        assertTrue(matches(national, "7946"));
        assertTrue(matches(national, "+44 20 7946 0123"));
        assertTrue(matches(entry("+44 20 7946 0123", null), "020 7946 0123"));
        assertTrue(matches(national, "ada"));
        assertFalse(matches(national, "bob"));
        assertFalse(matches(national, "bob 7946"));
        assertFalse(matches(national, "*7946#"));
    }

    @Test public void conflictingProviderNumberIsNotSearchable() {
        ContactPicker.Entry entry = entry("+44 20 7946 0123", "+12025550112");
        assertFalse(matches(entry, "+12025550112"));
        assertTrue(matches(entry, "۷۹۴۶"));
    }
}
