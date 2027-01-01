package com.secretarrow.myxe.core.wallet;

import static org.junit.Assert.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.secretarrow.myxe.core.crypto.Bip39;
import com.secretarrow.myxe.core.crypto.Ed25519KeyPair;
import com.secretarrow.myxe.core.crypto.Hex;
import com.secretarrow.myxe.core.crypto.Slip10;
import com.secretarrow.myxe.core.crypto.VaultCrypto;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class TransferTest {

    /** A wallet entry exactly as written by the original Node.js create-wallet.js (wallets.json #1). */
    private static final String JS_WALLET_JSON = "{\n"
            + "  \"index\": 0,\n"
            + "  \"name\": \"wallet-1\",\n"
            + "  \"address\": \"737e1aa998fb6e586e915762addfeb231913df77b29334463eb22a09aad7be1a\",\n"
            + "  \"public_key\": \"a5a92069c3312d85fa584ae2a6eaeb2d4fa1a76b5921491d182c49fb04ed2c43\",\n"
            + "  \"pub_key\": \"a5a92069c3312d85fa584ae2a6eaeb2d4fa1a76b5921491d182c49fb04ed2c43\",\n"
            + "  \"recovery_phrase\": \"truth dust same travel sister task unlock casual dress hungry artwork derive cause dentist stick grow penalty stay deposit pilot voice nose talent book\",\n"
            + "  \"seed_hex\": \"99a1ba7a9ab3f6a12c7e122018e72b87a63b50a173c79dc5d18c3b99e0966c9c\",\n"
            + "  \"password\": \"mor#p]T;,B0[AsiF(Fj3P*2h\",\n"
            + "  \"created_at\": 1798771118134,\n"
            + "  \"account\": 0,\n"
            + "  \"salt\": \"7rPRq9Xq/gImNoMsA7wi3g==\",\n"
            + "  \"iv\": \"0KGxh9s+zj52IwvW\",\n"
            + "  \"encrypted_seed\": \"znTF2Ky9PHbaZRD0Xrg9dl9HBc+l4SET0sXEZ52iLHPhYgDrS9KrszYe43dqb2bQ\",\n"
            + "  \"iterations\": 600000,\n"
            + "  \"encrypted_phrase\": \"a1W7cApcA2cqlvFJadq18WCkfe1HtcYoFtft2KD/U/3fYBtQAKRzKVLzmxFmq/hfXp0c9708kZI55awIrwiYheKYwStiYENH+QL+uYMXNc2wZjzdnax2aw64R9XofAp70H8RfTBIpXVf0ZxVVDFGVgnEZLIslzUMbAhwYVCBasFh86csTddw8X4mzFaKMDy1mu7rrML5VS/fK5f7Jo2ET7bFda/pXQg=\",\n"
            + "  \"phrase_iv\": \"+205A8AhfQjHVjRr\"\n"
            + "}";

    // ------------------------------------------------------------------ helpers

    /** Deterministic valid 24-word BIP39 phrase derived from a SHA-256 of the material. */
    private static String phraseFor(String material) throws Exception {
        byte[] entropy = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
        String phrase = Bip39.phraseFromEntropy(entropy);
        assertNull(Bip39.validate(phrase));
        return phrase;
    }

    /**
     * A full in-app wallet minus the vault fields (no PBKDF2): exactly what entries imported from
     * our own export format look like. hasSeed()/keyPair() work; only the ldn-vault backup
     * fields stay null.
     */
    private static WalletEntry cheapEntry(String phrase, String name, int index) {
        String normalized = String.join(" ", Bip39.words(phrase));
        byte[] seed = Slip10.seedFromPhrase(normalized, "", 0);
        Ed25519KeyPair kp = Ed25519KeyPair.fromSeed(seed);
        WalletEntry e = new WalletEntry();
        e.index = index;
        e.name = name;
        e.address = kp.addressHex;
        e.publicKey = kp.pubKeyHex;
        e.pubKey = kp.pubKeyHex;
        e.recoveryPhrase = normalized;
        e.seedHex = Hex.encode(seed);
        e.password = WalletEntry.generatePassword();
        e.createdAt = 1798771118134L;
        e.account = 0;
        return e;
    }

    private static byte[] exportPlain(List<WalletEntry> wallets, Map<String, Long> balances,
                                      boolean onlyWithBalance) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        new Transfer().writeExport(bos, wallets, balances, new Transfer.ExportOptions(onlyWithBalance, null));
        return bos.toByteArray();
    }

    private static Transfer.ImportResult parse(byte[] bytes, Transfer.ImportOptions opts,
                                               Transfer.BalanceSource source, List<WalletEntry> existing) throws IOException {
        return new Transfer().parseImport(new ByteArrayInputStream(bytes), opts, source, existing);
    }

    private static Transfer.ImportOptions opts(Transfer.DuplicateStrategy strategy, String password) {
        return new Transfer.ImportOptions(false, strategy, password);
    }

    private static final class CountingSource implements Transfer.BalanceSource {
        final Map<String, Long> balances = new HashMap<>();
        final List<String> queried = new ArrayList<>();

        @Override
        public Long balanceOf(String addressHex) {
            queried.add(addressHex);
            return balances.get(addressHex);
        }
    }

    // ------------------------------------------------------------------ export round-trips

    @Test public void roundTripPlainPreservesWalletsAndDocumentShape() throws Exception {
        WalletEntry a = cheapEntry(phraseFor("alpha"), "Alpha", 0);
        WalletEntry b = cheapEntry(phraseFor("beta"), "Beta", 1);
        WalletEntry c = cheapEntry(phraseFor("gamma"), "Gamma", 2);
        Map<String, Long> balances = new HashMap<>();
        balances.put(a.address, 5_000_000L);
        balances.put(b.address, 0L); // c: no entry -> null

        byte[] bytes = exportPlain(Arrays.asList(a, b, c), balances, false);
        JsonObject doc = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("myxe-wallets", doc.get("format").getAsString());
        assertEquals(1, doc.get("version").getAsInt());
        assertFalse(doc.get("encrypted").getAsBoolean());
        assertEquals(3, doc.get("count").getAsInt());
        assertTrue(doc.get("created_at").getAsString().length() >= 10);
        JsonArray items = doc.getAsJsonArray("wallets");
        assertEquals(3, items.size());
        JsonObject itemA = items.get(0).getAsJsonObject();
        assertEquals("Alpha", itemA.get("name").getAsString());
        assertEquals(a.address, itemA.get("address").getAsString());
        assertEquals(a.publicKey, itemA.get("pub_key_hex").getAsString());
        assertEquals(a.recoveryPhrase, itemA.get("phrase").getAsString());
        assertEquals(5_000_000L, itemA.get("balance").getAsLong());
        assertEquals(0L, items.get(1).getAsJsonObject().get("balance").getAsLong());
        assertTrue(items.get(2).getAsJsonObject().get("balance").isJsonNull());

        Transfer.ImportResult r = parse(bytes, null, null, null);
        assertEquals(3, r.summary.parsed);
        assertEquals(3, r.summary.valid);
        assertEquals(0, r.summary.duplicates);
        assertEquals(0, r.summary.invalid);
        assertFalse(r.summary.encrypted);
        assertTrue(r.errors.isEmpty());
        assertEquals(3, r.toAdd.size());
        assertTrue(r.toReplace.isEmpty());
        for (int i = 0; i < 3; i++) {
            WalletEntry in = r.toAdd.get(i);
            WalletEntry src = Arrays.asList(a, b, c).get(i);
            assertEquals(src.name, in.name);
            assertEquals(src.address, in.address);
            assertEquals(src.recoveryPhrase, in.recoveryPhrase);
            assertEquals(src.seedHex, in.seedHex);
            assertEquals(src.publicKey, in.publicKey);
            assertTrue(in.hasSeed());
            assertEquals(in.address, in.keyPair().addressHex);
            assertNotNull(in.password);
            assertEquals(24, in.password.length());
        }
    }

    @Test public void roundTripEncryptedWithCorrectPassword() throws Exception {
        WalletEntry a = cheapEntry(phraseFor("enc-a"), "EncA", 0);
        WalletEntry b = cheapEntry(phraseFor("enc-b"), "EncB", 1);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        new Transfer().writeExport(bos, Arrays.asList(a, b), Collections.<String, Long>emptyMap(),
                new Transfer.ExportOptions(false, "rahasia123"));

        JsonObject envelope = JsonParser.parseString(new String(bos.toByteArray(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("myxe-wallets", envelope.get("format").getAsString());
        assertEquals(1, envelope.get("version").getAsInt());
        assertTrue(envelope.get("encrypted").getAsBoolean());
        assertTrue(envelope.has("created_at"));
        assertEquals(2 * VaultCrypto.SALT_BYTES, envelope.get("salt").getAsString().length());
        assertEquals(2 * VaultCrypto.IV_BYTES, envelope.get("iv").getAsString().length());
        String payload = envelope.get("payload").getAsString();
        assertTrue(payload.length() > 0 && payload.length() % 2 == 0);
        assertFalse(envelope.has("wallets"));

        Transfer.ImportResult r = parse(bos.toByteArray(), opts(Transfer.DuplicateStrategy.SKIP, "rahasia123"), null, null);
        assertTrue(r.summary.encrypted);
        assertEquals(2, r.summary.parsed);
        assertEquals(2, r.summary.valid);
        assertEquals(2, r.toAdd.size());
        assertEquals(a.address, r.toAdd.get(0).address);
        assertEquals(b.recoveryPhrase, r.toAdd.get(1).recoveryPhrase);

        // probe reports encryption without needing the password
        Transfer.ImportSummary s = Transfer.probe(new ByteArrayInputStream(bos.toByteArray()));
        assertTrue(s.encrypted);
        assertEquals(0, s.parsed);
        assertTrue(Transfer.previewSummary(s).contains("kata sandi"));
    }

    @Test public void wrongPasswordThrowsWithIndonesianMessage() throws Exception {
        WalletEntry a = cheapEntry(phraseFor("wp"), "Wp", 0);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        new Transfer().writeExport(bos, Collections.singletonList(a), Collections.<String, Long>emptyMap(),
                new Transfer.ExportOptions(false, "rahasia123"));
        try {
            parse(bos.toByteArray(), opts(Transfer.DuplicateStrategy.SKIP, "salah-banget"), null, null);
            fail("wrong password must throw");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("kata sandi"));
        }
        try {
            parse(bos.toByteArray(), opts(Transfer.DuplicateStrategy.SKIP, null), null, null);
            fail("missing password must throw");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("kata sandi"));
        }
    }

    @Test public void onlyWithBalanceExportExcludesZeroAndMissingBalances() throws Exception {
        WalletEntry a = cheapEntry(phraseFor("bal-a"), "BalA", 0);
        WalletEntry b = cheapEntry(phraseFor("bal-b"), "BalB", 1);
        WalletEntry c = cheapEntry(phraseFor("bal-c"), "BalC", 2);
        Map<String, Long> balances = new HashMap<>();
        balances.put(a.address, 700L);
        balances.put(b.address, 0L); // c: missing

        byte[] bytes = exportPlain(Arrays.asList(a, b, c), balances, true);
        JsonObject doc = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, doc.get("count").getAsInt());
        JsonArray items = doc.getAsJsonArray("wallets");
        assertEquals(1, items.size());
        assertEquals(a.address, items.get(0).getAsJsonObject().get("address").getAsString());
        assertEquals(700L, items.get(0).getAsJsonObject().get("balance").getAsLong());

        Transfer.ImportResult r = parse(bytes, null, null, null);
        assertEquals(1, r.toAdd.size());
        assertEquals(a.address, r.toAdd.get(0).address);
    }

    // ------------------------------------------------------------------ import shapes

    @Test public void importsBareArrayAndFieldVariants() throws Exception {
        String pa = phraseFor("bare-x");
        String pb = phraseFor("bare-y");
        WalletEntry x = cheapEntry(pa, "Xray", 0);
        WalletEntry y = cheapEntry(pb, "Var", 1);
        String json = "["
                + "{\"name\":\"Xray\",\"address\":\"" + x.address + "\",\"pub_key_hex\":\"" + x.publicKey + "\",\"phrase\":\"" + pa + "\"},"
                + "{\"label\":\"Var\",\"mnemonic\":\"" + pb + "\",\"balance\": 7}"
                + "]";
        Transfer.ImportResult r = parse(json.getBytes(StandardCharsets.UTF_8), null, null, null);
        assertEquals(2, r.summary.parsed);
        assertEquals(2, r.summary.valid);
        assertTrue(r.errors.isEmpty());
        assertEquals(2, r.toAdd.size());
        assertEquals(x.address, r.toAdd.get(0).address);
        assertEquals(x.publicKey, r.toAdd.get(0).publicKey);
        assertEquals("Var", r.toAdd.get(1).name);
        assertEquals(y.address, r.toAdd.get(1).address);
        assertEquals(y.seedHex, r.toAdd.get(1).seedHex);
    }

    @Test public void importsSingleJsToolWalletFile() throws Exception {
        Transfer.ImportResult r = parse(JS_WALLET_JSON.getBytes(StandardCharsets.UTF_8), null, null, null);
        assertEquals(1, r.summary.parsed);
        assertEquals(1, r.summary.valid);
        assertTrue(r.errors.isEmpty()); // file address/pub key match the phrase derivation
        assertEquals(1, r.toAdd.size());
        WalletEntry e = r.toAdd.get(0);
        assertEquals("wallet-1", e.name);
        assertEquals("737e1aa998fb6e586e915762addfeb231913df77b29334463eb22a09aad7be1a", e.address);
        assertEquals("a5a92069c3312d85fa584ae2a6eaeb2d4fa1a76b5921491d182c49fb04ed2c43", e.publicKey);
        assertEquals("truth dust same travel sister task unlock casual dress hungry artwork derive cause dentist stick grow penalty stay deposit pilot voice nose talent book", e.recoveryPhrase);
        assertEquals("99a1ba7a9ab3f6a12c7e122018e72b87a63b50a173c79dc5d18c3b99e0966c9c", e.seedHex);
        assertEquals("mor#p]T;,B0[AsiF(Fj3P*2h", e.password);
        assertEquals(1798771118134L, e.createdAt);
        assertEquals(0, e.account);
        assertEquals(0, e.index);
        // vault fields copied verbatim from the file
        assertEquals("7rPRq9Xq/gImNoMsA7wi3g==", e.salt);
        assertEquals("0KGxh9s+zj52IwvW", e.iv);
        assertEquals("znTF2Ky9PHbaZRD0Xrg9dl9HBc+l4SET0sXEZ52iLHPhYgDrS9KrszYe43dqb2bQ", e.encryptedSeed);
        assertEquals("a1W7cApcA2cqlvFJadq18WCkfe1HtcYoFtft2KD/U/3fYBtQAKRzKVLzmxFmq/hfXp0c9708kZI55awIrwiYheKYwStiYENH+QL+uYMXNc2wZjzdnax2aw64R9XofAp70H8RfTBIpXVf0ZxVVDFGVgnEZLIslzUMbAhwYVCBasFh86csTddw8X4mzFaKMDy1mu7rrML5VS/fK5f7Jo2ET7bFda/pXQg=", e.encryptedPhrase);
        assertEquals("+205A8AhfQjHVjRr", e.phraseIv);
        assertEquals(600000, e.iterations);
        e.verify(); // full browser-vault round-trip: byte-for-byte compatible with create-wallet.js
    }

    @Test public void addressMismatchKeepsDerivedValuesAndAddsNotes() throws Exception {
        String phrase = phraseFor("mismatch");
        WalletEntry derived = cheapEntry(phrase, "mismatch", 0);
        String json = "{\"wallets\":[{"
                + "\"name\":\"mismatch\","
                + "\"address\":\"" + "f".repeat(64) + "\","
                + "\"pub_key_hex\":\"" + "0".repeat(64) + "\","
                + "\"phrase\":\"" + phrase + "\"}]}";
        Transfer.ImportResult r = parse(json.getBytes(StandardCharsets.UTF_8), null, null, null);
        assertEquals(1, r.summary.valid); // still a valid wallet, just a wrong label in the file
        assertEquals(1, r.toAdd.size());
        assertEquals(derived.address, r.toAdd.get(0).address); // derived wins
        assertEquals(derived.publicKey, r.toAdd.get(0).publicKey);
        assertEquals(2, r.errors.size());
        assertTrue(r.errors.get(0), r.errors.get(0).contains("tidak cocok") && r.errors.get(0).contains("address"));
        assertTrue(r.errors.get(1), r.errors.get(1).contains("tidak cocok") && r.errors.get(1).contains("public key"));
    }

    // ------------------------------------------------------------------ duplicates

    @Test public void duplicateStrategiesSkipOverwriteRename() throws Exception {
        String phraseA = phraseFor("dup-a");
        String phraseB = phraseFor("dup-b");
        // a full in-app wallet (with vault fields), as created by the app itself
        WalletEntry existingA = WalletEntry.fromPhrase(0, "DompetLama", "password123", phraseA, 0);
        List<WalletEntry> existing = Collections.singletonList(existingA);
        byte[] file = exportPlain(Arrays.asList(
                cheapEntry(phraseA, "DompetBaru", 0),   // same address as existing
                cheapEntry(phraseB, "DompetLama", 1)),   // same NAME, different address
                Collections.<String, Long>emptyMap(), false);

        // SKIP: duplicate skipped, name of the new wallet kept verbatim
        Transfer.ImportResult skip = parse(file, opts(Transfer.DuplicateStrategy.SKIP, null), null, existing);
        assertEquals(2, skip.summary.parsed);
        assertEquals(1, skip.summary.duplicates);
        assertEquals(1, skip.toAdd.size());
        assertTrue(skip.toReplace.isEmpty());
        assertEquals(1, skip.skippedDuplicates.size());
        assertTrue(skip.skippedDuplicates.get(0).contains("DompetBaru"));
        assertEquals("DompetLama", skip.toAdd.get(0).name);

        // OVERWRITE: existing entry replaced (rename in store) with vault data preserved
        Transfer.ImportResult overwrite = parse(file, opts(Transfer.DuplicateStrategy.OVERWRITE, null), null, existing);
        assertEquals(1, overwrite.summary.duplicates);
        assertEquals(1, overwrite.toReplace.size());
        assertTrue(overwrite.skippedDuplicates.isEmpty());
        WalletEntry replacement = overwrite.toReplace.get(0);
        assertEquals(existingA.address, replacement.address);
        assertEquals("DompetBaru", replacement.name);
        assertEquals(existingA.index, replacement.index);
        assertEquals(existingA.password, replacement.password);        // vault data kept intact:
        assertEquals(existingA.salt, replacement.salt);                // OVERWRITE on a phrase-only
        assertEquals(existingA.iv, replacement.iv);                    // item is a pure rename
        assertEquals(existingA.encryptedSeed, replacement.encryptedSeed);
        assertEquals(existingA.encryptedPhrase, replacement.encryptedPhrase);
        assertEquals(existingA.phraseIv, replacement.phraseIv);
        assertEquals(existingA.iterations, replacement.iterations);
        replacement.verify();
        assertEquals(1, overwrite.toAdd.size());
        assertEquals("DompetLama", overwrite.toAdd.get(0).name);

        // RENAME: address collision behaves like SKIP; NAME collision between different wallets is suffixed
        Transfer.ImportResult rename = parse(file, opts(Transfer.DuplicateStrategy.RENAME, null), null, existing);
        assertEquals(1, rename.summary.duplicates);
        assertEquals(1, rename.toAdd.size());
        assertTrue(rename.toReplace.isEmpty());
        assertEquals(1, rename.skippedDuplicates.size());
        assertEquals("DompetLama (2)", rename.toAdd.get(0).name);
    }

    @Test public void withinFileDuplicateResolvedByStrategy() throws Exception {
        String phrase = phraseFor("dup-in-file");
        byte[] file = exportPlain(Arrays.asList(
                cheapEntry(phrase, "B-first", 0),
                cheapEntry(phrase, "B-second", 1)), Collections.<String, Long>emptyMap(), false);

        Transfer.ImportResult skip = parse(file, opts(Transfer.DuplicateStrategy.SKIP, null), null, null);
        assertEquals(1, skip.toAdd.size());
        assertEquals(1, skip.summary.duplicates);
        assertEquals(1, skip.skippedDuplicates.size());

        // OVERWRITE within one file: the later item wins the slot
        Transfer.ImportResult overwrite = parse(file, opts(Transfer.DuplicateStrategy.OVERWRITE, null), null, null);
        assertEquals(1, overwrite.toAdd.size());
        assertEquals("B-second", overwrite.toAdd.get(0).name);
        assertEquals(1, overwrite.summary.duplicates);
    }

    // ------------------------------------------------------------------ only-with-balance import

    @Test public void onlyWithBalanceImportUsesFileThenSourceBalances() throws Exception {
        WalletEntry a = cheapEntry(phraseFor("fb-a"), "FbA", 0);
        WalletEntry b = cheapEntry(phraseFor("fb-b"), "FbB", 1);
        WalletEntry c = cheapEntry(phraseFor("fb-c"), "FbC", 2);
        WalletEntry d = cheapEntry(phraseFor("fb-d"), "FbD", 3);
        Map<String, Long> fileBalances = new HashMap<>();
        fileBalances.put(a.address, 100L);  // file says > 0 -> keep without asking
        fileBalances.put(b.address, 0L);     // file says 0 -> ask source (50) -> keep
        fileBalances.put(c.address, 0L);     // file says 0 -> ask source (unknown) -> exclude with note
        // d: file has no balance -> ask source (0) -> exclude
        byte[] file = exportPlain(Arrays.asList(a, b, c, d), fileBalances, false);

        CountingSource source = new CountingSource();
        source.balances.put(b.address, 50L);
        source.balances.put(d.address, 0L);
        // c not in source -> null (unknown)

        Transfer.ImportResult r = parse(file, new Transfer.ImportOptions(true, Transfer.DuplicateStrategy.SKIP, null), source, null);
        assertEquals(2, r.toAdd.size());
        assertEquals(a.address, r.toAdd.get(0).address);
        assertEquals(b.address, r.toAdd.get(1).address);
        assertEquals(2, r.skippedNoBalance.size());
        assertEquals(1, r.errors.size());
        assertTrue(r.errors.get(0), r.errors.get(0).contains("saldo tidak diketahui"));
        // the file balance of a already decided: the source is never asked for it
        assertEquals(3, source.queried.size());
        assertFalse(source.queried.contains(a.address));
        assertTrue(source.queried.containsAll(Arrays.asList(b.address, c.address, d.address)));
    }

    // ------------------------------------------------------------------ error handling

    @Test public void malformedJsonIsFatal() throws Exception {
        try {
            parse("{ \"wallets\": [ { \"name\":".getBytes(StandardCharsets.UTF_8), null, null, null);
            fail("truncated JSON must throw");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("JSON"));
        }
        try {
            parse("".getBytes(StandardCharsets.UTF_8), null, null, null);
            fail("empty file must throw");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }
        try {
            parse("{\"foo\": 1}".getBytes(StandardCharsets.UTF_8), null, null, null);
            fail("unknown shape must throw");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Format file tidak dikenali"));
        }
    }

    @Test public void nonObjectItemsArePerWalletErrorsNotFatal() throws Exception {
        Transfer.ImportResult r = parse("[1,2,3]".getBytes(StandardCharsets.UTF_8), null, null, null);
        assertEquals(3, r.summary.parsed);
        assertEquals(3, r.summary.invalid);
        assertEquals(0, r.toAdd.size());
        assertEquals(3, r.errors.size());
    }

    // ------------------------------------------------------------------ scale

    @Test public void thousandWalletExportImportSmoke() throws Exception {
        List<WalletEntry> wallets = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            wallets.add(cheapEntry(phraseFor("smoke-" + i), "smoke-" + i, i));
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        new Transfer().writeExport(bos, wallets, Collections.<String, Long>emptyMap(), new Transfer.ExportOptions(false, null));
        assertTrue(bos.size() > 100_000);

        Transfer.ImportResult r = new Transfer().parseImport(
                new ByteArrayInputStream(bos.toByteArray()), null, null, null);
        assertEquals(1000, r.summary.parsed);
        assertEquals(1000, r.summary.valid);
        assertEquals(0, r.summary.duplicates);
        assertEquals(0, r.summary.invalid);
        assertEquals(1000, r.toAdd.size());
        assertTrue(r.errors.isEmpty());
        assertEquals("smoke-500", r.toAdd.get(500).name);
        assertEquals(wallets.get(500).address, r.toAdd.get(500).address);
        assertEquals(wallets.get(500).recoveryPhrase, r.toAdd.get(500).recoveryPhrase);
    }

    // ------------------------------------------------------------------ preview / probe

    @Test public void previewSummaryFormatsIndonesianOneLiner() {
        assertEquals("Ditemukan 42 dompet · 5 duplikat · 2 tidak valid",
                Transfer.previewSummary(new Transfer.ImportSummary(42, 40, 5, 2, false)));
        assertEquals("Ditemukan 7 dompet",
                Transfer.previewSummary(new Transfer.ImportSummary(7, 7, 0, 0, false)));
        assertEquals("Ditemukan 9 dompet · 1 tidak valid",
                Transfer.previewSummary(new Transfer.ImportSummary(9, 8, 0, 1, false)));
        assertEquals("Tidak ada dompet dalam file",
                Transfer.previewSummary(new Transfer.ImportSummary(0, 0, 0, 0, false)));
        assertTrue(Transfer.previewSummary(new Transfer.ImportSummary(0, 0, 0, 0, true))
                .contains("File terenkripsi"));
    }

    @Test public void probeCountsPlainFilesAndDuplicates() throws Exception {
        String pa = phraseFor("probe-a");
        String pb = phraseFor("probe-b");
        WalletEntry a = cheapEntry(pa, "A", 0);
        WalletEntry b = cheapEntry(pb, "B", 1);
        String file = "{\"wallets\":["
                + itemJson(a) + ","
                + "{\"name\":\"bad\",\"phrase\":\"bukan frase\"},"
                + itemJson(b) + "]}";

        Transfer.ImportSummary s = Transfer.probe(new ByteArrayInputStream(file.getBytes(StandardCharsets.UTF_8)));
        assertEquals(3, s.parsed);
        assertEquals(2, s.valid);
        assertEquals(1, s.invalid);
        assertFalse(s.encrypted);

        Transfer.ImportSummary s2 = Transfer.probe(
                new ByteArrayInputStream(file.getBytes(StandardCharsets.UTF_8)), Collections.singletonList(a));
        assertEquals(1, s2.duplicates); // 'a' is already present
        assertEquals(3, s2.parsed);
    }

    private static String itemJson(WalletEntry e) {
        return "{\"name\":\"" + e.name + "\",\"address\":\"" + e.address
                + "\",\"pub_key_hex\":\"" + e.publicKey + "\",\"phrase\":\"" + e.recoveryPhrase + "\"}";
    }
}
