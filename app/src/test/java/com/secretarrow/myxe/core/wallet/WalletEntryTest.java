package com.secretarrow.myxe.core.wallet;

import static org.junit.Assert.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.secretarrow.myxe.Vectors;
import com.secretarrow.myxe.core.crypto.Hex;
import com.secretarrow.myxe.core.crypto.Slip10;

import org.junit.Test;

import java.util.List;

public class WalletEntryTest {
    @Test public void createProducesVerifiedEntry() {
        WalletEntry e = WalletEntry.create(3, "wallet-4", null);
        assertEquals(3, e.index);
        assertEquals(24, e.password.length());
        assertEquals("wallet-4", e.name);
        assertEquals(64, e.address.length());
        assertEquals(e.publicKey, e.pubKey);
        assertEquals(600000, e.iterations);
        assertEquals(24, e.recoveryPhrase.split(" ").length);
        e.verify(); // throws on mismatch
        assertEquals(0, e.account);
    }

    @Test public void fromPhraseMatchesReferenceAddress() {
        JsonObject w2 = Vectors.get().getAsJsonObject("wallet2");
        WalletEntry e = WalletEntry.fromPhrase(0, "w", "password123", Vectors.get().get("phrase2").getAsString(), 0);
        assertEquals(w2.get("address").getAsString(), e.address);
        assertEquals(w2.get("seedHex").getAsString(), e.seedHex);
        assertEquals(w2.get("pubKeyHex").getAsString(), e.publicKey);
        e.verify();
        assertEquals(e.recoveryPhrase, e.decryptPhrase("password123"));
        assertEquals(e.seedHex, Hex.encode(e.decryptSeed("password123")));
    }

    @Test(expected = IllegalArgumentException.class)
    public void fromPhraseRejectsInvalidPhrase() {
        WalletEntry.fromPhrase(0, "w", null, "abandon ability", 0);
    }

    @Test public void jsonRoundTripKeepsNodeFieldNames() {
        WalletEntry e = WalletEntry.create(0, "wallet-1", "fixedpass");
        JsonObject json = e.toJson();
        for (String key : new String[]{"index", "name", "address", "public_key", "pub_key", "recovery_phrase", "seed_hex", "password",
                "created_at", "account", "salt", "iv", "encrypted_seed", "iterations", "encrypted_phrase", "phrase_iv"}) {
            assertTrue("missing " + key, json.has(key));
        }
        WalletEntry back = WalletEntry.fromJson(json);
        assertEquals(e.address, back.address);
        assertEquals(e.recoveryPhrase, back.recoveryPhrase);
        assertEquals(e.encryptedSeed, back.encryptedSeed);
        assertEquals(e.password, back.password);
        back.verify();
        String pretty = e.toJsonString();
        assertTrue(pretty.contains("\"recovery_phrase\""));
    }

    @Test public void fromJsonToleratesMissingVaultFieldsAndNormalizesHex() {
        String minimal = "{\"index\":2,\"name\":\"x\",\"address\":\"" + "AB" + "000000000000000000000000000000000000000000000000000000000000cd"
                + "\",\"seed_hex\":\"" + "AA" + "000000000000000000000000000000000000000000000000000000000000bb" + "\"}";
        WalletEntry e = WalletEntry.fromJson(JsonParser.parseString(minimal));
        assertEquals(2, e.index);
        assertTrue(e.address.startsWith("ab") && e.address.endsWith("cd"));
        assertTrue(e.hasSeed());
        assertFalse(e.recoveryPhrase != null);
        assertEquals(600000, e.iterations);
    }

    @Test(expected = IllegalArgumentException.class)
    public void fromJsonRejectsBadAddress() {
        WalletEntry.fromJson(JsonParser.parseString("{\"address\":\"1234\"}"));
    }

    @Test public void passwordGeneratorUsesAllPools() {
        for (int i = 0; i < 20; i++) {
            String p = WalletEntry.generatePassword();
            assertEquals(24, p.length());
            assertTrue(p.matches(".*[a-z].*") && p.matches(".*[A-Z].*") && p.matches(".*[0-9].*") && p.matches(".*[!@#%^&*()\\-_=+\\[\\]{};:,.?].*"));
        }
    }

    @Test public void shortHex() {
        String a = "737e1aa998fb6e586e915762addfeb231913df77b29334463eb22a09aad7be1a";
        assertEquals("737e1aa9…d7be1a", WalletEntry.shortHex(a, 8, 6));
        assertEquals("abc", WalletEntry.shortHex("abc", 8, 6));
    }

    @Test public void deterministicKeyPairFromEntry() {
        WalletEntry e = WalletEntry.create(0, "wallet-1", null);
        assertEquals(e.address, e.keyPair().addressHex);
        assertEquals(e.seedHex, Hex.encode(Slip10.seedFromPhrase(e.recoveryPhrase, "", 0)));
        List<String> words = com.secretarrow.myxe.core.crypto.Bip39.words(e.recoveryPhrase);
        assertEquals(24, words.size());
    }
}
