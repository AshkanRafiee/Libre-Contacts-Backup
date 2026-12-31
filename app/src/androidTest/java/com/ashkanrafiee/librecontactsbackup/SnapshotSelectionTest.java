package com.ashkanrafiee.librecontactsbackup;

import static org.junit.Assert.*;

import android.provider.ContactsContract.CommonDataKinds.GroupMembership;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot.GroupSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimContact;
import com.ashkanrafiee.librecontactsbackup.snapshot.SnapshotSelection;

import org.junit.Test;

import java.util.Collections;

public class SnapshotSelectionTest {
    private static AndroidContactsSnapshot snapshot(String title) {
        AndroidContactsSnapshot source = new AndroidContactsSnapshot();
        GroupSnapshot group = new GroupSnapshot();
        group.groupId = 1;
        group.title = title;
        group.sourceId = "remote";
        source.addGroup(group);
        AndroidContactSnapshot contact = new AndroidContactSnapshot(1, title);
        RawContactSnapshot raw = new RawContactSnapshot(1);
        raw.displayPhoto = new byte[]{42};
        DataRowSnapshot membership = new DataRowSnapshot(GroupMembership.CONTENT_ITEM_TYPE);
        membership.dataId = 1;
        membership.data1 = "1";
        raw.addDataRow(membership);
        DataRowSnapshot custom = new DataRowSnapshot("vendor/custom");
        custom.dataId = 2;
        custom.data1 = "1";
        custom.data15 = new byte[]{7};
        raw.addDataRow(custom);
        contact.addRawContact(raw);
        source.addContact(contact);
        source.addSimContact(new SimContact(title, "123"));
        return source;
    }

    @Test public void partialSelectionUsesEntriesEvenWhenIdsRepeat() {
        AndroidContactsSnapshot source = snapshot("Family");
        source.addContact(new AndroidContactSnapshot(1, "Other"));
        source.addGroup(new GroupSnapshot());
        AndroidContactsSnapshot result = SnapshotSelection.select(source, source.contacts.subList(0, 1));
        assertEquals(1, result.getContactCount());
        assertEquals(1, result.groups.size());
        assertEquals("Family", result.groupTitleFor("1"));
        assertEquals(0, result.getSimContactCount());
        assertTrue(SnapshotSelection.select(source, source.contacts.subList(1, 2)).groups.isEmpty());
        assertTrue(SnapshotSelection.select(source, Collections.emptyList()).contacts.isEmpty());
    }

    @Test public void mergeCopiesBinaryDataAndRemapsOnlyLocalReferences() {
        AndroidContactsSnapshot base = snapshot("Family"), extra = snapshot("Friends");
        AndroidContactsSnapshot result = SnapshotSelection.merge(base, extra, extra.contacts);
        assertEquals(2, result.getContactCount());
        assertEquals(2, result.getSimContactCount());
        assertEquals("Family", result.groupTitleFor("1"));
        AndroidContactSnapshot added = result.contacts.get(1);
        assertNotEquals(1L, added.contactId);
        RawContactSnapshot raw = added.rawContacts.get(0);
        assertNotEquals(1L, raw.rawContactId);
        DataRowSnapshot membership = raw.dataRows.get(0), custom = raw.dataRows.get(1);
        assertEquals(raw.rawContactId, membership.rawContactId);
        assertTrue(membership.dataId > 2 && custom.dataId > 2);
        assertNotEquals(membership.dataId, custom.dataId);
        assertEquals("Friends", result.groupTitleFor(membership.data1));
        assertEquals("remote", result.groups.get(1).sourceId);
        assertEquals("1", custom.data1);
        raw.displayPhoto[0] = custom.data15[0] = 0;
        RawContactSnapshot original = extra.contacts.get(0).rawContacts.get(0);
        assertEquals(42, original.displayPhoto[0]);
        assertEquals(7, original.dataRows.get(1).data15[0]);
        assertEquals("1", original.dataRows.get(0).data1);
        assertEquals(1L, extra.groups.get(0).groupId);
        assertNotSame(base.contacts.get(0), result.contacts.get(0));
    }

    @Test public void danglingMembershipsCannotBindAcrossBackups() {
        AndroidContactsSnapshot base = snapshot("Family"), extra = snapshot("Friends");
        base.groups.clear();
        AndroidContactsSnapshot result = SnapshotSelection.merge(base, extra, extra.contacts);
        assertNull(result.groupTitleFor("1"));
        result = SnapshotSelection.merge(extra, base, base.contacts);
        assertNull(result.groupTitleFor(result.contacts.get(1).rawContacts.get(0).dataRows.get(0).data1));
    }

    @Test public void simOnlyBackupKeepsTargetCardAndBaseSim() {
        AndroidContactsSnapshot extra = new AndroidContactsSnapshot();
        SimContact sim = new SimContact("SIM", "123");
        sim.slotIndex = 1;
        sim.subscriptionId = 4;
        extra.addSimContact(sim);
        AndroidContactsSnapshot result = SnapshotSelection.merge(snapshot("Base"), extra, extra.contacts);
        assertEquals("Base", result.simContacts.get(0).name);
        SimContact added = result.simContacts.get(1);
        assertNotSame(sim, added);
        assertEquals(1, added.slotIndex);
        assertEquals(4, added.subscriptionId);
    }
}
