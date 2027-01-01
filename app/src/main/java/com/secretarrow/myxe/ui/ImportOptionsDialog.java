package com.secretarrow.myxe.ui;

import android.content.DialogInterface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.wallet.Transfer;

/**
 * Option dialog for wallet import ({@link Transfer#parseImport}): duplicate strategy
 * (Lewati / Timpa / Ganti nama), scope (all / only wallets with a positive balance) and the
 * password for encrypted files.
 *
 * <p>Usage: {@code ImportOptionsDialog.newInstance(summary, encrypted)} — the summary is a short
 * Indonesian line describing the file, e.g. {@code Transfer.previewSummary(summary)} ("Ditemukan
 * 42 dompet · 5 duplikat · 2 tidak valid", or the "File terenkripsi…" prompt line when
 * {@code encrypted} is true). Obtain it with {@link Transfer#probe} before showing this dialog.
 *
 * <p>Like all fragment dialogs, the listener is not kept across framework recreation, so the
 * host must re-attach it (typically right before {@code show()}, and again after a configuration
 * change — {@code setSummary} updates the line if the host re-probes). Selection state survives
 * rotation via saved state; the typed password does not.
 */
public final class ImportOptionsDialog extends DialogFragment {

    /** Receives the chosen options when the user taps Impor. */
    public interface Listener {
        void onImportConfirmed(Transfer.ImportOptions opts);
    }

    private static final String ARG_SUMMARY = "summary";
    private static final String ARG_ENCRYPTED = "encrypted";
    private static final String STATE_DUPLICATE = "duplicate";   // DuplicateStrategy ordinal
    private static final String STATE_SCOPE_BALANCE = "scopeBalance";

    private Listener listener;
    private String summary = "";
    private boolean encrypted;
    private int duplicateOrdinal;
    private boolean scopeBalance;
    private TextView tvSummary;

    /** Creates the dialog with a preview line and the file's encryption flag. */
    public static ImportOptionsDialog newInstance(String summary, boolean encrypted) {
        ImportOptionsDialog d = new ImportOptionsDialog();
        Bundle args = new Bundle();
        args.putString(ARG_SUMMARY, summary == null ? "" : summary);
        args.putBoolean(ARG_ENCRYPTED, encrypted);
        d.setArguments(args);
        return d;
    }

    /** Attaches the confirm callback; re-attach after the host is recreated. */
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Replaces the preview line (also updates the visible text when the dialog is shown). */
    public void setSummary(String summary) {
        this.summary = summary == null ? "" : summary;
        if (tvSummary != null) tvSummary.setText(this.summary);
    }

    @NonNull
    @Override
    public AlertDialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        Bundle args = getArguments();
        summary = args == null ? "" : args.getString(ARG_SUMMARY, "");
        encrypted = args != null && args.getBoolean(ARG_ENCRYPTED, false);
        if (savedInstanceState != null) {
            duplicateOrdinal = savedInstanceState.getInt(STATE_DUPLICATE, 0);
            scopeBalance = savedInstanceState.getBoolean(STATE_SCOPE_BALANCE, false);
        }
        Transfer.DuplicateStrategy[] strategies = Transfer.DuplicateStrategy.values();
        if (duplicateOrdinal < 0 || duplicateOrdinal >= strategies.length) duplicateOrdinal = 0;

        View v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_import_options, null, false);
        tvSummary = v.findViewById(R.id.tv_summary);
        tvSummary.setText(summary);
        RadioGroup duplicates = v.findViewById(R.id.rg_duplicates);
        RadioGroup scope = v.findViewById(R.id.rg_scope);
        TextInputLayout tilPassword = v.findViewById(R.id.til_password);
        TextInputEditText etPassword = v.findViewById(R.id.et_password);

        switch (strategies[duplicateOrdinal]) {
            case OVERWRITE:
                duplicates.check(R.id.rb_dup_overwrite);
                break;
            case RENAME:
                duplicates.check(R.id.rb_dup_rename);
                break;
            case SKIP:
            default:
                duplicates.check(R.id.rb_dup_skip);
                break;
        }
        duplicates.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == R.id.rb_dup_overwrite) duplicateOrdinal = Transfer.DuplicateStrategy.OVERWRITE.ordinal();
            else if (checkedId == R.id.rb_dup_rename) duplicateOrdinal = Transfer.DuplicateStrategy.RENAME.ordinal();
            else duplicateOrdinal = Transfer.DuplicateStrategy.SKIP.ordinal();
        });
        scope.check(scopeBalance ? R.id.rb_scope_balance : R.id.rb_scope_all);
        scope.setOnCheckedChangeListener((group, checkedId) -> scopeBalance = checkedId == R.id.rb_scope_balance);
        tilPassword.setVisibility(encrypted ? View.VISIBLE : View.GONE);

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.transfer_import_title)
                .setView(v)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_import, null)
                .create();
        // Positive button only closes on valid input: encrypted files require a password.
        dialog.setOnShowListener(d -> dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(button -> {
            tilPassword.setError(null);
            String password = null;
            if (encrypted) {
                password = text(etPassword);
                if (password.isEmpty()) {
                    tilPassword.setError(getString(R.string.transfer_password_required));
                    return;
                }
            }
            Transfer.ImportOptions opts = new Transfer.ImportOptions(
                    scopeBalance, strategies[duplicateOrdinal], password);
            dismiss();
            if (listener != null) listener.onImportConfirmed(opts);
        }));
        return dialog;
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_DUPLICATE, duplicateOrdinal);
        outState.putBoolean(STATE_SCOPE_BALANCE, scopeBalance);
    }

    @Override
    public void onDestroyView() {
        tvSummary = null; // the inflated dialog view is about to be discarded
        super.onDestroyView();
    }

    private static String text(TextInputEditText et) {
        CharSequence cs = et.getText();
        return cs == null ? "" : cs.toString();
    }
}
