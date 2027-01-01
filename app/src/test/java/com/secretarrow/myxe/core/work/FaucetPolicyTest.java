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

    @Test public void targetReachedIsSafeWithNullsAndZeroTargets() {
        assertFalse(FaucetPolicy.targetReached(BigInteger.ZERO, null));
        assertFalse(FaucetPolicy.targetReached(BigInteger.ZERO, BigInteger.ZERO));
        assertFalse(FaucetPolicy.targetReached(null, TARGET));
        assertTrue(FaucetPolicy.targetReached(TARGET, TARGET));
    }
}
