package com.secretarrow.myxe.core.work;

import com.google.gson.JsonElement;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Locale;

/**
 * Pure decision helpers for the faucet loop (unit tested). With the balance-target option off the
 * behaviour is the classic "per IP per wallet": one pass of requests per wallet, and a rate limit
 * (after an airplane cycle) moves on to the next wallet. With it on, the same wallet is continued —
 * across IP changes — until its balance reaches the target.
 *
 * <p>Rate-limit classification: a 429 is first classified from the response text (fast path) and
 * otherwise by probing the next wallet. An {@link RateLimitRoute#ADDRESS} limit skips the airplane
 * cycle entirely; an {@link RateLimitRoute#IP} limit runs it (classic behaviour).</p>
 */
public final class FaucetPolicy {
    private FaucetPolicy() {}

    /** How the engine reacts to a 429: per-address limit (no airplane cycle) or per-IP limit. */
    public enum RateLimitRoute { ADDRESS, IP }

    /** Whole XE units → micro units (the ledger's smallest unit, 6 decimals). */
    public static BigInteger targetMicro(int amountWholeUnits) {
        int units = Math.max(0, amountWholeUnits);
        return BigInteger.valueOf(units).multiply(BigInteger.TEN.pow(Engine.ACCOUNT_DECIMALS));
    }

    /** True when a balance target is configured and the wallet already holds it. */
    public static boolean targetReached(BigInteger balance, BigInteger target) {
        return target != null && target.signum() > 0 && balance != null && balance.compareTo(target) >= 0;
    }

    /**
     * Whether another faucet request should be fired for the wallet.
     *
     * @param balance      current wallet balance (micro units; ignored when no target)
     * @param target       balance target in micro units, or null when the option is off
     * @param requestsDone requests already made for this wallet
     * @param requestCap   per-wallet request cap; 0 means unlimited (only the target/429 can stop it)
     */
    public static boolean shouldRequestMore(BigInteger balance, BigInteger target, int requestsDone, int requestCap) {
        if (requestCap > 0 && requestsDone >= requestCap) return false;
        if (targetReached(balance, target)) return false;
        return true;
    }

    /** After a 429 + airplane cycle: true → re-run the same wallet (balance target mode). */
    public static boolean continueSameWalletAfterCycle(boolean balanceTargetEnabled) {
        return balanceTargetEnabled;
    }

    /**
     * Auto-next on repeated failures: true when the wallet must be skipped to the next one after
     * {@code consecutiveFailures} consecutive (non-429) failures of the current wallet.
     * {@code maxFailures} 0 (or negative) = nonaktif — repeat the same wallet forever.
     */
    public static boolean shouldSkipWallet(int consecutiveFailures, int maxFailures) {
        return maxFailures > 0 && consecutiveFailures >= maxFailures;
    }

    // ---- 429 classification ----

    /**
     * Fast-path 429 classification from the response/message text; null when the text does not
     * clearly indicate one of the two limit kinds (the caller then probes). Clear per-IP wording
     * ("per ip", "ip address", a standalone "ip" token) wins over address wording, because
     * "ip address" contains the word "address"; otherwise per-address wording ("per address",
     * "wallet", "alamat", …) routes to {@link RateLimitRoute#ADDRESS}.
     */
    public static RateLimitRoute classifyByText(String message) {
        if (message == null || message.trim().isEmpty()) return null;
        final String m = message.toLowerCase(Locale.ROOT);
        boolean ipWording = m.contains("per ip") || m.contains("per-ip") || m.contains("ip address")
                || m.contains("your ip") || m.contains("same ip") || containsIpWord(m);
        if (ipWording) return RateLimitRoute.IP;
        boolean addressWording = m.contains("per address") || m.contains("per-address") || m.contains("per wallet")
                || m.contains("per-wallet") || m.contains("address") || m.contains("wallet") || m.contains("alamat");
        if (addressWording) return RateLimitRoute.ADDRESS;
        return null;
    }

    /** True when the text contains "ip" as a standalone token (not inside e.g. "description"). */
    private static boolean containsIpWord(String m) {
        for (String w : m.split("[^a-z0-9]+")) {
            if (w.equals("ip")) return true;
        }
        return false;
    }

    /**
     * Probe-based 429 classification: the probe request for the NEXT wallet succeeded → the limit
     * is per-address; it 429'd too (or errored) → the limit is per-IP.
     */
    public static RateLimitRoute routeFromProbe(boolean probeSucceeded) {
        return probeSucceeded ? RateLimitRoute.ADDRESS : RateLimitRoute.IP;
    }

    // ---- faucet response parsing ----

    /**
     * Parses the faucet's granted amount into micro-XE for the success verification; null when the
     * response carries no usable amount (the caller then confirms on any balance increase).
     * Fractional values and whole values up to 1 000 000 are XE units (typical grants) and are
     * converted ×10^6; only whole values above that are taken as micro units verbatim.
     */
    public static BigInteger grantedMicro(JsonElement amount) {
        if (amount == null || amount.isJsonNull() || !amount.isJsonPrimitive()) return null;
        String s = amount.getAsString().trim().replace("\"", "");
        if (s.isEmpty()) return null;
        BigDecimal v;
        try {
            v = new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
        if (v.signum() <= 0) return null;
        if (v.scale() > 0 || v.abs().compareTo(BigDecimal.valueOf(1_000_000L)) <= 0) {
            return v.multiply(BigDecimal.valueOf(1_000_000L)).toBigInteger();
        }
        return v.toBigInteger();
    }
}
