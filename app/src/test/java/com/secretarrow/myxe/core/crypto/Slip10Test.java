package com.secretarrow.myxe.core.crypto;

import static org.junit.Assert.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.secretarrow.myxe.Vectors;

import org.junit.Test;

public class Slip10Test {
    private static final JsonObject V = Vectors.get();

    @Test public void masterMatchesSlip0010Vector() {
        Slip10.Node n = Slip10.master(Hex.decode("000102030405060708090a0b0c0d0e0f"));
        assertEquals("2b4be7f19ee27bbf30c667b642d5f4aa69fd169872f8fc3059c08ebae2eb19e7", Hex.encode(n.key));
        assertEquals("90046a93de5380a72b5e45010748567d5ea02bbf6522f979e05c0d8d8ca9fffb", Hex.encode(n.chainCode));
        assertEquals(V.getAsJsonObject("slipMaster").get("keyHex").getAsString(), Hex.encode(n.key));
    }

    @Test public void derivationMatchesSlip0010Vector() {
        Slip10.Node n = Slip10.derivePath(Hex.decode("000102030405060708090a0b0c0d0e0f"), 0, 1, 2, 2, 1000000000);
        JsonObject ref = V.getAsJsonObject("slipPath");
        assertEquals(ref.get("keyHex").getAsString(), Hex.encode(n.key));
        assertEquals("8f94d394a8e8fd6b1bc2f3f49f5c47e385281d5c17e65324b0f62483e37e8793", Hex.encode(n.key));
        JsonArray chains = ref.getAsJsonArray("chainCodes");
        assertEquals(chains.get(chains.size() - 1).getAsString(), Hex.encode(n.chainCode));
    }

    @Test public void walletDerivationMatchesReference() {
        JsonObject w2 = V.getAsJsonObject("wallet2");
        byte[] seed = Slip10.seedFromPhrase(V.get("phrase2").getAsString(), "", 0);
        assertEquals(w2.get("seedHex").getAsString(), Hex.encode(seed));
        JsonArray chains = w2.getAsJsonArray("chainCodes");
        Slip10.Node node = Slip10.master(Bip39.seed(V.get("phrase2").getAsString(), ""));
        for (int i = 1; i < chains.size(); i++) {
            node = node.deriveHardened(new int[]{44, Slip10.COIN_TYPE, 0}[i - 1]);
            assertEquals(chains.get(i).getAsString(), Hex.encode(node.chainCode));
        }
        assertEquals(V.getAsJsonObject("wallet7").get("seedHex").getAsString(),
                Hex.encode(Slip10.seedFromPhrase(V.get("phrase7f").getAsString(), "", 0)));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNonHardenedRange() {
        Slip10.master(new byte[32]).deriveHardened(0x80000000);
    }
}
