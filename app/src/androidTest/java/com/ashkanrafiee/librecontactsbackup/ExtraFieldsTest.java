package com.ashkanrafiee.librecontactsbackup;

import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.compare;
import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.recoverMissing;
import static org.junit.Assert.*;

import android.util.Base64;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Entry;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Status;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class ExtraFieldsTest {
    private static DataRowSnapshot extra(String first, String last, String payload) {
        DataRowSnapshot row = new DataRowSnapshot("vnd.android.cursor.item/vnd.example.extra");
        row.data1 = first;
        row.data14 = last;
        if (payload != null) row.data15 = payload.getBytes(StandardCharsets.UTF_8);
        return row;
    }

    private static RawContactSnapshot raw(DataRowSnapshot... extras) {
        RawContactSnapshot raw = new RawContactSnapshot(7);
        DataRowSnapshot phone = new DataRowSnapshot("vnd.android.cursor.item/phone_v2");
        phone.data1 = "+12025550123";
        raw.addDataRow(phone);
        Collections.addAll(raw.dataRows, extras);
        return raw;
    }

    private static AndroidContactsSnapshot book(RawContactSnapshot raw) {
        AndroidContactSnapshot contact = new AndroidContactSnapshot(1, "Sam");
        contact.addRawContact(raw);
        AndroidContactsSnapshot book = new AndroidContactsSnapshot();
        book.addContact(contact);
        return book;
    }

    private static Entry modified(RawContactSnapshot before, RawContactSnapshot after) {
        List<Entry> entries = compare(book(before), book(after));
        assertEquals(1, entries.size());
        Entry entry = entries.get(0);
        assertEquals(Status.MODIFIED, entry.status);
        assertFalse(entry.removed.isEmpty() && entry.added.isEmpty());
        return entry;
    }

    private static void checkChanges(DataRowSnapshot before, DataRowSnapshot after) {
        Entry addition = modified(raw(), raw(before));
        Entry edit = modified(raw(before), raw(after));
        Entry removal = modified(raw(after), raw());
        assertFalse(addition.added.isEmpty());
        assertFalse(edit.removed.isEmpty());
        assertFalse(edit.added.isEmpty());
        assertFalse(removal.removed.isEmpty());
        if (before.data15 == null) return;
        for (Entry entry : Arrays.asList(addition, edit, removal)) {
            String labels = entry.removed.toString() + entry.added;
            for (byte[] bytes : new byte[][]{before.data15, after.data15}) {
                assertFalse(labels.contains(new String(bytes, StandardCharsets.UTF_8)));
                assertFalse(labels.contains(Base64.encodeToString(bytes, Base64.NO_WRAP)));
                assertFalse(labels.contains(Arrays.toString(bytes)));
            }
        }
    }

    @Test public void unknownTextFieldsAreComparedIndependently() {
        checkChanges(extra("old", null, null), extra("new", null, null));
        checkChanges(extra(null, "old", null), extra(null, "new", null));
    }

    @Test public void binaryOnlyRowsShowChangesWithoutExposingPayloads() {
        checkChanges(extra(null, null, "private-old"), extra(null, null, "private-new"));
    }

    @Test public void customFieldsStayPrivateAndAreNotTransferredByFieldRecovery() {
        RawContactSnapshot source = raw(extra("private-value", "private-id", null));
        Entry change = modified(source, raw());
        assertEquals(Collections.singletonList("Additional contact data"), change.removed);
        assertEquals(1, recoverMissing(change.before, change.after).getDataRowCount());
    }

    @Test public void sameValuesFromDifferentAppsAreDifferentFields() {
        DataRowSnapshot first = extra("same", null, null), second = extra("same", null, null);
        second.mimeType = "vnd.android.cursor.item/vnd.other.extra";
        modified(raw(first), raw(second));
    }

    @Test public void duplicateCountsMatterButRowOrderDoesNot() {
        DataRowSnapshot a = extra("A", null, null), copy = extra("A", null, null);
        DataRowSnapshot b = extra(null, "B", null);
        assertFalse(modified(raw(a, b), raw(a, b, copy)).added.isEmpty());
        assertFalse(modified(raw(a, b, copy), raw(a, b)).removed.isEmpty());
        Entry reordered = compare(book(raw(a, b, copy)), book(raw(b, copy, a))).get(0);
        assertEquals(Status.UNCHANGED, reordered.status);
        assertTrue(reordered.added.isEmpty() && reordered.removed.isEmpty());
    }

    @Test public void phonePreferenceFlagsAreComparedIndependently() {
        RawContactSnapshot primary = raw(), preferred = raw();
        primary.dataRows.get(0).isPrimary = 1;
        preferred.dataRows.get(0).isPrimary = 1;
        preferred.dataRows.get(0).isSuperPrimary = 1;
        modified(raw(), primary);
        modified(primary, preferred);
    }

    @Test public void ringtoneAndVoicemailAreComparedIndependently() {
        RawContactSnapshot ringtone = raw(), voicemail = raw();
        ringtone.customRingtone = "content://media/internal/audio/media/42";
        voicemail.sendToVoicemail = 1;
        modified(raw(), ringtone);
        modified(raw(), voicemail);
    }

    @Test public void movingFieldBetweenLinkedRecordsIsVisible() {
        DataRowSnapshot field = extra("hidden", null, null);
        AndroidContactsSnapshot left = book(raw(field)), right = book(raw());
        left.contacts.get(0).addRawContact(new RawContactSnapshot(8));
        RawContactSnapshot second = new RawContactSnapshot(8);
        second.addDataRow(field);
        right.contacts.get(0).addRawContact(second);
        assertEquals(Status.MODIFIED, compare(left, right).get(0).status);
    }

    @Test public void unresolvedGroupsAreNotSilentlyEqual() {
        DataRowSnapshot group = new DataRowSnapshot("vnd.android.cursor.item/group_membership");
        group.data1 = "9";
        assertEquals(Status.REVIEW, compare(book(raw(group)), book(raw(group))).get(0).status);
    }

    @Test public void rowEditDoesNotReportUnchangedRingtone() {
        DataRowSnapshot first = extra("a", null, null), second = extra("b", null, null);
        first.customRingtone = second.customRingtone = "content://media/42";
        Entry entry = modified(raw(first), raw(second));
        assertFalse(entry.removed.contains("Custom ringtone"));
        assertFalse(entry.added.contains("Custom ringtone"));
    }
}
