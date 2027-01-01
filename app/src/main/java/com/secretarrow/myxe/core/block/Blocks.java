package com.secretarrow.myxe.core.block;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.secretarrow.myxe.core.crypto.Ed25519KeyPair;
import com.secretarrow.myxe.core.crypto.Hex;
import com.secretarrow.myxe.core.crypto.Pow;
import com.secretarrow.myxe.core.net.XeApi;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.BooleanSupplier;

/**
 * Canonical block encoding, hashing, signing and submission body building for xe v1 send/receive
 * blocks (Java port of xe-block.js, mirroring core/encoding.go MarshalBlockCanonical/MarshalBlockAux).
 */
public final class Blocks {
    public static final int TYPE_SEND = 0x01;
    public static final int TYPE_RECEIVE = 0x02;
    public static final int VERSION = 0x02;
    public static final int MAX_MEMO_BYTES = 64;
    public static final String AUX_TAG_ACCOUNT_PUBKEY = "xe/block/pubkey/v1";

    private Blocks() {}

    public static final class Hashed {
        public final byte[] bytes;
        public final String hex;

        Hashed(byte[] bytes, String hex) {
            this.bytes = bytes;
            this.hex = hex;
        }
    }

    /** A fully built, signed, PoW-solved block ready to POST (json body) plus its parts. */
    public static final class Built {
        public String json;
        public String hash;
        public String signature;
        public BigInteger nonce;
        public String pubKey; // non-empty only for opening blocks
    }

