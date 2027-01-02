package com.secretarrow.myxe.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.accessibility.AirplaneAccessibilityService;
import com.secretarrow.myxe.core.work.AirplaneManager;
import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.AirplaneMethod;
import com.secretarrow.myxe.core.work.NetworkMonitor;
import com.secretarrow.myxe.core.work.RunManager;
import com.secretarrow.myxe.core.work.RunProgress;
import com.secretarrow.myxe.core.work.RunType;
import com.secretarrow.myxe.core.work.Shell;
import com.secretarrow.myxe.core.wallet.WalletStore;

/** Faucet screen: status card, configuration (requests, delay, loop, airplane mode), start/pause/stop. */
public final class FaucetFragment extends RunFragment {
    private EditText etRequests;
    private EditText etDelay;
    private EditText etAirplaneOn;
    private EditText etNetTimeout;
    private EditText etIpRetries;
    private MaterialSwitch swLoop;
    private MaterialSwitch swAirplane;
    private MaterialSwitch swRequireIp;
    private MaterialSwitch swToggleWifi;
    private MaterialSwitch swParallel;
    private com.google.android.material.materialswitch.MaterialSwitch swBalanceTarget;
    private com.google.android.material.textfield.TextInputEditText etBalanceTarget;
    private MaterialSwitch swAutoNext;
    private com.google.android.material.textfield.TextInputEditText etActionTimeout;
    private com.google.android.material.textfield.TextInputEditText etMaxFailures;
    private MaterialRadioButton rbRoot;
    private MaterialRadioButton rbDirect;
    private MaterialRadioButton rbAccessibility;
    private TextView tvMethodHint;

    @Override
    protected RunType type() {
        return RunType.FAUCET;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_faucet, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        etRequests = view.findViewById(R.id.et_requests);
        etDelay = view.findViewById(R.id.et_delay);
        etAirplaneOn = view.findViewById(R.id.et_airplane_on);
        etNetTimeout = view.findViewById(R.id.et_net_timeout);
        etIpRetries = view.findViewById(R.id.et_ip_retries);
        swLoop = view.findViewById(R.id.sw_loop);
        swAirplane = view.findViewById(R.id.sw_airplane);
        swRequireIp = view.findViewById(R.id.sw_require_ip);
        swToggleWifi = view.findViewById(R.id.sw_toggle_wifi);
        swParallel = view.findViewById(R.id.sw_parallel);
        swBalanceTarget = view.findViewById(R.id.sw_balance_target);
        etBalanceTarget = view.findViewById(R.id.et_balance_target);
        swAutoNext = view.findViewById(R.id.sw_auto_next);
        etActionTimeout = view.findViewById(R.id.et_action_timeout);
        etMaxFailures = view.findViewById(R.id.et_max_failures);
        rbRoot = view.findViewById(R.id.rb_root);
        if (com.secretarrow.myxe.BuildConfig.LITE) {
            // Versi Lite: hanya metode Accessibility — root/adb tidak ditawarkan.
            view.findViewById(R.id.rb_root).setVisibility(android.view.View.GONE);
            view.findViewById(R.id.rb_direct).setVisibility(android.view.View.GONE);
            view.findViewById(R.id.sw_toggle_wifi).setVisibility(android.view.View.GONE);
        }
        rbDirect = view.findViewById(R.id.rb_direct);
        rbAccessibility = view.findViewById(R.id.rb_accessibility);
        tvMethodHint = view.findViewById(R.id.tv_method_hint);

        loadConfig();
        swLoop.setOnCheckedChangeListener((b, checked) -> config(requireContext()).put("faucet_loop", checked));
        swAirplane.setOnCheckedChangeListener((b, checked) -> {
            config(requireContext()).put("airplane_enabled", checked);
            updateMethodHint();
        });
        swRequireIp.setOnCheckedChangeListener((b, checked) -> config(requireContext()).put("require_new_ip", checked));
        swToggleWifi.setOnCheckedChangeListener((b, checked) -> config(requireContext()).put("toggle_wifi", checked));
        swParallel.setOnCheckedChangeListener((b, checked) -> config(requireContext()).put("parallel_batches", checked));
        swBalanceTarget.setOnCheckedChangeListener((b, checked) -> config(requireContext()).put("balance_target_enabled", checked));
        swAutoNext.setOnCheckedChangeListener((b, checked) -> config(requireContext()).put("auto_next_on_success", checked));
        View.OnClickListener methodListener = v -> {
            AirplaneMethod m = v == rbDirect ? AirplaneMethod.DIRECT : v == rbAccessibility ? AirplaneMethod.ACCESSIBILITY : AirplaneMethod.ROOT;
            config(requireContext()).put("airplane_method", m.name());
            updateMethodHint();
        };
        rbRoot.setOnClickListener(methodListener);
        rbDirect.setOnClickListener(methodListener);
        rbAccessibility.setOnClickListener(methodListener);
        updateMethodHint();
    }

