package com.secretarrow.myxe.core.wallet;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.secretarrow.myxe.core.crypto.Bip39;
import com.secretarrow.myxe.core.crypto.Ed25519KeyPair;
import com.secretarrow.myxe.core.crypto.Hex;
import com.secretarrow.myxe.core.crypto.Slip10;
import com.secretarrow.myxe.core.crypto.VaultCrypto;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Random;

/**
 * One wallet entry, byte-for-byte compatible with wallets.json produced by create-wallet.js and
 * importable into the ldn.test.network browser vault (same field names and base64 encoding).
 */
public final class WalletEntry {
    public int index;
    public String name;
    public String address;       // identity (sha256 domain-separated pubkey)
    public String publicKey;     // public_key
    public String pubKey;        // pub_key (same value, kept for compatibility)
    public String recoveryPhrase; // recovery_phrase
    public String seedHex;       // seed_hex
    public String password;
    public long createdAt;       // created_at (ms)
    public int account;
    public String salt;
    public String iv;
    public String encryptedSeed; // encrypted_seed
    public int iterations;
    public String encryptedPhrase; // encrypted_phrase
    public String phraseIv;      // phrase_iv

    // ---- creation (port of create-wallet.js main loop) ----

    private static final String PW_LOWER = "abcdefghijklmnopqrstuvwxyz";
    private static final String PW_UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final String PW_DIGIT = "0123456789";
    private static final String PW_SYMBOL = "!@#%^&*()-_=+[]{};:,.?";
    private static final String PW_ALL = PW_LOWER + PW_UPPER + PW_DIGIT + PW_SYMBOL;
    private static final int PW_LENGTH = 24;
    private static final Random RANDOM = new SecureRandom();

    /** 24-char password with at least one char from each pool, Fisher-Yates shuffled. */
    public static String generatePassword() {
        String[] pools = {PW_LOWER, PW_UPPER, PW_DIGIT, PW_SYMBOL};
        char[] chars = new char[PW_LENGTH];
        for (int i = 0; i < pools.length; i++) {
            String pool = pools[i];
            chars[i] = pool.charAt(RANDOM.nextInt(pool.length()));
        }
        for (int i = pools.length; i < PW_LENGTH; i++) {
            chars[i] = PW_ALL.charAt(RANDOM.nextInt(PW_ALL.length()));
        }
        for (int i = chars.length - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            char tmp = chars[i];
            chars[i] = chars[j];
            chars[j] = tmp;
        }
        return new String(chars);
    }

    /** Creates a brand-new wallet (random entropy) and verifies it before returning. */
    public static WalletEntry create(int index, String name, String fixedPassword) {
        String password = (fixedPassword != null && !fixedPassword.isEmpty()) ? fixedPassword : generatePassword();
        String phrase = Bip39.phraseFromEntropy(VaultCrypto.randomBytes(Bip39.ENTROPY_BYTES));
        return fromPhrase(index, name, password, phrase, 0);
    }

    /** Creates a wallet from an existing 24-word phrase (validates checksum). */
    public static WalletEntry fromPhrase(int index, String name, String password, String phrase, int account) {
        String problem = Bip39.validate(phrase);
        if (problem != null) throw new IllegalArgumentException(problem);
        if (password == null || password.isEmpty()) password = generatePassword();
        String normalized = String.join(" ", Bip39.words(phrase));
        byte[] seed = Slip10.seedFromPhrase(normalized, "", account);
        Ed25519KeyPair kp = Ed25519KeyPair.fromSeed(seed);
        WalletEntry e = new WalletEntry();
        e.index = index;
        e.name = name;
        e.address = kp.addressHex;
        e.publicKey = kp.pubKeyHex;
        e.pubKey = kp.pubKeyHex;
        e.recoveryPhrase = normalized;
        e.seedHex = Hex.encode(seed);
        e.password = password;
        e.createdAt = System.currentTimeMillis();
        e.account = account;
        buildVaultFields(e, password, seed, normalized, account);
        e.verify();
        return e;
    }

    /** Re-derives a wallet from its stored recovery phrase (self-check helper). */
    public Ed25519KeyPair keyPair() {
        return Ed25519KeyPair.fromSeed(Hex.decode(seedHex, 32));
    }

    private static void buildVaultFields(WalletEntry e, String password, byte[] seed, String phrase, int account) {
        byte[] salt = VaultCrypto.randomBytes(VaultCrypto.SALT_BYTES);
        byte[] iv = VaultCrypto.randomBytes(VaultCrypto.IV_BYTES);
        byte[] phraseIv = VaultCrypto.randomBytes(VaultCrypto.IV_BYTES);
        byte[] key = VaultCrypto.deriveKey(password, salt);
        e.account = account;
        e.salt = b64(salt);
        e.iv = b64(iv);
        e.encryptedSeed = b64(VaultCrypto.encrypt(key, iv, seed));
        e.iterations = VaultCrypto.PBKDF2_ITERATIONS;
        e.encryptedPhrase = b64(VaultCrypto.encrypt(key, phraseIv, phrase.getBytes(StandardCharsets.UTF_8)));
        e.phraseIv = b64(phraseIv);
    }

    /** Decrypts the stored seed with the entry's password (browser-vault compatible). */
    public byte[] decryptSeed(String passwordOrNull) {
        byte[] saltBytes = Base64.getDecoder().decode(salt);
        byte[] key = VaultCrypto.deriveKey(passwordOrNull == null ? this.password : passwordOrNull, saltBytes);
        return VaultCrypto.decrypt(key, Base64.getDecoder().decode(iv), Base64.getDecoder().decode(encryptedSeed));
    }

