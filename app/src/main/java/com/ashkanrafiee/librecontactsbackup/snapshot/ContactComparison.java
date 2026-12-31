package com.ashkanrafiee.librecontactsbackup.snapshot;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.DataRowSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot.RawContactSnapshot;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Compares aggregate contacts without relying on device-local provider IDs. */
public final class ContactComparison {
    private ContactComparison() {}

    public enum Status { MISSING, ADDED, MODIFIED, UNCHANGED, REVIEW }

    public static final class Entry {
        public final AndroidContactSnapshot before, after;
        public final Status status;
        public final List<String> removed, added;

        private Entry(AndroidContactSnapshot before, AndroidContactSnapshot after, Status status,
                      List<String> removed, List<String> added) {
            this.before = before;
            this.after = after;
            this.status = status;
            this.removed = removed;
            this.added = added;
        }
    }

    private static final String MIME = "vnd.android.cursor.item/";
    private static final String PHONE = MIME + "phone_v2", EMAIL = MIME + "email_v2";
    private static final String NAME = MIME + "name", PHOTO = MIME + "photo";
    private static final String GROUP = MIME + "group_membership";
    private static final AndroidContactSnapshot AMBIGUOUS = new AndroidContactSnapshot();
    private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{1,14}");

    private static String text(String value) { return value == null ? "" : value.trim(); }

    private static String value(DataRowSnapshot row) {
        String s = text(row.data1);
        if (EMAIL.equals(row.mimeType)) return s.toLowerCase(Locale.ROOT);
        if (PHONE.equals(row.mimeType)) return s.replaceAll("[\\s().-]", "");
        return s;
    }

    private static String normalizedPhone(DataRowSnapshot row) {
        String number = text(row.data4);
        return E164.matcher(number).matches() ? number : "";
    }

    private static Set<List<String>> identities(AndroidContactSnapshot contact) {
        Set<List<String>> keys = new HashSet<>();
        for (RawContactSnapshot raw : contact.rawContacts) {
            if (!text(raw.sourceId).isEmpty() && !text(raw.accountName).isEmpty()
                    && !text(raw.accountType).isEmpty()) {
                keys.add(Arrays.asList("source", raw.accountType, raw.accountName, raw.dataSet, raw.sourceId));
            }
            for (DataRowSnapshot row : raw.dataRows) {
                if (PHONE.equals(row.mimeType)) {
                    String normalized = normalizedPhone(row);
                    if (!normalized.isEmpty()) keys.add(Arrays.asList(PHONE, normalized));
                }
                String v = value(row);
                if ((PHONE.equals(row.mimeType) && v.matches("\\+?[0-9]+"))
                        || (EMAIL.equals(row.mimeType) && v.matches("[^@\\s]+@[^@\\s]+"))) {
                    keys.add(Arrays.asList(row.mimeType, v));
                }
            }
        }
        return keys;
    }

    /** Resolve review details only when opened, preserving newer snapshot order. */
    public static List<AndroidContactSnapshot> candidates(AndroidContactSnapshot before, AndroidContactsSnapshot newer) {
        Set<List<String>> keys = identities(before);
        List<AndroidContactSnapshot> matches = new ArrayList<>();
        if (!keys.isEmpty()) {
            for (AndroidContactSnapshot contact : newer.contacts) {
                if (!Collections.disjoint(keys, identities(contact))) matches.add(contact);
            }
        }
        String name = text(before.displayName);
        if (matches.isEmpty() && !name.isEmpty()) {
            for (AndroidContactSnapshot contact : newer.contacts) {
                if (name.equalsIgnoreCase(text(contact.displayName))) matches.add(contact);
            }
        }
        return matches;
    }

    private static Map<String, String> groupTitles(AndroidContactsSnapshot source) {
        Map<String, String> groups = new HashMap<>();
        for (AndroidContactsSnapshot.GroupSnapshot g : source.groups) {
            groups.put(Long.toString(g.groupId), text(g.title));
        }
        return groups;
    }

    public static List<String> describe(AndroidContactSnapshot contact, AndroidContactsSnapshot source) {
        return new ArrayList<>(fields(contact, groupTitles(source)).values());
    }

    private static final class Index {
        final Map<List<String>, AndroidContactSnapshot> owners = new HashMap<>();
        final Map<String, String> groups;

