package com.secretarrow.myxe.core.crypto;

import static org.junit.Assert.*;

import com.google.gson.JsonObject;
import com.secretarrow.myxe.Vectors;

import org.junit.Test;

public class Ed25519KeyPairTest {
    private static final JsonObject V = Vectors.get();

    @Test public void publicKeyAndAddressMatchReference() {
        JsonObject w2 = V.getAsJsonObject("wallet2");
        Ed25519KeyPair kp = Ed25519KeyPair.fromSeed(Hex.decode(w2.get("seedHex").getAsString()));
        assertEquals(w2.get("pubKeyHex").getAsString(), kp.pubKeyHex);
        assertEquals(w2.get("address").getAsString(), kp.addressHex);
        assertEquals(64, kp.addressHex.length());
        assertNotEquals(kp.pubKeyHex, kp.addressHex);
        JsonObject w7 = V.getAsJsonObject("wallet7");
        Ed25519KeyPair kp7 = Ed25519KeyPair.fromSeed(Hex.decode(w7.get("seedHex").getAsString()));
        assertEquals(w7.get("address").getAsString(), kp7.addressHex);
        JsonObject a1 = V.getAsJsonObject("wallet2Account1");
        Ed25519KeyPair kp1 = Ed25519KeyPair.fromSeed(Slip10.seedFromPhrase(V.get("phrase2").getAsString(), "", 1));
        assertEquals(a1.get("pubKeyHex").getAsString(), kp1.pubKeyHex);
        assertEquals(a1.get("address").getAsString(), kp1.addressHex);
    }

    @Test public void signatureMatchesReferenceAndVerifies() {
        JsonObject send = V.getAsJsonObject("sendOpen");
        JsonObject w2 = V.getAsJsonObject("wallet2");
        Ed25519KeyPair kp = Ed25519KeyPair.fromSeed(Hex.decode(w2.get("seedHex").getAsString()));
        byte[] hash = Hex.decode(send.get("hashHex").getAsString());
        assertEquals(send.get("sigHex").getAsString(), Hex.encode(kp.sign(hash)));
        assertTrue(Ed25519KeyPair.verify(kp.publicKey, hash, kp.sign(hash)));
        assertFalse(Ed25519KeyPair.verify(kp.publicKey, new byte[32], kp.sign(hash)));
        assertFalse(Ed25519KeyPair.verify(kp.publicKey, hash, new byte[64]));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsShortSeed() {
        Ed25519KeyPair.fromSeed(new byte[31]);
    }
}
