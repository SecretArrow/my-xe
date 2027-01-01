package com.secretarrow.myxe.core.work;

import android.content.Context;

import com.secretarrow.myxe.core.log.LogCategory;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogLevel;
import com.secretarrow.myxe.core.log.LogStore;

import java.math.BigInteger;
import java.util.Locale;
import java.util.Random;
import java.util.function.BooleanSupplier;

/** Shared plumbing for the faucet/send engines: cancellation, pause, logging, progress. */
public abstract class Engine implements Runnable {
    protected final Context context;
    protected final AppConfig config;
    protected final LogStore logs;
    protected final EngineListener listener;
    protected final RunProgress progress = new RunProgress();
    protected volatile boolean cancelled;
    protected volatile boolean paused;
    protected volatile boolean finished;

    Engine(Context context, AppConfig config, LogStore logs, EngineListener listener) {
        this.context = context.getApplicationContext();
        this.config = config;
        this.logs = logs;
        this.listener = listener;
    }

    void cancel() {
        cancelled = true;
    }

    void pause() {
        paused = true;
    }

    void resume() {
        paused = false;
        synchronized (this) {
            notifyAll();
        }
    }

    boolean isPaused() {
        return paused;
    }

    /** Blocks while paused; returns false when the engine was cancelled meanwhile. */
    protected boolean awaitResume() {
        while (paused && !cancelled) {
            synchronized (this) {
                try {
                    wait(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return !cancelled;
    }

    protected boolean isCancelled() {
        return cancelled;
    }

    protected BooleanSupplier cancelledFlag() {
        return this::isCancelled;
    }

    /** Sleeps up to ms (in 100ms steps) unless cancelled; returns false when cancelled. */
    protected boolean sleep(long ms) {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (cancelled) return false;
            if (!awaitResume()) return false;
            try {
                Thread.sleep(Math.max(1, Math.min(100, until - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cancelled;
    }

    protected LogEntry log(LogLevel level, LogCategory category, String title, String message) {
        LogEntry e = LogEntry.of(level, category, title, message);
        return emit(e);
    }

    protected LogEntry emit(LogEntry e) {
        logs.add(e);
        listener.onLog(e);
        return e;
    }

    protected void update(RunProgress.Phase phase, String message) {
        progress.phase = phase;
        progress.message = message == null ? "" : message;
        listener.onProgress(progress.copy());
    }

    protected void push() {
        listener.onProgress(progress.copy());
    }

    protected void finished(RunProgress.Phase phase, String reason) {
        if (finished) return;
        finished = true;
        progress.phase = phase;
        progress.endReason = reason == null ? "" : reason;
        progress.message = reason == null ? "" : reason;
        listener.onProgress(progress.copy());
        listener.onFinished(progress.copy());
    }

    // ---- shared formatting (port of send.js helpers) ----

    public static final int ACCOUNT_DECIMALS = 6;

    public static String formatMicro(BigInteger micro) {
        BigInteger abs = micro.abs();
        BigInteger whole = abs.divide(BigInteger.TEN.pow(ACCOUNT_DECIMALS));
        String frac = abs.mod(BigInteger.TEN.pow(ACCOUNT_DECIMALS)).toString();
        StringBuilder sb = new StringBuilder(ACCOUNT_DECIMALS);
        for (int i = frac.length(); i < ACCOUNT_DECIMALS; i++) sb.append('0');
        sb.append(frac);
        String trimmed = sb.toString().replaceAll("0+$", "");
        if (trimmed.endsWith(".")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        String out = whole + (trimmed.isEmpty() ? "" : "." + trimmed);
        return (micro.signum() < 0 ? "-" : "") + out;
    }

    static String formatPct(int bps) {
        return String.format(Locale.ROOT, "%.2f%%", bps / 100.0);
    }

    public static String formatDuration(long ms) {
        long s = ms / 1000;
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long sec = s % 60;
        if (h > 0) return String.format(Locale.ROOT, "%dh %02dm %02ds", h, m, sec);
        if (m > 0) return String.format(Locale.ROOT, "%dm %02ds", m, sec);
        return sec + "s";
    }

    static final Random RANDOM = new Random();

    static int randomInt(int minInclusive, int maxExclusive) {
        return minInclusive + RANDOM.nextInt(Math.max(1, maxExclusive - minInclusive));
    }
}
