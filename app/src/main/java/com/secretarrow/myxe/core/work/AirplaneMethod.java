package com.secretarrow.myxe.core.work;

/** How airplane mode is toggled: via `su` (root), via the app's own shell (WRITE_SECURE_SETTINGS), or via the accessibility service. */
public enum AirplaneMethod {
    ROOT("Root (su)"),
    DIRECT("ADB / WRITE_SECURE_SETTINGS"),
    ACCESSIBILITY("Accessibility");

    public final String label;

    AirplaneMethod(String label) {
        this.label = label;
    }

    public static AirplaneMethod fromName(String name, AirplaneMethod fallback) {
        if (name != null) {
            for (AirplaneMethod m : values()) if (m.name().equals(name)) return m;
        }
        return fallback;
    }
}
