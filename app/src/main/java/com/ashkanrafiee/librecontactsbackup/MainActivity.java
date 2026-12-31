package com.ashkanrafiee.librecontactsbackup;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.TextUtils;
import android.util.Log;
import android.view.*;
import android.widget.*;

import com.ashkanrafiee.librecontactsbackup.archive.BackupArchiveReader;
import com.ashkanrafiee.librecontactsbackup.archive.ContactsSnapshotRestorer;
import com.ashkanrafiee.librecontactsbackup.retention.RetentionPolicy;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactsSnapshotReader;
import com.ashkanrafiee.librecontactsbackup.snapshot.PhoneIdentity;
import com.ashkanrafiee.librecontactsbackup.snapshot.SnapshotSelection;
import com.ashkanrafiee.librecontactsbackup.snapshot.BackupAnalysis;
import com.ashkanrafiee.librecontactsbackup.snapshot.BackupAnalyzer;
import com.ashkanrafiee.librecontactsbackup.snapshot.RestoreCategory;
import com.ashkanrafiee.librecontactsbackup.snapshot.RestoreOptions;
import com.ashkanrafiee.librecontactsbackup.snapshot.RestoreResult;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimContactsReader;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimRestoreDestination;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimTarget;

import java.lang.ref.WeakReference;
import java.text.DateFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.*;

public class MainActivity extends Activity {
    static final int FOLDER = 10, FILE = 11, MANUAL_CSV = 30, MANUAL_VCF = 31;
    private static final int ACTION_HEIGHT_DP = 52;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    int mint, background, card, muted;
    TextView status, statusDetail, exactBanner, folderValue, scheduleValue, keepValue, restoreStatus, notificationValue;
    Switch encryptionSwitch; Dialog restoreProgress; TextView restoreProgressText; String pendingManualFormat; boolean pendingBackup; int pendingScheduleMode; String pendingNotificationActions; boolean compact;
    Button backupButton, restoreButton;
    private ProgressBar recordProgress;
    private boolean showingOperation;
    // Main-thread state for a writing operation, retained across Activity recreation.
    private static ContactOperation activeOperation;
    private static WeakReference<MainActivity> resumed = new WeakReference<>(null);
    Uri pendingRestoreUri;
    final ComparisonDialog comparison = new ComparisonDialog(this);
    private final Set<Dialog> dialogs = Collections.newSetFromMap(new WeakHashMap<>());

    void track(Dialog dialog) { dialogs.add(dialog); }

