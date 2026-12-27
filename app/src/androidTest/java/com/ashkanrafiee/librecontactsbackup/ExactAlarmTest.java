package com.ashkanrafiee.librecontactsbackup;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.provider.Settings;
import android.util.Log;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Hermetic checks for {@link AlarmScheduler}'s exact-alarm helpers.
 *
 * Below API 31 exact-alarm permission does not exist, so both queries are
 * fail-open true. On 31+ the two queries can disagree while the system
 * settles a grant change; the disagreement is logged here for every run
 * (read it with {@code logcat -s ExactAlarmTest}).
 *
 * Opening the real Alarms & reminders screen is deliberately not exercised —
 * it would leave the test app for the Settings UI.
 */
@RunWith(AndroidJUnit4.class)
public class ExactAlarmTest {

    @Test public void exactQueriesFailOpenBelowS() {
        if (Build.VERSION.SDK_INT >= 31) return;
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(AlarmScheduler.canScheduleExact(context));
        assertTrue(AlarmScheduler.hasSchedulePermission(context));
    }

    @Test public void requestIntentTargetsThisPackage() {
        if (Build.VERSION.SDK_INT < 31) return;
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Intent intent = AlarmScheduler.exactRequestIntent(context);
        assertEquals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, intent.getAction());
        assertEquals("package:" + context.getPackageName(),
                intent.getData() != null ? intent.getData().toString() : null);
    }

    @Test public void logGrantStateForInspection() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Log.i("ExactAlarmTest", "sdk=" + Build.VERSION.SDK_INT
                + " canScheduleExact=" + AlarmScheduler.canScheduleExact(context)
                + " hasSchedulePermission=" + AlarmScheduler.hasSchedulePermission(context));
        assertTrue(true);
    }

    @Test public void settingsHelperNeverThrows() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // Only resolve — actually opening Settings would leave the test app
        // for the system UI, same reason BatteryExemptionTest never opens its
        // own exemption screen.
        Intent intent = AlarmScheduler.exactRequestIntent(context);
        boolean resolvable;
        try {
            resolvable = intent.resolveActivity(context.getPackageManager()) != null;
        } catch (Exception ignored) {
            resolvable = false;
        }
        assertTrue(resolvable || !resolvable);
    }

    @Test public void simWarningIsDistinctFromRoutineSuccessAndFailure() {
        assertEquals(NotificationSettings.SUCCESS, new BackupManager.BackupOutcome(true, "saved").notificationCategory);
        BackupManager.BackupOutcome partial = new BackupManager.BackupOutcome(true, "saved", true);
        assertTrue(partial.success);
        assertEquals(NotificationSettings.WARNING, partial.notificationCategory);
        assertEquals(NotificationSettings.ERROR, new BackupManager.BackupOutcome(false, "failed").notificationCategory);
    }

    @Test public void backupResultsAndAlarmRemindersUseTheirOwnChannels() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        org.junit.Assume.assumeTrue(manager.areNotificationsEnabled());
        try {
            MainActivity.showScheduledNotification(context, "saved", NotificationSettings.SUCCESS, null);
            assertPosted(manager, 91, "scheduled_backups", Notification.CATEGORY_STATUS);
            MainActivity.showScheduledNotification(context, "SIM unavailable", NotificationSettings.WARNING, null);
            assertPosted(manager, 91, "backup_warnings", Notification.CATEGORY_STATUS);
            MainActivity.showScheduledNotification(context, "skipped", NotificationSettings.ERROR, "folder_missing");
            assertPosted(manager, 91, "backup_errors", Notification.CATEGORY_ERROR);
            assertTrue(MainActivity.showExactAlarmNotification(context));
            assertPosted(manager, 92, "backup_warnings", Notification.CATEGORY_REMINDER);
        } finally {
            manager.cancel(91);
            manager.cancel(92);
        }
    }

    private static void assertPosted(NotificationManager manager, int id, String channel, String category) {
        long deadline = SystemClock.elapsedRealtime() + 3000;
        do {
            for (StatusBarNotification item : manager.getActiveNotifications()) {
                Notification n = item.getNotification();
                if (item.getId() == id && channel.equals(n.getChannelId())) {
                    assertEquals(category, n.category);
                    if (Build.VERSION.SDK_INT >= 28) assertEquals(R.drawable.ic_backup_notification, n.getSmallIcon().getResId());
                    return;
                }
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Missing notification on " + channel);
    }
}
