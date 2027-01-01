package com.secretarrow.myxe.core.log;

import static org.junit.Assert.*;

import org.junit.Test;

public class LogEntryTest {
    @Test public void builderChains() {
        LogEntry e = LogEntry.of(LogLevel.SUCCESS, LogCategory.FAUCET, "sent", "ok")
                .wallet(3, "wallet-4", "ab").detail("a", 1, "b", 2).http(200, 5L);
        assertEquals("a: 1\nb: 2", e.details);
        assertEquals(Integer.valueOf(3), e.walletIndex);
        assertEquals(Integer.valueOf(200), e.httpStatus);
        assertEquals(Long.valueOf(5), e.durationMs);
        assertEquals(2, e.detail("c", 3).details.split("\n").length + 1);
    }

    @Test public void nullsBecomeEmpty() {
        LogEntry e = LogEntry.of(LogLevel.INFO, LogCategory.SYSTEM, null, null);
        assertEquals("", e.title);
        assertEquals("", e.message);
        assertTrue(e.time > 0);
    }
}
