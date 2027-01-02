package com.secretarrow.myxe.core.work;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogLevel;
import com.secretarrow.myxe.ui.MainActivity;

/**
 * Foreground service that keeps a faucet/send run alive in the background: ongoing notification
 * with progress + pause/stop actions, partial wake lock, finished notification, and automatic
 * resume (START_STICKY) after a process death.
 */
public final class RunService extends Service {
    public static final String ACTION_START = "com.secretarrow.myxe.action.START";
    public static final String ACTION_STOP = "com.secretarrow.myxe.action.STOP";
    public static final String ACTION_PAUSE = "com.secretarrow.myxe.action.PAUSE";
    public static final String ACTION_RESUME = "com.secretarrow.myxe.action.RESUME";

    public static final String CHANNEL_RUN = "run";
    public static final String CHANNEL_EVENTS = "events";
    private static final int NOTIFICATION_ID = 1001;
    private static final int FINISHED_ID = 1002;

    private PowerManager.WakeLock wakeLock;
    private boolean foregroundStarted;
    private final RunManager.Listener listener = new RunManager.Listener() {
        @Override public void onLog(LogEntry entry) {
            if (entry.level == LogLevel.ERROR || entry.level == LogLevel.WARN) {
                postEventNotification(entry.title, entry.message);
            }
        }

        @Override public void onProgress(RunProgress progress) {
            updateNotification(progress);
        }

        @Override public void onStateChanged(RunManager.State state, RunType type) {
            if (state == RunManager.State.FINISHED) {
                postFinishedNotification(RunManager.get(RunService.this).getProgress());
                releaseResources();
            } else {
                updateNotification(RunManager.get(RunService.this).getProgress());
            }
        }
    };

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels(this);
        RunManager.get(this).addListener(listener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureForeground();
        String action = intent == null ? null : intent.getAction();
        if (action == null) {
            // START_STICKY restart: resume the run that was active before the process died.
            RunManager rm = RunManager.get(this);
            if (!rm.isRunning() && !rm.resumeIfNeeded()) {
                // Nothing to resume: show the state briefly and stop.
                releaseResources();
                stopSelf();
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }
        switch (action) {
            case ACTION_STOP: {
                RunManager rm = RunManager.get(this);
                rm.stop();
                if (!rm.isRunning()) {
                    releaseResources();
                    return START_NOT_STICKY;
                }
                break;
            }
            case ACTION_PAUSE:
                RunManager.get(this).pause();
                break;
            case ACTION_RESUME:
                RunManager.get(this).resume();
                break;
            case ACTION_START:
            default:
                break;
        }
        return START_STICKY;
    }

    private void ensureForeground() {
        if (foregroundStarted) return;
        Notification n = buildNotification(RunManager.get(this).getProgress());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
        foregroundStarted = true;
        acquireWakeLock();
    }

    @Override
    public void onDestroy() {
        RunManager.get(this).removeListener(listener);
        releaseResources();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Keep running after the user swipes the app away (stopWithTask=false).
        super.onTaskRemoved(rootIntent);
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyXE::RunLock");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L);
        } catch (Exception ignored) {
        }
    }

    private void releaseResources() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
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
        NotificationChannel run = new NotificationChannel(CHANNEL_RUN, context.getString(R.string.channel_run), NotificationManager.IMPORTANCE_LOW);
        run.setDescription(context.getString(R.string.channel_run_desc));
        run.setShowBadge(false);
        run.setSound(null, null);
        nm.createNotificationChannel(run);
        NotificationChannel events = new NotificationChannel(CHANNEL_EVENTS, context.getString(R.string.channel_events), NotificationManager.IMPORTANCE_DEFAULT);
        events.setDescription(context.getString(R.string.channel_events_desc));
        nm.createNotificationChannel(events);
    }

    private PendingIntent contentIntent() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent actionIntent(String action) {
        Intent i = new Intent(this, RunService.class);
        i.setAction(action);
        return PendingIntent.getService(this, action.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification(RunProgress p) {
        RunManager rm = RunManager.get(this);
        boolean paused = rm.isPaused();
        String title;
        String text;
        boolean indeterminate = false;
        int percent = p.overallPercent();
        if (!rm.isRunning()) {
            title = getString(R.string.app_name);
            text = getString(R.string.notif_preparing);
            indeterminate = true;
        } else if (p.phase == RunProgress.Phase.AIRPLANE) {
            title = getString(R.string.notif_airplane);
            text = getString(R.string.notif_airplane_text);
            indeterminate = true;
        } else if (p.phase == RunProgress.Phase.PAUSED) {
            title = getString(R.string.notif_paused);
            text = p.walletCount > 0 && p.walletIndex >= 0
                    ? getString(R.string.notif_paused_text, p.walletIndex + 1, p.walletCount)
                    : getString(R.string.run_paused_message);
        } else if (p.type == RunType.FAUCET) {
            title = getString(R.string.notif_faucet_title, p.walletIndex + 1, p.walletCount);
            text = (p.currentWallet.isEmpty() ? "" : p.currentWallet + " · ") + "request " + p.requestIndex + "/" + (p.requestsPerWallet == 0 ? "∞" : p.requestsPerWallet)
                    + (p.balanceTarget.isEmpty() ? "" : " · saldo " + p.balanceCurrent + "/" + p.balanceTarget)
                    + " · ✓ " + p.success + " ✗ " + p.failed + " ↻ " + p.cycles;
            if (p.requestsPerWallet == 0) indeterminate = true;
        } else {
            title = getString(R.string.notif_send_title, p.walletIndex + 1, p.walletCount);
            text = "tx sukses " + p.success + " · gagal " + p.failed + (p.message.isEmpty() ? "" : " · " + p.message);
        }
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_RUN)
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
                .setProgress(100, percent, indeterminate);
        if (paused) {
            b.addAction(R.drawable.ic_play, getString(R.string.action_resume), actionIntent(ACTION_RESUME));
        } else if (rm.isRunning()) {
            b.addAction(R.drawable.ic_pause, getString(R.string.action_pause), actionIntent(ACTION_PAUSE));
        }
        b.addAction(R.drawable.ic_stop, getString(R.string.action_stop), actionIntent(ACTION_STOP));
        return b.build();
    }

    private void updateNotification(RunProgress p) {
        if (!foregroundStarted) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(p));
        } catch (Exception ignored) {
        }
    }

    private void postEventNotification(String title, String message) {
        try {
            Notification n = new NotificationCompat.Builder(this, CHANNEL_EVENTS)
                    .setSmallIcon(R.drawable.ic_stat_myxe)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .setContentIntent(contentIntent())
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .build();
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(FINISHED_ID + 1, n);
        } catch (Exception ignored) {
        }
    }

    private void postFinishedNotification(RunProgress p) {
        try {
            String text = (p.type == RunType.FAUCET
                    ? "Sukses " + p.success + " · gagal " + p.failed + " · rate limit " + p.rateLimited + " · siklus IP " + p.cycles
                        + (p.skipped > 0 ? " · dilewati " + p.skipped : "")
                    : "tx sukses " + p.success + " · gagal " + p.failed + " · dilewati " + p.skipped)
                    + " · " + p.endReason;
            Notification n = new NotificationCompat.Builder(this, CHANNEL_EVENTS)
                    .setSmallIcon(R.drawable.ic_stat_myxe)
                    .setContentTitle(getString(R.string.notif_finished, p.type.label))
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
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
