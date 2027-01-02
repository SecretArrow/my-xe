package com.secretarrow.myxe.core.work;

import android.content.Context;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.block.Blocks;
import com.secretarrow.myxe.core.crypto.Ed25519KeyPair;
import com.secretarrow.myxe.core.crypto.Pow;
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

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Send XE between wallets (Java port of send.js): each wallet first claims pending receives
 * (faucet grants), waits for spendable balance, then sends a random 5-11% of its balance per tx to
 * a random subset of the other wallets. Each wallet's chain is strictly sequential; parallelism is
 * across wallets. A 429 stops every wallet.
 *
 * <p>With "tujuan hanya wallet bersaldo" ({@code send_funded_destinations}, default on) the random
 * recipient pool is restricted to own wallets that held a positive on-chain balance when the run
 * started (one balance check at start, never per tx); zero-balance destinations are never used.</p>
 */
public final class SendEngine extends Engine {
    private static final int MIN_SEND_PCT_BPS = 500;   // 5.00%
    private static final int MAX_SEND_PCT_BPS = 1100;  // 11.00%
    private static final long RECEIVE_WAIT_MS = 60000;
    private static final long REQUEST_TIMEOUT_MS = 60000;
    /** Parallel on-chain balance lookups for the destination check at run start. */
    private static final int BALANCE_POOL_SIZE = 4;

    private final WalletStore store;
    private final int count;
    private final boolean randomRange;
    private final int concurrency;
    private final int delaySeconds;
    private final int maxRecipients;
    /** "Tujuan hanya wallet bersaldo" option; the funded pool is built once at run start. */
    private final boolean fundedOnly;
    /** Funded destination addresses (wallet list order); null when the option is off (classic random). */
    private volatile List<String> fundedTargets;
    private final String asset;
    private final Http http;
    private final XeApi api;
    /** Lanjut hanya setelah sukses (auto_next_on_success): verify every tx on-chain before counting it. */
    private final boolean autoNext;
    /** Per-action wall-clock deadline in ms (action_max_seconds or the 120 s automatic value). */
    private final long actionDeadlineMs;
    private final AtomicBoolean stop = new AtomicBoolean(false);
    private final Map<Integer, WalletResult> results = Collections.synchronizedMap(new HashMap<>());
    private final PauseGate gate = new PauseGate();

    /** Per-wallet summary (port of the worker "done" message). */
    public static final class WalletResult {
        public String status; // done | stopped | skipped | rate_limited | error
        public int sent;
        public int failed;
        public int received;
        public BigInteger remaining = BigInteger.ZERO;
        public String reason;
        public Long retryAfter;
    }

    public SendEngine(Context context, AppConfig config, LogStore logs, EngineListener listener, WalletStore store) {
        super(context, config, logs, listener);
        this.store = store;
        this.count = Math.max(1, config.sendCount());
        this.randomRange = config.sendRandomRange();
        this.concurrency = Math.max(1, config.sendConcurrency());
        this.delaySeconds = Math.max(0, config.sendDelaySeconds());
        this.maxRecipients = Math.max(1, config.sendMaxRecipients());
        this.fundedOnly = config.sendFundedDestinationsOnly();
        this.asset = config.asset();
        List<String> proxies = config.proxyEnabled() ? config.proxyLines() : new ArrayList<>();
        this.http = Http.create(config.userAgent(), REQUEST_TIMEOUT_MS, proxies);
        this.api = new XeApi(http, config.baseUrl(), config.faucetUrl(), asset);
        this.autoNext = config.autoNextOnSuccess();
        long actionSeconds = config.actionMaxSeconds() > 0 ? config.actionMaxSeconds() : AppConfig.ACTION_TIMEOUT_AUTO_SECONDS;
        this.actionDeadlineMs = actionSeconds * 1000L;
        progress.type = RunType.SEND;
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
     * paused message and blocks (a cancel or the rate-limit stop still breaks out immediately);
     * on resume the previous phase and message are restored and the worker continues exactly
     * where it was. Returns false when the run was cancelled/stopped or interrupted meanwhile.
     */
    private boolean pausePoint() {
        if (cancelled || stop.get()) return false;
        if (!gate.isPaused()) return true;
        RunProgress.Phase phase = progress.phase;
        String message = progress.message;
        update(RunProgress.Phase.PAUSED, context.getString(R.string.run_paused_message));
        gate.awaitIfPaused();
        if (cancelled || stop.get() || Thread.currentThread().isInterrupted()) return false;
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
            log(LogLevel.ERROR, LogCategory.SYSTEM, "Send error", String.valueOf(t.getMessage()));
            finished(RunProgress.Phase.FINISHED, "Error: " + t.getMessage());
        }
    }