    private void loadConfig() {
        AppConfig c = config(requireContext());
        etRequests.setText(String.valueOf(c.faucetRequestsPerWallet()));
        etDelay.setText(String.valueOf(c.faucetDelayMs()));
        etAirplaneOn.setText(String.valueOf(c.airplaneOnSeconds()));
        etNetTimeout.setText(String.valueOf(c.networkTimeoutSeconds()));
        etIpRetries.setText(String.valueOf(c.maxIpRetries()));
        swLoop.setChecked(c.faucetLoop());
        swAirplane.setChecked(c.airplaneEnabled());
        swRequireIp.setChecked(c.requireNewIp());
        swToggleWifi.setChecked(c.toggleWifi());
        swParallel.setChecked(c.parallelBatches());
        swBalanceTarget.setChecked(c.balanceTargetEnabled());
        etBalanceTarget.setText(String.valueOf(c.balanceTargetAmount()));
        swAutoNext.setChecked(c.autoNextOnSuccess());
        etActionTimeout.setText(String.valueOf(c.actionMaxSeconds()));
        etMaxFailures.setText(String.valueOf(c.maxConsecutiveFailures()));
        switch (c.airplaneMethod()) {
            case DIRECT:
                rbDirect.setChecked(true);
                break;
            case ACCESSIBILITY:
                rbAccessibility.setChecked(true);
                break;
            default:
                rbRoot.setChecked(true);
        }
    }

    private void updateMethodHint() {
        if (getView() == null) return;
        AirplaneMethod m = config(requireContext()).airplaneMethod();
        if (com.secretarrow.myxe.BuildConfig.LITE && m != AirplaneMethod.ACCESSIBILITY) m = AirplaneMethod.ACCESSIBILITY;
        String status;
        switch (m) {
            case ROOT:
                status = Shell.isRootAvailable() ? getString(R.string.label_available) + " (" + Shell.suBinary() + ")" : "root tidak ditemukan";
                break;
            case DIRECT:
                status = Shell.canWriteSecureSettings(requireContext()) ? getString(R.string.label_available) : "WRITE_SECURE_SETTINGS belum diberikan (lihat Setelan → Izin)";
                break;
            default:
                status = AirplaneAccessibilityService.isRunning() ? getString(R.string.perm_service_running) : "layanan aksesibilitas belum aktif (lihat Setelan → Izin)";
        }
        String hint = getString(R.string.airplane_method_unavailable, m.label, status);
        tvMethodHint.setText(com.secretarrow.myxe.BuildConfig.LITE ? getString(R.string.airplane_lite_note) + "\n" + hint : hint);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (tvMethodHint != null) updateMethodHint();
    }

    @Override
    protected void startRun() {
        // Konfigurasi divalidasi & disimpan dulu (error inline di layar), baru dialog "mulai dari index".
        if (!saveConfig()) return;
        showStartIndexDialog();
    }

