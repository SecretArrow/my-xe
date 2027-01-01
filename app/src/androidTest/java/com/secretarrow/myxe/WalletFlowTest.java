package com.secretarrow.myxe;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.wallet.WalletEntry;
import com.secretarrow.myxe.core.wallet.WalletStore;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.closeSoftKeyboard;
import static androidx.test.espresso.action.ViewActions.longClick;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.hasMinimumChildCount;
import static androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.allOf;
import static org.junit.Assert.assertEquals;

/** E2E: create wallets through the dialog, open details, rename via long-press, verify storage. */
@RunWith(AndroidJUnit4.class)
public class WalletFlowTest extends BaseUiTest {
    @Test public void createWalletsAndOpenDetails() {
        createWallets(2);
        List<WalletEntry> all = WalletStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).load();
        assertEquals(2, all.size());
        assertEquals("wallet-1", all.get(0).name);
        assertEquals("wallet-2", all.get(1).name);
        all.get(0).verify();
        all.get(1).verify();

        // details dialog shows the address
        onView(allOf(withId(R.id.tv_name), withText("wallet-1"), isDisplayed())).perform(click());
        onView(withText(R.string.wallet_details_title)).check(matches(isDisplayed()));
        onView(allOf(withText(all.get(0).address), isDisplayed())).check(matches(isDisplayed()));
        onView(withText(R.string.action_close)).perform(click());
    }

    @Test public void createWalletsShowsInlineErrorForBadCount() {
        tab(R.id.nav_wallets);
        onView(withId(R.id.fab_add)).perform(click());
        onView(withText(R.string.wallet_action_create)).perform(click());
        onView(withId(R.id.et_count)).perform(replaceText("0"), closeSoftKeyboard());
        onView(withText(R.string.create_button)).perform(click());
        onView(withText("1–5000")).check(matches(isDisplayed()));
        onView(withText(R.string.action_cancel)).perform(click());
        assertEquals(0, WalletStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).count());
    }

    @Test public void longPressOpensActionsAndRenameWorks() {
        createWallets(1);
        onView(allOf(withId(R.id.tv_name), withText("wallet-1"), isDisplayed())).perform(longClick());
        onView(withText(R.string.wallet_rename)).perform(click());
        onView(withText(R.string.wallet_rename)).check(matches(isDisplayed())); // dialog title
        // the EditText is the only EditText in the dialog
        onView(allOf(isAssignableFrom(android.widget.EditText.class), isDisplayed())).perform(replaceText("dompet-utama"), closeSoftKeyboard());
        onView(withText(R.string.action_save)).perform(click());
        waitFor(() -> "dompet-utama".equals(WalletStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).load().get(0).name), 10000);
        onView(withText("dompet-utama")).check(matches(isDisplayed()));
    }

    @Test public void importFromPhraseCreatesVerifiedWallet() {
        tab(R.id.nav_wallets);
        onView(withId(R.id.fab_add)).perform(click());
        onView(withText(R.string.wallet_action_import)).perform(click());
        onView(withText(R.string.wallet_action_import_phrase)).perform(click());
        // valid BIP39 vector for 256 bits of zero entropy (checksum word is "art")
        String phrase = String.join(" ", java.util.Collections.nCopies(23, "abandon")) + " art";
        onView(withId(R.id.et_phrase)).perform(replaceText(phrase), closeSoftKeyboard());
        onView(withText(R.string.import_button)).perform(click());
        waitFor(() -> WalletStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).count() == 1, 30000);
        WalletEntry e = WalletStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).load().get(0);
        e.verify();
        assertEquals(phrase, e.recoveryPhrase);
        onView(shown(R.id.list)).check(matches(hasMinimumChildCount(1)));
    }

    @Test public void deleteWalletRemovesItFromStorage() {
        createWallets(1);
        onView(allOf(withId(R.id.tv_name), withText("wallet-1"), isDisplayed())).perform(longClick());
        onView(withText(R.string.wallet_delete)).perform(click());
        onView(withText(R.string.wallet_delete)).check(matches(isDisplayed())); // confirmation dialog title/button
        onView(allOf(withText(R.string.wallet_delete), isDisplayed())).perform(click());
        waitFor(() -> WalletStore.get(InstrumentationRegistry.getInstrumentation().getTargetContext()).count() == 0, 10000);
        onView(withText(R.string.wallets_empty_title)).check(matches(isDisplayed()));
        onView(withId(R.id.tv_wallet_count)).check(matches(withText("0 dompet")));
    }

    @Test public void chipLabelsReflectSeedAvailability() {
        createWallets(1);
        onView(allOf(withId(R.id.chip_seed), isDisplayed())).check(matches(withText(R.string.wallet_with_seed)));
        onView(allOf(withId(R.id.chip_index), isDisplayed())).check(matches(withText("Index 0")));
    }
}