        Index(AndroidContactsSnapshot snapshot) {
            groups = groupTitles(snapshot);
            for (AndroidContactSnapshot contact : snapshot.contacts) {
                for (List<String> key : identities(contact)) {
                    owners.merge(key, contact, (a, b) -> AMBIGUOUS);
                }
            }
        }

        AndroidContactSnapshot candidate(AndroidContactSnapshot contact) {
            AndroidContactSnapshot found = null;
            for (List<String> key : identities(contact)) {
                AndroidContactSnapshot owner = owners.get(key);
                if (owner == null) continue;
                if (found != null && found != owner) return AMBIGUOUS;
                found = owner;
            }
            return found;
        }
    }

    // Identical local digits can represent different international numbers.
    private static boolean conflictingPhones(AndroidContactSnapshot before, AndroidContactSnapshot after) {
        Map<String, String> numbers = new HashMap<>();
        for (AndroidContactSnapshot contact : Arrays.asList(before, after)) {
            for (RawContactSnapshot raw : contact.rawContacts) {
                for (DataRowSnapshot row : raw.dataRows) {
                    if (!PHONE.equals(row.mimeType)) continue;
                    String local = value(row), normalized = normalizedPhone(row);
                    if (local.isEmpty() || normalized.isEmpty()) continue;
                    if (local.startsWith("+") && !local.equals(normalized)) return true;
                    String previous = numbers.put(local, normalized);
                    if (previous != null && !previous.equals(normalized)) return true;
                }
            }
        }
        return false;
    }

    /** Duplicate warnings only need possible matches, never photos or full field differences. */
    public static List<AndroidContactSnapshot> missingFromPhone(AndroidContactsSnapshot source, AndroidContactsSnapshot phone) {
        Index index = new Index(phone);
        Set<String> names = new HashSet<>();
        for (AndroidContactSnapshot contact : phone.contacts) {
            String name = text(contact.displayName);
            if (!name.isEmpty()) names.add(name.toLowerCase(Locale.ROOT));
        }
        List<AndroidContactSnapshot> missing = new ArrayList<>();
        for (AndroidContactSnapshot contact : source.contacts) {
            if (!names.contains(text(contact.displayName).toLowerCase(Locale.ROOT)) && index.candidate(contact) == null) {
                missing.add(contact);
            }
        }
        return missing;
    }

    /** Match only reciprocal, unique candidates. Never pick a winner by iteration order. */
    public static List<Entry> compare(AndroidContactsSnapshot older, AndroidContactsSnapshot newer) {
        Index old = new Index(older), recent = new Index(newer);
        List<Entry> entries = new ArrayList<>();
        Map<AndroidContactSnapshot, AndroidContactSnapshot> reverse = new HashMap<>();
        Set<String> unmatchedNames = new HashSet<>(), reviewNames = new HashSet<>();
        for (AndroidContactSnapshot after : newer.contacts) {
            AndroidContactSnapshot before = old.candidate(after);
            reverse.put(after, before);
            String name = text(after.displayName).toLowerCase(Locale.ROOT);
            if (before == null && !name.isEmpty()) unmatchedNames.add(name);
        }
        for (AndroidContactSnapshot before : older.contacts) {
            AndroidContactSnapshot after = recent.candidate(before);
            String name = text(before.displayName).toLowerCase(Locale.ROOT);
            if (after == null ? unmatchedNames.contains(name)
                    : reverse.get(after) != before || conflictingPhones(before, after)) {
                if (after == null) reviewNames.add(name);
                entries.add(new Entry(before, null, Status.REVIEW, Collections.emptyList(), Collections.emptyList()));
                continue;
            }
            Map<List<?>, String> left = fields(before, old.groups);
            Map<List<?>, String> right = after == null ? Collections.emptyMap() : fields(after, recent.groups);
            List<String> removed = difference(left, right), added = difference(right, left);
            Status status = after == null ? Status.MISSING
                    : removed.isEmpty() && added.isEmpty() ? Status.UNCHANGED : Status.MODIFIED;
            entries.add(new Entry(before, after, status, removed, added));
        }
        for (AndroidContactSnapshot after : newer.contacts) {
            if (reverse.get(after) == null && !reviewNames.contains(text(after.displayName).toLowerCase(Locale.ROOT))) {
                entries.add(new Entry(null, after, Status.ADDED, Collections.emptyList(),
                        new ArrayList<>(fields(after, recent.groups).values())));
            }
        }
        return entries;
    }

