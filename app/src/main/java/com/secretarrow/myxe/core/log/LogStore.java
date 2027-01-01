package com.secretarrow.myxe.core.log;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Persistent, bounded log (newest last). UI listeners are notified on the main thread; file
 * writes happen on a background thread with a dirty flag so the engines never block on IO.
 */
public final class LogStore {
    public static final int MAX_ENTRIES = 2000;

    public interface Listener {
        void onLogAdded(LogEntry entry);
        void onLogCleared();
    }

    private static LogStore instance;
    private final File file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final List<LogEntry> entries = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "log-io");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong ids = new AtomicLong(System.currentTimeMillis());
    private boolean loaded;

    private LogStore(Context context) {
        file = new File(context.getFilesDir(), "logs.json");
    }

    public static synchronized LogStore get(Context context) {
        if (instance == null) instance = new LogStore(context.getApplicationContext());
        return instance;
    }

    public void addListener(Listener l) {
        synchronized (listeners) { if (!listeners.contains(l)) listeners.add(l); }
    }

    public void removeListener(Listener l) {
        synchronized (listeners) { listeners.remove(l); }
    }

    private synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        if (!file.exists()) return;
        try {
            String raw = com.secretarrow.myxe.core.wallet.WalletStore.readStream(new java.io.FileInputStream(file));
            JsonArray arr = JsonParser.parseString(raw).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                try {
                    LogEntry e = gson.fromJson(arr.get(i), LogEntry.class);
                    if (e != null) entries.add(e);
                } catch (Exception ignored) {
                    // skip malformed entry
                }
            }
            long max = 0;
            for (LogEntry e : entries) max = Math.max(max, e.id);
            ids.set(Math.max(ids.get(), max + 1));
        } catch (Exception ignored) {
            // corrupt file: start fresh
        }
    }

    /** Adds an entry (thread-safe). Returns the stored entry with its id/time set. */
    public LogEntry add(LogEntry e) {
        if (e == null) return null;
        List<Listener> copy;
        synchronized (this) {
            ensureLoaded();
            e.id = ids.getAndIncrement();
            if (e.time == 0) e.time = System.currentTimeMillis();
            entries.add(e);
            while (entries.size() > MAX_ENTRIES) entries.remove(0);
            copy = snapshotListeners();
        }
        schedulePersist();
        for (Listener l : copy) {
            main.post(() -> {
                try { l.onLogAdded(e); } catch (Exception ignored) { }
            });
        }
        return e;
    }

    private List<Listener> snapshotListeners() {
        synchronized (listeners) { return new ArrayList<>(listeners); }
    }

    public synchronized List<LogEntry> all() {
        ensureLoaded();
        return new ArrayList<>(entries);
    }

    public synchronized List<LogEntry> byCategory(LogCategory category) {
        ensureLoaded();
        List<LogEntry> out = new ArrayList<>();
        for (LogEntry e : entries) if (e.category == category) out.add(e);
        return out;
    }

    public synchronized LogEntry findById(long id) {
        ensureLoaded();
        for (LogEntry e : entries) if (e.id == id) return e;
        return null;
    }

    public void clear() {
        List<Listener> copy;
        synchronized (this) {
            ensureLoaded();
            entries.clear();
            copy = snapshotListeners();
        }
        schedulePersist();
        for (Listener l : copy) main.post(l::onLogCleared);
    }

    /** Pretty JSON export of every entry. */
    public synchronized void exportTo(OutputStream out) throws IOException {
        ensureLoaded();
        JsonArray arr = new JsonArray();
        for (LogEntry e : entries) arr.add(gson.toJsonTree(e, LogEntry.class));
        out.write(gson.toJson(arr).getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private java.util.concurrent.ScheduledFuture<?> pending;

    /** Debounced persistence (entries added in a burst are written together). */
    private void schedulePersist() {
        synchronized (io) {
            if (pending != null) pending.cancel(false);
            pending = io.schedule(this::persistNow, 400, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    private synchronized void persistNow() {
        JsonArray arr = new JsonArray();
        for (LogEntry e : entries) arr.add(gson.toJsonTree(e, LogEntry.class));
        try {
            AtomicFile atomic = new AtomicFile(file);
            FileOutputStream fos = atomic.startWrite();
            try {
                fos.write(gson.toJson(arr).getBytes(StandardCharsets.UTF_8));
                atomic.finishWrite(fos);
            } catch (IOException ex) {
                atomic.failWrite(fos);
            }
        } catch (IOException ignored) {
        }
    }
}
