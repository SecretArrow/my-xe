package com.secretarrow.myxe.core.block;

import static org.junit.Assert.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.secretarrow.myxe.Vectors;
import com.secretarrow.myxe.core.crypto.Ed25519KeyPair;
import com.secretarrow.myxe.core.crypto.Hex;
import com.secretarrow.myxe.core.crypto.Pow;

import org.junit.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

public class BlocksTest {
    private static final JsonObject V = Vectors.get();
    private static final String NETWORK = "xe-testnet-vector";

    private static Ed25519KeyPair kp(String key) {
        return Ed25519KeyPair.fromSeed(Hex.decode(V.getAsJsonObject(key).get("seedHex").getAsString()));
    }

    @Test public void sendCanonicalAndHashMatchReference() throws Exception {
        JsonObject ref = V.getAsJsonObject("sendOpen");
        JsonObject f = ref.getAsJsonObject("fields");
        byte[] canonical = Blocks.marshalSendCanonical(f.get("asset").getAsString(), f.get("account").getAsString(), f.get("previous").getAsString(),
                new BigInteger(f.get("balance").getAsString()), new BigInteger(f.get("timestamp").getAsString()), f.get("destination").getAsString(),
                new BigInteger(f.get("amount").getAsString()), "", f.get("memo").getAsString());
        assertEquals(165, canonical.length); // 163 + 2 memo bytes ("hi")
        assertEquals(ref.get("canonicalHex").getAsString(), Hex.encode(canonical));
        Ed25519KeyPair key = kp("wallet2");
        Blocks.Hashed h = Blocks.hashCanonical(NETWORK, canonical, Blocks.marshalBlockAux(key.pubKeyHex));
        assertEquals(ref.get("hashHex").getAsString(), h.hex);
        assertEquals(ref.get("sigHex").getAsString(), key.signHex(h.bytes));
        assertTrue(Blocks.isOpenBlock("0"));
        assertFalse(Blocks.isOpenBlock(ref.get("hashHex").getAsString()));
    }

    @Test public void chainedSendHasNoPubKeyAux() throws Exception {
        JsonObject ref = V.getAsJsonObject("sendChained");
        JsonObject f = V.getAsJsonObject("sendOpen").getAsJsonObject("fields");
        byte[] canonical = Blocks.marshalSendCanonical(f.get("asset").getAsString(), f.get("account").getAsString(),
                V.getAsJsonObject("sendOpen").get("hashHex").getAsString(), BigInteger.valueOf(750000), new BigInteger("1700000000222222222"),
                f.get("destination").getAsString(), new BigInteger("250000"), "", "");
        assertEquals(163, canonical.length);
        assertEquals(ref.get("canonicalHex").getAsString(), Hex.encode(canonical));
        assertEquals(ref.get("hashHex").getAsString(), Blocks.hashCanonical(NETWORK, canonical, Blocks.marshalBlockAux("")).hex);
        assertEquals(0, Blocks.marshalBlockAux(null).length);
    }

    @Test public void receiveCanonicalAuxAndSignatureMatchReference() throws Exception {
        JsonObject ref = V.getAsJsonObject("receiveOpen");
        JsonObject f = V.getAsJsonObject("sendOpen").getAsJsonObject("fields");
        byte[] canonical = Blocks.marshalReceiveCanonical("XE", f.get("destination").getAsString(), "0", BigInteger.valueOf(250000),
                new BigInteger("1700000000333333333"), V.getAsJsonObject("sendOpen").get("hashHex").getAsString(), "");
        assertEquals(154, canonical.length);
        assertEquals(ref.get("canonicalHex").getAsString(), Hex.encode(canonical));
        Ed25519KeyPair key = kp("wallet7");
        assertEquals(ref.get("auxHex").getAsString(), Hex.encode(Blocks.marshalBlockAux(key.pubKeyHex)));
        Blocks.Hashed h = Blocks.hashCanonical(NETWORK, canonical, Blocks.marshalBlockAux(key.pubKeyHex));
        assertEquals(ref.get("hashHex").getAsString(), h.hex);
        assertEquals(ref.get("sigHex").getAsString(), key.signHex(h.bytes));
    }

