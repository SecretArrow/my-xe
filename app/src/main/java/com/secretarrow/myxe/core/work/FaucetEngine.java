package com.secretarrow.myxe.core.work;

import android.content.Context;

import com.secretarrow.myxe.R;

import com.google.gson.JsonObject;
import com.secretarrow.myxe.core.log.LogCategory;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogLevel;
import com.secretarrow.myxe.core.log.LogStore;
import com.secretarrow.myxe.core.net.ApiException;
import com.secretarrow.myxe.core.net.Http;
import com.secretarrow.myxe.core.net.RateLimitedException;
import com.secretarrow.myxe.core.net.XeApi;
import com.secretarrow.myxe.core.wallet.WalletEntry;
import com.secretarrow.myxe.core.wallet.WalletStore;

import java.math.BigInteger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Faucet runner (port of faucet.js + the requested airplane-mode workflow):
 * for each wallet, request the faucet until the per-wallet count or a 429; on a 429 with airplane
 * mode enabled, cycle airplane mode (fresh IP), wait for the signal, then continue with the next
 * wallet; after the last wallet, loop back to index 0 until stopped.
 */
public final class FaucetEngine extends Engine {
    public interface StateSink {
        /** Called whenever the "next wallet index" changes (for resume-after-kill). */
        void onNextWallet(int nextIndex);
    }

    private static final int PARALLEL_BATCH = 25;
    private final WalletStore store;
    private final StateSink stateSink;
    private final int resumeIndex;
    private final Http http;
    private final XeApi api;
    private final NetworkMonitor network;
    private final AirplaneManager airplane;
    private final boolean parallel;
    private final int requestsPerWallet;
    private final long delayMs;
    private final boolean loop;
    private final boolean airplaneEnabled;
    private final boolean balanceTargetEnabled;
    private final BigInteger balanceTarget; // micro units, null when the option is off
    private final long requestTimeoutMs;

    public FaucetEngine(Context context, AppConfig config, LogStore logs, EngineListener listener,
                        WalletStore store, StateSink stateSink, int resumeIndex) {
        super(context, config, logs, listener);
        this.store = store;
        this.stateSink = stateSink;
        this.resumeIndex = Math.max(0, resumeIndex);
        this.requestsPerWallet = Math.max(0, config.faucetRequestsPerWallet());
        this.delayMs = Math.max(0, config.faucetDelayMs());
        this.loop = config.faucetLoop();
        this.airplaneEnabled = config.airplaneEnabled();
        this.balanceTargetEnabled = config.balanceTargetEnabled();
        this.balanceTarget = this.balanceTargetEnabled
                ? FaucetPolicy.targetMicro(config.balanceTargetAmount())
                : null;
        this.parallel = config.parallelBatches() && !airplaneEnabled;
        this.requestTimeoutMs = config.requestTimeoutSeconds() * 1000L;
        List<String> proxies = config.proxyEnabled() ? config.proxyLines() : new ArrayList<>();
        this.http = Http.create(config.userAgent(), requestTimeoutMs, proxies);
        this.api = new XeApi(http, config.baseUrl(), config.faucetUrl(), config.asset());
        this.network = new NetworkMonitor(context);
        this.airplane = new AirplaneManager(context, config.airplaneMethod(), http, network,
                config.baseUrl() + "/api/node", config.ipCheckUrl(), config.airplaneOnSeconds(),
                config.networkTimeoutSeconds(), config.requireNewIp(), config.maxIpRetries(), config.toggleWifi());
        progress.type = RunType.FAUCET;
        progress.requestsPerWallet = requestsPerWallet;
    }

    @Override
    public void run() {
        progress.startedAt = System.currentTimeMillis();
        try {
            runInternal();
        } catch (Throwable t) {
            log(LogLevel.ERROR, LogCategory.SYSTEM, "Faucet error", String.valueOf(t.getMessage()));
            finished(RunProgress.Phase.FINISHED, "Error: " + t.getMessage());
        }
    }

