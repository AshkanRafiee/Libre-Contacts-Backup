package com.ashkanrafiee.librecontactsbackup.snapshot;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot.GroupSnapshot;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Exact content matches, independent of provider IDs, usage history and ordering. */
public final class ExactContacts {
    private ExactContacts() {}

    /** Pair equal copies in snapshot order, consuming each newer contact once. */
    public static Map<AndroidContactSnapshot, AndroidContactSnapshot> pairs(
            AndroidContactsSnapshot older, AndroidContactsSnapshot newer) {
        Map<List<?>, ArrayDeque<AndroidContactSnapshot>> available = new HashMap<>();
        Map<String, List<String>> groups = groups(newer);
        for (AndroidContactSnapshot contact : newer.contacts) {
            List<?> key = key(contact, groups);
            if (key != null) available.computeIfAbsent(key, k -> new ArrayDeque<>()).add(contact);
        }
        Map<AndroidContactSnapshot, AndroidContactSnapshot> matches = new LinkedHashMap<>();
        groups = groups(older);
        for (AndroidContactSnapshot contact : older.contacts) {
            ArrayDeque<AndroidContactSnapshot> copies = available.get(key(contact, groups));
            if (copies != null && !copies.isEmpty()) matches.put(contact, copies.remove());
        }
        return matches;
    }

    static Map<String, List<String>> groups(AndroidContactsSnapshot snapshot) {
        Map<String, List<String>> byId = new HashMap<>();
        Set<List<String>> seen = new HashSet<>(), ambiguous = new HashSet<>();
        for (GroupSnapshot group : snapshot.groups) {
            String id = Long.toString(group.groupId);
            List<String> key = Arrays.asList(text(group.title), text(group.accountName),
                    text(group.accountType), text(group.dataSet));
            if (!seen.add(key)) ambiguous.add(key);
            if (byId.containsKey(id) || group.groupId <= 0 || text(group.title).trim().isEmpty()) {
                byId.put(id, null);
            } else {
                byId.put(id, key);
            }
        }
        byId.values().removeAll(ambiguous);
        return byId;
    }

    // Count at both levels: moving a row between accounts changes the contact.
    private static List<?> key(AndroidContactSnapshot contact, Map<String, List<String>> groups) {
        Map<List<?>, Integer> raws = new HashMap<>();
        for (RawContactSnapshot raw : contact.rawContacts) {
            Map<List<?>, Integer> rows = new HashMap<>();
            for (DataRowSnapshot row : raw.dataRows) {
                Object primary = text(row.data1);
                if ("vnd.android.cursor.item/group_membership".equals(row.mimeType)) {
                    List<String> group = groups.get(text(row.data1).trim());
                    if (group == null) return null;
                    primary = group;
                }
                List<Object> fields = rowValues(row, primary, false);
                fields.add(row.isPrimary);
                fields.add(row.isSuperPrimary);
                fields.add(text(row.customRingtone));
                rows.merge(fields, 1, Integer::sum);
            }
            raws.merge(Arrays.asList(text(raw.displayName), text(raw.accountName), text(raw.accountType),
                    text(raw.dataSet), raw.starred, text(raw.customRingtone), raw.sendToVoicemail,
                    bytes(raw.displayPhoto), rows), 1, Integer::sum);
        }
        return Arrays.asList(text(contact.displayName), raws);
    }

    // Compare all captured columns, including those belonging to unfamiliar apps.
    static List<Object> rowValues(DataRowSnapshot row, Object primary, boolean normalizedPhone) {
        List<Object> fields = new ArrayList<>(19);
        fields.add(text(row.mimeType));
        fields.add(primary);
        // Photo DATA14 is the provider-local PHOTO_FILE_ID.
        int last = "vnd.android.cursor.item/photo".equals(row.mimeType) ? 13 : 14;
        for (int i = 2; i <= last; i++) {
            if (normalizedPhone && i == 4) continue;
            fields.add(text(row.getData(i)));
        }
        fields.add(bytes(row.data15));
        return fields;
    }

    private static String text(String value) { return value == null ? "" : value; }

    private static ByteBuffer bytes(byte[] value) {
        return value == null || value.length == 0 ? null : ByteBuffer.wrap(value);
    }
}
