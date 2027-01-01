package com.secretarrow.myxe.core.work;

import android.content.Context;

import com.google.gson.JsonParser;
import com.secretarrow.myxe.BuildConfig;
import com.secretarrow.myxe.accessibility.AirplaneAccessibilityService;
import com.secretarrow.myxe.core.net.Http;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/**
 * Airplane-mode cycle: remember the public IP → airplane ON → wait → airplane OFF → wait for a
 * network that actually answers HTTP → optionally verify the public IP changed (retrying the whole
 * cycle up to {@code maxIpRetries} times) → continue with the next wallet.
 */
public final class AirplaneManager {
    public static final String DEFAULT_IP_URL = "https://api.ipify.org?format=json";

    /** Outcome of one cycle(). */
    public static final class CycleResult {
        public boolean ok;
        public int attempts;
        public String ipBefore;
        public String ipAfter;
        public String error;
        public long durationMs;
    }

    public interface Callback {
        /** Status/progress text for the logs (called from the engine thread). */
        void status(String message);
    }

    private final Context context;
    private final AirplaneMethod method;
    private final Http http;
    private final NetworkMonitor network;
    private final String probeUrl;
    private final String ipUrl;
    private final int airplaneOnSeconds;
    private final int networkTimeoutSeconds;
    private final boolean requireNewIp;
    private final int maxIpRetries;
    private final boolean toggleWifi;

    public AirplaneManager(Context context, AirplaneMethod method, Http http, NetworkMonitor network,
                           String probeUrl, String ipUrl, int airplaneOnSeconds, int networkTimeoutSeconds,
                           boolean requireNewIp, int maxIpRetries, boolean toggleWifi) {
        this.context = context.getApplicationContext();
        this.method = method;
        this.http = http;
        this.network = network;
        this.probeUrl = probeUrl;
        this.ipUrl = ipUrl == null || ipUrl.trim().isEmpty() ? null : ipUrl.trim();
        this.airplaneOnSeconds = Math.max(1, airplaneOnSeconds);
        this.networkTimeoutSeconds = Math.max(5, networkTimeoutSeconds);
        this.requireNewIp = requireNewIp;
        this.maxIpRetries = Math.max(0, maxIpRetries);
        this.toggleWifi = toggleWifi;
    }

    public AirplaneMethod getMethod() {
        return method;
    }

    /** Whether the chosen method has what it needs on this device. */
    public boolean isAvailable() {
        switch (method) {
            case ROOT:
                return !BuildConfig.LITE && Shell.isRootAvailable();
            case DIRECT:
                return !BuildConfig.LITE && Shell.canWriteSecureSettings(context);
            case ACCESSIBILITY:
                return AirplaneAccessibilityService.isRunning();
            default:
                return false;
        }
    }

    public String unavailableReason() {
        switch (method) {
            case ROOT:
                return BuildConfig.LITE
                        ? "root tidak tersedia di versi Lite — gunakan metode Accessibility"
                        : "root (su) tidak tersedia — izinkan akses root untuk My XE";
            case DIRECT:
                return BuildConfig.LITE
                        ? "adb tidak tersedia di versi Lite — gunakan metode Accessibility"
                        : "izin WRITE_SECURE_SETTINGS belum diberikan — jalankan: adb shell pm grant "
                        + context.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS";
            case ACCESSIBILITY:
                return "layanan aksesibilitas My XE belum aktif — aktifkan di Pengaturan → Aksesibilitas";
            default:
                return "metode tidak dikenal";
        }
    }

    public boolean isEnabled() {
        return Shell.isAirplaneModeOn(context);
    }

    /** Low-level toggle; throws with a useful message when the setting did not change. */
    public void setAirplane(boolean on) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (method == AirplaneMethod.ACCESSIBILITY) {
                if (AirplaneAccessibilityService.toggleAirplane(on, 12000)) return;
                last = new Exception("aksesibilitas tidak menemukan tile mode pesawat");
            } else {
                Shell.Result r = Shell.setAirplaneMode(context, on, method == AirplaneMethod.ROOT ? Shell.Mode.ROOT : Shell.Mode.DIRECT);
                if (r != null && r.ok()) return;
                last = new Exception(r == null ? "shell tidak tersedia" : r.combined());
            }
            try {
                Thread.sleep(800);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw last == null ? new Exception("gagal mengubah mode pesawat") : last;
    }

