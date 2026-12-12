package com.ashkanrafiee.librecontactsbackup;

import static org.junit.Assert.assertNotNull;

import android.view.View;
import android.view.ViewParent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

/** The About screen must render the donation row linking to the website's donate section. */
@RunWith(AndroidJUnit4.class)
public class AboutDonateTest {

    private static final String DONATE_URL_ROW = "librecontactsbackup.ashkanrafiee.com/#donate";

    @Test public void about_screen_shows_the_donate_row_linking_to_the_donate_section() {
        try (ActivityScenario<AboutActivity> scenario = ActivityScenario.launch(AboutActivity.class)) {
            scenario.onActivity(activity -> {
                View label = HomeAndAboutUiTest.findText(activity.getWindow().getDecorView(),
                        activity.getString(R.string.about_donate_label));
                assertNotNull("donate label is missing", label);
                View donateRow = findClickableRow(label);
                assertNotNull("donate row is not clickable", donateRow);
                assertNotNull("donate row shows the wrong URL",
                        HomeAndAboutUiTest.findText(donateRow, DONATE_URL_ROW));
            });
        }
    }

    private View findClickableRow(View label) {
        for (ViewParent parent = label.getParent(); parent instanceof View; parent = parent.getParent()) {
            View view = (View) parent;
            if (view.hasOnClickListeners()) return view;
        }
        return null;
    }
}
