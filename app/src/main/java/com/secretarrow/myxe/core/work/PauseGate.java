package com.secretarrow.myxe.core.work;

/**
 * Tiny thread-safe pause latch used by the run engines: {@link #pause()} closes the gate,
 * {@link #resume()} opens it and wakes everyone, and {@link #awaitIfPaused()} blocks the caller
 * while the gate is closed. Pure JVM (no Android dependencies) so it can be unit-tested directly.
 *
 * <p>Interruptible: when the waiting thread is interrupted, {@link #awaitIfPaused()} restores the
 * interrupt flag and returns immediately instead of throwing.
 */
public final class PauseGate {
    private volatile boolean paused;

    /** Closes the gate; callers of {@link #awaitIfPaused()} block until {@link #resume()}. */
    public synchronized void pause() {
        paused = true;
    }

    /** Opens the gate and wakes all waiters. */
    public synchronized void resume() {
        paused = false;
        notifyAll();
    }

    /** Whether the gate is currently closed. */
    public boolean isPaused() {
        return paused;
    }

    /**
     * Blocks while the gate is closed. Returns immediately when not paused, when resumed, or when
     * interrupted — on interrupt the thread's interrupt flag is restored before returning.
     */
    public synchronized void awaitIfPaused() {
        while (paused) {
            try {
                wait(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
