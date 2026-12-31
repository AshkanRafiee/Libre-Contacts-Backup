package com.ashkanrafiee.librecontactsbackup;

import android.content.Context;

final class DiffFields {
    private DiffFields() {}

    static String display(Context context, String field) {
        switch (field) {
            case "Favorite": return context.getString(R.string.diff_field_favorite);
            case "Photo": return context.getString(R.string.diff_field_photo);
            case "Photo thumbnail": return context.getString(R.string.diff_field_thumbnail);
            case "Group": return context.getString(R.string.diff_field_group);
            case "Additional contact data": return context.getString(R.string.diff_field_extra);
            case "Additional contact data (binary)": return context.getString(R.string.diff_field_extra)
                    + " · " + context.getString(R.string.diff_field_binary);
            case "Custom ringtone": return context.getString(R.string.diff_field_ringtone);
            case "Send to voicemail": return context.getString(R.string.diff_field_voicemail);
            case "Contact account": return context.getString(R.string.diff_field_account);
            case "Linked contact details": return context.getString(R.string.diff_field_linked);
        }

        // Values can contain any separator or label, including phone and email types.
        int end = field.indexOf(": ");
        if (end < 0) return field;
        int label;
        switch (field.substring(0, end)) {
            case "Preferred": return context.getString(R.string.diff_field_preferred) + ": " + display(context, field.substring(end + 2));
            case "Default": return context.getString(R.string.diff_field_default) + ": " + display(context, field.substring(end + 2));
            case "Binary data": return context.getString(R.string.diff_field_binary) + " · " + display(context, field.substring(end + 2));
            case "Display name": label = R.string.diff_field_display_name; break;
            case "Group": label = R.string.diff_field_group; break;
            case "Name": label = R.string.diff_field_name; break;
            case "Phone": label = R.string.diff_field_phone; break;
            case "Email": label = R.string.diff_field_email; break;
            case "Address": label = R.string.diff_field_address; break;
            case "Organization": label = R.string.diff_field_organization; break;
            case "Nickname": label = R.string.diff_field_nickname; break;
            case "Note": label = R.string.diff_field_note; break;
            case "Event": label = R.string.diff_field_event; break;
            case "Website": label = R.string.diff_field_website; break;
            case "Instant message": label = R.string.diff_field_im; break;
            case "Relation": label = R.string.diff_field_relation; break;
            case "SIP address": label = R.string.diff_field_sip; break;
            default: return field;
        }
        return context.getString(label) + (end + 2 == field.length() ? "" : field.substring(end));
    }
}
