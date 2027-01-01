package com.secretarrow.myxe.ui;

import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogCategory;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Log tab: filter chips, live list, detail dialog on click, clear/export. */
public final class LogsFragment extends Fragment implements LogStore.Listener, LogAdapter.Callback {
    private LogStore store;
    private LogAdapter adapter;
    private RecyclerView list;
    private View emptyState;
    private TextView tvCount;
    private ChipGroup chips;
    private LogCategory filter;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ActivityResultLauncher<String> createFile =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), uri -> {
                if (uri != null) export(uri);
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_logs, container, false);
        store = LogStore.get(requireContext());
        adapter = new LogAdapter(this);
        list = v.findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        list.setAdapter(adapter);
        emptyState = v.findViewById(R.id.empty_state);
        tvCount = v.findViewById(R.id.tv_count);
        chips = v.findViewById(R.id.chips_filter);
        chips.setOnCheckedStateChangeListener((group, checkedIds) -> {
            int id = checkedIds.isEmpty() ? R.id.chip_all : checkedIds.get(0);
            filter = id == R.id.chip_faucet ? LogCategory.FAUCET
                    : id == R.id.chip_send ? LogCategory.SEND
                    : id == R.id.chip_airplane ? LogCategory.AIRPLANE
                    : id == R.id.chip_wallet ? LogCategory.WALLET
                    : id == R.id.chip_system ? LogCategory.SYSTEM : null;
            refresh();
        });
        v.findViewById(R.id.btn_clear).setOnClickListener(x -> new MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.logs_clear_confirm)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_clear, (d, w) -> store.clear())
                .show());
        v.findViewById(R.id.btn_export).setOnClickListener(x -> createFile.launch("my-xe-logs.json"));
        return v;
    }

    @Override
    public void onStart() {
        super.onStart();
        store.addListener(this);
        refresh();
    }

    @Override
    public void onStop() {
        store.removeListener(this);
        super.onStop();
    }

    @Override
    public void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onLogAdded(LogEntry entry) {
        refresh();
    }

    @Override
    public void onLogCleared() {
        refresh();
    }

    private void refresh() {
        if (getView() == null) return;
        List<LogEntry> all = filter == null ? store.all() : store.byCategory(filter);
        List<LogEntry> sorted = new ArrayList<>(all);
        Collections.reverse(sorted); // newest first
        adapter.submit(sorted);
        emptyState.setVisibility(sorted.isEmpty() ? View.VISIBLE : View.GONE);
        tvCount.setText(getString(R.string.log_count, sorted.size()));
    }

    private void export(Uri uri) {
        io.execute(() -> {
            try (java.io.OutputStream out = requireContext().getContentResolver().openOutputStream(uri)) {
                store.exportTo(out);
            } catch (Exception e) {
                if (isAdded()) requireActivity().runOnUiThread(() -> Ui.error(requireContext(), getString(R.string.export_failed, e.getMessage())));
            }
        });
    }

    @Override
    public void onClick(LogEntry e) {
        View v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_log_detail, null);
        ImageView icon = v.findViewById(R.id.iv_icon);
        icon.setImageResource(Ui.iconFor(e.level));
        icon.setColorFilter(Ui.colorFor(requireContext(), e.level));
        ((TextView) v.findViewById(R.id.tv_time)).setText(Ui.formatDateTime(e.time));
        ((TextView) v.findViewById(R.id.tv_message)).setText(e.message);
        LinearLayout rows = v.findViewById(R.id.rows);
        Ui.kvRow(rows, getString(R.string.log_level), e.level.name(), false);
        Ui.kvRow(rows, getString(R.string.log_category), Ui.categoryLabel(requireContext(), e.category), false);
        if (e.walletIndex != null || e.walletName != null) {
            Ui.kvRow(rows, getString(R.string.log_wallet), (e.walletIndex != null ? "#" + e.walletIndex + " " : "") + (e.walletName == null ? "" : e.walletName), false);
        }
        if (e.address != null) Ui.kvRow(rows, getString(R.string.log_address), e.address, true);
        if (e.httpStatus != null && e.httpStatus > 0) Ui.kvRow(rows, getString(R.string.log_http), String.valueOf(e.httpStatus), false);
        if (e.durationMs != null) Ui.kvRow(rows, getString(R.string.log_duration), e.durationMs + " ms", false);
        Ui.kvRow(rows, getString(R.string.log_id), String.valueOf(e.id), false);
        TextView details = v.findViewById(R.id.tv_details);
        details.setText(e.details == null || e.details.isEmpty() ? "—" : e.details);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(e.title)
                .setView(v)
                .setPositiveButton(R.string.action_close, null)
                .setNeutralButton(R.string.log_copy_details, (d, w) -> {
                    StringBuilder sb = new StringBuilder();
                    sb.append(e.title).append('\n').append(e.message).append('\n');
                    if (e.details != null) sb.append(e.details);
                    Ui.copy(requireContext(), "log", sb.toString());
                })
                .show();
    }
}