    private static List<String> difference(Map<List<?>, String> left, Map<List<?>, String> right) {
        List<String> result = new ArrayList<>();
        left.forEach((key, label) -> { if (!right.containsKey(key)) result.add(label); });
        return result;
    }

    private static String label(String mime) {
        if (mime == null) return null;
        switch (mime) {
            case NAME: return "Name";
            case PHONE: return "Phone";
            case EMAIL: return "Email";
            case MIME + "postal-address": case MIME + "postal-address_v2": return "Address";
            case MIME + "organization": return "Organization";
            case MIME + "nickname": return "Nickname";
            case MIME + "note": return "Note";
            case MIME + "contact_event": return "Event";
            case MIME + "website": return "Website";
            case MIME + "im": return "Instant message";
            case MIME + "relation": return "Relation";
            case MIME + "sip-address": return "SIP address";
            default: return null;
        }
    }

    private static boolean present(byte[] bytes) { return bytes != null && bytes.length > 0; }

    private static String typeLabel(String mime, String type) {
        if (!PHONE.equals(mime) && !EMAIL.equals(mime)) return type;
        switch (type) {
            case "0": return "Custom";
            case "1": return "Home";
            case "2": return PHONE.equals(mime) ? "Mobile" : "Work";
            case "3": return PHONE.equals(mime) ? "Work" : "Other";
            case "4": return PHONE.equals(mime) ? "Work fax" : "Mobile";
            case "5": return "Home fax";
            case "6": return "Pager";
            case "7": return "Other";
            default: return type;
        }
    }

    private static Map<List<?>, String> fields(AndroidContactSnapshot contact, Map<String, String> groups) {
        Map<List<?>, String> fields = new LinkedHashMap<>();
        String name = text(contact.displayName);
        if (!name.isEmpty()) fields.put(Arrays.asList("display", name), "Display name: " + name);
        for (RawContactSnapshot raw : contact.rawContacts) {
            if (raw.starred != 0) fields.put(Collections.singletonList("starred"), "Favorite");
            if (present(raw.displayPhoto)) {
                fields.put(Arrays.asList("displayPhoto", ByteBuffer.wrap(raw.displayPhoto)), "Photo");
            }
            for (DataRowSnapshot row : raw.dataRows) {
                if (GROUP.equals(row.mimeType)) {
                    String title = text(groups.get(text(row.data1)));
                    if (!title.isEmpty()) fields.put(Arrays.asList(GROUP, title), "Group: " + title);
                } else if (PHOTO.equals(row.mimeType)) {
                    if (present(row.data15)) fields.put(Arrays.asList(PHOTO, ByteBuffer.wrap(row.data15)), "Photo thumbnail");
                } else {
                    String label = label(row.mimeType);
                    if (label == null) continue;
                    List<String> key = new ArrayList<>();
                    key.add(row.mimeType);
                    String primary = text(row.data1);
                    if (primary.isEmpty() && PHONE.equals(row.mimeType)) primary = normalizedPhone(row);
                    key.add(text(row.data1).isEmpty() ? primary : value(row));
                    StringBuilder detail = new StringBuilder(primary);
                    for (int i = 2; i <= 14; i++) {
                        if (PHONE.equals(row.mimeType) && i == 4) continue; // provider-normalized number
                        String part = text(row.getData(i));
                        key.add(part);
                        if (!part.isEmpty()) {
                            if (detail.length() > 0) detail.append(" · ");
                            detail.append(i == 2 ? typeLabel(row.mimeType, part) : part);
                        }
                    }
                    if (detail.length() > 0) fields.put(key, label + ": " + detail);
                }
            }
        }
        return fields;
    }

    /** Copy current data. Keep recovered values local and never replace an existing name or photo. */
    public static AndroidContactSnapshot recoverMissing(AndroidContactSnapshot older, AndroidContactSnapshot newer) {
        return recoverMissing(older, newer, new AndroidContactsSnapshot());
    }

