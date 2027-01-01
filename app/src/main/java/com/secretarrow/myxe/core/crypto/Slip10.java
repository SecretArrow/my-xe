package com.secretarrow.myxe.core.crypto;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * SLIP-0010 derivation for ed25519 (hardened-only), mirroring create-wallet.js slip10Ed25519.
 * master = HMAC-SHA512(key="ed25519 seed", msg=seed); key = I[0..32], chainCode = I[32..64].
 * child = HMAC-SHA512(key=chainCode, msg=0x00 || key || ser32(index + 0x80000000)).
 */
public final class Slip10 {
    public static final int COIN_TYPE = 22597; // 0x5845 = "XE"
    public static final int[] DEFAULT_PATH = {44, COIN_TYPE, 0};

    private static final byte[] MASTER_HMAC_KEY = "ed25519 seed".getBytes(StandardCharsets.UTF_8);

    /** A SLIP-0010 node: 32-byte private key + 32-byte chain code. */
    public static final class Node {
        public final byte[] key;
        public final byte[] chainCode;

        Node(byte[] key, byte[] chainCode) {
            this.key = key;
            this.chainCode = chainCode;
        }

        public Node deriveHardened(int index) {
            // int cannot hold values >= 2^31 as positive numbers: any negative value is out of range
            if (index < 0) {
                throw new IllegalArgumentException("invalid hardened derivation index");
            }
            byte[] data = new byte[37];
            data[0] = 0x00;
            System.arraycopy(key, 0, data, 1, 32);
            int hardened = index + 0x80000000;
            data[33] = (byte) (hardened >>> 24);
            data[34] = (byte) (hardened >>> 16);
            data[35] = (byte) (hardened >>> 8);
            data[36] = (byte) hardened;
            byte[] out = hmacSha512(chainCode, data);
            return new Node(Arrays.copyOfRange(out, 0, 32), Arrays.copyOfRange(out, 32, 64));
        }
    }

    private Slip10() {}

    public static Node master(byte[] seed) {
        byte[] out = hmacSha512(MASTER_HMAC_KEY, seed);
        return new Node(Arrays.copyOfRange(out, 0, 32), Arrays.copyOfRange(out, 32, 64));
    }

    /** Derives m/index'/... for every index (all hardened). */
    public static Node derivePath(byte[] seed, int... hardenedIndexes) {
        Node node = master(seed);
        if (hardenedIndexes != null) {
            for (int index : hardenedIndexes) node = node.deriveHardened(index);
        }
        return node;
    }

    /** seedFromPhrase(phrase, passphrase, account): m/44'/22597'/account'. */
    public static byte[] seedFromPhrase(String phrase, String passphrase, int account) {
        Node node = derivePath(Bip39.seed(phrase, passphrase), 44, COIN_TYPE, account);
        return node.key;
    }

    static byte[] hmacSha512(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(key, "HmacSHA512"));
            return mac.doFinal(message);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA512 unavailable", e);
        }
    }
}
