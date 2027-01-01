package com.secretarrow.myxe.core.work;

import static org.junit.Assert.*;

import org.junit.Test;

import java.math.BigInteger;

public class EngineFormatTest {
    @Test public void formatMicroTrimsTrailingZeros() {
        assertEquals("1", Engine.formatMicro(BigInteger.valueOf(1000000)));
        assertEquals("1.5", Engine.formatMicro(BigInteger.valueOf(1500000)));
        assertEquals("0.000001", Engine.formatMicro(BigInteger.ONE));
        assertEquals("0", Engine.formatMicro(BigInteger.ZERO));
        assertEquals("123.456789", Engine.formatMicro(BigInteger.valueOf(123456789)));
        assertEquals("-2.5", Engine.formatMicro(BigInteger.valueOf(-2500000)));
    }

    @Test public void percentAndDuration() {
        assertEquals("5.00%", Engine.formatPct(500));
        assertEquals("11.00%", Engine.formatPct(1100));
        assertEquals("45s", Engine.formatDuration(45000));
        assertEquals("2m 05s", Engine.formatDuration(125000));
        assertEquals("1h 02m 03s", Engine.formatDuration(3723000));
    }

    @Test public void progressMath() {
        RunProgress p = new RunProgress();
        p.walletCount = 10;
        p.requestsPerWallet = 100;
        p.walletIndex = 4;
        p.requestIndex = 50;
        assertEquals(45, p.overallPercent());
        assertEquals(50, p.walletPercent());
        p.phase = RunProgress.Phase.FINISHED;
        assertEquals(100, p.overallPercent());
        assertFalse(p.isRunning());
        assertTrue(new RunProgress().isRunning() == false);
        RunProgress copy = p.copy();
        assertEquals(p.success, copy.success);
        assertNotSame(p, copy);
    }

    @Test public void airplaneMethodLookup() {
        assertEquals(AirplaneMethod.DIRECT, AirplaneMethod.fromName("DIRECT", AirplaneMethod.ROOT));
        assertEquals(AirplaneMethod.ROOT, AirplaneMethod.fromName("nope", AirplaneMethod.ROOT));
        assertEquals(AirplaneMethod.ROOT, AirplaneMethod.fromName(null, AirplaneMethod.ROOT));
    }
}
