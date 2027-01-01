package com.secretarrow.myxe.core.work;

import android.content.Context;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Send XE between wallets (Java port of send.js): each wallet first claims pending receives
 * (faucet grants), waits for spendable balance, then sends a random 5-11% of its balance per tx to
 * a random subset of the other wallets. Each wallet's chain is strictly sequential; parallelism is
 * across wallets. A 429 stops every wallet.
 */
public final class SendEngine extends Engine {
    private static final int MIN_SEND_PCT_BPS = 500;   // 5.00%
    private static final int MAX_SEND_PCT_BPS = 1100;  // 11.00%
    private static final long RECEIVE_WAIT_MS = 60000;
    private static final long REQUEST_TIMEOUT_MS = 60000;

    private final WalletStore store;
    private final int count;
    private final boolean randomRange;
    private final int concurrency;
    private final int delaySeconds;
    private final int maxRecipients;
    private final String asset;
    private final Http http;
    private final XeApi api;
    private final AtomicBoolean stop = new AtomicBoolean(false);
    private final Map<Integer, WalletResult> results = Collections.synchronizedMap(new HashMap<>());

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
        this.asset = config.asset();
        List<String> proxies = config.proxyEnabled() ? config.proxyLines() : new ArrayList<>();
        this.http = Http.create(config.userAgent(), REQUEST_TIMEOUT_MS, proxies);
        this.api = new XeApi(http, config.baseUrl(), config.faucetUrl(), asset);
        progress.type = RunType.SEND;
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
        int maxPool = Math.min(maxRecipients, wallets.size() - 1);
        String range = randomRange ? Math.max(1, count - 5) + "-" + (count + 5) + " (acak)" : String.valueOf(count);
        log(LogLevel.INFO, LogCategory.SEND, "Send dimulai", "Base URL " + config.baseUrl() + " | asset " + asset
                + " | jumlah per tx " + formatPct(MIN_SEND_PCT_BPS) + "-" + formatPct(MAX_SEND_PCT_BPS) + " dari saldo (acak)"
                + " | tx per wallet " + range + " | penerima 1-" + maxPool + " wallet acak | concurrency " + concurrency
                + " | delay " + (delaySeconds > 0 ? (delaySeconds - 5) + "-" + (delaySeconds + 5) + " detik" : "0"));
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

    private WalletResult processWallet(WalletEntry w, List<String> targets, int maxPool) throws IOException, ApiException {
        WalletResult state = new WalletResult();
        state.status = "done";
        String name = w.name == null ? "wallet-" + (w.index + 1) : w.name;
        int target = drawTarget();
        progress.walletIndex = Math.max(progress.walletIndex, w.index);
        log(LogLevel.INFO, LogCategory.SEND, "[" + name + "] mulai", w.address + " | target " + target + " tx").wallet(w.index, name, w.address);

        Ed25519KeyPair kp = Ed25519KeyPair.fromSeed(com.secretarrow.myxe.core.crypto.Hex.decode(w.seedHex, 32));
        if (!kp.addressHex.equals(w.address)) throw new IllegalStateException("seed_hex does not match wallet address");

        JsonObject node = api.getNode();
        String networkId;
        JsonElement id = node.get("network_id");
        if (id == null || id.isJsonNull() || id.getAsString().isEmpty()) throw new IllegalStateException("could not read network_id from /api/node");
        networkId = id.getAsString();
        BigInteger difficulty = api.powDifficulty(node);

        String frontier = "0";
        BigInteger rawBalance = BigInteger.ZERO;
        BigInteger sendable = BigInteger.ZERO;

        // (balance, frontier) refresh
        XeApi.ChainTail tail = api.getChainTail(w.address);
        XeApi.Balances bal = api.getBalance(w.address);
        rawBalance = bal.balance;
        sendable = bal.spendable;
        frontier = tail.frontier;

        // 1) claim pending receives (faucet grants)
        List<XeApi.PendingSend> pending = api.getPending(w.address);
        if (!pending.isEmpty()) log(LogLevel.INFO, LogCategory.SEND, "[" + name + "] receive", "mengklaim " + pending.size() + " pending receive…").wallet(w.index, name, w.address);
        for (XeApi.PendingSend p : pending) {
            if (stop.get() || cancelled) break;
            if (p.sendHash == null || p.amount.signum() <= 0) {
                log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] receive", "pending tidak valid, dilewati").wallet(w.index, name, w.address);
                continue;
            }
            try {
                String pAsset = p.asset == null ? asset : p.asset;
                long start = System.currentTimeMillis();
                Blocks.Built b = Blocks.buildReceive(kp, networkId, frontier, rawBalance, pAsset, p.sendHash, p.amount, difficulty, cancelledFlag());
                JsonObject res = api.postBlock("/api/blocks/receive", b.json);
                String h = str(res, "hash");
                if (h == null || h.isEmpty()) h = str(res, "Hash");
                if (h != null && !h.isEmpty()) frontier = h;
                else frontier = api.getChainTail(w.address).frontier;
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
                XeApi.Balances b2 = api.getBalance(w.address);
                rawBalance = b2.balance;
                sendable = b2.spendable;
                frontier = api.getChainTail(w.address).frontier;
            }
        }
        bal = api.getBalance(w.address);
        rawBalance = bal.balance;
        sendable = bal.spendable;
        frontier = api.getChainTail(w.address).frontier;

