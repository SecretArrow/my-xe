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
 * Modal progress overlay for long-running work (wallet ops, airplane test). The work runs on a
 * background thread (or the WalletOpsService); the dialog only renders progress. All view/dialog
 * operations are posted to the main thread and guarded with isAdded() + try/catch, so every
 * method (progress/dismiss included) is a safe no-op once the fragment is detached or the activity
 * is being destroyed — there is no FragmentTransaction here, so there is no commit-after-
 * state-loss path at all; the only windowed operation (show) is wrapped accordingly.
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

    /** Shows the overlay (legacy single-op variant). Call from the main thread; appears on the main thread. */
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
        main(() -> showSafely(fragment, dialog));
        return busy;
    }

    /**
     * Bulk-op variant (WalletOpsService ops): TWO buttons — "Sembunyikan" hides the dialog while
     * the op keeps running in the background (its notification shows the progress), "Batalkan"
     * runs onCancel (sets the service's cancel flag). The back press hides too — it never cancels.
     */
    public static BusyDialog showBulk(Fragment fragment, String title, final Runnable onHide, final Runnable onCancel) {
        android.view.View view = android.view.LayoutInflater.from(fragment.requireContext())
                .inflate(R.layout.dialog_progress, null);
        LinearProgressIndicator progress = view.findViewById(R.id.progress_busy);
        android.widget.TextView detail = view.findViewById(R.id.tv_busy_detail);
        BusyDialog busy = new BusyDialog(fragment, null, progress, detail);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(title)
                .setView(view)
                .setCancelable(true) // back press = hide (never cancel)
                .setOnCancelListener(d -> {
                    if (onHide != null) onHide.run();
                })
                .setNegativeButton(R.string.walletops_hide, (d, w) -> {
                    if (onHide != null) onHide.run();
                })
                .setPositiveButton(R.string.walletops_notif_cancel, (d, w) -> {
                    if (onCancel != null) onCancel.run();
                });
        AlertDialog dialog = builder.create();
        busy.dialog = dialog;
        main(() -> showSafely(fragment, dialog));
        return busy;
    }

    private static void showSafely(Fragment fragment, AlertDialog dialog) {
        if (fragment.isAdded() && fragment.getActivity() != null && !fragment.getActivity().isFinishing()) {
            try {
                dialog.show();
            } catch (IllegalStateException | IllegalArgumentException ignored) {
                // activity already tearing down
            }
        }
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

    /** Switches to an indeterminate bar (unknown length). Safe when detached. */
    public void indeterminate() {
        onMain(() -> {
            if (!fragment.isAdded()) return;
            try {
                progress.setIndeterminate(true);
                progress.setProgressCompat(0, true);
            } catch (Exception ignored) {
                // view gone
            }
        });
    }

    /** Determinate progress: done of total, with a detail line. Safe when detached. */
    public void progress(int done, int total, String text) {
        int percent = total <= 0 ? 0 : Math.min(100, 100 * done / total);
        onMain(() -> {
            if (!fragment.isAdded()) return;
            try {
                progress.setIndeterminate(false);
                progress.setMax(100);
                progress.setProgressCompat(percent, true);
                detail.setText(text == null ? "" : text);
            } catch (Exception ignored) {
                // view gone
            }
        });
    }

    public void detail(String text) {
        onMain(() -> {
            if (!fragment.isAdded()) return;
            try {
                detail.setText(text == null ? "" : text);
            } catch (Exception ignored) {
                // view gone
            }
        });
    }

    /** True when the user pressed Batal on the legacy dialog — the task should stop between steps. */
    public boolean isCancelled() {
        return cancelled.get();
    }

    /** Dismisses the overlay if it is showing; safe no-op when detached or already dismissed. */
    public void dismiss() {
        onMain(() -> {
            AlertDialog d = dialog;
            try {
                if (d != null && d.isShowing()) d.dismiss();
            } catch (IllegalStateException | IllegalArgumentException ignored) {
                // activity already destroyed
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
