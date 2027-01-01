package com.secretarrow.myxe.core.work;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process-wide owner of the running bulk wallet operation (pattern of {@link RunManager} +
 * {@link RunProgress}). {@link WalletOpsService} keeps the process alive; this singleton is what
 * the UI observes: the service (its single worker thread) mutates its {@link Snapshot}, then
 * {@link #publish} stores a defensive copy and dispatches copies of it to listeners on the main
 * thread. Holds no Android context, so the state machine is unit-testable with a direct executor.
 */
public final class WalletOps {
    public enum Op { CREATE, IMPORT, EXPORT, REFRESH_BALANCES }

    public enum Phase { IDLE, RUNNING, FINISHED }

    /** Snapshot of a running/finished op (mutable fields + copy(), the RunProgress pattern). */
    public static final class Snapshot {
        public Op op = Op.CREATE;
        public Phase phase = Phase.IDLE;
        public int done;
        public int total;
        public String message = "";
        public String currentAddress = "";
        public boolean success;
        public boolean cancelled;
        public String error = "";
        public long startedAt;

        public Snapshot copy() {
            Snapshot p = new Snapshot();
            p.op = op;
            p.phase = phase;
            p.done = done;
            p.total = total;
            p.message = message;
            p.currentAddress = currentAddress;
            p.success = success;
            p.cancelled = cancelled;
            p.error = error;
            p.startedAt = startedAt;
            return p;
        }

        public boolean isRunning() {
            return phase == Phase.RUNNING;
        }

        /** Overall progress 0..100 (0 when the length is unknown). */
        public int percent() {
            if (phase == Phase.FINISHED) return 100;
            return total <= 0 ? 0 : Math.min(100, 100 * done / total);
        }

        public long elapsedMs() {
            return startedAt == 0 ? 0 : System.currentTimeMillis() - startedAt;
        }
    }

    /** One balance-refresh result (address -> rendered strings, mapped into the UI's rows). */
    public static final class Balance {
        public String balance = "";
        public String pending = "";
        public boolean error;
    }

    public interface Listener {
        void onProgress(Snapshot snapshot);

        void onFinished(Snapshot snapshot);
    }

    private static WalletOps instance;

    /** Posts listener callbacks to the main thread (a direct executor in unit tests). */
    private final Executor main;
    private final List<Listener> listeners = new ArrayList<>();
    private final AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private final Map<String, Balance> balances = new ConcurrentHashMap<>();
    private volatile Snapshot state = new Snapshot();

    WalletOps(Executor main) {
        this.main = main;
    }

    /** App instance: listeners are always called on the main thread. */
    public static synchronized WalletOps get() {
        if (instance == null) {
            Handler main = new Handler(Looper.getMainLooper());
            instance = new WalletOps(runnable -> main.post(runnable));
        }
        return instance;
    }

    public void addListener(Listener l) {
        if (l == null) return;
        synchronized (listeners) {
            if (!listeners.contains(l)) listeners.add(l);
        }
    }

    public void removeListener(Listener l) {
        synchronized (listeners) {
            listeners.remove(l);
        }
    }

    private List<Listener> snapshotListeners() {
        synchronized (listeners) {
            return new ArrayList<>(listeners);
        }
    }

    // ---- state (any thread) ----

    /** A defensive copy of the current state; safe to keep and read. */
    public Snapshot snapshot() {
        return state.copy();
    }

    public boolean isBusy() {
        return state.phase == Phase.RUNNING;
    }

    /** The running op, or null when idle/finished. */
    public Op runningOp() {
        Snapshot s = state;
        return s.phase == Phase.RUNNING ? s.op : null;
    }

    /** Set by the Batalkan button (dialog + notification) or the fragment teardown of an auto refresh. */
    public boolean isCancelled() {
        return cancelFlag.get();
    }

    public void cancel() {
        cancelFlag.set(true);
    }

    // ---- service-side API (single worker thread while running) ----

    /**
     * Starts an op: resets the cancel flag, clears stale balance results and publishes RUNNING.
     * Returns the (mutable) snapshot the worker should update and re-publish.
     */
    public Snapshot begin(Op op, int total) {
        cancelFlag.set(false);
        balances.clear();
        Snapshot s = new Snapshot();
        s.op = op;
        s.phase = Phase.RUNNING;
        s.total = total;
        s.startedAt = System.currentTimeMillis();
        publish(s);
        return s;
    }

    /** Stores a defensive copy of the worker's snapshot and notifies listeners on the main thread. */
    public void publish(Snapshot snapshot) {
        Snapshot copy = snapshot.copy();
        state = copy;
        for (Listener l : snapshotListeners()) main.execute(() -> l.onProgress(copy));
    }

    /** Marks the op FINISHED and notifies listeners on the main thread. */
    public void finish(Snapshot snapshot) {
        snapshot.phase = Phase.FINISHED;
        Snapshot copy = snapshot.copy();
        state = copy;
        for (Listener l : snapshotListeners()) main.execute(() -> l.onFinished(copy));
    }

    // ---- balance-refresh results (service writes, UI reads) ----

    public void putBalance(String address, Balance b) {
        if (address != null && b != null) balances.put(address, b);
    }

    /** A copy of the address -> balance results collected so far (only REFRESH_BALANCES fills it). */
    public Map<String, Balance> balancesSnapshot() {
        return new LinkedHashMap<>(balances);
    }
}
