package com.secretarrow.myxe.core.work;

import static org.junit.Assert.*;

import org.junit.Test;

import java.math.BigInteger;

public class FaucetPolicyTest {
    private static final BigInteger TARGET = FaucetPolicy.targetMicro(1000);

    @Test public void targetMicroConvertsWholeUnitsToMicro() {
        assertEquals(BigInteger.valueOf(1000).multiply(BigInteger.TEN.pow(6)), TARGET);
        assertEquals(BigInteger.ZERO, FaucetPolicy.targetMicro(0));
        assertEquals(BigInteger.valueOf(500_000_000L), FaucetPolicy.targetMicro(500));
        assertEquals(BigInteger.ZERO, FaucetPolicy.targetMicro(-5)); // negative clamps to zero
    }

    @Test public void shouldRequestMoreUntilBalanceReachesTarget() {
        assertTrue(FaucetPolicy.shouldRequestMore(BigInteger.ZERO, TARGET, 0, 0));
        assertTrue(FaucetPolicy.shouldRequestMore(TARGET.subtract(BigInteger.ONE), TARGET, 999, 0));
        assertFalse(FaucetPolicy.shouldRequestMore(TARGET, TARGET, 10, 0));
        assertFalse(FaucetPolicy.shouldRequestMore(TARGET.add(BigInteger.TEN), TARGET, 10, 0));
    }

    @Test public void requestCapStillLimitsTheWallet() {
        assertFalse(FaucetPolicy.shouldRequestMore(BigInteger.ZERO, TARGET, 100, 100));
        assertTrue(FaucetPolicy.shouldRequestMore(BigInteger.ZERO, TARGET, 99, 100));
        // cap 0 = unlimited: only the target can stop the loop
        assertTrue(FaucetPolicy.shouldRequestMore(BigInteger.ZERO, TARGET, 1_000_000, 0));
        // without a target the cap is the only stop condition
        assertTrue(FaucetPolicy.shouldRequestMore(BigInteger.ZERO, null, 3, 100));
        assertFalse(FaucetPolicy.shouldRequestMore(BigInteger.ZERO, null, 100, 100));
    }

    @Test public void rateLimitRotationDependsOnTheMode() {
        assertTrue(FaucetPolicy.continueSameWalletAfterCycle(true));   // balance target: same wallet continues
        assertFalse(FaucetPolicy.continueSameWalletAfterCycle(false)); // classic per-IP-per-wallet
    }

    // ---- auto-next on consecutive failures ----

    @Test public void skipWalletIsDisabledWhenMaxFailuresIsZero() {
        assertFalse(FaucetPolicy.shouldSkipWallet(0, 0));
        assertFalse(FaucetPolicy.shouldSkipWallet(5, 0));
        assertFalse(FaucetPolicy.shouldSkipWallet(1_000_000, 0)); // 0 = nonaktif: repeat the same wallet forever
    }

    @Test public void skipWalletTriggersExactlyAtTheFailureLimit() {
        assertFalse(FaucetPolicy.shouldSkipWallet(1, 3));
        assertFalse(FaucetPolicy.shouldSkipWallet(2, 3));
        assertTrue(FaucetPolicy.shouldSkipWallet(3, 3));   // tepat di batas
        assertTrue(FaucetPolicy.shouldSkipWallet(10, 3));  // melewati batas
        assertFalse(FaucetPolicy.shouldSkipWallet(-1, 3)); // defensive: counter is never negative
    }

    @Test public void targetReachedIsSafeWithNullsAndZeroTargets() {
        assertFalse(FaucetPolicy.targetReached(BigInteger.ZERO, null));
        assertFalse(FaucetPolicy.targetReached(BigInteger.ZERO, BigInteger.ZERO));
        assertFalse(FaucetPolicy.targetReached(null, TARGET));
        assertTrue(FaucetPolicy.targetReached(TARGET, TARGET));
    }

    // ---- 429 classification ----

    @Test public void textWithPerAddressWordingRoutesToAddress() {
        assertEquals(FaucetPolicy.RateLimitRoute.ADDRESS,
                FaucetPolicy.classifyByText("rate limit exceeded for this address"));
        assertEquals(FaucetPolicy.RateLimitRoute.ADDRESS,
                FaucetPolicy.classifyByText("per-address faucet limit reached"));
        assertEquals(FaucetPolicy.RateLimitRoute.ADDRESS,
                FaucetPolicy.classifyByText("Wallet sudah menerima faucet hari ini"));
        assertEquals(FaucetPolicy.RateLimitRoute.ADDRESS,
                FaucetPolicy.classifyByText("batasan per wallet tercapai (alamat ini)"));
    }

    @Test public void textWithIpWordingRoutesToIp() {
        assertEquals(FaucetPolicy.RateLimitRoute.IP,
                FaucetPolicy.classifyByText("too many requests from this IP"));
        assertEquals(FaucetPolicy.RateLimitRoute.IP,
                FaucetPolicy.classifyByText("rate limited per ip, try later"));
        assertEquals(FaucetPolicy.RateLimitRoute.IP,
                FaucetPolicy.classifyByText("limit reached for your ip address"));
        assertEquals(FaucetPolicy.RateLimitRoute.IP,
                FaucetPolicy.classifyByText("same ip used by too many wallets"));
    }

    @Test public void ambiguousOrEmptyTextReturnsNull() {
        assertNull(FaucetPolicy.classifyByText("rate limited (429) — try again in 5m"));
        assertNull(FaucetPolicy.classifyByText(""));
        assertNull(FaucetPolicy.classifyByText(null));
        assertNull(FaucetPolicy.classifyByText("Just hold on…"));
        // "ip" inside another word is not IP wording, and no address wording either
        assertNull(FaucetPolicy.classifyByText("check the description page"));
    }

    @Test public void probeOutcomeDecidesTheRoute() {
        assertEquals(FaucetPolicy.RateLimitRoute.ADDRESS, FaucetPolicy.routeFromProbe(true));
        assertEquals(FaucetPolicy.RateLimitRoute.IP, FaucetPolicy.routeFromProbe(false));
    }

    // ---- granted amount parsing ----

    @Test public void grantedAmountInWholeXeIsConvertedToMicro() {
        assertEquals(BigInteger.valueOf(1000L).multiply(BigInteger.TEN.pow(6)),
                FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("\"1000\"")));
        assertEquals(BigInteger.valueOf(10L).multiply(BigInteger.TEN.pow(6)),
                FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("10")));
        assertEquals(BigInteger.valueOf(10500000L),
                FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("10.5")));
    }

    @Test public void largeOrUnusableAmountsAreHandledSafely() {
        // a value that cannot be a whole-XE grant is taken as micro units verbatim
        assertEquals(BigInteger.valueOf(1_000_000_000L),
                FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("1000000000")));
        // no amount / unusable amount → null (verify on any increase)
        assertNull(FaucetPolicy.grantedMicro(null));
        assertNull(FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("null")));
        assertNull(FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("\"\"")));
        assertNull(FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("\"abc\"")));
        assertNull(FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("0")));
        assertNull(FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("-5")));
        assertNull(FaucetPolicy.grantedMicro(com.google.gson.JsonParser.parseString("{\"x\":1}")));
    }
}
