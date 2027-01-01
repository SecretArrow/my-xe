package com.secretarrow.myxe.core.crypto;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * Ed25519 key pair (Bouncy Castle lightweight API) with the xe account address:
 * address = sha256("xe/account/v1" || pubkey_32) as lowercase hex.
 * pubKeyHex is the credential (goes into a block's pub_key); addressHex is the identity.
 */
public final class Ed25519KeyPair {
    public static final String ACCOUNT_ADDRESS_DOMAIN = "xe/account/v1";

    public final byte[] publicKey;
    public final String pubKeyHex;
    public final String addressHex;
    private final Ed25519PrivateKeyParameters privateKey;

    private Ed25519KeyPair(Ed25519PrivateKeyParameters privateKey) {
        this.privateKey = privateKey;
        Ed25519PublicKeyParameters pub = privateKey.generatePublicKey();
        this.publicKey = pub.getEncoded();
        if (publicKey.length != 32) throw new IllegalStateException("unexpected ed25519 public key length");
        this.pubKeyHex = Hex.encode(publicKey);
        this.addressHex = deriveAddress(publicKey);
    }

    public static Ed25519KeyPair fromSeed(byte[] seed) {
        if (seed == null || seed.length != 32) throw new IllegalArgumentException("seed must be 32 bytes");
        return new Ed25519KeyPair(new Ed25519PrivateKeyParameters(seed, 0));
    }

    /** sha256(utf8("xe/account/v1") || pubkey_32), hex. */
    public static String deriveAddress(byte[] pubBytes) {
        if (pubBytes == null || pubBytes.length != 32) {
            throw new IllegalArgumentException("public key must be 32 bytes");
        }
        byte[] tag = ACCOUNT_ADDRESS_DOMAIN.getBytes(StandardCharsets.UTF_8);
        byte[] buf = new byte[tag.length + 32];
        System.arraycopy(tag, 0, buf, 0, tag.length);
        System.arraycopy(pubBytes, 0, buf, tag.length, 32);
        try {
            return Hex.encode(MessageDigest.getInstance("SHA-256").digest(buf));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ed25519 pure-mode signature (64 bytes) over the message bytes. */
    public byte[] sign(byte[] message) {
        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, privateKey);
        signer.update(message, 0, message.length);
        return signer.generateSignature();
    }

    public String signHex(byte[] message) {
        return Hex.encode(sign(message));
    }

    public static boolean verify(byte[] pubKey, byte[] message, byte[] signature) {
        try {
            Ed25519Signer verifier = new Ed25519Signer();
            verifier.init(false, new Ed25519PublicKeyParameters(pubKey, 0));
            verifier.update(message, 0, message.length);
            return verifier.verifySignature(signature);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Exact lowercase-hex equality helper (null-safe). */
    public static boolean hexEquals(String a, String b) {
        return a != null && b != null && Arrays.equals(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
