package com.secretarrow.myxe.core.net;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Deterministic per-wallet user agents: the wallet address is SHA-256-hashed and the hash bytes
 * pick an Android version, a realistic device model, a Chrome major and its build/patch numbers.
 * The same address always yields the identical string (no randomness, no clock), so each wallet
 * keeps a stable mobile identity across requests while different wallets look like different
 * phones. Non-wallet calls use the fixed {@link #DEFAULT}.
 */
public final class Ua {
    /** Fixed modern mobile UA (Android 15 / Pixel 8 / Chrome 131) for non-wallet calls. */
    public static final String DEFAULT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.69 Mobile Safari/537.36";

    private static final String[] ANDROID_VERSIONS = {"11", "12", "13", "14", "15"};

    /** Realistic Build.MODEL strings as they appear in Chrome-for-Android user agents. */
    private static final String[] MODELS = {
            // Samsung Galaxy S21/S22/S23/S24/S24 Ultra/A15/A35/A54/A55
            "SM-G991B", "SM-S901B", "SM-S911B", "SM-S921B", "SM-S928B", "SM-A155F", "SM-A356B", "SM-A546B", "SM-A556B",
            // Xiaomi Redmi Note 12/13 Pro, Poco X6 Pro
            "23021RAAEG", "2312DRAABC", "23127PC0CG",
            // Pixel 6/7/7a/8/8a/9
            "Pixel 6", "Pixel 7", "Pixel 7a", "Pixel 8", "Pixel 8a", "Pixel 9",
            // Oppo Reno 8T/11F, Vivo Y200/V29, Realme 11 Pro/12+, OnePlus Nord 3/12
            "CPH8179", "CPH2611", "V2312", "V2221", "RMX3771", "RMX3890", "CPH2665", "CPH2581",
            // Motorola Edge 40/50, Infinix Note 30/Hot 40, Tecno Camon 20/30
            "XT2301-2", "XT2411-2", "X6833B", "X6837", "CK7n", "CL7",
    };

    private static final int CHROME_MIN_MAJOR = 120;
    private static final int CHROME_MAJOR_SPAN = 12;   // 120–131
    private static final int CHROME_BUILD_MIN = 1000;
    private static final int CHROME_BUILD_SPAN = 6000;  // 1000–6999
    private static final int CHROME_PATCH_MIN = 1;
    private static final int CHROME_PATCH_SPAN = 499;   // 1–499

    private Ua() {}

    /** Deterministic UA for one wallet address; null/blank → {@link #DEFAULT}. */
    public static String forWallet(String addressHex) {
        if (addressHex == null) return DEFAULT;
        String address = addressHex.trim();
        if (address.isEmpty()) return DEFAULT;
        byte[] hash = sha256(address.getBytes(StandardCharsets.UTF_8));
        return compose(
                ANDROID_VERSIONS[(int) (word(hash, 0) % ANDROID_VERSIONS.length)],
                MODELS[(int) (word(hash, 4) % MODELS.length)],
                CHROME_MIN_MAJOR + (int) (word(hash, 8) % CHROME_MAJOR_SPAN),
                CHROME_BUILD_MIN + (int) (word(hash, 12) % CHROME_BUILD_SPAN),
                CHROME_PATCH_MIN + (int) (word(hash, 16) % CHROME_PATCH_SPAN));
    }

    /** Assembles the UA string in one place so {@link #DEFAULT} and the generator share the shape. */
    static String compose(String androidVersion, String model, int chromeMajor, int chromeBuild, int chromePatch) {
        return "Mozilla/5.0 (Linux; Android " + androidVersion + "; " + model + ")"
                + " AppleWebKit/537.36 (KHTML, like Gecko) Chrome/" + chromeMajor + ".0." + chromeBuild + "." + chromePatch
                + " Mobile Safari/537.36";
    }

    /** Device model pool used for composition (exposed for tests). */
    static String[] models() {
        return MODELS.clone();
    }

    /** Four hash bytes read as an unsigned 32-bit value (never negative, so % is safe). */
    private static long word(byte[] hash, int offset) {
        return ((hash[offset] & 0xffL) << 24) | ((hash[offset + 1] & 0xffL) << 16)
                | ((hash[offset + 2] & 0xffL) << 8) | (hash[offset + 3] & 0xffL);
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 not available", e); // guaranteed by the Java/Android specs
        }
    }
}
