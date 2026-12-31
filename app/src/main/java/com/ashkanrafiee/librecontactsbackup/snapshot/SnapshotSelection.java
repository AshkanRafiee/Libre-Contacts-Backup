package com.ashkanrafiee.librecontactsbackup.snapshot;

import android.provider.ContactsContract.CommonDataKinds.GroupMembership;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot.GroupSnapshot;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SnapshotSelection {
    private SnapshotSelection() {}

    /**
     * Copies distinct source entries in selection order. Only a complete selection
     * (including an empty list for a SIM-only backup) carries SIM and unused groups.
     */
    public static AndroidContactsSnapshot select(AndroidContactsSnapshot source,
                                                  List<AndroidContactSnapshot> selected) {
        AndroidContactsSnapshot result = new AndroidContactsSnapshot();
        Set<AndroidContactSnapshot> remaining = new HashSet<>(source.contacts);
        Set<Long> referenced = new HashSet<>();
        for (AndroidContactSnapshot contact : selected) {
            if (!remaining.remove(contact)) throw new IllegalArgumentException("Invalid contact selection");
            AndroidContactSnapshot copy = new AndroidContactSnapshot(contact.contactId, contact.displayName);
            for (RawContactSnapshot raw : contact.rawContacts) {
                RawContactSnapshot target = new RawContactSnapshot(raw.rawContactId);
                target.displayName = raw.displayName;
                target.accountName = raw.accountName;
                target.accountType = raw.accountType;
                target.dataSet = raw.dataSet;
                target.sourceId = raw.sourceId;
                target.starred = raw.starred;
                target.timesContacted = raw.timesContacted;
                target.customRingtone = raw.customRingtone;
                target.sendToVoicemail = raw.sendToVoicemail;
                target.displayPhoto = raw.displayPhoto == null ? null : raw.displayPhoto.clone();
                for (DataRowSnapshot row : raw.dataRows) {
                    target.addDataRow(copyRow(row, raw.rawContactId));
                    Long id = groupId(row);
                    if (id != null) referenced.add(id);
                }
                copy.addRawContact(target);
            }
            result.addContact(copy);
        }
        for (GroupSnapshot group : source.groups) {
            if (!remaining.isEmpty() && !referenced.contains(group.groupId)) continue;
            GroupSnapshot copy = new GroupSnapshot();
            copy.groupId = group.groupId;
            copy.title = group.title;
            copy.accountName = group.accountName;
            copy.accountType = group.accountType;
            copy.dataSet = group.dataSet;
            copy.sourceId = group.sourceId;
            result.addGroup(copy);
        }
        if (remaining.isEmpty()) {
            for (SimContact sim : source.simContacts) {
                SimContact copy = new SimContact(sim.name, sim.number);
                copy.subscriptionId = sim.subscriptionId;
                copy.slotIndex = sim.slotIndex;
                result.addSimContact(copy);
            }
        }
        return result;
    }

    /** Appends selected extra entries without deduplication. Base IDs stay intact. */
    public static AndroidContactsSnapshot merge(AndroidContactsSnapshot base,
                                                 AndroidContactsSnapshot extra,
                                                 List<AndroidContactSnapshot> selected) {
        AndroidContactsSnapshot result = select(base, base.contacts);
        AndroidContactsSnapshot added = select(extra, selected);
        Ids contacts = new Ids(), raws = new Ids(), rows = new Ids(), groups = new Ids();
        for (GroupSnapshot group : result.groups) groups.used.add(group.groupId);
        for (AndroidContactSnapshot contact : result.contacts) {
            contacts.used.add(contact.contactId);
            for (RawContactSnapshot raw : contact.rawContacts) {
                raws.used.add(raw.rawContactId);
                for (DataRowSnapshot row : raw.dataRows) {
                    rows.used.add(row.dataId);
                    // A dangling membership must never bind to an unrelated appended group.
                    Long id = groupId(row);
                    if (id != null) groups.used.add(id);
                }
            }
        }
        Map<Long, Long> mapped = new HashMap<>();
        for (GroupSnapshot group : added.groups) {
            long id = groups.next();
            if (mapped.put(group.groupId, id) != null) {
                throw new IllegalArgumentException("Ambiguous group ID");
            }
            group.groupId = id;
        }
        for (AndroidContactSnapshot contact : added.contacts) {
            contact.contactId = contacts.next();
            for (RawContactSnapshot raw : contact.rawContacts) {
                raw.rawContactId = raws.next();
                for (DataRowSnapshot row : raw.dataRows) {
                    row.rawContactId = raw.rawContactId;
                    row.dataId = rows.next();
                    Long id = groupId(row);
                    if (id != null) row.data1 = mapped.computeIfAbsent(id, key -> groups.next()).toString();
                }
            }
        }
        result.contacts.addAll(added.contacts);
        result.groups.addAll(added.groups);
        result.simContacts.addAll(added.simContacts);
        return result;
    }

    private static final class Ids {
        final Set<Long> used = new HashSet<>();
        long candidate = 1;

        long next() {
            while (used.contains(candidate)) candidate++;
            return candidate++;
        }
    }

    private static Long groupId(DataRowSnapshot row) {
        if (!GroupMembership.CONTENT_ITEM_TYPE.equals(row.mimeType) || row.data1 == null) return null;
        try {
            return Long.valueOf(row.data1.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    // Copy directly: JSON omits row ownership and would Base64-encode every photo.
    private static DataRowSnapshot copyRow(DataRowSnapshot row, long rawId) {
        DataRowSnapshot copy = new DataRowSnapshot(row.mimeType);
        copy.dataId = row.dataId;
        copy.rawContactId = rawId;
        copy.data1 = row.data1;
        copy.data2 = row.data2;
        copy.data3 = row.data3;
        copy.data4 = row.data4;
        copy.data5 = row.data5;
        copy.data6 = row.data6;
        copy.data7 = row.data7;
        copy.data8 = row.data8;
        copy.data9 = row.data9;
        copy.data10 = row.data10;
        copy.data11 = row.data11;
        copy.data12 = row.data12;
        copy.data13 = row.data13;
        copy.data14 = row.data14;
        copy.data15 = row.data15 == null ? null : row.data15.clone();
        copy.isPrimary = row.isPrimary;
        copy.isSuperPrimary = row.isSuperPrimary;
        copy.dataVersion = row.dataVersion;
        copy.isReadOnly = row.isReadOnly;
        copy.timesUsed = row.timesUsed;
        copy.lastTimeUsed = row.lastTimeUsed;
        copy.customRingtone = row.customRingtone;
        return copy;
    }
}
