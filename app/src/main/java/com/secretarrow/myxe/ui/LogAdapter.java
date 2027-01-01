package com.secretarrow.myxe.ui;

import android.annotation.SuppressLint;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.log.LogEntry;

import java.util.ArrayList;
import java.util.List;

/** Log list (newest first). Clicking a row opens the detail dialog. */
final class LogAdapter extends RecyclerView.Adapter<LogAdapter.VH> {
    interface Callback {
        void onClick(LogEntry entry);
    }

    private final List<LogEntry> items = new ArrayList<>();
    private final Callback callback;

    LogAdapter(Callback callback) {
        this.callback = callback;
    }

    @SuppressLint("NotifyDataSetChanged")
    void submit(List<LogEntry> newestFirst) {
        items.clear();
        items.addAll(newestFirst);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_log, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        LogEntry e = items.get(position);
        h.title.setText(e.title);
        h.message.setText(e.message);
        h.time.setText(Ui.formatTime(e.time));
        h.icon.setImageResource(Ui.iconFor(e.level));
        DrawableCompat.setTint(h.icon.getDrawable(), Ui.colorFor(h.itemView.getContext(), e.level));
        h.itemView.setOnClickListener(v -> callback.onClick(e));
        String category = Ui.categoryLabel(h.itemView.getContext(), e.category);
        h.itemView.setContentDescription(category + " · " + e.title + " · " + e.message);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class VH extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView title;
        final TextView message;
        final TextView time;

        VH(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.iv_icon);
            title = itemView.findViewById(R.id.tv_title);
            message = itemView.findViewById(R.id.tv_message);
            time = itemView.findViewById(R.id.tv_time);
        }
    }
}
