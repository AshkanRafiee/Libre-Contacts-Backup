package com.ashkanrafiee.librecontactsbackup;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import java.util.Arrays;

public final class NotificationSettings {
    public static final String SUCCESS = "notifySuccess";
    public static final String WARNING = "notifyWarning";
    public static final String ERROR = "notifyError";

    private NotificationSettings() {}

    static String channelId(String category) {
        switch (category) {
            case SUCCESS: return "scheduled_backups";
            case WARNING: return "backup_warnings";
            case ERROR: return "backup_errors";
            default: throw new IllegalArgumentException("Unknown notification category");
        }
    }

    static void createChannels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel original = manager.getNotificationChannel(channelId(SUCCESS));
        boolean migrating = original != null && manager.getNotificationChannel(channelId(WARNING)) == null;
        // Never bypass a mute on the old shared channel. Split it once the user unmutes it.
        if (migrating && original.getImportance() == NotificationManager.IMPORTANCE_NONE) return;
        NotificationChannel success = new NotificationChannel(channelId(SUCCESS),
                context.getString(R.string.notifications_success), NotificationManager.IMPORTANCE_DEFAULT);
        NotificationChannel warning = new NotificationChannel(channelId(WARNING),
                context.getString(R.string.notifications_warning), NotificationManager.IMPORTANCE_DEFAULT);
        NotificationChannel error = new NotificationChannel(channelId(ERROR),
                context.getString(R.string.notifications_error), NotificationManager.IMPORTANCE_DEFAULT);
        if (migrating) {
            for (NotificationChannel channel : Arrays.asList(warning, error)) {
                channel.setImportance(original.getImportance());
                channel.setSound(original.getSound(), original.getAudioAttributes());
                channel.enableVibration(original.shouldVibrate());
            }
        }
        manager.createNotificationChannels(Arrays.asList(success, warning, error));
    }

    static boolean canPost(Context context, String category) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!enabled(context, category) || !manager.areNotificationsEnabled()) return false;
        NotificationChannel channel = manager.getNotificationChannel(channelId(category));
        return channel != null && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    public static boolean enabled(Context context, String key) {
        return BackupManager.prefs(context).getBoolean(key, true);
    }

    public static void setEnabled(Context context, String key, boolean enabled) {
        BackupManager.prefs(context).edit().putBoolean(key, enabled).apply();
    }
}
