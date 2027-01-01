package com.secretarrow.myxe;

import android.app.Application;

import androidx.appcompat.app.AppCompatDelegate;

import com.secretarrow.myxe.core.log.LogStore;
import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.RunService;

/** Application: theme mode, notification channels, log store warm-up. */
public final class MyXeApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        applyTheme(AppConfig.get(this).theme());
        RunService.createChannels(this);
        LogStore.get(this).all();
    }

    public static void applyTheme(String theme) {
        switch (theme == null ? "system" : theme) {
            case "light":
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
                break;
            case "dark":
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
                break;
            default:
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
                break;
        }
    }
}
