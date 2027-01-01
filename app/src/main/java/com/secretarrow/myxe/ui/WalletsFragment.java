package com.secretarrow.myxe.ui;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import com.secretarrow.myxe.core.wallet.Transfer;
import com.secretarrow.myxe.core.wallet.WalletEntry;
import com.secretarrow.myxe.core.wallet.WalletStore;
import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.Engine;
import com.secretarrow.myxe.core.work.WalletOps;
import com.secretarrow.myxe.core.work.WalletOpsService;

import java.io.InputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dompet tab: list, create/import/export, details, rename/delete.
 *
 * <p>All heavy operations (bulk create, file import/export, on-chain balance refresh) run in
 * {@link WalletOpsService} — a foreground service — so they keep working when the app is
 * backgrounded. This fragment is a pure observer of {@link WalletOps}: while visible it shows a
 * BusyDialog (Sembunyikan/Batalkan; back = hide) for bulk ops, re-attaching on resume, and renders
 * incremental balance-refresh results into the list. Single-wallet quick ops (phrase import,
 * rename, delete, details) stay on the fragment executor / main thread.</p>
 */
public final class WalletsFragment extends Fragment implements WalletStore.Listener, WalletAdapter.Callbacks, WalletOps.Listener {
    private WalletStore store;
    private WalletAdapter adapter;
    private RecyclerView list;
    private View emptyState;
    private TextView tvCount;
    private TextView tvTotal;
    private androidx.swiperefreshlayout.widget.SwipeRefreshLayout swipe;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** Serial executor for the remaining single-wallet quick op (phrase import). */
    private final ExecutorService tasks = Executors.newSingleThreadExecutor();
    private final Map<String, WalletAdapter.Balance> balances = new HashMap<>();
    private Uri pendingImportUri;
    private Uri pendingExportUri;
    private boolean pendingExportAll = true;
    private List<Integer> pendingExportPositions;
    /** Tags of the option dialogs (they survive recreation; the host re-attaches their listeners). */
    private static final String TAG_IMPORT_OPTIONS = "importOptions";
    private static final String TAG_EXPORT_OPTIONS = "exportOptions";
    /** Dialog bound to the running bulk op (null when hidden or none). */
    private BusyDialog busy;
    /** User pressed Sembunyikan for the current op (stays hidden until the fragment stops). */
    private boolean busyHidden;
    /** An app-initiated (non-user) balance refresh is running; cancelled when this UI goes away. */
    private boolean autoRefreshActive;
    private int lastRenderedRefreshDone;

