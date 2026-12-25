package com.gtnhrts.rts.automation.storage.lp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.DataStoreException;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P037 no-cancel tests (boundary 10): window/task loss preserves order; no delete/resend APIs. */
final class LpNoCancelTest {

    @Test
    void trackerAndStoreExposeNoCancelDeleteResendOrReplayOperation() {
        for (Class<?> type : List.of(LpOrderTracker.class, LpOrderStore.class, LpOrderTracker.Outcome.class)) {
            for (Method method : type.getDeclaredMethods()) {
                String name = method.getName().toLowerCase(java.util.Locale.ROOT);
                for (String forbidden : List.of("cancel", "delete", "remove", "resend", "replay", "resubmit")) {
                    assertFalse(name.contains(forbidden), type.getSimpleName() + "." + method.getName());
                }
            }
        }
        for (LpOrderPhase phase : LpOrderPhase.values()) {
            assertFalse(phase.name().contains("CANCEL"));
        }
    }

    @Test
    void windowLossPreservesOrderRemainingAndEvidenceAndNeverTouchesDiskDelete() {
        LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
        LpOrderStore store = LpOrderFileTest.Fixtures.lpStore(memory);
        LpOrderTracker tracker = new LpOrderTracker(store);
        LpOrderRecord begin = LpOrderFileTest.Fixtures.begin(tracker, "item:iron", 10, 100, "tbl:1", 5L);
        tracker.markSubmitted(begin.orderId(), 6L);
        LpOrderRecord partial = tracker.onArrival(begin.orderId(), new LpArrivalEvidence("arr1", 8L, 3L, 103L,
                100L, com.gtnhrts.rts.api.storage.Confidence.OBSERVED, false, List.of("ref1"))).record().orElseThrow();
        assertEquals(LpOrderPhase.PARTIAL, partial.phase());
        assertEquals(7, partial.remaining());
        assertEquals(1, memory.values.size());

        LpOrderTracker.Outcome lost = tracker.onTableLost(begin.orderId(), 9L);
        assertTrue(lost.ok());
        LpOrderRecord interrupted = lost.record().orElseThrow();
        assertEquals(LpOrderPhase.WINDOW_INTERRUPTED, interrupted.phase());
        assertEquals(LpCodes.EXEC_020, lost.code());
        assertEquals(7, interrupted.remaining());
        assertEquals("arr1", interrupted.evidenceRef());
        assertEquals(partial.submittedAtTick(), interrupted.submittedAtTick());
        assertEquals(partial.lastConfirmedTick(), interrupted.lastConfirmedTick());
        assertEquals(interrupted, store.load(begin.orderId()).orElseThrow());
        assertEquals(1, memory.values.size(), "order record remains; nothing is deleted or replaced");

        // Repeated table loss and pre-timeout ticks do not alter, delete or resend the order.
        assertEquals(interrupted, tracker.onTableLost(begin.orderId(), 10L).record().orElseThrow());
        LpOrderTracker.Outcome tick = tracker.onTick(begin.orderId(), 100L);
        assertTrue(tick.ok());
        assertEquals(LpOrderPhase.WINDOW_INTERRUPTED, tick.record().orElseThrow().phase());
        assertEquals(LpCodes.EXEC_020, tick.code());
        assertEquals(interrupted, store.load(begin.orderId()).orElseThrow());

        LpOrderTracker.Outcome recovered = tracker.recover(begin.orderId(),
                new LpRecoveryCheck(120L, true, true, true, true));
        assertTrue(recovered.ok());
        LpOrderRecord awaiting = recovered.record().orElseThrow();
        assertEquals(LpOrderPhase.AWAITING, awaiting.phase());
        assertEquals(7, awaiting.remaining());
        assertEquals("arr1", awaiting.evidenceRef());
        assertEquals(begin.orderId(), awaiting.orderId());
        assertEquals(1, memory.values.size());
        assertEquals(LpCodes.EXEC_023, recovered.code());
        assertEquals(begin.orderId(), tracker.onArrival(begin.orderId(), new LpArrivalEvidence("arr2", 121L, 7L,
                110L, 100L, com.gtnhrts.rts.api.storage.Confidence.CONFIRMED, false, List.of("ref2")))
                .record().orElseThrow().orderId());
        assertEquals(LpOrderPhase.FULFILLED, store.load(begin.orderId()).orElseThrow().phase());
        assertTrue(store.load(begin.orderId()).isPresent(), "fulfilled order is not auto-deleted");
    }

    @Test
    void tableLossOnRecordedOrTerminalOrderIsNoopAndSaveFailureKeepsOldRecord() {
        LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
        LpOrderStore store = LpOrderFileTest.Fixtures.lpStore(memory);
        LpOrderTracker tracker = new LpOrderTracker(store);
        LpOrderRecord recorded = LpOrderFileTest.Fixtures.begin(tracker, "item:iron", 4, 10, "tbl:1", 1L);
        LpOrderTracker.Outcome recordedLost = tracker.onTableLost(recorded.orderId(), 2L);
        assertTrue(recordedLost.ok());
        assertEquals(LpOrderPhase.RECORDED, recordedLost.record().orElseThrow().phase());
        assertEquals(LpCodes.EXEC_021, recordedLost.code());
        assertEquals(recorded, store.load(recorded.orderId()).orElseThrow());

        tracker.markSubmitted(recorded.orderId(), 3L);
        LpOrderRecord submitted = store.load(recorded.orderId()).orElseThrow();
        memory.saveFailure = new DataStoreException(LpCodes.DATA_004, "disk.full");
        int savesBefore = memory.saveCalls;
        LpOrderTracker.Outcome failed = tracker.onTableLost(recorded.orderId(), 4L);
        assertFalse(failed.ok());
        assertEquals(LpCodes.DATA_004, failed.code());
        assertEquals(savesBefore + 1, memory.saveCalls);
        assertEquals(submitted, store.load(recorded.orderId()).orElseThrow());
        memory.saveFailure = null;
        LpOrderTracker.Outcome missing = tracker.onTableLost("lp_missing", 4L);
        assertFalse(missing.ok());
        assertEquals(LpCodes.EXEC_030, missing.code());
        assertEquals(1, memory.values.size());

        // FULFILLED and TIMEOUT orders are terminal for table loss as well (still retained).
        LpOrderTracker.Outcome fulfilled = tracker.onArrival(recorded.orderId(), new LpArrivalEvidence("fin", 5L,
                4L, 14L, 10L, com.gtnhrts.rts.api.storage.Confidence.CONFIRMED, false, List.of("rfin")));
        LpOrderRecord done = fulfilled.record().orElseThrow();
        assertEquals(done, tracker.onTableLost(recorded.orderId(), 99L).record().orElseThrow());
        LpOrderRecord second = LpOrderFileTest.Fixtures.begin(tracker, "item:gold", 2, 0, "tbl:2", 10L);
        tracker.markSubmitted(second.orderId(), 11L);
        LpOrderRecord timeout = tracker.onTick(second.orderId(), 11L + LpCodes.TIMEOUT_TICKS).record().orElseThrow();
        assertEquals(LpOrderPhase.TIMEOUT, timeout.phase());
        LpOrderTracker.Outcome timeoutLost = tracker.onTableLost(second.orderId(), 700L);
        assertEquals(timeout, timeoutLost.record().orElseThrow());
        assertEquals(LpCodes.EXEC_022, timeoutLost.code());
        assertEquals(2, memory.values.size());
    }
}
