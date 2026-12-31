package com.ashkanrafiee.librecontactsbackup;

import static com.ashkanrafiee.librecontactsbackup.snapshot.ExactContacts.pairs;
import static org.junit.Assert.*;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot.GroupSnapshot;

import java.util.Collections;
import java.util.Map;
import org.junit.Test;

public class ExactContactsTest {
    private final AndroidContactsSnapshot older = new AndroidContactsSnapshot();
    private final AndroidContactsSnapshot newer = new AndroidContactsSnapshot();

    private static AndroidContactSnapshot add(AndroidContactsSnapshot book, long id) {
        AndroidContactSnapshot contact = new AndroidContactSnapshot(id, "Sam");
        RawContactSnapshot raw = new RawContactSnapshot(id);
        raw.displayPhoto = new byte[]{3, 4};
        DataRowSnapshot custom = new DataRowSnapshot("vendor/custom");
        custom.dataId = id;
        custom.data14 = "Aa";
        custom.data15 = new byte[]{1, 2};
        raw.addDataRow(custom);
        DataRowSnapshot photo = new DataRowSnapshot("vnd.android.cursor.item/photo");
        photo.data14 = Long.toString(id);
        photo.data15 = new byte[]{5};
        raw.addDataRow(photo);
        contact.addRawContact(raw);
        contact.addRawContact(new RawContactSnapshot());
        book.addContact(contact);
        return contact;
    }

    @Test public void consumesDuplicatesInOrderIgnoringLocalIdsHistoryAndOrdering() {
        AndroidContactSnapshot first = add(older, 1), second = add(older, 2);
        add(older, 3);
        AndroidContactSnapshot next = add(newer, 4), last = add(newer, 5);
        RawContactSnapshot raw = next.rawContacts.get(0);
        raw.timesContacted = 10;
        raw.accountName = "";
        DataRowSnapshot row = raw.dataRows.get(0);
        row.dataVersion = row.timesUsed = 9;
        row.lastTimeUsed = 55;
        row.data1 = "";
        Collections.reverse(raw.dataRows);
        Collections.reverse(next.rawContacts);
        Map<AndroidContactSnapshot, AndroidContactSnapshot> matches = pairs(older, newer);
        assertEquals(2, matches.size());
        assertSame(next, matches.get(first));
        assertSame(last, matches.get(second));
        assertSame(row, next.rawContacts.get(1).dataRows.get(1));
    }

    @Test public void countsRowsAndRawsWithinTheirParents() {
        add(older, 1);
        AndroidContactSnapshot contact = add(newer, 2);
        RawContactSnapshot raw = contact.rawContacts.get(0);
        raw.addDataRow(raw.dataRows.get(0));
        assertTrue(pairs(older, newer).isEmpty());
        raw.dataRows.remove(2);
        contact.addRawContact(new RawContactSnapshot());
        assertTrue(pairs(older, newer).isEmpty());
        contact.rawContacts.remove(2);
        contact.rawContacts.get(1).addDataRow(raw.dataRows.remove(0));
        assertTrue(pairs(older, newer).isEmpty());
    }

    @Test public void checksFullValuesEvenWhenHashesCollide() {
        add(older, 1);
        RawContactSnapshot raw = add(newer, 2).rawContacts.get(0);
        DataRowSnapshot row = raw.dataRows.get(0);
        row.data14 = "BB"; // Same String hash as Aa.
        assertTrue(pairs(older, newer).isEmpty());
        row.data14 = "Aa";
        row.data15[0]++;
        assertTrue(pairs(older, newer).isEmpty());
        row.data15[0]--;
        raw.displayPhoto[0]++;
        assertTrue(pairs(older, newer).isEmpty());
        raw.displayPhoto[0]--;
        raw.dataRows.get(1).data15[0]++;
        assertTrue(pairs(older, newer).isEmpty());
    }

    private static GroupSnapshot group(AndroidContactsSnapshot book, long id) {
        GroupSnapshot group = new GroupSnapshot();
        group.groupId = id;
        group.title = "Friends";
        book.addGroup(group);
        return group;
    }

    private static void member(AndroidContactsSnapshot book, long id) {
        DataRowSnapshot row = new DataRowSnapshot("vnd.android.cursor.item/group_membership");
        row.data1 = Long.toString(id);
        add(book, id).rawContacts.get(0).addDataRow(row);
    }

    @Test public void requiresUniqueGroupTitleAndAccountWithinEachSnapshot() {
        member(older, 1);
        member(newer, 2);
        assertTrue(pairs(older, newer).isEmpty());
        group(older, 1);
        GroupSnapshot recent = group(newer, 2);
        assertEquals(1, pairs(older, newer).size());
        recent.accountName = "work";
        assertTrue(pairs(older, newer).isEmpty());
        recent.accountName = null;
        recent.title = "Family";
        assertTrue(pairs(older, newer).isEmpty());
        recent.title = "Friends";
        GroupSnapshot duplicate = group(newer, 3);
        assertTrue(pairs(older, newer).isEmpty());
        duplicate.title = "Family";
        duplicate.groupId = 2;
        assertTrue(pairs(older, newer).isEmpty());
    }
}