    private void runInternal() {
        List<WalletEntry> all = store.load();
        List<WalletEntry> wallets = new ArrayList<>();
        for (WalletEntry w : all) {
            if (!w.hasSeed()) {
                log(LogLevel.WARN, LogCategory.WALLET, "Wallet dilewati (tanpa seed)", (w.name == null ? w.address : w.name) + " — seed_hex tidak ada/invalid; impor ulang dengan recovery phrase.");
                continue;
            }
            wallets.add(w);
        }
        if (wallets.size() < 2) {
            log(LogLevel.ERROR, LogCategory.SEND, "Wallet kurang", "Butuh minimal 2 wallet dengan seed untuk kirim antar wallet.");
            finished(RunProgress.Phase.FINISHED, "Butuh minimal 2 wallet");
            return;
        }
        progress.walletCount = wallets.size();

        // "Tujuan hanya wallet bersaldo": one on-chain balance check at run start — the random
        // recipient pool is then restricted to own wallets that hold a balance (never per tx).
        if (fundedOnly) {
            if (!pausePoint()) {
                finished(RunProgress.Phase.FINISHED, "Dihentikan pengguna");
                return;
            }
            update(RunProgress.Phase.PREPARING, "Memeriksa saldo tujuan…");
            fundedTargets = fetchFundedTargets(wallets);
            if (cancelled || stop.get()) {
                finished(RunProgress.Phase.FINISHED, "Dihentikan pengguna");
                return;
            }
            if (fundedTargets.isEmpty()) {
                log(LogLevel.ERROR, LogCategory.SEND, "Tidak ada tujuan bersaldo",
                        "tidak ada wallet tujuan bersaldo — tidak ada transaksi terkirim");
                finished(RunProgress.Phase.FINISHED, "tidak ada wallet tujuan bersaldo — tidak ada transaksi terkirim");
                return;
            }
        }

        int maxPool = Math.min(maxRecipients, wallets.size() - 1);
        String range = randomRange ? Math.max(1, count - 5) + "-" + (count + 5) + " (acak)" : String.valueOf(count);
        String recipientsNote = fundedOnly
                ? "penerima: acak dari " + fundedTargets.size() + " wallet bersaldo"
                : "penerima 1-" + maxPool + " wallet acak";
        log(LogLevel.INFO, LogCategory.SEND, "Send dimulai", "Base URL " + config.baseUrl() + " | asset " + asset
                + " | jumlah per tx " + formatPct(MIN_SEND_PCT_BPS) + "-" + formatPct(MAX_SEND_PCT_BPS) + " dari saldo (acak)"
                + " | tx per wallet " + range + " | " + recipientsNote + " | concurrency " + concurrency
                + " | delay " + (delaySeconds > 0 ? (delaySeconds - 5) + "-" + (delaySeconds + 5) + " detik" : "0")
                + " | aksi maks " + (actionDeadlineMs / 1000) + "s | auto-next " + (autoNext ? "ya" : "tidak"));
        update(RunProgress.Phase.PREPARING, "Menyiapkan…");

        List<String> targets = new ArrayList<>();
        for (WalletEntry w : wallets) targets.add(w.address);
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < wallets.size(); i++) {
            final WalletEntry w = wallets.get(i);
            final int idx = i;
            futures.add(pool.submit(() -> {
                if (stop.get() || cancelled) return;
                if (!pausePoint()) return; // pause before each wallet iteration
                try {
                    WalletResult r = processWallet(w, targets, maxPool);
                    results.put(idx, r);
                    progress.skipped += "skipped".equals(r.status) ? 1 : 0;
                    if ("rate_limited".equals(r.status)) {
                        stop.set(true);
                    }
                } catch (Throwable t) {
                    WalletResult r = new WalletResult();
                    r.status = "error";
                    r.reason = String.valueOf(t.getMessage());
                    results.put(idx, r);
                    log(LogLevel.ERROR, LogCategory.SEND, "[" + w.name + "] ERROR", r.reason).wallet(w.index, w.name, w.address);
                }
            }));
        }
        pool.shutdown();
        try {
            while (!pool.awaitTermination(1, TimeUnit.SECONDS)) {
                if (cancelled) {
                    stop.set(true);
                    pool.shutdownNow();
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (java.util.concurrent.Future<?> f : futures) f.cancel(true);

        int totalSent = 0, totalFailed = 0, totalSkipped = 0, errors = 0;
        boolean rateLimited = false;
        String rateInfo = "";
        StringBuilder summary = new StringBuilder();
        for (int i = 0; i < wallets.size(); i++) {
            WalletResult r = results.get(i);
            String nm = wallets.get(i).name;
            if (r == null) {
                summary.append(nm).append(": tidak diproses\n");
                continue;
            }
            totalSent += r.sent;
            totalFailed += r.failed;
            if ("skipped".equals(r.status)) totalSkipped++;
            if ("error".equals(r.status)) errors++;
            if ("rate_limited".equals(r.status)) {
                rateLimited = true;
                rateInfo = r.retryAfter != null ? "retry after " + r.retryAfter + "s" : "no Retry-After given";
            }
            summary.append(nm).append(": status=").append(r.status).append(" sukses=").append(r.sent)
                    .append(" gagal=").append(r.failed).append(" sisa=").append(formatMicro(r.remaining)).append(' ').append(asset);
            if (r.reason != null) summary.append(" (").append(r.reason).append(')');
            summary.append('\n');
        }
        progress.success = totalSent;
        progress.failed = totalFailed;
        progress.rateLimited = rateLimited ? 1 : 0;
        progress.walletIndex = wallets.size() - 1;
        emit(LogEntry.of(rateLimited || errors > 0 ? LogLevel.WARN : LogLevel.INFO, LogCategory.SEND, "Ringkasan send",
                "Total: sukses=" + totalSent + " gagal=" + totalFailed + " dilewati=" + totalSkipped
                        + (rateLimited ? " rate_limited=yes (" + rateInfo + ")" : "")).detail("Per wallet", summary.toString().trim()));
        String reason = cancelled ? "Dihentikan pengguna" : rateLimited ? "Rate limit (429)" : "Selesai";
        finished(RunProgress.Phase.FINISHED, reason);
    }

    private int drawTarget() {
        if (!randomRange) return count;
        int min = Math.max(1, count - 5);
        int max = count + 5;
        return randomInt(min, max + 1);
    }

    private long drawDelayMs() {
        if (delaySeconds <= 0) return 0;
        int min = Math.max(0, delaySeconds - 5);
        int max = delaySeconds + 5;
        return randomInt(min, max + 1) * 1000L;
    }

    /**
     * One balance check at run start: fetches the on-chain balance of every own wallet (4 parallel
     * lookups, per-wallet UA, cancellable between lookups) and returns the addresses that hold a
     * balance ({@link SendPolicy#hasPositiveBalance}). A failing lookup is treated as "tanpa
     * saldo" with a WARN per wallet; zero balances are counted in the summary line only.
     */
    private List<String> fetchFundedTargets(List<WalletEntry> wallets) {
        Map<String, BigInteger> funded = new ConcurrentHashMap<>();
        ExecutorService checker = Executors.newFixedThreadPool(Math.min(BALANCE_POOL_SIZE, wallets.size()));
        for (WalletEntry w : wallets) {
            checker.execute(() -> {
                if (stop.get() || cancelled) return;
                String name = w.name == null ? "wallet-" + (w.index + 1) : w.name;
                try {
                    // Per-wallet UA, same client as the send loop (429 arrives as a generic error here).
                    BigInteger bal = api.getBalance(w.address, Ua.forWallet(w.address)).balance;
                    if (SendPolicy.hasPositiveBalance(bal)) funded.put(w.address, bal);
                } catch (Exception e) {
                    log(LogLevel.WARN, LogCategory.SEND, "Tujuan tidak terverifikasi",
                            "tujuan " + name + " tidak terverifikasi — dilewati").wallet(w.index, name, w.address);
                }
            });
        }
        checker.shutdown();
        try {
            while (!checker.awaitTermination(1, TimeUnit.SECONDS)) {
                if (cancelled || stop.get()) {
                    checker.shutdownNow();
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            checker.shutdownNow();
        }
        List<String> out = new ArrayList<>();
        for (WalletEntry w : wallets) if (funded.containsKey(w.address)) out.add(w.address);
        log(LogLevel.INFO, LogCategory.SEND, "Saldo tujuan",
                "tujuan: " + out.size() + " wallet bersaldo (" + (wallets.size() - out.size()) + " dilewati tanpa saldo)");
        return out;
    }

    private WalletResult processWallet(WalletEntry w, List<String> targets, int maxPool) throws IOException, ApiException {
        WalletResult state = new WalletResult();
        state.status = "done";
        String name = w.name == null ? "wallet-" + (w.index + 1) : w.name;
        // Every wallet-scoped API call uses the wallet's deterministic user agent.
        String ua = Ua.forWallet(w.address);
        int target = drawTarget();
        progress.walletIndex = Math.max(progress.walletIndex, w.index);
        log(LogLevel.INFO, LogCategory.SEND, "[" + name + "] mulai", w.address + " | target " + target + " tx").wallet(w.index, name, w.address);

        Ed25519KeyPair kp = Ed25519KeyPair.fromSeed(com.secretarrow.myxe.core.crypto.Hex.decode(w.seedHex, 32));
        if (!kp.addressHex.equals(w.address)) throw new IllegalStateException("seed_hex does not match wallet address");

        JsonObject node = api.getNode(); // non-wallet call: keeps the configured user agent
        String networkId;
        JsonElement id = node.get("network_id");
        if (id == null || id.isJsonNull() || id.getAsString().isEmpty()) throw new IllegalStateException("could not read network_id from /api/node");
        networkId = id.getAsString();
        BigInteger difficulty = api.powDifficulty(node);

        String frontier = "0";
        BigInteger rawBalance = BigInteger.ZERO;
        BigInteger sendable = BigInteger.ZERO;

        // (balance, frontier) refresh
        XeApi.ChainTail tail = api.getChainTail(w.address, ua);
        XeApi.Balances bal = api.getBalance(w.address, ua);
        rawBalance = bal.balance;
        sendable = bal.spendable;
        frontier = tail.frontier;

        // 1) claim pending receives (faucet grants)
        List<XeApi.PendingSend> pending = api.getPending(w.address, ua);
        if (!pending.isEmpty()) log(LogLevel.INFO, LogCategory.SEND, "[" + name + "] receive", "mengklaim " + pending.size() + " pending receive…").wallet(w.index, name, w.address);
        for (XeApi.PendingSend p : pending) {
            if (stop.get() || cancelled) break;
            if (!pausePoint()) break; // pause before each receive claim
            if (p.sendHash == null || p.amount.signum() <= 0) {
                log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] receive", "pending tidak valid, dilewati").wallet(w.index, name, w.address);
                continue;
            }
            try {
                String pAsset = p.asset == null ? asset : p.asset;
                long start = System.currentTimeMillis();
                Blocks.Built b = Blocks.buildReceive(kp, networkId, frontier, rawBalance, pAsset, p.sendHash, p.amount, difficulty, cancelledFlag());
                JsonObject res = api.postBlock("/api/blocks/receive", b.json, ua);
                String h = str(res, "hash");
                if (h == null || h.isEmpty()) h = str(res, "Hash");
                if (h != null && !h.isEmpty()) frontier = h;
                else frontier = api.getChainTail(w.address, ua).frontier;
                rawBalance = rawBalance.add(p.amount);
                state.received++;
                emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.SEND, "[" + name + "] receive accepted", formatMicro(p.amount) + " " + pAsset
                        + " dari " + WalletEntry.shortHex(p.source == null ? "?" : p.source, 8, 6) + "  " + WalletEntry.shortHex(h == null ? "" : h, 10, 6))
                        .wallet(w.index, name, w.address).detail("Amount", p.amount, "Asset", pAsset, "Source", p.source, "Send hash", p.sendHash,
                                "Block hash", h, "Signature", b.signature, "PoW nonce", b.nonce)
                        .http(200, System.currentTimeMillis() - start));
            } catch (RateLimitedException e) {
                state.status = "rate_limited";
                state.retryAfter = e.retryAfterSeconds;
                state.remaining = rawBalance;
                log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] rate limited (429)", e.retryAfterSeconds > 0 ? "retry after " + e.retryAfterSeconds + "s; menghentikan semua worker." : "").wallet(w.index, name, w.address);
                return state;
            } catch (Pow.Cancelled e) {
                break;
            } catch (Exception e) {
                log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] receive gagal", String.valueOf(e.getMessage())).wallet(w.index, name, w.address);
                XeApi.Balances b2 = api.getBalance(w.address, ua);
                rawBalance = b2.balance;
                sendable = b2.spendable;
                frontier = api.getChainTail(w.address, ua).frontier;
            }
        }
        bal = api.getBalance(w.address, ua);
        rawBalance = bal.balance;
        sendable = bal.spendable;
        frontier = api.getChainTail(w.address, ua).frontier;

