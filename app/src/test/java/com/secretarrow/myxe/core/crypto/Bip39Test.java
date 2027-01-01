package com.secretarrow.myxe.core.crypto;

import static org.junit.Assert.*;

import com.google.gson.JsonObject;
import com.secretarrow.myxe.Vectors;

import org.junit.Test;

import java.util.Arrays;

public class Bip39Test {
    private static final JsonObject V = Vectors.get();

    @Test public void wordlistHas2048Words() {
        assertEquals(2048, Wordlist.size());
        assertEquals("abandon", Wordlist.get(0));
        assertEquals("zoo", Wordlist.get(2047));
        assertEquals(2047, Wordlist.indexOf("zoo"));
        assertEquals(-1, Wordlist.indexOf("notaword"));
    }

    @Test public void phraseFromEntropyMatchesReference() {
        byte[] ent = new byte[32];
        Arrays.fill(ent, (byte) 0x7f);
        assertEquals(V.get("phrase7f").getAsString(), Bip39.phraseFromEntropy(ent));
        // matches the published BIP39 vector for 0x7f*32 as well
        assertEquals("legal winner thank year wave sausage worth useful legal winner thank year wave sausage worth useful legal winner thank year wave sausage worth title",
                Bip39.phraseFromEntropy(ent));
        byte[] ent2 = Hex.decode("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
        assertEquals(V.get("phrase2").getAsString(), Bip39.phraseFromEntropy(ent2));
    }

    @Test(expected = IllegalArgumentException.class)
    public void phraseFromEntropyRejectsWrongLength() {
        Bip39.phraseFromEntropy(new byte[16]);
    }

    @Test public void seedMatchesReferenceAndBip39Vectors() {
        assertEquals(V.get("seed2").getAsString(), Hex.encode(Bip39.seed(V.get("phrase2").getAsString(), "")));
        String allAbandon = String.join(" ", java.util.Collections.nCopies(23, "abandon")) + " about";
        // cross-checked independently with Python's hashlib.pbkdf2_hmac("sha512", phrase, "mnemonic", 2048, 64)
        assertEquals("3f0b3bd1b88884f63ab80f0e734d38b775a762e445de063db8d9f21bd17b4820a802a8ce431d59d074cb09363b4ae92c206a4d99c19d7f16dd59511bcf960b48",
                Hex.encode(Bip39.seed(allAbandon, "")));
        assertEquals(V.get("seedAbandon").getAsString(), Hex.encode(Bip39.seed(allAbandon, "")));
        assertEquals(V.get("seedAbandonPass").getAsString(), Hex.encode(Bip39.seed(allAbandon, "TREZOR")));
    }

    @Test public void zeroEntropyVectorHasArtAsChecksumWord() {
        String valid = String.join(" ", java.util.Collections.nCopies(23, "abandon")) + " art";
        assertNull(Bip39.validate(valid));
        assertNotNull(Bip39.validate(String.join(" ", java.util.Collections.nCopies(23, "abandon")) + " about"));
    }

    @Test public void normalizeLowercasesAndCollapsesWhitespace() {
        assertEquals("abandon ability", Bip39.normalize("  ABANDON\t\n  Ability  "));
    }

    @Test public void validateDetectsProblems() {
        assertNull(Bip39.validate(V.get("phrase2").getAsString()));
        assertNotNull(Bip39.validate("abandon ability"));
        assertNotNull(Bip39.validate(V.get("phrase2").getAsString().replaceFirst("\\S+", "notaword")));
        String[] words = V.get("phrase2").getAsString().split(" ");
        words[23] = words[23].equals("zoo") ? "zone" : "zoo";
        assertNotNull(Bip39.validate(String.join(" ", words)));
    }
}
