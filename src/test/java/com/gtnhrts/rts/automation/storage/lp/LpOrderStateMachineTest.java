package com.gtnhrts.rts.automation.storage.lp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.storage.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P037 order tracker tests: write-before-send, 4/20/600 ticks, partial/full arrival evidence. */
final class LpOrderStateMachineTest {

    private static LpArrivalEvidence evidence(String dedup, long tick, long delta, long current, long baseline,
            Confidence confidence, boolean full) {
        return new LpArrivalEvidence(dedup, tick, delta, current, baseline, confidence, full, List.of("ref-" + dedup));
    }

    private static LpOrderTracker.Outcome submitted(LpOrderFileTest.MemoryStore memory, LpOrderTracker[] out,
            int count, int baseline, long tick) {
        LpOrderTracker tracker = new LpOrderTracker(LpOrderFileTest.Fixtures.lpStore(memory));
        LpOrderRecord record = LpOrderFileTest.Fixtures.begin(tracker, "item:iron", count, baseline, "tbl:1", tick);
        LpOrderTracker.Outcome marked = tracker.markSubmitted(record.orderId(), tick + 2);
        assertTrue(marked.ok(), marked.code());
        out[0] = tracker;
        return marked;
    }

    @Test
    void quietTransitionAwaitingAndTimeoutAt600PreserveRemainingAndNeverResend() {
        LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
        LpOrderTracker[] holder = new LpOrderTracker[1];
        LpOrderTracker.Outcome marked = submitted(memory, holder, 10, 100, 10L);
        LpOrderTracker tracker = holder[0];
        LpOrderRecord record = marked.record().orElseThrow();
        assertEquals(LpOrderPhase.SUBMITTED, record.phase());
        assertEquals(12L, record.submittedAtTick());
        assertTrue(memory.saveCalls >= 2);

        LpOrderTracker.Outcome three = tracker.onTick(record.orderId(), 15L);
        assertTrue(three.ok());
        assertEquals(LpOrderPhase.SUBMITTED, three.record().orElseThrow().phase());
        assertEquals(LpCodes.EXEC_023, three.code());
        LpOrderTracker.Outcome four = tracker.onTick(record.orderId(), 16L);
        assertEquals(LpOrderPhase.AWAITING, four.record().orElseThrow().phase());
        assertEquals(LpCodes.EXEC_023, four.code());
        LpOrderTracker.Outcome beforeTimeout = tracker.onTick(record.orderId(), 611L);
        assertTrue(beforeTimeout.ok());
        assertEquals(LpOrderPhase.AWAITING, beforeTimeout.record().orElseThrow().phase());
        LpOrderTracker.Outcome timeout = tracker.onTick(record.orderId(), 612L);
        assertTrue(timeout.ok());
        LpOrderRecord timed = timeout.record().orElseThrow();
        assertEquals(LpOrderPhase.TIMEOUT, timed.phase());
        assertEquals(10, timed.remaining());
        assertEquals(10, timed.originalCount());
        assertEquals(LpCodes.EXEC_022, timeout.code());
        assertEquals(OptionalLoad.of(timed), OptionalLoad.of(tracker.recover(record.orderId(),
                new LpRecoveryCheck(700L, true, true, true, true)).record().orElseThrow()));
        LpOrderTracker.Outcome stillTimeout = tracker.onTick(record.orderId(), 900L);
        assertEquals(LpOrderPhase.TIMEOUT, stillTimeout.record().orElseThrow().phase());
        assertEquals(LpCodes.EXEC_022, stillTimeout.code());
        // Timeout record is still on disk; no cancel/delete/resend path exists.
        assertEquals(timed, memory.values.values().stream().filter(v -> v instanceof LpOrderRecord)
                .map(v -> (LpOrderRecord) v).filter(v -> v.orderId().equals(timed.orderId())).findFirst().orElseThrow());
    }

    private static final class OptionalLoad {
        static Object of(LpOrderRecord value) {
            return value;
        }
    }

