package com.secretarrow.myxe.core.work;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure decision helpers for the Send run (unit tested). With the "tujuan hanya wallet bersaldo"
 * option on ({@code send_funded_destinations}), the random recipient pool is restricted to own
 * wallets that held a positive on-chain balance when the run started (one check at start, not per
 * tx); with it off the pool is every other own wallet (classic behaviour, unchanged).
 */
public final class SendPolicy {
    private SendPolicy() {}

    /** True when a wallet may serve as a send destination: a known positive on-chain balance. */
    public static boolean hasPositiveBalance(BigInteger balance) {
        return balance != null && balance.signum() > 0;
    }

    /**
     * Candidate recipient pool for one sending wallet: {@code candidates} minus the sender's own
     * address. Order is preserved, duplicates dropped, null/blank entries ignored; never null.
     * Address comparison is case-insensitive (the ledger address is lowercase hex).
     */
    public static List<String> recipientPool(List<String> candidates, String senderAddress) {
        List<String> out = new ArrayList<>();
        if (candidates == null) return out;
        String self = senderAddress == null ? null : senderAddress.trim().toLowerCase(Locale.ROOT);
        for (String a : candidates) {
            if (a == null) continue;
            String addr = a.trim().toLowerCase(Locale.ROOT);
            if (addr.isEmpty()) continue;
            if (self != null && addr.equals(self)) continue;
            if (!out.contains(addr)) out.add(addr);
        }
        return out;
    }
}
