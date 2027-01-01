package com.secretarrow.myxe;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.secretarrow.myxe.R;

import org.junit.Test;
import org.junit.runner.RunWith;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;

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
        onView(withId(R.id.btn_start)).check(matches(isDisplayed()));
        onView(withText(R.string.faucet_state_idle)).check(matches(isDisplayed()));
        onView(withId(R.id.et_requests)).check(matches(isDisplayed()));
        onView(withId(R.id.rb_root)).check(matches(isDisplayed()));
    }

    @Test public void sendScreenRendersConfig() {
        tab(R.id.nav_send);
        onView(withId(R.id.btn_start)).check(matches(isDisplayed()));
        onView(withId(R.id.et_count)).check(matches(isDisplayed()));
        onView(withId(R.id.stat_sent)).check(matches(withText("0")));
    }

    @Test public void logsScreenStartsEmpty() {
        tab(R.id.nav_logs);
        onView(withText(R.string.logs_empty_text)).check(matches(isDisplayed()));
        onView(withId(R.id.btn_clear)).check(matches(isDisplayed()));
    }

    @Test public void settingsScreenListsPermissions() {
        tab(R.id.nav_settings);
        onView(withText(R.string.perm_notifications)).check(matches(isDisplayed()));
        onView(withId(R.id.btn_save)).check(matches(isDisplayed()));
    }
}
