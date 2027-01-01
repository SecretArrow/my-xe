package com.secretarrow.myxe.core.crypto;

import java.util.Locale;

/** Strict lowercase hex helpers (port of xe-block.js hexToBytes / bytesToHex). */
public final class Hex {
    private static final char[] DIGITS = "0123456789abcdef".toCharArray();

    private Hex() {}

    public static String encode(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = DIGITS[v >>> 4];
            out[i * 2 + 1] = DIGITS[v & 0x0f];
        }
        return new String(out);
    }

    public static byte[] decode(String hex) {
        if (hex == null) throw new IllegalArgumentException("hex: expected a string");
        if (hex.length() % 2 != 0) throw new IllegalArgumentException("hex: odd length");
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("hex: invalid hex");
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static byte[] decode(String hex, int expectedLen) {
        byte[] out = decode(hex);
        if (out.length != expectedLen) {
            throw new IllegalArgumentException("hex: expected " + expectedLen + " bytes, got " + out.length);
        }
        return out;
    }

    public static boolean isHex(String s, int bytes) {
        if (s == null || s.length() != bytes * 2) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    public static String normalizeAddress(String address) {
        return address == null ? "" : address.trim().toLowerCase(Locale.ROOT);
    }
}
