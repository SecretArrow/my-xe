package com.secretarrow.myxe.ui;

import android.os.Handler;
import android.os.Looper;

import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.secretarrow.myxe.R;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Modal progress overlay for long-running work (wallet creation, import, export, airplane test).
 * The task runs on a background executor; the dialog only renders progress and offers an optional
 * cancel button that flips a flag the task polls between batches — the UI thread never blocks.
 */
public final class BusyDialog {
    private final Fragment fragment;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile AlertDialog dialog;
    private final LinearProgressIndicator progress;
    private final android.widget.TextView detail;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    private BusyDialog(Fragment fragment, AlertDialog dialog, LinearProgressIndicator progress, android.widget.TextView detail) {
        this.fragment = fragment;
        this.dialog = dialog;
        this.progress = progress;
        this.detail = detail;
    }

    /** Shows the overlay. Call from any thread; the dialog appears on the main thread. */
    public static BusyDialog show(Fragment fragment, String title, boolean cancellable) {
        android.view.View view = android.view.LayoutInflater.from(fragment.requireContext())
                .inflate(R.layout.dialog_progress, null);
        LinearProgressIndicator progress = view.findViewById(R.id.progress_busy);
        android.widget.TextView detail = view.findViewById(R.id.tv_busy_detail);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(title)
                .setView(view)
                .setCancelable(false);
        BusyDialog busy = new BusyDialog(fragment, null, progress, detail);
        if (cancellable) {
            builder.setNegativeButton(R.string.action_cancel, (d, w) -> busy.cancelled.set(true));
        }
        AlertDialog dialog = builder.create();
        busy.dialog = dialog;
        main(() -> {
            if (fragment.isAdded() && fragment.getActivity() != null && !fragment.getActivity().isFinishing()) {
                try {
                    dialog.show();
                } catch (Exception ignored) {
                    // activity already tearing down
                }
            }
        });
        return busy;
    }

    private static void main(Runnable action) {
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                action.run();
            } catch (Exception ignored) {
                // view/fragment gone
            }
        });
    }

    private void onMain(Runnable action) {
        main(action);
    }

    /** Switches to an indeterminate bar (unknown length). */
    public void indeterminate() {
        onMain(() -> {
            progress.setIndeterminate(true);
            progress.setProgressCompat(0, true);
        });
    }

    /** Determinate progress: done of total, with a detail line. */
    public void progress(int done, int total, String text) {
        int percent = total <= 0 ? 0 : Math.min(100, 100 * done / total);
        onMain(() -> {
            progress.setIndeterminate(false);
            progress.setMax(100);
            progress.setProgressCompat(percent, true);
            detail.setText(text == null ? "" : text);
        });
    }

    public void detail(String text) {
        onMain(() -> detail.setText(text == null ? "" : text));
    }

    /** True when the user pressed Batal — the task should stop between steps and dismiss. */
    public boolean isCancelled() {
        return cancelled.get();
    }

    public void dismiss() {
        onMain(() -> {
            AlertDialog d = dialog;
            if (d != null && d.isShowing()) {
                d.dismiss();
            }
        });
    }

    /** Blocks the *background* thread until the dialog is really gone (used for sequencing in tests). */
    public void awaitDismissed(long timeoutMs) {
        long until = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < until) {
            AlertDialog d = dialog;
            if (d == null || !d.isShowing()) return;
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
