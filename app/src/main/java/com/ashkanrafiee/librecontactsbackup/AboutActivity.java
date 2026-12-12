package com.ashkanrafiee.librecontactsbackup;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.text.LineBreaker;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.BidiFormatter;
import android.text.Layout;
import android.text.TextDirectionHeuristics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public class AboutActivity extends Activity {
    private static final String WEBSITE_HOST = "librecontactsbackup.ashkanrafiee.com";
    static final String APP_WEBSITE = "https://" + WEBSITE_HOST + "/";
    private static final String SOURCE_URL = "https://github.com/AshkanRafiee/Libre-Contacts-Backup";
    static final String ISSUES_URL = SOURCE_URL + "/issues";
    static final String DONATION_URL = APP_WEBSITE + "#donate";
    static final String CONTACT_EMAIL = "librecontactsbackup.abstract692@passmail.net";
    static final String CONTACT = "mailto:" + CONTACT_EMAIL;
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final int CARD_GAP = 8;

    private AlertDialog activeDialog;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeHelper.wrap(LocaleHelper.wrap(base)));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Configuration config = getResources().getConfiguration();
        boolean rtl = config.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        FrameLayout host = new FrameLayout(this);
        host.setBackgroundColor(getColor(R.color.bg));
        host.setLayoutDirection(config.getLayoutDirection());
        host.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(edges.left, edges.top, edges.right, edges.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(host);

        LinearLayout root = column();
        root.setPadding(dp(16), dp(8), dp(16), 0);
        host.addView(root, new FrameLayout.LayoutParams(config.screenWidthDp >= 640 ? dp(600) : MATCH,
                MATCH, Gravity.CENTER_HORIZONTAL));
        root.addView(toolbar(rtl), spacing(0, 8));

        ScrollView scroll = new ScrollView(this);
        scroll.setId(R.id.about_scroll);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout body = column();
        body.setPadding(0, 0, 0, dp(8));
        scroll.addView(body, new ScrollView.LayoutParams(MATCH, WRAP));
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));

        body.addView(appHeader(config), cardSpacing(0, CARD_GAP));
        body.addView(description(), cardSpacing(0, CARD_GAP));
        View createdBy = linkRow(R.string.about_created_by_label, "Ashkan Rafiee", "https://AshkanRafiee.com");
        View license = linkRow(R.string.about_license_label, "GNU General Public License v3.0",
                SOURCE_URL + "/blob/main/LICENSE");
        if (config.screenWidthDp >= 380 && config.fontScale <= 1.15f) {
            LinearLayout pair = new LinearLayout(this);
            pair.setBaselineAligned(false);
            LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(0, MATCH, 1);
            first.setMarginEnd(dp(CARD_GAP));
            pair.addView(createdBy, first);
            pair.addView(license, new LinearLayout.LayoutParams(0, MATCH, 1));
            body.addView(pair, cardSpacing(0, CARD_GAP));
        } else {
            body.addView(createdBy, cardSpacing(0, CARD_GAP));
            body.addView(license, cardSpacing(0, CARD_GAP));
        }
        body.addView(linkRow(R.string.about_source_label, webAddress(SOURCE_URL), SOURCE_URL), cardSpacing(0, CARD_GAP));
        body.addView(linkRow(R.string.about_website_label, WEBSITE_HOST, APP_WEBSITE),
                cardSpacing(0, CARD_GAP));
        body.addView(linkRow(R.string.about_suggestions_label, webAddress(ISSUES_URL), ISSUES_URL),
                cardSpacing(0, CARD_GAP));
        body.addView(linkRow(R.string.about_contact_label, CONTACT_EMAIL, CONTACT), cardSpacing(0, CARD_GAP));
        body.addView(linkRow(R.string.about_donate_label, webAddress(DONATION_URL), DONATION_URL), cardSpacing(0, 0));

        View report = actionRow(R.string.about_report_issue_label, getString(R.string.about_report_issue_summary),
                true, v -> showReportDialog());
        report.setId(R.id.about_report_issue);
        body.addView(report, cardSpacing(10, 0));

        TextView footer = text(getString(R.string.about_footer, displayVersion()), 13, R.color.subtitle);
        footer.setGravity(Gravity.CENTER);
        body.addView(footer, spacing(8, 0));
    }

    private View toolbar(boolean rtl) {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this) {
            @Override public CharSequence getAccessibilityClassName() {
                return Button.class.getName();
            }
        };
        back.setText(rtl ? "›" : "‹");
        back.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 30);
        back.setTextColor(getColor(R.color.text_primary));
        back.setGravity(Gravity.CENTER);
        back.setTextDirection(View.TEXT_DIRECTION_LTR);
        back.setContentDescription(getString(R.string.about_back));
        back.setBackground(ripple(cardShape(R.color.button_surface, 24)));
        back.setOnClickListener(v -> finish());
        back.setFocusable(true);
        bar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView title = heading(getString(R.string.about_title), 26, R.color.text_primary);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP, 1);
        params.setMarginStart(dp(12));
        bar.addView(title, params);
        return bar;
    }

    private View appHeader(Configuration config) {
        boolean stacked = config.screenWidthDp < 360 || config.fontScale >= 1.3f;
        String name = getString(R.string.app_name);
        String tagline = getString(R.string.tagline_offline_private);
        String hint = getString(R.string.about_whats_new_hint);
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{getColor(R.color.hero_grad_start), getColor(R.color.hero_grad_end)});
        surface.setCornerRadius(dp(24));
        LinearLayout hero = actionCard(name + "\n" + tagline + "\n" + hint, surface, v -> showReleaseNotes());
        hero.setId(R.id.about_hero);
        hero.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        hero.setGravity(stacked ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        hero.setPaddingRelative(dp(16), dp(8), dp(16), dp(8));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(logo, new LinearLayout.LayoutParams(dp(64), dp(64)));

        LinearLayout labels = column();
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        int alignment = stacked ? Gravity.CENTER_HORIZONTAL : Gravity.START;
        TextView title = heading(name, 24, R.color.text_primary);
        title.setGravity(alignment);
        labels.addView(title, spacing(0, 0));
        TextView detail = text(tagline, 14, R.color.subtitle);
        detail.setGravity(alignment);
        labels.addView(detail, spacing(2, 0));

        TextView whatsNew = heading(hint, 14, R.color.link);
        whatsNew.setGravity(Gravity.CENTER);
        whatsNew.setBackground(cardShape(R.color.panel, 18));
        whatsNew.setPaddingRelative(dp(12), dp(4), dp(12), dp(4));
        LinearLayout.LayoutParams pill = new LinearLayout.LayoutParams(WRAP, WRAP);
        pill.gravity = alignment;
        pill.topMargin = dp(4);
        labels.addView(whatsNew, pill);

        LinearLayout.LayoutParams params = stacked ? spacing(12, 0)
                : new LinearLayout.LayoutParams(0, WRAP, 1);
        if (!stacked) params.setMarginStart(dp(14));
        hero.addView(labels, params);
        return hero;
    }

    private View description() {
        LinearLayout section = column();
        section.setGravity(Gravity.CENTER_VERTICAL);
        section.setBackground(cardShape(R.color.panel, 18));
        section.setPaddingRelative(dp(14), dp(8), dp(14), dp(8));
        TextView title = heading(getString(R.string.about_section_heading), 14, R.color.text_primary);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        section.addView(title, spacing(0, 3));
        section.addView(text(getString(R.string.about_section_body), 14, R.color.subtitle), spacing(0, 0));
        return section;
    }

    private View linkRow(int title, String value, String url) {
        return actionRow(title, value, false, v -> open(url));
    }

    private View actionRow(int titleResource, String value, boolean report, View.OnClickListener click) {
        String title = getString(titleResource);
        int detailColor = report ? R.color.accent_ink : R.color.link;
        GradientDrawable surface = cardShape(report ? R.color.accent : R.color.panel, 18);
        LinearLayout row = actionCard(title + "\n" + value, surface, click);
        row.setMinimumHeight(dp(48));
        int verticalPadding = dp(report ? 7 : 6);
        row.setPaddingRelative(dp(14), verticalPadding, dp(14), verticalPadding);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBaselineAligned(false);

        LinearLayout labels = column();
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        labels.addView(heading(title, report ? 16 : 15, report ? R.color.accent_ink : R.color.text_primary),
                spacing(0, 0));
        TextView detail = text(value, 14, detailColor);
        if (!report) {
            detail.setTextDirection(View.TEXT_DIRECTION_LTR);
            detail.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            detail.setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE);
            detail.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        }
        labels.addView(detail, spacing(2, 0));
        row.addView(labels, new LinearLayout.LayoutParams(0, WRAP, 1));

        boolean rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        TextView chevron = new TextView(this);
        chevron.setText(rtl ? "‹" : "›");
        chevron.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 24);
        chevron.setTextColor(getColor(detailColor));
        chevron.setTextDirection(View.TEXT_DIRECTION_LTR);
        chevron.setPaddingRelative(dp(12), 0, 0, 0);
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(chevron, new LinearLayout.LayoutParams(WRAP, WRAP));
        return row;
    }

    private LinearLayout actionCard(String label, GradientDrawable surface, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(this) {
            @Override public CharSequence getAccessibilityClassName() {
                return Button.class.getName();
            }
        };
        card.setBackground(ripple(surface));
        card.setContentDescription(label);
        card.setOnClickListener(click);
        card.setFocusable(true);
        return card;
    }

    private RippleDrawable ripple(GradientDrawable surface) {
        int tint = (getColor(R.color.link) & 0x00ffffff) | 0x26000000;
        return new RippleDrawable(ColorStateList.valueOf(tint), surface, null);
    }

    private GradientDrawable cardShape(int fill, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(getColor(fill));
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(getColor(color));
        view.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        return view;
    }

    private TextView heading(String value, int size, int color) {
        TextView view = text(value, size, color);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private LinearLayout.LayoutParams spacing(int top, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(top);
        params.bottomMargin = dp(bottom);
        return params;
    }

    private LinearLayout.LayoutParams cardSpacing(int top, int bottom) {
        LinearLayout.LayoutParams params = spacing(top, bottom);
        params.weight = 1;
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String webAddress(String url) {
        return url.substring("https://".length());
    }

    private void open(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(this, R.string.about_no_browser, Toast.LENGTH_SHORT).show();
        }
    }

    private String displayVersion() {
        boolean rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        return BidiFormatter.getInstance(rtl).unicodeWrap(BuildConfig.VERSION_NAME, TextDirectionHeuristics.LTR);
    }

    private void showReleaseNotes() {
        showDialog(new AlertDialog.Builder(this)
                .setTitle(getString(R.string.about_whats_new_in_version, displayVersion()))
                .setMessage(readReleaseNotes())
                .setPositiveButton(android.R.string.ok, null)
                .create());
    }

    private String readReleaseNotes() {
        StringBuilder notes = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                getResources().openRawResource(R.raw.release_notes), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) notes.append(line).append('\n');
        } catch (IOException | Resources.NotFoundException unavailable) {
            return getString(R.string.about_whats_new_unavailable);
        }
        String result = notes.toString().trim();
        return result.isEmpty() ? getString(R.string.about_whats_new_unavailable) : result;
    }

    private void showDialog(AlertDialog dialog) {
        if (activeDialog != null) activeDialog.dismiss();
        activeDialog = dialog;
        dialog.setOnDismissListener(dismissed -> {
            if (activeDialog == dismissed) activeDialog = null;
        });
        dialog.show();
    }

    @Override protected void onDestroy() {
        if (activeDialog != null) activeDialog.dismiss();
        super.onDestroy();
    }

    private void showReportDialog() {
        showDialog(new AlertDialog.Builder(this)
                .setTitle(getString(R.string.report_issue_title))
                .setMessage(getString(R.string.report_issue_consent_message))
                .setNegativeButton(getString(R.string.action_cancel), null)
                .setNeutralButton(getString(R.string.report_issue_without_diagnostics), (dialog, which) -> shareReport(false))
                .setPositiveButton(getString(R.string.report_issue_with_diagnostics), (dialog, which) -> shareReport(true))
                .create());
    }

    private void shareReport(boolean includeDiagnostics) {
        Intent share = buildShareIntent(includeDiagnostics);
        Intent email = buildEmailIntent(includeDiagnostics);
        try {
            if (share.resolveActivity(getPackageManager()) != null) {
                startActivity(Intent.createChooser(share, getString(R.string.report_issue_share_title)));
                return;
            }
            if (email.resolveActivity(getPackageManager()) != null) {
                startActivity(email);
                return;
            }
        } catch (Exception ignored) {
            try {
                if (email.resolveActivity(getPackageManager()) != null) {
                    startActivity(email);
                    return;
                }
            } catch (Exception ignoredEmail) { }
        }
        Toast.makeText(this, getString(R.string.report_issue_no_app), Toast.LENGTH_LONG).show();
    }

    Intent buildShareIntent(boolean includeDiagnostics) {
        return new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_EMAIL, new String[]{CONTACT_EMAIL})
                .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.report_issue_subject))
                .putExtra(Intent.EXTRA_TEXT, reportBody(includeDiagnostics));
    }

    Intent buildEmailIntent(boolean includeDiagnostics) {
        return new Intent(Intent.ACTION_SENDTO, Uri.parse(CONTACT))
                .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.report_issue_subject))
                .putExtra(Intent.EXTRA_TEXT, reportBody(includeDiagnostics));
    }

    private String reportBody(boolean includeDiagnostics) {
        String body = getString(R.string.report_issue_body);
        if (includeDiagnostics) body += "\n\n--- Technical diagnostics ---\n" + ReportDiagnostics.create(this);
        return body;
    }
}
