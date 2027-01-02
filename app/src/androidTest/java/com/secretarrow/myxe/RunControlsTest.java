package com.secretarrow.myxe;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.rule.GrantPermissionRule;

import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.RunManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.isEnabled;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.allOf;

/**
 * E2E: the run controls pause, resume and stop an active faucet run. The run is pointed at an
 * unroutable address so every request fails instantly (no real network), which keeps the engine
 * RUNNING until the user acts; assertions are driven by the observed state, not timing.
 */
@RunWith(AndroidJUnit4.class)
public class RunControlsTest extends BaseUiTest {
    @Rule public GrantPermissionRule notifications = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS);

    private String baseUrl;
    private String faucetUrl;
    private int requests;
    private int delayMs;
    private boolean airplane;
    private boolean loop;
    private boolean balanceTarget;

    @Before
    public void isolateFaucetConfig() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        AppConfig c = AppConfig.get(ctx);
        baseUrl = c.baseUrl();
        faucetUrl = c.faucetUrl();
        requests = c.faucetRequestsPerWallet();
        delayMs = c.faucetDelayMs();
        airplane = c.airplaneEnabled();
        loop = c.faucetLoop();
        balanceTarget = c.balanceTargetEnabled();
        // Unroutable endpoint: requests fail immediately, the run never ends on its own and
        // pause/resume/stop are deterministic.
        c.put("base_url", "http://127.0.0.1:1")
                .put("faucet_url", "http://127.0.0.1:1/faucet")
                .put("faucet_count", 0)
                .put("faucet_delay_ms", 300)
                .put("airplane_enabled", false)
                .put("faucet_loop", true)
                .put("balance_target_enabled", false);
    }

    @After
    public void restoreFaucetConfig() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        RunManager.get(ctx).stop();
        AppConfig.get(ctx)
                .put("base_url", baseUrl)
                .put("faucet_url", faucetUrl)
                .put("faucet_count", requests)
                .put("faucet_delay_ms", delayMs)
                .put("airplane_enabled", airplane)
                .put("faucet_loop", loop)
                .put("balance_target_enabled", balanceTarget);
    }

    /** Retries an Espresso interaction/check until it passes (views update via main-thread posts). */
    private static void eventually(Runnable viewAction, long timeoutMs) {
        waitFor(() -> {
            try {
                viewAction.run();
                return true;
            } catch (AssertionError | RuntimeException notYet) {
                return false;
            }
        }, timeoutMs);
    }

    @Test
    public void pauseResumeStopControls() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        RunManager rm = RunManager.get(ctx);
        createWallets(2);
        tab(R.id.nav_faucet);
        rm.startFaucet();
        waitFor(rm::isRunning, 10000);

        // Jeda: the state card flips to the paused status and the engine reports the paused message.
        eventually(() -> onView(allOf(withText(R.string.action_pause), isDisplayed())).perform(click()), 10000);
        waitFor(rm::isPaused, 10000);
        eventually(() -> onView(shown(R.id.tv_state)).check(matches(withText(R.string.faucet_state_paused))), 10000);
        eventually(() -> onView(shown(R.id.tv_message)).check(matches(withText(R.string.run_paused_message))), 10000);

        // Lanjutkan: back to running.
        eventually(() -> onView(allOf(withText(R.string.action_resume), isDisplayed())).perform(click()), 10000);
        waitFor(() -> rm.isRunning() && !rm.isPaused(), 10000);
        eventually(() -> onView(shown(R.id.tv_state)).check(matches(withText(R.string.faucet_state_running))), 10000);

        // Berhenti: the run ends and Mulai becomes available again.
        eventually(() -> onView(allOf(withText(R.string.action_stop), isDisplayed())).perform(click()), 10000);
        waitFor(() -> !rm.isRunning(), 15000);
        eventually(() -> onView(allOf(withId(R.id.btn_start), isDisplayed())).check(matches(isEnabled())), 10000);
    }

    @Test
    public void startDialogEmptyIndexStartsFromBeginning() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        RunManager rm = RunManager.get(ctx);
        createWallets(2);
        tab(R.id.nav_faucet);
        // Mulai on the FAUCET screen opens the start-index dialog first (Send starts directly);
        // an empty input means "mulai dari awal".
        onView(allOf(withId(R.id.btn_start), isDisplayed())).perform(click());
        waitFor(() -> {
            try {
                onView(allOf(withId(R.id.et_start_index), isDisplayed())).check(matches(isDisplayed()));
                return true;
            } catch (AssertionError | RuntimeException notYet) {
                return false;
            }
        }, 10000);
        // The Mulai button on the screen behind the dialog matches the same text: scope to the dialog window.
        eventually(() -> onView(allOf(withText(R.string.action_start), isDisplayed()))
                .inRoot(isDialog()).perform(click()), 10000);
        waitFor(rm::isRunning, 10000);
    }
}
