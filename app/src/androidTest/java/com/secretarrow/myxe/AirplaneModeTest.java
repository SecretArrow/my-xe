package com.secretarrow.myxe;

import android.content.Context;
import android.provider.Settings;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.secretarrow.myxe.core.work.Shell;

import static org.junit.Assume.assumeTrue;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * E2E for the ADB / WRITE_SECURE_SETTINGS airplane-mode method on a rooted emulator: the workflow
 * grants the permission with `adb shell pm grant`, then this test flips airplane mode on and off
 * through the shell path and verifies the system setting each time.
 */
@RunWith(AndroidJUnit4.class)
public class AirplaneModeTest {
    @Test public void directShellTogglesAirplaneModeSetting() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assumeTrue("WRITE_SECURE_SETTINGS not granted on this device", Shell.canWriteSecureSettings(ctx));
        boolean initial = Shell.isAirplaneModeOn(ctx);
        try {
            Shell.Result on = Shell.setAirplaneMode(ctx, true, Shell.Mode.DIRECT);
            assertTrue("airplane on failed: " + (on == null ? "null" : on.combined()), on != null && on.ok());
            assertEquals(1, Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0));
        } finally {
            Shell.Result off = Shell.setAirplaneMode(ctx, false, Shell.Mode.DIRECT);
            assertTrue("airplane off failed: " + (off == null ? "null" : off.combined()), off != null && off.ok());
        }
        assertEquals(initial ? 1 : 0, Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0));
    }

    @Test public void accessibilityServiceCanListOnRootedEmulator() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assumeTrue(Shell.canWriteSecureSettings(ctx));
        Shell.Result r = Shell.setAccessibilityService(ctx, true, Shell.Mode.DIRECT);
        assertTrue("enable a11y failed: " + (r == null ? "null" : r.combined()), r != null && r.ok());
        assertTrue(Shell.isAccessibilityServiceEnabled(ctx));
        Shell.setAccessibilityService(ctx, false, Shell.Mode.DIRECT);
    }
}
