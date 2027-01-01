package com.secretarrow.myxe.core.work;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogCategory;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogLevel;
import com.secretarrow.myxe.core.log.LogStore;
import com.secretarrow.myxe.core.net.Http;
import com.secretarrow.myxe.core.net.Ua;
import com.secretarrow.myxe.core.net.XeApi;
import com.secretarrow.myxe.core.wallet.Transfer;
import com.secretarrow.myxe.core.wallet.WalletEntry;
import com.secretarrow.myxe.core.wallet.WalletStore;
import com.secretarrow.myxe.ui.MainActivity;

import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Foreground service that owns ALL heavy wallet operations (create many, import, export, balance
 * refresh) so they survive the app going to the background (style of {@link RunService}: ongoing
 * progress notification with a Batalkan action, partial wake lock, finished notification,
 * stopSelf when done, no shell/root usage — identical in the full and lite flavors).
 *
 * <p>Ops are described by the start Intent's extras (see the EXTRA_* constants); {@link #EXTRA_OPTIONS}
 * is a free-form Bundle reserved for future import/export filter options, so the descriptor stays
 * extensible without new intent actions.</p>
 *
 * <p>The balance refresh is a DIRECT on-chain refresh: it builds its HTTP client with
 * {@code Http.create(userAgent, timeoutMs, null)} — no proxy lines even when the app-level proxy
 * setting is enabled — and never depends on airplane mode.</p>
 */
public final class WalletOpsService extends Service {
    public static final String ACTION_START = "com.secretarrow.myxe.action.WALLET_OPS_START";
    public static final String ACTION_CANCEL = "com.secretarrow.myxe.action.WALLET_OPS_CANCEL";

    // ---- op descriptor extras (extensible) ----
    /** WalletOps.Op name (String). */
    public static final String EXTRA_OP = "op";
    /** CREATE: how many wallets to create (int). */
    public static final String EXTRA_COUNT = "count";
    /** CREATE: name prefix (String, optional). */
    public static final String EXTRA_PREFIX = "prefix";
    /** CREATE: fixed vault password (String, optional; empty = unique per wallet). */
    public static final String EXTRA_PASSWORD = "password";
    /** IMPORT/EXPORT: SAF document Uri (Parcelable). */
    public static final String EXTRA_URI = "uri";
    /** IMPORT: replace all existing wallets (boolean, default false). */
    public static final String EXTRA_REPLACE = "replace";
    /** IMPORT: skip duplicate addresses instead of failing (boolean, default true). */
    public static final String EXTRA_SKIP_DUP = "skip_duplicates";
    /** EXPORT: positions to export (int[]; null/absent = all wallets). */
    public static final String EXTRA_POSITIONS = "positions";
    /** Reserved free-form options for future import/export filters (Bundle, optional). */
    public static final String EXTRA_OPTIONS = "options";
    /** True when the app (not the user) started this op: silent completion, cancel with the UI (boolean). */
    public static final String EXTRA_AUTO = "auto";

    // ---- EXTRA_OPTIONS keys (import/export filters, see the option dialogs) ----
    /** Only include wallets with a positive balance (boolean). */
    public static final String OPT_ONLY_WITH_BALANCE = "only_with_balance";
    /** Import duplicates strategy: Transfer.DuplicateStrategy name — "SKIP" | "OVERWRITE" | "RENAME" (String). */
    public static final String OPT_DUPLICATES = "duplicates";
    /** Password for an encrypted export/import file (String; absent = plain). */
    public static final String OPT_PASSWORD = "password";

    public static final String CHANNEL_WALLETOPS = "walletops";
    public static final String CHANNEL_WALLETOPS_EVENTS = "walletops_events";
    public static final int NOTIFICATION_ID = 2001;
    public static final int FINISHED_ID = 2002;
    public static final int REJECTED_ID = 2003;

    /** Bulk-create checkpoint: save the buffered wallets every N created. */
    private static final int CHECKPOINT = 25;
    /** Balance-refresh parallel lookups (same as the old fragment pool). */
    private static final int REFRESH_POOL_SIZE = 4;
    private static final long BALANCE_TIMEOUT_MS = 15000;

