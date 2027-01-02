package com.secretarrow.myxe.core.work;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import androidx.core.content.ContextCompat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogStore;
import com.secretarrow.myxe.core.wallet.WalletStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Process-wide owner of the running engine. The UI talks to this singleton (state/progress/logs);
 * {@link RunService} keeps the process alive, shows the foreground notification and wakes the
 * manager again after a process death (resume from the persisted next-wallet index).
 */
public final class RunManager implements EngineListener {
    public enum State { IDLE, RUNNING, PAUSED, FINISHED }

    public interface Listener {
        void onLog(LogEntry entry);

        void onProgress(RunProgress progress);

        void onStateChanged(State state, RunType type);
    }

    private static RunManager instance;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final File stateFile;

    private volatile State state = State.IDLE;
    private volatile RunType type = RunType.FAUCET;
    private volatile RunProgress lastProgress = new RunProgress();
    private volatile Engine engine;
    private volatile Thread worker;
    private int nextWalletIndex;

    private RunManager(Context context) {
        this.context = context.getApplicationContext();
        this.stateFile = new File(this.context.getFilesDir(), "run_state.json");
    }

    public static synchronized RunManager get(Context context) {
        if (instance == null) instance = new RunManager(context);
        return instance;
    }

    public void addListener(Listener l) {
        synchronized (listeners) { if (!listeners.contains(l)) listeners.add(l); }
    }

    public void removeListener(Listener l) {
        synchronized (listeners) { listeners.remove(l); }
    }

    private List<Listener> snapshot() {
        synchronized (listeners) { return new ArrayList<>(listeners); }
    }

    public State getState() {
        return state;
    }

    public RunType getType() {
        return type;
    }

    public RunProgress getProgress() {
        return lastProgress;
    }

    public boolean isRunning() {
        State s = state;
        return s == State.RUNNING || s == State.PAUSED;
    }

    public boolean isPaused() {
        return state == State.PAUSED;
    }

    // ---- start / stop ----

    /** Starts the faucet run from the beginning. Returns false when a run is already active. */
    public synchronized boolean startFaucet() {
        return startFaucet(0);
    }

    /**
     * Starts the faucet run from the given wallet index (the engine clamps it to [0, walletCount-1]).
     * Applies only to a fresh start; the resume-after-kill path keeps its own persisted index.
     * Returns false when a run is already active.
     */
    public synchronized boolean startFaucet(int startIndex) {
        if (isRunning()) return false;
        return start(RunType.FAUCET, Math.max(0, startIndex));
    }

    public synchronized boolean startSend() {
        if (isRunning()) return false;
        return start(RunType.SEND, 0);
    }

    private boolean start(RunType runType, int resumeIndex) {
        AppConfig config = AppConfig.get(context);
        LogStore logs = LogStore.get(context);
        WalletStore store = WalletStore.get(context);
        type = runType;
        nextWalletIndex = resumeIndex;
        Engine e;
        if (runType == RunType.FAUCET) {
            e = new FaucetEngine(context, config, logs, this, store, idx -> {
                nextWalletIndex = idx;
                persistRunning();
            }, resumeIndex);
        } else {
            e = new SendEngine(context, config, logs, this, store);
        }
        engine = e;
        state = State.RUNNING;
        persistRunning();
        worker = new Thread(e, "myxe-engine-" + runType.name().toLowerCase(java.util.Locale.ROOT));
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
        Intent service = new Intent(context, RunService.class);
        service.setAction(RunService.ACTION_START);
        ContextCompat.startForegroundService(context, service);
        dispatchState();
        return true;
    }

    public void stop() {
        Engine e = engine;
        if (e != null) {
            e.resume();
            e.cancel();
        }
        if (state != State.IDLE) {
            state = State.FINISHED;
            dispatchState();
        }
        persistFinished();
    }

    public void pause() {
        Engine e = engine;
        if (e != null && state == State.RUNNING) {
            e.pause();
            state = State.PAUSED;
            RunProgress p = lastProgress.copy();
            p.phase = RunProgress.Phase.PAUSED;
            p.message = context.getString(R.string.faucet_state_paused);
            lastProgress = p;
            dispatchProgress(p);
            dispatchState();
        }
    }

    public void resume() {
        Engine e = engine;
        if (e != null && state == State.PAUSED) {
            e.resume();
            state = State.RUNNING;
            dispatchState();
        }
    }

    /** Restarts a run that was active when the process died (called by the service on START_STICKY restart). */
    public synchronized boolean resumeIfNeeded() {
        if (isRunning()) return false;
        if (!AppConfig.get(context).resumeOnRestart()) return false;
        JsonObject saved = readState();
        if (saved == null) return false;
        if (!"RUNNING".equals(str(saved, "state"))) return false;
        RunType t = "SEND".equals(str(saved, "type")) ? RunType.SEND : RunType.FAUCET;
        int idx = saved.has("nextIndex") ? saved.get("nextIndex").getAsInt() : 0;
        LogStore.get(context).add(LogEntry.of(com.secretarrow.myxe.core.log.LogLevel.INFO,
                com.secretarrow.myxe.core.log.LogCategory.SYSTEM, "Layanan dimulai ulang", "Proses " + t.label + " dilanjutkan dari wallet index " + idx));
        return start(t, idx);
    }

    // ---- EngineListener (engine thread) ----

    @Override public void onLog(LogEntry entry) {
        for (Listener l : snapshot()) main.post(() -> l.onLog(entry));
    }

    @Override public void onProgress(RunProgress progress) {
        lastProgress = progress;
        dispatchProgress(progress);
    }

    private void dispatchProgress(RunProgress progress) {
        for (Listener l : snapshot()) main.post(() -> l.onProgress(progress));
    }

    @Override public void onFinished(RunProgress progress) {
        lastProgress = progress;
        state = State.FINISHED;
        engine = null;
        persistFinished();
        dispatchProgress(progress);
        dispatchState();
        main.post(() -> context.stopService(new Intent(context, RunService.class)));
    }

    private void dispatchState() {
        State s = state;
        RunType t = type;
        for (Listener l : snapshot()) main.post(() -> l.onStateChanged(s, t));
    }

    // ---- persisted state ----

    private void persistRunning() {
        JsonObject o = new JsonObject();
        o.addProperty("state", "RUNNING");
        o.addProperty("type", type.name());
        o.addProperty("nextIndex", nextWalletIndex);
        o.addProperty("time", System.currentTimeMillis());
        writeState(o);
    }

    private void persistFinished() {
        JsonObject o = new JsonObject();
        o.addProperty("state", "FINISHED");
        o.addProperty("type", type.name());
        o.addProperty("time", System.currentTimeMillis());
        writeState(o);
    }

    private synchronized void writeState(JsonObject o) {
        try (FileOutputStream fos = new FileOutputStream(stateFile)) {
            fos.write(o.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private JsonObject readState() {
        if (!stateFile.exists()) return null;
        try {
            String raw = WalletStore.readStream(new java.io.FileInputStream(stateFile));
            return JsonParser.parseString(raw).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }
}
