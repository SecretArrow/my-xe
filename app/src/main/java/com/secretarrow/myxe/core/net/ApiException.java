package com.secretarrow.myxe.core.net;

/** Non-2xx API response (except 429, which is {@link RateLimitedException}). */
public class ApiException extends Exception {
    public final int status;

    public ApiException(int status, String message) {
        super(message);
        this.status = status;
    }

    public boolean isRetryAfter() {
        return status == 429;
    }
}
