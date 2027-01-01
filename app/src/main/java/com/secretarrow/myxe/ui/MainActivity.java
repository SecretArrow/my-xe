package com.secretarrow.myxe.ui;

import android.os.Bundle;
import android.view.WindowManager;

import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.RunManager;
import com.secretarrow.myxe.core.work.RunProgress;
import com.secretarrow.myxe.core.work.RunType;

/** Single activity hosting the five top-level screens (Dompet, Faucet, Send, Log, Setelan). */
public final class MainActivity extends AppCompatActivity implements RunManager.Listener {
    private static final String STATE_TAB = "tab";

    private Fragment[] screens;
    private MaterialToolbar toolbar;
    private BottomNavigationView nav;
    private int current = -1;
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        toolbar = findViewById(R.id.toolbar);
        nav = findViewById(R.id.bottom_nav);

        FragmentManager fm = getSupportFragmentManager();
        screens = new Fragment[]{
                fm.findFragmentByTag("wallets") != null ? fm.findFragmentByTag("wallets") : new WalletsFragment(),
                fm.findFragmentByTag("faucet") != null ? fm.findFragmentByTag("faucet") : new FaucetFragment(),
                fm.findFragmentByTag("send") != null ? fm.findFragmentByTag("send") : new SendFragment(),
                fm.findFragmentByTag("logs") != null ? fm.findFragmentByTag("logs") : new LogsFragment(),
                fm.findFragmentByTag("settings") != null ? fm.findFragmentByTag("settings") : new SettingsFragment(),
        };
        String[] tags = {"wallets", "faucet", "send", "logs", "settings"};
        if (savedInstanceState == null) {
            for (int i = 0; i < screens.length; i++) {
                if (!screens[i].isAdded()) {
                    fm.beginTransaction().add(R.id.fragment_container, screens[i], tags[i]).hide(screens[i]).commitNowAllowingStateLoss();
                }
            }
        }
        nav.setOnItemSelectedListener(item -> {
            int idx = -1;
            if (item.getItemId() == R.id.nav_wallets) idx = 0;
            else if (item.getItemId() == R.id.nav_faucet) idx = 1;
            else if (item.getItemId() == R.id.nav_send) idx = 2;
            else if (item.getItemId() == R.id.nav_logs) idx = 3;
            else if (item.getItemId() == R.id.nav_settings) idx = 4;
            if (idx >= 0) {
                show(idx);
                return true;
            }
            return false;
        });
        int tab = savedInstanceState != null ? savedInstanceState.getInt(STATE_TAB, 0) : 0;
        nav.getMenu().getItem(tab).setChecked(true);
        show(tab);

        RunManager.get(this).addListener(this);
        applyKeepScreenOn();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyKeepScreenOn();
    }

    @Override
    protected void onDestroy() {
        RunManager.get(this).removeListener(this);
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putInt(STATE_TAB, current < 0 ? 0 : current);
        super.onSaveInstanceState(outState);
    }

    private void applyKeepScreenOn() {
        if (AppConfig.get(this).keepScreenOn()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void show(int idx) {
        if (idx == current) return;
        FragmentManager fm = getSupportFragmentManager();
        for (int i = 0; i < screens.length; i++) {
            Fragment f = screens[i];
            if (!f.isAdded()) fm.beginTransaction().add(R.id.fragment_container, f, "screen" + i).commitNowAllowingStateLoss();
            if (i == idx) fm.beginTransaction().show(f).commitNowAllowingStateLoss();
            else fm.beginTransaction().hide(f).commitNowAllowingStateLoss();
        }
        current = idx;
        toolbar.setTitle(nav.getMenu().getItem(idx).getTitle());
        updateSubtitle(RunManager.get(this).getProgress());
    }

    @Override
    public void onLog(LogEntry entry) {
        // screens handle their own log rendering
    }

    @Override
    public void onProgress(RunProgress progress) {
        updateSubtitle(progress);
    }

    @Override
    public void onStateChanged(RunManager.State state, RunType type) {
        updateSubtitle(RunManager.get(this).getProgress());
    }

    private void updateSubtitle(RunProgress p) {
        RunManager rm = RunManager.get(this);
        if (!rm.isRunning()) {
            toolbar.setSubtitle(null);
            return;
        }
        String sub = p.type.label;
        if (p.phase == RunProgress.Phase.AIRPLANE) sub += " · " + getString(R.string.notif_airplane_text);
        else if (p.walletCount > 0) sub += " · " + (p.walletIndex + 1) + "/" + p.walletCount;
        toolbar.setSubtitle(sub);
    }

    /** Convenience for fragments. */
    public RunManager runManager() {
        return RunManager.get(this);
    }
}