    /** Decrypts the stored recovery phrase with the given password. */
    public String decryptPhrase(String passwordOrNull) {
        byte[] saltBytes = Base64.getDecoder().decode(salt);
        byte[] key = VaultCrypto.deriveKey(passwordOrNull == null ? this.password : passwordOrNull, saltBytes);
        byte[] plain = VaultCrypto.decrypt(key, Base64.getDecoder().decode(phraseIv), Base64.getDecoder().decode(encryptedPhrase));
        return new String(plain, StandardCharsets.UTF_8);
    }

    /**
     * Independent self-check (verifyEntry): decrypt with the saved password and re-derive the address.
     * Throws IllegalStateException when anything does not round-trip.
     */
    public void verify() {
        byte[] seed = decryptSeed(password);
        if (!Hex.encode(seed).equals(seedHex)) throw new IllegalStateException("vault seed round-trip mismatch");
        if (seed.length != 32) throw new IllegalStateException("decrypted seed has wrong length");
        String decryptedPhrase = decryptPhrase(password);
        if (!decryptedPhrase.equals(recoveryPhrase)) throw new IllegalStateException("vault phrase round-trip mismatch");
        byte[] reDerived = Slip10.seedFromPhrase(recoveryPhrase, "", account);
        if (!java.util.Arrays.equals(reDerived, seed)) throw new IllegalStateException("seed does not match recovery phrase derivation");
        Ed25519KeyPair kp = Ed25519KeyPair.fromSeed(seed);
        if (!kp.pubKeyHex.equals(publicKey)) throw new IllegalStateException("public key mismatch");
        if (!kp.addressHex.equals(address)) throw new IllegalStateException("address mismatch");
    }

    /** True when the entry has enough data to send/receive (seed present and matching address). */
    public boolean hasSeed() {
        return Hex.isHex(seedHex, 32) && Hex.isHex(address, 32);
    }

    public String shortAddress() {
        return shortHex(address, 8, 6);
    }

    public static String shortHex(String s, int head, int tail) {
        if (s == null) s = "";
        return s.length() > head + tail + 1 ? s.substring(0, head) + "…" + s.substring(s.length() - tail) : s;
    }

    // ---- JSON ----

    private static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** Serializes to the wallets.json object shape (same key order as the Node script). */
    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("index", index);
        o.addProperty("name", name == null ? "" : name);
        o.addProperty("address", address);
        o.addProperty("public_key", publicKey);
        o.addProperty("pub_key", pubKey);
        o.addProperty("recovery_phrase", recoveryPhrase);
        o.addProperty("seed_hex", seedHex);
        o.addProperty("password", password);
        o.addProperty("created_at", createdAt);
        o.addProperty("account", account);
        o.addProperty("salt", salt);
        o.addProperty("iv", iv);
        o.addProperty("encrypted_seed", encryptedSeed);
        o.addProperty("iterations", iterations);
        o.addProperty("encrypted_phrase", encryptedPhrase);
        o.addProperty("phrase_iv", phraseIv);
        return o;
    }

    /** Tolerant parser: accepts the Node shape and the browser-vault shape; normalizes hex. */
    public static WalletEntry fromJson(JsonElement element) {
        if (element == null || !element.isJsonObject()) throw new IllegalArgumentException("wallet entry must be an object");
        JsonObject o = element.getAsJsonObject();
        WalletEntry e = new WalletEntry();
        e.index = intOrDefault(o, "index", 0);
        e.name = str(o, "name");
        e.address = Hex.normalizeAddress(str(o, "address"));
        e.publicKey = lower(str(o, "public_key"));
        e.pubKey = str(o, "pub_key");
        if (e.pubKey == null || e.pubKey.isEmpty()) e.pubKey = e.publicKey;
        if (e.publicKey == null || e.publicKey.isEmpty()) e.publicKey = e.pubKey;
        e.recoveryPhrase = firstNonNull(str(o, "recovery_phrase"), str(o, "phrase"), str(o, "mnemonic"));
        e.seedHex = lower(str(o, "seed_hex"));
        e.password = firstNonNull(str(o, "password"), str(o, "passphrase"), "");
        JsonElement created = o.get("created_at");
        if (created != null && created.isJsonPrimitive()) {
            try { e.createdAt = created.getAsLong(); } catch (Exception ignored) { e.createdAt = 0; }
        }
        e.account = intOrDefault(o, "account", 0);
        e.salt = str(o, "salt");
        e.iv = str(o, "iv");
        e.encryptedSeed = str(o, "encrypted_seed");
        e.iterations = intOrDefault(o, "iterations", VaultCrypto.PBKDF2_ITERATIONS);
        e.encryptedPhrase = str(o, "encrypted_phrase");
        e.phraseIv = firstNonNull(str(o, "phrase_iv"), str(o, "phraseIv"));
        // A valid address is the minimum requirement for faucet requests.
        if (!Hex.isHex(e.address, 32)) throw new IllegalArgumentException("wallet #" + (e.index + 1) + " (" + e.name + ") has an invalid or missing address");
        return e;
    }

    public static WalletEntry fromJson(String json) {
        return fromJson(JsonParser.parseString(json));
    }

    private static String str(JsonObject o, String key) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) return el.getAsString();
        return el.toString();
    }

    private static String lower(String s) {
        return s == null ? null : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String firstNonNull(String... values) {
        for (String v : values) if (v != null) return v;
        return null;
    }

    private static int intOrDefault(JsonObject o, String key, int def) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return def;
        try { return el.getAsInt(); } catch (Exception e) { return def; }
    }

    /** Convenience for Gson-free export: pretty JSON of this entry. */
    public String toJsonString() {
        return new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(toJson());
    }
}
