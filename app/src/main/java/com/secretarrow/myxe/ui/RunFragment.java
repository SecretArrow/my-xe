package com.secretarrow.myxe.ui;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputLayout;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.wallet.WalletStore;
import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.RunManager;
import com.secretarrow.myxe.core.work.RunProgress;
import com.secretarrow.myxe.core.work.RunType;

/** Shared status-card rendering and start/pause/resume/stop wiring for the Faucet and Send screens. */
abstract class RunFragment extends Fragment implements RunManager.Listener {
    protected final Handler main = new Handler(Looper.getMainLooper());
    protected TextView tvState;
    protected TextView tvMessage;
    protected TextView tvAddress;
    protected TextView tvElapsed;
    protected LinearProgressIndicator progressOverall;
    protected TextView tvOverallPct;
    protected LinearProgressIndicator progressWallet;
    protected TextView tvRequest;
    protected TextView tvIp;
    protected MaterialButton btnStart;
    /** 2x2 run controls grid (fragment_run.xml): dedicated Jeda and Lanjutkan buttons. */
    protected MaterialButton btPause;
    protected MaterialButton btResume;
    protected MaterialButton btnStop;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (getView() == null || !isAdded()) return;
            RunProgress p = RunManager.get(requireContext()).getProgress();
            if (p.isRunning()) {
                tvElapsed.setText(Ui.formatDuration(p.elapsedMs()));
                main.postDelayed(this, 1000);
            }
        }
    };

    protected final ActivityResultLauncher<String> notificationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> startRun());

    protected abstract RunType type();

    /** Validates configuration, persists it and starts the run. */
    protected abstract void startRun();

    /** Renders the stat columns for this screen. */
    protected abstract void renderStats(RunProgress p, boolean mine);

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        tvState = view.findViewById(R.id.tv_state);
        tvMessage = view.findViewById(R.id.tv_message);
        tvAddress = view.findViewById(R.id.tv_address);
        tvElapsed = view.findViewById(R.id.tv_elapsed);
        progressOverall = view.findViewById(R.id.progress_overall);
        tvOverallPct = view.findViewById(R.id.tv_overall_pct);
        progressWallet = view.findViewById(R.id.progress_wallet);
        tvRequest = view.findViewById(R.id.tv_request);
        tvIp = view.findViewById(R.id.tv_ip);
        btnStart = view.findViewById(R.id.btn_start);
        btPause = view.findViewById(R.id.bt_pause);    // 2x2 grid
        btResume = view.findViewById(R.id.bt_resume);
        btnStop = view.findViewById(R.id.btn_stop);
        btnStart.setOnClickListener(x -> {
            if (RunManager.get(requireContext()).isRunning()) return; // guard against a double start
            if (WalletStore.get(requireContext()).count() == 0) {
                Ui.info(requireContext(), getString(R.string.wallets_empty_title), getString(R.string.wallets_empty_text));
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
                return;
            }
            startRun();
        });
        if (btPause != null) btPause.setOnClickListener(x -> RunManager.get(requireContext()).pause());
        if (btResume != null) btResume.setOnClickListener(x -> RunManager.get(requireContext()).resume());
        btnStop.setOnClickListener(x -> RunManager.get(requireContext()).stop());
    }

    @Override
    public void onStart() {
        super.onStart();
        RunManager rm = RunManager.get(requireContext());
        rm.addListener(this);
        render(rm.getProgress());
    }

    @Override
    public void onStop() {
        RunManager.get(requireContext()).removeListener(this);
        main.removeCallbacks(ticker);
        super.onStop();
    }

    @Override
    public void onLog(LogEntry entry) {
    }

    @Override
    public void onProgress(RunProgress progress) {
        render(progress);
    }

    @Override
    public void onStateChanged(RunManager.State state, RunType type) {
        if (isAdded()) render(RunManager.get(requireContext()).getProgress());
    }

    protected void render(RunProgress p) {
        if (getView() == null) return;
        RunManager rm = RunManager.get(requireContext());
        boolean mine = p.type == type();
        boolean running = mine && rm.isRunning();
        boolean paused = mine && rm.isPaused();
        btnStart.setEnabled(!rm.isRunning());
        if (btPause != null) btPause.setEnabled(running && !paused);
        if (btResume != null) btResume.setEnabled(paused);
        btnStop.setEnabled(running);
        if (!mine) {
            tvState.setText(R.string.faucet_state_idle);
        } else if (rm.isPaused()) {
            tvState.setText(R.string.faucet_state_paused);
        } else switch (p.phase) {
            case AIRPLANE:
                tvState.setText(R.string.faucet_state_airplane);
                break;
            case FINISHED:
            case IDLE:
                tvState.setText(p.endReason == null || p.endReason.isEmpty() ? getString(R.string.faucet_state_idle) : p.endReason);
                break;
            default:
                tvState.setText(R.string.faucet_state_running);
        }
        tvMessage.setText(p.message == null || p.message.isEmpty() ? getString(R.string.faucet_current_none) : p.message);
        tvAddress.setText(p.currentAddress == null ? "" : p.currentAddress);
        int overall = mine ? p.overallPercent() : 0;
        progressOverall.setIndeterminate(mine && running && p.phase == RunProgress.Phase.AIRPLANE);
        progressOverall.setProgressCompat(overall, true);
        tvOverallPct.setText(overall + "%");
        progressWallet.setIndeterminate(mine && running && p.requestsPerWallet == 0 && p.phase != RunProgress.Phase.AIRPLANE);
        progressWallet.setProgressCompat(mine ? p.walletPercent() : 0, true);
        String perWallet = p.requestsPerWallet == 0 ? "∞" : String.valueOf(p.requestsPerWallet);
        boolean withBalance = mine && !p.balanceTarget.isEmpty();
        tvRequest.setText(!mine || p.walletCount <= 0 ? ""
                : withBalance
                    ? getString(R.string.request_line_balance, p.walletIndex + 1, p.walletCount, p.requestIndex, perWallet, p.balanceCurrent, p.balanceTarget)
                    : p.round > 0
                        ? getString(R.string.request_line_round, p.walletIndex + 1, p.walletCount, p.requestIndex, perWallet, p.round + 1)
                        : getString(R.string.request_line, p.walletIndex + 1, p.walletCount, p.requestIndex, perWallet));
        renderStats(p, mine);
        if (mine && (!p.ipBefore.isEmpty() || !p.ipAfter.isEmpty())) {
            tvIp.setVisibility(View.VISIBLE);
            tvIp.setText(getString(R.string.ip_line, p.ipBefore, p.ipAfter));
        } else {
            tvIp.setVisibility(View.GONE);
        }
        tvElapsed.setText(mine ? Ui.formatDuration(p.elapsedMs()) : "");
        main.removeCallbacks(ticker);
        if (mine && running && p.isRunning()) main.postDelayed(ticker, 1000);
    }

    protected View view(int id) {
        return requireView().findViewById(id);
    }

    protected TextView text(int id) {
        return requireView().findViewById(id);
    }

    /** Reads a non-negative integer field; shows an inline error and returns -1 when invalid. */
    protected int readInt(EditText et, int min, int max) {
        try {
            int v = Integer.parseInt(et.getText().toString().trim());
            if (v < min || v > max) {
                error(et, min + "–" + max);
                return -1;
            }
            return v;
        } catch (NumberFormatException e) {
            error(et, min + "–" + max);
            return -1;
        }
    }

    protected void error(EditText et, String message) {
        android.view.ViewParent p = et.getParent();
        while (p != null) {
            if (p instanceof TextInputLayout) {
                ((TextInputLayout) p).setError(message);
                return;
            }
            p = p.getParent();
        }
    }

    protected void clearError(EditText et) {
        android.view.ViewParent p = et.getParent();
        while (p != null) {
            if (p instanceof TextInputLayout) {
                ((TextInputLayout) p).setError(null);
                return;
            }
            p = p.getParent();
        }
    }

    protected static AppConfig config(Context c) {
        return AppConfig.get(c);
    }
}