    private void runInternal() {
        List<WalletEntry> wallets = store.load();
        if (wallets.isEmpty()) {
            log(LogLevel.ERROR, LogCategory.WALLET, "Tidak ada wallet", "Buat atau impor wallet terlebih dahulu.");
            finished(RunProgress.Phase.FINISHED, "Tidak ada wallet");
            return;
        }
        progress.walletCount = wallets.size();
        if (airplaneEnabled) {
            if (airplane.isAvailable()) {
                log(LogLevel.INFO, LogCategory.AIRPLANE, "Airplane mode siap", "Metode: " + airplane.getMethod().label
                        + " | jeda ON " + config.airplaneOnSeconds() + "s | cek IP baru: " + (config.requireNewIp() ? "ya" : "tidak"));
            } else {
                log(LogLevel.WARN, LogCategory.AIRPLANE, "Airplane mode tidak tersedia", airplane.unavailableReason()
                        + ". Rate limit akan menghentikan proses.");
            }
        }
        log(LogLevel.INFO, LogCategory.FAUCET, "Faucet dimulai", "Wallet: " + wallets.size() + " | request/wallet: "
                + (requestsPerWallet == 0 ? "sampai rate limit" : requestsPerWallet) + " | delay " + delayMs + " ms"
                + " | loop " + (loop ? "ya" : "tidak") + " | proxy " + (http.hasProxies() ? http.proxyCount() + " (round-robin)" : "off")
                + (balanceTargetEnabled ? " | target saldo " + formatMicro(balanceTarget) + " per wallet (lanjut wallet yang sama)" : " | per IP per wallet"));

        update(RunProgress.Phase.PREPARING, "Menyiapkan…");
        int index = Math.min(resumeIndex, wallets.size() - 1);
        int round = 0;
        long requestsThisRound = 0;
        if (resumeIndex > 0) log(LogLevel.INFO, LogCategory.FAUCET, "Melanjutkan", "Mulai dari wallet index " + resumeIndex);
        while (!cancelled) {
            if (index >= wallets.size()) {
                if (!loop) break;
                if (balanceTargetEnabled && requestsThisRound == 0 && round > 0) {
                    log(LogLevel.INFO, LogCategory.FAUCET, "Target saldo tercapai", context.getString(R.string.balance_target_done));
                    break;
                }
                index = 0;
                round++;
                progress.round = round;
                requestsThisRound = 0;
                log(LogLevel.INFO, LogCategory.FAUCET, "Kembali ke index 0", "Putaran " + (round + 1) + " dimulai");
            }
            boolean rateLimited;
            if (parallel) {
                int end = Math.min(wallets.size(), index + PARALLEL_BATCH);
                rateLimited = runBatch(wallets, index, end);
                index = end;
            } else {
                WalletEntry w = wallets.get(index);
                WalletOutcome oc = processWallet(w, index);
                rateLimited = oc.rateLimited;
                requestsThisRound += oc.requestsMade;
                // With a balance target the SAME wallet keeps going after an IP change;
                // otherwise the next wallet is up (per IP per wallet).
                if (!(rateLimited && FaucetPolicy.continueSameWalletAfterCycle(balanceTargetEnabled))) index++;
            }
            if (stateSink != null) stateSink.onNextWallet(index >= wallets.size() && loop ? 0 : index);
            if (cancelled) break;
            if (rateLimited) {
                if (!airplaneEnabled || !airplane.isAvailable()) {
                    log(LogLevel.WARN, LogCategory.FAUCET, "Berhenti: rate limit", "Airplane mode nonaktif/tidak tersedia; proses dihentikan seperti faucet.js.");
                    finished(RunProgress.Phase.FINISHED, "Rate limit (429)");
                    return;
                }
                update(RunProgress.Phase.AIRPLANE, "Rate limit — mengganti IP…");
                AirplaneManager.CycleResult cr = airplane.cycle(msg -> log(LogLevel.INFO, LogCategory.AIRPLANE, "Airplane mode", msg), cancelledFlag());
                if (cancelled) break;
                progress.cycles++;
                if (!cr.ok) {
                    emit(LogEntry.of(LogLevel.ERROR, LogCategory.AIRPLANE, "Siklus airplane mode gagal", cr.error == null ? "unknown" : cr.error)
                            .detail("Percobaan", cr.attempts, "Durasi", formatDuration(cr.durationMs), "Metode", airplane.getMethod().label));
                    finished(RunProgress.Phase.FINISHED, "Airplane mode gagal: " + cr.error);
                    return;
                }
                emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.AIRPLANE, "IP baru siap", "Jaringan kembali, lanjut ke wallet berikutnya.")
                        .detail("IP sebelum", cr.ipBefore == null ? "-" : cr.ipBefore, "IP sesudah", cr.ipAfter == null ? "-" : cr.ipAfter,
                                "Percobaan", cr.attempts, "Metode", airplane.getMethod().label, "Durasi", formatDuration(cr.durationMs)));
                progress.ipBefore = cr.ipBefore == null ? "" : cr.ipBefore;
                progress.ipAfter = cr.ipAfter == null ? "" : cr.ipAfter;
            }
        }
        String summary = "Sukses " + progress.success + " | gagal " + progress.failed + " | rate limit " + progress.rateLimited
                + " | siklus IP " + progress.cycles + " | durasi " + formatDuration(progress.elapsedMs());
        log(cancelled ? LogLevel.WARN : LogLevel.INFO, LogCategory.FAUCET, cancelled ? "Faucet dihentikan" : "Faucet selesai", summary);
        finished(RunProgress.Phase.FINISHED, cancelled ? "Dihentikan pengguna" : "Selesai");
    }

    /** Processes a batch of wallets concurrently (PARALEL=true); returns true when a 429 hit the batch. */
    private boolean runBatch(List<WalletEntry> wallets, int start, int end) {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(PARALLEL_BATCH, end - start));
        AtomicBoolean limited = new AtomicBoolean(false);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = start; i < end; i++) {
            final int idx = i;
            final WalletEntry w = wallets.get(i);
            futures.add(pool.submit(() -> {
                if (limited.get() || cancelled) return;
                if (processWallet(w, idx).rateLimited) limited.set(true);
            }));
        }
        pool.shutdown();
        try {
            pool.awaitTermination(24, TimeUnit.HOURS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (Future<?> f : futures) f.cancel(true);
        return limited.get();
    }

    /** Per-wallet result of the sequential faucet loop. */
    public static final class WalletOutcome {
        public boolean rateLimited;
        public boolean targetReached;
        public int requestsMade;
        public BigInteger balance = BigInteger.ZERO;
    }

    /**
     * Requests the faucet for one wallet. With the balance-target option on, the loop keeps going
     * for this wallet (including after an airplane cycle) until balance >= target or the per-wallet
     * request cap is reached; the balance is re-read after every successful grant.
     */
    private WalletOutcome processWallet(WalletEntry w, int index) {
        WalletOutcome oc = new WalletOutcome();
        if (cancelled) return oc;
        progress.walletIndex = index;
        progress.currentWallet = w.name == null ? ("wallet-" + (index + 1)) : w.name;
        progress.currentAddress = w.address;
        progress.requestIndex = 0;
        String name = progress.currentWallet;
        String capText = requestsPerWallet == 0 ? "∞" : String.valueOf(requestsPerWallet);

        BigInteger current = BigInteger.ZERO;
        if (balanceTarget != null) {
            try {
                current = api.getBalance(w.address).balance;
                oc.balance = current;
            } catch (Exception e) {
                emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET, name + " — cek saldo gagal", String.valueOf(e.getMessage()))
                        .wallet(w.index, name, w.address).detail("Error", String.valueOf(e.getMessage())));
            }
        }
        progress.balanceCurrent = formatMicro(current);
        progress.balanceTarget = balanceTarget == null ? "" : formatMicro(balanceTarget);

        emit(LogEntry.of(LogLevel.INFO, LogCategory.FAUCET, "[" + (index + 1) + "/" + progress.walletCount + "] " + name,
                w.address + (balanceTargetEnabled ? " | saldo " + formatMicro(current) + " / target " + formatMicro(balanceTarget) : ""))
                .wallet(w.index, name, w.address));

        // Already funded to the target? Skip straight to the next wallet.
        if (FaucetPolicy.targetReached(current, balanceTarget)) {
            oc.targetReached = true;
            progress.balanceCurrent = formatMicro(current);
            update(RunProgress.Phase.REQUESTING, name + ": " + context.getString(R.string.balance_already_met)
                    + " (" + formatMicro(current) + " ≥ " + formatMicro(balanceTarget) + ")");
            return oc;
        }

        update(RunProgress.Phase.REQUESTING, requestLabel(name, 0, capText));
        while (!cancelled) {
            if (!awaitResume()) break;
            int r = oc.requestsMade + 1;
            if (!FaucetPolicy.shouldRequestMore(current, balanceTarget, oc.requestsMade, requestsPerWallet)) break;
            progress.requestIndex = oc.requestsMade;
            update(RunProgress.Phase.REQUESTING, requestLabel(name, r, capText));
            String label = "request " + r + "/" + capText;
            long start = System.currentTimeMillis();
            boolean success = false;
            try {
                JsonObject res = api.requestFaucet(w.address);
                progress.success++;
                success = true;
                progress.requestIndex = r;
                String amount = res.has("amount") ? res.get("amount").toString().replace("\"", "") : "?";
                String tx = res.has("tx_hash") ? res.get("tx_hash").getAsString() : "?";
                emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.FAUCET, name + " — sent", "Faucet terkirim: " + amount + " " + config.asset()
                        + (res.has("asset") ? " (" + res.get("asset").getAsString() + ")" : "") + "  tx " + WalletEntry.shortHex(tx, 10, 6))
                        .wallet(w.index, name, w.address).detail("Request", label, "Amount", amount, "tx_hash", tx, "URL", config.faucetUrl())
                        .http(200, System.currentTimeMillis() - start));
            } catch (RateLimitedException ex) {
                progress.rateLimited++;
                oc.rateLimited = true;
                emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET, name + " — rate limited (429)",
                        ex.retryAfterSeconds > 0 ? "Coba lagi dalam " + RateLimitedException.formatRetry(ex.retryAfterSeconds) + " (" + ex.retryAfterSeconds + "s)" : "Server membatasi request.")
                        .wallet(w.index, name, w.address).detail("Request", label, "Retry-After", ex.retryAfterSeconds > 0 ? ex.retryAfterSeconds + "s" : "-",
                                "URL", config.faucetUrl()).http(429, System.currentTimeMillis() - start));
                break;
            } catch (ApiException ex) {
                progress.failed++;
                emit(LogEntry.of(LogLevel.ERROR, LogCategory.FAUCET, name + " — gagal", "HTTP " + ex.status + (ex.getMessage() != null && ex.getMessage().contains("—") ? " — " + ex.getMessage().substring(ex.getMessage().indexOf("—") + 1).trim() : ""))
                        .wallet(w.index, name, w.address).detail("Request", label, "HTTP", ex.status, "Error", ex.getMessage(), "URL", config.faucetUrl())
                        .http(ex.status, System.currentTimeMillis() - start));
            } catch (IOException ex) {
                progress.failed++;
                String msg = ex instanceof java.net.SocketTimeoutException ? "request timed out after " + requestTimeoutMs + "ms" : String.valueOf(ex.getMessage());
                emit(LogEntry.of(LogLevel.ERROR, LogCategory.FAUCET, name + " — gagal", msg)
                        .wallet(w.index, name, w.address).detail("Request", label, "Error", msg, "URL", config.faucetUrl())
                        .http(0, System.currentTimeMillis() - start));
            }
            oc.requestsMade = r;
            // Re-read the balance after a successful grant so the target check uses real data.
            if (success && balanceTarget != null) {
                try {
                    current = api.getBalance(w.address).balance;
                    oc.balance = current;
                } catch (Exception e) {
                    emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET, name + " — cek saldo gagal", String.valueOf(e.getMessage()))
                            .wallet(w.index, name, w.address));
                }
            }
            progress.balanceCurrent = formatMicro(current);
            update(RunProgress.Phase.REQUESTING, requestLabel(name, r, capText) + (success ? " ✓" : ""));
            push();
            boolean last = FaucetPolicy.shouldRequestMore(current, balanceTarget, oc.requestsMade, requestsPerWallet);
            if (!last || oc.rateLimited) break;
            if (delayMs > 0 && !sleep(delayMs)) break;
        }
        if (balanceTarget != null && FaucetPolicy.targetReached(current, balanceTarget)) {
            oc.targetReached = true;
            emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.FAUCET, name + " — target saldo tercapai",
                    formatMicro(current) + " ≥ " + formatMicro(balanceTarget)).wallet(w.index, name, w.address)
                    .detail("Saldo", current, "Target", balanceTarget, "Request", oc.requestsMade));
        }
        return oc;
    }

    private static String requestLabel(String name, int r, String capText) {
        return name + ": request " + r + "/" + capText;
    }
}
