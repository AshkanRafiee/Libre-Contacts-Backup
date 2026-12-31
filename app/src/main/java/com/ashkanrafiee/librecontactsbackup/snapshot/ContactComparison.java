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

/** Compares aggregate contacts without relying on device-local provider IDs. */
public final class ContactComparison {
    private ContactComparison() {}

    public enum Status { MISSING, ADDED, MODIFIED, UNCHANGED, REVIEW }
    public enum Reason { PHONE, EMAIL, SOURCE, NAME, CONFLICT, MULTIPLE, GROUP }

    public static final class Entry {
        public final AndroidContactSnapshot before, after;
        public final Status status;
        public final Reason reason;
        public final List<String> removed, added;

        private Entry(AndroidContactSnapshot before, AndroidContactSnapshot after, Status status,
                       List<String> removed, List<String> added) {
            this(before, after, status, removed, added, null);
        }

        private Entry(AndroidContactSnapshot before, AndroidContactSnapshot after, Status status,
                      List<String> removed, List<String> added, Reason reason) {
            this.before = before;
            this.after = after;
            this.status = status;
            this.reason = reason;
            this.removed = removed;
            this.added = added;
        }
    }

    private static final String MIME = "vnd.android.cursor.item/";
    private static final String PHONE = MIME + "phone_v2", EMAIL = MIME + "email_v2";
    private static final String NAME = MIME + "name", PHOTO = MIME + "photo";
    private static final String GROUP = MIME + "group_membership";
    private static final AndroidContactSnapshot AMBIGUOUS = new AndroidContactSnapshot();

    private static String text(String value) { return value == null ? "" : value.trim(); }

    private static String value(DataRowSnapshot row) {
        String s = text(row.data1);
        if (EMAIL.equals(row.mimeType)) return s.toLowerCase(Locale.ROOT);
        return s;
    }

    private static PhoneIdentity phone(DataRowSnapshot row, String iso) {
        return PhoneIdentity.of(row.data1, row.data4, iso);
    }

    private static Set<List<String>> identities(AndroidContactSnapshot contact, String iso) {
        Set<List<String>> keys = new HashSet<>();
        for (RawContactSnapshot raw : contact.rawContacts) {
            if (!text(raw.sourceId).isEmpty() && !text(raw.accountName).isEmpty()
                    && !text(raw.accountType).isEmpty()) {
                keys.add(Arrays.asList("source", raw.accountType, raw.accountName, text(raw.dataSet), raw.sourceId));
            }
            for (DataRowSnapshot row : raw.dataRows) {
                if (PHONE.equals(row.mimeType)) {
                    PhoneIdentity number = phone(row, iso);
                    if (!number.ordinary) continue;
                    if (!number.local.isEmpty()) keys.add(Arrays.asList(PHONE, number.local));
                    if (!number.international.isEmpty()) keys.add(Arrays.asList(PHONE, number.international));
                } else if (EMAIL.equals(row.mimeType) && value(row).matches("[^@\\s]+@[^@\\s]+")) {
                    keys.add(Arrays.asList(EMAIL, value(row)));
                }
            }
        }
        return keys;
    }

    /** Resolve review details only when opened, preserving newer snapshot order. */
    public static List<AndroidContactSnapshot> candidates(AndroidContactSnapshot before, AndroidContactsSnapshot newer) {
        return candidates(before, newer, "");
    }

    public static List<AndroidContactSnapshot> candidates(AndroidContactSnapshot before, AndroidContactsSnapshot newer, String iso) {
        return candidates(before, newer, iso, Collections.emptySet());
    }

    public static List<AndroidContactSnapshot> candidates(AndroidContactSnapshot before, AndroidContactsSnapshot newer,
                                                          String iso, Set<AndroidContactSnapshot> consumed) {
        Set<List<String>> keys = identities(before, iso);
        List<AndroidContactSnapshot> matches = new ArrayList<>();
        if (!keys.isEmpty()) {
            for (AndroidContactSnapshot contact : newer.contacts) {
                if (!consumed.contains(contact) && !Collections.disjoint(keys, identities(contact, iso))) matches.add(contact);
            }
        }
        String name = text(before.displayName);
        if (matches.isEmpty() && !name.isEmpty()) {
            for (AndroidContactSnapshot contact : newer.contacts) {
                if (!consumed.contains(contact) && name.equalsIgnoreCase(text(contact.displayName))) matches.add(contact);
            }
        }
        return matches;
    }

