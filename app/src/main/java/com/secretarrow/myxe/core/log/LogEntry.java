package com.secretarrow.myxe.core.log;

/** One log item. `details` is the multi-line text shown in the detail dialog. */
public final class LogEntry {
    public long id;
    public long time;
    public LogLevel level = LogLevel.INFO;
    public LogCategory category = LogCategory.SYSTEM;
    public String title = "";
    public String message = "";
    public Integer walletIndex;
    public String walletName;
    public String address;
    public String details;
    public Integer httpStatus;
    public Long durationMs;

    public static LogEntry of(LogLevel level, LogCategory category, String title, String message) {
        LogEntry e = new LogEntry();
        e.time = System.currentTimeMillis();
        e.level = level;
        e.category = category;
        e.title = title == null ? "" : title;
        e.message = message == null ? "" : message;
        return e;
    }

    public LogEntry wallet(Integer index, String name, String address) {
        this.walletIndex = index;
        this.walletName = name;
        this.address = address;
        return this;
    }

    public LogEntry details(String details) {
        this.details = details;
        return this;
    }

    public LogEntry http(Integer status, Long durationMs) {
        this.httpStatus = status;
        this.durationMs = durationMs;
        return this;
    }

    /** Builder-style multi-line details helper. */
    public LogEntry detail(Object... kvPairs) {
        StringBuilder sb = details == null ? new StringBuilder() : new StringBuilder(details);
        for (int i = 0; i + 1 < kvPairs.length; i += 2) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(kvPairs[i]).append(": ").append(kvPairs[i + 1]);
        }
        details = sb.toString();
        return this;
    }
}
