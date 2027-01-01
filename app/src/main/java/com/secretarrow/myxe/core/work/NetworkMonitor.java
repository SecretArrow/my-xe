package com.secretarrow.myxe.core.work;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import com.secretarrow.myxe.core.net.Http;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Connectivity observation: waits for a usable network and verifies it with a real HTTP probe. */
public final class NetworkMonitor {
    private final ConnectivityManager cm;
    private volatile boolean networkAvailable;

    public NetworkMonitor(Context context) {
        cm = (ConnectivityManager) context.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        try {
            cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    networkAvailable = true;
                }

                @Override public void onLost(Network network) {
                    networkAvailable = false;
                }

                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    networkAvailable = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                }
            });
        } catch (Exception ignored) {
            // fallback to polling isOnline()
        }
    }

    public boolean isOnline() {
        Network n = cm.getActiveNetwork();
        if (n == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(n);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    /** Blocks until a network is available (or timeout). Never throws. */
    public boolean waitUntilOnline(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (networkAvailable && isOnline()) return true;
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return isOnline();
    }

    /** Polls a probe URL until it answers 2xx (or timeout). Returns the last status or 0. */
    public int waitUntilReachable(Http http, String probeUrl, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int last = 0;
        while (System.currentTimeMillis() < deadline) {
            try {
                Http.Result r = http.get(probeUrl);
                last = r.status;
                if (r.isOk()) return r.status;
            } catch (IOException e) {
                last = 0;
            }
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return last;
    }

    /** Returns true when the device is a phone-style device with telephony (mobile data likely). */
    public static boolean hasTelephony(Context context) {
        try {
            android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager)
                    context.getSystemService(Context.TELEPHONY_SERVICE);
            return tm != null && tm.getPhoneType() != android.telephony.TelephonyManager.PHONE_TYPE_NONE;
        } catch (Exception e) {
            return false;
        }
    }
}
