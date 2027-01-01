package com.secretarrow.myxe.core.net;

/** HTTP 429 from the faucet or node; carries the server-provided retry window when present. */
public final class RateLimitedException extends ApiException {
    public final long retryAfterSeconds; // 0 when unknown

    public RateLimitedException(long retryAfterSeconds, String message) {
        super(429, message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public static String formatRetry(long seconds) {
        long s = Math.max(0, seconds);
        long h = s / 3600;
        long m = (s % 3600) / 60;
        if (h > 0) return m > 0 ? h + "h " + m + "m" : h + "h";
        if (m > 0) return m + "m";
        return s + "s";
    }
}
