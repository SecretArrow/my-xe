package com.secretarrow.myxe.ui;

import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogCategory;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogLevel;
import com.secretarrow.myxe.core.log.LogStore;
import com.secretarrow.myxe.core.net.Http;
import com.secretarrow.myxe.core.net.XeApi;
import com.secretarrow.myxe.core.wallet.WalletEntry;
import com.secretarrow.myxe.core.wallet.WalletStore;
import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.Engine;

import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Dompet tab: list, create/import/export, details, rename/delete. */
public final class WalletsFragment extends Fragment implements WalletStore.Listener, WalletAdapter.Callbacks {
    private WalletStore store;
    private WalletAdapter adapter;
    private RecyclerView list;
    private View emptyState;
    private TextView tvCount;
    private TextView tvTotal;
    private androidx.swiperefreshlayout.widget.SwipeRefreshLayout swipe;
    /** Serial executor for wallet tasks (create/import/export) so heavy crypto never queues behind network calls. */
    private final ExecutorService tasks = Executors.newSingleThreadExecutor();
    /** Small pool for balance lookups (parallel, cancellable by generation). */
    private final ExecutorService balancePool = Executors.newFixedThreadPool(4);
    private final java.util.concurrent.atomic.AtomicInteger balanceGeneration = new java.util.concurrent.atomic.AtomicInteger();
    private final Map<String, WalletAdapter.Balance> balances = new HashMap<>();
    private Uri pendingImportUri;
    private boolean pendingExportAll = true;
    private List<Integer> pendingExportPositions;