    /** Include the destination snapshot to reserve IDs used by other contacts as well. */
    public static AndroidContactSnapshot recoverMissing(AndroidContactSnapshot older, AndroidContactSnapshot newer,
                                                         AndroidContactsSnapshot destination) {
        AndroidContactsSnapshot source = new AndroidContactsSnapshot();
        source.addContact(newer);
        AndroidContactSnapshot result = SnapshotSelection.select(source, source.contacts).contacts.get(0);
        Set<List<String>> existing = new HashSet<>();
        RawContactSnapshot target = null;
        Set<Long> used = new HashSet<>();
        for (AndroidContactSnapshot contact : destination.contacts) reserveIds(used, contact);
        reserveIds(used, newer);
        // Synthetic IDs must never look like live provider IDs during device recovery.
        long next = -1;
        boolean hasPhoto = false;
        for (RawContactSnapshot raw : result.rawContacts) {
            if (target == null && raw.accountType == null && raw.accountName == null) target = raw;
            hasPhoto |= present(raw.displayPhoto);
            for (DataRowSnapshot row : raw.dataRows) {
                existing.addAll(recoveryKeys(row));
                hasPhoto |= PHOTO.equals(row.mimeType) && present(row.data15);
            }
        }
        RawContactSnapshot local = new RawContactSnapshot();
        if (target == null) {
            while (used.contains(next)) next--;
            local.rawContactId = next--;
            target = local;
        }
        for (RawContactSnapshot raw : older.rawContacts) {
            boolean takePhoto = !hasPhoto;
            if (takePhoto && present(raw.displayPhoto)) {
                target.displayPhoto = raw.displayPhoto.clone();
                hasPhoto = true;
            }
            for (DataRowSnapshot row : raw.dataRows) {
                DataRowSnapshot added;
                if (PHOTO.equals(row.mimeType)) {
                    if (!takePhoto || !present(row.data15)) continue;
                    added = new DataRowSnapshot(PHOTO);
                    added.data15 = row.data15.clone();
                    takePhoto = false;
                    hasPhoto = true;
                } else {
                    if (label(row.mimeType) == null || !transferable(row)) continue;
                    List<List<String>> keys = recoveryKeys(row);
                    if (!Collections.disjoint(existing, keys)) continue;
                    existing.addAll(keys);
                    added = copyValues(row);
                }
                while (used.contains(next)) next--;
                added.dataId = next--;
                added.rawContactId = target.rawContactId;
                target.addDataRow(added);
            }
        }
        if (!local.dataRows.isEmpty() || present(local.displayPhoto)) result.addRawContact(local);
        return result;
    }

    private static void reserveIds(Set<Long> used, AndroidContactSnapshot contact) {
        for (RawContactSnapshot raw : contact.rawContacts) {
            if (raw.rawContactId < 0) used.add(raw.rawContactId);
            for (DataRowSnapshot row : raw.dataRows) if (row.dataId < 0) used.add(row.dataId);
        }
    }

    private static boolean transferable(DataRowSnapshot row) {
        if (!value(row).isEmpty()) return true;
        if (NAME.equals(row.mimeType) || (MIME + "organization").equals(row.mimeType)
                || (MIME + "postal-address_v2").equals(row.mimeType) || (MIME + "postal-address").equals(row.mimeType)) {
            for (int i = NAME.equals(row.mimeType) ? 2 : 4; i <= 10; i++) {
                if (!text(row.getData(i)).isEmpty()) return true;
            }
        }
        return false;
    }

    private static List<List<String>> recoveryKeys(DataRowSnapshot row) {
        if (NAME.equals(row.mimeType)) return Collections.singletonList(Collections.singletonList(NAME));
        if (PHONE.equals(row.mimeType) || EMAIL.equals(row.mimeType)) {
            List<String> key = Arrays.asList(row.mimeType, value(row));
            String normalized = PHONE.equals(row.mimeType) ? normalizedPhone(row) : "";
            if (!normalized.isEmpty()) return Arrays.asList(key, Arrays.asList(PHONE, normalized));
            return Collections.singletonList(key);
        }
        List<String> key = new ArrayList<>();
        key.add(row.mimeType);
        for (int i = 1; i <= 14; i++) key.add(text(row.getData(i)));
        return Collections.singletonList(key);
    }

    private static DataRowSnapshot copyValues(DataRowSnapshot row) {
        DataRowSnapshot copy = new DataRowSnapshot(row.mimeType);
        copy.data1 = row.data1; copy.data2 = row.data2; copy.data3 = row.data3;
        copy.data4 = row.data4; copy.data5 = row.data5; copy.data6 = row.data6;
        copy.data7 = row.data7; copy.data8 = row.data8; copy.data9 = row.data9;
        copy.data10 = row.data10; copy.data11 = row.data11; copy.data12 = row.data12;
        copy.data13 = row.data13; copy.data14 = row.data14;
        return copy;
    }

}