    /** Public IP from the configured echo service, or null when unavailable/disabled. */
    public String fetchPublicIp() {
        if (ipUrl == null || http == null) return null;
        try {
            Http.Result r = http.get(ipUrl);
            if (!r.isOk()) return null;
            String body = r.body == null ? "" : r.body.trim();
            try {
                return JsonParser.parseString(body).getAsJsonObject().get("ip").getAsString();
            } catch (Exception e) {
                return body.matches("\\d{1,3}(\\.\\d{1,3}){3}|[0-9a-fA-F:]+") ? body : null;
            }
        } catch (IOException e) {
            return null;
        }
    }

    /** Waits for a network that can reach the probe URL; returns the last HTTP status (0 = never reached). */
    public int waitForSignal(BooleanSupplier cancelled) {
        long timeout = networkTimeoutSeconds * 1000L;
        if (!network.waitUntilOnline(timeout)) return 0;
        return network.waitUntilReachable(http, probeUrl, timeout);
    }

    /** Runs one full airplane cycle (with IP-change retries when required). */
    public CycleResult cycle(Callback cb, BooleanSupplier cancelled) {
        CycleResult res = new CycleResult();
        long start = System.currentTimeMillis();
        res.ipBefore = requireNewIp ? fetchPublicIp() : null;
        for (int attempt = 1; ; attempt++) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                res.error = "dibatalkan";
                res.durationMs = System.currentTimeMillis() - start;
                return res;
            }
            res.attempts = attempt;
            try {
                status(cb, "Mode pesawat ON" + (method == AirplaneMethod.ACCESSIBILITY ? " (aksesibilitas)" : method == AirplaneMethod.ROOT ? " (root)" : " (adb)"));
                if (toggleWifi && method != AirplaneMethod.ACCESSIBILITY) {
                    Shell.setWifi(context, false, method == AirplaneMethod.ROOT ? Shell.Mode.ROOT : Shell.Mode.DIRECT);
                }
                setAirplane(true);
                long until = System.currentTimeMillis() + airplaneOnSeconds * 1000L;
                while (System.currentTimeMillis() < until) {
                    if (cancelled != null && cancelled.getAsBoolean()) break;
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                status(cb, "Mode pesawat OFF — menunggu sinyal/jaringan…");
                setAirplane(false);
                if (toggleWifi && method != AirplaneMethod.ACCESSIBILITY) {
                    Shell.setWifi(context, true, method == AirplaneMethod.ROOT ? Shell.Mode.ROOT : Shell.Mode.DIRECT);
                }
                int code = waitForSignal(cancelled);
                res.ipAfter = requireNewIp ? fetchPublicIp() : null;
                res.durationMs = System.currentTimeMillis() - start;
                if (code == 0) {
                    res.error = "jaringan belum muncul setelah " + networkTimeoutSeconds + " detik";
                    if (attempt <= maxIpRetries) {
                        status(cb, "Jaringan belum siap, mengulang siklus (" + attempt + "/" + (maxIpRetries + 1) + ")");
                        continue;
                    }
                    res.ok = false;
                    return res;
                }
                if (requireNewIp && res.ipBefore != null && res.ipAfter != null && res.ipBefore.equals(res.ipAfter) && attempt <= maxIpRetries) {
                    status(cb, "IP belum berubah (" + res.ipAfter + "), mengulang siklus (" + attempt + "/" + (maxIpRetries + 1) + ")");
                    continue;
                }
                res.ok = true;
                return res;
            } catch (Exception e) {
                res.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                res.durationMs = System.currentTimeMillis() - start;
                // Make sure airplane mode never stays on when the cycle failed.
                try {
                    if (Shell.isAirplaneModeOn(context)) setAirplane(false);
                } catch (Exception ignored) {
                    // nothing more we can do
                }
                res.ok = false;
                return res;
            }
        }
    }

    private static void status(Callback cb, String message) {
        if (cb != null) cb.status(message);
    }
}