        // Wait for received funds to become spendable/finalized, bounded by the per-action deadline.
        if (rawBalance.signum() > 0) {
            long started = System.currentTimeMillis();
            long waitLimit = Math.min(RECEIVE_WAIT_MS, actionDeadlineMs);
            while (sendable.signum() <= 0 && System.currentTimeMillis() - started < waitLimit && !stop.get() && !cancelled) {
                pauseSleep(2000);
                bal = api.getBalance(w.address, ua);
                rawBalance = bal.balance;
                sendable = bal.spendable;
            }
            if (sendable.signum() <= 0 && rawBalance.signum() > 0) {
                if (System.currentTimeMillis() - started >= waitLimit && actionDeadlineMs < RECEIVE_WAIT_MS) {
                    log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] waktu aksi habis",
                            "waktu aksi habis (" + (actionDeadlineMs / 1000) + "s) menunggu saldo spendable; tetap mencoba dengan saldo mentah").wallet(w.index, name, w.address);
                } else {
                    log(LogLevel.INFO, LogCategory.SEND, "[" + name + "]", "saldo belum final setelah menunggu; tetap mencoba dengan saldo mentah").wallet(w.index, name, w.address);
                }
            }
        }
        if (sendable.signum() <= 0) sendable = rawBalance;
        if (rawBalance.signum() <= 0 || sendable.signum() <= 0) {
            state.status = "skipped";
            state.remaining = rawBalance;
            state.reason = "saldo " + asset + " kosong";
            log(LogLevel.INFO, LogCategory.SEND, "[" + name + "] dilewati", state.reason).wallet(w.index, name, w.address);
            return state;
        }

        // 2) random recipients (with "hanya bersaldo" the candidates are the funded own wallets)
        List<String> candidates = fundedTargets != null ? fundedTargets : targets;
        List<String> allRecipients = SendPolicy.recipientPool(candidates, w.address);
        if (allRecipients.isEmpty()) {
            state.status = "skipped";
            state.remaining = rawBalance;
            state.reason = fundedTargets != null ? "tidak ada tujuan bersaldo" : "tidak ada tujuan tersisa";
            log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] dilewati",
                    (fundedTargets != null ? "tidak ada tujuan bersaldo untuk " : "tidak ada tujuan tersisa untuk ") + name).wallet(w.index, name, w.address);
            return state;
        }
        int poolSize = randomInt(1, Math.min(Math.max(1, maxPool), allRecipients.size()) + 1);
        List<String> shuffled = new ArrayList<>(allRecipients);
        for (int i = 0; i < poolSize; i++) {
            int j = i + RANDOM.nextInt(shuffled.size() - i);
            Collections.swap(shuffled, i, j);
        }
        List<String> recipients = new ArrayList<>(shuffled.subList(0, poolSize));
        log(LogLevel.INFO, LogCategory.SEND, "[" + name + "] penerima",
                (fundedTargets != null ? "penerima acak dari wallet bersaldo (" : "penerima acak (")
                        + poolSize + "/" + allRecipients.size() + "): " + joinShort(recipients)).wallet(w.index, name, w.address);

        int consecutiveFailures = 0;
        while (state.sent < target) {
            if (stop.get() || cancelled) break;
            if (!pausePoint()) break; // pause before each send attempt
            BigInteger available = sendable.min(rawBalance);
            if (available.signum() <= 0) break;
            int pctBps = randomInt(MIN_SEND_PCT_BPS, MAX_SEND_PCT_BPS + 1);
            BigInteger amount = available.multiply(BigInteger.valueOf(pctBps)).divide(BigInteger.valueOf(10000));
            if (amount.signum() < 1) amount = BigInteger.ONE;
            if (amount.compareTo(rawBalance) > 0) amount = rawBalance;
            String recipient = recipients.get(RANDOM.nextInt(recipients.size()));
            progress.requestIndex = state.sent;
            progress.requestsPerWallet = target;
            update(RunProgress.Phase.SENDING, name + ": tx " + (state.sent + 1) + "/" + target + " → " + WalletEntry.shortHex(recipient, 8, 6));
            long start = System.currentTimeMillis();
            try {
                Blocks.Built b = Blocks.buildSend(kp, networkId, frontier, rawBalance, asset, recipient, amount, "", difficulty, cancelledFlag());
                JsonObject res = api.postBlock("/api/blocks/send", b.json, ua);
                String h = str(res, "hash");
                if (h == null || h.isEmpty()) h = str(res, "Hash");
                if (h == null || h.isEmpty()) throw new IllegalStateException("node response missing block hash");
                long attemptMs = System.currentTimeMillis() - start;
                if (attemptMs > actionDeadlineMs) {
                    // The in-flight HTTP call finished on its own, but the per-action window is over.
                    state.failed++;
                    progress.failed = progress.failed + 1;
                    consecutiveFailures++;
                    log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] waktu aksi habis (" + state.sent + "/" + target + ")",
                            "waktu aksi habis (" + (actionDeadlineMs / 1000) + "s)").wallet(w.index, name, w.address)
                            .detail("Penerima", recipient, "Amount", amount.toString(), "Durasi", formatDuration(attemptMs)).http(200, attemptMs);
                    try {
                        XeApi.Balances b2 = api.getBalance(w.address, ua);
                        rawBalance = b2.balance;
                        sendable = b2.spendable;
                        if (sendable.signum() <= 0) sendable = rawBalance;
                        frontier = api.getChainTail(w.address, ua).frontier;
                    } catch (RateLimitedException re) {
                        state.status = "rate_limited";
                        state.retryAfter = re.retryAfterSeconds;
                        return state;
                    } catch (Exception re) {
                        log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] refresh gagal", String.valueOf(re.getMessage())).wallet(w.index, name, w.address);
                    }
                } else if (autoNext) {
                    // Lanjut hanya setelah sukses: confirm the tx on-chain (balance reflects the
                    // spend) before counting it.
                    update(RunProgress.Phase.SENDING, name + ": menunggu konfirmasi tx…");
                    XeApi.Balances confirmed = awaitSpendReflected(w, ua, rawBalance, amount, start + actionDeadlineMs);
                    if (confirmed == null) {
                        if (stop.get() || cancelled) break;
                        long waited = Math.max(1, (System.currentTimeMillis() - start) / 1000);
                        state.failed++;
                        progress.failed = progress.failed + 1;
                        consecutiveFailures++;
                        log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] tx tidak terkonfirmasi (" + state.sent + "/" + target + ")",
                                "aksi tidak terkonfirmasi dalam " + waited + "s").wallet(w.index, name, w.address)
                                .detail("Penerima", recipient, "Amount", amount.toString(), "Tunggu", waited + "s").http(200, System.currentTimeMillis() - start);
                        try {
                            XeApi.Balances b2 = api.getBalance(w.address, ua);
                            rawBalance = b2.balance;
                            sendable = b2.spendable;
                            if (sendable.signum() <= 0) sendable = rawBalance;
                            frontier = api.getChainTail(w.address, ua).frontier;
                        } catch (RateLimitedException re) {
                            state.status = "rate_limited";
                            state.retryAfter = re.retryAfterSeconds;
                            return state;
                        } catch (Exception re) {
                            log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] refresh gagal", String.valueOf(re.getMessage())).wallet(w.index, name, w.address);
                        }
                        if (consecutiveFailures >= 3) {
                            log(LogLevel.WARN, LogCategory.SEND, "[" + name + "]", "terlalu banyak kegagalan beruntun, wallet dihentikan").wallet(w.index, name, w.address);
                            break;
                        }
                    } else {
                        frontier = h;
                        rawBalance = confirmed.balance;
                        sendable = confirmed.spendable;
                        if (sendable.signum() <= 0 && rawBalance.signum() > 0) sendable = rawBalance;
                        state.sent++;
                        state.remaining = rawBalance;
                        consecutiveFailures = 0;
                        progress.success = progress.success + 1;
                        emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.SEND, "[" + name + "] tx " + state.sent + "/" + target,
                                formatMicro(amount) + " " + asset + " (" + formatPct(pctBps) + ") → " + WalletEntry.shortHex(recipient, 8, 6) + "  " + WalletEntry.shortHex(h, 10, 6))
                                .wallet(w.index, name, w.address)
                                .detail("Amount", amount.toString(), "Persen", formatPct(pctBps), "Penerima", recipient, "Block hash", h, "Signature", b.signature, "PoW nonce", b.nonce)
                                .http(200, attemptMs));
                    }
                } else {
                    frontier = h;
                    rawBalance = rawBalance.subtract(amount);
                    sendable = sendable.subtract(amount);
                    state.sent++;
                    state.remaining = rawBalance;
                    consecutiveFailures = 0;
                    progress.success = progress.success + 1;
                    emit(LogEntry.of(LogLevel.SUCCESS, LogCategory.SEND, "[" + name + "] tx " + state.sent + "/" + target,
                            formatMicro(amount) + " " + asset + " (" + formatPct(pctBps) + ") → " + WalletEntry.shortHex(recipient, 8, 6) + "  " + WalletEntry.shortHex(h, 10, 6))
                            .wallet(w.index, name, w.address)
                            .detail("Amount", amount.toString(), "Persen", formatPct(pctBps), "Penerima", recipient, "Block hash", h, "Signature", b.signature, "PoW nonce", b.nonce)
                            .http(200, attemptMs));
                }
            } catch (RateLimitedException e) {
                state.status = "rate_limited";
                state.retryAfter = e.retryAfterSeconds;
                state.remaining = rawBalance;
                log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] rate limited (429)", e.retryAfterSeconds > 0 ? "retry after " + e.retryAfterSeconds + "s; menghentikan semua worker." : "").wallet(w.index, name, w.address);
                return state;
            } catch (Pow.Cancelled e) {
                break;
            } catch (Exception e) {
                String msg = e.getMessage() == null ? String.valueOf(e) : e.getMessage();
                state.failed++;
                progress.failed = progress.failed + 1;
                consecutiveFailures++;
                log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] tx gagal (" + state.sent + "/" + target + ")", msg).wallet(w.index, name, w.address);
                try {
                    XeApi.Balances b2 = api.getBalance(w.address, ua);
                    rawBalance = b2.balance;
                    sendable = b2.spendable;
                    if (sendable.signum() <= 0) sendable = rawBalance;
                    frontier = api.getChainTail(w.address, ua).frontier;
                } catch (RateLimitedException re) {
                    state.status = "rate_limited";
                    state.retryAfter = re.retryAfterSeconds;
                    return state;
                } catch (Exception re) {
                    log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] refresh gagal", String.valueOf(re.getMessage())).wallet(w.index, name, w.address);
                }
                if (consecutiveFailures >= 3) {
                    log(LogLevel.WARN, LogCategory.SEND, "[" + name + "]", "terlalu banyak kegagalan beruntun, wallet dihentikan").wallet(w.index, name, w.address);
                    break;
                }
            }
            if (state.sent < target) {
                long ms = drawDelayMs();
                if (ms > 0) {
                    log(LogLevel.INFO, LogCategory.SEND, "[" + name + "]", "jeda " + Math.round(ms / 1000.0) + " detik sebelum tx berikutnya").wallet(w.index, name, w.address);
                    pauseSleep(ms);
                }
            }
        }
        state.remaining = rawBalance;
        if (state.status.equals("done") && (stop.get() || cancelled) && state.sent < target) state.status = "stopped";
        log("done".equals(state.status) ? LogLevel.SUCCESS : LogLevel.INFO, LogCategory.SEND, "[" + name + "] " + state.status,
                "selesai: " + state.sent + " tx sukses, " + state.failed + " gagal, sisa " + formatMicro(state.remaining) + " " + asset).wallet(w.index, name, w.address);
        return state;
    }

    /**
     * Polls the sender's balance (per-wallet UA, ~2 s cadence, pause-aware) until it reflects the
     * send (balance ≤ before − amount) or until the deadline; returns the fresh balances, or null
     * when the deadline passed without confirmation. Transient lookup failures keep polling.
     */
    private XeApi.Balances awaitSpendReflected(WalletEntry w, String ua, BigInteger before, BigInteger amount, long deadlineMs) {
        BigInteger target = before.subtract(amount);
        while (!stop.get() && !cancelled) {
            pauseSleep(2000);
            if (stop.get() || cancelled) return null;
            if (System.currentTimeMillis() > deadlineMs) return null;
            try {
                XeApi.Balances now = api.getBalance(w.address, ua);
                if (now.balance.compareTo(target) <= 0) return now;
            } catch (Exception e) {
                // transient lookup failure: poll until the deadline
            }
        }
        return null;
    }

    private static String joinShort(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(WalletEntry.shortHex(s, 8, 6));
        }
        return sb.toString();
    }

    private static String str(JsonObject o, String key) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return null;
        return el.isJsonPrimitive() ? el.getAsString() : el.toString();
    }
}
