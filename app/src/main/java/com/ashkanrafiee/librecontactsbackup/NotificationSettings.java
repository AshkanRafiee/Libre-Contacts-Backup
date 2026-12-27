package com.ashkanrafiee.librecontactsbackup;

import android.content.Context;

public final class NotificationSettings {
    public static final String SUCCESS = "notifySuccess";
    public static final String WARNING = "notifyWarning";
    public static final String ERROR = "notifyError";

    private NotificationSettings() {}

    public static boolean enabled(Context context, String key) {
        return BackupManager.prefs(context).getBoolean(key, true);
    }

    public static void setEnabled(Context context, String key, boolean enabled) {
        BackupManager.prefs(context).edit().putBoolean(key, enabled).apply();
    }
}
