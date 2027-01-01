package com.secretarrow.myxe.core.log;

/** Severity of a log entry (drives icon/colour in the list). */
public enum LogLevel {
    DEBUG(0x607D8B),
    INFO(0x1E88E5),
    SUCCESS(0x2E7D32),
    WARN(0xF9A825),
    ERROR(0xC62828);

    public final int color;

    LogLevel(int color) {
        this.color = color;
    }
}
