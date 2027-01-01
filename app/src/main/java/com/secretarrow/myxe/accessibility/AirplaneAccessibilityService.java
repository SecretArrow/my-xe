package com.secretarrow.myxe.accessibility;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import com.secretarrow.myxe.core.work.Shell;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Accessibility-based airplane-mode toggle. Opens the quick settings panel, clicks the
 * "Airplane mode" tile (locale-tolerant matching), then collapses the panel again. Falls back to
 * the (older ROMs) airplane-mode settings switch. The toggle is verified by reading
 * Settings.Global.AIRPLANE_MODE_ON, which needs no permission.
 */
public final class AirplaneAccessibilityService extends AccessibilityService {
    private static volatile AirplaneAccessibilityService instance;

    private static final String[] TILE_MATCHES = {
            "airplane", "airplane mode", "mode pesawat", "pesawat", "avión", "avion", "flugmodus",
            "mode avion", "vliegtuig", "aereo", " самолёт", "самол", "飞行", "飛行", "비행"
    };

    public static boolean isRunning() {
        return instance != null;
    }

    /** Toggles airplane mode to the requested state; returns true when the setting changed. */
    public static boolean toggleAirplane(boolean on, long timeoutMs) {
        AirplaneAccessibilityService s = instance;
        if (s == null) return false;
        return s.performToggle(on, timeoutMs);
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // no event processing needed; the toggle is driven by RunManager on demand
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    private boolean performToggle(boolean on, long timeoutMs) {
        Context ctx = getApplicationContext();
        if (Shell.isAirplaneModeOn(ctx) == on) return true;

        boolean clicked = false;
        // Strategy 1: quick settings tile
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
        } else {
            performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
        }
        sleep(1500);
        long deadline = System.currentTimeMillis() + Math.max(3000, timeoutMs);
        while (System.currentTimeMillis() < deadline && !clicked) {
            clicked = clickAirplaneTile();
            if (!clicked) sleep(400);
        }
        collapsePanels();

        // Strategy 2: settings screen (ROMs that still expose an airplane-mode switch)
        if (!clicked) {
            openAirplaneSettings();
            sleep(1800);
            clicked = clickSettingsSwitch(Math.max(3000, timeoutMs));
            pressBack();
        }
        if (!clicked) return false;

        deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            if (Shell.isAirplaneModeOn(ctx) == on) return true;
            sleep(200);
        }
        return Shell.isAirplaneModeOn(ctx) == on;
    }

    private boolean clickAirplaneTile() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        List<AccessibilityNodeInfo> labels = new ArrayList<>();
        // SystemUI tile labels (text under the icon); view ids differ across versions
        labels.addAll(safe(root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/qs_tile_label")));
        labels.addAll(safe(root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/tile_label")));
        labels.addAll(safe(root.findAccessibilityNodeInfosByViewId("android:id/title")));
        for (AccessibilityNodeInfo n : safe(root.findAccessibilityNodeInfosByText("Airplane"))) labels.add(n);
        for (AccessibilityNodeInfo n : safe(root.findAccessibilityNodeInfosByText("pesawat"))) labels.add(n);
        boolean clicked = false;
        for (AccessibilityNodeInfo label : labels) {
            String text = textOf(label);
            if (!isAirplaneText(text)) continue;
            AccessibilityNodeInfo target = label;
            // walk up to the clickable tile view
            for (int i = 0; i < 4 && target != null; i++) {
                if (target.isClickable()) break;
                AccessibilityNodeInfo parent = target.getParent();
                target = parent;
            }
            if (target != null) {
                clicked = target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                target.recycle();
                if (clicked) break;
            }
        }
        return clicked;
    }

    private boolean clickSettingsSwitch(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                AccessibilityNodeInfo sw = findSwitch(root);
                if (sw != null) {
                    boolean ok = sw.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    sw.recycle();
                    if (ok) return true;
                }
            }
            sleep(400);
        }
        return false;
    }

    private AccessibilityNodeInfo findSwitch(AccessibilityNodeInfo node) {
        CharSequence cls = node.getClassName();
        if (cls != null && (cls.toString().contains("Switch") || cls.toString().contains("CheckBox"))
                && node.isClickable() && node.isEnabled()) {
            return AccessibilityNodeInfo.obtain(node);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findSwitch(child);
            child.recycle();
            if (found != null) return found;
        }
        return null;
    }

    private void collapsePanels() {
        sleep(600);
        performGlobalAction(GLOBAL_ACTION_BACK);
        sleep(500);
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            CharSequence pkg = root.getPackageName();
            boolean stillSystemUi = pkg != null && "com.android.systemui".contentEquals(pkg);
            root.recycle();
            if (stillSystemUi) performGlobalAction(GLOBAL_ACTION_BACK);
        }
    }

    private void openAirplaneSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(intent);
        } catch (Exception e) {
            try {
                Intent intent = new Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception ignored) {
                // no settings available
            }
        }
    }

    private void pressBack() {
        sleep(500);
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    private static boolean isAirplaneText(String text) {
        if (text == null) return false;
        String t = text.toLowerCase(Locale.ROOT).trim();
        if (t.isEmpty()) return false;
        for (String m : TILE_MATCHES) {
            if (t.contains(m.trim())) return true;
        }
        return false;
    }

    private static String textOf(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) t = n.getContentDescription();
        return t == null ? null : t.toString();
    }

    private static List<AccessibilityNodeInfo> safe(List<AccessibilityNodeInfo> list) {
        return list == null ? new ArrayList<>() : list;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
