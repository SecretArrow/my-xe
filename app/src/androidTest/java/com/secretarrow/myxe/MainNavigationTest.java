package com.secretarrow.myxe;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.secretarrow.myxe.R;

import org.junit.Test;
import org.junit.runner.RunWith;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.allOf;

/** E2E: the app launches and every top-level screen renders its key views. */
@RunWith(AndroidJUnit4.class)
public class MainNavigationTest extends BaseUiTest {
    @Test public void walletScreenShowsEmptyStateAndAddButton() {
        onView(withId(R.id.fab_add)).check(matches(isDisplayed()));
        onView(withText(R.string.wallets_empty_title)).check(matches(isDisplayed()));
        onView(withId(R.id.tv_wallet_count)).check(matches(withText("0 dompet")));
    }

    @Test public void faucetScreenRendersStatusAndConfig() {
        tab(R.id.nav_faucet);
        onView(allOf(withId(R.id.btn_start), isDisplayed())).check(matches(isDisplayed()));
        onView(allOf(withText(R.string.faucet_state_idle), isDisplayed())).check(matches(isDisplayed()));
        // the 2x2 run-controls grid is taller than the old one-row bar: scroll the config into view
        onView(withId(R.id.et_requests)).perform(scrollTo()).check(matches(isDisplayed()));
        if (!com.secretarrow.myxe.BuildConfig.LITE) {
            // root/adb methods only exist in the full flavor
            onView(withId(R.id.rb_root)).perform(scrollTo()).check(matches(isDisplayed()));
        }
    }

    @Test public void sendScreenRendersConfig() {
        tab(R.id.nav_send);
        onView(allOf(withId(R.id.btn_start), isDisplayed())).check(matches(isDisplayed()));
        onView(withId(R.id.et_count)).perform(scrollTo()).check(matches(isDisplayed()));
        onView(allOf(withId(R.id.stat_sent), isDisplayed())).check(matches(withText("0")));
    }

    @Test public void logsScreenStartsEmpty() {
        tab(R.id.nav_logs);
        onView(withText(R.string.logs_empty_text)).check(matches(isDisplayed()));
        onView(withId(R.id.btn_clear)).check(matches(isDisplayed()));
    }

    @Test public void settingsScreenListsPermissions() {
        tab(R.id.nav_settings);
        onView(withText(R.string.perm_notifications)).perform(scrollTo()).check(matches(isDisplayed()));
        onView(withId(R.id.btn_save)).perform(scrollTo()).check(matches(isDisplayed()));
    }
}
