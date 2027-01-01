package com.secretarrow.myxe.core.work;

import static org.junit.Assert.*;

import com.secretarrow.myxe.core.crypto.Bip39;
import com.secretarrow.myxe.core.wallet.WalletEntry;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** WalletFactory = the naming/index logic extracted from WalletStore.createWallets (pure JVM). */
public class WalletFactoryTest {

    @Test public void createsTwoVerifiedWalletsWithUniqueNames() {
        Set<String> used = new HashSet<>();
        WalletEntry a = WalletFactory.create(0, "wallet", null, used);
        WalletEntry b = WalletFactory.create(1, "wallet", null, used);

        // BIP39-24: the phrase splits into 24 valid words with a correct checksum
        assertEquals(24, a.recoveryPhrase.split(" ").length);
        assertEquals(24, b.recoveryPhrase.split(" ").length);
        assertNull(Bip39.validate(a.recoveryPhrase));
        assertNull(Bip39.validate(b.recoveryPhrase));

        // Address = sha256("xe/account/v1" || pubkey) hex — 64 lowercase hex chars (see WalletEntryTest)
        assertEquals(64, a.address.length());
        assertTrue(a.address, a.address.matches("[0-9a-f]{64}"));
        assertTrue(b.address, b.address.matches("[0-9a-f]{64}"));
        assertNotEquals(a.address, b.address);

        assertEquals("wallet-1", a.name);
        assertEquals("wallet-2", b.name);
        assertTrue(used.contains("wallet-1") && used.contains("wallet-2"));

        a.verify(); // vault round-trip + re-derivation self-check
        b.verify();
    }

    @Test public void createKeepsTheGivenIndex() {
        Set<String> used = new HashSet<>();
        assertEquals(7, WalletFactory.create(7, "w", null, used).index);
    }

    @Test public void uniqueNameCollapsesDuplicatesWithNSuffix() {
        Set<String> used = new HashSet<>(Collections.singletonList("wallet-1"));
        assertEquals("wallet-1-2", WalletFactory.uniqueName(0, "wallet", used));
        used.add("wallet-1-2");
        assertEquals("wallet-1-3", WalletFactory.uniqueName(0, "wallet", used));
        // blank/null prefix falls back to "wallet" like create-wallet.js
        assertEquals("w-1", WalletFactory.uniqueName(0, "w", new HashSet<>()));
        assertEquals("wallet-1", WalletFactory.uniqueName(0, null, new HashSet<>()));
        assertEquals("wallet-1", WalletFactory.uniqueName(0, "   ", new HashSet<>()));
    }

    @Test public void nextIndexMirrorsStoreRules() {
        assertEquals(0, WalletFactory.nextIndex(new ArrayList<>()));
        assertEquals(0, WalletFactory.nextIndex(null));
        assertEquals(2, WalletFactory.nextIndex(Arrays.asList(entry(0, "a"), entry(1, "b"))));
        assertEquals(6, WalletFactory.nextIndex(Collections.singletonList(entry(5, "g")))); // max index + 1
        assertEquals(1, WalletFactory.nextIndex(Collections.singletonList(entry(-3, "w")))); // below size -> size
        assertEquals(4, WalletFactory.nextIndex(Arrays.asList(entry(0, "a"), entry(2, "c"), entry(3, "d"))));
    }

    @Test public void usedNamesSkipsNulls() {
        List<WalletEntry> l = Arrays.asList(entry(0, "a"), entry(1, null), entry(2, "b"));
        assertEquals(new HashSet<>(Arrays.asList("a", "b")), WalletFactory.usedNames(l));
        assertTrue(WalletFactory.usedNames(null).isEmpty());
    }

    @Test(expected = IllegalArgumentException.class)
    public void shortFixedPasswordRejected() {
        WalletFactory.validatePassword("short");
    }

    @Test public void passwordValidationAcceptsEmptyAndLongEnough() {
        WalletFactory.validatePassword(null);
        WalletFactory.validatePassword("");
        WalletFactory.validatePassword("12345678");
    }

    private static WalletEntry entry(int index, String name) {
        WalletEntry e = new WalletEntry();
        e.index = index;
        e.name = name;
        e.address = "";
        return e;
    }
}
