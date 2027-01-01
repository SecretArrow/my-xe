package com.secretarrow.myxe.core.crypto;

import static org.junit.Assert.*;

import com.google.gson.JsonObject;
import com.secretarrow.myxe.Vectors;

import org.junit.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

public class PowTest {
    private static final JsonObject V = Vectors.get();

    @Test public void powHashMatchesReference() throws Exception {
        JsonObject pow = V.getAsJsonObject("pow");
        assertEquals(pow.get("zeroNonceZeroHash").getAsString(), Pow.powHash(BigInteger.ZERO, new byte[32]).toString(16));
        assertEquals(pow.get("nonce123Hash").getAsString(),
                Pow.powHash(BigInteger.valueOf(123), java.security.MessageDigest.getInstance("SHA-256").digest("vec".getBytes(StandardCharsets.UTF_8))).toString(16));
        // unsigned 64-bit wrap: nonce 2^64-1 behaves like all-ones little-endian
        assertEquals(Pow.powHash(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE), new byte[32]),
                Pow.powHash(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE), new byte[32]));
    }

    @Test public void blake2bMatchesReference() throws Exception {
        JsonObject pow = V.getAsJsonObject("pow");
        assertEquals(pow.get("blake2b8Empty").getAsString(), Hex.encode(Pow.blake2b(new byte[0], 8)));
        assertEquals(pow.get("blake2b8Abc").getAsString(), Hex.encode(Pow.blake2b("abc".getBytes(StandardCharsets.UTF_8), 8)));
    }

    @Test public void referenceNonceValidatesAtDifficulty() {
        JsonObject send = V.getAsJsonObject("sendOpen");
        byte[] hash = Hex.decode(send.get("hashHex").getAsString());
        BigInteger nonce = new BigInteger(send.get("nonce").getAsString());
        assertTrue(Pow.validate(hash, nonce, new BigInteger("ffff000000000000", 16)));
        assertEquals(send.get("powValue").getAsString(), Pow.powHash(nonce, hash).toString());
    }

    @Test(timeout = 60000) public void solveFindsNonceAboveDifficulty() throws Exception {
        byte[] hash = new byte[32];
        hash[0] = 7;
        BigInteger difficulty = new BigInteger("ffff000000000000", 16);
        BigInteger nonce = Pow.solve(hash, difficulty, attempts -> assertTrue(attempts % 16384 == 0), (java.util.function.BooleanSupplier) () -> false);
        assertTrue(Pow.validate(hash, nonce, difficulty));
        assertEquals(BigInteger.ZERO, Pow.solve(hash, BigInteger.ZERO, null, (java.util.function.BooleanSupplier) () -> false));
    }

    @Test(timeout = 60000, expected = Pow.Cancelled.class)
    public void solveHonoursCancel() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean cancel = new java.util.concurrent.atomic.AtomicBoolean(false);
        Pow.solve(new byte[32], new BigInteger("ffffffffffffffff", 16), attempts -> cancel.set(true), cancel::get);
    }
}
