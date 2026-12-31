package com.ashkanrafiee.librecontactsbackup;

import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.compare;
import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.candidates;
import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.describe;
import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.missingFromPhone;
import static com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.recoverMissing;
import static org.junit.Assert.*;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot.GroupSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Entry;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Status;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison.Reason;

import java.util.Arrays;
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

    @Test public void identicalAddressBooksNeedNoReviewEvenWithSharedNumbersOrNoIdentifiers() throws Exception {
        AndroidContactsSnapshot older = book(), newer = book();
        for (int i = 0; i < 767; i++) {
            String name = "Test " + i;
            String phone = "555" + (i < 12 ? i / 2 : i);
            AndroidContactSnapshot copy = i >= 756 ? person(name) : person(name, row("phone_v2", phone));
            older.addContact(AndroidContactSnapshot.fromJson(copy.toJson()));
            copy.contactId = i + 1000;
            newer.addContact(copy);
        }
        Collections.reverse(newer.contacts);
        List<Entry> entries = compare(older, newer);
        assertEquals(767, entries.size());
        for (Entry entry : entries) assertEquals(Status.UNCHANGED, entry.status);
    }

    @Test public void identicalCopiesAreConsumedOnceAndNeverAuthorizeRecovery() {
        AndroidContactSnapshot first = person("One", row("phone_v2", "123"));
        AndroidContactSnapshot second = person("One", row("phone_v2", "123"));
        List<Entry> less = compare(book(first, second), book(first));
        assertEquals(Status.UNCHANGED, less.get(0).status);
        assertEquals(Status.MISSING, less.get(1).status);
        assertEquals(Status.ADDED, compare(book(first), book(first, second)).get(1).status);
        AndroidContactSnapshot changed = person("Other", row("phone_v2", "123"));
        Entry ambiguous = compare(book(first, second), book(first, changed)).get(1);
        assertEquals(Status.REVIEW, ambiguous.status);
        assertEquals(Reason.PHONE, ambiguous.reason);
        assertNull(ambiguous.after);
    }

    @Test public void nameReviewDoesNotOfferAlreadyPairedContact() {
        AndroidContactSnapshot paired = person("A", row("phone_v2", "123"));
        AndroidContactSnapshot old = person("B", row("phone_v2", "123"));
        AndroidContactSnapshot other = person("B", row("phone_v2", "456"));
        AndroidContactsSnapshot recent = book(paired, other);
        assertEquals(Reason.NAME, compare(book(paired, old), recent).get(1).reason);
        assertEquals(Collections.singletonList(other), candidates(old, recent, "", Collections.singleton(paired)));
    }

    @Test public void serviceCodesAndPlaceholdersCannotIdentifyPeople() {
        for (String value : new String[]{"*123#", "unknown", "-", "123;456", "123,456"}) {
            AndroidContactsSnapshot old = book(person("Old", row("phone_v2", value)));
            AndroidContactsSnapshot recent = book(person("New", row("phone_v2", value)));
            assertEquals(Status.MISSING, compare(old, recent).get(0).status);
        }
    }

    @Test public void iranianNumberFormatsAgreeAcrossDiffPreflightAndMergeWithoutRewriting() {
        AndroidContactSnapshot current = person("Example", row("phone_v2", "+989123456789"));
        for (String format : new String[]{"09123456789", "۰۹۱۲۳۴۵۶۷۸۹", "٠٩١٢٣٤٥٦٧٨٩", "00989123456789", "（۰۹۱۲）۳۴۵–۶۷۸۹"}) {
            AndroidContactSnapshot previous = person("Example", row("phone_v2", format));
            assertEquals(format, Status.UNCHANGED, compare(book(previous), book(current), "IR").get(0).status);
            assertTrue(missingFromPhone(book(previous), book(current), "IR").isEmpty());
            assertEquals(1, recoverMissing(previous, current, book(current), "IR").getDataRowCount());
            assertEquals(format, previous.rawContacts.get(0).dataRows.get(0).data1);
        }
        AndroidContactSnapshot local = person("Example", row("phone_v2", "09123456789"));
        assertEquals(Reason.NAME, compare(book(local), book(current), "").get(0).reason);
    }

    @Test public void duplicatePreflightExcludesNamesakesAndAmbiguousNumbers() {
        AndroidContactSnapshot missing = person("Missing", row("phone_v2", "3322"));
        AndroidContactsSnapshot backup = book(person("Alex"), missing, person("B", row("phone_v2", "55-55")));
        AndroidContactsSnapshot phone = book(person("alex"), person("C", row("phone_v2", "5555")),
                person("D", row("phone_v2", "5555")));
        assertEquals(Collections.singletonList(missing), missingFromPhone(backup, phone));
        assertEquals(backup.contacts, missingFromPhone(backup, book()));
    }

    @Test public void candidatesPreferEverySharedIdentityOverNamesakesAndPreserveOrder() {
        AndroidContactSnapshot before = person("Sam", row("phone_v2", "123"), row("email_v2", "s@example.org"));
        AndroidContactSnapshot a = person("Sam"), b = person(" sam ");
        AndroidContactSnapshot c = person("C", row("email_v2", "S@example.org"), row("phone_v2", "123"));
        AndroidContactSnapshot d = person("D", row("phone_v2", "123"));
        assertEquals(Arrays.asList(c, d), candidates(before, book(a, c, b, d)));
        assertEquals(Arrays.asList(b, a), candidates(before, book(b, a)));
        assertTrue(candidates(person(""), book(person(""))).isEmpty());
    }

    @Test public void normalizedPhoneMatchesInternationalNumberButNeverBreaksTies() {
        DataRowSnapshot local = row("phone_v2", "020 7946 0018");
        local.data4 = "+442079460018";
        AndroidContactSnapshot before = person("Old", local);
        AndroidContactSnapshot international = person("New", row("phone_v2", "+44 20 7946 0018"));
        AndroidContactSnapshot domestic = person("Other", row("phone_v2", "02079460018"));
        assertSame(international, compare(book(before), book(international)).get(0).after);
        assertEquals(1, recoverMissing(before, international).getDataRowCount());
        assertEquals(1, recoverMissing(international, before).getDataRowCount());
        AndroidContactsSnapshot newer = book(international, domestic);
        assertEquals(Arrays.asList(international, domestic), candidates(before, newer));
        assertEquals(Status.REVIEW, compare(book(before), newer).get(0).status);
        assertEquals(Status.REVIEW, compare(newer, book(before)).get(0).status);
        domestic.rawContacts.get(0).dataRows.get(0).data4 = "+12079460018";
        assertEquals(Status.REVIEW, compare(book(before), book(domestic)).get(0).status);
        domestic.rawContacts.get(0).dataRows.get(0).data4 = local.data4;
        assertEquals(Status.REVIEW, compare(book(international), book(before, domestic)).get(0).status);
    }

    @Test public void invalidNormalizedPhoneCannotLinkUnrelatedContacts() {
        DataRowSnapshot phone = row("phone_v2", "777");
        AndroidContactSnapshot before = person("A", phone);
        for (String invalid : new String[]{"12345678", "+0123456789", "+1234567890123456", "+1", "+44 1234"}) {
            phone.data4 = invalid;
            AndroidContactsSnapshot newer = book(person("B", row("phone_v2", invalid)));
            assertTrue(candidates(before, newer).isEmpty());
            assertEquals(Status.MISSING, compare(book(before), newer).get(0).status);
        }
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
        assertEquals(Arrays.asList("Display name: A", "Photo", "Phone: +1 (234)", "Group: Friends"), describe(a, old));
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
        assertNotEquals(0, rows.get(1).dataId);
        assertNotEquals(99, rows.get(1).dataId);
        assertNotEquals(rows.get(1).dataId, rows.get(2).dataId);
        assertEquals(0, rows.get(1).isPrimary);
        assertEquals(7, rows.get(1).rawContactId);
        assertNull(rows.get(2).data14);
        rows.get(2).data15[0] = 0;
        assertEquals(42, photo.data15[0]);
        rows.get(0).data1 = "changed";
        assertEquals("123456", recent.rawContacts.get(0).dataRows.get(0).data1);
        assertEquals(1, recent.getDataRowCount());
    }

    @Test public void recoveryReservesIdsAcrossDestinationAndKeepsCorrectParent() {
        AndroidContactSnapshot other = person("Other", row("note", "Other note"));
        other.rawContacts.get(0).rawContactId = -1;
        other.rawContacts.get(0).dataRows.get(0).dataId = -3;
        AndroidContactSnapshot current = person("A", row("phone_v2", "123"));
        current.rawContacts.get(0).accountType = "sync";
        current.rawContacts.get(0).dataRows.get(0).dataId = -2;
        AndroidContactSnapshot old = person("A", row("note", "Old note"), row("website", "example.org"));
        AndroidContactSnapshot result = recoverMissing(old, current, book(current, other));
        assertEquals(7, result.rawContacts.get(0).rawContactId);
        assertEquals(-2, result.rawContacts.get(0).dataRows.get(0).dataId);
        RawContactSnapshot local = result.rawContacts.get(1);
        assertTrue(local.rawContactId < -3);
        assertEquals(2, local.dataRows.size());
        for (DataRowSnapshot row : local.dataRows) {
            assertEquals(local.rawContactId, row.rawContactId);
            assertTrue(row.dataId < -3);
        }
        assertNotEquals(local.dataRows.get(0).dataId, local.dataRows.get(1).dataId);
    }
}
