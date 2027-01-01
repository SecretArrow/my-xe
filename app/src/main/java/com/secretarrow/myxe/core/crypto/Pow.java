package com.secretarrow.myxe.core.crypto;

import org.bouncycastle.crypto.digests.Blake2bDigest;

import java.math.BigInteger;
import java.security.SecureRandom;

/**
 * Client-side blake2b proof-of-work mirroring core/pow.go: an 8-byte blake2b digest over
 * nonce_LE(8) || hash(32), read as a big-endian unsigned uint64; a nonce is valid when that
 * value >= difficulty. Difficulty is an unsigned 64-bit value kept as a BigInteger.
 */
public final class Pow {
    public static final BigInteger DEFAULT_POW_DIFFICULTY = new BigInteger("fffff80000000000", 16);
    public static final BigInteger DEFAULT_CHAT_POW_DIFFICULTY = new BigInteger("ffffc00000000000", 16);
    private static final BigInteger U64_MASK = new BigInteger("ffffffffffffffff", 16);

    /** Thrown by {@link #solve} when the cancel flag is set. */
    public static final class Cancelled extends Exception {
        Cancelled() { super("pow cancelled"); }
    }

    /** Progress callback, invoked every 16384 attempts with the total attempts so far. */
    public interface Progress {
        void onProgress(long attempts);
    }

    private Pow() {}

    /** blake2b-8 over nonce_LE || hash, big-endian unsigned. */
    public static BigInteger powHash(BigInteger nonce, byte[] hashBytes) {
        byte[] msg = new byte[8 + hashBytes.length];
        byte[] n = nonce.and(U64_MASK).toByteArray();
        // little-endian nonce into msg[0..8]
        for (int i = 0; i < 8; i++) {
            int idx = n.length - 1 - i;
            msg[i] = idx >= 0 ? n[idx] : 0;
        }
        System.arraycopy(hashBytes, 0, msg, 8, hashBytes.length);
        return new BigInteger(1, blake2b(msg, 8));
    }

    public static boolean validate(byte[] hashBytes, BigInteger nonce, BigInteger difficulty) {
        return powHash(nonce, hashBytes).compareTo(difficulty) >= 0;
    }

    public static byte[] blake2b(byte[] input, int outputBytes) {
        Blake2bDigest digest = new Blake2bDigest(outputBytes * 8); // Bouncy Castle takes the digest size in BITS
        digest.update(input, 0, input.length);
        byte[] out = new byte[outputBytes];
        digest.doFinal(out, 0);
        return out;
    }

    /**
     * Brute-forces a valid nonce from a random start, incrementing with wrap. The hot loop is
     * allocation-free: the nonce lives as two 32-bit halves written into a reusable buffer and
     * the digest is compared against the big-endian difficulty bytes.
     */
    public static BigInteger solve(byte[] hashBytes, BigInteger difficulty, Progress progress, Runnable cancelCheck)
            throws Cancelled {
        if (difficulty == null || difficulty.signum() <= 0) return BigInteger.ZERO;
        BigInteger diffValue = difficulty.and(U64_MASK);
        byte[] diff = new byte[8];
        byte[] d = diffValue.toByteArray();
        for (int i = 0; i < 8; i++) {
            int idx = d.length - 8 + i;
            diff[i] = idx >= 0 ? d[idx] : 0;
        }

        byte[] msg = new byte[8 + hashBytes.length];
        System.arraycopy(hashBytes, 0, msg, 8, hashBytes.length);
        byte[] digest = new byte[8];

        SecureRandom random = new SecureRandom();
        byte[] start = new byte[8];
        random.nextBytes(start);
        long lo = (long) (((start[0] & 0xffL)) | ((start[1] & 0xffL) << 8) | ((start[2] & 0xffL) << 16) | ((start[3] & 0xffL) << 24));
        long hi = (long) (((start[4] & 0xffL)) | ((start[5] & 0xffL) << 8) | ((start[6] & 0xffL) << 16) | ((start[7] & 0xffL) << 24));

        long attempts = 0;
        while (true) {
            msg[0] = (byte) lo;
            msg[1] = (byte) (lo >>> 8);
            msg[2] = (byte) (lo >>> 16);
            msg[3] = (byte) (lo >>> 24);
            msg[4] = (byte) hi;
            msg[5] = (byte) (hi >>> 8);
            msg[6] = (byte) (hi >>> 16);
            msg[7] = (byte) (hi >>> 24);
            // A fresh digest per attempt mirrors blake2b(msg, 8) in pow.js and avoids relying on
            // provider-specific reset semantics; the allocation is negligible next to the compression.
            Blake2bDigest blake = new Blake2bDigest(64); // 64 bits = 8-byte digest
            blake.update(msg, 0, msg.length);
            blake.doFinal(digest, 0);
            if (digestAtLeast(digest, diff)) {
                return BigInteger.valueOf(hi & 0xffffffffL).shiftLeft(32).or(BigInteger.valueOf(lo & 0xffffffffL));
            }
            lo = (lo + 1) & 0xffffffffL;
            if (lo == 0) hi = (hi + 1) & 0xffffffffL;
            attempts++;
            if ((attempts & 0x3fff) == 0) {
                if (cancelCheck != null) cancelCheck.run();
                if (progress != null) progress.onProgress(attempts);
            }
        }
    }

    /** Same as {@link #solve} but with a cancellation supplier; throws Cancelled when flagged. */
    public static BigInteger solve(byte[] hashBytes, BigInteger difficulty, Progress progress,
                                   java.util.function.BooleanSupplier cancelled) throws Cancelled {
        Runnable check = cancelled == null ? null : () -> {
            if (cancelled.getAsBoolean()) throw new CancelRuntimeException();
        };
        try {
            return solve(hashBytes, difficulty, progress, check);
        } catch (CancelRuntimeException e) {
            throw new Cancelled();
        }
    }

    private static final class CancelRuntimeException extends RuntimeException {
        CancelRuntimeException() { super("cancelled", null, false, false); }
    }

    /** Lexicographic compare of two 8-byte big-endian values: digest >= diff. */
    static boolean digestAtLeast(byte[] digest, byte[] diff) {
        for (int i = 0; i < 8; i++) {
            int a = digest[i] & 0xff;
            int b = diff[i] & 0xff;
            if (a > b) return true;
            if (a < b) return false;
        }
        return true;
    }
}
