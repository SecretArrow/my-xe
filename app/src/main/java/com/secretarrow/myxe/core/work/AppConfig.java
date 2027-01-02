package com.secretarrow.myxe.core.work;

import android.content.Context;
import android.content.SharedPreferences;

import com.secretarrow.myxe.core.net.Http;

import java.util.ArrayList;
import java.util.List;

/** All user-adjustable settings (SharedPreferences-backed) with the script defaults. */
public final class AppConfig {
    public static final String DEFAULT_BASE_URL = "https://ldn.test.network";
    public static final String DEFAULT_FAUCET_URL = "https://ldn.test.network/faucet/request";
    public static final String DEFAULT_ASSET = "XE";
    public static final int DEFAULT_FAUCET_DELAY_MS = 3000;
    /** Effective per-action timeout when {@code action_max_seconds} = 0 (otomatis). */
    public static final int ACTION_TIMEOUT_AUTO_SECONDS = 120;

    private static AppConfig instance;
    private final SharedPreferences sp;

    private AppConfig(Context context) {
        sp = context.getApplicationContext().getSharedPreferences("myxe_config", Context.MODE_PRIVATE);
    }

    public static synchronized AppConfig get(Context context) {
        if (instance == null) instance = new AppConfig(context);
        return instance;
    }

    // ---- network ----
    public String baseUrl() { return str("base_url", DEFAULT_BASE_URL); }
    public String faucetUrl() { return str("faucet_url", DEFAULT_FAUCET_URL); }
    public String asset() { return str("asset", DEFAULT_ASSET); }
    public String userAgent() { return str("user_agent", Http.DEFAULT_USER_AGENT); }
    public String ipCheckUrl() { return str("ip_check_url", AirplaneManager.DEFAULT_IP_URL); }
    public boolean proxyEnabled() { return sp.getBoolean("proxy_enabled", false); }
    public String proxyList() { return str("proxy_list", ""); }

    public List<String> proxyLines() {
        List<String> out = new ArrayList<>();
        for (String line : proxyList().split("\\r?\\n")) {
            if (!line.trim().isEmpty()) out.add(line.trim());
        }
        return out;
    }

    // ---- faucet ----
    public int faucetRequestsPerWallet() { return sp.getInt("faucet_count", 100); }
    public int faucetDelayMs() { return sp.getInt("faucet_delay_ms", DEFAULT_FAUCET_DELAY_MS); }
    public boolean faucetLoop() { return sp.getBoolean("faucet_loop", true); }
    public boolean airplaneEnabled() { return sp.getBoolean("airplane_enabled", true); }
    public AirplaneMethod airplaneMethod() {
        AirplaneMethod m = AirplaneMethod.fromName(sp.getString("airplane_method", AirplaneMethod.ROOT.name()), AirplaneMethod.ROOT);
        // Lite build: root and adb paths are compiled out of the UI; only accessibility remains.
        if (com.secretarrow.myxe.BuildConfig.LITE && m != AirplaneMethod.ACCESSIBILITY) return AirplaneMethod.ACCESSIBILITY;
        return m;
    }
    public int airplaneOnSeconds() { return sp.getInt("airplane_on_seconds", 3); }
    public int networkTimeoutSeconds() { return sp.getInt("network_timeout_seconds", 20); }
    public boolean requireNewIp() { return sp.getBoolean("require_new_ip", true); }
    public int maxIpRetries() { return sp.getInt("max_ip_retries", 3); }
    public boolean toggleWifi() { return sp.getBoolean("toggle_wifi", true); }
    public boolean parallelBatches() { return sp.getBoolean("parallel_batches", false); }
    /** Balance-target option (default OFF): keep requesting for the same wallet until it holds the target. */
    public boolean balanceTargetEnabled() { return sp.getBoolean("balance_target_enabled", false); }
    public int balanceTargetAmount() { return sp.getInt("balance_target_amount", 1000); }
    public int requestTimeoutSeconds() { return sp.getInt("request_timeout_seconds", 15); }
    /** Auto-next: only move on to the next wallet after the previous faucet/send action fully succeeded. */
    public boolean autoNextOnSuccess() { return sp.getBoolean("auto_next_on_success", false); }
    /** Max wall-clock seconds per faucet/send action; 0 = otomatis ({@link #ACTION_TIMEOUT_AUTO_SECONDS}). */
    public int actionMaxSeconds() { return sp.getInt("action_max_seconds", 0); }
    /** Auto-next wallet setelah gagal berulang: skip ke wallet berikutnya setelah N gagal berturut-turut; 0 = nonaktif. */
    public int maxConsecutiveFailures() { return sp.getInt("max_consecutive_failures", 0); }

    // ---- send ----
    public int sendCount() { return sp.getInt("send_count", 1); }
    public boolean sendRandomRange() { return sp.getBoolean("send_random_range", false); }
    public int sendConcurrency() { return sp.getInt("send_concurrency", 4); }
    public int sendDelaySeconds() { return sp.getInt("send_delay_seconds", 25); }
    public int sendMaxRecipients() { return sp.getInt("send_max_recipients", 5); }
    /**
     * Send destinations must have a balance (default ON): the random recipient pool is picked only
     * from own wallets that held a positive on-chain balance when the run started. Zero-balance
     * destinations are never used. OFF = classic random behaviour (any other own wallet).
     */
    public boolean sendFundedDestinationsOnly() { return sp.getBoolean("send_funded_destinations", true); }

    // ---- ui ----
    public String theme() { return str("theme", "system"); }
    public boolean keepScreenOn() { return sp.getBoolean("keep_screen_on", false); }
    public boolean resumeOnRestart() { return sp.getBoolean("resume_on_restart", true); }

    // ---- generic setters ----
    public AppConfig put(String key, Object value) {
        SharedPreferences.Editor e = sp.edit();
        if (value instanceof String) e.putString(key, (String) value);
        else if (value instanceof Integer) e.putInt(key, (Integer) value);
        else if (value instanceof Boolean) e.putBoolean(key, (Boolean) value);
        else if (value instanceof Long) e.putLong(key, (Long) value);
        else if (value == null) e.remove(key);
        e.apply();
        return this;
    }

    private String str(String key, String def) {
        String v = sp.getString(key, def);
        return v == null || v.trim().isEmpty() ? def : v;
    }
}