    private static boolean unresolvedGroup(AndroidContactSnapshot contact, Index index) {
        for (RawContactSnapshot raw : contact.rawContacts) {
            for (DataRowSnapshot row : raw.dataRows) {
                if (GROUP.equals(row.mimeType) && index.groups.get(text(row.data1)) == null) return true;
            }
        }
        return false;
    }

    public static List<String> describe(AndroidContactSnapshot contact, AndroidContactsSnapshot source) {
        return new ArrayList<>(fields(contact, ExactContacts.groups(source), "", Collections.emptyMap()).values());
    }

    private static final class Index {
        final Map<List<String>, AndroidContactSnapshot> owners = new HashMap<>();
        final Map<String, List<String>> groups;

        final String iso;
        Index(AndroidContactsSnapshot snapshot, String iso, Set<AndroidContactSnapshot> paired) {
            this.iso = iso;
            groups = ExactContacts.groups(snapshot);
            for (AndroidContactSnapshot contact : snapshot.contacts) {
                if (paired.contains(contact)) continue;
                for (List<String> key : identities(contact, iso)) {
                    owners.merge(key, contact, (a, b) -> AMBIGUOUS);
                }
            }
            // An unchanged household member must never make a shared number look unique.
            if (!owners.isEmpty()) {
                for (AndroidContactSnapshot contact : paired) {
                    for (List<String> key : identities(contact, iso)) owners.replace(key, AMBIGUOUS);
                }
            }
        }

        AndroidContactSnapshot candidate(AndroidContactSnapshot contact) {
            AndroidContactSnapshot found = null;
            for (List<String> key : identities(contact, iso)) {
                AndroidContactSnapshot owner = owners.get(key);
                if (owner == null) continue;
                if (found != null && found != owner) return AMBIGUOUS;
                found = owner;
            }
            return found;
        }

        Reason ambiguity(AndroidContactSnapshot contact, Index other) {
            for (List<String> key : identities(contact, iso)) {
                if (!owners.containsKey(key) || !other.owners.containsKey(key)) continue;
                if (owners.get(key) == AMBIGUOUS || other.owners.get(key) == AMBIGUOUS) {
                    switch (key.get(0)) {
                        case PHONE: return Reason.PHONE;
                        case EMAIL: return Reason.EMAIL;
                        default: return Reason.SOURCE;
                    }
                }
            }
            return Reason.MULTIPLE;
        }
    }

    // Identical local digits can represent different international numbers.
    private static boolean conflictingPhones(AndroidContactSnapshot before, AndroidContactSnapshot after,
                                             String iso, Map<String, String> numbers) {
        for (AndroidContactSnapshot contact : Arrays.asList(before, after)) {
            for (RawContactSnapshot raw : contact.rawContacts) {
                for (DataRowSnapshot row : raw.dataRows) {
                    if (!PHONE.equals(row.mimeType)) continue;
                    PhoneIdentity number = phone(row, iso);
                    if (number.conflict) return true;
                    if (number.local.isEmpty() || number.international.isEmpty()) continue;
                    String previous = numbers.put(number.local, number.international);
                    if (previous != null && !previous.equals(number.international)) return true;
                }
            }
        }
        return false;
    }

    /** Duplicate warnings only need possible matches, never photos or full field differences. */
    public static List<AndroidContactSnapshot> missingFromPhone(AndroidContactsSnapshot source, AndroidContactsSnapshot phone) {
        return missingFromPhone(source, phone, "");
    }

    public static List<AndroidContactSnapshot> missingFromPhone(AndroidContactsSnapshot source, AndroidContactsSnapshot phone, String iso) {
        Index index = new Index(phone, iso, Collections.emptySet());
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
        return compare(older, newer, "");
    }

