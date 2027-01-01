package com.secretarrow.myxe.ui;

import android.annotation.SuppressLint;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.Chip;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.wallet.WalletEntry;

import java.util.Map;

/** Wallet list rows with cached balances. */
final class WalletAdapter extends ListAdapter<WalletEntry, WalletAdapter.VH> {
    interface Callbacks {
        void onClick(WalletEntry w, int position);

        void onLongClick(WalletEntry w, int position);
    }

    /** Balance cache entry: balance (spendable/balance), pending amount, loading/error flags. */
    static final class Balance {
        String balance = "…";
        String pending = "";
        boolean loading;
        boolean error;
    }

    private final Callbacks callbacks;
    private Map<String, Balance> balances;

    WalletAdapter(Callbacks callbacks) {
        super(new DiffUtil.ItemCallback<WalletEntry>() {
            @Override public boolean areItemsTheSame(@NonNull WalletEntry a, @NonNull WalletEntry b) {
                return a.address.equals(b.address);
            }

            @Override public boolean areContentsTheSame(@NonNull WalletEntry a, @NonNull WalletEntry b) {
                return a.address.equals(b.address) && String.valueOf(a.name).equals(String.valueOf(b.name));
            }
        });
        this.callbacks = callbacks;
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    void setBalances(Map<String, Balance> balances) {
        this.balances = balances;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_wallet, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        WalletEntry w = getItem(position);
        h.name.setText(w.name == null || w.name.isEmpty() ? "wallet-" + (w.index + 1) : w.name);
        h.avatar.setText(String.valueOf(Character.toUpperCase((w.name == null || w.name.isEmpty() ? "W" : w.name).charAt(0))));
        h.chipIndex.setText(h.itemView.getContext().getString(R.string.wallet_index, w.index));
        boolean seed = w.hasSeed();
        h.chipSeed.setText(seed ? R.string.wallet_with_seed : R.string.wallet_no_seed);
        h.address.setText(WalletEntry.shortHex(w.address, 10, 8));
        h.address.setContentDescription(w.address);
        Balance b = balances == null ? null : balances.get(w.address);
        if (b == null || b.loading) {
            h.balance.setText(R.string.wallet_balance_loading);
        } else if (b.error) {
            h.balance.setText(R.string.wallet_balance_error);
        } else if (!b.pending.isEmpty()) {
            h.balance.setText(h.itemView.getContext().getString(R.string.wallet_balance_pending, b.balance, "XE", b.pending));
        } else {
            h.balance.setText(h.itemView.getContext().getString(R.string.wallet_balance, b.balance, "XE"));
        }
        h.itemView.setOnClickListener(v -> callbacks.onClick(w, h.getBindingAdapterPosition()));
        h.itemView.setOnLongClickListener(v -> {
            callbacks.onLongClick(w, h.getBindingAdapterPosition());
            return true;
        });
        h.more.setOnClickListener(v -> callbacks.onLongClick(w, h.getBindingAdapterPosition()));
    }

    static final class VH extends RecyclerView.ViewHolder {
        final TextView avatar;
        final TextView name;
        final TextView address;
        final TextView balance;
        final Chip chipIndex;
        final Chip chipSeed;
        final View more;

        VH(@NonNull View itemView) {
            super(itemView);
            avatar = itemView.findViewById(R.id.tv_avatar);
            name = itemView.findViewById(R.id.tv_name);
            address = itemView.findViewById(R.id.tv_address);
            balance = itemView.findViewById(R.id.tv_balance);
            chipIndex = itemView.findViewById(R.id.chip_index);
            chipSeed = itemView.findViewById(R.id.chip_seed);
            more = itemView.findViewById(R.id.iv_more);
        }
    }
}
