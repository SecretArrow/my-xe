package com.secretarrow.myxe.core.work;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

import androidx.core.content.ContextCompat;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Shell command execution for privileged airplane-mode toggling.
 * ROOT mode runs through `su`; DIRECT mode runs with the app's own uid (requires
 * WRITE_SECURE_SETTINGS, grantable via `adb shell pm grant <pkg> android.permission.WRITE_SECURE_SETTINGS`).
 */
public final class Shell {
    public enum Mode { ROOT, DIRECT }

    private static final String[] SU_BINARIES = {
            "su", "/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/su/bin/su", "/magisk/.core/bin/su"
    };
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "shell");
        t.setDaemon(true);
        return t;
    });
    private static volatile Boolean rootAvailable;
    private static volatile String suBinary;

    /** Command output with exit code. */
    public static final class Result {
        public final int exit;
        public final String out;
        public final String err;
        public final long durationMs;

        Result(int exit, String out, String err, long durationMs) {
            this.exit = exit;
            this.out = out;
            this.err = err;
            this.durationMs = durationMs;
        }

        public boolean ok() {
            return exit == 0;
        }

        public String combined() {
            String o = out == null ? "" : out.trim();
            String e = err == null ? "" : err.trim();
            if (o.isEmpty()) return e;
            if (e.isEmpty()) return o;
            return o + "\n" + e;
        }
    }

    private Shell() {}

    /** Whether a working `su` that yields uid 0 is present (cached after the first check). */
    public static boolean isRootAvailable() {
        Boolean cached = rootAvailable;
        if (cached != null) return cached;
        synchronized (Shell.class) {
            if (rootAvailable != null) return rootAvailable;
            for (String candidate : SU_BINARIES) {
                Result r = runWithSu(candidate, "id", 8000);
                if (r != null && r.ok() && r.combined().contains("uid=0")) {
                    suBinary = candidate;
                    rootAvailable = true;
                    return true;
                }
            }
            rootAvailable = false;
            return false;
        }
    }

    /** Re-checks root availability (e.g. after the user answered the Magisk prompt). */
    public static void resetRootCheck() {
        rootAvailable = null;
        suBinary = null;
    }

    public static String suBinary() {
        return suBinary;
    }

    /** Whether WRITE_SECURE_SETTINGS is granted to this app (DIRECT mode prerequisite). */
    public static boolean canWriteSecureSettings(Context context) {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isAirplaneModeOn(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
    }

    public static boolean isWifiOn(Context context) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return wm != null && wm.isWifiEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Toggles airplane mode through the shell. Returns a Result whose ok() reflects whether the
     * airplane_mode_on setting ended up in the requested state.
     */
    public static Result setAirplaneMode(Context context, boolean on, Mode mode) {
        String value = on ? "1" : "0";
        String state = on ? "true" : "false";
        long start = System.currentTimeMillis();
        // 1) setting write (observed by the system on modern Android)
        Result r1 = run("settings put global airplane_mode_on " + value, mode, 10000);
        if (isAirplaneModeOn(context) == on) return success(r1, start);
        // 2) legacy broadcast (needs shell/root uid: protected broadcast)
        Result r2 = run("am broadcast -a android.intent.action.AIRPLANE_MODE --ez state " + state, mode, 10000);
        for (int i = 0; i < 10 && isAirplaneModeOn(context) != on; i++) sleep(200);
        if (isAirplaneModeOn(context) == on) return success(r2, start);
        // 3) Android 13+ connectivity command
        Result r3 = run("cmd connectivity airplane-mode " + (on ? "enable" : "disable"), mode, 10000);
        for (int i = 0; i < 10 && isAirplaneModeOn(context) != on; i++) sleep(200);
        if (isAirplaneModeOn(context) == on) return success(r3, start);
        String err = "airplane_mode_on did not change";
        Result last = r3 != null ? r3 : (r2 != null ? r2 : r1);
        return new Result(1, last != null ? last.combined() : "", err, System.currentTimeMillis() - start);
    }

    private static Result success(Result r, long start) {
        return new Result(0, r != null ? r.combined() : "", "", System.currentTimeMillis() - start);
    }

    /** Toggles Wi-Fi (used so the device re-registers on mobile data and obtains a fresh IP). */
    public static Result setWifi(Context context, boolean on, Mode mode) {
        long start = System.currentTimeMillis();
        Result r = run("cmd wifi set-wifi-enabled " + (on ? "enabled" : "disabled"), mode, 10000);
        for (int i = 0; i < 20 && isWifiOn(context) != on; i++) sleep(250);
        if (isWifiOn(context) == on) return success(r, start);
        Result r2 = run("svc wifi " + (on ? "enable" : "disable"), mode, 10000);
        for (int i = 0; i < 20 && isWifiOn(context) != on; i++) sleep(250);
        return isWifiOn(context) == on ? success(r2, start)
                : new Result(1, r2 != null ? r2.combined() : "", "wifi state did not change", System.currentTimeMillis() - start);
    }

    /** Enables/disables this app's accessibility service through secure settings (root or WRITE_SECURE_SETTINGS). */
    public static Result setAccessibilityService(Context context, boolean enable, Mode mode) {
        ComponentName cn = new ComponentName(context, AirplaneAccessibilityClass.CLASS_NAME);
        String shortForm = cn.flattenToShortString();   // pkg/.accessibility.AirplaneAccessibilityService
        String longForm = cn.getClassName();            // full class name
        String flatLong = context.getPackageName() + "/" + longForm;
        String current = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        List<String> items = new ArrayList<>();
        if (current != null) {
            for (String s : current.split(":")) {
                String t = s.trim();
                if (t.isEmpty()) continue;
                if (t.equals(shortForm) || t.equals(flatLong)) continue; // drop our own entries first
                items.add(t);
            }
        }
        if (enable) items.add(shortForm);
        String merged = String.join(":", items);
        String cmd = "settings put secure enabled_accessibility_services " + quote(merged)
                + (enable ? " ; settings put secure accessibility_enabled 1" : "");
        Result r = run(cmd, mode, 10000);
        boolean nowEnabled = isAccessibilityServiceEnabled(context);
        if (enable != nowEnabled) {
            return new Result(1, r != null ? r.combined() : "", "accessibility setting did not change", 0);
        }
        return success(r, System.currentTimeMillis());
    }

    public static boolean isAccessibilityServiceEnabled(Context context) {
        String current = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (current == null) return false;
        ComponentName cn = new ComponentName(context, AirplaneAccessibilityClass.CLASS_NAME);
        String shortForm = cn.flattenToShortString();
        String flatLong = context.getPackageName() + "/" + cn.getClassName();
        for (String s : current.split(":")) {
            String t = s.trim();
            if (t.equals(shortForm) || t.equals(flatLong)) return true;
        }
        return false;
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- process execution ----

    /** Runs a command with the given mode; returns null when no shell is available. */
    public static Result run(String command, Mode mode, long timeoutMs) {
        if (mode == Mode.ROOT) {
            if (!isRootAvailable()) return null;
            return runWithSu(suBinary, command, timeoutMs);
        }
        return runDirect(command, timeoutMs);
    }

    private static Result runWithSu(String suBinary, String command, long timeoutMs) {
        try {
            ProcessBuilder pb = new ProcessBuilder(suBinary, "-c", command);
            pb.redirectErrorStream(false);
            Process p = pb.start();
            return wait(p, timeoutMs);
        } catch (Exception e) {
            return null;
        }
    }

    private static Result runDirect(String command, long timeoutMs) {
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", command);
            Process p = pb.start();
            return wait(p, timeoutMs);
        } catch (Exception e) {
            return null;
        }
    }

    private static Result wait(Process p, long timeoutMs) {
        Future<String> outF = EXECUTOR.submit(() -> drain(p.getInputStream()));
        Future<String> errF = EXECUTOR.submit(() -> drain(p.getErrorStream()));
        long start = System.currentTimeMillis();
        try {
            boolean done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroyForcibly();
                outF.cancel(true);
                errF.cancel(true);
                return new Result(137, "", "timeout after " + timeoutMs + "ms", timeoutMs);
            }
            String out = outF.get(2, TimeUnit.SECONDS);
            String err = errF.get(2, TimeUnit.SECONDS);
            return new Result(p.exitValue(), out, err, System.currentTimeMillis() - start);
        } catch (TimeoutException e) {
            p.destroyForcibly();
            return new Result(137, "", "timeout", System.currentTimeMillis() - start);
        } catch (Exception e) {
            p.destroyForcibly();
            return new Result(1, "", String.valueOf(e.getMessage()), System.currentTimeMillis() - start);
        }
    }

    private static String drain(InputStream in) {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** Holder so Shell does not need to import the accessibility package. */
    public static final class AirplaneAccessibilityClass {
        public static final String CLASS_NAME = "com.secretarrow.myxe.accessibility.AirplaneAccessibilityService";
    }
}
