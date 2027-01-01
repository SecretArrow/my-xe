package com.secretarrow.myxe.core.work;

import com.secretarrow.myxe.core.wallet.WalletEntry;
import com.secretarrow.myxe.core.wallet.WalletStore;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure wallet-creation logic (naming + index assignment) extracted from the old fragment loop and
 * {@link WalletStore#createWallets}, so the foreground service can create wallets in cancellable
 * batches with checkpoint saves. Each wallet is a full BIP39-24 phrase + SLIP-0010 ed25519 key pair
 * ({@link WalletEntry#create}); this class only decides names/indices.
 */
public final class WalletFactory {
    private WalletFactory() {}

    /** Mirrors the password rule of WalletStore.createWallets: empty (auto-generate) or >= 8 chars. */
    public static void validatePassword(String fixedPassword) {
        if (fixedPassword != null && !fixedPassword.isEmpty() && fixedPassword.length() < WalletStore.MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Password must be empty (auto-generate) or at least "
                    + WalletStore.MIN_PASSWORD_LENGTH + " characters");
        }
    }

    /** Names already taken (null names ignored). */
    public static Set<String> usedNames(List<WalletEntry> existing) {
        Set<String> used = new HashSet<>();
        if (existing != null) for (WalletEntry w : existing) if (w.name != null) used.add(w.name);
        return used;
    }

    /**
     * Next index like create-wallet.js: one past the highest stored index, but never below the list
     * size (so a sparse/gappy file still yields a fresh index).
     */
    public static int nextIndex(List<WalletEntry> existing) {
        List<WalletEntry> all = existing == null ? new ArrayList<>() : existing;
        int nextIndex = 0;
        for (WalletEntry w : all) if (w.index >= nextIndex) nextIndex = w.index + 1;
        if (nextIndex < all.size()) nextIndex = all.size();
        return nextIndex;
    }

    /** "prefix-&lt;index+1&gt;", with "-n" appended until it is unique (n = 2, 3, ...). */
    public static String uniqueName(int index, String prefix, Set<String> usedNames) {
        String p = prefix == null || prefix.trim().isEmpty() ? "wallet" : prefix.trim();
        String name = p + "-" + (index + 1);
        for (int n = 2; usedNames.contains(name); n++) name = p + "-" + (index + 1) + "-" + n;
        return name;
    }

    /**
     * Creates one wallet at the given index with a unique name (the chosen name is added to
     * usedNames so consecutive calls never collide). CPU-heavy; call from a worker thread.
     */
    public static WalletEntry create(int index, String prefix, String fixedPassword, Set<String> usedNames) {
        String name = uniqueName(index, prefix, usedNames);
        usedNames.add(name);
        return WalletEntry.create(index, name, fixedPassword);
    }
}