    private final ActivityResultLauncher<String[]> openFile =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    pendingImportUri = uri;
                    probeImportFile(uri);
                }
            });
    private final ActivityResultLauncher<String> createFile =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), uri -> {
                if (uri != null) {
                    pendingExportUri = uri;
                    showExportOptions();
                }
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
        // Option dialogs survive recreation on their own; re-attach their confirm listeners.
        ImportOptionsDialog importDlg =
                (ImportOptionsDialog) getChildFragmentManager().findFragmentByTag(TAG_IMPORT_OPTIONS);
        if (importDlg != null) importDlg.setListener(this::onImportConfirmed);
        ExportOptionsDialog exportDlg =
                (ExportOptionsDialog) getChildFragmentManager().findFragmentByTag(TAG_EXPORT_OPTIONS);
        if (exportDlg != null) exportDlg.setListener(this::onExportConfirmed);
        refreshList();
        startAutoRefresh();
    }

    @Override
    public void onStart() {
        super.onStart();
        store.addListener(this);
        WalletOps.get().addListener(this);
        refreshList();
        attachToRunningOp();
    }

    @Override
    public void onResume() {
        super.onResume();
        // Re-attach to a running op after the dialog was dismissed or the activity was recreated.
        attachToRunningOp();
    }

    @Override
    public void onStop() {
        store.removeListener(this);
        WalletOps.get().removeListener(this);
        busyHidden = false; // a fresh resume may re-attach to a still-running op
        super.onStop();
    }

    @Override
    public void onDestroy() {
        // Bulk ops belong to the service and keep running; only the *automatic* refresh is UI-scoped.
        if (autoRefreshActive && WalletOps.get().runningOp() == WalletOps.Op.REFRESH_BALANCES) {
            WalletOps.get().cancel();
        }
        autoRefreshActive = false;
        tasks.shutdownNow();
        super.onDestroy();
    }

    // ---- store listener (any thread; posted + guarded) ----

    @Override
    public void onWalletsChanged(final List<WalletEntry> wallets) {
        main.post(() -> {
            if (isAdded() && getView() != null) {
                adapter.submitList(new ArrayList<>(wallets));
                renderCount(wallets.size());
            }
        });
    }

    private void refreshList() {
        List<WalletEntry> all = store.load();
        adapter.submitList(new ArrayList<>(all));
        renderCount(all.size());
    }

    private void renderCount(int size) {
        emptyState.setVisibility(size == 0 ? View.VISIBLE : View.GONE);
        tvCount.setText(getString(R.string.wallets_count, size));
    }

    // ---- WalletOps observation ----

    /** Shows the bulk-op dialog (if hidden) or the refresh spinner for the currently running op. */
    private void attachToRunningOp() {
        WalletOps.Snapshot s = WalletOps.get().snapshot();
        if (s.phase != WalletOps.Phase.RUNNING) {
            // The op finished while this UI was away: drop the stale dialog/flags (the
            // notification covered the result) and make sure nothing lingers.
            if (busy != null) {
                busy.dismiss();
                busy = null;
            }
            busyHidden = false;
            autoRefreshActive = false;
            try {
                androidx.core.app.NotificationManagerCompat.from(requireContext()).cancel(WalletOpsService.FINISHED_ID);
            } catch (Exception ignored) {
            }
            return;
        }
        if (s.op == WalletOps.Op.REFRESH_BALANCES) {
            swipe.setRefreshing(true);
            renderRefreshResults();
            return;
        }
        if (busy == null && !busyHidden) {
            showBusyDialog(s.op);
        }
        if (busy != null) busy.progress(s.done, s.total, s.message);
    }

    @Override
    public void onProgress(WalletOps.Snapshot s) {
        if (getView() == null || !isAdded()) return;
        if (s.op == WalletOps.Op.REFRESH_BALANCES) {
            // incremental list updates, throttled like the old in-fragment pool (every ~10 results)
            if (s.done == s.total || s.done < lastRenderedRefreshDone || s.done - lastRenderedRefreshDone >= 10) {
                lastRenderedRefreshDone = s.done;
                renderRefreshResults();
            }
            swipe.setRefreshing(true);
        } else if (busy != null && !busyHidden) {
            busy.progress(s.done, s.total, s.message);
        }
    }

    @Override
    public void onFinished(WalletOps.Snapshot s) {
        if (getView() == null || !isAdded()) return;
        if (busy != null) {
            busy.dismiss();
            busy = null;
        }
        busyHidden = false;
        if (s.op == WalletOps.Op.REFRESH_BALANCES) {
            autoRefreshActive = false;
            lastRenderedRefreshDone = 0;
            renderRefreshResults();
            swipe.setRefreshing(false);
            return;
        }
        refreshList();
        // The result was visible here in the UI; drop the completion notification so it does not linger.
        try {
            androidx.core.app.NotificationManagerCompat.from(requireContext()).cancel(WalletOpsService.FINISHED_ID);
        } catch (Exception ignored) {
        }
        if (s.op == WalletOps.Op.IMPORT) {
            if (s.success) startFollowUpRefresh();
            // The service already renders import_done/nothing plus the skipped/invalid counts.
            Ui.info(requireContext(), getString(R.string.import_file_title),
                    s.success ? s.message : getString(R.string.import_failed, s.error));
        } else if (s.op == WalletOps.Op.EXPORT) {
            if (s.success) {
                ExtendedFloatingActionButton fab = getView().findViewById(R.id.fab_add);
                fab.setText(R.string.export_done);
                fab.postDelayed(() -> fab.setText(R.string.wallet_add), 2000);
            } else {
                Ui.error(requireContext(), getString(R.string.export_failed, s.error));
            }
        } else if (s.op == WalletOps.Op.CREATE) {
            if (s.success) startFollowUpRefresh();
            else Ui.error(requireContext(), s.message);
        }
    }

    /** Merges the service's balance results into the rows and the total line. */
    private void renderRefreshResults() {
        Map<String, WalletOps.Balance> results = WalletOps.get().balancesSnapshot();
        Map<String, WalletAdapter.Balance> converted = new HashMap<>();
        for (Map.Entry<String, WalletOps.Balance> e : results.entrySet()) {
            WalletAdapter.Balance b = new WalletAdapter.Balance();
            b.balance = e.getValue().balance == null || e.getValue().balance.isEmpty() ? "…" : e.getValue().balance;
            b.pending = e.getValue().pending == null ? "" : e.getValue().pending;
            b.error = e.getValue().error;
            converted.put(e.getKey(), b);
        }
        synchronized (balances) {
            balances.putAll(converted);
        }
        adapter.setBalances(copyBalances());
        tvTotal.setText(getString(R.string.wallets_total, sumBalances(), AppConfig.get(requireContext()).asset()));
    }

    // ---- balances (all on-chain lookups now run in the service) ----

    /** Segarkan button / swipe gesture: direct on-chain refresh for every wallet via the service. */
    private void refreshBalances() {
        if (getView() == null || !isAdded()) return;
        if (store.load().isEmpty()) {
            swipe.setRefreshing(false);
            return;
        }
        WalletOps ops = WalletOps.get();
        if (ops.isBusy()) {
            boolean refreshing = ops.runningOp() == WalletOps.Op.REFRESH_BALANCES;
            swipe.setRefreshing(refreshing);
            if (!refreshing) Ui.info(requireContext(), getString(R.string.app_name), getString(R.string.walletops_busy_rejected));
            return;
        }
        if (WalletOpsService.startRefreshBalances(requireContext(), false)) {
            autoRefreshActive = false; // a manual refresh supersedes any earlier auto op
            lastRenderedRefreshDone = 0;
            swipe.setRefreshing(true);
        }
    }

    private void startAutoRefresh() {
        if (store.load().isEmpty()) return;
        if (WalletOpsService.startRefreshBalances(requireContext(), true)) {
            autoRefreshActive = true;
            lastRenderedRefreshDone = 0;
            swipe.setRefreshing(true);
        }
    }

    /** Follow-up refresh after create/import completes (the old fragment did the same inline). */
    private void startFollowUpRefresh() {
        if (WalletOpsService.startRefreshBalances(requireContext(), true)) {
            autoRefreshActive = true;
            lastRenderedRefreshDone = 0;
            swipe.setRefreshing(true);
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
        main.post(() -> {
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
            // Close the form and hand over to the foreground service; the cancellable progress
            // overlay below keeps the UI responsive while the service works (even backgrounded).
            dialog.dismiss();
            busyHidden = false;
            if (!WalletOpsService.startCreate(requireContext(), count, prefix, password)) {
                Ui.info(requireContext(), getString(R.string.app_name), getString(R.string.walletops_busy_rejected));
                return;
            }
            showBusyDialog(WalletOps.Op.CREATE);
            busy.progress(0, count, getString(R.string.create_progress, 0, count));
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
            String name = etName.getText() == null ? "" : etName.getText().toString();
            // Capture the app context: the background task must never touch requireContext() after detach.
            final Context appContext = requireContext().getApplicationContext();
            BusyDialog busy = BusyDialog.show(this, getString(R.string.busy_importing), false);
            tasks.execute(() -> {
                try {
                    WalletEntry e = store.addFromPhrase(phrase, name, password);
                    LogStore.get(appContext).add(LogEntry.of(LogLevel.SUCCESS, LogCategory.WALLET, "Wallet diimpor", e.name + " dari recovery phrase")
                            .wallet(e.index, e.name, e.address));
                    onUi(() -> {
                        dialog.dismiss();
                        startFollowUpRefresh();
                    });
                } catch (Throwable ex) {
                    onUi(() -> {
                        dialog.getButton(-1).setEnabled(true);
                        tilPhrase.setError(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                    });
                } finally {
                    busy.dismiss();
                }
            });
        }));
        dialog.show();
    }

    /**
     * Pre-parses the picked file on the fragment executor ({@link Transfer#probe} consumes the
     * stream, so the SAF stream is opened fresh for the real parse later) and shows the import
     * options dialog with the preview line.
     */
    private void probeImportFile(final Uri uri) {
        final Context appContext = requireContext().getApplicationContext();
        final List<WalletEntry> existing = store.load();
        BusyDialog probeBusy = BusyDialog.show(this, getString(R.string.import_file_title), false);
        tasks.execute(() -> {
            Transfer.ImportSummary summary;
            try (InputStream in = appContext.getContentResolver().openInputStream(uri)) {
                summary = new Transfer().probe(in, existing);
            } catch (Exception e) {
                String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                onUi(() -> {
                    probeBusy.dismiss();
                    if (isAdded()) Ui.error(requireContext(), getString(R.string.import_failed, reason));
                });
                return;
            }
            final Transfer.ImportSummary parsed = summary;
            onUi(() -> {
                probeBusy.dismiss();
                if (!isAdded() || getView() == null) return;
                ImportOptionsDialog dlg = ImportOptionsDialog.newInstance(
                        Transfer.previewSummary(parsed), parsed.encrypted);
                dlg.setListener(this::onImportConfirmed);
                dlg.show(getChildFragmentManager(), TAG_IMPORT_OPTIONS);
            });
        });
    }

    private void onImportConfirmed(Transfer.ImportOptions opts) {
        Uri uri = pendingImportUri;
        if (uri == null) return; // selection lost across recreation: pick the file again
        pendingImportUri = null;
        android.os.Bundle options = new android.os.Bundle();
        options.putBoolean(WalletOpsService.OPT_ONLY_WITH_BALANCE, opts.onlyWithBalance);
        options.putString(WalletOpsService.OPT_DUPLICATES,
                opts.duplicates == null ? Transfer.DuplicateStrategy.SKIP.name() : opts.duplicates.name());
        if (opts.password != null && !opts.password.isEmpty()) {
            options.putString(WalletOpsService.OPT_PASSWORD, opts.password);
        }
        busyHidden = false;
        if (!WalletOpsService.startImport(requireContext(), uri, options)) {
            Ui.info(requireContext(), getString(R.string.app_name), getString(R.string.walletops_busy_rejected));
            return;
        }
        showBusyDialog(WalletOps.Op.IMPORT);
        busy.indeterminate();
    }

    /** Shows the export options dialog for the already-picked destination document. */
    private void showExportOptions() {
        ExportOptionsDialog dlg = ExportOptionsDialog.newInstance();
        dlg.setListener(this::onExportConfirmed);
        dlg.show(getChildFragmentManager(), TAG_EXPORT_OPTIONS);
    }

    private void onExportConfirmed(Transfer.ExportOptions opts) {
        Uri uri = pendingExportUri;
        if (uri == null) return; // selection lost across recreation: pick the destination again
        pendingExportUri = null;
        List<Integer> positions = pendingExportPositions;
        pendingExportPositions = null;
        int[] pos = null;
        if (!pendingExportAll && positions != null && !positions.isEmpty()) {
            pos = new int[positions.size()];
            for (int i = 0; i < positions.size(); i++) pos[i] = positions.get(i);
        }
        pendingExportAll = true;
        android.os.Bundle options = new android.os.Bundle();
        options.putBoolean(WalletOpsService.OPT_ONLY_WITH_BALANCE, opts.onlyWithBalance);
        if (opts.password != null && !opts.password.isEmpty()) {
            options.putString(WalletOpsService.OPT_PASSWORD, opts.password);
        }
        busyHidden = false;
        if (!WalletOpsService.startExport(requireContext(), uri, pos, options)) {
            Ui.info(requireContext(), getString(R.string.app_name), getString(R.string.walletops_busy_rejected));
            return;
        }
        showBusyDialog(WalletOps.Op.EXPORT);
        busy.indeterminate();
    }

    private void showBusyDialog(WalletOps.Op op) {
        String title;
        switch (op) {
            case CREATE:
                title = getString(R.string.busy_creating);
                break;
            case IMPORT:
                title = getString(R.string.busy_importing);
                break;
            default:
                title = getString(R.string.busy_exporting);
                break;
        }
        busy = BusyDialog.showBulk(this, title, () -> busyHidden = true, () -> WalletOps.get().cancel());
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