    @Test
    void arrivalEvidenceDeduplicatesRejectsRegressionAndComputesPartialThenFulfilled() {
        LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
        LpOrderTracker[] holder = new LpOrderTracker[1];
        LpOrderRecord submitted = submitted(memory, holder, 10, 100, 10L).record().orElseThrow();
        LpOrderTracker tracker = holder[0];
        String id = submitted.orderId();

        LpOrderTracker.Outcome partial = tracker.onArrival(id, evidence("e1", 20L, 4L, 104L, 100L,
                Confidence.OBSERVED, false));
        assertTrue(partial.ok(), partial.code());
        LpOrderRecord p = partial.record().orElseThrow();
        assertEquals(LpOrderPhase.PARTIAL, p.phase());
        assertEquals(6, p.remaining());
        assertEquals(20L, p.lastConfirmedTick());
        assertEquals("e1", p.evidenceRef());
        assertEquals(LpCodes.EXEC_023, partial.code());
        assertEquals(p, LpOrderFileTest.Fixtures.lpStore(memory).load(id).orElseThrow());

        LpOrderTracker.Outcome duplicateDedup = tracker.onArrival(id, evidence("e1", 21L, 5L, 105L, 100L,
                Confidence.OBSERVED, false));
        assertFalse(duplicateDedup.ok());
        assertEquals(LpCodes.RES_010, duplicateDedup.code());
        LpOrderTracker.Outcome regressionTick = tracker.onArrival(id, evidence("e0", 19L, 1L, 101L, 100L,
                Confidence.OBSERVED, false));
        assertEquals(LpCodes.RES_010, regressionTick.code());
        LpOrderTracker.Outcome belowBaseline = tracker.onArrival(id, evidence("e2", 22L, 0L, 99L, 100L,
                Confidence.OBSERVED, false));
        assertEquals(LpCodes.RES_017, belowBaseline.code());
        LpOrderTracker.Outcome overDelta = tracker.onArrival(id, evidence("e3", 22L, 7L, 107L, 100L,
                Confidence.OBSERVED, false));
        assertEquals(LpCodes.RES_017, overDelta.code());
        LpOrderTracker.Outcome weak = tracker.onArrival(id, evidence("e4", 22L, 1L, 104L, 100L,
                Confidence.UNKNOWN, false));
        assertEquals(LpCodes.RES_011, weak.code());
        LpOrderTracker.Outcome zero = tracker.onArrival(id, evidence("e5", 23L, 0L, 104L, 100L,
                Confidence.OBSERVED, false));
        assertTrue(zero.ok());
        assertEquals(LpOrderPhase.PARTIAL, zero.record().orElseThrow().phase());
        assertEquals(6, zero.record().orElseThrow().remaining());
        assertEquals(LpCodes.EXEC_023, zero.code());
        assertEquals(p, LpOrderFileTest.Fixtures.lpStore(memory).load(id).orElseThrow());

        LpOrderTracker.Outcome fulfilled = tracker.onArrival(id, evidence("e6", 24L, 6L, 110L, 100L,
                Confidence.CONFIRMED, false));
        assertTrue(fulfilled.ok(), fulfilled.code());
        LpOrderRecord f = fulfilled.record().orElseThrow();
        assertEquals(LpOrderPhase.FULFILLED, f.phase());
        assertEquals(0, f.remaining());
        assertEquals("", fulfilled.code());
        assertTrue(LpOrderFileTest.Fixtures.lpStore(memory).load(id).isPresent());
        LpOrderTracker.Outcome after = tracker.onArrival(id, evidence("e7", 25L, 1L, 111L, 100L,
                Confidence.OBSERVED, false));
        assertFalse(after.ok());
        assertEquals(LpCodes.RES_010, after.code());
        assertEquals(f, LpOrderFileTest.Fixtures.lpStore(memory).load(id).orElseThrow());
    }

    @Test
    void fullInventoryPartialReportsRes016AndIllegalTransitionsLeaveNoSideEffect() {
        LpOrderFileTest.MemoryStore memory = LpOrderFileTest.Fixtures.memory();
        LpOrderTracker[] holder = new LpOrderTracker[1];
        LpOrderRecord submitted = submitted(memory, holder, 10, 100, 10L).record().orElseThrow();
        LpOrderTracker tracker = holder[0];
        LpOrderTracker.Outcome partial = tracker.onArrival(submitted.orderId(), evidence("f1", 30L, 4L, 104L, 100L,
                Confidence.CONFIRMED, true));
        assertTrue(partial.ok());
        assertEquals(LpOrderPhase.PARTIAL, partial.record().orElseThrow().phase());
        assertEquals(6, partial.record().orElseThrow().remaining());
        assertEquals(LpCodes.RES_016, partial.code());
        assertEquals(LpCodes.EXEC_030, tracker.markSubmitted(submitted.orderId(), 31L).code());
        assertEquals(partial.record().orElseThrow(), LpOrderFileTest.Fixtures.lpStore(memory)
                .load(submitted.orderId()).orElseThrow());

        LpOrderFileTest.MemoryStore fresh = LpOrderFileTest.Fixtures.memory();
        LpOrderTracker t = new LpOrderTracker(LpOrderFileTest.Fixtures.lpStore(fresh));
        LpOrderRecord recorded = LpOrderFileTest.Fixtures.begin(t, "item:gold", 5, 20, "tbl:2", 1L);
        int saves = fresh.saveCalls;
        LpOrderTracker.Outcome noArrival = t.onArrival(recorded.orderId(), evidence("a1", 2L, 1L, 21L, 20L,
                Confidence.OBSERVED, false));
        assertFalse(noArrival.ok());
        assertEquals(LpCodes.RES_010, noArrival.code());
        assertEquals(saves, fresh.saveCalls);
        LpOrderTracker.Outcome recordedTick = t.onTick(recorded.orderId(), 50L);
        assertTrue(recordedTick.ok());
        assertEquals(LpOrderPhase.RECORDED, recordedTick.record().orElseThrow().phase());
        assertEquals(LpCodes.EXEC_023, recordedTick.code());
        assertEquals(recorded, LpOrderFileTest.Fixtures.lpStore(fresh).load(recorded.orderId()).orElseThrow());
    }
}
