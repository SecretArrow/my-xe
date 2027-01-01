package com.secretarrow.myxe.core.work;

import java.math.BigInteger;

/**
 * Pure decision helpers for the faucet loop (unit tested). With the balance-target option off the
 * behaviour is the classic "per IP per wallet": one pass of requests per wallet, and a rate limit
 * (after an airplane cycle) moves on to the next wallet. With it on, the same wallet is continued —
 * across IP changes — until its balance reaches the target.
 */
public final class FaucetPolicy {
    private FaucetPolicy() {}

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
}
