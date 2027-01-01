package com.secretarrow.myxe.core.wallet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonWriter;
import com.secretarrow.myxe.core.crypto.Bip39;
import com.secretarrow.myxe.core.crypto.Ed25519KeyPair;
import com.secretarrow.myxe.core.crypto.Hex;
import com.secretarrow.myxe.core.crypto.Slip10;
import com.secretarrow.myxe.core.crypto.VaultCrypto;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Wallet export/import ("transfer") between My XE and the original Node.js create-wallet.js tool.
 * Pure JVM logic: no Android imports, so it is unit-testable and safe in both product flavors.
 *
 * <h2>Export format</h2>
 * Plain (password == null):
 * <pre>{
 *   "format": "myxe-wallets",
 *   "version": 1,
 *   "encrypted": false,
 *   "created_at": "&lt;ISO-8601, e.g. 2027-01-01T09:30:00.123+07:00&gt;",
 *   "count": n,
 *   "wallets": [
 *     {"name": "...", "address": "&lt;64 lowercase hex&gt;", "pub_key_hex": "&lt;64 hex&gt;",
 *      "phrase": "&lt;24-word BIP39 phrase&gt;", "balance": &lt;long micro-XE or null&gt;}
 *   ]
 * }</pre>
 * {@code balance} is the value of {@code balances.get(address)} written verbatim (JSON null when
 * unknown). Export is streamed with Gson's {@link JsonWriter}, so 1000+ wallets never build a
 * giant in-memory string.
 *
 * <p>Encrypted (password != null):
 * <pre>{
 *   "format": "myxe-wallets",
 *   "version": 1,
 *   "encrypted": true,
 *   "created_at": "&lt;ISO-8601&gt;",
 *   "salt": "&lt;32 hex chars, 16 bytes&gt;",
 *   "iv": "&lt;24 hex chars, 12 bytes&gt;",
 *   "payload": "&lt;hex of AES-256-GCM(ciphertext||tag) over the plain document above&gt;"
 * }</pre>
 * The payload is exactly the plain document, encrypted with the same KDF/ cipher as the browser
 * vault (PBKDF2WithHmacSHA256, 600 000 iterations, 16-byte salt; AES-256-GCM, 12-byte IV,
 * ciphertext||16-byte tag — {@link VaultCrypto}).
 *
 * <h2>Import acceptance</h2>
 * <ol>
 *   <li>Our export document (plain, or encrypted when {@link ImportOptions#password} is given).</li>
 *   <li>Any JSON object with a {@code "wallets"} array (e.g. the ldn browser vault dump shape).</li>
 *   <li>A bare JSON array of wallet objects (the old app export / create-wallet.js wallets.json).</li>
 *   <li>A single wallet JSON object, in our item shape or the Node.js shape (field names below).</li>
 * </ol>
 * Per-wallet field names accepted (first non-empty wins): phrase — {@code phrase},
 * {@code recovery_phrase}, {@code mnemonic}, {@code seed_phrase}; address — {@code address},
 * {@code addr}; name — {@code name}, {@code label}; public key — {@code pub_key_hex},
 * {@code pub_key}, {@code public_key}, {@code public_key_hex}; plus {@code account},
 * {@code created_at}, {@code password}, {@code balance} and the vault fields
 * {@code salt}/{@code iv}/{@code encrypted_seed}/{@code iterations}/{@code encrypted_phrase}/
 * {@code phrase_iv} which are copied verbatim when all present.
 *
 * <h2>Per-wallet rules</h2>
 * <ul>
 *   <li>The phrase must be a valid 24-word BIP39 phrase (word list + checksum, {@link Bip39}).
 *       Address and public key are always RE-DERIVED (SLIP-0010 m/44'/22597'/account' + ed25519,
 *       address = sha256("xe/account/v1" || pubkey)) and the derived values win. If the file's
 *       address or public key disagrees, a note is appended to {@link ImportResult#errors} — a
 *       mismatched pair is never imported silently.</li>
 *   <li>Entries whose source object carries a complete vault field set keep those fields verbatim
 *       (byte-for-byte compatible with create-wallet.js output). Entries imported from our own
 *       export format (phrase-only items) are built without vault fields — exactly like
 *       {@link WalletEntry#fromJson} already tolerates — because per-wallet PBKDF2 (600 000
 *       iterations) would make importing hundreds of wallets unusably slow. Such entries are
 *       fully functional in-app: {@link WalletEntry#hasSeed()}, {@link WalletEntry#keyPair()},
 *       faucet and send only need seedHex/address.</li>
 *   <li>Every wallet gets a name: the file's name, or {@code "dompet-<itemNumber>"} when absent.</li>
 * </ul>
 *
 * <h2>Duplicate semantics (same derived address)</h2>
 * Duplicates are wallets whose address is already in {@code existing} or appeared earlier in the
 * same file (same address always means the same phrase, so this is the same wallet). They are
 * counted in {@link ImportSummary#duplicates} regardless of strategy and resolved as:
 * <ul>
 *   <li>{@link DuplicateStrategy#SKIP SKIP} — recorded in {@link ImportResult#skippedDuplicates},
 *       not imported.</li>
 *   <li>{@link DuplicateStrategy#OVERWRITE OVERWRITE} — put into {@link ImportResult#toReplace}
 *       (with the existing entry's {@code index}); the host replaces the existing entry, which
 *       effectively renames it (same address ⇒ same phrase). When the incoming item carries no
 *       vault fields (our own export format), the existing wallet's password/vault fields/
 *       created_at are preserved on the replacement so nothing is lost. When the same address
 *       occurs twice inside one file, the later item wins. Existing entries are never
 *       duplicated.</li>
 *   <li>{@link DuplicateStrategy#RENAME RENAME} — an address collision is the same wallet, so it
 *       is treated exactly like SKIP (recorded in skippedDuplicates). " (2)", " (3)"… suffixes
 *       are only appended to NAMES of <em>different</em> wallets (different address) that would
 *       collide with an existing wallet name or with an earlier imported name. SKIP and
 *       OVERWRITE keep names verbatim.</li>
 * </ul>
 *
 * <h2>onlyWithBalance</h2>
 * Export: a wallet is included only when {@code balances.get(address)} is non-null and &gt; 0
 * (zero or unknown balance excludes it). Import: an item is kept when the file's {@code balance}
 * is &gt; 0; otherwise {@link BalanceSource#balanceOf} is asked — &gt; 0 keeps it, &lt;= 0 drops it into
 * {@link ImportResult#skippedNoBalance}, and {@code null} (unknown) drops it with the note
 * "saldo tidak diketahui" in {@link ImportResult#errors}. The balance filter runs BEFORE duplicate
 * resolution, so duplicates are only counted among wallets that passed the filter.
 *
 * <h2>Errors</h2>
 * Fatal (throws): unreadable stream (IOException), not JSON at all, truncated JSON, a file
 * format that is none of the four accepted shapes, and encrypted documents (missing password, or
 * a wrong password / corrupted payload → {@code IllegalArgumentException("kata sandi salah atau
 * file rusak")}). Per-wallet problems (bad phrase, missing phrase, address mismatch, unknown
 * balance) never abort the import; they land in {@link ImportResult#errors} and the rest of the
 * file is still imported.
 *
 * <h2>Applying an ImportResult</h2>
 * The host appends {@code toAdd} and, for each {@code toReplace} entry, replaces the existing
 * wallet with the same address (its index is preserved), then persists — for example by building
 * the new list and calling {@code WalletStore.replaceAll}. Streams are never closed by this class;
 * the caller owns them.
 */
public final class Transfer {

    /** Envelope format identifier written by {@link #writeExport}. */
    public static final String FORMAT = "myxe-wallets";
    /** Envelope format version. */
    public static final int VERSION = 1;
    /** Minimum length of an export password (enforced by the option dialogs). */
    public static final int MIN_EXPORT_PASSWORD_LENGTH = 6;

    /** How to resolve wallets whose address already exists. */
    public enum DuplicateStrategy { SKIP, OVERWRITE, RENAME }

    /**
     * Live balance lookup for {@code onlyWithBalance} imports. Returns the balance in micro-XE
     * (may be negative only if the chain ever reports that; 0 means empty) or null when the
     * balance is unknown (offline, lookup failed, …).
     */
    public interface BalanceSource {
        Long balanceOf(String addressHex);
    }

    /** Export settings. {@code password == null} selects the plain (unencrypted) form. */
    public static final class ExportOptions {
        public boolean onlyWithBalance;
        public String password;

        public ExportOptions() {
        }

        public ExportOptions(boolean onlyWithBalance, String password) {
            this.onlyWithBalance = onlyWithBalance;
            this.password = password;
        }
    }

    /** Import settings. {@code password} is only used for encrypted documents. */
    public static final class ImportOptions {
        public boolean onlyWithBalance;
        public DuplicateStrategy duplicates;
        public String password;

        public ImportOptions() {
        }

        public ImportOptions(boolean onlyWithBalance, DuplicateStrategy duplicates, String password) {
            this.onlyWithBalance = onlyWithBalance;
            this.duplicates = duplicates;
            this.password = password;
        }
    }

    /** Counters describing an import file. See the class javadoc for each meaning. */
    public static final class ImportSummary {
        public int parsed;
        public int valid;
        public int duplicates;
        public int invalid;
        public boolean encrypted;

        public ImportSummary() {
        }

        public ImportSummary(int parsed, int valid, int duplicates, int invalid, boolean encrypted) {
            this.parsed = parsed;
            this.valid = valid;
            this.duplicates = duplicates;
            this.invalid = invalid;
            this.encrypted = encrypted;
        }
    }

    /**
     * Outcome of {@link #parseImport}. {@code toAdd} carries new wallets (indices start after the
     * last existing index, like WalletStore.createWallets); {@code toReplace} carries replacement
     * entries for wallets whose address already exists (each keeps the existing entry's index).
     * All lists are non-null; per-wallet problems are in {@code errors}.
     */
    public static final class ImportResult {
        public final List<WalletEntry> toAdd = new ArrayList<>();
        public final List<WalletEntry> toReplace = new ArrayList<>();
        public final List<String> skippedDuplicates = new ArrayList<>();
        public final List<String> skippedNoBalance = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
        public ImportSummary summary = new ImportSummary();

        /** Number of wallets the host should apply (toAdd + toReplace). */
        public int totalToApply() {
            return toAdd.size() + toReplace.size();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // export
    // ---------------------------------------------------------------------------------------------

    /**
     * Writes the wallets to the stream in the format documented at class level. Streams the plain
     * form directly with a JsonWriter (no giant in-memory strings; handles 1000+ wallets). The
     * encrypted form builds the inner document in memory (it must be encrypted as one blob) and
     * writes a compact envelope. The stream is flushed but NOT closed; the caller owns it.
     *
     * @param out      destination (e.g. a SAF ContentResolver output stream)
     * @param wallets  wallet list (null treated as empty)
     * @param balances address → micro-XE balance map (null treated as all-unknown)
     * @param opts     export options (null → defaults: all wallets, plain)
     */
    public void writeExport(OutputStream out, List<WalletEntry> wallets, Map<String, Long> balances,
                            ExportOptions opts) throws IOException {
        if (out == null) throw new IOException("output stream is null");
        List<WalletEntry> list = wallets == null ? Collections.<WalletEntry>emptyList() : wallets;
        Map<String, Long> bal = balances == null ? Collections.<String, Long>emptyMap() : balances;
        ExportOptions o = opts == null ? new ExportOptions() : opts;

        List<WalletEntry> selected = new ArrayList<>(list.size());
        for (WalletEntry w : list) {
            if (w == null || w.address == null) continue;
            if (o.onlyWithBalance) {
                Long b = bal.get(w.address);
                if (b == null || b <= 0) continue; // missing balance excludes the wallet
            }
            selected.add(w);
        }

        String createdAt = OffsetDateTime.now().toString();
        if (o.password == null) {
            JsonWriter w = new JsonWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
            w.setIndent("  ");
            writePlainDoc(w, selected, bal, createdAt);
            w.flush();
            out.write('\n');
        } else {
            ByteArrayOutputStream inner = new ByteArrayOutputStream(1024 + selected.size() * 512);
            JsonWriter iw = new JsonWriter(new OutputStreamWriter(inner, StandardCharsets.UTF_8));
            iw.setIndent("  ");
            writePlainDoc(iw, selected, bal, createdAt);
            iw.flush();
            byte[] salt = VaultCrypto.randomBytes(VaultCrypto.SALT_BYTES);
            byte[] iv = VaultCrypto.randomBytes(VaultCrypto.IV_BYTES);
            byte[] key = VaultCrypto.deriveKey(o.password, salt);
            byte[] payload = VaultCrypto.encrypt(key, iv, inner.toByteArray());
            JsonWriter w = new JsonWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
            w.beginObject();
            w.name("format").value(FORMAT);
            w.name("version").value(VERSION);
            w.name("encrypted").value(true);
            w.name("created_at").value(createdAt);
            w.name("salt").value(Hex.encode(salt));
            w.name("iv").value(Hex.encode(iv));
            w.name("payload").value(Hex.encode(payload));
            w.endObject();
            w.flush();
            out.write('\n');
        }
    }

    private static void writePlainDoc(JsonWriter w, List<WalletEntry> wallets, Map<String, Long> balances,
                                      String createdAt) throws IOException {
        w.beginObject();
        w.name("format").value(FORMAT);
        w.name("version").value(VERSION);
        w.name("encrypted").value(false);
        w.name("created_at").value(createdAt);
        w.name("count").value(wallets.size());
        w.name("wallets").beginArray();
        for (WalletEntry e : wallets) {
            w.beginObject();
            w.name("name").value(e.name == null ? "" : e.name);
            w.name("address").value(e.address == null ? "" : e.address);
            w.name("pub_key_hex").value(e.publicKey == null ? "" : e.publicKey);
            w.name("phrase").value(e.recoveryPhrase == null ? "" : e.recoveryPhrase);
            w.name("balance").value(balances.get(e.address)); // null-safe: value(Number) writes null
            w.endObject();
        }
        w.endArray();
        w.endObject();
    }

    // ---------------------------------------------------------------------------------------------
    // import
    // ---------------------------------------------------------------------------------------------

    /**
     * Parses an import stream (our export, a {"wallets":[…]} document, a bare array, or a single
     * wallet object — including files produced by the original Node.js create-wallet.js tool).
     * Never touches the store: the host applies {@code toAdd}/{@code toReplace} itself. The
     * stream is read fully but NOT closed; the caller owns it.
     *
     * @param in        source (e.g. a SAF ContentResolver input stream)
     * @param opts      import options (null → defaults: all wallets, SKIP, no password)
     * @param balances  live balance source for {@code onlyWithBalance} (null → unknown)
     * @param existing  current wallets, used for duplicate detection and index assignment
     */
    public ImportResult parseImport(InputStream in, ImportOptions opts, BalanceSource balances,
                                    List<WalletEntry> existing) throws IOException {
        if (in == null) throw new IOException("input stream is null");
        String raw = readAll(in);
        ImportOptions o = opts == null ? new ImportOptions() : opts;
        List<WalletEntry> exist = existing == null ? Collections.<WalletEntry>emptyList() : existing;
        return parseDoc(raw, o, balances, exist);
    }

    /**
     * Cheap pre-parse for the import UI: detects encryption and counts wallets WITHOUT a
     * password. For an encrypted document every count is 0 and only {@code encrypted} is set
     * (the dialog then asks for the password and {@link #parseImport} does the real work).
     * Duplicates are counted only within the file.
     */
    public static ImportSummary probe(InputStream in) throws IOException {
        return probe(in, null);
    }

    /**
     * Like {@link #probe(InputStream)} but also counts duplicates against the given existing
     * wallets, so the preview can say how many of the file's wallets are already present.
     */
    public static ImportSummary probe(InputStream in, List<WalletEntry> existing) throws IOException {
        if (in == null) throw new IOException("input stream is null");
        String raw = readAll(in);
        if (raw.trim().isEmpty()) throw new IllegalArgumentException("File kosong: tidak ada data JSON");
        JsonElement root = parseJson(raw, "File bukan JSON yang valid");
        if (root.isJsonObject() && boolOf(root.getAsJsonObject().get("encrypted"))) {
            return new ImportSummary(0, 0, 0, 0, true);
        }
        List<WalletEntry> exist = existing == null ? Collections.<WalletEntry>emptyList() : existing;
        return parseDoc(raw, new ImportOptions(false, DuplicateStrategy.SKIP, null), null, exist).summary;
    }

    // ---- document parsing ----

    private static ImportResult parseDoc(String raw, ImportOptions opts, BalanceSource balances,
                                          List<WalletEntry> existing) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) throw new IllegalArgumentException("File kosong: tidak ada data JSON");
        JsonElement root = parseJson(text, "File bukan JSON yang valid");
        boolean encrypted = false;
        if (root.isJsonObject() && boolOf(root.getAsJsonObject().get("encrypted"))) {
            encrypted = true;
            root = decryptDoc(root.getAsJsonObject(), opts);
        }

        JsonArray items;
        if (root.isJsonArray()) {
            items = root.getAsJsonArray();
        } else if (root.isJsonObject()) {
            JsonObject o = root.getAsJsonObject();
            JsonElement wallets = o.get("wallets");
            if (wallets != null && wallets.isJsonArray()) {
                items = wallets.getAsJsonArray();
            } else if (isWalletItem(o)) {
                items = new JsonArray();
                items.add(o);
            } else {
                throw new IllegalArgumentException(
                        "Format file tidak dikenali: harus berupa array dompet, objek dengan array \"wallets\", atau satu objek dompet");
            }
        } else {
            throw new IllegalArgumentException(
                    "Format file tidak dikenali: harus berupa array dompet, objek dengan array \"wallets\", atau satu objek dompet");
        }

        DuplicateStrategy strategy = opts.duplicates == null ? DuplicateStrategy.SKIP : opts.duplicates;

        ImportResult result = new ImportResult();
        result.summary.encrypted = encrypted;

        Map<String, Integer> existingPos = new HashMap<>();
        Set<String> usedNames = new HashSet<>();
        int nextIndex = 0;
        for (int i = 0; i < existing.size(); i++) {
            WalletEntry w = existing.get(i);
            if (w == null || w.address == null) continue;
            if (!existingPos.containsKey(w.address)) existingPos.put(w.address, i);
            if (w.name != null && !w.name.isEmpty()) usedNames.add(w.name);
            if (w.index >= nextIndex) nextIndex = w.index + 1;
        }
        if (nextIndex < existing.size()) nextIndex = existing.size();

        Map<String, Integer> toAddPos = new HashMap<>();   // address → position in toAdd
        Map<String, Integer> toReplacePos = new HashMap<>(); // address → position in toReplace

        for (int i = 0; i < items.size(); i++) {
            int ordinal = i + 1;
            JsonElement el = items.get(i);
            result.summary.parsed++;
            if (el == null || !el.isJsonObject()) {
                result.summary.invalid++;
                result.errors.add("dompet #" + ordinal + ": item bukan objek dompet");
                continue;
            }
            WalletEntry e;
            try {
                e = buildEntry(el.getAsJsonObject(), ordinal, result.errors);
            } catch (RuntimeException ex) {
                result.summary.invalid++;
                result.errors.add("dompet #" + ordinal + ": " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                continue;
            }
            result.summary.valid++;

            if (opts.onlyWithBalance && !passesBalanceFilter(el.getAsJsonObject(), e, balances, result)) {
                continue;
            }

            Integer existingIdx = existingPos.get(e.address);
            if (existingIdx != null) {
                result.summary.duplicates++;
                if (strategy == DuplicateStrategy.OVERWRITE) {
                    WalletEntry old = existing.get(existingIdx);
                    e.index = old.index;
                    if (e.salt == null) {
                        // Incoming item came from our phrase-only format: keep the existing
                        // wallet's vault data (same address ⇒ same phrase) so OVERWRITE stays a
                        // pure rename instead of losing the encrypted backup fields.
                        e.password = old.password;
                        e.salt = old.salt;
                        e.iv = old.iv;
                        e.encryptedSeed = old.encryptedSeed;
                        e.encryptedPhrase = old.encryptedPhrase;
                        e.phraseIv = old.phraseIv;
                        e.iterations = old.iterations;
                        e.createdAt = old.createdAt;
                    }
                    Integer prior = toReplacePos.get(e.address);
                    if (prior != null) result.toReplace.set(prior.intValue(), e);
                    else {
                        toReplacePos.put(e.address, result.toReplace.size());
                        result.toReplace.add(e);
                    }
                } else {
                    result.skippedDuplicates.add(display(e));
                }
                continue;
            }
            Integer priorAdd = toAddPos.get(e.address);
            if (priorAdd != null) {
                result.summary.duplicates++;
                if (strategy == DuplicateStrategy.OVERWRITE) {
                    e.index = result.toAdd.get(priorAdd.intValue()).index; // later item wins, keep slot
                    result.toAdd.set(priorAdd.intValue(), e);
                } else {
                    result.skippedDuplicates.add(display(e));
                }
                continue;
            }

            if (strategy == DuplicateStrategy.RENAME && usedNames.contains(e.name)) {
                String base = e.name;
                String candidate = base;
                for (int n = 2; usedNames.contains(candidate); n++) candidate = base + " (" + n + ")";
                e.name = candidate;
            }
            usedNames.add(e.name);
            e.index = nextIndex++;
            toAddPos.put(e.address, result.toAdd.size());
            result.toAdd.add(e);
        }
        return result;
    }

    /** Balance filter step; records the outcome and returns false when the wallet is excluded. */
    private static boolean passesBalanceFilter(JsonObject item, WalletEntry e, BalanceSource balances,
                                               ImportResult result) {
        Long fileBalance = fileBalance(item);
        if (fileBalance != null && fileBalance > 0) return true;
        Long fetched = null;
        if (balances != null) {
            try {
                fetched = balances.balanceOf(e.address);
            } catch (RuntimeException ignored) {
                fetched = null; // a failing lookup must never abort the import
            }
        }
        if (fetched == null) {
            result.skippedNoBalance.add(display(e));
            result.errors.add(display(e) + ": saldo tidak diketahui");
            return false;
        }
        if (fetched > 0) return true;
        result.skippedNoBalance.add(display(e));
        return false;
    }

    /**
     * Builds a wallet from one item: validates the phrase, re-derives address/public key
     * (derived values win, mismatch notes appended to {@code errors}), copies the file's vault
     * fields when complete, and defaults the name to "dompet-&lt;ordinal&gt;".
     */
    private static WalletEntry buildEntry(JsonObject item, int ordinal, List<String> errors) {
        String phrase = firstNonEmpty(str(item, "recovery_phrase"), str(item, "phrase"),
                str(item, "mnemonic"), str(item, "seed_phrase"));
        if (phrase == null) throw new IllegalArgumentException("recovery phrase tidak ditemukan");
        String problem = Bip39.validate(phrase);
        if (problem != null) throw new IllegalArgumentException("frase tidak valid: " + problem);

        int account = intOr(item, "account", 0);
        if (account < 0) throw new IllegalArgumentException("account tidak valid: " + account);

        String normalized = String.join(" ", Bip39.words(phrase));
        byte[] seed = Slip10.seedFromPhrase(normalized, "", account);
        Ed25519KeyPair kp = Ed25519KeyPair.fromSeed(seed);

        WalletEntry e = new WalletEntry();
        e.account = account;
        e.recoveryPhrase = normalized;
        e.seedHex = Hex.encode(seed);
        e.address = kp.addressHex;
        e.publicKey = kp.pubKeyHex;
        e.pubKey = kp.pubKeyHex;
        e.createdAt = longOr(item, "created_at", 0L);
        if (e.createdAt <= 0) e.createdAt = System.currentTimeMillis();

        String name = firstNonEmpty(str(item, "name"), str(item, "label"));
        e.name = name == null ? "dompet-" + ordinal : name;

        String password = firstNonEmpty(str(item, "password"), str(item, "passphrase"));
        e.password = password == null ? WalletEntry.generatePassword() : password;

        String salt = firstNonEmpty(str(item, "salt"));
        String iv = firstNonEmpty(str(item, "iv"));
        String encryptedSeed = firstNonEmpty(str(item, "encrypted_seed"));
        String encryptedPhrase = firstNonEmpty(str(item, "encrypted_phrase"));
        String phraseIv = firstNonEmpty(str(item, "phrase_iv"), str(item, "phraseIv"));
        if (salt != null && iv != null && encryptedSeed != null && encryptedPhrase != null && phraseIv != null) {
            e.salt = salt;
            e.iv = iv;
            e.encryptedSeed = encryptedSeed;
            e.encryptedPhrase = encryptedPhrase;
            e.phraseIv = phraseIv;
            e.iterations = intOr(item, "iterations", VaultCrypto.PBKDF2_ITERATIONS);
        } else {
            e.iterations = VaultCrypto.PBKDF2_ITERATIONS;
        }

        String fileAddress = firstNonEmpty(str(item, "address"), str(item, "addr"));
        if (fileAddress != null) {
            String normalizedAddress = Hex.normalizeAddress(fileAddress);
            if (!normalizedAddress.equals(e.address)) {
                errors.add("dompet #" + ordinal + " (" + e.name + "): address pada file ("
                        + WalletEntry.shortHex(normalizedAddress, 8, 6) + ") tidak cocok dengan turunan frase ("
                        + e.shortAddress() + ") — memakai address turunan");
            }
        }
        String filePubKey = firstNonEmpty(str(item, "pub_key_hex"), str(item, "pub_key"),
                str(item, "public_key"), str(item, "public_key_hex"));
        if (filePubKey != null) {
            String normalizedPubKey = filePubKey.trim().toLowerCase(java.util.Locale.ROOT);
            if (!normalizedPubKey.equals(e.publicKey)) {
                errors.add("dompet #" + ordinal + " (" + e.name
                        + "): public key pada file tidak cocok dengan turunan frase — memakai public key turunan");
            }
        }
        return e;
    }

    /** Decrypts an encrypted envelope with the given options; fatal on wrong password/corruption. */
    private static JsonElement decryptDoc(JsonObject envelope, ImportOptions opts) {
        if (opts.password == null || opts.password.isEmpty()) {
            throw new IllegalArgumentException("file terenkripsi: kata sandi diperlukan");
        }
        String saltHex = firstNonEmpty(str(envelope, "salt"));
        String ivHex = firstNonEmpty(str(envelope, "iv"));
        String payloadHex = firstNonEmpty(str(envelope, "payload"));
        if (saltHex == null || ivHex == null || payloadHex == null) {
            throw new IllegalArgumentException("file rusak: envelope terenkripsi tidak lengkap");
        }
        byte[] salt;
        byte[] iv;
        byte[] payload;
        try {
            salt = Hex.decode(saltHex.trim());
            iv = Hex.decode(ivHex.trim());
            payload = Hex.decode(payloadHex.trim());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("kata sandi salah atau file rusak");
        }
        if (salt.length != VaultCrypto.SALT_BYTES || iv.length != VaultCrypto.IV_BYTES
                || payload.length < VaultCrypto.TAG_BYTES) {
            throw new IllegalArgumentException("file rusak: envelope terenkripsi tidak valid");
        }
        byte[] plain;
        try {
            plain = VaultCrypto.decrypt(VaultCrypto.deriveKey(opts.password, salt), iv, payload);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("kata sandi salah atau file rusak");
        }
        return parseJson(new String(plain, StandardCharsets.UTF_8),
                "file rusak: isi terenkripsi bukan JSON yang valid");
    }

    /** True when the object carries any phrase-like field (single-wallet detection). */
    private static boolean isWalletItem(JsonObject o) {
        return firstNonEmpty(str(o, "recovery_phrase"), str(o, "phrase"), str(o, "mnemonic"),
                str(o, "seed_phrase")) != null;
    }

    // ---------------------------------------------------------------------------------------------
    // preview
    // ---------------------------------------------------------------------------------------------

    /**
     * Indonesian one-liner for import previews, e.g.
     * "Ditemukan 42 dompet · 5 duplikat · 2 tidak valid". Zero parts are omitted; an undecrypted
     * encrypted probe renders as a password prompt line.
     */
    public static String previewSummary(ImportSummary s) {
        if (s == null) return "";
        if (s.encrypted && s.parsed == 0) return "File terenkripsi — kata sandi diperlukan untuk melihat isi";
        if (s.parsed == 0) return "Tidak ada dompet dalam file";
        StringBuilder sb = new StringBuilder("Ditemukan ").append(s.parsed).append(" dompet");
        if (s.duplicates > 0) sb.append(" · ").append(s.duplicates).append(" duplikat");
        if (s.invalid > 0) sb.append(" · ").append(s.invalid).append(" tidak valid");
        return sb.toString();
    }

    // ---------------------------------------------------------------------------------------------
    // small helpers
    // ---------------------------------------------------------------------------------------------

    private static String display(WalletEntry e) {
        return e.name + " (" + e.shortAddress() + ")";
    }

    private static JsonElement parseJson(String text, String fatalMessage) {
        try {
            JsonElement el = JsonParser.parseString(text);
            if (el == null) throw new IllegalArgumentException(fatalMessage);
            return el;
        } catch (RuntimeException e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (reason.length() > 200) reason = reason.substring(0, 200) + "…";
            throw new IllegalArgumentException(fatalMessage + " (" + reason + ")", e);
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String str(JsonObject o, String key) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        return el.getAsString();
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v;
        }
        return null;
    }

    private static int intOr(JsonObject o, String key, int def) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return def;
        try {
            return el.getAsInt();
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static long longOr(JsonObject o, String key, long def) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return def;
        try {
            return el.getAsLong();
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static boolean boolOf(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return false;
        try {
            return el.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** File balance: JSON number, or numeric string; null when absent/null/unparseable. */
    private static Long fileBalance(JsonObject item) {
        JsonElement el = item.get("balance");
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (p.isNumber()) {
            try {
                return p.getAsLong();
            } catch (RuntimeException e) {
                return null;
            }
        }
        if (p.isString()) {
            String s = p.getAsString().trim();
            if (s.isEmpty()) return null;
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** Stateless; instantiate freely and reuse across threads. */
    public Transfer() {
    }
}
