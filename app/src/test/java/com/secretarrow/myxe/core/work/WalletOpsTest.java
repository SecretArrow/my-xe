package com.secretarrow.myxe.core.work;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * WalletOps state-machine tests (busy/cancel/snapshot copy) on a direct-executor instance —
 * the app singleton posts listeners to the main thread instead, but the logic is identical.
 */
public class WalletOpsTest {

    private final WalletOps ops = new WalletOps(Runnable::run);

    @Test public void beginPublishesRunningStateAndResetsCancel() {
        ops.cancel();
        assertTrue(ops.isCancelled());
        WalletOps.Snapshot s = ops.begin(WalletOps.Op.CREATE, 100);
        assertFalse(ops.isCancelled()); // each op starts with a clean cancel flag
        assertTrue(ops.isBusy());
        assertEquals(WalletOps.Op.CREATE, ops.runningOp());
        WalletOps.Snapshot live = ops.snapshot();
        assertEquals(WalletOps.Phase.RUNNING, live.phase);
        assertEquals(WalletOps.Op.CREATE, live.op);
        assertEquals(100, live.total);
        assertEquals(0, live.done);
        assertTrue(live.isRunning());
        s.done = 25;
        ops.publish(s);
        assertEquals(25, ops.snapshot().done);
        assertEquals(25, ops.snapshot().percent());
        assertTrue(ops.snapshot().elapsedMs() >= 0);
    }

    @Test public void publishedSnapshotsAreIndependentCopies() {
        WalletOps.Snapshot s = ops.begin(WalletOps.Op.CREATE, 10);
        WalletOps.Snapshot copy = ops.snapshot();
        s.done = 5;
        assertEquals(0, copy.done); // the copy does not alias the worker's snapshot
        ops.publish(s);
        WalletOps.Snapshot second = ops.snapshot();
        s.done = 9; // not published
        assertEquals(5, second.done);
    }

    @Test public void finishClearsBusyAndMarksPhase() {
        WalletOps.Snapshot s = ops.begin(WalletOps.Op.EXPORT, 1);
        ops.cancel();
        s.success = true;
        s.cancelled = true;
        ops.finish(s);
        assertFalse(ops.isBusy());
        assertNull(ops.runningOp());
        WalletOps.Snapshot done = ops.snapshot();
        assertEquals(WalletOps.Phase.FINISHED, done.phase);
        assertFalse(done.isRunning());
        assertTrue(done.cancelled);
        assertTrue(done.success);
        assertEquals(100, done.percent());
    }

    @Test public void listenersGetProgressAndFinishedInOrder() {
        final List<String> events = new ArrayList<>();
        ops.addListener(new WalletOps.Listener() {
            @Override public void onProgress(WalletOps.Snapshot snapshot) {
                events.add("progress:" + snapshot.done);
            }

            @Override public void onFinished(WalletOps.Snapshot snapshot) {
                events.add("finished:" + snapshot.done);
            }
        });
        WalletOps.Snapshot s = ops.begin(WalletOps.Op.REFRESH_BALANCES, 2);
        s.done = 1;
        ops.publish(s);
        s.done = 2;
        ops.publish(s);
        ops.finish(s);
        assertEquals(Arrays.asList("progress:0", "progress:1", "progress:2", "finished:2"), events);
    }

    @Test public void removedListenerStopsReceivingEvents() {
        final List<String> events = new ArrayList<>();
        WalletOps.Listener l = new WalletOps.Listener() {
            @Override public void onProgress(WalletOps.Snapshot s) {
                events.add("p");
            }

            @Override public void onFinished(WalletOps.Snapshot s) {
                events.add("f");
            }
        };
        ops.addListener(l);
        WalletOps.Snapshot s = ops.begin(WalletOps.Op.CREATE, 1);
        ops.removeListener(l);
        ops.publish(s);
        ops.finish(s);
        assertEquals(1, events.size()); // only the RUNNING event from begin
    }

    @Test public void balancesSnapshotIsACopyAndBeginClearsIt() {
        WalletOps.Balance b = new WalletOps.Balance();
        b.balance = "1.5";
        b.pending = "0.25";
        b.error = false;
        ops.putBalance("addr", b);
        Map<String, WalletOps.Balance> snapshot = ops.balancesSnapshot();
        assertEquals(1, snapshot.size());
        assertEquals("1.5", snapshot.get("addr").balance);
        snapshot.remove("addr");
        assertTrue(ops.balancesSnapshot().containsKey("addr"));
        ops.begin(WalletOps.Op.CREATE, 1); // a new op drops stale refresh results
        assertTrue(ops.balancesSnapshot().isEmpty());
    }

    @Test public void percentHandlesUnknownTotalAndClamps() {
        WalletOps.Snapshot s = new WalletOps.Snapshot();
        assertEquals(0, s.percent()); // unknown total
        s.total = 4;
        s.done = 2;
        assertEquals(50, s.percent());
        s.done = 9;
        assertEquals(100, s.percent());
        s.phase = WalletOps.Phase.FINISHED;
        assertEquals(100, s.percent());
    }
}
