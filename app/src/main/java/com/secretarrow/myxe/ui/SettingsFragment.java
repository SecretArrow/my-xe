package com.secretarrow.myxe.ui;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.secretarrow.myxe.MyXeApp;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.accessibility.AirplaneAccessibilityService;
import com.secretarrow.myxe.core.log.LogCategory;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogLevel;
import com.secretarrow.myxe.core.log.LogStore;
import com.secretarrow.myxe.core.work.AirplaneManager;
import com.secretarrow.myxe.core.work.AirplaneMethod;
import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.NetworkMonitor;
import com.secretarrow.myxe.core.work.Shell;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Setelan tab: network, proxy, display, permissions/access management, about. */
public final class SettingsFragment extends Fragment {
    private EditText etBaseUrl;
    private EditText etFaucetUrl;
    private EditText etAsset;
    private EditText etUserAgent;
    private EditText etIpUrl;
    private EditText etTimeout;
    private EditText etProxyList;
    private MaterialSwitch swProxy;
    private MaterialSwitch swKeepScreenOn;
    private MaterialSwitch swResume;
    private ChipGroup chipsTheme;
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        AppConfig c = AppConfig.get(requireContext());
        etBaseUrl = view.findViewById(R.id.et_base_url);
        etFaucetUrl = view.findViewById(R.id.et_faucet_url);
        etAsset = view.findViewById(R.id.et_asset);
        etUserAgent = view.findViewById(R.id.et_user_agent);
        etIpUrl = view.findViewById(R.id.et_ip_url);
        etTimeout = view.findViewById(R.id.et_timeout);
        etProxyList = view.findViewById(R.id.et_proxy_list);
        swProxy = view.findViewById(R.id.sw_proxy);
        swKeepScreenOn = view.findViewById(R.id.sw_keep_screen_on);
        swResume = view.findViewById(R.id.sw_resume);
        chipsTheme = view.findViewById(R.id.chips_theme);
        etBaseUrl.setText(c.baseUrl());
        etFaucetUrl.setText(c.faucetUrl());
        etAsset.setText(c.asset());
        etUserAgent.setText(c.userAgent());
        etIpUrl.setText(c.ipCheckUrl());
        etTimeout.setText(String.valueOf(c.requestTimeoutSeconds()));
        etProxyList.setText(c.proxyList());
        swProxy.setChecked(c.proxyEnabled());
        swKeepScreenOn.setChecked(c.keepScreenOn());
        swResume.setChecked(c.resumeOnRestart());
        switch (c.theme()) {
            case "light":
                chipsTheme.check(R.id.chip_theme_light);
                break;
            case "dark":
                chipsTheme.check(R.id.chip_theme_dark);
                break;
            default:
                chipsTheme.check(R.id.chip_theme_system);
        }
        swKeepScreenOn.setOnCheckedChangeListener((b, checked) -> AppConfig.get(requireContext()).put("keep_screen_on", checked));
        swResume.setOnCheckedChangeListener((b, checked) -> AppConfig.get(requireContext()).put("resume_on_restart", checked));
        swProxy.setOnCheckedChangeListener((b, checked) -> AppConfig.get(requireContext()).put("proxy_enabled", checked));
        view.findViewById(R.id.btn_save).setOnClickListener(x -> save());
        try {
            String version = requireContext().getPackageManager().getPackageInfo(requireContext().getPackageName(), 0).versionName;
            ((TextView) view.findViewById(R.id.tv_version)).setText(getString(R.string.settings_version, version));
        } catch (Exception e) {
            ((TextView) view.findViewById(R.id.tv_version)).setText(R.string.settings_about);
        }
        view.findViewById(R.id.tv_source).setOnClickListener(x -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/SecretArrow/my-xe")));
            } catch (Exception ignored) {
            }
        });
        buildPermissionRows(view.findViewById(R.id.perm_rows));
    }

    @Override
    public void onResume() {
        super.onResume();
        View v = getView();
        if (v != null) buildPermissionRows(v.findViewById(R.id.perm_rows));
    }

    @Override
    public void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private void save() {
        AppConfig c = AppConfig.get(requireContext());
        String base = etBaseUrl.getText().toString().trim();
        String faucet = etFaucetUrl.getText().toString().trim();
        String asset = etAsset.getText().toString().trim().toUpperCase(java.util.Locale.ROOT);
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            etBaseUrl.setError("https://…");
            return;
        }
        if (!faucet.startsWith("http://") && !faucet.startsWith("https://")) {
            etFaucetUrl.setError("https://…");
            return;
        }
        if (asset.isEmpty() || asset.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8) {
            etAsset.setError("1–8 byte");
            return;
        }
        int timeout;
        try {
            timeout = Integer.parseInt(etTimeout.getText().toString().trim());
            if (timeout < 1 || timeout > 600) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            etTimeout.setError("1–600");
            return;
        }
        String ipUrl = etIpUrl.getText().toString().trim();
        if (!ipUrl.isEmpty() && !ipUrl.startsWith("http")) {
            etIpUrl.setError("https://… atau kosong");
            return;
        }
        String theme = chipsTheme.getCheckedChipId() == R.id.chip_theme_light ? "light" : chipsTheme.getCheckedChipId() == R.id.chip_theme_dark ? "dark" : "system";
        c.put("base_url", base).put("faucet_url", faucet).put("asset", asset).put("user_agent", etUserAgent.getText().toString().trim())
                .put("ip_check_url", ipUrl).put("request_timeout_seconds", timeout).put("proxy_list", etProxyList.getText().toString())
                .put("proxy_enabled", swProxy.isChecked()).put("theme", theme).put("keep_screen_on", swKeepScreenOn.isChecked())
                .put("resume_on_restart", swResume.isChecked());
        MyXeApp.applyTheme(theme);
        if (getActivity() != null) {
            requireActivity().recreate();
        }
        LogStore.get(requireContext()).add(LogEntry.of(LogLevel.INFO, LogCategory.SYSTEM, "Setelan disimpan", "Jaringan, proxy, tampilan"));
    }

    // ---- permissions & access ----

    @android.annotation.SuppressLint("BatteryLife")
    private void buildPermissionRows(LinearLayout parent) {
        parent.removeAllViews();
        Context ctx = requireContext();

        // Notifications (API 33+ runtime permission)
        boolean notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        addRow(parent, R.drawable.ic_notifications, R.string.perm_notifications, R.string.perm_notifications_desc, notifGranted,
                notifGranted ? null : getString(R.string.perm_request), () -> requestNotifications());

        // Accessibility service
        boolean a11y = AirplaneAccessibilityService.isRunning() && Shell.isAccessibilityServiceEnabled(ctx);
        boolean canAuto = !com.secretarrow.myxe.BuildConfig.LITE && (Shell.isRootAvailable() || Shell.canWriteSecureSettings(ctx));
        addRow(parent, R.drawable.ic_accessibility, R.string.perm_accessibility, R.string.perm_accessibility_desc, a11y,
                getString(R.string.action_open_settings), () -> openAccessibilitySettings());
        if (!a11y && canAuto) {
            addRow(parent, R.drawable.ic_bolt, R.string.perm_auto_enable, "", false,
                    Shell.isRootAvailable() ? "root" : "adb", () -> autoEnableAccessibility());
        }

        if (!com.secretarrow.myxe.BuildConfig.LITE) {
            // Root (tidak ada di versi Lite)
            Shell.resetRootCheck();
            boolean root = Shell.isRootAvailable();
            addRow(parent, R.drawable.ic_key, R.string.perm_root, R.string.perm_root_desc, root,
                    getString(R.string.action_check), () -> {
                        Shell.resetRootCheck();
                        buildPermissionRows(parent);
                    });

            // ADB / WRITE_SECURE_SETTINGS (tidak ada di versi Lite)
            boolean wss = Shell.canWriteSecureSettings(ctx);
            addRow(parent, R.drawable.ic_adb, R.string.perm_adb, getString(R.string.perm_adb_desc, ctx.getPackageName()), wss, null, null);
        }

        // Battery optimisation
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        boolean ignored = pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        addRow(parent, R.drawable.ic_battery, R.string.perm_battery, R.string.perm_battery_desc, ignored,
                ignored ? null : getString(R.string.perm_ignore), () -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.getPackageName())));
                    } catch (Exception e) {
                        try {
                            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                        } catch (Exception ignored2) {
                            Ui.error(ctx, e.getMessage());
                        }
                    }
                });

        // Airplane cycle test
        addRow(parent, R.drawable.ic_airplane, R.string.perm_airplane_test, R.string.perm_airplane_test_desc, true,
                getString(R.string.perm_test), () -> testAirplaneCycle());
    }

    private final androidx.activity.result.ActivityResultLauncher<String> notifLauncher =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(), granted -> {
                View v = getView();
                if (v != null) buildPermissionRows(v.findViewById(R.id.perm_rows));
            });

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void openAccessibilitySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Ui.error(requireContext(), e.getMessage());
        }
    }

    private void autoEnableAccessibility() {
        io.execute(() -> {
            Shell.Result r = Shell.setAccessibilityService(requireContext(), true, Shell.isRootAvailable() ? Shell.Mode.ROOT : Shell.Mode.DIRECT);
            LogStore.get(requireContext()).add(LogEntry.of(r != null && r.ok() ? LogLevel.SUCCESS : LogLevel.ERROR, LogCategory.SYSTEM,
                    "Layanan aksesibilitas", r != null && r.ok() ? "diaktifkan via " + (Shell.isRootAvailable() ? "root" : "adb") : "gagal: " + (r != null ? r.combined() : "shell tidak tersedia")));
            if (isAdded()) requireActivity().runOnUiThread(() -> {
                View v = getView();
                if (v != null) buildPermissionRows(v.findViewById(R.id.perm_rows));
            });
        });
    }

    private void testAirplaneCycle() {
        AppConfig c = AppConfig.get(requireContext());
        NetworkMonitor network = new NetworkMonitor(requireContext());
        com.secretarrow.myxe.core.net.Http http = com.secretarrow.myxe.core.net.Http.create(c.userAgent(), 15000, new java.util.ArrayList<>());
        AirplaneManager am = new AirplaneManager(requireContext(), c.airplaneMethod(), http, network, c.baseUrl() + "/api/node",
                c.ipCheckUrl(), Math.min(c.airplaneOnSeconds(), 5), c.networkTimeoutSeconds(), c.requireNewIp(), 0, c.toggleWifi());
        BusyDialog busy = BusyDialog.show(this, getString(R.string.busy_testing), true);
        busy.indeterminate();
        io.execute(() -> {
            AirplaneManager.CycleResult r = am.cycle(msg -> LogStore.get(requireContext()).add(
                    LogEntry.of(LogLevel.INFO, LogCategory.AIRPLANE, "Uji airplane mode", msg)), null);
            LogStore.get(requireContext()).add(LogEntry.of(r.ok ? LogLevel.SUCCESS : LogLevel.ERROR, LogCategory.AIRPLANE,
                    "Uji airplane mode", r.ok ? "berhasil" : "gagal: " + r.error)
                    .detail("IP sebelum", r.ipBefore == null ? "-" : r.ipBefore, "IP sesudah", r.ipAfter == null ? "-" : r.ipAfter, "Durasi", r.durationMs + " ms", "Metode", am.getMethod().label));
            busy.dismiss();
            busy.awaitDismissed(2000);
            if (isAdded()) requireActivity().runOnUiThread(() -> {
                View view = getView();
                if (view == null) return;
                LinearLayout rows = view.findViewById(R.id.perm_rows);
                View s = rows.findViewWithTag("test-status");
                if (s != null) rows.removeView(s);
                Ui.info(requireContext(), getString(R.string.perm_airplane_test),
                        r.ok ? getString(R.string.airplane_test_ok, (r.ipBefore == null ? "-" : r.ipBefore) + " → " + (r.ipAfter == null ? "-" : r.ipAfter))
                                : getString(R.string.airplane_test_fail, r.error));
                buildPermissionRows(rows);
            });
        });
    }

    private void addRow(LinearLayout parent, int icon, int title, int descRes, boolean ok, String action, Runnable actionRun) {
        addRow(parent, icon, title, descRes == 0 ? "" : getString(descRes), ok, action, actionRun);
    }

    private void addRow(LinearLayout parent, int icon, int title, String desc, boolean ok, String action, Runnable actionRun) {
        View row = LayoutInflater.from(requireContext()).inflate(R.layout.row_permission, parent, false);
        ((ImageView) row.findViewById(R.id.iv_icon)).setImageResource(icon);
        ((TextView) row.findViewById(R.id.tv_title)).setText(title);
        TextView tvDesc = row.findViewById(R.id.tv_desc);
        tvDesc.setText(desc);
        tvDesc.setVisibility(desc.isEmpty() ? View.GONE : View.VISIBLE);
        Chip chip = row.findViewById(R.id.chip_status);
        chip.setText(ok ? R.string.perm_granted : R.string.perm_denied);
        MaterialButton btn = row.findViewById(R.id.btn_action);
        if (action == null) {
            btn.setVisibility(View.GONE);
        } else {
            btn.setVisibility(View.VISIBLE);
            btn.setText(action);
            btn.setOnClickListener(v -> actionRun.run());
        }
        parent.addView(row);
    }
}