    int dp(float value) { return (int) (value * getResources().getDisplayMetrics().density + .5f); }
    int resColor(int id) { return getResources().getColor(id); }
    int[] windowPixels() { if (Build.VERSION.SDK_INT >= 30) { Rect bounds = getWindowManager().getCurrentWindowMetrics().getBounds(); return new int[]{bounds.width(), bounds.height()}; } android.util.DisplayMetrics metrics = new android.util.DisplayMetrics(); getWindowManager().getDefaultDisplay().getMetrics(metrics); return new int[]{metrics.widthPixels, metrics.heightPixels}; }
    TextView label(String value, float size, int color) {
        TextView view = new TextView(this);
        view.setText(value); view.setTextSize(size); view.setTextColor(color);
        return view;
    }
    private TextView heading(String value, float size, int color) {
        TextView view = label(value, size, color);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }
    GradientDrawable rounded(int color, float radius) {
        GradientDrawable drawable = new GradientDrawable(); drawable.setColor(color); drawable.setCornerRadius(dp(radius)); return drawable;
    }
    GradientDrawable gradient(int[] colors, float radius) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors); drawable.setCornerRadius(dp(radius)); return drawable;
    }
    LinearLayout.LayoutParams margins(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(left), dp(top), dp(right), dp(bottom)); return p;
    }

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeHelper.wrap(LocaleHelper.wrap(base)));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        NotificationSettings.createChannels(this);
        mint = resColor(R.color.accent); background = resColor(R.color.bg);
        card = resColor(R.color.panel); muted = resColor(R.color.muted);
        getWindow().setStatusBarColor(background);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 20);
        build();
        comparison.resume(getLastNonConfigurationInstance());
        String action = getIntent() != null ? getIntent().getStringExtra("notification_action") : null;
        if (action != null) getIntent().removeExtra("notification_action");
        if (action != null && !action.isEmpty()) triggerNotificationAction(action);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            View content = findViewById(android.R.id.content);
            if (content != null) content.invalidate();
        }
    }
    @Override public void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        // Multi-step flows (folder picker → permission → execute) resume from
        // these flags after an ActivityResult or permission grant. A rotation in
        // between destroys the activity and would silently abort the flow, so
        // park them across the recreation.
        if (pendingManualFormat != null) outState.putString("pendingManualFormat", pendingManualFormat);
        outState.putBoolean("pendingBackup", pendingBackup);
        if (pendingScheduleMode != 0) outState.putInt("pendingScheduleMode", pendingScheduleMode);
        if (pendingNotificationActions != null) outState.putString("pendingNotificationActions", pendingNotificationActions);
        if (pendingRestoreUri != null) outState.putParcelable("pendingRestoreUri", pendingRestoreUri);
    }
    @Override public void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        if (state.containsKey("pendingManualFormat")) pendingManualFormat = state.getString("pendingManualFormat");
        pendingBackup = state.getBoolean("pendingBackup");
        if (state.containsKey("pendingScheduleMode")) pendingScheduleMode = state.getInt("pendingScheduleMode");
        if (state.containsKey("pendingNotificationActions")) pendingNotificationActions = state.getString("pendingNotificationActions");
        if (state.containsKey("pendingRestoreUri")) pendingRestoreUri = state.getParcelable("pendingRestoreUri");
    }
    // MainActivity is exported (required for the launcher intent-filter), so
    // this "notification_action" extra can arrive from any locally-installed
    // app via an explicit Intent, not just this app's own notifications —
    // treat it as untrusted input. split(",", 2) (a positive limit) always
    // returns a length-1-or-more array even for edge cases like a bare ","
    // or "" input, unlike the no-limit split(",") used previously, which
    // collapses an all-delimiter string like "," to a zero-length array and
    // crashed on parts[0].
    void triggerNotificationAction(String actions) {
        if (actions == null || actions.isEmpty()) return;
        String[] parts = actions.split(",", 2);
        String first = parts[0].trim();
        String remaining = parts.length > 1 ? parts[1].trim() : "";
        pendingNotificationActions = remaining.isEmpty() ? null : remaining;
        if ("folder_missing".equals(first) || "folder_revoked".equals(first)) { chooseFolder(); }
        else if ("permission_missing".equals(first)) { requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 25); }
    }

    void build() {
        int[] window = windowPixels();
        compact = window[0] <= dp(360) || window[1] < dp(900);
        LinearLayout root = column();
        root.setLayoutDirection(getResources().getConfiguration().getLayoutDirection());
        root.setPadding(dp(16), dp(8), dp(16), dp(8));
        root.setBackgroundColor(background);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int left, top, right, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets edges = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = edges.left; top = edges.top; right = edges.right; bottom = edges.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft(); top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight(); bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(left + dp(16), top + dp(8), right + dp(16), bottom + dp(8));
            return insets;
        });
        setContentView(root);
        ScrollView scroll = new ScrollView(this);
        scroll.setId(R.id.dashboard_scroll);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout body = column();
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        body.addView(dashboardHeader(), margins(0, 0, 0, 10));
        body.addView(backupCard(), viewportCard(12));
        addBackupSettings(body);
        addExportAndRestore(body);
        root.addView(actionDock(), margins(0, 12, 0, 4));
        load();
    }

    private LinearLayout dashboardHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout name = column();
        TextView title = heading(getString(R.string.app_name), 22, resColor(R.color.text_primary));
        title.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        name.addView(title);
        name.addView(label(getString(R.string.tagline_offline_private), 12, resColor(R.color.subtitle)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginStart(dp(10));
        header.addView(name, params);
        return header;
    }

    private LinearLayout backupCard() {
        LinearLayout hero = column();
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(14), dp(10), dp(14), dp(10));
        hero.setBackground(gradient(new int[]{resColor(R.color.hero_grad_start), resColor(R.color.hero_grad_end)}, 22));
        hero.addView(heading(getString(R.string.hero_label), 11, resColor(R.color.link)));
        status = heading(getString(R.string.status_ready), 19, resColor(R.color.text_primary));
        hero.addView(status, margins(0, 2, 0, 0));
        statusDetail = label("", 13, resColor(R.color.subtitle));
        statusDetail.setVisibility(View.GONE);
        hero.addView(statusDetail, margins(0, 2, 0, 2));
        hero.addView(label(getString(compact ? R.string.hero_tagline_compact : R.string.hero_tagline_full),
                12, resColor(R.color.subtitle)));
        backupButton = dashboardButton(R.id.dashboard_backup, R.string.backup_now, mint, v -> backup());
        hero.addView(backupButton, margins(0, 8, 0, 0));
        return hero;
    }

    private void addBackupSettings(LinearLayout body) {
        // load() shows the banner only when a configured schedule needs exact-alarm access.
        exactBanner = label("", 12, resColor(R.color.amber));
        exactBanner.setBackground(rounded(card, 15));
        exactBanner.setPadding(dp(14), dp(8), dp(14), dp(8));
        exactBanner.setMinimumHeight(dp(48));
        exactBanner.setGravity(Gravity.CENTER_VERTICAL);
        exactBanner.setOnClickListener(v -> AlarmScheduler.openExactSettings(this));
        exactBanner.setVisibility(View.GONE);
        body.addView(exactBanner, margins(0, 0, 0, 6));

        addSectionHeading(body, R.string.section_pocket);
        folderValue = label(BackupManager.folderLabel(this), 13, resColor(R.color.link));
        body.addView(folderCard(), viewportCard(7));
        scheduleValue = label(AlarmScheduler.displayLabel(this), 13, resColor(R.color.link));
        keepValue = label(retentionLabel(this), 13, resColor(R.color.link));
        View schedule = timingCard(R.string.setting_schedule_title, R.string.setting_schedule_subtitle,
                scheduleValue, v -> scheduleDialog());
        View retention = timingCard(R.string.setting_retention_title, R.string.setting_retention_subtitle,
                keepValue, v -> retentionDialog());
        notificationValue = label("", 13, resColor(R.color.link));
        updateNotificationCount();
        LinearLayout notifications = settingRow(R.string.notifications_menu, notificationValue);
        notifications.setId(R.id.dashboard_notifications);
        notifications.addView(chevron(), new LinearLayout.LayoutParams(dp(16), -2));
        makeCardClickable(notifications, v -> notificationDialog());
        android.content.res.Configuration config = getResources().getConfiguration();
        if (config.screenWidthDp >= 360 && config.fontScale <= 1.15f) {
            body.addView(pairedActions(schedule, retention), viewportCard(7));
            body.addView(pairedActions(encryptionCard(), notifications), viewportCard(12));
        } else {
            body.addView(schedule, viewportCard(7));
            body.addView(retention, viewportCard(7));
            body.addView(encryptionCard(), viewportCard(7));
            body.addView(notifications, viewportCard(12));
        }
    }

    private void addExportAndRestore(LinearLayout body) {
        int surface = resColor(R.color.button_surface);
        addSectionHeading(body, R.string.section_export);
        LinearLayout exports = column();
        styleDashboardCard(exports);
        exports.addView(label(getString(R.string.export_note_compact), 12, resColor(R.color.amber)));
        Button csv = dashboardButton(R.id.dashboard_csv, R.string.export_csv, surface, v -> manualExport("csv"));
        Button vcf = dashboardButton(R.id.dashboard_vcf, R.string.export_vcf, surface, v -> manualExport("vcf"));
        exports.addView(pairedActions(csv, vcf), margins(0, 6, 0, 0));
        body.addView(exports, viewportCard(12));

        addSectionHeading(body, R.string.section_restore);
        LinearLayout restore = column();
        styleDashboardCard(restore);
        restoreButton = dashboardButton(R.id.dashboard_restore, R.string.restore_button, surface, v -> chooseFile());
        Button compare = dashboardButton(R.id.dashboard_compare, R.string.compare_backups, surface, v -> comparison.open());
        restore.addView(pairedActions(restoreButton, compare), margins(0, 0, 0, 0));
        restoreStatus = label(getString(R.string.restore_status_none), 12, resColor(R.color.subtitle));
        restoreStatus.setGravity(Gravity.CENTER);
        if (compact) restoreStatus.setVisibility(View.GONE);
        restore.addView(restoreStatus, margins(0, 4, 0, 0));
        body.addView(restore, viewportCard(0));
    }

    private LinearLayout folderCard() {
        LinearLayout row = settingRow(R.string.setting_folder_title,
                compact ? null : label(getString(R.string.setting_folder_subtitle), 12, muted));
        folderValue.setGravity(Gravity.END);
        folderValue.setMaxLines(2);
        folderValue.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(folderValue, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(chevron(), new LinearLayout.LayoutParams(dp(20), -2));
        makeCardClickable(row, v -> chooseFolder());
        return row;
    }

    private LinearLayout encryptionCard() {
        LinearLayout row = settingRow(R.string.setting_encryption_title, label(getString(R.string.setting_encryption_subtitle), 12, muted));
        row.setPaddingRelative(dp(10), dp(5), dp(4), dp(5));
        encryptionSwitch = new Switch(this);
        encryptionSwitch.setContentDescription(getString(R.string.setting_encryption_title));
        encryptionSwitch.setChecked(BackupManager.prefs(this).getBoolean("encrypted", false));
        encryptionSwitch.setOnCheckedChangeListener((button, checked) -> configureEncryption(checked));
        row.addView(encryptionSwitch, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return row;
    }

    private LinearLayout settingRow(int title, TextView subtitle) {
        LinearLayout row = new LinearLayout(this);
        styleDashboardCard(row);
        LinearLayout words = column();
        words.addView(heading(getString(title), 15, resColor(R.color.text_primary)));
        if (subtitle != null) {
            subtitle.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            words.addView(subtitle);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 2);
        params.setMarginEnd(dp(8));
        row.addView(words, params);
        return row;
    }

    private View timingCard(int title, int subtitle, TextView value, View.OnClickListener click) {
        LinearLayout tile = column();
        styleDashboardCard(tile);
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(heading(getString(title), 15, resColor(R.color.text_primary)),
                new LinearLayout.LayoutParams(0, -2, 1));
        heading.addView(chevron(), new LinearLayout.LayoutParams(dp(16), -2));
        tile.addView(heading);
        if (!compact) tile.addView(label(getString(subtitle), 12, muted));
        value.setGravity(Gravity.START);
        tile.addView(value, margins(0, 4, 0, 0));
        makeCardClickable(tile, click);
        return tile;
    }

    private TextView chevron() {
        boolean rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        TextView arrow = label(rtl ? "‹" : "›", 22, muted);
        arrow.setTextDirection(View.TEXT_DIRECTION_LTR);
        arrow.setGravity(Gravity.CENTER);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return arrow;
    }

    private void makeCardClickable(View view, View.OnClickListener click) {
        view.setForeground(new RippleDrawable(dashboardRipple(), null, rounded(card, 16)));
        view.setOnClickListener(click);
        view.setFocusable(true);
    }

    private LinearLayout actionDock() {
        Button display = dockButton(R.id.dashboard_display, R.string.display_menu, R.drawable.ic_dock_display,
                v -> displayDialog());
        Button about = dockButton(R.id.dashboard_about, R.string.footer_about, R.drawable.ic_dock_about,
                v -> startActivity(new Intent(this, AboutActivity.class)));
        LinearLayout dock = pairedActions(display, about);
        dock.setId(R.id.dashboard_action_dock);
        return dock;
    }

    private void updateNotificationCount() {
        int count = 0;
        String[] keys = {NotificationSettings.SUCCESS, NotificationSettings.WARNING, NotificationSettings.ERROR};
        for (String key : keys) if (NotificationSettings.enabled(this, key)) count++;
        notificationValue.setText(getString(R.string.notifications_enabled_count, count, keys.length));
    }

    private void notificationDialog() {
        LinearLayout options = column();
        options.addView(notificationSwitch(NotificationSettings.SUCCESS, R.string.notifications_success,
                R.string.notifications_success_detail, 0));
        options.addView(notificationSwitch(NotificationSettings.WARNING, R.string.notifications_warning,
                R.string.notifications_warning_detail, R.string.notifications_warning_confirm));
        options.addView(notificationSwitch(NotificationSettings.ERROR, R.string.notifications_error,
                R.string.notifications_error_detail, R.string.notifications_error_confirm));
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(options);
        new AlertDialog.Builder(this).setTitle(R.string.notifications_title).setView(scroll)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private Switch notificationSwitch(String key, int title, int detail, int confirmation) {
        Switch toggle = new Switch(this);
        String name = getString(title);
        SpannableString text = new SpannableString(name + "\n" + getString(detail));
        text.setSpan(new RelativeSizeSpan(.85f), name.length() + 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(resColor(R.color.subtitle)), name.length() + 1, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        toggle.setText(text);
        toggle.setTextColor(resColor(R.color.text_primary));
        toggle.setTextSize(16);
        toggle.setSwitchPadding(dp(12));
        toggle.setPadding(dp(24), dp(12), dp(24), dp(12));
        toggle.setChecked(NotificationSettings.enabled(this, key));
        toggle.setOnCheckedChangeListener((button, enabled) -> {
            if (enabled == NotificationSettings.enabled(this, key)) return;
            if (enabled || confirmation == 0) {
                NotificationSettings.setEnabled(this, key, enabled);
                if (NotificationSettings.WARNING.equals(key)) maybeExactAlarmNotice();
                updateNotificationCount();
                return;
            }
            button.setChecked(true);
            new AlertDialog.Builder(this).setMessage(confirmation)
                    .setNegativeButton(R.string.notifications_keep, null)
                    .setPositiveButton(R.string.notifications_disable, (dialog, which) -> {
                        NotificationSettings.setEnabled(this, key, false);
                        if (NotificationSettings.WARNING.equals(key)) maybeExactAlarmNotice();
                        button.setChecked(false);
                        updateNotificationCount();
                    }).show();
        });
        return toggle;
    }

    private Button dockButton(int id, int label, int icon, View.OnClickListener click) {
        Button action = dashboardButton(id, label, resColor(R.color.button_surface), click);
        action.setPadding(dp(8), dp(8), dp(8), dp(8));
        action.setCompoundDrawablesRelativeWithIntrinsicBounds(0, icon, 0, 0);
        action.setCompoundDrawablePadding(dp(3));
        action.setCompoundDrawableTintList(ColorStateList.valueOf(resColor(R.color.link)));
        action.setBackground(new RippleDrawable(dashboardRipple(),
                rounded(resColor(R.color.button_surface), 14), null));
        return action;
    }

    private ColorStateList dashboardRipple() {
        return ColorStateList.valueOf((resColor(R.color.link) & 0x00ffffff) | 0x26000000);
    }

    private Button dashboardButton(int id, int label, int fill, View.OnClickListener click) {
        Button action = button(getString(label), fill);
        action.setId(id);
        action.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        action.setMinimumHeight(dp(ACTION_HEIGHT_DP));
        action.setTextColor(resColor(fill == mint ? R.color.accent_ink : R.color.button_text));
        action.setPadding(dp(12), dp(6), dp(12), dp(6));
        action.setOnClickListener(click);
        return action;
    }

    private LinearLayout pairedActions(View first, View second) {
        LinearLayout row = new LinearLayout(this);
        row.setBaselineAligned(false);
        LinearLayout.LayoutParams firstParams = new LinearLayout.LayoutParams(0, -1, 1);
        firstParams.setMarginEnd(dp(8));
        row.addView(first, firstParams);
        row.addView(second, new LinearLayout.LayoutParams(0, -1, 1));
        return row;
    }

    private void styleDashboardCard(LinearLayout layout) {
        layout.setBackground(rounded(card, 16));
        layout.setPadding(dp(12), dp(5), dp(12), dp(5));
        layout.setMinimumHeight(dp(48));
        layout.setGravity(Gravity.CENTER_VERTICAL);
    }

    private void addSectionHeading(LinearLayout body, int title) {
        TextView heading = heading(getString(title), 11, resColor(R.color.subtitle));
        heading.setLetterSpacing(.06f);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        body.addView(heading, margins(0, 0, 0, 4));
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams viewportCard(int bottom) {
        // Expand cards into the available space without shrinking their content on shorter windows.
        LinearLayout.LayoutParams params = margins(0, 0, 0, bottom);
        params.weight = 1;
        return params;
    }

    Button button(String value, int color) { Button b = new Button(this); b.setText(value); b.setTextColor(resColor(R.color.text_primary)); b.setTextSize(14); b.setAllCaps(false); b.setMinHeight(0); b.setMinimumHeight(0); b.setPadding(0, 0, 0, 0); b.setBackgroundResource(color == mint ? R.drawable.btn_mint : R.drawable.btn_surface); b.setElevation(0); b.setStateListAnimator(null); b.setOutlineProvider(null); return b; }

    boolean isBackgroundRestricted() {
        if (Build.VERSION.SDK_INT < 28) return false;
        try {
            ActivityManager manager = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            return manager != null && manager.isBackgroundRestricted();
        } catch (Exception ignored) { return false; }
    }

    // The headline carries the date; the reason rides below
    // in a smaller detail line so a long failure message is read instead of
    // truncated. A null/empty detail hides the second line entirely.
    void setStatus(String headline, String detail) {
        status.setText(headline);
        if (detail == null || detail.isEmpty()) {
            statusDetail.setVisibility(View.GONE);
        } else {
            statusDetail.setText(detail);
            statusDetail.setVisibility(View.VISIBLE);
        }
    }

    void load() {
        folderValue.setText(BackupManager.folderLabel(this));
        SharedPreferences p = BackupManager.prefs(this);
        long last = p.getLong("last", 0);
        long lastRun = p.getLong("lastRun", 0);
        long lastAttempt = p.getLong("lastAttempt", 0);
        boolean lastSuccess = p.getBoolean("lastRunSuccess", true);
        boolean enabled = p.getBoolean("scheduleEnabled", false);
        if (lastRun > 0 && !lastSuccess) {
            setStatus(getString(R.string.status_last_run,
                    new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(new Date(lastRun))),
                    p.getString("lastRunMessage", ""));
        } else if (enabled && lastAttempt > 0 && lastAttempt > last && lastAttempt > lastRun) {
            setStatus(getString(R.string.status_last_run,
                    new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(new Date(lastAttempt))),
                    getString(R.string.status_no_result_yet));
        } else if (last > 0) {
            setStatus(getString(R.string.status_last_backup, new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(new Date(last))), null);
        } else {
            setStatus(getString(R.string.status_ready), null);
        }
        String scheduleLabel = AlarmScheduler.displayLabel(this);
        if (enabled && isBackgroundRestricted()) scheduleLabel += " · " + getString(R.string.schedule_restricted);
        else if (enabled && !AlarmScheduler.canScheduleExact(this)) scheduleLabel += " · " + getString(R.string.schedule_exact_needed);
        else if (enabled && !BatteryHelper.isExempt(this)) scheduleLabel += " · " + getString(R.string.schedule_battery);
        scheduleValue.setText(scheduleLabel);
        keepValue.setText(retentionLabel(this));
        boolean exactMissing = enabled && !AlarmScheduler.canScheduleExact(this);
        if (exactMissing) {
            exactBanner.setText(getString(R.string.schedule_exact_needed) + ". " + getString(R.string.exact_action_allow) + ".");
            exactBanner.setVisibility(View.VISIBLE);
        } else {
            exactBanner.setVisibility(View.GONE);
        }
        long restored = BackupManager.prefs(this).getLong("lastRestore", 0); int restoredCount = BackupManager.prefs(this).getInt("lastRestoreCount", 0);
        if (restored > 0) {
            restoreStatus.setVisibility(View.VISIBLE);
            String contactsPart = getResources().getQuantityString(R.plurals.contacts_count, restoredCount, restoredCount);
            restoreStatus.setText(getString(R.string.restore_status_done, contactsPart, new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(new Date(restored))));
        } else if (compact) restoreStatus.setVisibility(View.GONE);
    }
    void chooseFolder() { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), FOLDER); }
    void chooseFile() {
        if (activeOperation != null) return;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/octet-stream")
                .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), FILE);
    }
    void manualExport(String format) { if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) { pendingManualFormat = format; requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 23); return; } launchManualExport(format); }
    void launchManualExport(String format) { boolean csv = format.equals("csv"); int request = csv ? MANUAL_CSV : MANUAL_VCF; String extension = csv ? ".csv" : ".vcf"; String mime = csv ? "text/csv" : "text/x-vcard"; String name = "manual_librecontacts_" + new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date()) + extension; startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime).putExtra(Intent.EXTRA_TITLE, name).addCategory(Intent.CATEGORY_OPENABLE), request); }
    void backup() {
        if (activeOperation != null) return;
        if (BackupManager.folder(this).isEmpty()) { pendingBackup = true; chooseFolder(); return; }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) { pendingBackup = true; requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 21); return; }
        ContactOperation operation = new ContactOperation(true);
        activeOperation = operation;
        renderOperation();
        Context app = LocaleHelper.wrap(getApplicationContext());
        new Thread(() -> {
            BackupManager.BackupOutcome result = BackupManager.runBackup(app, true, false,
                    (exported, total) -> operation.postCounts(exported, total, 0));
            UI.post(() -> {
                MainActivity live = finishOperation(operation);
                if (live != null) live.setStatus(result.message, null);
            });
        }, "contacts-backup").start();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = new WeakReference<>(this);
        AlarmScheduler.scheduleNext(this);
        load();
        renderOperation();
        if (activeOperation == null) maybeExactAlarmNotice();
    }
    @Override protected void onPause() { super.onPause(); if (resumed.get() == this) resumed = new WeakReference<>(null); }

    @Override public Object onRetainNonConfigurationInstance() { return comparison.retain(); }

    @Override protected void onDestroy() {
        for (Dialog dialog : new ArrayList<>(dialogs)) dialog.dismiss();
        comparison.close();
        hideRestoreProgress();
        super.onDestroy();
    }
    // One notification per missing-episode: posted the first time an open
    // finds the schedule on with exact ungranted, then silent until granted
    // (which clears the flag) so it informs without spamming every launch.
    // The banner above persists regardless, so dismissing the notification
    // without granting never hides the in-app state.
    void maybeExactAlarmNotice() {
        SharedPreferences p = BackupManager.prefs(this);
        boolean enabled = p.getBoolean("scheduleEnabled", false);
        if (enabled && !AlarmScheduler.canScheduleExact(this) && NotificationSettings.enabled(this, NotificationSettings.WARNING)) {
            if (!p.getBoolean("exactMissingNotified", false) && showExactAlarmNotification(this)) {
                p.edit().putBoolean("exactMissingNotified", true).apply();
            }
        } else if (p.getBoolean("exactMissingNotified", false)) {
            getSystemService(NotificationManager.class).cancel(92);
            p.edit().remove("exactMissingNotified").apply();
        }
    }
    void scheduleDialog() {
        LinearLayout titleBox = new LinearLayout(this); titleBox.setOrientation(LinearLayout.VERTICAL); titleBox.setPadding(dp(24), dp(20), dp(24), 0);
        titleBox.addView(label(getString(R.string.dialog_schedule_title), 18, resColor(R.color.text_primary)));
        String currentLabel = AlarmScheduler.displayLabel(this);
        long next = AlarmScheduler.nextRunMillis(this);
        if (next > 0) currentLabel += "\n" + getString(R.string.schedule_next,
                new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(new Date(next)));
        boolean scheduleOn = BackupManager.prefs(this).getBoolean("scheduleEnabled", false);
        if (scheduleOn && isBackgroundRestricted())
            currentLabel += "\n" + getString(R.string.schedule_restricted);
        else if (scheduleOn && !AlarmScheduler.canScheduleExact(this))
            currentLabel += "\n" + getString(R.string.schedule_exact_needed);
        else if (scheduleOn && !BatteryHelper.isExempt(this))
            currentLabel += "\n" + getString(R.string.schedule_battery);
        TextView current = label(getString(R.string.dialog_schedule_current, currentLabel), 12, muted); current.setPadding(0, dp(6), 0, 0); titleBox.addView(current);
        AlertDialog.Builder scheduleBuilder = new AlertDialog.Builder(this).setCustomTitle(titleBox).setItems(new String[]{getString(R.string.schedule_option_off), getString(R.string.schedule_option_daily), getString(R.string.schedule_option_weekly), getString(R.string.schedule_option_monthly)}, (dialog, which) -> {
            if (which == 0) {
                AlarmScheduler.setEnabled(this, false);
                AlarmScheduler.scheduleNext(this);
                maybeExactAlarmNotice();
                load();
                return;
            }
            if (BackupManager.folder(this).isEmpty()) { pendingScheduleMode = which; chooseFolder(); return; }
            if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) { pendingScheduleMode = which; requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 24); return; }
            beginSchedule(which);
        });
        // The fix lives in a different system screen depending on the state:
        // a user-set background restriction is lifted from App info, battery
        // optimization from the exemption prompt, and exact-alarm grants from
        // the Alarms & reminders screen. Exact-missing comes first: without it
        // alarms are inexact no matter what else is fixed.
        if (scheduleOn && !AlarmScheduler.canScheduleExact(this))
            scheduleBuilder.setNeutralButton(getString(R.string.exact_action_allow), (dialog, which) -> AlarmScheduler.openExactSettings(this));
        else if (scheduleOn && isBackgroundRestricted())
            scheduleBuilder.setNeutralButton(getString(R.string.battery_open_settings), (dialog, which) -> BatteryHelper.openAppDetails(this));
        else if (scheduleOn && !BatteryHelper.isExempt(this) && BatteryHelper.canRequestExemption(this))
            scheduleBuilder.setNeutralButton(getString(R.string.battery_action_allow), (dialog, which) -> BatteryHelper.openExemptionSettings(this));
        scheduleBuilder.show();
    }
    void beginSchedule(int which) {
        if (which == 2) pickWeekday(); else if (which == 3) pickDayOfMonth(); else pickDailyTime();
    }
    void pickWeekday() {
        String[] names = new DateFormatSymbols(Locale.getDefault()).getWeekdays();
        final int[] values = {Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY};
        String[] options = new String[7];
        for (int i = 0; i < 7; i++) options[i] = names[values[i]];
        new AlertDialog.Builder(this).setTitle(getString(R.string.dialog_schedule_weekday_title)).setItems(options, (dialog, which) -> pickWeeklyTime(values[which])).show();
    }
    void pickDayOfMonth() {
        LinearLayout titleBox = new LinearLayout(this); titleBox.setOrientation(LinearLayout.VERTICAL); titleBox.setPadding(dp(24), dp(20), dp(24), 0);
        titleBox.addView(label(getString(R.string.dialog_schedule_dayofmonth_title), 18, resColor(R.color.text_primary)));
        TextView hint = label(getString(R.string.dialog_schedule_dayofmonth_hint), 12, muted); hint.setPadding(0, dp(6), 0, 0); titleBox.addView(hint);
        String[] days = new String[31];
        for (int i = 0; i < 31; i++) days[i] = String.valueOf(i + 1);
        new AlertDialog.Builder(this).setCustomTitle(titleBox).setItems(days, (dialog, which) -> pickMonthlyTime(which + 1)).show();
    }
    void pickDailyTime() {
        new TimePickerDialog(this, (view, hour, minute) -> { AlarmScheduler.setDaily(this, hour, minute); scheduleValue.setText(AlarmScheduler.displayLabel(this)); maybeBatteryNudge(); }, 9, 0, true).show();
    }
    void pickWeeklyTime(int weekday) {
        new TimePickerDialog(this, (view, hour, minute) -> { AlarmScheduler.setWeekly(this, weekday, hour, minute); scheduleValue.setText(AlarmScheduler.displayLabel(this)); maybeBatteryNudge(); }, 9, 0, true).show();
    }
    void pickMonthlyTime(int dayOfMonth) {
        new TimePickerDialog(this, (view, hour, minute) -> { AlarmScheduler.setMonthly(this, dayOfMonth, hour, minute); scheduleValue.setText(AlarmScheduler.displayLabel(this)); maybeBatteryNudge(); }, 9, 0, true).show();
    }
    // One-time nudge right when the user asks for automatic backups — the
    // moment the exemption actually matters. Shown at most once per install;
    // the schedule row and dialog keep offering the fix afterwards.
    void maybeBatteryNudge() {
        try {
            if (isBackgroundRestricted()) return;
            if (BatteryHelper.isExempt(this) || !BatteryHelper.canRequestExemption(this)) return;
            if (BackupManager.prefs(this).getBoolean("batteryNudgeShown", false)) return;
            BackupManager.prefs(this).edit().putBoolean("batteryNudgeShown", true).apply();
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.battery_nudge_title))
                    .setMessage(getString(R.string.battery_nudge_message))
                    .setPositiveButton(getString(R.string.battery_action_allow), (dialog, which) -> BatteryHelper.openExemptionSettings(this))
                    .setNegativeButton(getString(R.string.battery_action_later), null)
                    .show();
        } catch (Exception ignored) {
        }
    }
    void retentionDialog() {
        RetentionPolicy current = BackupManager.retentionPolicy(this);
        final AlertDialog[] dialog = new AlertDialog[1];
        LinearLayout titleBox = new LinearLayout(this); titleBox.setOrientation(LinearLayout.VERTICAL); titleBox.setPadding(dp(24), dp(20), dp(24), 0);
        titleBox.addView(label(getString(R.string.dialog_retention_mode_title), 18, resColor(R.color.text_primary)));
        TextView currentValue = label(getString(R.string.dialog_retention_current, retentionLabel(this)), 12, muted); currentValue.setPadding(0, dp(6), 0, 0); titleBox.addView(currentValue);

        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(8), dp(4), dp(8), 0);
        form.addView(optionRow(getString(R.string.retention_mode_simple), getString(R.string.dialog_retention_simple), getString(R.string.retention_note_simple), R.color.good, getString(R.string.retention_explain_simple), current.mode == RetentionPolicy.Mode.SIMPLE, v -> { if (dialog[0] != null) dialog[0].dismiss(); keepCountDialog(); }));
        View divider = new View(this); divider.setBackgroundColor(resColor(R.color.button_surface));
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(-1, dp(1)); dividerParams.setMargins(dp(4), dp(6), dp(4), dp(6));
        form.addView(divider, dividerParams);
        form.addView(optionRow(getString(R.string.retention_mode_periodic), getString(R.string.dialog_retention_advanced), getString(R.string.retention_note_advanced), R.color.amber, getString(R.string.retention_explain_periodic), current.mode == RetentionPolicy.Mode.PERIODIC, v -> { if (dialog[0] != null) dialog[0].dismiss(); smartRetentionDialog(); }));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(form);

        dialog[0] = new AlertDialog.Builder(this).setCustomTitle(titleBox).setView(scroll)
                .setNegativeButton(getString(R.string.action_cancel), null)
                .create();
        dialog[0].show();
    }
    View optionRow(String title, String tag, String note, int noteColor, String subtitle, boolean selected, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(6), dp(2), dp(6));
        RadioButton radio = new RadioButton(this); radio.setChecked(selected); radio.setClickable(false); radio.setFocusable(false);
        LinearLayout words = new LinearLayout(this); words.setOrientation(LinearLayout.VERTICAL);
        if (note != null) words.addView(label(note, 11, resColor(noteColor)));
        LinearLayout titleLine = new LinearLayout(this); titleLine.setOrientation(LinearLayout.HORIZONTAL); titleLine.setGravity(Gravity.CENTER_VERTICAL);
        titleLine.addView(label(title, 14, resColor(R.color.text_primary)), new LinearLayout.LayoutParams(0, -2, 1));
        titleLine.addView(label(tag, 11, muted));
        words.addView(titleLine);
        words.addView(label(subtitle, 11, muted));
        LinearLayout.LayoutParams wordParams = new LinearLayout.LayoutParams(0, -2, 1); wordParams.setMarginStart(dp(12)); row.addView(words, wordParams);
        row.addView(radio, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        row.setOnClickListener(onClick);
        return row;
    }
    void keepCountDialog() {
        RetentionPolicy current = BackupManager.retentionPolicy(this);
        final int[] values = {1, 3, 5, 10, RetentionPolicy.KEEP_ALL};
        final String[] options = new String[values.length];
        for (int i = 0; i < values.length - 1; i++) options[i] = keepLabel(this, values[i]);
        options[values.length - 1] = getString(R.string.keep_option_all);

        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(24), dp(8), dp(24), 0);
        form.addView(label(getString(R.string.dialog_keep_title), 18, resColor(R.color.text_primary)));

        RadioGroup group = new RadioGroup(this);
        final int[] selected = {-1};
        for (int i = 0; i < values.length; i++) {
            final int option = i;
            RadioButton button = new RadioButton(this);
            button.setText(options[i]); button.setTextColor(resColor(R.color.text_primary)); button.setTextSize(14);
            button.setId(2000 + i); button.setPadding(0, dp(4), 0, dp(4));
            button.setOnClickListener(v -> selected[0] = option);
            group.addView(button);
            if (values[i] == (current.simpleKeep > 100 ? RetentionPolicy.KEEP_ALL : current.simpleKeep)) { group.check(button.getId()); selected[0] = option; }
        }
        group.setPadding(0, dp(10), 0, 0);
        form.addView(group);

        ScrollView keepScroll = new ScrollView(this);
        keepScroll.setVerticalScrollBarEnabled(false);
        keepScroll.addView(form);

        AlertDialog dialog = new AlertDialog.Builder(this).setView(keepScroll)
                .setNegativeButton(getString(R.string.action_back), (d, w) -> { d.dismiss(); retentionDialog(); })
                .setPositiveButton(getString(R.string.action_save), null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (selected[0] < 0) { Toast.makeText(this, getString(R.string.retention_choose_keep), Toast.LENGTH_LONG).show(); return; }
            BackupManager.saveRetentionPolicy(this, new RetentionPolicy(RetentionPolicy.Mode.SIMPLE, values[selected[0]], current.dailyKeep, current.weeklyKeep, current.monthlyKeep));
            keepValue.setText(retentionLabel(this));
            dialog.dismiss();
        }));
        dialog.show();
    }
    void smartRetentionDialog() {
        RetentionPolicy current = BackupManager.retentionPolicy(this);
        int[] daily = {current.dailyKeep};
        int[] weekly = {current.weeklyKeep};
        int[] monthly = {current.monthlyKeep};
        boolean legacyKeepAll = current.mode == RetentionPolicy.Mode.PERIODIC && current.keepAll();
        if (legacyKeepAll) { daily[0] = 0; weekly[0] = 0; monthly[0] = 0; }
        final int[][] presets = {{7, 0, 0}, {7, 4, 0}, {7, 4, 3}, {7, 4, 12}};
        final String[] presetNames = {getString(R.string.retention_preset_week), getString(R.string.retention_preset_month), getString(R.string.retention_preset_months), getString(R.string.retention_preset_year)};
        final int checkedPreset = presetIndex(presets, daily[0], weekly[0], monthly[0]);

        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(24), dp(8), dp(24), 0);
        form.addView(label(getString(R.string.dialog_retention_periodic_title), 18, resColor(R.color.text_primary)));

        LinearLayout warning = new LinearLayout(this); warning.setOrientation(LinearLayout.HORIZONTAL); warning.setGravity(Gravity.CENTER_VERTICAL);
        warning.setPadding(dp(12), dp(10), dp(12), dp(10)); warning.setBackground(rounded(resColor(R.color.warning_bg), 12));
        TextView warningMark = label("⚠", 16, resColor(R.color.warning_ink)); warningMark.setPadding(0, 0, dp(10), 0);
        TextView warningText = label(getString(R.string.retention_warning_advanced), 12, resColor(R.color.warning_ink));
        warningText.setLineSpacing(dp(2), 1f);
        warning.addView(warningMark);
        warning.addView(warningText, new LinearLayout.LayoutParams(0, -2, 1));
        form.addView(warning, margins(0, dp(10), 0, 0));

        TextView hint = label(getString(R.string.dialog_retention_periodic_hint), 12, muted); hint.setPadding(0, dp(6), 0, 0); form.addView(hint);

        TextView dailyValue = label(String.valueOf(daily[0]), 18, resColor(R.color.text_primary)); dailyValue.setGravity(Gravity.CENTER);
        TextView weeklyValue = label(String.valueOf(weekly[0]), 18, resColor(R.color.text_primary)); weeklyValue.setGravity(Gravity.CENTER);
        TextView monthlyValue = label(String.valueOf(monthly[0]), 18, resColor(R.color.text_primary)); monthlyValue.setGravity(Gravity.CENTER);

        RadioGroup presetGroup = new RadioGroup(this);
        Runnable refreshSteppers = () -> {
            dailyValue.setText(String.valueOf(daily[0])); weeklyValue.setText(String.valueOf(weekly[0])); monthlyValue.setText(String.valueOf(monthly[0]));
            int idx = presetIndex(presets, daily[0], weekly[0], monthly[0]);
            if (idx >= 0) presetGroup.check(1000 + idx); else presetGroup.clearCheck();
        };
        for (int i = 0; i < presets.length; i++) {
            final int preset = i;
            RadioButton button = new RadioButton(this);
            button.setText(presetNames[i]); button.setTextColor(resColor(R.color.text_primary)); button.setTextSize(14);
            button.setId(1000 + i); button.setPadding(0, dp(4), 0, dp(4));
            button.setOnClickListener(v -> { daily[0] = presets[preset][0]; weekly[0] = presets[preset][1]; monthly[0] = presets[preset][2]; refreshSteppers.run(); });
            presetGroup.addView(button);
        }
        presetGroup.setPadding(0, dp(10), 0, 0);
        if (checkedPreset >= 0) presetGroup.check(1000 + checkedPreset);
        form.addView(presetGroup);

        LinearLayout advanced = new LinearLayout(this); advanced.setOrientation(LinearLayout.VERTICAL);
        TextView advancedToggle = label(getString(R.string.dialog_retention_advanced), 12, resColor(R.color.link)); advancedToggle.setPadding(0, dp(8), 0, 0); form.addView(advancedToggle);
        LinearLayout dailyRow = stepperRow(getString(R.string.retention_daily), getString(R.string.retention_daily_hint), daily, dailyValue, refreshSteppers);
        LinearLayout weeklyRow = stepperRow(getString(R.string.retention_weekly), getString(R.string.retention_weekly_hint), weekly, weeklyValue, refreshSteppers);
        LinearLayout monthlyRow = stepperRow(getString(R.string.retention_monthly), getString(R.string.retention_monthly_hint), monthly, monthlyValue, refreshSteppers);
        advanced.addView(dailyRow, margins(0, dp(12), 0, 0));
        advanced.addView(weeklyRow, margins(0, dp(8), 0, 0));
        advanced.addView(monthlyRow, margins(0, dp(8), 0, 0));
        form.addView(advanced);
        advanced.setVisibility(checkedPreset < 0 ? View.VISIBLE : View.GONE);
        advancedToggle.setOnClickListener(v -> advanced.setVisibility(advanced.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));

        ScrollView smartScroll = new ScrollView(this);
        smartScroll.setVerticalScrollBarEnabled(false);
        smartScroll.addView(form);

        AlertDialog dialog = new AlertDialog.Builder(this).setView(smartScroll)
                .setNegativeButton(getString(R.string.action_back), (d, w) -> { d.dismiss(); retentionDialog(); })
                .setPositiveButton(getString(R.string.action_save), null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (daily[0] + weekly[0] + monthly[0] == 0) { Toast.makeText(this, getString(R.string.retention_need_one), Toast.LENGTH_LONG).show(); return; }
            BackupManager.saveRetentionPolicy(this, new RetentionPolicy(RetentionPolicy.Mode.PERIODIC, current.simpleKeep, daily[0], weekly[0], monthly[0]));
            keepValue.setText(retentionLabel(this));
            dialog.dismiss();
        }));
        dialog.show();
    }
    static int presetIndex(int[][] presets, int daily, int weekly, int monthly) {
        for (int i = 0; i < presets.length; i++) if (presets[i][0] == daily && presets[i][1] == weekly && presets[i][2] == monthly) return i;
        return -1;
    }
    LinearLayout stepperRow(String title, String hint, int[] holder, TextView value, Runnable onChange) {
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(10), dp(14), dp(10)); row.setBackground(rounded(card, 13));
        LinearLayout words = new LinearLayout(this); words.setOrientation(LinearLayout.VERTICAL);
        words.addView(label(title, 14, resColor(R.color.text_primary)));
        words.addView(label(hint, 11, muted));
        LinearLayout.LayoutParams wordParams = new LinearLayout.LayoutParams(0, -2, 1); wordParams.setMarginEnd(dp(10)); row.addView(words, wordParams);
        TextView minus = stepButton("−");
        TextView plus = stepButton("+");
        minus.setOnClickListener(v -> { if (holder[0] > 0) { holder[0]--; value.setText(String.valueOf(holder[0])); onChange.run(); } });
        plus.setOnClickListener(v -> { if (holder[0] < 99) { holder[0]++; value.setText(String.valueOf(holder[0])); onChange.run(); } });
        row.addView(minus, new LinearLayout.LayoutParams(dp(46), dp(42)));
        row.addView(value, new LinearLayout.LayoutParams(dp(48), dp(42)));
        row.addView(plus, new LinearLayout.LayoutParams(dp(46), dp(42)));
        return row;
    }
    TextView stepButton(String glyph) {
        TextView button = label(glyph, 22, resColor(R.color.accent_ink)); button.setGravity(Gravity.CENTER); button.setBackground(rounded(mint, 12));
        return button;
    }

    void displayDialog() {
        LinearLayout box = column();
        box.setPadding(dp(20), dp(4), dp(20), dp(4));
        AlertDialog menu = new AlertDialog.Builder(this)
                .setTitle(R.string.display_menu)
                .setView(box)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        String[] themeValues = {ThemeHelper.SYSTEM, ThemeHelper.DARK, ThemeHelper.LIGHT};
        String[] themeLabels = {
                getString(R.string.theme_system_default),
                getString(R.string.theme_dark),
                getString(R.string.theme_light)
        };
        int currentTheme = Arrays.asList(themeValues).indexOf(ThemeHelper.currentTheme(this));
        box.addView(displayOption(menu, R.string.display_theme, themeLabels, currentTheme,
                choice -> ThemeHelper.setTheme(this, themeValues[choice])), margins(0, 0, 0, 8));
        String[] languageTags = LocaleHelper.SUPPORTED;
        String[] languageLabels = new String[languageTags.length];
        for (int i = 0; i < languageTags.length; i++) languageLabels[i] = languageTags[i].isEmpty()
                ? getString(R.string.language_system_default) : LocaleHelper.displayName(languageTags[i]);
        int currentLanguage = Arrays.asList(languageTags).indexOf(LocaleHelper.currentTag(this));
        box.addView(displayOption(menu, R.string.display_language, languageLabels, currentLanguage,
                choice -> LocaleHelper.setLanguage(this, languageTags[choice])));
        menu.show();
    }

    private View displayOption(AlertDialog menu, int title, String[] choices, int current,
                               java.util.function.IntConsumer apply) {
        int selected = Math.max(0, current);
        TextView value = label(choices[selected], 13, resColor(R.color.link));
        LinearLayout row = settingRow(title, null);
        value.setGravity(Gravity.END);
        row.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(chevron(), new LinearLayout.LayoutParams(dp(20), -2));
        makeCardClickable(row, v -> new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(choices, selected, (dialog, choice) -> {
                    dialog.dismiss();
                    if (choice == selected) return;
                    apply.accept(choice);
                    menu.dismiss();
                    recreate();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show());
        return row;
    }
    @SuppressLint("WrongConstant") // data.getFlags() is masked to exactly the two accepted persistable flags below
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (comparison.result(request, result == RESULT_OK && data != null ? data.getData() : null)) return;
        if (result != RESULT_OK || data == null) { if (request == FOLDER) { pendingBackup = false; pendingScheduleMode = 0; pendingNotificationActions = null; } return; } Uri uri = data.getData();
        try { if (request == MANUAL_CSV || request == MANUAL_VCF) { String format = request == MANUAL_CSV ? "csv" : "vcf"; new Thread(() -> { try { BackupManager.writeManualExport(this, uri, format); } catch (Exception e) { notice(this, getString(R.string.notice_export_failed_title), e.getMessage()); } }).start(); }
            else if (request == FOLDER) { getContentResolver().takePersistableUriPermission(uri, data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)); BackupManager.prefs(this).edit().putString("folder", uri.toString()).apply(); load(); if (pendingBackup) { pendingBackup = false; backup(); } else if (pendingScheduleMode > 0) { int mode = pendingScheduleMode; pendingScheduleMode = 0; if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) { pendingScheduleMode = mode; requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 24); } else beginSchedule(mode); } else if (pendingNotificationActions != null) { String remaining = pendingNotificationActions; pendingNotificationActions = null; triggerNotificationAction(remaining); } }
            else {
                // Restore needs READ_CONTACTS too, not just WRITE_CONTACTS: it queries
                // existing RawContacts (to detect and split platform-auto-merged
                // contacts) and existing Groups (to match/create target groups).
                // A user who goes straight to Restore without ever running a Backup
                // first would otherwise only ever be asked for WRITE_CONTACTS, and
                // those internal queries would silently fail for lack of READ_CONTACTS.
                boolean hasWrite = checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED;
                boolean hasRead = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
                if (!hasWrite || !hasRead) {
                    pendingRestoreUri = uri;
                    requestPermissions(new String[]{Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS}, 22);
                    return;
                }
                restoreSelected(uri);
            }
        } catch (Exception e) { notice(this, getString(R.string.notice_open_failed_title), e.getMessage()); }
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (comparison.permissionResult(request)) return;
        boolean granted = results.length > 0;
        for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) granted = false;
        if (request == 21) {
            boolean resume = pendingBackup;
            pendingBackup = false;
            if (granted && resume) backup();
        } else if (request == 22) {
            Uri uri = pendingRestoreUri;
            pendingRestoreUri = null;
            if (granted && uri != null) restoreSelected(uri);
        } else if (request == 23 && granted && pendingManualFormat != null) {
            String format = pendingManualFormat;
            pendingManualFormat = null;
            launchManualExport(format);
        } else if (request == 24) {
            int mode = pendingScheduleMode;
            pendingScheduleMode = 0;
            if (mode > 0 && granted) beginSchedule(mode);
        } else if (request == 25 && pendingNotificationActions != null) {
            String remaining = pendingNotificationActions;
            pendingNotificationActions = null;
            triggerNotificationAction(remaining);
        }
    }
    void configureEncryption(boolean enabled) {
        if (!enabled) {
            boolean hadPassword = BackupManager.prefs(this).getBoolean("encrypted", false);
            if (!hadPassword) return;
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.encryption_disable_title))
                    .setMessage(getString(R.string.encryption_disable_message))
                    .setPositiveButton(getString(R.string.encryption_disable_action), (d, w) -> {
                        BackupManager.clearEncryptionPassword(this);
                        BackupManager.prefs(this).edit().putBoolean("encrypted", false).apply();
                    })
                    .setNegativeButton(getString(R.string.action_cancel), (d, w) -> revertEncryptionSwitch(true))
                    .setOnCancelListener(d -> revertEncryptionSwitch(true))
                    .show();
            return;
        }
        // "encrypted" is only persisted once a password is actually saved (inside the
        // success callback below) — not eagerly here. Setting it up front meant that
        // canceling the password dialog left the app believing backups should be
        // encrypted with no password actually saved, so every backup would then fail
        // with "Set an encryption password first" until the switch was toggled again.
        passwordDialog(getString(R.string.password_set_title), true, password -> { try { BackupManager.saveEncryptionPassword(this, password); BackupManager.prefs(this).edit().putBoolean("encrypted", true).apply(); } catch (Exception e) { revertEncryptionSwitch(false); notice(this, getString(R.string.notice_encryption_unavailable_title), e.getMessage()); } });
    }
    // Re-applies the switch so it reflects the stored "encrypted" pref without
    // re-entering the change listener (which would re-open a dialog).
    void revertEncryptionSwitch(boolean value) {
        encryptionSwitch.setOnCheckedChangeListener(null);
        encryptionSwitch.setChecked(value);
        encryptionSwitch.setOnCheckedChangeListener((button, checked) -> configureEncryption(checked));
    }
    interface PasswordAction { void run(String password); }
    void passwordDialog(String title, boolean confirm, PasswordAction action) {
        passwordDialog(title, confirm, action, false);
    }
    void passwordDialog(String title, boolean confirm, PasswordAction action, boolean comparing) {
        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(24), dp(8), dp(24), 0);
        EditText first = new EditText(this); first.setHint(getString(R.string.password_hint)); first.setSingleLine(true); first.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD); form.addView(first, new LinearLayout.LayoutParams(-1, dp(54)));
        EditText second = null; if (confirm) { second = new EditText(this); second.setHint(getString(R.string.password_repeat_hint)); second.setSingleLine(true); second.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD); form.addView(second, new LinearLayout.LayoutParams(-1, dp(54))); }
        final EditText repeated = second;
        // Reverting the switch must cover BOTH cancel paths: tapping the "Cancel"
        // button only dismisses the dialog (Dialog.dismiss(), not cancel()), so
        // OnCancelListener alone never fires for it — only for back-press/outside-touch.
        // Relying on just one of the two left the switch visibly ON with no password
        // ever saved whenever the user tapped Cancel explicitly.
        Runnable revertSwitchIfConfirm = () -> { if (confirm && !comparing) revertEncryptionSwitch(false); };
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setMessage(confirm ? getString(comparing ? R.string.compare_password : R.string.password_message_set) : getString(R.string.password_message_unlock)).setView(form)
                .setNegativeButton(getString(R.string.action_cancel), (dialogInterface, which) -> revertSwitchIfConfirm.run())
                .setPositiveButton(comparing ? android.R.string.ok : confirm ? R.string.action_enable : R.string.action_restore, null).create();
        dialog.setOnCancelListener(ignored -> revertSwitchIfConfirm.run());
        track(dialog);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> { String password = first.getText().toString(); if (password.length() < 8 || (repeated != null && !password.equals(repeated.getText().toString()))) { first.setError(repeated == null ? getString(R.string.password_error_length) : getString(R.string.password_error_mismatch)); return; } dialog.dismiss(); action.run(password); })); dialog.show();
    }
    void restoreSelected(Uri uri) {
        if (activeOperation != null) return;
        showRestoreProgress(getString(R.string.restore_progress_checking));
        new Thread(() -> {
            try {
                boolean encrypted = BackupManager.isEncrypted(this, uri);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    hideRestoreProgress();
                    if (encrypted) passwordDialog(getString(R.string.password_unlock_title), false,
                            password -> restoreWithPassword(uri, password));
                    else restoreWithPassword(uri, null);
                });
            } catch (Exception e) {
                hideRestoreProgress();
                notice(this, getString(R.string.notice_restore_failed_title), e.getMessage());
            }
        }, "contacts-check-restore").start();
    }
    void restoreWithPassword(Uri uri, String password) {
        showRestoreProgress(getString(R.string.restore_progress_preparing));
        new Thread(() -> {
            try {
                BackupArchiveReader.ArchiveData archiveData = BackupManager.openArchive(this, uri, password, null);
                AndroidContactsSnapshot snapshot = BackupManager.resolveSnapshot(archiveData);
                BackupAnalysis analysis = BackupAnalyzer.analyze(snapshot);
                // SIM card enumeration is a ContentProvider query that some
                // OEM simphonebook providers answer slowly, so it runs here on
                // the background thread rather than when the restore dialog is
                // built on the UI thread.
                List<Integer> simCards = SimContactsReader.activeAdnSubscriptionIds(getContentResolver());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    hideRestoreProgress();
                    showRestoreSelectionDialog(snapshot, analysis, simCards);
                });
            } catch (Exception e) {
                // GCM's own authentication check is exactly what fails when
                // the wrong password derives the wrong key — a real crypto
                // signal, not a guess. Anything else (corrupt archive, I/O
                // error, oversized entry, etc.) gets its real message
                // instead of always blaming the password.
                String message = (e instanceof javax.crypto.AEADBadTagException
                        || e instanceof javax.crypto.BadPaddingException
                        || e instanceof SecurityException)
                        ? getString(R.string.error_wrong_password)
                        : (e.getMessage() != null ? e.getMessage() : getString(R.string.error_wrong_password));
                runOnUiThread(() -> { hideRestoreProgress(); notice(this, getString(R.string.notice_restore_failed_title), message); });
            }
        }).start();
    }

    static String keepLabel(Context c, int keep) {
        return keep > 100 ? c.getString(R.string.keep_all_label) : c.getResources().getQuantityString(R.plurals.backup_sets_count, keep, keep);
    }

    static String retentionLabel(Context c) {
        RetentionPolicy policy = BackupManager.retentionPolicy(c);
        if (policy.keepAll()) return c.getString(R.string.keep_all_label);
        if (policy.mode == RetentionPolicy.Mode.PERIODIC) {
            String counts = c.getString(R.string.retention_periodic_label, policy.dailyKeep, policy.weeklyKeep, policy.monthlyKeep);
            return c.getString(R.string.retention_periodic_summary, c.getString(R.string.dialog_retention_periodic_title), counts);
        }
        return keepLabel(c, policy.simpleKeep);
    }

    /** Plain-language "N things" label for a category's item count, e.g. "12 data fields". */
    static String categoryCountLabel(Context c, RestoreCategory category, int count) {
        android.content.res.Resources r = c.getResources();
        switch (category) {
            case CONTACT_INFO: return r.getQuantityString(R.plurals.data_fields_count, count, count);
            case PHOTOS: return r.getQuantityString(R.plurals.photos_count, count, count);
            case GROUPS: return r.getQuantityString(R.plurals.groups_count, count, count);
            case ADDITIONAL_DATA: return r.getQuantityString(R.plurals.fields_count, count, count);
            case ACCOUNT_INFO: return r.getQuantityString(R.plurals.account_contacts_count, count, count);
            case SIM_CONTACTS: return r.getQuantityString(R.plurals.sim_contacts_count, count, count);
            default: return String.valueOf(count);
        }
    }

    /**
     * Shows what the backup contains and lets the user choose which
     * categories to materialize into the Contacts Provider (spec sections
     * 6–9). Only the recommended categories are pre-selected; the rest can
     * be added by the user. Nothing is restored until "Restore" is tapped;
     * "Cancel" leaves the Contacts Provider untouched. The backup itself is
     * never modified regardless of the choice made here. Tapping anywhere
     * in a row — including its text — toggles that row's checkbox.
     */
    void showRestoreSelectionDialog(AndroidContactsSnapshot snapshot, BackupAnalysis analysis, List<Integer> simCards) {
        showRestoreSelectionDialog(snapshot, analysis, simCards, null, SimRestoreDestination.DEVICE, SimTarget.ORIGINAL_CARDS);
    }

    private void showRestoreSelectionDialog(AndroidContactsSnapshot snapshot, BackupAnalysis analysis, List<Integer> simCards,
                                            RestoreOptions previous, SimRestoreDestination previousDestination, int previousTarget) {
        LinearLayout panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22), dp(20), dp(22), dp(16));
        panel.setBackground(rounded(card, 22));

        panel.addView(heading(getString(R.string.restore_dialog_title), 20, resColor(R.color.text_primary)), margins(0, 0, 0, 4));

        String contactsPart = getResources().getQuantityString(R.plurals.contacts_count, analysis.contactCount, analysis.contactCount);
        String fieldsPart = getResources().getQuantityString(R.plurals.data_fields_count, analysis.dataRowCount, analysis.dataRowCount);
        String summary = getString(R.string.restore_dialog_summary, contactsPart, fieldsPart);
        panel.addView(label(summary, 12, muted), margins(0, 0, 0, 14));

        ScrollView scroll = new ScrollView(this);
        // Keep the scrollbar always visible (not just while actively
        // scrolling) so it's obvious there are more categories below —
        // the checkbox list can exceed the dialog's visible height.
        scroll.setScrollbarFadingEnabled(false);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));

        Dialog dialog = new Dialog(this);
        track(dialog);
        LinkedHashMap<RestoreCategory, CheckBox> boxes = new LinkedHashMap<>();
        if (!snapshot.contacts.isEmpty()) {
            Button pick = button(getString(R.string.compare_pick), resColor(R.color.button_surface));
            pick.setMinimumHeight(dp(48));
            pick.setOnClickListener(v -> ContactPicker.show(this, snapshot, contacts -> {
                dialog.dismiss();
                EnumSet<RestoreCategory> checked = EnumSet.noneOf(RestoreCategory.class);
                boxes.forEach((category, box) -> { if (box.isChecked()) checked.add(category); });
                reviewSelection(snapshot, contacts, RestoreOptions.of(checked), SimRestoreDestination.DEVICE, SimTarget.ORIGINAL_CARDS);
            }));
            content.addView(pick, margins(0, 0, 0, 8));
        }
        final int simCount = analysis.countFor(RestoreCategory.SIM_CONTACTS);
        // Recommended categories first, then the SIM section, then the
        // less-likely extra options — so the choices people actually make sit
        // together at the top of the list.
        for (RestoreCategory category : RestoreCategory.values()) {
            if (category == RestoreCategory.SIM_CONTACTS || !category.recommended) continue;
            addCategoryRow(content, boxes, analysis, category);
        }
        // SIM contacts get a dedicated row with its own destination choice
        // (device / SIM card / both) above the not-recommended categories.
        final SimSection simSection = simCount > 0 ? buildSimRestoreSection(content, simCount, simCards) : null;
        for (RestoreCategory category : RestoreCategory.values()) {
            if (category == RestoreCategory.SIM_CONTACTS || category.recommended) continue;
            addCategoryRow(content, boxes, analysis, category);
        }
        if (previous != null) {
            boxes.forEach((category, box) -> box.setChecked(previous.includes(category)));
            if (simSection != null) {
                simSection.box.setChecked(previous.includes(RestoreCategory.SIM_CONTACTS));
                simSection.destination.check(previousDestination == SimRestoreDestination.BOTH ? SimSection.ID_BOTH
                        : previousDestination == SimRestoreDestination.SIM_CARD ? SimSection.ID_SIM_CARD : SimSection.ID_DEVICE);
                simSection.targetSubscriptionIdByRadioId.forEach((id, sub) -> {
                    if (sub == previousTarget && simSection.target != null) simSection.target.check(id);
                });
            }
        }
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout buttons = new LinearLayout(this); buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = button(getString(R.string.action_cancel), resColor(R.color.button_surface)); cancel.setTextColor(resColor(R.color.button_text));
        Button restore = button(getString(R.string.action_restore), mint); restore.setTextColor(resColor(R.color.accent_ink));
        buttons.addView(cancel, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams restoreParams = new LinearLayout.LayoutParams(0, dp(48), 1); restoreParams.setMarginStart(dp(10));
        buttons.addView(restore, restoreParams);
        panel.addView(buttons, margins(0, 14, 0, 0));

        dialog.setContentView(panel);
        dialog.setCancelable(true);
        Window window = dialog.getWindow();
        if (window != null) {
            int[] size = windowPixels();
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(Math.min(dp(420), size[0] * 92 / 100), Math.min(dp(620), size[1] * 86 / 100));
        }

        cancel.setOnClickListener(v -> dialog.dismiss());
        restore.setOnClickListener(v -> {
            LinkedHashSet<RestoreCategory> selected = new LinkedHashSet<>();
            for (Map.Entry<RestoreCategory, CheckBox> entry : boxes.entrySet()) {
                if (entry.getValue().isChecked()) selected.add(entry.getKey());
            }
            SimRestoreDestination destination = SimRestoreDestination.DEVICE;
            int targetSubId = SimTarget.ORIGINAL_CARDS;
            if (simSection != null && simSection.box.isChecked()) {
                selected.add(RestoreCategory.SIM_CONTACTS);
                switch (simSection.destination.getCheckedRadioButtonId()) {
                    case SimSection.ID_SIM_CARD: destination = SimRestoreDestination.SIM_CARD; break;
                    case SimSection.ID_BOTH: destination = SimRestoreDestination.BOTH; break;
                    default: destination = SimRestoreDestination.DEVICE;
                }
                targetSubId = simSection.resolveTarget(destination);
            }
            dialog.dismiss();
            checkDuplicates(snapshot, RestoreOptions.of(selected), destination, targetSubId);
        });
        dialog.show();
    }

    void reviewSelection(AndroidContactsSnapshot source, List<AndroidContactSnapshot> contacts) {
        reviewSelection(source, contacts, null, SimRestoreDestination.DEVICE, SimTarget.ORIGINAL_CARDS);
    }

    private void reviewSelection(AndroidContactsSnapshot source, List<AndroidContactSnapshot> contacts,
                                 RestoreOptions options, SimRestoreDestination destination, int target) {
        comparison.work(() -> {
            AndroidContactsSnapshot subset = SnapshotSelection.select(source, contacts);
            subset.simContacts.clear();
            if (options != null && options.includes(RestoreCategory.SIM_CONTACTS)) subset.simContacts.addAll(source.simContacts);
            BackupAnalysis analysis = BackupAnalyzer.analyze(subset);
            List<Integer> cards = SimContactsReader.activeAdnSubscriptionIds(getContentResolver());
            return () -> showRestoreSelectionDialog(subset, analysis, cards, options, destination, target);
        });
    }

    private void checkDuplicates(AndroidContactsSnapshot snapshot, RestoreOptions options,
                                 SimRestoreDestination destination, int targetSubId) {
        Runnable restoreAll = () -> performRestore(snapshot, options, destination, targetSubId);
        if (snapshot.contacts.isEmpty() || options.selectedCategories().stream().allMatch(c -> c == RestoreCategory.SIM_CONTACTS)) {
            restoreAll.run();
            return;
        }
        comparison.work(() -> {
            List<AndroidContactSnapshot> missing;
            try {
                missing = ContactComparison.missingFromPhone(snapshot, ContactsSnapshotReader.readIdentities(this), PhoneIdentity.country(this));
            } catch (Exception | OutOfMemoryError unavailable) {
                return () -> track(new AlertDialog.Builder(this).setMessage(R.string.compare_unchecked)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.compare_anyway, (d, w) -> restoreAll.run()).show());
            }
            int matches = snapshot.contacts.size() - missing.size();
            if (matches == 0) return restoreAll;
            return () -> {
                AlertDialog.Builder prompt = new AlertDialog.Builder(this)
                        .setMessage(getString(R.string.compare_duplicates, matches))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setNeutralButton(R.string.compare_anyway, (d, w) -> restoreAll.run());
                if (!missing.isEmpty()) prompt.setPositiveButton(R.string.compare_only_missing,
                        (d, w) -> reviewSelection(snapshot, missing, options, destination, targetSubId));
                track(prompt.show());
            };
        });
    }

    private void addCategoryRow(LinearLayout content, LinkedHashMap<RestoreCategory, CheckBox> boxes,
                                BackupAnalysis analysis, RestoreCategory category) {
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(10), 0, dp(10));

        CheckBox box = restoreCheckbox();
        box.setChecked(category.recommended);
        boxes.put(category, box);
        LinearLayout.LayoutParams boxParams = new LinearLayout.LayoutParams(-2, -2);
        boxParams.topMargin = dp(2);
        row.addView(box, boxParams);

        LinearLayout words = new LinearLayout(this); words.setOrientation(LinearLayout.VERTICAL);
        String count = categoryCountLabel(this, category, analysis.countFor(category));
        words.addView(label(getString(category.titleRes) + "  ·  " + count, 14, resColor(R.color.text_primary)));
        words.addView(label(getString(category.descriptionRes) + " " + getString(category.exampleRes), 11, muted));
        if (!category.recommended) {
            words.addView(label(getString(R.string.restore_not_recommended, getString(category.notRecommendedReasonRes)), 11, resColor(R.color.amber)));
        }
        LinearLayout.LayoutParams wordParams = new LinearLayout.LayoutParams(0, -2, 1);
        wordParams.setMarginStart(dp(10));
        row.addView(words, wordParams);

        row.setOnClickListener(v -> box.toggle());
        content.addView(row);
    }

    private CheckBox restoreCheckbox() {
        CheckBox box = new CheckBox(this);
        box.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{resColor(R.color.good), muted}));
        return box;
    }

    private static final class SimSection {
        static final int ID_DEVICE = 1, ID_SIM_CARD = 2, ID_BOTH = 3;
        final CheckBox box;
        final RadioGroup destination;
        /** Which card to write SIM entries to; {@code null} when there are not at least two available cards. */
        final RadioGroup target;
        /**
         * The card written when no card picker is shown: the single available
         * card's subscription id, or {@link SimTarget#ORIGINAL_CARDS} when the
         * device exposes no SIM phonebook at all.
         */
        final int fixedTargetSubId;
        final Map<Integer, Integer> targetSubscriptionIdByRadioId;
        SimSection(CheckBox box, RadioGroup destination, RadioGroup target, int fixedTargetSubId, Map<Integer, Integer> targetSubscriptionIdByRadioId) {
            this.box = box;
            this.destination = destination;
            this.target = target;
            this.fixedTargetSubId = fixedTargetSubId;
            this.targetSubscriptionIdByRadioId = targetSubscriptionIdByRadioId;
        }
        int resolveTarget(SimRestoreDestination dest) {
            // The card picker is a restore-to choice: it only matters when the
            // destination actually writes to a SIM card. For a device-only
            // restore no card applies.
            if (dest != SimRestoreDestination.SIM_CARD && dest != SimRestoreDestination.BOTH) {
                return SimTarget.ORIGINAL_CARDS;
            }
            if (target == null) return fixedTargetSubId;
            Integer subId = targetSubscriptionIdByRadioId.get(target.getCheckedRadioButtonId());
            return subId != null ? subId : fixedTargetSubId;
        }
    }

    /**
     * Builds the SIM contacts section of the restore-selection dialog: a
     * checkbox row (like every other category) plus a destination radio
     * group — restore as device contacts, write back to the SIM card, or
     * both. The radios are only enabled while the category is checked.
     */
    private SimSection buildSimRestoreSection(LinearLayout content, int simCount, List<Integer> simCards) {
        LinearLayout simRow = new LinearLayout(this); simRow.setOrientation(LinearLayout.HORIZONTAL); simRow.setGravity(Gravity.TOP);
        simRow.setPadding(0, dp(10), 0, dp(6));

        CheckBox box = restoreCheckbox();
        box.setChecked(RestoreCategory.SIM_CONTACTS.recommended);
        LinearLayout.LayoutParams boxParams = new LinearLayout.LayoutParams(-2, -2);
        boxParams.topMargin = dp(2);
        simRow.addView(box, boxParams);

        LinearLayout words = new LinearLayout(this); words.setOrientation(LinearLayout.VERTICAL);
        String count = categoryCountLabel(this, RestoreCategory.SIM_CONTACTS, simCount);
        words.addView(label(getString(R.string.category_sim_title) + "  ·  " + count, 14, resColor(R.color.text_primary)));
        words.addView(label(getString(R.string.category_sim_description) + " " + getString(R.string.category_sim_example), 11, muted));
        LinearLayout.LayoutParams wordParams = new LinearLayout.LayoutParams(0, -2, 1);
        wordParams.setMarginStart(dp(10));
        simRow.addView(words, wordParams);
        simRow.setOnClickListener(v -> box.toggle());
        content.addView(simRow);

        // A single heading frames the whole choice as a question about the
        // entries' destination — "restore them to X" — so the options below
        // read as places to put the contacts, never as a second filter over
        // which entries get restored.
        LinearLayout destinationBox = new LinearLayout(this); destinationBox.setOrientation(LinearLayout.VERTICAL);
        destinationBox.addView(label(getString(R.string.sim_restore_destination_title), 11, muted));
        RadioGroup destination = new RadioGroup(this);
        destination.setOrientation(RadioGroup.VERTICAL);
        RadioButton device = new RadioButton(this); device.setText(getString(R.string.sim_restore_device));
        RadioButton simCard = new RadioButton(this); simCard.setText(getString(R.string.sim_restore_sim_card));
        RadioButton both = new RadioButton(this); both.setText(getString(R.string.sim_restore_both));
        device.setId(SimSection.ID_DEVICE);
        simCard.setId(SimSection.ID_SIM_CARD);
        both.setId(SimSection.ID_BOTH);
        device.setChecked(true);
        destination.addView(device);
        destination.addView(simCard);
        destination.addView(both);
        destinationBox.addView(destination);
        LinearLayout.LayoutParams destParams = new LinearLayout.LayoutParams(-1, -2);
        destParams.setMarginStart(dp(6));
        destParams.bottomMargin = dp(10);
        content.addView(destinationBox, destParams);

        // "Restore to which card?" — only relevant once the user picks a SIM
        // destination (SIM card or both), and only when the device currently
        // exposes more than one SIM phonebook. It is purely a restore-to
        // choice for the entries being restored. With a single available card
        // — or none — there is no picker and that card is used directly.
        final SimTargetOptions targetOptions = buildSimTargetOptions(content, simCards);

        box.setOnCheckedChangeListener((btn, checked) -> {
            device.setEnabled(checked);
            simCard.setEnabled(checked);
            both.setEnabled(checked);
            RadioGroup target = targetOptions.group;
            if (target != null) target.setVisibility(checked && !device.isChecked() ? View.VISIBLE : View.GONE);
        });
        destination.setOnCheckedChangeListener((group, checkedId) -> {
            RadioGroup target = targetOptions.group;
            if (target != null) target.setVisibility(box.isChecked() && checkedId != SimSection.ID_DEVICE ? View.VISIBLE : View.GONE);
        });
        return new SimSection(box, destination, targetOptions.group, targetOptions.fixedTargetSubId, targetOptions.subscriptionIdByRadioId);
    }

    private static final class SimTargetOptions {
        final RadioGroup group; // null when there are not two cards to choose between
        final int fixedTargetSubId; // the single available card, or SimTarget.ORIGINAL_CARDS when none
        final Map<Integer, Integer> subscriptionIdByRadioId;
        SimTargetOptions(RadioGroup group, int fixedTargetSubId, Map<Integer, Integer> map) {
            this.group = group;
            this.fixedTargetSubId = fixedTargetSubId;
            this.subscriptionIdByRadioId = map;
        }
    }

    /**
     * Builds the "restore to which card?" radio group appended under the SIM
     * destination radios. It is a pure restore-to choice — the destination of
     * the SIM contacts being restored, never a second filter on top of the
     * count shown in the category row. {@code simCards} is the list of
     * subscription ids that currently expose a SIM phonebook, fetched off the
     * UI thread by the restore flow (never a ContentProvider query here).
     * When the device exposes zero cards there is nothing to pick and the
     * restore falls back to the default card; when it exposes exactly one
     * there is nothing to pick either and that card is used directly.
     */
    private SimTargetOptions buildSimTargetOptions(LinearLayout content, List<Integer> simCards) {
        if (simCards.isEmpty()) return new SimTargetOptions(null, SimTarget.ORIGINAL_CARDS, Collections.<Integer, Integer>emptyMap());
        if (simCards.size() == 1) return new SimTargetOptions(null, simCards.get(0), Collections.<Integer, Integer>emptyMap());

        RadioGroup target = new RadioGroup(this);
        target.setOrientation(RadioGroup.VERTICAL);
        target.addView(label(getString(R.string.sim_target_title), 11, muted));
        Map<Integer, Integer> targetSubscriptionIdByRadioId = new HashMap<>();
        for (int i = 0; i < simCards.size(); i++) {
            RadioButton card = new RadioButton(this);
            card.setText(getString(R.string.sim_target_card, i + 1));
            int radioId = SimSection.ID_BOTH + 1 + i;
            card.setId(radioId);
            card.setChecked(i == 0);
            targetSubscriptionIdByRadioId.put(radioId, simCards.get(i));
            target.addView(card);
        }
        LinearLayout.LayoutParams targetParams = new LinearLayout.LayoutParams(-1, -2);
        targetParams.setMarginStart(dp(6));
        targetParams.bottomMargin = dp(10);
        content.addView(target, targetParams);
        target.setVisibility(View.GONE);
        return new SimTargetOptions(target, SimTarget.ORIGINAL_CARDS, targetSubscriptionIdByRadioId);
    }

    void performRestore(AndroidContactsSnapshot snapshot, RestoreOptions options) {
        performRestore(snapshot, options, SimRestoreDestination.DEVICE, SimTarget.ORIGINAL_CARDS);
    }

    void performRestore(AndroidContactsSnapshot snapshot, RestoreOptions options, SimRestoreDestination simDestination) {
        performRestore(snapshot, options, simDestination, SimTarget.ORIGINAL_CARDS);
    }

    void performRestore(AndroidContactsSnapshot snapshot, RestoreOptions options, SimRestoreDestination simDestination, int targetSubId) {
        if (activeOperation != null) return;
        comparison.invalidatePhone();
        ContactOperation operation = new ContactOperation(false);
        activeOperation = operation;
        renderOperation();
        Context app = LocaleHelper.wrap(getApplicationContext());
        new Thread(() -> {
            try {
                RestoreResult result = BackupManager.restoreWithOptions(app, snapshot, options,
                        simDestination, targetSubId, new BackupManager.RestoreProgress() {
                            @Override public void update(String message, int current, int total) {}

                            @Override public void records(int processed, int total, int restored) {
                                operation.postCounts(processed, total, restored);
                            }

                            @Override public void phase(ContactsSnapshotRestorer.RestoreProgress.Phase phase) {
                                if (phase == ContactsSnapshotRestorer.RestoreProgress.Phase.FINALIZING) {
                                    operation.postFinishing();
                                }
                            }
                        });
                BackupManager.prefs(app).edit().putLong("lastRestore", System.currentTimeMillis())
                    .putInt("lastRestoreCount", result.contactsCreated).apply();
                int title = result.hasErrors() ? R.string.notice_restore_completed_issues_title
                        : result.hasWarnings() ? R.string.notice_restore_completed_warnings_title
                        : R.string.notice_restore_complete_title;
                UI.post(() -> {
                    finishOperation(operation);
                    notice(app, app.getString(title), result.briefSummary(app));
                });
            } catch (Exception e) {
                UI.post(() -> {
                    finishOperation(operation);
                    notice(app, app.getString(R.string.notice_restore_failed_title), e.getMessage());
                });
            }
        }, "contacts-restore").start();
    }

    private static MainActivity finishOperation(ContactOperation operation) {
        if (activeOperation != operation) return null;
        activeOperation = null;
        MainActivity live = resumed.get();
        if (live != null) {
            live.load();
            live.renderOperation();
        }
        return live;
    }

    private void renderOperation() {
        if (isDestroyed() || isFinishing()) return;
        ContactOperation operation = activeOperation;
        backupButton.setEnabled(operation == null);
        restoreButton.setEnabled(operation == null);
        if (operation == null) {
            if (showingOperation) hideRestoreProgress();
            return;
        }
        showingOperation = true;
        showProgress(operation.backup, operation.message(this));
        boolean indeterminate = operation.total <= 0 || operation.finishing;
        recordProgress.setIndeterminate(indeterminate);
        if (!indeterminate) {
            recordProgress.setMax(operation.total);
            recordProgress.setProgress(operation.processed);
        }
    }

    private static final class ContactOperation {
        private final boolean backup;
        private int processed, restored;
        private int total = -1;
        private boolean finishing;
        private long lastPublished;

        ContactOperation(boolean backup) { this.backup = backup; }

        void postCounts(int processed, int total, int restored) {
            long now = SystemClock.uptimeMillis();
            if (processed > 1 && processed != total && now - lastPublished < 100) return;
            lastPublished = now;
            UI.post(() -> {
                if (activeOperation != this) return;
                this.processed = processed;
                this.total = total;
                this.restored = restored;
                if (backup && processed == total) finishing = true;
                refresh();
            });
        }

        void postFinishing() {
            UI.post(() -> {
                if (activeOperation != this) return;
                finishing = true;
                refresh();
            });
        }

        private void refresh() {
            MainActivity live = resumed.get();
            if (live != null) live.renderOperation();
        }

        String message(Context context) {
            if (total < 0) return context.getString(backup
                    ? R.string.status_backing_up : R.string.restore_progress_preparing);
            String counts = backup ? context.getString(R.string.backup_progress_exported, processed, total)
                    : context.getString(R.string.restore_progress_counts, processed, total, restored);
            if (!finishing) return counts;
            return counts + "\n" + context.getString(backup
                    ? R.string.backup_progress_saving : R.string.restore_progress_finalizing);
        }
    }

    void showRestoreProgress(String message) {
        showProgress(false, message);
    }

    private void showProgress(boolean backup, String message) {
        if (isDestroyed() || isFinishing()) return;
        if (restoreProgress != null && restoreProgress.isShowing()) {
            restoreProgressText.setText(message);
            return;
        }
        LinearLayout panel = column();
        panel.setPadding(dp(24), dp(8), dp(24), dp(16));
        restoreProgressText = label(message, 14, resColor(R.color.text_primary));
        panel.addView(restoreProgressText, margins(0, 0, 0, 10));
        recordProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        recordProgress.setIndeterminate(true);
        panel.addView(recordProgress, new LinearLayout.LayoutParams(-1, dp(8)));
        if (!backup) {
            panel.addView(label(getString(R.string.restore_progress_note), 12, resColor(R.color.subtitle)),
                    margins(0, 12, 0, 0));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(panel);
        restoreProgress = new AlertDialog.Builder(this)
                .setTitle(backup ? R.string.status_backing_up : R.string.restore_progress_restoring_contacts)
                .setView(scroll).setCancelable(false).show();
    }

    void hideRestoreProgress() {
        runOnUiThread(() -> {
            if (restoreProgress != null) restoreProgress.dismiss();
            restoreProgress = null;
            restoreProgressText = null;
            recordProgress = null;
            showingOperation = false;
        });
    }
    public static void notice(Context context, String title, String body) { new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(context, title + ": " + body, Toast.LENGTH_LONG).show()); }
    static void showScheduledNotification(Context context, String result, String category, String reason) {
        try {
            NotificationSettings.createChannels(context);
            if (!NotificationSettings.canPost(context, category)) return;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            Intent open = new Intent(context, MainActivity.class);
            if (reason != null) open.putExtra("notification_action", reason);
            PendingIntent pending = PendingIntent.getActivity(context, 91, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            boolean error = NotificationSettings.ERROR.equals(category);
            String title = context.getString(error ? R.string.notification_backup_failed_title
                    : NotificationSettings.SUCCESS.equals(category) ? R.string.notification_backup_complete_title
                    : R.string.notification_backup_needs_attention_title);
            String message = result == null ? context.getString(R.string.notification_backup_not_completed) : result;
            Notification.Builder builder = new Notification.Builder(context, NotificationSettings.channelId(category))
                    .setSmallIcon(R.drawable.ic_backup_notification).setContentTitle(title).setContentText(message)
                    .setAutoCancel(true).setContentIntent(pending)
                    .setCategory(error ? Notification.CATEGORY_ERROR : Notification.CATEGORY_STATUS)
                    .setStyle(new Notification.BigTextStyle().bigText(message));
            manager.notify(91, builder.build());
        } catch (Exception error) { Log.e("LibreContactsBackup", "Unable to show scheduled backup notification", error); }
    }
    /**
     * Tells the user exact alarms are missing and must be granted for on-time
     * backups. Tapping it opens the system Alarms & reminders screen for this
     * app directly (a content intent, not a trampoline). Never throws.
     */
    public static boolean showExactAlarmNotification(Context context) {
        try {
            NotificationSettings.createChannels(context);
            if (!NotificationSettings.canPost(context, NotificationSettings.WARNING)) return false;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            PendingIntent pending = PendingIntent.getActivity(context, 92, AlarmScheduler.exactRequestIntent(context), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = new Notification.Builder(context, NotificationSettings.channelId(NotificationSettings.WARNING));
            builder.setSmallIcon(R.drawable.ic_backup_notification).setContentTitle(context.getString(R.string.notification_backup_needs_attention_title)).setContentText(context.getString(R.string.schedule_exact_needed)).setAutoCancel(true).setContentIntent(pending).setCategory(Notification.CATEGORY_REMINDER);
            manager.notify(92, builder.build());
            return true;
        } catch (Exception error) {
            Log.e("LibreContactsBackup", "Unable to show exact-alarm notification", error);
            return false;
        }
    }

}