    private final ActivityResultLauncher<String[]> openFile =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    pendingImportUri = uri;
                    showImportOptions();
                }
            });
    private final ActivityResultLauncher<String> createFile =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), uri -> {
                if (uri != null) performExport(uri);
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_wallets, container, false);
        store = WalletStore.get(requireContext());
        adapter = new WalletAdapter(this);
        list = v.findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        list.setAdapter(adapter);
        emptyState = v.findViewById(R.id.empty_state);
        tvCount = v.findViewById(R.id.tv_wallet_count);
        tvTotal = v.findViewById(R.id.tv_total);
        swipe = v.findViewById(R.id.swipe);
        swipe.setOnRefreshListener(this::refreshBalances);
        v.findViewById(R.id.btn_refresh).setOnClickListener(x -> refreshBalances());
        ExtendedFloatingActionButton fab = v.findViewById(R.id.fab_add);
        fab.setOnClickListener(x -> showAddMenu());
        return v;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        refreshList();
        refreshBalances();
    }

    @Override
    public void onStart() {
        super.onStart();
        store.addListener(this);
    }

    @Override
    public void onStop() {
        store.removeListener(this);
        super.onStop();
    }

    @Override
    public void onDestroy() {
        balanceGeneration.incrementAndGet(); // cancels any in-flight balance refresh
        balancePool.shutdownNow();
        tasks.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onWalletsChanged(List<WalletEntry> wallets) {
        if (getView() == null) return;
        requireActivity().runOnUiThread(this::refreshList);
    }

    private void refreshList() {
        List<WalletEntry> all = store.load();
        adapter.submitList(new ArrayList<>(all));
        emptyState.setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
        tvCount.setText(getString(R.string.wallets_count, all.size()));
    }

    // ---- balances ----

    /**
     * Balance refresh runs on its own pool (4 parallel lookups) and is cancellable: a new refresh
     * invalidates the previous generation, so it can never wedge the task queue that wallet
     * creation/import also uses — and the list keeps updating as results arrive.
     */
    private void refreshBalances() {
        if (getView() == null || !isAdded()) return;
        List<WalletEntry> all = store.load();
        if (all.isEmpty()) {
            swipe.setRefreshing(false);
            return;
        }
        final int gen = balanceGeneration.incrementAndGet();
        AppConfig cfg = AppConfig.get(requireContext());
        swipe.setRefreshing(true);
        Http http = Http.create(cfg.userAgent(), 15000, cfg.proxyEnabled() ? cfg.proxyLines() : new ArrayList<>());
        XeApi api = new XeApi(http, cfg.baseUrl(), cfg.faucetUrl(), cfg.asset());
        java.util.concurrent.atomic.AtomicInteger remaining = new java.util.concurrent.atomic.AtomicInteger(all.size());
        for (WalletEntry w : all) {
            balancePool.execute(() -> {
                boolean stale = balanceGeneration.get() != gen || !isAdded();
                WalletAdapter.Balance b = new WalletAdapter.Balance();
                if (!stale) {
                    try {
                        XeApi.Balances bal = api.getBalance(w.address);
                        b.balance = Engine.formatMicro(bal.spendable);
                        BigInteger pending = BigInteger.ZERO;
                        for (XeApi.PendingSend p : api.getPending(w.address)) pending = pending.add(p.amount);
                        b.pending = pending.signum() > 0 ? Engine.formatMicro(pending) : "";
                    } catch (Exception e) {
                        b.error = true;
                    }
                    synchronized (balances) {
                        balances.put(w.address, b);
                    }
                }
                int left = remaining.decrementAndGet();
                if (stale) return;
                boolean finalBatch = left == 0;
                if (left % 10 == 0 || finalBatch) {
                    onUi(() -> {
                        if (getView() == null) return;
                        adapter.setBalances(copyBalances());
                        tvTotal.setText(getString(R.string.wallets_total, sumBalances(), cfg.asset()));
                        if (finalBatch) swipe.setRefreshing(false);
                    });
                }
            });
        }
    }

    private BigInteger sumBalances() {
        BigInteger total = BigInteger.ZERO;
        synchronized (balances) {
            for (WalletAdapter.Balance b : balances.values()) {
                if (!b.error && b.balance != null && !b.balance.equals("…")) {
                    try {
                        total = total.add(new java.math.BigDecimal(b.balance).movePointRight(Engine.ACCOUNT_DECIMALS).toBigIntegerExact());
                    } catch (ArithmeticException | NumberFormatException ignored) {
                        // spendable display was rounded; fall back below
                    }
                }
            }
        }
        return total;
    }

    private void onUi(Runnable r) {
        if (!isAdded()) return;
        requireActivity().runOnUiThread(() -> {
            if (isAdded()) r.run();
        });
    }

    private Map<String, WalletAdapter.Balance> copyBalances() {
        synchronized (balances) {
            return new HashMap<>(balances);
        }
    }

    // ---- add menu ----

    private void showAddMenu() {
        String[] items = {
                getString(R.string.wallet_action_create),
                getString(R.string.wallet_action_import_file),
                getString(R.string.wallet_action_import_phrase),
                getString(R.string.wallet_action_export_all),
        };
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.wallet_add)
                .setItems(items, (d, which) -> {
                    if (which == 0) showCreateDialog();
                    else if (which == 1) openFile.launch(new String[]{"application/json", "text/plain", "*/*"});
                    else if (which == 2) showImportPhraseDialog();
                    else {
                        pendingExportAll = true;
                        createFile.launch("wallets.json");
                    }
                })
                .show();
    }

    private void showCreateDialog() {
        View v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_create_wallet, null);
        TextInputEditText etCount = v.findViewById(R.id.et_count);
        TextInputEditText etPrefix = v.findViewById(R.id.et_prefix);
        TextInputEditText etPassword = v.findViewById(R.id.et_password);
        etCount.setText(R.string.default_wallet_count);
        etPrefix.setText(R.string.default_wallet_prefix);
        TextInputLayout tilCount = til(etCount);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.create_title)
                .setView(v)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.create_button, null);
        androidx.appcompat.app.AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(x -> {
            int count;
            try {
                count = Integer.parseInt(etCount.getText().toString().trim());
                if (count < 1 || count > 5000) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                tilCount.setError("1–5000");
                return;
            }
            String prefix = etPrefix.getText() == null ? "" : etPrefix.getText().toString().trim();
            String password = etPassword.getText() == null ? "" : etPassword.getText().toString();
            if (!password.isEmpty() && password.length() < WalletStore.MIN_PASSWORD_LENGTH) {
                til(etPassword).setError(getString(R.string.create_password_hint));
                return;
            }
            // Close the form right away and hand over to a cancellable progress overlay so the
            // UI never looks frozen while PBKDF2 grinds in the background.
            long started = System.currentTimeMillis();
            dialog.dismiss();
            BusyDialog busy = BusyDialog.show(this, getString(R.string.busy_creating), true);
            tasks.execute(() -> {
                List<WalletEntry> created = new ArrayList<>();
                try {
                    int done = 0;
                    while (done < count && !busy.isCancelled()) {
                        int batch = Math.min(10, count - done);
                        created.addAll(store.createWallets(batch, prefix, password));
                        done += batch;
                        int doneNow = done;
                        busy.progress(doneNow, count, getString(R.string.create_progress, doneNow, count));
                    }
                    if (created.isEmpty()) {
                        LogStore.get(requireContext()).add(LogEntry.of(LogLevel.WARN, LogCategory.WALLET, "Pembuatan dibatalkan", "Tidak ada wallet yang dibuat."));
                    } else {
                        String note = busy.isCancelled()
                                ? getString(R.string.create_cancelled, created.size(), count)
                                : created.size() + " wallet baru (" + (password.isEmpty() ? "password unik per wallet" : "password dari setelan") + ")";
                        LogStore.get(requireContext()).add(LogEntry.of(LogLevel.SUCCESS, LogCategory.WALLET, "Wallet dibuat", note)
                                .detail("Jumlah", created.size(), "Awalan", prefix,
                                        "Index", created.get(0).index + "–" + created.get(created.size() - 1).index,
                                        "Durasi", Ui.formatDuration(System.currentTimeMillis() - started)));
                    }
                } catch (Throwable e) {
                    LogStore.get(requireContext()).add(LogEntry.of(LogLevel.ERROR, LogCategory.WALLET, "Gagal membuat wallet",
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                    onUi(() -> Ui.error(requireContext(), e.getMessage() == null ? "Gagal membuat wallet" : e.getMessage()));
                } finally {
                    busy.dismiss();
                    busy.awaitDismissed(2000);
                    onUi(this::refreshBalances);
                }
            });
        }));
        dialog.show();
    }

    private void showImportPhraseDialog() {
        View v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_import_phrase, null);
        EditText etPhrase = v.findViewById(R.id.et_phrase);
        EditText etName = v.findViewById(R.id.et_name);
        EditText etPassword = v.findViewById(R.id.et_password);
        TextInputLayout tilPhrase = til(etPhrase);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.import_phrase_title)
                .setView(v)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.import_button, null).create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(x -> {
            String phrase = etPhrase.getText() == null ? "" : etPhrase.getText().toString().trim();
            String password = etPassword.getText() == null ? "" : etPassword.getText().toString();
            if (!password.isEmpty() && password.length() < WalletStore.MIN_PASSWORD_LENGTH) {
                til(etPassword).setError(getString(R.string.create_password_hint));
                return;
            }
            dialog.getButton(-1).setEnabled(false);
            BusyDialog busy = BusyDialog.show(this, getString(R.string.busy_importing), false);
            tasks.execute(() -> {
                try {
                    WalletEntry e = store.addFromPhrase(phrase, etName.getText() == null ? "" : etName.getText().toString(), password);
                    LogStore.get(requireContext()).add(LogEntry.of(LogLevel.SUCCESS, LogCategory.WALLET, "Wallet diimpor", e.name + " dari recovery phrase")
                            .wallet(e.index, e.name, e.address));
                    onUi(() -> {
                        dialog.dismiss();
                        refreshBalances();
                    });
                } catch (Throwable ex) {
                    busy.dismiss();
                    onUi(() -> {
                        dialog.getButton(-1).setEnabled(true);
                        tilPhrase.setError(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                    });
                }
                busy.dismiss();
            });
        }));
        dialog.show();
    }

    private void showImportOptions() {
        final boolean[] replace = {false};
        final boolean[] skip = {true};
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.import_file_title)
                .setMultiChoiceItems(new String[]{getString(R.string.import_file_replace), getString(R.string.import_file_skip_dup)},
                        new boolean[]{false, true}, (d, which, isChecked) -> {
                            if (which == 0) replace[0] = isChecked;
                            else skip[0] = isChecked;
                        })
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_import, (d, which) -> performImport(replace[0], skip[0]))
                .show();
    }

    private void performImport(boolean replace, boolean skip) {
        if (pendingImportUri == null) return;
        Uri uri = pendingImportUri;
        pendingImportUri = null;
        BusyDialog busy = BusyDialog.show(this, getString(R.string.busy_importing), false);
        tasks.execute(() -> {
            try (InputStream in = requireContext().getContentResolver().openInputStream(uri)) {
                int added = store.importFrom(in, replace, skip);
                LogStore.get(requireContext()).add(LogEntry.of(LogLevel.SUCCESS, LogCategory.WALLET, "Impor wallet",
                        added + " wallet diimpor (" + (replace ? "ganti semua" : "tambahkan") + ")"));
                onUi(() -> {
                    refreshList();
                    refreshBalances();
                    Ui.info(requireContext(), getString(R.string.import_file_title),
                            added == 0 ? getString(R.string.import_nothing) : getString(R.string.import_done, added));
                });
            } catch (Throwable e) {
                onUi(() -> Ui.error(requireContext(), getString(R.string.import_failed, e.getMessage())));
            } finally {
                busy.dismiss();
            }
        });
    }

    private void performExport(Uri uri) {
        List<Integer> positions = pendingExportPositions;
        boolean exportAll = pendingExportAll;
        pendingExportPositions = null;
        BusyDialog busy = BusyDialog.show(this, getString(R.string.busy_exporting), false);
        tasks.execute(() -> {
            try (OutputStream out = requireContext().getContentResolver().openOutputStream(uri)) {
                if (exportAll || positions == null) store.exportTo(out);
                else store.exportTo(out, positions);
                LogStore.get(requireContext()).add(LogEntry.of(LogLevel.INFO, LogCategory.WALLET, "Ekspor wallet", uri.getLastPathSegment()));
                onUi(() -> {
                    if (getView() != null) {
                        ExtendedFloatingActionButton fab = getView().findViewById(R.id.fab_add);
                        fab.setText(R.string.export_done);
                        fab.postDelayed(() -> fab.setText(R.string.wallet_add), 2000);
                    }
                });
            } catch (Throwable e) {
                onUi(() -> Ui.error(requireContext(), getString(R.string.export_failed, e.getMessage())));
            } finally {
                busy.dismiss();
            }
        });
    }

    // ---- item callbacks ----

    @Override
    public void onClick(WalletEntry w, int position) {
        showDetails(w);
    }

    @Override
    public void onLongClick(WalletEntry w, int position) {
        String[] items = {getString(R.string.wallet_copy_address), getString(R.string.wallet_rename),
                getString(R.string.wallet_action_export_all).replace("semua dompet", "dompet ini"), getString(R.string.wallet_delete)};
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(w.name)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        Ui.copy(requireContext(), "address", w.address);
                        Ui.info(requireContext(), getString(R.string.wallet_copy_address), w.address);
                    } else if (which == 1) {
                        showRename(w, position);
                    } else if (which == 2) {
                        pendingExportAll = false;
                        pendingExportPositions = java.util.Collections.singletonList(position);
                        createFile.launch(safeName(w.name) + ".json");
                    } else {
                        new MaterialAlertDialogBuilder(requireContext())
                                .setMessage(getString(R.string.wallet_delete_confirm, w.name))
                                .setNegativeButton(R.string.action_cancel, null)
                                .setPositiveButton(R.string.wallet_delete, (d2, w2) -> {
                                    store.remove(position);
                                    balances.remove(w.address);
                                    refreshList();
                                })
                                .show();
                    }
                })
                .show();
    }

    /** The TextInputLayout that wraps an EditText (walks up the view tree). */
    private static TextInputLayout til(EditText et) {
        android.view.ViewParent p = et.getParent();
        while (p != null) {
            if (p instanceof TextInputLayout) return (TextInputLayout) p;
            p = p.getParent();
        }
        throw new IllegalStateException("TextInputLayout not found");
    }

    private static String safeName(String s) {
        return s == null ? "wallet" : s.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private void showRename(WalletEntry w, int position) {
        EditText et = new EditText(requireContext());
        et.setText(w.name);
        et.setSingleLine(true);
        LinearLayout wrap = new LinearLayout(requireContext());
        int p = (int) (24 * getResources().getDisplayMetrics().density);
        wrap.setPadding(p, p / 2, p, 0);
        wrap.addView(et);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.wallet_rename)
                .setView(wrap)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_save, (d, which) -> {
                    String name = et.getText().toString().trim();
                    if (!name.isEmpty()) store.rename(position, name);
                })
                .show();
    }

    private void showDetails(WalletEntry w) {
        View v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_wallet_details, null);
        LinearLayout rows = v.findViewById(R.id.rows);
        Ui.kvRow(rows, getString(R.string.wallet_name), w.name, false);
        Ui.kvRow(rows, "Index", String.valueOf(w.index), false);
        Ui.kvRow(rows, "Address", w.address, true);
        Ui.kvRow(rows, "Public key", w.publicKey, true);
        WalletAdapter.Balance b = balances.get(w.address);
        String balance = b == null ? "…" : b.error ? "?" : b.balance + " " + AppConfig.get(requireContext()).asset();
        Ui.kvRow(rows, "Saldo", balance, false);
        Ui.kvRow(rows, "Seed (hex)", w.seedHex, true);
        Ui.kvRow(rows, "Recovery phrase", w.recoveryPhrase, true);
        Ui.kvRow(rows, "Password vault", w.password, true);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.wallet_details_title)
                .setIcon(R.drawable.ic_wallet)
                .setView(v)
                .setPositiveButton(R.string.action_close, null)
                .setNeutralButton(R.string.wallet_copy_address, (d, which) -> Ui.copy(requireContext(), "address", w.address))
                .show();
    }
}
