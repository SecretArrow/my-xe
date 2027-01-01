package com.secretarrow.myxe.core.wallet;

import android.content.Context;
import android.util.AtomicFile;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * wallets.json storage for the app (same file format as the Node scripts). Stored in the
 * app's private storage, written atomically. Also parses/produces export files through SAF streams.
 */
public final class WalletStore {
    public static final int MIN_PASSWORD_LENGTH = 8;

    private static WalletStore instance;

    private final File file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final List<WalletEntry> cache = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private boolean loaded;

    public interface Listener {
        void onWalletsChanged(List<WalletEntry> wallets);
    }

    private WalletStore(Context context) {
        File dir = context.getFilesDir();
        file = new File(dir, "wallets.json");
    }

    public static synchronized WalletStore get(Context context) {
        if (instance == null) instance = new WalletStore(context.getApplicationContext());
        return instance;
    }

    public void addListener(Listener l) {
        synchronized (listeners) { listeners.add(l); }
    }

    public void removeListener(Listener l) {
        synchronized (listeners) { listeners.remove(l); }
    }

    private void notifyChanged() {
        List<Listener> copy;
        synchronized (listeners) { copy = new ArrayList<>(listeners); }
        for (Listener l : copy) l.onWalletsChanged(snapshot());
    }

    /** Returns a copy of the wallet list (never null). */
    public synchronized List<WalletEntry> load() {
        if (!loaded) {
            cache.clear();
            if (file.exists()) {
                try {
                    String raw = readFile(file);
                    if (!raw.trim().isEmpty()) cache.addAll(parse(raw));
                } catch (Exception e) {
                    throw new IllegalStateException("wallets.json is not valid JSON: " + e.getMessage(), e);
                }
            }
            loaded = true;
        }
        return snapshot();
    }

    public synchronized List<WalletEntry> snapshot() {
        return new ArrayList<>(cache);
    }

    public synchronized int count() {
        return load().size();
    }

    public synchronized WalletEntry get(int position) {
        List<WalletEntry> all = load();
        return position >= 0 && position < all.size() ? all.get(position) : null;
    }

    /** Replaces all wallets and persists. */
    public synchronized void replaceAll(List<WalletEntry> wallets) {
        cache.clear();
        cache.addAll(wallets);
        save();
    }