    public static List<Entry> compare(AndroidContactsSnapshot older, AndroidContactsSnapshot newer, String iso) {
        Map<AndroidContactSnapshot, AndroidContactSnapshot> exact = ExactContacts.pairs(older, newer);
        Set<AndroidContactSnapshot> consumed = new HashSet<>(exact.values());
        Index old = new Index(older, iso, exact.keySet()), recent = new Index(newer, iso, consumed);
        List<Entry> entries = new ArrayList<>();
        Map<AndroidContactSnapshot, AndroidContactSnapshot> reverse = new HashMap<>();
        Set<String> unmatchedNames = new HashSet<>(), reviewNames = new HashSet<>();
        for (AndroidContactSnapshot after : newer.contacts) {
            if (consumed.contains(after)) continue;
            AndroidContactSnapshot before = old.candidate(after);
            reverse.put(after, before);
            String name = text(after.displayName).toLowerCase(Locale.ROOT);
            if (before == null && !name.isEmpty()) unmatchedNames.add(name);
        }
        for (AndroidContactSnapshot before : older.contacts) {
            if (exact.containsKey(before)) {
                entries.add(new Entry(before, exact.get(before), Status.UNCHANGED, Collections.emptyList(), Collections.emptyList()));
                continue;
            }
            AndroidContactSnapshot after = recent.candidate(before);
            String name = text(before.displayName).toLowerCase(Locale.ROOT);
            Map<String, String> aliases = new HashMap<>();
            Reason reason = null;
            if (after == null && unmatchedNames.contains(name)) reason = Reason.NAME;
            else if (after != null && reverse.get(after) != before) reason = old.ambiguity(before, recent);
            else if (after != null && conflictingPhones(before, after, iso, aliases)) reason = Reason.CONFLICT;
            else if (after != null && (unresolvedGroup(before, old) || unresolvedGroup(after, recent))) reason = Reason.GROUP;
            if (reason != null) {
                if (after == null) reviewNames.add(name);
                entries.add(new Entry(before, null, Status.REVIEW, Collections.emptyList(), Collections.emptyList(), reason));
                continue;
            }
            Map<List<?>, String> left = fields(before, old.groups, iso, aliases);
            Map<List<?>, String> right = after == null ? Collections.emptyMap() : fields(after, recent.groups, iso, aliases);
            List<String> removed = difference(left, right), added = difference(right, left);
            if (after != null && removed.isEmpty() && added.isEmpty() && before.rawContacts.size() > 1
                    && !linkedFields(before, old, aliases).equals(linkedFields(after, recent, aliases))) {
                removed.add("Linked contact details");
                added.add("Linked contact details");
            }
            Status status = after == null ? Status.MISSING
                    : removed.isEmpty() && added.isEmpty() ? Status.UNCHANGED : Status.MODIFIED;
            entries.add(new Entry(before, after, status, removed, added));
        }
        for (AndroidContactSnapshot after : newer.contacts) {
            if (consumed.contains(after)) continue;
            if (reverse.get(after) == null && !reviewNames.contains(text(after.displayName).toLowerCase(Locale.ROOT))) {
                entries.add(new Entry(null, after, Status.ADDED, Collections.emptyList(),
                        new ArrayList<>(fields(after, recent.groups, iso, Collections.emptyMap()).values())));
            }
        }
        return entries;
    }