        // Wait briefly for received funds to become spendable/finalized.
        if (rawBalance.signum() > 0) {
            long started = System.currentTimeMillis();
            while (sendable.signum() <= 0 && System.currentTimeMillis() - started < RECEIVE_WAIT_MS && !stop.get() && !cancelled) {
                sleep(2000);
                bal = api.getBalance(w.address);
                rawBalance = bal.balance;
                sendable = bal.spendable;
            }
            if (sendable.signum() <= 0 && rawBalance.signum() > 0) {
                log(LogLevel.INFO, LogCategory.SEND, "[" + name + "]", "saldo belum final setelah menunggu; tetap mencoba dengan saldo mentah").wallet(w.index, name, w.address);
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

        // 2) random recipients
        List<String> allRecipients = new ArrayList<>();
        for (String a : targets) if (!a.equals(w.address)) allRecipients.add(a);
        if (allRecipients.isEmpty()) throw new IllegalStateException("no recipient wallets available");
        int poolSize = randomInt(1, Math.min(Math.max(1, maxPool), allRecipients.size()) + 1);
        List<String> shuffled = new ArrayList<>(allRecipients);
        for (int i = 0; i < poolSize; i++) {
            int j = i + RANDOM.nextInt(shuffled.size() - i);
            Collections.swap(shuffled, i, j);
        }
        List<String> recipients = shuffled.subList(0, poolSize);
        log(LogLevel.INFO, LogCategory.SEND, "[" + name + "] penerima", "penerima acak (" + poolSize + "/" + allRecipients.size() + "): " + joinShort(recipients)).wallet(w.index, name, w.address);

        int consecutiveFailures = 0;
        while (state.sent < target) {
            if (stop.get() || cancelled) break;
            if (!awaitResume()) break;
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
                JsonObject res = api.postBlock("/api/blocks/send", b.json);
                String h = str(res, "hash");
                if (h == null || h.isEmpty()) h = str(res, "Hash");
                if (h == null || h.isEmpty()) throw new IllegalStateException("node response missing block hash");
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
                String msg = e.getMessage() == null ? String.valueOf(e) : e.getMessage();
                state.failed++;
                progress.failed = progress.failed + 1;
                consecutiveFailures++;
                log(LogLevel.WARN, LogCategory.SEND, "[" + name + "] tx gagal (" + state.sent + "/" + target + ")", msg).wallet(w.index, name, w.address);
                try {
                    XeApi.Balances b2 = api.getBalance(w.address);
                    rawBalance = b2.balance;
                    sendable = b2.spendable;
                    if (sendable.signum() <= 0) sendable = rawBalance;
                    frontier = api.getChainTail(w.address).frontier;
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
                    sleep(ms);
                }
            }
        }
        state.remaining = rawBalance;
        if (state.status.equals("done") && (stop.get() || cancelled) && state.sent < target) state.status = "stopped";
        log("done".equals(state.status) ? LogLevel.SUCCESS : LogLevel.INFO, LogCategory.SEND, "[" + name + "] " + state.status,
                "selesai: " + state.sent + " tx sukses, " + state.failed + " gagal, sisa " + formatMicro(state.remaining) + " " + asset).wallet(w.index, name, w.address);
        return state;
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
