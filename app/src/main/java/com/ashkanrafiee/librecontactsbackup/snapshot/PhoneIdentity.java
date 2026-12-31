package com.ashkanrafiee.librecontactsbackup.snapshot;

import android.content.Context;
import android.telephony.PhoneNumberUtils;
import android.telephony.TelephonyManager;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exact dial string plus an optional, corroborated E.164 alias. */
public final class PhoneIdentity {
    private static final Pattern ISO = Pattern.compile("[A-Za-z]{2}");
    private static final Pattern NUMBER = Pattern.compile(
            "(\\+?[0-9]+)(?:(?:x|ext\\.?|extension|;ext=)([0-9]+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{1,14}");

    public final String local, international;
    public final boolean conflict, ordinary;

    private PhoneIdentity(String local, String international, boolean conflict, boolean ordinary) {
        this.local = local;
        this.international = international;
        this.conflict = conflict;
        this.ordinary = ordinary;
    }

    public static String country(Context context) {
        if (context == null) return "";
        try {
            TelephonyManager phone = context.getSystemService(TelephonyManager.class);
            return phone == null ? "" : region(phone.getSimCountryIso());
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    private static String region(String iso) {
        return iso != null && ISO.matcher(iso).matches() ? iso.toUpperCase(Locale.ROOT) : "";
    }

    public static PhoneIdentity of(String raw, String data4, String iso) {
        String text = raw == null ? "" : raw.trim();
        Matcher number = NUMBER.matcher(normalize(text, false));
        // Keep service codes, pauses, waits and unknown syntax opaque, even with DATA4.
        if (!number.matches()) return new PhoneIdentity(text, "", false, false);

        String base = number.group(1);
        String extension = number.group(2) == null ? "" : ";ext=" + number.group(2);
        String country = region(iso);
        // Android interprets international access prefixes according to the dialing region.
        String canonical = base.startsWith("+") || !country.isEmpty()
                ? PhoneNumberUtils.formatNumberToE164(base, country.isEmpty() ? "ZZ" : country) : null;
        String stored = data4 == null ? "" : data4.trim();
        boolean conflict = false;
        if (E164.matcher(stored).matches()) {
            if (canonical != null) conflict = !canonical.equals(stored);
            else if (base.startsWith("+")) conflict = !base.equals(stored);
            else if (corroborates(base, stored)) canonical = stored;
            else conflict = true;
        }
        return new PhoneIdentity(base + extension, canonical == null || conflict ? "" : canonical + extension,
                conflict, true);
    }

    private static boolean corroborates(String base, String stored) {
        if (!stored.equals(PhoneNumberUtils.formatNumberToE164(stored, "ZZ"))) return false;
        // Require the whole national number. Android separates the calling code with a space.
        String formatted = PhoneNumberUtils.formatNumber(stored, "ZZ");
        if (formatted == null) return false;
        int split = formatted.indexOf(' ');
        if (split < 2 || split > 4 || !stored.startsWith(formatted.substring(0, split))) return false;
        String national = stored.substring(split);
        return base.equals(national) || base.equals("0" + national);
    }

    public boolean equivalent(PhoneIdentity other) {
        if (other == null || conflict || other.conflict || local.isEmpty()) return false;
        if (!international.isEmpty() && !other.international.isEmpty()) {
            return international.equals(other.international);
        }
        return local.equals(other.local);
    }

    /** Digits only, for substring search; never use as an identity. */
    public static String search(String raw) {
        return raw == null ? "" : normalize(raw, true);
    }

    private static String normalize(String text, boolean digitsOnly) {
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            int digit = Character.digit(c, 10);
            if (digit >= 0) result.append((char) ('0' + digit));
            else if (!digitsOnly && !Character.isWhitespace(c) && !Character.isSpaceChar(c)
                    && Character.getType(c) != Character.DASH_PUNCTUATION
                    && "().（）".indexOf(c) < 0) result.appendCodePoint(c == '＋' ? '+' : c);
        }
        return result.toString();
    }
}
