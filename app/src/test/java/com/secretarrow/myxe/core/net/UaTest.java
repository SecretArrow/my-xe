package com.secretarrow.myxe.core.net;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

/**
 * Pure-JVM tests for the deterministic per-wallet user agent: the same address always yields the
 * identical string, the output matches a real Android Chrome UA shape, and 1000 wallets spread
 * over at least 990 distinct identities.
 */
public class UaTest {
    /** Android 11–15, Build.MODEL-style device, Chrome 120–131, build 1000–6999, patch 1–499. */
    private static final String UA_FORMAT =
            "^Mozilla/5\\.0 \\(Linux; Android (11|12|13|14|15); [^)]+\\)"
                    + " AppleWebKit/537\\.36 \\(KHTML, like Gecko\\)"
                    + " Chrome/(12[0-9]|13[01])\\.0\\.([1-6][0-9]{3})\\.([1-9]|[1-9][0-9]|[1-4][0-9]{2})"
                    + " Mobile Safari/537\\.36$";

    @Test public void sameAddressAlwaysYieldsTheSameUa() {
        String address = "0043a1f2b3c4d5e6f708192a3b4c5d6e7f8091a2";
        String first = Ua.forWallet(address);
        assertEquals(first, Ua.forWallet(address));
        assertEquals(first, Ua.forWallet("  " + address + "  ")); // trimmed before hashing
        assertNotEquals(first, Ua.forWallet("ff43a1f2b3c4d5e6f708192a3b4c5d6e7f8091a2"));
    }

    @Test public void nullOrBlankAddressesFallBackToDefault() {
        assertEquals(Ua.DEFAULT, Ua.forWallet(null));
        assertEquals(Ua.DEFAULT, Ua.forWallet(""));
        assertEquals(Ua.DEFAULT, Ua.forWallet("   "));
        assertEquals(Ua.DEFAULT, Ua.forWallet(" \t\r\n "));
    }

    @Test public void formatMatchesOnTwoHundredSampleAddresses() {
        assertTrue(Ua.DEFAULT.matches(UA_FORMAT)); // the fixed fallback is a valid mobile UA too
        Set<String> models = new HashSet<>();
        Collections.addAll(models, Ua.models());
        assertTrue("expected at least 25 device models, got " + models.size(), models.size() >= 25);
        Random rnd = new Random(0x5EEDC0DEL);
        Set<String> addresses = new HashSet<>();
        while (addresses.size() < 200) addresses.add(randomHexAddress(rnd));
        for (String address : addresses) {
            String ua = Ua.forWallet(address);
            assertTrue("bad format for " + address + ": " + ua, ua.matches(UA_FORMAT));
            boolean knownModel = false;
            for (String model : models) {
                if (ua.contains(model)) {
                    knownModel = true;
                    break;
                }
            }
            assertTrue("unknown device model in " + ua, knownModel);
        }
    }

    @Test public void thousandDistinctWalletsGiveAtLeast990DistinctUas() {
        Random rnd = new Random(0xDA7ABA5EL);
        Set<String> addresses = new HashSet<>();
        while (addresses.size() < 1000) addresses.add(randomHexAddress(rnd));
        Set<String> uas = new HashSet<>();
        for (String address : addresses) uas.add(Ua.forWallet(address));
        assertTrue("expected >= 990 distinct UAs, got " + uas.size(), uas.size() >= 990);
    }

    private static String randomHexAddress(Random rnd) {
        StringBuilder sb = new StringBuilder(40);
        for (int i = 0; i < 40; i++) sb.append("0123456789abcdef".charAt(rnd.nextInt(16)));
        return sb.toString();
    }
}
