package com.secretarrow.myxe.core.crypto;

import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator;
import org.bouncycastle.crypto.params.KeyParameter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * BIP39 helpers mirroring create-wallet.js: 24-word phrase (256-bit entropy + checksum) and
 * the 512-bit BIP39 seed (PBKDF2-HMAC-SHA512, 2048 iterations, salt "mnemonic" + passphrase).
 */
public final class Bip39 {
    public static final int ENTROPY_BYTES = 32;
    public static final int WORD_COUNT = 24;

    /** Unicode White_Space (as JS \p{White_Space}); explicit set so it works on both the JVM and Android's ICU regex. */
    private static final Pattern WHITE_SPACE = Pattern.compile("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+");

    private Bip39() {}

    /** Mirrors normalizePhrase: lowercase, whitespace-collapsed, NFKD. */
    public static String normalize(String phrase) {
        String lower = phrase == null ? "" : phrase.toLowerCase(Locale.ROOT);
        List<String> parts = new ArrayList<>();
        for (String p : WHITE_SPACE.split(lower)) {
            if (!p.isEmpty()) parts.add(p);
        }
        return Normalizer.normalize(String.join(" ", parts), Normalizer.Form.NFKD);
    }

    public static List<String> words(String phrase) {
        List<String> out = new ArrayList<>();
        for (String p : WHITE_SPACE.split(normalize(phrase))) {
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    /** entropy must be 32 bytes; returns the 24-word phrase. */
    public static String phraseFromEntropy(byte[] entropy) {
        if (entropy == null || entropy.length != ENTROPY_BYTES) {
            throw new IllegalArgumentException("entropy must be 32 bytes");
        }
        byte[] checksum = sha256(entropy);
        byte[] data = Arrays.copyOf(entropy, ENTROPY_BYTES + 1);
        data[ENTROPY_BYTES] = checksum[0];
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < WORD_COUNT; i++) {
            int index = 0;
            for (int bit = i * 11; bit < (i + 1) * 11; bit++) {
                index = (index << 1) | ((data[bit >> 3] >> (7 - (bit % 8))) & 1);
            }
            if (i > 0) sb.append(' ');
            sb.append(Wordlist.get(index));
        }
        return sb.toString();
    }

    /** Validates word count, dictionary membership and the checksum; returns null when valid, else a reason. */
    public static String validate(String phrase) {
        List<String> w = words(phrase);
        if (w.size() != WORD_COUNT) {
            return "phrase must contain " + WORD_COUNT + " words (got " + w.size() + ")";
        }
        byte[] data = new byte[ENTROPY_BYTES + 1];
        for (int i = 0; i < WORD_COUNT; i++) {
            int idx = Wordlist.indexOf(w.get(i));
            if (idx < 0) return "unknown word: \"" + w.get(i) + "\"";
            for (int b = 0; b < 11; b++) {
                int bit = i * 11 + b;
                if (((idx >> (10 - b)) & 1) != 0) {
                    data[bit >> 3] |= (byte) (0x80 >> (bit % 8));
                }
            }
        }
        byte[] entropy = Arrays.copyOf(data, ENTROPY_BYTES);
        byte[] checksum = sha256(entropy);
        if (checksum[0] != data[ENTROPY_BYTES]) {
            return "checksum mismatch: phrase is not a valid BIP39 phrase";
        }
        return null;
    }

    public static boolean isValid(String phrase) {
        return validate(phrase) == null;
    }

    /** BIP39 seed: PBKDF2-HMAC-SHA512(normalized phrase, "mnemonic"+NFKD(passphrase), 2048, 64). */
    public static byte[] seed(String phrase, String passphrase) {
        byte[] password = normalize(phrase).getBytes(StandardCharsets.UTF_8);
        String pass = passphrase == null ? "" : Normalizer.normalize(passphrase, Normalizer.Form.NFKD);
        byte[] salt = ("mnemonic" + pass).getBytes(StandardCharsets.UTF_8);
        PKCS5S2ParametersGenerator gen = new PKCS5S2ParametersGenerator(new SHA512Digest());
        gen.init(password, salt, 2048);
        KeyParameter key = (KeyParameter) gen.generateDerivedMacParameters(64 * 8);
        return key.getKey();
    }

    static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
