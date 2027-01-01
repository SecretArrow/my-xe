package com.secretarrow.myxe;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;

import androidx.core.app.NotificationManagerCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.rule.GrantPermissionRule;

import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogStore;
import com.secretarrow.myxe.core.work.RunService;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.allOf;

/** E2E: log items render and open a detail dialog; the foreground service shows a notification and stops cleanly. */
@RunWith(AndroidJUnit4.class)
public class LogsAndServiceTest extends BaseUiTest {
    @Rule public GrantPermissionRule notifications = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS);

    @Test public void logItemsOpenDetailDialog() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LogStore store = LogStore.get(ctx);
        store.clear();
        store.add(LogEntry.of(com.secretarrow.myxe.core.log.LogLevel.SUCCESS, com.secretarrow.myxe.core.log.LogCategory.FAUCET,
                "wallet-1 — sent", "Faucet terkirim: 1000 XE").wallet(0, "wallet-1", "00ff").detail("tx_hash", "abc", "Amount", "1000").http(200, 123L));
        tab(R.id.nav_logs);
        onView(withText("wallet-1 — sent")).check(matches(isDisplayed()));
        onView(withText("wallet-1 — sent")).perform(click());
        onView(withText("wallet-1 — sent")).check(matches(isDisplayed())); // dialog title = entry title
        onView(allOf(withId(R.id.tv_details), isDisplayed())).check(matches(withText("tx_hash: abc\nAmount: 1000")));
        onView(withText(R.string.action_close)).perform(click());
        // filter chip narrows the list
        onView(withId(R.id.chip_send)).perform(click());
        onView(withText(R.string.logs_empty_text)).check(matches(isDisplayed()));
        onView(withId(R.id.chip_faucet)).perform(click());
        onView(withText("wallet-1 — sent")).check(matches(isDisplayed()));
    }

    @Test public void serviceStartsForegroundAndStops() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Intent start = new Intent(ctx, RunService.class).setAction(RunService.ACTION_START);
        ctx.startForegroundService(start);
        waitFor(() -> {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm.getActiveNotifications().length > 0;
        }, 10000);
        ctx.startService(new Intent(ctx, RunService.class).setAction(RunService.ACTION_STOP));
        waitFor(() -> ((NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE)).getActiveNotifications().length == 0, 15000);
        onView(withId(R.id.bottom_nav)).check(matches(isDisplayed()));
        NotificationManagerCompat.from(ctx).cancelAll();
    }
}