    /** Validates the faucet config fields and persists them; false when a field is invalid (inline error shown). */
    private boolean saveConfig() {
        int requests = readInt(etRequests, 0, 1000000);
        int delay = readInt(etDelay, 0, 3600000);
        int on = readInt(etAirplaneOn, 1, 600);
        int timeout = readInt(etNetTimeout, 5, 1800);
        int retries = readInt(etIpRetries, 0, 50);
        int actionTimeout = readInt(etActionTimeout, 0, 3600);
        int maxFailures = readInt(etMaxFailures, 0, 1000000);
        if (requests < 0 || delay < 0 || on < 0 || timeout < 0 || retries < 0 || actionTimeout < 0 || maxFailures < 0) return false;
        int target;
        if (swBalanceTarget.isChecked()) {
            target = readInt(etBalanceTarget, 1, 1000000000);
            if (target < 0) return false;
        } else {
            try {
                target = Math.max(1, Integer.parseInt(etBalanceTarget.getText().toString().trim()));
            } catch (NumberFormatException e) {
                target = 1000;
            }
        }
        config(requireContext()).put("faucet_count", requests).put("faucet_delay_ms", delay).put("airplane_on_seconds", on)
                .put("network_timeout_seconds", timeout).put("max_ip_retries", retries)
                .put("balance_target_enabled", swBalanceTarget.isChecked()).put("balance_target_amount", target)
                .put("auto_next_on_success", swAutoNext.isChecked()).put("action_max_seconds", actionTimeout)
                .put("max_consecutive_failures", maxFailures);
        return true;
    }

    /**
     * Dialog "Mulai Faucet" (hanya layar Faucet): tanya mulai dari index wallet keberapa.
     * Kosong = mulai dari awal; input tidak valid → error inline dan dialog tetap terbuka.
     */
    private void showStartIndexDialog() {
        View content = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_start_faucet, null);
        final EditText etStartIndex = content.findViewById(R.id.et_start_index);
        androidx.appcompat.app.AlertDialog dialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.faucet_start_title)
                .setView(content)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_start, null) // di-override di bawah agar dialog bisa tetap terbuka
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(x -> {
            Integer startIndex = readStartIndex(etStartIndex);
            if (startIndex == null) return; // error inline ditampilkan, dialog tetap terbuka
            dialog.dismiss();
            beginFaucetRun(startIndex);
        }));
        dialog.show();
    }

    /** Parses the start-index input: 0 when empty, null (inline error) when outside 0..walletCount-1. */
    private Integer readStartIndex(EditText et) {
        String s = et.getText() == null ? "" : et.getText().toString().trim();
        if (s.isEmpty()) return 0;
        int max = Math.max(0, WalletStore.get(requireContext()).count() - 1);
        try {
            int idx = Integer.parseInt(s);
            if (idx >= 0 && idx <= max) return idx;
        } catch (NumberFormatException ignored) {
        }
        error(et, getString(R.string.faucet_start_index_error, max));
        return null;
    }

    private void beginFaucetRun(int startIndex) {
        RunManager rm = RunManager.get(requireContext());
        AppConfig c = config(requireContext());
        if (c.airplaneEnabled()) {
            AirplaneManager am = new AirplaneManager(requireContext(), c.airplaneMethod(), null, new NetworkMonitor(requireContext()),
                    c.baseUrl() + "/api/node", c.ipCheckUrl(), c.airplaneOnSeconds(), c.networkTimeoutSeconds(),
                    c.requireNewIp(), c.maxIpRetries(), c.toggleWifi());
            if (!am.isAvailable()) {
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.airplane_title)
                        .setMessage(getString(R.string.airplane_method_unavailable, am.getMethod().label, am.unavailableReason())
                                + "\n\nLanjutkan tanpa airplane mode? Proses akan berhenti saat rate limit.")
                        .setNegativeButton(R.string.action_cancel, null)
                        .setPositiveButton(R.string.action_start, (d, w) -> rm.startFaucet(startIndex))
                        .show();
                return;
            }
        }
        rm.startFaucet(startIndex);
    }

    @Override
    protected void renderStats(RunProgress p, boolean mine) {
        text(R.id.stat_success).setText(String.valueOf(mine ? p.success : 0));
        text(R.id.stat_failed).setText(String.valueOf(mine ? p.failed : 0));
        text(R.id.stat_limited).setText(String.valueOf(mine ? p.rateLimited : 0));
        text(R.id.stat_cycles).setText(String.valueOf(mine ? p.cycles : 0));
    }

}
