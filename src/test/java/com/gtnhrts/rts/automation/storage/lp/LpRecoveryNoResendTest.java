package com.gtnhrts.rts.automation.storage.lp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.storage.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P037 recovery tests (boundaries 4, 9, 10): preserve original order, never resend/create. */
final class LpRecoveryNoResendTest {

    @Test
    void unsentRecordedRecoveryBecomesStaleAndCanNeverBecomeSubmitted() {
        LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
        LpOrderStore store = LpOrderFileTest.Fixtures.lpStore(memory);
        LpOrderTracker tracker = new LpOrderTracker(store);
        LpOrderRecord recorded = LpOrderFileTest.Fixtures.begin(tracker, "item:iron", 10, 100, "tbl:1", 5L);
        LpOrderTracker.Outcome recovered = tracker.recover(recorded.orderId(),
                new LpRecoveryCheck(20L, true, true, true, false));
        assertTrue(recovered.ok(), recovered.code());
        LpOrderRecord stale = recovered.record().orElseThrow();
        assertEquals(LpOrderPhase.STALE, stale.phase());
        assertEquals(-1L, stale.submittedAtTick());
        assertEquals(recorded.orderId(), stale.orderId());
        assertEquals(recorded.worldKey(), stale.worldKey());
        assertEquals(recorded.playerId(), stale.playerId());
        assertEquals(recorded.itemKey(), stale.itemKey());
        assertEquals(recorded.originalCount(), stale.originalCount());
        assertEquals(recorded.remaining(), stale.remaining());
        assertEquals(recorded.baselineObserved(), stale.baselineObserved());
        assertEquals(recorded.tableRef(), stale.tableRef());
        assertEquals(recorded.createdAtTick(), stale.createdAtTick());
        assertEquals(recorded.lastConfirmedTick(), stale.lastConfirmedTick());
        assertEquals(recorded.evidenceRef(), stale.evidenceRef());
        assertEquals(LpCodes.EXEC_023, recovered.code());
        assertEquals(stale, store.load(recorded.orderId()).orElseThrow());
        LpOrderTracker.Outcome send = tracker.markSubmitted(recorded.orderId(), 30L);
        assertFalse(send.ok());
        assertEquals(LpCodes.EXEC_030, send.code());
        assertEquals(stale, store.load(recorded.orderId()).orElseThrow());
        assertTrue(tracker.recover(recorded.orderId(), new LpRecoveryCheck(40L, true, true, true, true))
                .record().orElseThrow().phase() == LpOrderPhase.STALE);
    }

    @Test
    void submittedAwaitingPartialWindowInterruptedRecoverToAwaitingWithOriginalFieldsOnly() {
        for (String state : List.of("SUBMITTED", "AWAITING", "PARTIAL", "WINDOW_INTERRUPTED")) {
            LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
            LpOrderStore store = LpOrderFileTest.Fixtures.lpStore(memory);
            LpOrderTracker tracker = new LpOrderTracker(store);
            LpOrderRecord begin = LpOrderFileTest.Fixtures.begin(tracker, "item:iron", 10, 100, "tbl:1", 5L);
            tracker.markSubmitted(begin.orderId(), 6L);
            if (state.equals("AWAITING")) {
                tracker.onTick(begin.orderId(), 10L);
            } else if (state.equals("PARTIAL")) {
                tracker.onArrival(begin.orderId(), new LpArrivalEvidence("arr-1", 8L, 4L, 104L, 100L,
                        Confidence.OBSERVED, false, List.of("ref-1")));
            } else if (state.equals("WINDOW_INTERRUPTED")) {
                tracker.onTableLost(begin.orderId(), 7L);
            }
            LpOrderRecord before = store.load(begin.orderId()).orElseThrow();
            long savesBefore = memory.saveCalls;
            // A brand-new tracker/store instance models a relog/restart; recovery reads durable data.
            LpOrderTracker restarted = new LpOrderTracker(new LpOrderStore(memory, LpOrderFileTest.Fixtures.base(),
                    0, LpOrderFileTest.PLAYER));
            LpOrderTracker.Outcome recovered = restarted.recover(begin.orderId(),
                    new LpRecoveryCheck(100L, true, true, true, true));
            assertTrue(recovered.ok(), state + " " + recovered.code());
            LpOrderRecord after = recovered.record().orElseThrow();
            assertEquals(LpOrderPhase.AWAITING, after.phase(), state);
            assertEquals(LpCodes.EXEC_023, recovered.code(), state);
            assertEquals(begin.orderId(), after.orderId());
            assertEquals(begin.originalCount(), after.originalCount());
            assertEquals(before.remaining(), after.remaining());
            assertEquals(begin.baselineObserved(), after.baselineObserved());
            assertEquals(before.submittedAtTick(), after.submittedAtTick());
            assertEquals(before.evidenceRef(), after.evidenceRef());
            assertEquals(before.lastConfirmedTick(), after.lastConfirmedTick());
            assertEquals(after, store.load(begin.orderId()).orElseThrow());
            assertEquals(savesBefore + (state.equals("AWAITING") ? 0 : 1), memory.saveCalls);
            assertEquals(1, memory.values.size(), "recovery never creates a replacement order");
            // Repeating recovery is idempotent and still does not send/resend.
            LpOrderTracker.Outcome again = restarted.recover(begin.orderId(),
                    new LpRecoveryCheck(101L, true, true, true, true));
            assertTrue(again.ok());
            assertEquals(after, again.record().orElseThrow());
        }
    }