    /** Appends wallets, assigning unique indices/names like create-wallet.js. Returns the added entries. */
    public synchronized List<WalletEntry> createWallets(int count, String namePrefix, String fixedPassword) {
        List<WalletEntry> existing = load();
        if (fixedPassword != null && !fixedPassword.isEmpty() && fixedPassword.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Password must be empty (auto-generate) or at least 8 characters");
        }
        Set<String> usedNames = new HashSet<>();
        for (WalletEntry w : existing) if (w.name != null) usedNames.add(w.name);
        int nextIndex = 0;
        for (WalletEntry w : existing) if (w.index >= nextIndex) nextIndex = w.index + 1;
        if (nextIndex < existing.size()) nextIndex = existing.size();
        String prefix = namePrefix == null || namePrefix.trim().isEmpty() ? "wallet" : namePrefix.trim();

        List<WalletEntry> created = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int index = nextIndex + i;
            String name = prefix + "-" + (index + 1);
            for (int n = 2; usedNames.contains(name); n++) name = prefix + "-" + (index + 1) + "-" + n;
            usedNames.add(name);
            created.add(WalletEntry.create(index, name, fixedPassword));
        }
        cache.addAll(created);
        save();
        return created;
    }

    /**
     * Appends a batch of already-built entries (indexes/names assigned by the caller, e.g.
     * {@link com.secretarrow.myxe.core.work.WalletFactory}) and persists the file exactly once —
     * the bulk-create path's checkpoint save. Entries are added as-is (no re-assignment).
     */
    public synchronized void addAll(java.util.Collection<WalletEntry> entries) {
        if (entries == null || entries.isEmpty()) return;
        load();
        cache.addAll(entries);
        save();
    }

    /**
     * Replaces existing entries with the given replacement entries, matched by address (the
     * entry keeps its list position; used by the Transfer import's OVERWRITE duplicates strategy).
     * Unmatched replacements are ignored. Persists once; returns the number of updated entries.
     */
    public synchronized int updateEntries(java.util.Collection<WalletEntry> replacements) {
        if (replacements == null || replacements.isEmpty()) return 0;
        load();
        int updated = 0;
        for (WalletEntry r : replacements) {
            if (r == null || r.address == null) continue;
            for (int i = 0; i < cache.size(); i++) {
                WalletEntry cur = cache.get(i);
                if (cur != null && r.address.equals(cur.address)) {
                    cache.set(i, r);
                    updated++;
                    break;
                }
            }
        }
        if (updated > 0) save();
        return updated;
    }

    /** Appends a single wallet (e.g. imported from a recovery phrase). */
    public synchronized WalletEntry addFromPhrase(String phrase, String name, String password) {
        List<WalletEntry> existing = load();
        Set<String> usedNames = new HashSet<>();
        for (WalletEntry w : existing) if (w.name != null) usedNames.add(w.name);
        int index = existing.size();
        for (WalletEntry w : existing) if (w.index >= index) index = w.index + 1;
        String base = name == null || name.trim().isEmpty() ? "wallet-" + (index + 1) : name.trim();
        String finalName = base;
        for (int n = 2; usedNames.contains(finalName); n++) finalName = base + "-" + n;
        WalletEntry e = WalletEntry.fromPhrase(index, finalName, password, phrase, 0);
        for (WalletEntry w : existing) {
            if (w.address.equals(e.address)) throw new IllegalArgumentException("Wallet dengan address ini sudah ada: " + e.shortAddress());
        }
        cache.add(e);
        save();
        return e;
    }

    /** Replaces the wallet at the given list position (after rename) with a new entry object so list diffs detect the change. */
    public synchronized void rename(int position, String newName) {
        load();
        if (position < 0 || position >= cache.size()) return;
        WalletEntry renamed = WalletEntry.fromJson(cache.get(position).toJson());
        renamed.name = newName;
        cache.set(position, renamed);
        save();
    }

    public synchronized void remove(int position) {
        load();
        if (position < 0 || position >= cache.size()) return;
        cache.remove(position);
        save();
    }

    public synchronized void clear() {
        cache.clear();
        save();
    }

    /** Persists the current list atomically. */
    public synchronized void save() {
        JsonArray arr = new JsonArray();
        for (WalletEntry w : cache) arr.add(w.toJson());
        String json = gson.toJson(arr) + "\n";
        try {
            AtomicFile atomic = new AtomicFile(file);
            FileOutputStream fos = atomic.startWrite();
            try {
                fos.write(json.getBytes(StandardCharsets.UTF_8));
                atomic.finishWrite(fos);
            } catch (IOException e) {
                atomic.failWrite(fos);
                throw e;
            }
            file.setReadable(false, false);
            file.setReadable(true, true);
            file.setWritable(false, false);
            file.setWritable(true, true);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to save wallets: " + e.getMessage(), e);
        }
        notifyChanged();
    }

    // ---- import / export ----

    /** Parses a wallets.json document (array or {"wallets": [...]}). */
    public static List<WalletEntry> parse(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) return new ArrayList<>();
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(text);
        } catch (Exception e) {
            throw new IllegalArgumentException("Not valid JSON (" + e.getMessage() + ")");
        }
        JsonArray list = null;
        if (parsed.isJsonArray()) list = parsed.getAsJsonArray();
        else if (parsed.isJsonObject() && parsed.getAsJsonObject().get("wallets") != null
                && parsed.getAsJsonObject().get("wallets").isJsonArray()) {
            list = parsed.getAsJsonObject().getAsJsonArray("wallets");
        }
        if (list == null) throw new IllegalArgumentException("File must contain a JSON array of wallets");
        List<WalletEntry> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            try {
                out.add(WalletEntry.fromJson(list.get(i)));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("wallet #" + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        return out;
    }

    /**
     * Imports wallets from a JSON stream. Duplicates (same address) are skipped when
     * skipDuplicates is true. Returns the number of imported wallets.
     */
    public synchronized int importFrom(InputStream in, boolean replace, boolean skipDuplicates) throws IOException {
        String raw = readStream(in);
        List<WalletEntry> incoming = parse(raw);
        if (incoming.isEmpty()) throw new IllegalArgumentException("File contains no wallets");
        List<WalletEntry> existing = replace ? new ArrayList<>() : load();
        Set<String> seen = new HashSet<>();
        for (WalletEntry w : existing) seen.add(w.address);
        int added = 0;
        for (WalletEntry w : incoming) {
            if (seen.contains(w.address)) {
                if (skipDuplicates) continue;
                throw new IllegalArgumentException("Duplicate wallet address: " + w.shortAddress());
            }
            seen.add(w.address);
            if (w.index < 0) w.index = existing.size();
            existing.add(w);
            added++;
        }
        cache.clear();
        cache.addAll(existing);
        save();
        return added;
    }

    /** Writes the whole wallet list (wallets.json format) to the stream. */
    public synchronized void exportTo(OutputStream out) throws IOException {
        JsonArray arr = new JsonArray();
        for (WalletEntry w : load()) arr.add(w.toJson());
        String json = gson.toJson(arr) + "\n";
        out.write(json.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /** Exports only the entries at the given positions (or all when null). */
    public synchronized void exportTo(OutputStream out, List<Integer> positions) throws IOException {
        if (positions == null) { exportTo(out); return; }
        JsonArray arr = new JsonArray();
        List<WalletEntry> all = load();
        for (Integer p : positions) if (p != null && p >= 0 && p < all.size()) arr.add(all.get(p).toJson());
        out.write((gson.toJson(arr) + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    public static String readStream(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }

    private static String readFile(File f) throws IOException {
        try (InputStream in = new java.io.FileInputStream(f)) {
            return readStream(in);
        }
    }

}
