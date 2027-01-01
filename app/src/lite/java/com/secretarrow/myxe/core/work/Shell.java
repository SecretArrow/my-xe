package com.secretarrow.myxe.core.work;

import android.content.Context;
import android.provider.Settings;

import androidx.core.content.ContextCompat;

/**
 * Lite-flavor shell facade. There is deliberately NO command execution here (no `su`, no
 * `settings put`, no broadcasts): the Lite build exposes airplane mode only through the
 * accessibility service. Same public API as the full flavor so callers compile unchanged —
 * privileged operations simply report failure. Read-only setting checks are kept, because
 * verifying an accessibility toggle needs them and needs no permission.
 */
public final class Shell {
    public enum Mode { ROOT, DIRECT }

    private Shell() {}

    /** Command output with exit code (lite: always a failure result). */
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

    /** Lite never probes for root. */
    public static boolean isRootAvailable() {
        return false;
    }

    public static void resetRootCheck() {
    }

    public static String suBinary() {
        return null;
    }

    /** Lite does not use WRITE_SECURE_SETTINGS (the permission is not even declared). */
    public static boolean canWriteSecureSettings(Context context) {
        return false;
    }

    /** Read-only airplane mode check (Settings.Global) — no permission needed. */
    public static boolean isAirplaneModeOn(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
    }

    /** Read-only Wi-Fi check. */
    public static boolean isWifiOn(Context context) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return wm != null && wm.isWifiEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    /** Privileged toggles are unavailable in Lite; the manager reports this to the user. */
    public static Result setAirplaneMode(Context context, boolean on, Mode mode) {
        return unavailable(context);
    }

    public static Result setWifi(Context context, boolean on, Mode mode) {
        return unavailable(context);
    }

    public static Result setAccessibilityService(Context context, boolean enable, Mode mode) {
        return unavailable(context);
    }

    private static Result unavailable(Context context) {
        return new Result(1, "", "perintah shell tidak tersedia di versi Lite — gunakan metode Accessibility", 0);
    }

    /** Read-only check of the accessibility service switch (used by the permissions screen). */
    public static boolean isAccessibilityServiceEnabled(Context context) {
        String current = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (current == null) return false;
        android.content.ComponentName cn = new android.content.ComponentName(context, AirplaneAccessibilityClass.CLASS_NAME);
        String shortForm = cn.flattenToShortString();              // pkg/.accessibility.AirplaneAccessibilityService
        String longForm = context.getPackageName() + "/" + cn.getClassName();
        for (String s : current.split(":")) {
            String t = s.trim();
            if (t.equals(shortForm) || t.equals(longForm)) return true;
        }
        return false;
    }

    /** Holder so callers do not need to import the accessibility package. */
    public static final class AirplaneAccessibilityClass {
        public static final String CLASS_NAME = "com.secretarrow.myxe.accessibility.AirplaneAccessibilityService";
    }
}
