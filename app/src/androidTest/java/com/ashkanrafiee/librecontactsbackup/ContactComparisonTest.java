package com.ashkanrafiee.librecontactsbackup;

import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.compare;
import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.recoverMissing;
import static org.junit.Assert.*;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot.GroupSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Entry;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Status;

import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class ContactComparisonTest {
    private static DataRowSnapshot row(String kind, String value) {
        DataRowSnapshot row = new DataRowSnapshot("vnd.android.cursor.item/" + kind);
        row.data1 = value;
        return row;
    }

    private static AndroidContactSnapshot person(String name, DataRowSnapshot... rows) {
        AndroidContactSnapshot person = new AndroidContactSnapshot(1, name);
        RawContactSnapshot raw = new RawContactSnapshot(7);
        Collections.addAll(raw.dataRows, rows);
        person.addRawContact(raw);
        return person;
    }

    private static AndroidContactsSnapshot book(AndroidContactSnapshot... people) {
        AndroidContactsSnapshot book = new AndroidContactsSnapshot();
        Collections.addAll(book.contacts, people);
        return book;
    }

    @Test public void sharedAndConflictingKeysNeverPickFirstOrLast() {
        AndroidContactSnapshot a = person("A", row("phone_v2", "123"));
        AndroidContactSnapshot b = person("B", row("phone_v2", "123"));
        AndroidContactSnapshot c = person("C", row("email_v2", "c@example.org"));
        AndroidContactSnapshot both = person("A", row("phone_v2", "123"), row("email_v2", "C@example.org"));
        for (AndroidContactsSnapshot many : new AndroidContactsSnapshot[]{book(a, b), book(c, a)}) {
            for (Entry entry : compare(many, book(both))) {
                assertEquals(Status.REVIEW, entry.status);
                assertNotNull(entry.before);
                assertNull(entry.after);
            }
            assertEquals(Status.REVIEW, compare(book(both), many).get(0).status);
        }
    }

    @Test public void nameOnlyRequiresReviewAndDeviceIdsDoNotMatchPeople() {
        AndroidContactSnapshot a = person("A"), b = person("B");
        assertEquals(Status.REVIEW, compare(book(a), book(person("a"))).get(0).status);
        List<Entry> entries = compare(book(a), book(b));
        assertEquals(Status.MISSING, entries.get(0).status);
        assertEquals(Status.ADDED, entries.get(1).status);
    }

    @Test public void newNamesakeDoesNotDisappearBehindConfirmedMatch() {
        AndroidContactSnapshot a = person("A", row("phone_v2", "123"));
        AndroidContactSnapshot b = person("A", row("phone_v2", "456"));
        List<Entry> entries = compare(book(a), book(a, b));
        assertEquals(Status.UNCHANGED, entries.get(0).status);
        assertEquals(Status.ADDED, entries.get(1).status);
        assertSame(b, entries.get(1).after);
    }

    @Test public void sourceIdsOnlyMatchInsideSameAccount() {
        AndroidContactSnapshot a = person("A", row("phone_v2", "123"));
        AndroidContactSnapshot b = person("B", row("phone_v2", "456"));
        for (RawContactSnapshot raw : new RawContactSnapshot[]{a.rawContacts.get(0), b.rawContacts.get(0)}) {
            raw.sourceId = "1";
            raw.accountType = "sync";
            raw.accountName = "first";
        }
        Entry entry = compare(book(a), book(b)).get(0);
        assertEquals(Status.MODIFIED, entry.status);
        assertTrue(entry.removed.contains("Phone: 123"));
        assertTrue(entry.added.contains("Phone: 456"));
        b.rawContacts.get(0).accountName = "second";
        assertEquals(Status.MISSING, compare(book(a), book(b)).get(0).status);
    }

    @Test public void comparesActualPhotoBytesAndGroupTitlesIgnoringProviderChurn() {
        AndroidContactSnapshot a = person("A", row("phone_v2", "+1 (234)"), row("group_membership", "5"));
        AndroidContactSnapshot b = person("A", row("group_membership", "9"), row("phone_v2", "+1234"));
        b.rawContacts.get(0).dataRows.get(1).data4 = "+1234";
        a.rawContacts.get(0).displayPhoto = new byte[]{1, 0};
        b.rawContacts.get(0).displayPhoto = new byte[]{1, 0};
        AndroidContactsSnapshot old = book(a), recent = book(b);
        GroupSnapshot left = new GroupSnapshot(), right = new GroupSnapshot();
        left.groupId = 5; right.groupId = 9;
        left.title = right.title = "Friends";
        old.addGroup(left); recent.addGroup(right);
        assertEquals(Status.UNCHANGED, compare(old, recent).get(0).status);
        right.title = "Work";
        b.rawContacts.get(0).displayPhoto[1]++;
        Entry entry = compare(old, recent).get(0);
        assertEquals(Status.MODIFIED, entry.status);
        assertTrue(entry.removed.contains("Photo"));
        assertTrue(entry.removed.contains("Group: Friends"));
        assertTrue(entry.added.contains("Group: Work"));
    }

    @Test public void recoveryIsDetachedIdempotentAndDropsOldLinksAndMetadata() {
        DataRowSnapshot note = row("note", "Remember");
        note.dataId = 99; note.isPrimary = 1;
        DataRowSnapshot photo = row("photo", null);
        photo.data14 = "12"; photo.data15 = new byte[]{42};
        AndroidContactSnapshot old = person("A", row("phone_v2", "123-456"), row("group_membership", "5"),
                row("app-link", "foreign"), note, photo);
        AndroidContactSnapshot recent = person("A", row("phone_v2", "123456"));
        AndroidContactSnapshot recovered = recoverMissing(old, recent);
        List<DataRowSnapshot> rows = recovered.rawContacts.get(0).dataRows;
        assertEquals(3, rows.size());
        assertEquals(3, recoverMissing(old, recovered).getDataRowCount());
        assertEquals("Remember", rows.get(1).data1);
        assertEquals(0, rows.get(1).dataId);
        assertEquals(0, rows.get(1).isPrimary);
        assertEquals(7, rows.get(1).rawContactId);
        assertNull(rows.get(2).data14);
        rows.get(2).data15[0] = 0;
        assertEquals(42, photo.data15[0]);
        rows.get(0).data1 = "changed";
        assertEquals("123456", recent.rawContacts.get(0).dataRows.get(0).data1);
        assertEquals(1, recent.getDataRowCount());
    }
}
