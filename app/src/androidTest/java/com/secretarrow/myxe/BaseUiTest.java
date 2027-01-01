package com.secretarrow.myxe;

import android.view.View;

import androidx.test.core.app.ActivityScenario;
import androidx.test.espresso.UiController;
import androidx.test.espresso.ViewAction;
import androidx.test.espresso.matcher.ViewMatchers;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.secretarrow.myxe.core.wallet.WalletStore;
import com.secretarrow.myxe.ui.MainActivity;

import org.hamcrest.Matcher;
import org.junit.After;
import org.junit.Before;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.function.BooleanSupplier;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.closeSoftKeyboard;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.hasMinimumChildCount;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;

/** Shared end-to-end helpers: launch the activity, navigate tabs, create wallets through the UI. */
@RunWith(AndroidJUnit4.class)
abstract class BaseUiTest {
    ActivityScenario<MainActivity> scenario;

    @Before
    public void launch() {
        WalletStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).replaceAll(new ArrayList<>());
        com.secretarrow.myxe.core.log.LogStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).clear();
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After
    public void tearDown() {
        if (scenario != null) scenario.close();
    }

    /** Waits for a background condition; fails the test loudly instead of continuing when it never becomes true. */
    static void waitFor(BooleanSupplier condition, long timeoutMs) {
        long until = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < until) {
            if (condition.getAsBoolean()) return;
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError("condition not met within " + timeoutMs + " ms");
    }

    /** Selects a bottom-navigation item by menu id. */
    static ViewAction selectTab(int menuId) {
        return new ViewAction() {
            @Override public Matcher<View> getConstraints() {
                return ViewMatchers.isAssignableFrom(BottomNavigationView.class);
            }

            @Override public String getDescription() {
                return "select bottom nav item " + menuId;
            }

            @Override public void perform(UiController uiController, View view) {
                ((BottomNavigationView) view).setSelectedItemId(menuId);
            }
        };
    }

    /** Matcher for a view that must be on screen (several screens share ids because hidden screens stay in the hierarchy). */
    static org.hamcrest.Matcher<android.view.View> shown(int id) {
        return org.hamcrest.Matchers.allOf(androidx.test.espresso.matcher.ViewMatchers.withId(id), androidx.test.espresso.matcher.ViewMatchers.isDisplayed());
    }

    void tab(int menuId) {
        onView(withId(R.id.bottom_nav)).perform(selectTab(menuId));
    }

    void createWallets(int count) {
        tab(R.id.nav_wallets);
        onView(withId(R.id.fab_add)).perform(click());
        onView(withText(R.string.wallet_action_create)).perform(click());
        onView(withId(R.id.et_count)).perform(replaceText(String.valueOf(count)), closeSoftKeyboard());
        onView(withText(R.string.create_button)).perform(click());
        waitFor(() -> WalletStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).count() >= count, 60000);
        waitForDialogGone();
        onView(shown(R.id.list)).check(matches(hasMinimumChildCount(count)));
    }

    /** Creation runs on a background thread; wait until the form dialog AND the progress overlay are gone. */
    void waitForDialogGone() {
        waitForViewGone(R.string.create_button, 60000);
        waitForViewGone(R.string.busy_creating, 120000);
    }

    void waitForViewGone(int textRes, long timeoutMs) {
        long until = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < until) {
            try {
                onView(withText(textRes)).check(matches(isDisplayed()));
                Thread.sleep(300);
            } catch (androidx.test.espresso.NoMatchingViewException | androidx.test.espresso.PerformException gone) {
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

}
