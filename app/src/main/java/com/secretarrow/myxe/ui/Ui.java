package com.secretarrow.myxe.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogCategory;
import com.secretarrow.myxe.core.log.LogEntry;
import com.secretarrow.myxe.core.log.LogLevel;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;

/** Small UI helpers shared by the fragments (no snackbars/toasts: inline states and dialogs only). */
final class Ui {
    private Ui() {}

    static String formatTime(long ms) {
        return DateFormat.getTimeInstance(DateFormat.MEDIUM, Locale.getDefault()).format(new Date(ms));
    }

    static String formatDateTime(long ms) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, Locale.getDefault()).format(new Date(ms));
    }

    static String formatDuration(long ms) {
        long s = ms / 1000;
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long sec = s % 60;
        if (h > 0) return String.format(Locale.getDefault(), "%dh %02dm %02ds", h, m, sec);
        if (m > 0) return String.format(Locale.getDefault(), "%dm %02ds", m, sec);
        return sec + "s";
    }

    static void copy(Context context, String label, String value) {
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, value == null ? "" : value));
    }

    /** Information dialog (used instead of snackbars/toasts). */
    static void info(Context context, String title, String message) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.action_ok, null)
                .show();
    }

    static void error(Context context, String message) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.app_name)
                .setIcon(R.drawable.ic_error)
                .setMessage(message)
                .setPositiveButton(R.string.action_ok, null)
                .show();
    }

    @DrawableRes
    static int iconFor(LogLevel level) {
        switch (level) {
            case SUCCESS:
                return R.drawable.ic_check_circle;
            case WARN:
                return R.drawable.ic_warning;
            case ERROR:
                return R.drawable.ic_error;
            default:
                return R.drawable.ic_info;
        }
    }

    static int colorFor(Context context, LogLevel level) {
        switch (level) {
            case SUCCESS:
                return ContextCompat.getColor(context, R.color.log_success);
            case WARN:
                return ContextCompat.getColor(context, R.color.log_warn);
            case ERROR:
                return ContextCompat.getColor(context, R.color.log_error);
            case DEBUG:
                return ContextCompat.getColor(context, R.color.log_debug);
            default:
                return ContextCompat.getColor(context, R.color.log_info);
        }
    }

    static String categoryLabel(Context context, LogCategory category) {
        switch (category) {
            case FAUCET:
                return context.getString(R.string.logs_filter_faucet);
            case SEND:
                return context.getString(R.string.logs_filter_send);
            case AIRPLANE:
                return context.getString(R.string.logs_filter_airplane);
            case WALLET:
                return context.getString(R.string.logs_filter_wallet);
            case NETWORK:
                return context.getString(R.string.logs_filter_network);
            default:
                return context.getString(R.string.logs_filter_system);
        }
    }

    /** Inflates a label/value row; optional copy button for copyable values. */
    static View kvRow(ViewGroup parent, String label, @Nullable String value, boolean copyable) {
        View row = LayoutInflater.from(parent.getContext()).inflate(R.layout.row_kv, parent, false);
        TextView l = row.findViewById(R.id.tv_label);
        TextView v = row.findViewById(R.id.tv_value);
        ImageButton copy = row.findViewById(R.id.btn_copy);
        l.setText(label);
        v.setText(value == null || value.isEmpty() ? "—" : value);
        v.setTextIsSelectable(true);
        if (copyable && !TextUtils.isEmpty(value)) {
            copy.setVisibility(View.VISIBLE);
            copy.setOnClickListener(x -> {
                copy(parent.getContext(), label, value);
                copy.setImageResource(R.drawable.ic_check);
                copy.postDelayed(() -> copy.setImageResource(R.drawable.ic_content_copy), 1500);
            });
        }
        parent.addView(row);
        return row;
    }

    /** Briefly swaps an image view's icon to a check mark (copy feedback without toasts). */
    static void flashCheck(ImageView view, @DrawableRes int original) {
        view.setImageResource(R.drawable.ic_check);
        view.postDelayed(() -> view.setImageResource(original), 1500);
    }
}