    private static void writeAssetField(byte[] out, int off, String asset) {
        byte[] bytes = asset.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 8) throw new IllegalArgumentException("asset too long: " + asset);
        System.arraycopy(bytes, 0, out, off, bytes.length);
    }

    private static int writeBigUint64BE(ByteBuffer view, int off, BigInteger value) {
        view.putLong(off, value.longValue());
        return off + 8;
    }

    private static int writeHexAt(byte[] out, int off, String hex, int expectedLen) {
        byte[] b = Hex.decode(hex, expectedLen);
        System.arraycopy(b, 0, out, off, b.length);
        return off + b.length;
    }

    private static int writePreviousAt(byte[] out, int off, String prev) {
        if (prev == null || prev.equals("0") || prev.isEmpty()) return off + 32; // zero-filled
        return writeHexAt(out, off, prev, 32);
    }

    private static int writeRepresentativeAt(byte[] out, int off, String rep) {
        if (rep == null || rep.isEmpty()) return off + 32; // zero-filled
        return writeHexAt(out, off, rep, 32);
    }

    public static byte[] marshalSendCanonical(String asset, String account, String previous, BigInteger balance,
                                               BigInteger timestamp, String destination, BigInteger amount,
                                               String representative, String memo) {
        byte[] memoBytes = memo == null || memo.isEmpty() ? new byte[0] : memo.getBytes(StandardCharsets.UTF_8);
        if (memoBytes.length > MAX_MEMO_BYTES) {
            throw new IllegalArgumentException("memo too long: " + memoBytes.length + " bytes (max " + MAX_MEMO_BYTES + ")");
        }
        int totalLen = 163 + memoBytes.length;
        byte[] out = new byte[totalLen];
        ByteBuffer view = ByteBuffer.wrap(out);
        int off = 0;
        out[off++] = VERSION;
        out[off++] = TYPE_SEND;
        writeAssetField(out, off, asset);
        off += 8;
        off = writeHexAt(out, off, account, 32);
        off = writePreviousAt(out, off, previous);
        off = writeBigUint64BE(view, off, balance);
        off = writeBigUint64BE(view, off, timestamp);
        off = writeHexAt(out, off, destination, 32);
        off = writeBigUint64BE(view, off, amount);
        off = writeRepresentativeAt(out, off, representative);
        out[off++] = (byte) memoBytes.length;
        System.arraycopy(memoBytes, 0, out, off, memoBytes.length);
        off += memoBytes.length;
        if (off != totalLen) throw new IllegalStateException("marshalSendCanonical: wrote " + off + " bytes");
        return out;
    }

    public static byte[] marshalReceiveCanonical(String asset, String account, String previous, BigInteger balance,
                                                  BigInteger timestamp, String source, String representative) {
        byte[] out = new byte[154];
        ByteBuffer view = ByteBuffer.wrap(out);
        int off = 0;
        out[off++] = VERSION;
        out[off++] = TYPE_RECEIVE;
        writeAssetField(out, off, asset);
        off += 8;
        off = writeHexAt(out, off, account, 32);
        off = writePreviousAt(out, off, previous);
        off = writeBigUint64BE(view, off, balance);
        off = writeBigUint64BE(view, off, timestamp);
        off = writeHexAt(out, off, source, 32);
        off = writeRepresentativeAt(out, off, representative);
        if (off != 154) throw new IllegalStateException("marshalReceiveCanonical: wrote " + off + " bytes");
        return out;
    }

    private static byte[] lenPrefixed(String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        ByteBuffer bb = ByteBuffer.allocate(8 + bytes.length);
        bb.putLong(bytes.length);
        bb.put(bytes);
        return bb.array();
    }

    /**
     * Auxiliary hash input: len8("xe/block/pubkey/v1") || "xe/block/pubkey/v1" || len8(pubKeyHex) || pubKeyHex,
     * with pubKeyHex framed as ASCII hex characters. Empty when no key is declared.
     */
    public static byte[] marshalBlockAux(String pubKeyHex) {
        if (pubKeyHex == null || pubKeyHex.isEmpty()) return new byte[0];
        byte[] a = lenPrefixed(AUX_TAG_ACCOUNT_PUBKEY);
        byte[] b = lenPrefixed(pubKeyHex);
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** hash = sha256(networkId || canonical || aux). */
    public static Hashed hashCanonical(String networkId, byte[] canonical, byte[] aux) {
        byte[] net = networkId.getBytes(StandardCharsets.UTF_8);
        byte[] ax = aux == null ? new byte[0] : aux;
        byte[] buf = new byte[net.length + canonical.length + ax.length];
        System.arraycopy(net, 0, buf, 0, net.length);
        System.arraycopy(canonical, 0, buf, net.length, canonical.length);
        System.arraycopy(ax, 0, buf, net.length + canonical.length, ax.length);
        byte[] digest = sha256(buf);
        return new Hashed(digest, Hex.encode(digest));
    }

    /** True when the block is the first on its chain (the only block that must declare pub_key). */
    public static boolean isOpenBlock(String previous) {
        return previous == null || previous.isEmpty() || previous.equals("0");
    }

    /**
     * Builds, signs and PoW-solves a send block. currentBalance is the balance BEFORE this block.
     * Returns the JSON body for POST /api/blocks/send. Throws IllegalStateException on insufficient balance.
     */
    public static Built buildSend(Ed25519KeyPair kp, String networkId, String previous, BigInteger currentBalance,
                                  String asset, String destination, BigInteger amount, String memo,
                                  BigInteger difficulty, BooleanSupplier cancelled) throws Pow.Cancelled {
        BigInteger newBalance = currentBalance.subtract(amount);
        if (newBalance.signum() < 0) throw new IllegalStateException("insufficient balance");
        String prev = isOpenBlock(previous) ? "0" : previous;
        BigInteger ts = nowNs();
        byte[] canonical = marshalSendCanonical(asset, kp.addressHex, prev, newBalance, ts, destination, amount, "", memo);
        String pubKey = isOpenBlock(prev) ? kp.pubKeyHex : "";
        Hashed hash = hashCanonical(networkId, canonical, marshalBlockAux(pubKey));
        String sigHex = kp.signHex(hash.bytes);
        BigInteger nonce = solve(hash.bytes, difficulty, cancelled);
        Built b = new Built();
        b.hash = hash.hex;
        b.signature = sigHex;
        b.nonce = nonce;
        b.pubKey = pubKey;
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        kv(sb, "type", "send");
        kv(sb, "account", kp.addressHex);
        kv(sb, "previous", prev);
        kb(sb, "balance", newBalance);
        kb(sb, "timestamp", ts);
        kv(sb, "asset", asset);
        kv(sb, "destination", destination);
        kb(sb, "amount", amount);
        kv(sb, "signature", sigHex);
        kv(sb, "hash", hash.hex);
        if (!pubKey.isEmpty()) kv(sb, "pub_key", pubKey);
        if (memo != null && !memo.isEmpty()) kv(sb, "memo", memo);
        kn(sb, "pow_nonce", nonce, true);
        sb.append('}');
        b.json = sb.toString();
        return b;
    }

    /** Builds, signs and PoW-solves a receive block (currentBalance is the balance BEFORE this block). */
    public static Built buildReceive(Ed25519KeyPair kp, String networkId, String previous, BigInteger currentBalance,
                                     String asset, String source, BigInteger amount, BigInteger difficulty,
                                     BooleanSupplier cancelled) throws Pow.Cancelled {
        BigInteger newBalance = currentBalance.add(amount);
        String prev = isOpenBlock(previous) ? "0" : previous;
        BigInteger ts = nowNs();
        byte[] canonical = marshalReceiveCanonical(asset, kp.addressHex, prev, newBalance, ts, source, "");
        String pubKey = isOpenBlock(prev) ? kp.pubKeyHex : "";
        Hashed hash = hashCanonical(networkId, canonical, marshalBlockAux(pubKey));
        String sigHex = kp.signHex(hash.bytes);
        BigInteger nonce = solve(hash.bytes, difficulty, cancelled);
        Built b = new Built();
        b.hash = hash.hex;
        b.signature = sigHex;
        b.nonce = nonce;
        b.pubKey = pubKey;
        StringBuilder sb = new StringBuilder(448);
        sb.append('{');
        kv(sb, "type", "receive");
        kv(sb, "account", kp.addressHex);
        kv(sb, "previous", prev);
        kb(sb, "balance", newBalance);
        kb(sb, "timestamp", ts);
        kv(sb, "asset", asset);
        kv(sb, "source", source);
        kv(sb, "signature", sigHex);
        kv(sb, "hash", hash.hex);
        if (!pubKey.isEmpty()) kv(sb, "pub_key", pubKey);
        kn(sb, "pow_nonce", nonce, true);
        sb.append('}');
        b.json = sb.toString();
        return b;
    }

    private static BigInteger solve(byte[] hashBytes, BigInteger difficulty, BooleanSupplier cancelled) throws Pow.Cancelled {
        if (difficulty == null || difficulty.signum() <= 0) return BigInteger.ZERO;
        return Pow.solve(hashBytes, difficulty, null, cancelled);
    }

    /** Re-derives the hash of a known block from the node and compares it (verifyKnownBlock). */
    public static boolean verifyKnownBlock(String networkId, JsonObject block) {
        String type = str(block, "type");
        byte[] canonical;
        if ("send".equals(type)) {
            canonical = marshalSendCanonical(str(block, "asset"), str(block, "account"), str(block, "previous"),
                    num(block, "balance"), num(block, "timestamp"), str(block, "destination"), num(block, "amount"),
                    str(block, "representative"), str(block, "memo") == null ? "" : str(block, "memo"));
        } else if ("receive".equals(type)) {
            canonical = marshalReceiveCanonical(str(block, "asset"), str(block, "account"), str(block, "previous"),
                    num(block, "balance"), num(block, "timestamp"), str(block, "source"), str(block, "representative"));
        } else {
            throw new IllegalArgumentException("verifyKnownBlock: unsupported type " + type);
        }
        String pubKey = str(block, "pub_key");
        String hex = hashCanonical(networkId, canonical, marshalBlockAux(pubKey == null ? "" : pubKey)).hex;
        if (!hex.equals(str(block, "hash"))) {
            throw new IllegalStateException("hash mismatch: got " + hex + ", expected " + str(block, "hash"));
        }
        return true;
    }

    // ---- JSON body helpers (BigIntegers are emitted as bare decimal literals) ----

    private static void kv(StringBuilder sb, String key, String value) {
        if (sb.charAt(sb.length() - 1) != '{') sb.append(',');
        sb.append(new JsonPrimitive(key)).append(':').append(new JsonPrimitive(value));
    }

    private static void kb(StringBuilder sb, String key, BigInteger value) {
        kn(sb, key, value, false);
    }

    private static void kn(StringBuilder sb, String key, BigInteger value, boolean last) {
        if (sb.charAt(sb.length() - 1) != '{') sb.append(',');
        sb.append(new JsonPrimitive(key)).append(':').append(value.toString());
    }

    private static String str(JsonObject o, String key) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return null;
        return el.isJsonPrimitive() ? el.getAsString() : el.toString();
    }

    private static BigInteger num(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el == null ? BigInteger.ZERO : XeApi.toBigInteger(el);
    }

    static BigInteger nowNs() {
        // Date.now() * 1e6 — lossy for ns precision, exactly like the reference wallet.
        return BigInteger.valueOf(System.currentTimeMillis()).multiply(BigInteger.valueOf(1_000_000L));
    }

    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
