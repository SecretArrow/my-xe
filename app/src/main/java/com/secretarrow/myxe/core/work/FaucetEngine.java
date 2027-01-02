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
import com.secretarrow.myxe.core.net.Ua;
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
    /** Lanjut hanya setelah sukses (auto_next_on_success): verify every grant on-chain before moving on. */
    private final boolean autoNext;
    /** Auto-next wallet setelah gagal berulang: skip ke wallet berikutnya setelah N gagal berturut-turut; 0 = nonaktif. */
    private final int maxConsecutiveFailures;
    /** Per-action wall-clock deadline in ms (action_max_seconds or the 120 s automatic value). */
    private final long actionDeadlineMs;
    private final PauseGate gate = new PauseGate();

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
        this.autoNext = config.autoNextOnSuccess();
        this.maxConsecutiveFailures = Math.max(0, config.maxConsecutiveFailures());
        long actionSeconds = config.actionMaxSeconds() > 0 ? config.actionMaxSeconds() : AppConfig.ACTION_TIMEOUT_AUTO_SECONDS;
        this.actionDeadlineMs = actionSeconds * 1000L;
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
    void pause() {
        super.pause();
        gate.pause();
    }

    @Override
    void resume() {
        super.resume();
        gate.resume();
    }

    /**
     * Pause boundary: while the run is paused, reports {@link RunProgress.Phase#PAUSED} with the
     * paused message and blocks (a cancel still breaks out immediately); on resume the previous
     * phase and message are restored and the engine continues exactly where it was. Returns false
     * when the engine was cancelled or interrupted meanwhile.
     */
    private boolean pausePoint() {
        if (cancelled) return false;
        if (!gate.isPaused()) return true;
        RunProgress.Phase phase = progress.phase;
        String message = progress.message;
        update(RunProgress.Phase.PAUSED, context.getString(R.string.run_paused_message));
        gate.awaitIfPaused();
        if (cancelled || Thread.currentThread().isInterrupted()) return false;
        update(phase, message);
        return true;
    }

    /** Pause-aware delay (100ms steps): blocks with the paused status shown while the run is paused. */
    private boolean pauseSleep(long ms) {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (!pausePoint()) return false;
            try {
                Thread.sleep(Math.max(1L, Math.min(100L, until - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cancelled;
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
                + " | aksi maks " + (actionDeadlineMs / 1000) + "s | auto-next " + (autoNext ? "ya" : "tidak")
                + " | auto-next gagal " + (maxConsecutiveFailures > 0 ? maxConsecutiveFailures + " kali" : "off")
                + (balanceTargetEnabled ? " | target saldo " + formatMicro(balanceTarget) + " per wallet (lanjut wallet yang sama)" : " | per IP per wallet"));

        update(RunProgress.Phase.PREPARING, "Menyiapkan…");
        int index = Math.min(resumeIndex, wallets.size() - 1);
        int round = 0;
        long requestsThisRound = 0;
        // Requests already made for the upcoming wallet (a 429 probe credit); consumed once.
        int alreadyMade = 0;
        if (resumeIndex > 0) log(LogLevel.INFO, LogCategory.FAUCET, "Mulai dari index", "Proses dimulai dari wallet index " + resumeIndex);
        while (!cancelled) {
            if (!pausePoint()) break; // pause before each wallet iteration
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
            FaucetPolicy.RateLimitRoute route = null;
            if (parallel) {
                int end = Math.min(wallets.size(), index + PARALLEL_BATCH);
                rateLimited = runBatch(wallets, index, end);
                index = end;
            } else {
                WalletOutcome oc = processWallet(wallets, index, alreadyMade, true);
                rateLimited = oc.rateLimited;
                route = oc.route;
                requestsThisRound += oc.requestsMade + oc.probeRequestsMade;
                if (rateLimited && route == FaucetPolicy.RateLimitRoute.ADDRESS) {
                    // 429 = per-address limit: NO airplane cycle; this wallet is done for the round
                    // and will be revisited next round (also in balance-target mode).
                    log(LogLevel.INFO, LogCategory.FAUCET, "429 = batasan per-address", "429 = batasan per-address → lanjut wallet berikutnya");
                    int nextIndex = oc.probeNextIndex >= 0 ? oc.probeNextIndex : index + 1;
                    if (oc.probeRequestsMade > 0 && (loop || nextIndex == index + 1)) {
                        // The probe request already succeeded for the next wallet — credit it there.
                        index = nextIndex;
                        alreadyMade = oc.probeRequestsMade;
                    } else {
                        index++;
                        alreadyMade = 0;
                    }
                } else {
                    // With a balance target the SAME wallet keeps going after an IP change;
                    // otherwise the next wallet is up (per IP per wallet).
                    if (!(rateLimited && FaucetPolicy.continueSameWalletAfterCycle(balanceTargetEnabled))) index++;
                    alreadyMade = 0;
                }
            }
            if (stateSink != null) stateSink.onNextWallet(index >= wallets.size() && loop ? 0 : index);
            if (cancelled) break;
            if (rateLimited && route != FaucetPolicy.RateLimitRoute.ADDRESS) {
                log(LogLevel.WARN, LogCategory.FAUCET, "429 = batasan per-IP", "429 = batasan per-IP → siklus mode pesawat");
                if (!airplaneEnabled || !airplane.isAvailable()) {
                    log(LogLevel.WARN, LogCategory.FAUCET, "Berhenti: rate limit", "Airplane mode nonaktif/tidak tersedia; proses dihentikan seperti faucet.js.");
                    finished(RunProgress.Phase.FINISHED, "Rate limit (429)");
                    return;
                }
                if (!pausePoint()) break; // pause before the airplane cycle steps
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
                if (!pausePoint()) break; // pause after the airplane cycle, before the next wallet
            }
        }
        String summary = "Sukses " + progress.success + " | gagal " + progress.failed + " | rate limit " + progress.rateLimited
                + " | siklus IP " + progress.cycles + (progress.skipped > 0 ? " | dilewati " + progress.skipped : "")
                + " | durasi " + formatDuration(progress.elapsedMs());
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
            futures.add(pool.submit(() -> {
                if (limited.get() || cancelled) return;
                // Parallel mode: no 429 probe (the batch itself would duplicate the probed request).
                if (processWallet(wallets, idx, 0, false).rateLimited) limited.set(true);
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
        /** Classification of the 429 (ADDRESS/IP); null when unclassified → airplane cycle. */
        public FaucetPolicy.RateLimitRoute route;
        /** Wallet that received the probe request (-1 when none). */
        public int probeNextIndex = -1;
        /** Requests the probe already made for {@link #probeNextIndex} (0 or 1). */
        public int probeRequestsMade;
        public boolean targetReached;
        public int requestsMade;
        public BigInteger balance = BigInteger.ZERO;
    }

    /**
     * Requests the faucet for one wallet. With the balance-target option on, the loop keeps going
     * for this wallet (including after an airplane cycle) until balance >= target or the per-wallet
     * request cap is reached; the balance is re-read after every successful grant. Every request
     * uses the wallet's deterministic user agent ({@link Ua#forWallet}); each attempt is bounded by
     * the per-action deadline, and with auto-next-on-success a grant is only counted after the
     * on-chain balance actually reflects it.
     *
     * @param wallets             the full wallet list (for the 429 probe of the next wallet)
     * @param index               this wallet's index
     * @param requestsAlreadyMade requests already made for this wallet (a probe credit)
     * @param allowProbe          whether a 429 may be classified by probing the next wallet
     *                            (sequential mode only)
     */
    private WalletOutcome processWallet(List<WalletEntry> wallets, int index, int requestsAlreadyMade, boolean allowProbe) {
        WalletEntry w = wallets.get(index);
        WalletOutcome oc = new WalletOutcome();
        oc.requestsMade = requestsAlreadyMade;
        if (cancelled) return oc;
        String ua = Ua.forWallet(w.address);
        progress.walletIndex = index;
        progress.currentWallet = w.name == null ? ("wallet-" + (index + 1)) : w.name;
        progress.currentAddress = w.address;
        progress.requestIndex = requestsAlreadyMade;
        String name = progress.currentWallet;
        String capText = requestsPerWallet == 0 ? "∞" : String.valueOf(requestsPerWallet);
        // Consecutive (non-429) failures of THIS wallet; reset on any success and when the engine
        // moves to another wallet (processWallet is entered fresh per wallet — see auto-next below).
        int consecutiveFailures = 0;

        BigInteger current = BigInteger.ZERO;
        if (balanceTarget != null) {
            try {
                current = api.getBalance(w.address, ua).balance;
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

        update(RunProgress.Phase.REQUESTING, requestLabel(name, requestsAlreadyMade, capText));
        while (!cancelled) {
            if (!pausePoint()) break; // pause before each faucet request
            int r = oc.requestsMade + 1;
            if (!FaucetPolicy.shouldRequestMore(current, balanceTarget, oc.requestsMade, requestsPerWallet)) break;
            progress.requestIndex = oc.requestsMade;
            update(RunProgress.Phase.REQUESTING, requestLabel(name, r, capText));
            String label = "request " + r + "/" + capText;
            long start = System.currentTimeMillis();
            boolean success = false;
            try {
                JsonObject res = api.requestFaucet(w.address, ua);
                long attemptMs = System.currentTimeMillis() - start;
                if (attemptMs > actionDeadlineMs) {
                    // The in-flight HTTP call finished on its own, but the per-action window is over.
                    progress.failed++;
                    emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET, name + " — waktu aksi habis",
                            "waktu aksi habis (" + (actionDeadlineMs / 1000) + "s)")
                            .wallet(w.index, name, w.address)
                            .detail("Request", label, "Durasi", formatDuration(attemptMs), "URL", config.faucetUrl())
                            .http(200, attemptMs));
                } else {
                    BigInteger granted = FaucetPolicy.grantedMicro(res == null ? null : res.get("amount"));
                    String amount = res != null && res.has("amount") ? res.get("amount").toString().replace("\"", "") : "?";
                    String tx = res != null && res.has("tx_hash") ? res.get("tx_hash").getAsString() : "?";
                    emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.FAUCET, name + " — sent", "Faucet terkirim: " + amount + " " + config.asset()
                            + (res != null && res.has("asset") ? " (" + res.get("asset").getAsString() + ")" : "") + "  tx " + WalletEntry.shortHex(tx, 10, 6))
                            .wallet(w.index, name, w.address).detail("Request", label, "Amount", amount, "tx_hash", tx, "URL", config.faucetUrl())
                            .http(200, attemptMs));
                    progress.requestIndex = r;
                    if (autoNext) {
                        // Lanjut hanya setelah sukses: confirm the grant on-chain before counting it.
                        update(RunProgress.Phase.REQUESTING, name + ": menunggu konfirmasi saldo…");
                        BigInteger confirmed = awaitBalanceIncrease(w, ua, current, granted, start + actionDeadlineMs);
                        if (confirmed == null) {
                            if (cancelled) break;
                            long waited = (System.currentTimeMillis() - start) / 1000;
                            progress.failed++;
                            emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET, name + " — aksi tidak terkonfirmasi",
                                    "aksi tidak terkonfirmasi dalam " + waited + "s")
                                    .wallet(w.index, name, w.address)
                                    .detail("Request", label, "Tunggu", waited + "s", "URL", config.faucetUrl())
                                    .http(200, System.currentTimeMillis() - start));
                            break; // move on: no infinite retries
                        }
                        progress.success++;
                        success = true;
                        current = confirmed;
                    } else {
                        progress.success++;
                        success = true;
                    }
                }
            } catch (RateLimitedException ex) {
                progress.rateLimited++;
                oc.rateLimited = true;
                emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET, name + " — rate limited (429)",
                        ex.retryAfterSeconds > 0 ? "Coba lagi dalam " + RateLimitedException.formatRetry(ex.retryAfterSeconds) + " (" + ex.retryAfterSeconds + "s)" : "Server membatasi request.")
                        .wallet(w.index, name, w.address).detail("Request", label, "Retry-After", ex.retryAfterSeconds > 0 ? ex.retryAfterSeconds + "s" : "-",
                                "URL", config.faucetUrl()).http(429, System.currentTimeMillis() - start));
                oc.route = classifyRateLimit(ex, wallets, index, allowProbe);
                break;
            } catch (ApiException ex) {
                progress.failed++;
                emit(LogEntry.of(LogLevel.ERROR, LogCategory.FAUCET, name + " — gagal", "HTTP " + ex.status + (ex.getMessage() != null && ex.getMessage().contains("—") ? " — " + ex.getMessage().substring(ex.getMessage().indexOf("—") + 1).trim() : ""))
                        .wallet(w.index, name, w.address).detail("Request", label, "HTTP", ex.status, "Error", ex.getMessage(), "URL", config.faucetUrl())
                        .http(ex.status, System.currentTimeMillis() - start));
            } catch (IOException ex) {
                progress.failed++;
                String msg = ex instanceof java.net.SocketTimeoutException
                        ? "request timed out after " + requestTimeoutMs + "ms — jika sering terjadi, naikkan 'Request timeout' di Setelan"
                        : String.valueOf(ex.getMessage());
                emit(LogEntry.of(LogLevel.ERROR, LogCategory.FAUCET, name + " — gagal", msg)
                        .wallet(w.index, name, w.address).detail("Request", label, "Error", msg, "URL", config.faucetUrl())
                        .http(0, System.currentTimeMillis() - start));
            }
            oc.requestsMade = r;
            // Re-read the balance after a successful grant so the target check uses real data
            // (the auto-next path already confirmed it on-chain).
            if (success && balanceTarget != null && !autoNext) {
                try {
                    current = api.getBalance(w.address, ua).balance;
                    oc.balance = current;
                } catch (Exception e) {
                    emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET, name + " — cek saldo gagal", String.valueOf(e.getMessage()))
                            .wallet(w.index, name, w.address));
                }
            }
            progress.balanceCurrent = formatMicro(current);
            update(RunProgress.Phase.REQUESTING, requestLabel(name, r, capText) + (success ? " ✓" : ""));
            push();
            if (success) {
                consecutiveFailures = 0;
            } else if (!oc.rateLimited) {
                // 429 routes separately (probe of the next wallet / airplane cycle) and never counts here.
                consecutiveFailures++;
                if (FaucetPolicy.shouldSkipWallet(consecutiveFailures, maxConsecutiveFailures)) {
                    progress.skipped++;
                    emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET,
                            name + " gagal " + consecutiveFailures + " kali berturut-turut",
                            "Auto next wallet — lanjut ke wallet berikutnya (batas: " + maxConsecutiveFailures + " kali gagal)")
                            .wallet(w.index, name, w.address)
                            .detail("Gagal berturut-turut", consecutiveFailures, "Batas", maxConsecutiveFailures));
                    break; // the outer loop advances to the next wallet (loop/round handling unchanged)
                }
            }
            boolean last = FaucetPolicy.shouldRequestMore(current, balanceTarget, oc.requestsMade, requestsPerWallet);
            if (!last || oc.rateLimited) break;
            if (delayMs > 0 && !pauseSleep(delayMs)) break;
        }
        if (balanceTarget != null && FaucetPolicy.targetReached(current, balanceTarget)) {
            oc.targetReached = true;
            emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.FAUCET, name + " — target saldo tercapai",
                    formatMicro(current) + " ≥ " + formatMicro(balanceTarget)).wallet(w.index, name, w.address)
                    .detail("Saldo", current, "Target", balanceTarget, "Request", oc.requestsMade));
        }
        return oc;
    }

    /**
     * Polls the wallet balance (per-wallet UA, ~2 s cadence, pause-aware) until it increased by at
     * least the granted amount (any increase when {@code granted} is null) or until the deadline.
     * Returns the confirmed balance, or null when the deadline passed without confirmation.
     * Transient lookup failures keep polling until the deadline.
     */
    private BigInteger awaitBalanceIncrease(WalletEntry w, String ua, BigInteger before, BigInteger granted, long deadlineMs) {
        BigInteger need = granted == null ? null : before.add(granted);
        while (!cancelled) {
            if (!pauseSleep(2000)) return null;
            if (System.currentTimeMillis() > deadlineMs) return null;
            BigInteger now;
            try {
                now = api.getBalance(w.address, ua).balance;
            } catch (Exception e) {
                continue; // transient lookup failure: poll until the deadline
            }
            boolean confirmed = need != null ? now.compareTo(need) >= 0 : now.compareTo(before) > 0;
            if (confirmed) return now;
        }
        return null;
    }

    /**
     * Classifies a 429 BEFORE any airplane cycle. Fast path: the server's text — clear per-address
     * wording routes ADDRESS, clear per-IP wording routes IP. Otherwise (and only in sequential
     * mode with ≥ 2 wallets) the NEXT wallet's faucet request is attempted — the request that would
     * happen anyway: success → per-address (recorded as that wallet's real request, so the engine
     * advances to it without re-requesting), another 429 → per-IP. A single wallet skips the probe
     * (null → the airplane cycle decides, classic behaviour).
     */
    private FaucetPolicy.RateLimitRoute classifyRateLimit(RateLimitedException ex, List<WalletEntry> wallets,
                                                          int index, boolean allowProbe) {
        FaucetPolicy.RateLimitRoute byText = FaucetPolicy.classifyByText(ex.getMessage());
        if (byText != null) return byText;
        if (cancelled || !allowProbe || wallets.size() < 2) return null;
        int nextIndex = (index + 1) % wallets.size();
        WalletEntry next = wallets.get(nextIndex);
        String nextUa = Ua.forWallet(next.address);
        String nextName = next.name == null ? ("wallet-" + (nextIndex + 1)) : next.name;
        long start = System.currentTimeMillis();
        log(LogLevel.INFO, LogCategory.FAUCET, "Probe 429", "Mencoba request faucet untuk " + nextName
                + " untuk mengklasifikasikan batasan (per-address vs per-IP)…");
        try {
            BigInteger before = BigInteger.ZERO;
            if (autoNext) {
                try {
                    before = api.getBalance(next.address, nextUa).balance;
                } catch (Exception ignored) {
                    before = BigInteger.ZERO; // verification then keys off any increase
                }
            }
            JsonObject res = api.requestFaucet(next.address, nextUa);
            // The probe IS the next wallet's real request — record it there.
            BigInteger granted = FaucetPolicy.grantedMicro(res == null ? null : res.get("amount"));
            String amount = res != null && res.has("amount") ? res.get("amount").toString().replace("\"", "") : "?";
            String tx = res != null && res.has("tx_hash") ? res.get("tx_hash").getAsString() : "?";
            if (autoNext) {
                update(RunProgress.Phase.REQUESTING, nextName + ": menunggu konfirmasi saldo…");
                if (awaitBalanceIncrease(next, nextUa, before, granted, start + actionDeadlineMs) == null && !cancelled) {
                    emit(LogEntry.of(LogLevel.WARN, LogCategory.FAUCET, nextName + " — aksi tidak terkonfirmasi",
                            "aksi tidak terkonfirmasi dalam " + Math.max(1, (System.currentTimeMillis() - start) / 1000) + "s")
                            .wallet(next.index, nextName, next.address).detail("Request", "probe").http(200, System.currentTimeMillis() - start));
                }
            }
            progress.walletIndex = nextIndex;
            progress.currentWallet = nextName;
            progress.currentAddress = next.address;
            progress.requestIndex = 1;
            progress.success++;
            emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.FAUCET, nextName + " — sent", "Faucet terkirim: " + amount + " " + config.asset()
                    + "  tx " + WalletEntry.shortHex(tx, 10, 6))
                    .wallet(next.index, nextName, next.address).detail("Request", "probe 429", "Amount", amount, "tx_hash", tx, "URL", config.faucetUrl())
                    .http(200, System.currentTimeMillis() - start));
            emit(LogEntry.of(LogLevel.INFO, LogCategory.FAUCET, "Probe 429 sukses",
                    "Wallet berikutnya berhasil → 429 = batasan per-address."));
            return FaucetPolicy.routeFromProbe(true);
        } catch (RateLimitedException e2) {
            emit(LogEntry.of(LogLevel.INFO, LogCategory.FAUCET, "Probe 429 juga rate limited",
                    "Wallet berikutnya juga 429 → 429 = batasan per-IP."));
            return FaucetPolicy.routeFromProbe(false);
        } catch (Exception e2) {
            // Network/other error on the probe: cannot classify → the airplane cycle decides.
            return null;
        }
    }

    private static String requestLabel(String name, int r, String capText) {
        return name + ": request " + r + "/" + capText;
    }
}
