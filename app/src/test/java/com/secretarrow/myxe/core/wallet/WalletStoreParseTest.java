package com.secretarrow.myxe.core.wallet;

import static org.junit.Assert.*;

import com.google.gson.JsonArray;

import org.junit.Test;

import java.util.List;

public class WalletStoreParseTest {
    private static String walletJson(String name) {
        WalletEntry e = WalletEntry.create(0, name, null);
        return e.toJson().toString();
    }

    @Test public void parsesArrayShape() {
        String json = "[" + walletJson("a") + "," + walletJson("b") + "]";
        List<WalletEntry> list = WalletStore.parse(json);
        assertEquals(2, list.size());
        list.get(0).verify();
    }

    @Test public void parsesWalletsObjectShapeAndEmptyInput() {
        String json = "{\"wallets\":[" + walletJson("a") + "]}";
        assertEquals(1, WalletStore.parse(json).size());
        assertTrue(WalletStore.parse("   ").isEmpty());
        assertTrue(WalletStore.parse(null).isEmpty());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidJson() {
        WalletStore.parse("{not json");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNonArrayDocument() {
        WalletStore.parse("{\"foo\":1}");
    }

    @Test public void readStreamHandlesUtf8() throws Exception {
        String s = "héllo → wallets";
        assertEquals(s, WalletStore.readStream(new java.io.ByteArrayInputStream(s.getBytes("UTF-8"))));
    }

    @Test public void jsonArrayExportShape() {
        JsonArray arr = new JsonArray();
        arr.add(WalletEntry.create(0, "x", null).toJson());
        assertEquals(1, arr.size());
    }
}