    // Equal aggregate fields can still have moved between linked records on the same account.
    private static Map<Set<List<?>>, Integer> linkedFields(AndroidContactSnapshot contact, Index index, Map<String, String> aliases) {
        Map<Set<List<?>>, Integer> parts = new HashMap<>();
        for (RawContactSnapshot raw : contact.rawContacts) {
            AndroidContactSnapshot part = new AndroidContactSnapshot(0, contact.displayName);
            part.addRawContact(raw);
            parts.merge(fields(part, index.groups, index.iso, aliases).keySet(), 1, Integer::sum);
        }
        return parts;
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

    private static Map<List<?>, String> fields(AndroidContactSnapshot contact, Map<String, List<String>> groups,
                                               String iso, Map<String, String> aliases) {
        Map<List<?>, String> fields = new LinkedHashMap<>();
        Map<List<?>, Integer> counts = new HashMap<>();
        String name = text(contact.displayName);
        if (!name.isEmpty()) fields.put(Arrays.asList("display", name), "Display name: " + name);
        for (RawContactSnapshot raw : contact.rawContacts) {
            List<String> account = Arrays.asList(text(raw.accountType), text(raw.accountName), text(raw.dataSet));
            if (contact.rawContacts.size() > 1 || Collections.frequency(account, "") != account.size())
                add(fields, counts, Arrays.asList(account, "account"), "Contact account");
            if (!text(raw.displayName).isEmpty() && !text(raw.displayName).equals(name))
                add(fields, counts, Arrays.asList(account, "display", raw.displayName), "Display name: " + raw.displayName);
            if (raw.starred != 0) add(fields, counts, Arrays.asList(account, "starred"), "Favorite");
            if (raw.sendToVoicemail != 0) add(fields, counts, Arrays.asList(account, "voicemail"), "Send to voicemail");
            if (!text(raw.customRingtone).isEmpty())
                fields.put(Arrays.asList(account, "ringtone", raw.customRingtone), "Custom ringtone");
            if (present(raw.displayPhoto)) {
                add(fields, counts, Arrays.asList(account, "displayPhoto", ByteBuffer.wrap(raw.displayPhoto)), "Photo");
            }
            for (DataRowSnapshot row : raw.dataRows) {
                boolean phone = PHONE.equals(row.mimeType);
                Object primary = row.data1 == null ? "" : row.data1;
                String description;
                if (GROUP.equals(row.mimeType)) {
                    List<String> group = groups.get(text(row.data1));
                    primary = group;
                    description = group == null ? "Group" : "Group: " + group.get(0);
                } else if (PHOTO.equals(row.mimeType)) {
                    description = "Photo thumbnail";
                } else {
                    String label = label(row.mimeType);
                    if (phone) {
                        PhoneIdentity number = phone(row, iso);
                        String canonical = number.international.isEmpty() ? aliases.getOrDefault(number.local, number.local) : number.international;
                        if (!canonical.isEmpty()) primary = canonical;
                    } else if (EMAIL.equals(row.mimeType)) primary = value(row);
                    description = describeRow(row, label);
                }
                List<?> key = Arrays.asList(account, ExactContacts.rowValues(row, primary, phone));
                add(fields, counts, key, description);
                if (row.isPrimary != 0) add(fields, counts, Arrays.asList(key, "preferred"), "Preferred: " + description);
                if (row.isSuperPrimary != 0) add(fields, counts, Arrays.asList(key, "default"), "Default: " + description);
                if (!text(row.customRingtone).isEmpty())
                    fields.put(Arrays.asList(account, "ringtone", row.customRingtone), "Custom ringtone");
            }
        }
        return fields;
    }

    private static void add(Map<List<?>, String> fields, Map<List<?>, Integer> counts, List<?> key, String label) {
        int occurrence = counts.merge(key, 1, Integer::sum);
        fields.put(Arrays.asList(key, occurrence), label);
    }

    private static String describeRow(DataRowSnapshot row, String label) {
        // Provider-specific columns can contain private identifiers. Compare them without displaying them.
        if (label == null) return present(row.data15) ? "Additional contact data (binary)" : "Additional contact data";
        StringBuilder detail = new StringBuilder(text(row.data1));
        for (int i = 2; i <= 14; i++) {
            if (PHONE.equals(row.mimeType) && i == 4) continue;
            String part = text(row.getData(i));
            if (part.isEmpty()) continue;
            if (detail.length() > 0) detail.append(" · ");
            detail.append(i == 2 ? typeLabel(row.mimeType, part) : part);
        }
        return (present(row.data15) ? "Binary data: " : "") + label + ": " + detail;
    }

    /** Copy current data. Keep recovered values local and never replace an existing name or photo. */
    public static AndroidContactSnapshot recoverMissing(AndroidContactSnapshot older, AndroidContactSnapshot newer) {
        return recoverMissing(older, newer, new AndroidContactsSnapshot());
    }

    /** Include the destination snapshot to reserve IDs used by other contacts as well. */
    public static AndroidContactSnapshot recoverMissing(AndroidContactSnapshot older, AndroidContactSnapshot newer,
                                                         AndroidContactsSnapshot destination) {
        return recoverMissing(older, newer, destination, "");
    }

    public static AndroidContactSnapshot recoverMissing(AndroidContactSnapshot older, AndroidContactSnapshot newer,
                                                         AndroidContactsSnapshot destination, String iso) {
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
                existing.addAll(recoveryKeys(row, iso));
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
                    List<List<String>> keys = recoveryKeys(row, iso);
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

    private static List<List<String>> recoveryKeys(DataRowSnapshot row, String iso) {
        if (NAME.equals(row.mimeType)) return Collections.singletonList(Collections.singletonList(NAME));
        if (PHONE.equals(row.mimeType)) {
            PhoneIdentity number = phone(row, iso);
            List<String> key = Arrays.asList(PHONE, number.local.isEmpty() ? value(row) : number.local);
            if (!number.international.isEmpty()) return Arrays.asList(key, Arrays.asList(PHONE, number.international));
            return Collections.singletonList(key);
        }
        if (EMAIL.equals(row.mimeType)) return Collections.singletonList(Arrays.asList(EMAIL, value(row)));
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
