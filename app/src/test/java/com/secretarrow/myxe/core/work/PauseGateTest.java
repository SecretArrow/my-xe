package com.secretarrow.myxe.core.work;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class PauseGateTest {

    @Test public void awaitBlocksWhilePausedAndCompletesAfterResume() throws InterruptedException {
        PauseGate gate = new PauseGate();
        gate.pause();
        assertTrue(gate.isPaused());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread awaiter = new Thread(() -> {
            entered.countDown();
            gate.awaitIfPaused();
            done.countDown();
        }, "gate-await-paused");
        awaiter.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        Thread.sleep(100); // let the awaiter actually reach the blocked wait
        assertFalse("awaitIfPaused must block while paused", done.await(300, TimeUnit.MILLISECONDS));
        gate.resume();
        assertTrue("awaitIfPaused must complete after resume", done.await(5, TimeUnit.SECONDS));
        assertFalse(gate.isPaused());
    }

    @Test public void awaitReturnsImmediatelyWhenNotPaused() throws InterruptedException {
        PauseGate gate = new PauseGate();
        CountDownLatch done = new CountDownLatch(1);
        Thread awaiter = new Thread(() -> {
            gate.awaitIfPaused();
            done.countDown();
        }, "gate-await-open");
        awaiter.start();
        assertTrue("awaitIfPaused must not block when not paused", done.await(2, TimeUnit.SECONDS));
    }

    @Test public void isPausedTransitionsWithPauseAndResume() {
        PauseGate gate = new PauseGate();
        assertFalse(gate.isPaused());
        gate.pause();
        assertTrue(gate.isPaused());
        gate.pause(); // idempotent
        assertTrue(gate.isPaused());
        gate.resume();
        assertFalse(gate.isPaused());
        gate.resume(); // idempotent
        assertFalse(gate.isPaused());
    }

    @Test public void interruptWhilePausedReturnsPromptlyWithFlagRestored() throws InterruptedException {
        PauseGate gate = new PauseGate();
        gate.pause();
        AtomicBoolean flagRestored = new AtomicBoolean(false);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread awaiter = new Thread(() -> {
            entered.countDown();
            gate.awaitIfPaused();
            flagRestored.set(Thread.currentThread().isInterrupted());
            done.countDown();
        }, "gate-await-interrupt");
        awaiter.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        Thread.sleep(100); // let the awaiter reach the blocked wait
        awaiter.interrupt();
        assertTrue("interrupted awaitIfPaused must return promptly", done.await(2, TimeUnit.SECONDS));
        assertTrue("interrupt flag must be restored on return", flagRestored.get());
    }
}