    @Test(timeout = 90000) public void buildSendProducesSignedPowBlockJson() throws Exception {
        Ed25519KeyPair key = kp("wallet2");
        BigInteger difficulty = new BigInteger("ffff000000000000", 16);
        Blocks.Built b = Blocks.buildSend(key, NETWORK, "0", BigInteger.valueOf(1000000), "XE",
                kp("wallet7").addressHex, BigInteger.valueOf(250000), "hi", difficulty, () -> false);
        JsonObject json = JsonParser.parseString(b.json).getAsJsonObject();
        assertEquals("send", json.get("type").getAsString());
        assertEquals(key.addressHex, json.get("account").getAsString());
        assertEquals("0", json.get("previous").getAsString());
        assertEquals(key.pubKeyHex, json.get("pub_key").getAsString());
        assertEquals("hi", json.get("memo").getAsString());
        assertEquals("750000", json.get("balance").getAsString());
        assertEquals("250000", json.get("amount").getAsString());
        // uint64 fields are bare decimal literals (not quoted) — timestamps exceed 2^53
        assertTrue(b.json.matches("(?s).*\"timestamp\":\\d{19}.*")); // 19-digit ns timestamp, unquoted
        assertTrue(b.json.matches("(?s).*\"pow_nonce\":\\d+}.*"));
        assertTrue(json.get("timestamp").getAsBigInteger().compareTo(BigInteger.valueOf(1700000000000000000L)) > 0);
        Blocks.Hashed h = Blocks.hashCanonical(NETWORK, Blocks.marshalSendCanonical("XE", key.addressHex, "0", BigInteger.valueOf(750000),
                json.get("timestamp").getAsBigInteger(), kp("wallet7").addressHex, BigInteger.valueOf(250000), "", "hi"), Blocks.marshalBlockAux(key.pubKeyHex));
        assertEquals(h.hex, b.hash);
        assertEquals(json.get("hash").getAsString(), b.hash);
        assertTrue(Ed25519KeyPair.verify(key.publicKey, h.bytes, Hex.decode(b.signature)));
        assertTrue(Pow.validate(h.bytes, b.nonce, difficulty));
        assertEquals(json.get("pow_nonce").getAsBigInteger(), b.nonce);
    }

    @Test(timeout = 90000) public void buildReceiveOmitsPubKeyWhenChained() throws Exception {
        Ed25519KeyPair key = kp("wallet7");
        Blocks.Built b = Blocks.buildReceive(key, NETWORK, V.getAsJsonObject("sendOpen").get("hashHex").getAsString(), BigInteger.ZERO, "XE", kp("wallet2").addressHex, BigInteger.TEN, BigInteger.ONE, () -> false);
        assertFalse(b.json.contains("pub_key"));
        assertTrue(b.json.contains("\"type\":\"receive\""));
        assertTrue(b.json.contains("\"source\":\"" + kp("wallet2").addressHex + "\""));
        assertTrue(b.json.contains("\"balance\":10"));
    }

    @Test(expected = IllegalStateException.class)
    public void insufficientBalanceRejected() throws Exception {
        Blocks.buildSend(kp("wallet2"), NETWORK, "0", BigInteger.ONE, "XE", kp("wallet7").addressHex, BigInteger.TEN, "", BigInteger.ONE, () -> false);
    }

    @Test(expected = IllegalArgumentException.class)
    public void longMemoRejected() {
        Blocks.marshalSendCanonical("XE", kp("wallet2").addressHex, "0", BigInteger.ONE, BigInteger.ONE, kp("wallet7").addressHex, BigInteger.ONE, "",
                new String(new byte[65]).replace('\0', 'a'));
    }

    @Test(timeout = 90000) public void verifyKnownBlockAcceptsConsistentBlockAndRejectsTampering() throws Exception {
        Ed25519KeyPair key = kp("wallet2");
        Blocks.Built b = Blocks.buildSend(key, NETWORK, "0", BigInteger.valueOf(1000000), "XE", kp("wallet7").addressHex, BigInteger.valueOf(1), "", BigInteger.ONE, () -> false);
        JsonObject json = JsonParser.parseString(b.json).getAsJsonObject();
        assertTrue(Blocks.verifyKnownBlock(NETWORK, json));
        json.addProperty("amount", "999");
        try {
            Blocks.verifyKnownBlock(NETWORK, json);
            fail("tampered block accepted");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().startsWith("hash mismatch"));
        }
    }

    @Test public void auxFramesHexCharactersNotBytes() {
        String pub = kp("wallet2").pubKeyHex;
        byte[] aux = Blocks.marshalBlockAux(pub);
        assertEquals(8 + 18 + 8 + 64, aux.length);
        assertEquals("xe/block/pubkey/v1", new String(aux, 8, 18, StandardCharsets.UTF_8));
        assertEquals(pub, new String(aux, 8 + 18 + 8, 64, StandardCharsets.UTF_8));
    }
}
