package com.secretarrow.myxe.core.work;

/** Snapshot of a running job, rendered by the UI (progress bars, stats) and the notification. */
public final class RunProgress {
    public enum Phase {
        IDLE, PREPARING, WAITING_NETWORK, AIRPLANE, REQUESTING, RECEIVING, SENDING, PAUSED, FINISHED
    }

    public RunType type = RunType.FAUCET;
    public Phase phase = Phase.IDLE;
    public String message = "";
    public int walletIndex = -1;
    public int walletCount;
    public int requestIndex;
    public int requestsPerWallet;
    public int round;
    public long success;
    public long failed;
    public long rateLimited;
    public long cycles;
    public long skipped;
    public long startedAt;
    public String currentWallet = "";
    public String currentAddress = "";
    public String endReason = "";
    public String ipBefore = "";
    public String ipAfter = "";
    public String balanceCurrent = "";
    public String balanceTarget = "";

    public RunProgress copy() {
        RunProgress p = new RunProgress();
        p.type = type;
        p.phase = phase;
        p.message = message;
        p.walletIndex = walletIndex;
        p.walletCount = walletCount;
        p.requestIndex = requestIndex;
        p.requestsPerWallet = requestsPerWallet;
        p.round = round;
        p.success = success;
        p.failed = failed;
        p.rateLimited = rateLimited;
        p.cycles = cycles;
        p.skipped = skipped;
        p.startedAt = startedAt;
        p.currentWallet = currentWallet;
        p.currentAddress = currentAddress;
        p.endReason = endReason;
        p.ipBefore = ipBefore;
        p.ipAfter = ipAfter;
        p.balanceCurrent = balanceCurrent;
        p.balanceTarget = balanceTarget;
        return p;
    }

    public boolean isRunning() {
        return phase != Phase.IDLE && phase != Phase.FINISHED;
    }

    /** Overall progress 0..100 across all wallets in the current round. */
    public int overallPercent() {
        if (phase == Phase.FINISHED) return 100;
        if (walletCount <= 0) return 0;
        int perWallet = 100 / walletCount;
        int done = Math.max(0, walletIndex) * perWallet;
        if (requestsPerWallet > 0 && requestIndex > 0) done += Math.min(perWallet, perWallet * requestIndex / requestsPerWallet);
        return Math.min(100, done);
    }

    /** Progress 0..100 for the current wallet (requests done). */
    public int walletPercent() {
        if (requestsPerWallet <= 0) return 0;
        return Math.min(100, 100 * requestIndex / requestsPerWallet);
    }

    public long elapsedMs() {
        return startedAt == 0 ? 0 : System.currentTimeMillis() - startedAt;
    }
}