    private PowerManager.WakeLock wakeLock;
    private boolean foregroundStarted;
    private long lastNotify;
    private ExecutorService refreshPool;
    /** Teardown runs delayed on the main thread so a just-started op is delivered (and foregrounded) first. */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable releaseTask = () -> releaseResources(false);
    private static final long TEARDOWN_DELAY_MS = 1500;

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureForeground();
        String action = intent == null ? null : intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            WalletOps.get().cancel();
            if (!WalletOps.get().isBusy()) scheduleRelease(); // stray cancel with no op running
            return START_NOT_STICKY;
        }
        WalletOps ops = WalletOps.get();
        if (intent == null) {
            // Restart after a process death: ops hold no resumable state — stop unless one is somehow running.
            if (!ops.isBusy()) scheduleRelease();
            return START_NOT_STICKY;
        }
        if (ops.isBusy()) {
            reject();
            return START_NOT_STICKY;
        }
        WalletOps.Op op = parseOp(intent.getStringExtra(EXTRA_OP));
        if (op == null) {
            scheduleRelease();
            return START_NOT_STICKY;
        }
        startOp(intent, op);
        return START_NOT_STICKY;
    }

    private static WalletOps.Op parseOp(String name) {
        if (name == null) return null;
        for (WalletOps.Op op : WalletOps.Op.values()) if (op.name().equals(name)) return op;
        return null;
    }

    private void startOp(Intent intent, WalletOps.Op op) {
        switch (op) {
            case CREATE:
                runCreate(intent.getIntExtra(EXTRA_COUNT, 0),
                        intent.getStringExtra(EXTRA_PREFIX),
                        intent.getStringExtra(EXTRA_PASSWORD),
                        intent.getBundleExtra(EXTRA_OPTIONS));
                break;
            case IMPORT:
                runImport(readUri(intent), intent.getBooleanExtra(EXTRA_REPLACE, false),
                        intent.getBooleanExtra(EXTRA_SKIP_DUP, true), intent.getBundleExtra(EXTRA_OPTIONS));
                break;
            case EXPORT:
                runExport(readUri(intent), intent.getIntArrayExtra(EXTRA_POSITIONS), intent.getBundleExtra(EXTRA_OPTIONS));
                break;
            case REFRESH_BALANCES:
            default:
                runRefreshBalances(intent.getBooleanExtra(EXTRA_AUTO, false), intent.getBundleExtra(EXTRA_OPTIONS));
                break;
        }
    }

    /** Reads EXTRA_URI across API levels (getParcelableExtra(String) is deprecated on 33+). */
    @SuppressWarnings({"deprecation", "NewApi"})
    private static Uri readUri(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(EXTRA_URI, Uri.class);
        }
        return intent.getParcelableExtra(EXTRA_URI);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels(this);
    }

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacks(releaseTask);
        releaseResources(true);
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Keep running after the user swipes the app away (stopWithTask=false).
        super.onTaskRemoved(rootIntent);
    }

    // ---- op implementations ----

    /** CREATE(count): BIP39-24 wallets in cancellable batches, checkpoint-saved every CHECKPOINT. */
    private void runCreate(final int count, final String prefix, final String password, Bundle options) {
        final WalletOps ops = WalletOps.get();
        final WalletStore store = WalletStore.get(this);
        final LogStore logs = LogStore.get(this);
        final long started = System.currentTimeMillis();
        final WalletOps.Snapshot s = ops.begin(WalletOps.Op.CREATE, count);
        Thread worker = new Thread(() -> {
            List<WalletEntry> created = new ArrayList<>();
            try {
                WalletFactory.validatePassword(password);
                if (count < 1 || count > 5000) throw new IllegalArgumentException("Jumlah dompet harus 1–5000");
                List<WalletEntry> existing = store.load();
                Set<String> usedNames = WalletFactory.usedNames(existing);
                int firstIndex = WalletFactory.nextIndex(existing);
                List<WalletEntry> buffer = new ArrayList<>(CHECKPOINT);
                while (created.size() < count) {
                    if (ops.isCancelled()) break;
                    WalletEntry e = WalletFactory.create(firstIndex + created.size(), prefix, password, usedNames);
                    buffer.add(e);
                    created.add(e);
                    s.done = created.size();
                    s.message = getString(R.string.create_progress, s.done, count);
                    ops.publish(s);
                    notifyProgress(s, s.done % CHECKPOINT == 0);
                    if (created.size() % CHECKPOINT == 0) {
                        store.addAll(buffer); // checkpoint: keep what is done so far
                        buffer.clear();
                    }
                }
                if (!buffer.isEmpty()) store.addAll(buffer); // final save
                flushLogsCreate(logs, created, count, prefix, password, started, ops.isCancelled());
                s.success = true;
                s.cancelled = ops.isCancelled();
                s.message = s.cancelled
                        ? getString(R.string.create_cancelled, created.size(), count)
                        : getString(R.string.walletops_created, created.size());
            } catch (Throwable e) {
                s.success = false;
                s.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                s.message = getString(R.string.walletops_create_failed, s.error);
                logs.add(LogEntry.of(LogLevel.ERROR, LogCategory.WALLET, "Gagal membuat wallet", s.error));
            } finally {
                ops.finish(s);
                postFinishedNotification(s, false);
                scheduleRelease();
            }
        }, "myxe-walletops-create");
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }

    private void flushLogsCreate(LogStore logs, List<WalletEntry> created, int count, String prefix,
                                String password, long started, boolean cancelled) {
        if (created.isEmpty()) {
            logs.add(LogEntry.of(LogLevel.WARN, LogCategory.WALLET, "Pembuatan dibatalkan", "Tidak ada wallet yang dibuat."));
            return;
        }
        String note = cancelled
                ? getString(R.string.create_cancelled, created.size(), count)
                : created.size() + " wallet baru (" + (password == null || password.isEmpty() ? "password unik per wallet" : "password dari setelan") + ")";
        logs.add(LogEntry.of(LogLevel.SUCCESS, LogCategory.WALLET, "Wallet dibuat", note)
                .detail("Jumlah", created.size(), "Awalan", prefix == null ? "" : prefix,
                        "Index", created.get(0).index + "–" + created.get(created.size() - 1).index,
                        "Durasi", Engine.formatDuration(System.currentTimeMillis() - started)));
    }

    /** IMPORT(uri): dispatches to the Transfer-based flow (options present) or the legacy flow. */
    private void runImport(final Uri uri, final boolean replace, final boolean skipDuplicates, Bundle options) {
        if (options != null && !options.isEmpty()) {
            runTransferImport(uri, options);
        } else {
            runLegacyImport(uri, replace, skipDuplicates);
        }
    }

    /** IMPORT(uri): same wallets.json format and duplicate rules as the old fragment code. */
    private void runLegacyImport(final Uri uri, final boolean replace, final boolean skipDuplicates) {
        final WalletOps ops = WalletOps.get();
        final WalletStore store = WalletStore.get(this);
        final LogStore logs = LogStore.get(this);
        final WalletOps.Snapshot s = ops.begin(WalletOps.Op.IMPORT, 0);
        Thread worker = new Thread(() -> {
            try {
                if (uri == null) throw new IllegalArgumentException("No document selected");
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    int added = store.importFrom(in, replace, skipDuplicates);
                    s.done = added;
                    s.total = added;
                    s.message = getString(R.string.import_done, added);
                    s.success = true;
                    logs.add(LogEntry.of(LogLevel.SUCCESS, LogCategory.WALLET, "Impor wallet",
                            added + " wallet diimpor (" + (replace ? "ganti semua" : "tambahkan") + ")"));
                }
            } catch (Throwable e) {
                s.success = false;
                s.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                s.message = getString(R.string.import_failed, s.error);
                logs.add(LogEntry.of(LogLevel.ERROR, LogCategory.WALLET, "Impor wallet gagal", s.error));
            } finally {
                ops.finish(s);
                postFinishedNotification(s, false);
                scheduleRelease();
            }
        }, "myxe-walletops-import");
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }

    /**
     * IMPORT(uri) with the import dialog's options: parses via {@link Transfer} (duplicate
     * strategy, balance filter, optional decryption), applies toAdd through
     * {@link WalletStore#addAll} and toReplace through {@link WalletStore#updateEntries}, and
     * reports skipped/invalid counts in the result message.
     */
    private void runTransferImport(final Uri uri, Bundle options) {
        final WalletOps ops = WalletOps.get();
        final WalletStore store = WalletStore.get(this);
        final LogStore logs = LogStore.get(this);
        final boolean onlyWithBalance = options.getBoolean(OPT_ONLY_WITH_BALANCE, false);
        final Transfer.DuplicateStrategy strategy = parseStrategy(options.getString(OPT_DUPLICATES));
        final String password = options.getString(OPT_PASSWORD);
        final WalletOps.Snapshot s = ops.begin(WalletOps.Op.IMPORT, 0);
        Thread worker = new Thread(() -> {
            try {
                if (uri == null) throw new IllegalArgumentException("No document selected");
                s.message = getString(R.string.walletops_import_reading);
                ops.publish(s);
                final AppConfig cfg = AppConfig.get(this);
                final Http http = Http.create(cfg.userAgent(), BALANCE_TIMEOUT_MS, null); // DIRECT — never a proxy
                final XeApi api = new XeApi(http, cfg.baseUrl(), cfg.faucetUrl(), cfg.asset());
                final Transfer transfer = new Transfer();
                final Transfer.ImportOptions opts = new Transfer.ImportOptions(onlyWithBalance, strategy, password);
                final List<WalletEntry> existing = store.load();
                final Transfer.BalanceSource balanceSource = onlyWithBalance ? directBalanceSource(api) : null;
                final Transfer.ImportResult result;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    result = transfer.parseImport(in, opts, balanceSource, existing);
                }
                // Apply: replacements first (matched by address), then the new wallets in batches.
                s.total = result.totalToApply();
                notifyProgress(s, true);
                for (WalletEntry r : result.toReplace) {
                    if (ops.isCancelled()) break;
                    store.updateEntries(java.util.Collections.singletonList(r));
                    s.done++;
                    s.currentAddress = r.address;
                    s.message = getString(R.string.walletops_import_applying, s.done, s.total);
                    ops.publish(s);
                    notifyProgress(s, false);
                }
                for (int i = 0; i < result.toAdd.size(); i += CHECKPOINT) {
                    if (ops.isCancelled()) break;
                    List<WalletEntry> batch = result.toAdd.subList(i, Math.min(result.toAdd.size(), i + CHECKPOINT));
                    store.addAll(batch);
                    s.done = Math.min(s.done + batch.size(), s.total);
                    s.currentAddress = batch.get(batch.size() - 1).address;
                    s.message = getString(R.string.walletops_import_applying, s.done, s.total);
                    ops.publish(s);
                    notifyProgress(s, s.done == s.total);
                }
                s.success = true;
                s.cancelled = ops.isCancelled();
                StringBuilder msg = new StringBuilder(s.cancelled
                        ? getString(R.string.walletops_cancelled)
                        : s.done == 0 ? getString(R.string.import_nothing) : getString(R.string.import_done, s.done));
                if (!result.skippedDuplicates.isEmpty()) {
                    msg.append(" · ").append(getString(R.string.walletops_import_skipped_dups, result.skippedDuplicates.size()));
                }
                if (!result.skippedNoBalance.isEmpty()) {
                    msg.append(" · ").append(getString(R.string.walletops_import_skipped_nobalance, result.skippedNoBalance.size()));
                }
                if (!result.errors.isEmpty()) {
                    msg.append(" · ").append(getString(R.string.walletops_import_errors, result.errors.size()));
                }
                s.message = msg.toString();
                logs.add(LogEntry.of(LogLevel.SUCCESS, LogCategory.WALLET, "Impor wallet",
                        s.done + " diterapkan · " + result.skippedDuplicates.size() + " duplikat · "
                                + result.skippedNoBalance.size() + " tanpa saldo · " + result.errors.size() + " tidak valid ("
                                + strategy.name().toLowerCase(java.util.Locale.ROOT) + ")")
                        .detail("File", uri.getLastPathSegment(), "Ditemukan", result.summary.parsed,
                                "Valid", result.summary.valid, "Diterapkan", s.done));
            } catch (Throwable e) {
                s.success = false;
                s.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                s.message = getString(R.string.import_failed, s.error);
                logs.add(LogEntry.of(LogLevel.ERROR, LogCategory.WALLET, "Impor wallet gagal", s.error));
            } finally {
                ops.finish(s);
                postFinishedNotification(s, false);
                scheduleRelease();
            }
        }, "myxe-walletops-import");
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }

    private static Transfer.DuplicateStrategy parseStrategy(String name) {
        if (name != null) {
            for (Transfer.DuplicateStrategy st : Transfer.DuplicateStrategy.values()) {
                if (st.name().equals(name)) return st;
            }
        }
        return Transfer.DuplicateStrategy.SKIP;
    }

    /**
     * Live balance source for the import's balance filter: on-chain lookups through the DIRECT
     * client (no proxy), per-wallet user agent, cached per address; a failing lookup returns null
     * (unknown) instead of aborting the import.
     */
    private Transfer.BalanceSource directBalanceSource(final XeApi api) {
        return new Transfer.BalanceSource() {
            private final java.util.Map<String, Long> cache = new java.util.HashMap<>();

            @Override
            public Long balanceOf(String addressHex) {
                if (addressHex == null || addressHex.trim().isEmpty()) return null;
                Long cached = cache.get(addressHex);
                if (cached != null) return cached;
                try {
                    long micro = api.getBalance(addressHex, Ua.forWallet(addressHex)).balance.longValue();
                    cache.put(addressHex, micro);
                    return micro;
                } catch (Exception e) {
                    return null; // unknown → the wallet is excluded with a "saldo tidak diketahui" note
                }
            }
        };
    }

    /**
     * EXPORT(uri) with the export dialog's options: {@code only_with_balance} fetches every
     * wallet's balance first (DIRECT client, errors = unknown → excluded), then writes through
     * {@link Transfer#writeExport}; a password selects the encrypted form. Progress per wallet.
     */
    private void runExport(final Uri uri, final int[] positions, Bundle options) {
        final WalletOps ops = WalletOps.get();
        final WalletStore store = WalletStore.get(this);
        final LogStore logs = LogStore.get(this);
        final boolean onlyWithBalance = options != null && options.getBoolean(OPT_ONLY_WITH_BALANCE, false);
        final String password = options == null ? null : options.getString(OPT_PASSWORD);
        final WalletOps.Snapshot s = ops.begin(WalletOps.Op.EXPORT, 0);
        Thread worker = new Thread(() -> {
            try {
                if (uri == null) throw new IllegalArgumentException("No document selected");
                final List<WalletEntry> wallets = selectWallets(store, positions);
                final java.util.Map<String, Long> balances = new java.util.HashMap<>();
                if (onlyWithBalance) {
                    final AppConfig cfg = AppConfig.get(this);
                    final Http http = Http.create(cfg.userAgent(), BALANCE_TIMEOUT_MS, null); // DIRECT — never a proxy
                    final XeApi api = new XeApi(http, cfg.baseUrl(), cfg.faucetUrl(), cfg.asset());
                    s.total = wallets.size();
                    for (WalletEntry w : wallets) {
                        if (ops.isCancelled()) break;
                        try {
                            balances.put(w.address, api.getBalance(w.address, Ua.forWallet(w.address)).balance.longValue());
                        } catch (Exception e) {
                            // unknown balance → the wallet is excluded by the filter
                        }
                        s.done++;
                        s.currentAddress = w.address;
                        s.message = getString(R.string.walletops_export_balances, s.done, wallets.size());
                        ops.publish(s);
                        notifyProgress(s, false);
                    }
                }
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    new Transfer().writeExport(out, wallets, balances,
                            new Transfer.ExportOptions(onlyWithBalance, password));
                }
                s.success = true;
                s.cancelled = ops.isCancelled();
                s.done = wallets.size();
                s.total = wallets.size();
                s.message = s.cancelled
                        ? getString(R.string.walletops_cancelled)
                        : onlyWithBalance
                            ? getString(R.string.walletops_export_done_filtered, balances.size(), wallets.size())
                            : getString(R.string.export_done);
                logs.add(LogEntry.of(LogLevel.INFO, LogCategory.WALLET, "Ekspor wallet", uri.getLastPathSegment())
                        .detail("Dompet", wallets.size(), "Tersaring", onlyWithBalance ? balances.size() : wallets.size(),
                                "Terenkripsi", password != null ? "ya" : "tidak"));
            } catch (Throwable e) {
                s.success = false;
                s.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                s.message = getString(R.string.export_failed, s.error);
                logs.add(LogEntry.of(LogLevel.ERROR, LogCategory.WALLET, "Ekspor wallet gagal", s.error));
            } finally {
                ops.finish(s);
                postFinishedNotification(s, false);
                scheduleRelease();
            }
        }, "myxe-walletops-export");
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }

    /** The wallets to export: the whole list, or just the entries at the given positions. */
    private static List<WalletEntry> selectWallets(WalletStore store, int[] positions) {
        List<WalletEntry> all = store.load();
        if (positions == null) return all;
        List<WalletEntry> out = new ArrayList<>(positions.length);
        for (int p : positions) if (p >= 0 && p < all.size()) out.add(all.get(p));
        return out;
    }

    /**
     * REFRESH_BALANCES: on-chain balances + pending for every wallet, 4 parallel lookups,
     * cancellable between wallets. DIRECT network: no proxy, no airplane mode — immediate when online.
     */
    private void runRefreshBalances(final boolean auto, Bundle options) {
        final WalletOps ops = WalletOps.get();
        final WalletStore store = WalletStore.get(this);
        // begin() runs synchronously on the main thread, so a second start intent always sees busy.
        final WalletOps.Snapshot s = ops.begin(WalletOps.Op.REFRESH_BALANCES, 0);
        Thread worker = new Thread(() -> {
            final List<WalletEntry> all = store.load(); // disk IO + parse stays off the main thread
            final int total = all.size();
            s.total = total;
            if (total == 0) {
                s.success = true;
                s.message = getString(R.string.walletops_finished_refresh);
                ops.finish(s);
                scheduleRelease();
                return;
            }
            final AppConfig cfg = AppConfig.get(WalletOpsService.this);
            final Http http = Http.create(cfg.userAgent(), BALANCE_TIMEOUT_MS, null); // DIRECT — never a proxy
            final XeApi api = new XeApi(http, cfg.baseUrl(), cfg.faucetUrl(), cfg.asset());
            final AtomicInteger done = new AtomicInteger();
            refreshPool = Executors.newFixedThreadPool(REFRESH_POOL_SIZE);
            try {
                for (final WalletEntry w : all) {
                    refreshPool.execute(() -> {
                        if (ops.isCancelled()) return;
                        WalletOps.Balance b = new WalletOps.Balance();
                        try {
                            String ua = Ua.forWallet(w.address);
                            XeApi.Balances bal = api.getBalance(w.address, ua);
                            b.balance = Engine.formatMicro(bal.spendable);
                            BigInteger pending = BigInteger.ZERO;
                            for (XeApi.PendingSend p : api.getPending(w.address, ua)) pending = pending.add(p.amount);
                            b.pending = pending.signum() > 0 ? Engine.formatMicro(pending) : "";
                        } catch (Exception e) {
                            b.error = true;
                        }
                        ops.putBalance(w.address, b);
                        int d = done.incrementAndGet();
                        s.done = d;
                        s.currentAddress = w.address;
                        s.message = d + " / " + total;
                        ops.publish(s);
                        notifyProgress(s, d == total);
                    });
                }
                refreshPool.shutdown();
                while (!refreshPool.awaitTermination(1, TimeUnit.SECONDS)) {
                    // loop until every lookup returned; cancel is checked per wallet above
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                refreshPool = null;
                s.cancelled = ops.isCancelled();
                s.success = true;
                s.done = done.get();
                s.message = s.cancelled
                        ? getString(R.string.walletops_cancelled_refresh)
                        : getString(R.string.walletops_finished_refresh);
                ops.finish(s);
                postFinishedNotification(s, auto);
                scheduleRelease();
            }
        }, "myxe-walletops-refresh");
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }

    // ---- start helpers (UI side) ----

    /** Starts a CREATE op. Returns false (and does nothing) when another op is running. */
    public static boolean startCreate(Context context, int count, String prefix, String password) {
        if (WalletOps.get().isBusy()) return false;
        Intent i = opIntent(context, WalletOps.Op.CREATE);
        i.putExtra(EXTRA_COUNT, count);
        if (prefix != null) i.putExtra(EXTRA_PREFIX, prefix);
        if (password != null && !password.isEmpty()) i.putExtra(EXTRA_PASSWORD, password);
        ContextCompat.startForegroundService(context, i);
        return true;
    }

    /** Starts an IMPORT op on the SAF document (legacy two-flag flow). Returns false when busy. */
    public static boolean startImport(Context context, Uri uri, boolean replace, boolean skipDuplicates) {
        if (WalletOps.get().isBusy()) return false;
        Intent i = opIntent(context, WalletOps.Op.IMPORT);
        i.putExtra(EXTRA_URI, uri);
        i.putExtra(EXTRA_REPLACE, replace);
        i.putExtra(EXTRA_SKIP_DUP, skipDuplicates);
        ContextCompat.startForegroundService(context, i);
        return true;
    }

    /**
     * Starts an IMPORT op on the SAF document with the import dialog's options
     * ({@link #OPT_ONLY_WITH_BALANCE}, {@link #OPT_DUPLICATES}, {@link #OPT_PASSWORD}).
     * Returns false when another op is running.
     */
    public static boolean startImport(Context context, Uri uri, Bundle options) {
        if (WalletOps.get().isBusy()) return false;
        Intent i = opIntent(context, WalletOps.Op.IMPORT);
        i.putExtra(EXTRA_URI, uri);
        if (options != null && !options.isEmpty()) i.putExtra(EXTRA_OPTIONS, options);
        ContextCompat.startForegroundService(context, i);
        return true;
    }

    /** Starts an EXPORT op on the SAF document (positions null = all wallets). Returns false when busy. */
    public static boolean startExport(Context context, Uri uri, int[] positions) {
        return startExport(context, uri, positions, null);
    }

    /**
     * Starts an EXPORT op on the SAF document with the export dialog's options
     * ({@link #OPT_ONLY_WITH_BALANCE}, {@link #OPT_PASSWORD}); positions null = all wallets.
     * Returns false when another op is running.
     */
    public static boolean startExport(Context context, Uri uri, int[] positions, Bundle options) {
        if (WalletOps.get().isBusy()) return false;
        Intent i = opIntent(context, WalletOps.Op.EXPORT);
        i.putExtra(EXTRA_URI, uri);
        if (positions != null) i.putExtra(EXTRA_POSITIONS, positions);
        if (options != null && !options.isEmpty()) i.putExtra(EXTRA_OPTIONS, options);
        ContextCompat.startForegroundService(context, i);
        return true;
    }

    /**
     * Starts the direct on-chain balance refresh. {@code auto} marks an app-initiated (non-user)
     * refresh: silent completion, and the fragment cancels it when its UI goes away.
     */
    public static boolean startRefreshBalances(Context context, boolean auto) {
        if (WalletOps.get().isBusy()) return false;
        Intent i = opIntent(context, WalletOps.Op.REFRESH_BALANCES);
        i.putExtra(EXTRA_AUTO, auto);
        ContextCompat.startForegroundService(context, i);
        return true;
    }

    private static Intent opIntent(Context context, WalletOps.Op op) {
        Intent i = new Intent(context, WalletOpsService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_OP, op.name());
        return i;
    }

    // ---- lifecycle ----

    private void reject() {
        LogStore.get(this).add(LogEntry.of(LogLevel.WARN, LogCategory.WALLET,
                "Operasi dompet ditolak", "Operasi lain sedang berjalan."));
        try {
            String text = getString(R.string.walletops_busy_rejected);
            Notification n = new NotificationCompat.Builder(this, CHANNEL_WALLETOPS_EVENTS)
                    .setSmallIcon(R.drawable.ic_stat_myxe)
                    .setContentTitle(getString(R.string.app_name))
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setContentIntent(contentIntent())
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .build();
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(REJECTED_ID, n);
        } catch (Exception ignored) {
        }
    }

    /**
     * Must run for EVERY onStartCommand: each startForegroundService() call obliges the service to
     * reach the foreground again — even when it already is foreground. Skipping it (old fast path)
     * leaves the system's FGS timeout armed; if the previous op's cleanup then stops the service,
     * the app crashes with ForegroundServiceDidNotStartInTimeException.
     */
    private void ensureForeground() {
        Notification n = buildNotification(WalletOps.get().snapshot());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
        foregroundStarted = true;
        acquireWakeLock();
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyXE::WalletOpsLock");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L);
        } catch (Exception ignored) {
        }
    }

    /**
     * Deferred, main-thread teardown. Stopping the service from the worker thread at the exact
     * moment a follow-up {@code startForegroundService()} lands is the classic
     * ForegroundServiceDidNotStartInTimeException race; the delay keeps the service alive long
     * enough for the pending start to be delivered (and foregrounded) first.
     */
    private void scheduleRelease() {
        mainHandler.removeCallbacks(releaseTask);
        mainHandler.postDelayed(releaseTask, TEARDOWN_DELAY_MS);
    }

    /**
     * Tears the service down. With {@code force == false} (the normal op-finish path) a follow-up
     * op may already be starting: the main thread posts {@code onFinished} listeners (which can
     * start the next op) while this worker thread cleans up — when one is running, keep the
     * service alive, foregrounded, and leave its refresh pool intact.
     */
    private void releaseResources(boolean force) {
        if (!force && WalletOps.get().isBusy()) return;
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
        ExecutorService pool = refreshPool;
        if (pool != null) pool.shutdownNow();
        refreshPool = null;
        if (foregroundStarted) {
            foregroundStarted = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
        stopSelf();
    }

    // ---- notifications ----

    public static void createChannels(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel progress = new NotificationChannel(CHANNEL_WALLETOPS,
                context.getString(R.string.walletops_channel), NotificationManager.IMPORTANCE_LOW);
        progress.setDescription(context.getString(R.string.walletops_channel_desc));
        progress.setShowBadge(false);
        progress.setSound(null, null);
        nm.createNotificationChannel(progress);
        NotificationChannel events = new NotificationChannel(CHANNEL_WALLETOPS_EVENTS,
                context.getString(R.string.walletops_channel_events), NotificationManager.IMPORTANCE_DEFAULT);
        events.setDescription(context.getString(R.string.walletops_channel_events_desc));
        nm.createNotificationChannel(events);
    }

    private PendingIntent contentIntent() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent cancelIntent() {
        Intent i = new Intent(this, WalletOpsService.class);
        i.setAction(ACTION_CANCEL);
        return PendingIntent.getService(this, ACTION_CANCEL.hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification(WalletOps.Snapshot s) {
        String title;
        switch (s.op) {
            case CREATE:
                title = getString(R.string.busy_creating);
                break;
            case IMPORT:
                title = getString(R.string.busy_importing);
                break;
            case EXPORT:
                title = getString(R.string.busy_exporting);
                break;
            default:
                title = getString(R.string.walletops_notif_refresh);
                break;
        }
        String text;
        if (s.phase != WalletOps.Phase.RUNNING) {
            // pre-op state, like RunService's preparing placeholder
            title = getString(R.string.app_name);
            text = getString(R.string.notif_preparing);
        } else if (s.total > 0) {
            text = s.done + " / " + s.total;
            if (s.currentAddress != null && !s.currentAddress.isEmpty()) {
                text += " · " + WalletEntry.shortHex(s.currentAddress, 8, 6);
            }
        } else {
            text = s.message == null || s.message.isEmpty() ? getString(R.string.notif_preparing) : s.message;
        }
        boolean indeterminate = s.phase != WalletOps.Phase.RUNNING || s.total <= 0;
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_WALLETOPS)
                .setSmallIcon(R.drawable.ic_stat_myxe)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(title + "\n" + text))
                .setContentIntent(contentIntent())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(100, s.percent(), indeterminate);
        if (s.phase == WalletOps.Phase.RUNNING) {
            b.addAction(R.drawable.ic_stop, getString(R.string.walletops_notif_cancel), cancelIntent());
        }
        return b.build();
    }

    /** Throttled ongoing-notification update: at most every ~500 ms plus every CHECKPOINT-th item and the last one. */
    private void notifyProgress(WalletOps.Snapshot s, boolean force) {
        if (!foregroundStarted) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && s.done % CHECKPOINT != 0 && now - lastNotify < 500) return;
        lastNotify = now;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(s));
        } catch (Exception ignored) {
        }
    }

    /** Completion notification: tap opens the app, autoCancel. Skipped for silent auto refreshes. */
    private void postFinishedNotification(WalletOps.Snapshot s, boolean auto) {
        if (auto && s.op == WalletOps.Op.REFRESH_BALANCES) return;
        try {
            String title;
            if (s.cancelled) {
                title = getString(R.string.walletops_cancelled);
            } else if (s.success) {
                switch (s.op) {
                    case CREATE:
                        title = getString(R.string.walletops_finished_create, s.done);
                        break;
                    case IMPORT:
                        title = getString(R.string.walletops_finished_import, s.done);
                        break;
                    case EXPORT:
                        title = getString(R.string.walletops_finished_export);
                        break;
                    default:
                        title = getString(R.string.walletops_finished_refresh);
                        break;
                }
            } else {
                title = getString(R.string.walletops_failed);
            }
            String text = s.message == null ? "" : s.message;
            Notification n = new NotificationCompat.Builder(this, CHANNEL_WALLETOPS_EVENTS)
                    .setSmallIcon(R.drawable.ic_stat_myxe)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text.isEmpty() ? title : text))
                    .setAutoCancel(true)
                    .setContentIntent(contentIntent())
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .build();
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(FINISHED_ID, n);
        } catch (Exception ignored) {
        }
    }
}
