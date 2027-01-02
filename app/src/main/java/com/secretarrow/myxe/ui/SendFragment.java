package com.secretarrow.myxe.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.secretarrow.myxe.R;
import com.secretarrow.myxe.core.work.AppConfig;
import com.secretarrow.myxe.core.work.RunManager;
import com.secretarrow.myxe.core.work.RunProgress;
import com.secretarrow.myxe.core.work.RunType;

/** Send screen: status card, configuration (tx count, concurrency, delay, recipients, funded destinations), start/pause/stop. */
public final class SendFragment extends RunFragment {
    private EditText etCount;
    private EditText etConcurrency;
    private EditText etDelay;
    private EditText etRecipients;
    private MaterialSwitch swRandom;
    private MaterialSwitch swFundedDest;

    @Override
    protected RunType type() {
        return RunType.SEND;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_send, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        etCount = view.findViewById(R.id.et_count);
        etConcurrency = view.findViewById(R.id.et_concurrency);
        etDelay = view.findViewById(R.id.et_delay);
        etRecipients = view.findViewById(R.id.et_recipients);
        swRandom = view.findViewById(R.id.sw_random);
        swFundedDest = view.findViewById(R.id.sw_send_funded_dest);
        AppConfig c = AppConfig.get(requireContext());
        etCount.setText(String.valueOf(c.sendCount()));
        etConcurrency.setText(String.valueOf(c.sendConcurrency()));
        etDelay.setText(String.valueOf(c.sendDelaySeconds()));
        etRecipients.setText(String.valueOf(c.sendMaxRecipients()));
        swRandom.setChecked(c.sendRandomRange());
        swRandom.setOnCheckedChangeListener((b, checked) -> AppConfig.get(requireContext()).put("send_random_range", checked));
        swFundedDest.setChecked(c.sendFundedDestinationsOnly());
        swFundedDest.setOnCheckedChangeListener((b, checked) -> AppConfig.get(requireContext()).put("send_funded_destinations", checked));
    }

    @Override
    protected void startRun() {
        int count = readInt(etCount, 1, 100000);
        int concurrency = readInt(etConcurrency, 1, 64);
        int delay = readInt(etDelay, 0, 3600);
        int recipients = readInt(etRecipients, 1, 1000);
        if (count < 0 || concurrency < 0 || delay < 0 || recipients < 0) return;
        AppConfig.get(requireContext()).put("send_count", count).put("send_concurrency", concurrency)
                .put("send_delay_seconds", delay).put("send_max_recipients", recipients);
        RunManager.get(requireContext()).startSend();
    }

    @Override
    protected void renderStats(RunProgress p, boolean mine) {
        text(R.id.stat_sent).setText(String.valueOf(mine ? p.success : 0));
        text(R.id.stat_failed).setText(String.valueOf(mine ? p.failed : 0));
        text(R.id.stat_skipped).setText(String.valueOf(mine ? p.skipped : 0));
    }
}
