package com.secretarrow.myxe.core.crypto;

import static org.junit.Assert.*;

import com.google.gson.JsonObject;
import com.secretarrow.myxe.Vectors;

import org.junit.Test;

import java.util.Base64;

public class VaultCryptoTest {
    private static final JsonObject V = Vectors.get();
    private static final JsonObject VC = V.getAsJsonObject("vault");

    @Test public void keyDerivationMatchesReference() {
        byte[] salt = Base64.getDecoder().decode(VC.get("salt").getAsString());
        assertEquals(VC.get("keyHex").getAsString(), Hex.encode(VaultCrypto.deriveKey(VC.get("password").getAsString(), salt)));
        assertEquals(32, VaultCrypto.deriveKey("x", salt).length);
    }

    @Test public void aesGcmMatchesWebCryptoLayout() {
        byte[] key = VaultCrypto.deriveKey(VC.get("password").getAsString(), Base64.getDecoder().decode(VC.get("salt").getAsString()));
        byte[] seed = Hex.decode(VC.get("seedHex").getAsString());
        byte[] ct = VaultCrypto.encrypt(key, Base64.getDecoder().decode(VC.get("iv").getAsString()), seed);
        assertEquals(VC.get("encryptedSeed").getAsString(), Base64.getEncoder().encodeToString(ct));
        assertEquals(seed.length + 16, ct.length);
        assertEquals(VC.get("encryptedPhrase").getAsString(), Base64.getEncoder().encodeToString(
                VaultCrypto.encrypt(key, Base64.getDecoder().decode(VC.get("phraseIv").getAsString()), V.get("phrase2").getAsString().getBytes())));
        assertArrayEquals(seed, VaultCrypto.decrypt(key, Base64.getDecoder().decode(VC.get("iv").getAsString()), ct));
    }

    @Test(expected = IllegalStateException.class)
    public void decryptWithWrongKeyFails() {
        byte[] key = new byte[32];
        byte[] ct = VaultCrypto.encrypt(key, new byte[12], "hello".getBytes());
        byte[] wrongKey = new byte[32];
        wrongKey[0] = 1;
        VaultCrypto.decrypt(wrongKey, new byte[12], ct);
    }
}
