package com.secretarrow.myxe.ui;

import android.content.DialogInterface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.RadioGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.wallet.Transfer;

/**
 * Option dialog for wallet export ({@link Transfer#writeExport}): scope (all wallets / only
 * wallets with a positive balance) and optional AES-256-GCM file encryption.
 *
 * <p>Usage: {@code ExportOptionsDialog.newInstance()} + {@link #setListener(Listener)} +
 * {@code show(getChildFragmentManager(), "exportOptions")}. The listener is not kept across
 * process/framework recreation, so the host must re-attach it — typically in the code path that
 * shows the dialog (e.g. right before {@code show()}), the same way the host re-attaches after a
 * configuration change: on recreation the dialog still works standalone and the callback is
 * only delivered if {@code setListener} was called again on the new instance.
 *
 * <p>State (scope + encryption checkbox) survives rotation via the fragment's saved state; typed
 * passwords do not. The dialog is dismissed before the listener fires, so the export can start
 * immediately (the host runs {@link Transfer#writeExport} on a background executor).
 */
public final class ExportOptionsDialog extends DialogFragment {

    /** Receives the chosen options when the user taps Ekspor. */
    public interface Listener {
        void onExportConfirmed(Transfer.ExportOptions opts);
    }

    private static final String STATE_SCOPE_BALANCE = "scopeBalance";
    private static final String STATE_ENCRYPT = "encrypt";

    private Listener listener;
    private boolean scopeBalance;
    private boolean encrypt;

    /** Creates the dialog with defaults: all wallets, no encryption. */
    public static ExportOptionsDialog newInstance() {
        return new ExportOptionsDialog();
    }

    /** Attaches the confirm callback; re-attach after the host is recreated. */
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @NonNull
    @Override
    public AlertDialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState != null) {
            scopeBalance = savedInstanceState.getBoolean(STATE_SCOPE_BALANCE, false);
            encrypt = savedInstanceState.getBoolean(STATE_ENCRYPT, false);
        }
        View v = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_export_options, null, false);
        RadioGroup scope = v.findViewById(R.id.rg_scope);
        MaterialCheckBox cbEncrypt = v.findViewById(R.id.cb_encrypt);
        TextInputLayout tilPassword = v.findViewById(R.id.til_password);
        TextInputLayout tilConfirm = v.findViewById(R.id.til_password_confirm);
        TextInputEditText etPassword = v.findViewById(R.id.et_password);
        TextInputEditText etConfirm = v.findViewById(R.id.et_password_confirm);

        scope.check(scopeBalance ? R.id.rb_scope_balance : R.id.rb_scope_all);
        scope.setOnCheckedChangeListener((group, checkedId) -> scopeBalance = checkedId == R.id.rb_scope_balance);
        cbEncrypt.setChecked(encrypt);
        applyEncryptionState(cbEncrypt.isChecked(), tilPassword, tilConfirm, etPassword, etConfirm);
        cbEncrypt.setOnCheckedChangeListener((buttonView, isChecked) -> {
            encrypt = isChecked;
            applyEncryptionState(isChecked, tilPassword, tilConfirm, etPassword, etConfirm);
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.transfer_export_title)
                .setView(v)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_export, null)
                .create();
        // Positive button only closes on valid input: intercept it instead of auto-dismissing.
        dialog.setOnShowListener(d -> dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(button -> {
            tilPassword.setError(null);
            tilConfirm.setError(null);
            String password = null;
            if (cbEncrypt.isChecked()) {
                password = text(etPassword);
                String confirm = text(etConfirm);
                if (password.length() < Transfer.MIN_EXPORT_PASSWORD_LENGTH) {
                    tilPassword.setError(getString(R.string.transfer_password_short));
                    return;
                }
                if (!password.equals(confirm)) {
                    tilConfirm.setError(getString(R.string.transfer_password_mismatch));
                    return;
                }
            }
            Transfer.ExportOptions opts = new Transfer.ExportOptions(scopeBalance, password);
            dismiss();
            if (listener != null) listener.onExportConfirmed(opts);
        }));
        return dialog;
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_SCOPE_BALANCE, scopeBalance);
        outState.putBoolean(STATE_ENCRYPT, encrypt);
    }

    private static void applyEncryptionState(boolean enabled, TextInputLayout tilPassword, TextInputLayout tilConfirm,
                                             TextInputEditText etPassword, TextInputEditText etConfirm) {
        tilPassword.setEnabled(enabled);
        tilConfirm.setEnabled(enabled);
        etPassword.setEnabled(enabled);
        etConfirm.setEnabled(enabled);
        if (!enabled) {
            tilPassword.setError(null);
            tilConfirm.setError(null);
        }
    }

    private static String text(TextInputEditText et) {
        CharSequence cs = et.getText();
        return cs == null ? "" : cs.toString();
    }
}