    @Test
    void failedEvidenceRecoveryStalesOrInterruptsAndTerminalStatesStayImmutable() {
        for (String failure : List.of("sameWorld", "sameTable", "tableConfirmed", "orderEvidencePresent")) {
            LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
            LpOrderTracker tracker = new LpOrderTracker(LpOrderFileTest.Fixtures.lpStore(memory));
            LpOrderRecord begin = LpOrderFileTest.Fixtures.begin(tracker, "item:iron", 4, 10, "tbl:1", 1L);
            tracker.markSubmitted(begin.orderId(), 2L);
            LpRecoveryCheck check = new LpRecoveryCheck(50L, !failure.equals("sameWorld"),
                    !failure.equals("sameTable"), !failure.equals("tableConfirmed"),
                    !failure.equals("orderEvidencePresent"));
            LpOrderTracker.Outcome outcome = tracker.recover(begin.orderId(), check);
            assertTrue(outcome.ok(), failure);
            LpOrderPhase expected = failure.equals("tableConfirmed") ? LpOrderPhase.WINDOW_INTERRUPTED
                    : LpOrderPhase.STALE;
            assertEquals(expected, outcome.record().orElseThrow().phase(), failure);
            assertEquals(expected == LpOrderPhase.WINDOW_INTERRUPTED ? LpCodes.EXEC_020 : LpCodes.EXEC_023,
                    outcome.code());
            LpOrderRecord after = outcome.record().orElseThrow();
            assertEquals(after, LpOrderFileTest.Fixtures.lpStore(memory).load(begin.orderId()).orElseThrow());
            assertEquals(4, after.remaining());
            // A failed/uncertain recovery can never become sendable again.
            LpOrderTracker.Outcome retry = tracker.recover(begin.orderId(), new LpRecoveryCheck(60L, true,
                    true, true, true));
            if (expected == LpOrderPhase.STALE) {
                assertEquals(LpOrderPhase.STALE, retry.record().orElseThrow().phase());
            } else {
                assertEquals(LpOrderPhase.AWAITING, retry.record().orElseThrow().phase());
            }
            assertEquals(after.orderId(), retry.record().orElseThrow().orderId());
        }

        LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
        LpOrderStore store = LpOrderFileTest.Fixtures.lpStore(memory);
        LpOrderTracker tracker = new LpOrderTracker(store);
        LpOrderRecord begin = LpOrderFileTest.Fixtures.begin(tracker, "item:gold", 1, 0, "tbl:1", 1L);
        tracker.markSubmitted(begin.orderId(), 2L);
        LpOrderTracker.Outcome fulfilled = tracker.onArrival(begin.orderId(), new LpArrivalEvidence("d1", 5L, 1L,
                1L, 0L, Confidence.CONFIRMED, false, List.of("r1")));
        assertEquals(LpOrderPhase.FULFILLED, fulfilled.record().orElseThrow().phase());
        LpOrderTracker.Outcome recoveredFulfilled = tracker.recover(begin.orderId(),
                new LpRecoveryCheck(30L, true, true, false, false));
        assertEquals(LpOrderPhase.FULFILLED, recoveredFulfilled.record().orElseThrow().phase());
        assertEquals("", recoveredFulfilled.code());
        LpOrderRecord timed = tracker.onTick(begin.orderId(), 2L + LpCodes.TIMEOUT_TICKS).record().orElseThrow();
        assertEquals(LpOrderPhase.FULFILLED, timed.phase(), "fulfilled order never becomes timed out");

        // Timeout stays TIMEOUT through recovery.
        LpOrderRecord second = LpOrderFileTest.Fixtures.begin(tracker, "item:diamond", 3, 10, "tbl:2", 100L);
        tracker.markSubmitted(second.orderId(), 102L);
        LpOrderRecord timeout = tracker.onTick(second.orderId(), 702L).record().orElseThrow();
        assertEquals(LpOrderPhase.TIMEOUT, timeout.phase());
        LpOrderTracker.Outcome recoveredTimeout = tracker.recover(second.orderId(),
                new LpRecoveryCheck(800L, true, true, true, true));
        assertEquals(LpOrderPhase.TIMEOUT, recoveredTimeout.record().orElseThrow().phase());
        assertEquals(LpCodes.EXEC_022, recoveredTimeout.code());
        assertEquals(timeout, store.load(second.orderId()).orElseThrow());
    }

}
