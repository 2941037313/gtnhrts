package com.gtnhrts.rts.automation.interact.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class InteractionDiagRecorderTest {
    private static InteractionDiagFacts targetFacts(String operationId, String code, long tick, Map<String, String> extra) {
        return new InteractionDiagFacts("s1", operationId, InteractionDiagPhase.PATH, code, null, null, null,
                WindowEvidenceBuilderTest.obs(tick, Confidence.OBSERVED), ControlOwner.AUTO, tick, extra);
    }
    @Test
    void sameKeyReturnsFirstReportAndEmitsOnceDifferentTickOrOperationIsNew() {
        List<InteractionDiagEvent> emitted = new ArrayList<>();
        InteractionDiagRecorder recorder = new InteractionDiagRecorder(emitted::add, InteractionDiagPolicy.standard());
        InteractionDiagReport first = recorder.record(targetFacts("op1", InteractionDiagCodes.NO_PATH, 10L, Map.of()));
        InteractionDiagReport duplicate = recorder.record(targetFacts("op1", InteractionDiagCodes.NO_PATH, 10L, Map.of()));
        assertSame(first, duplicate);
        assertEquals(1, emitted.size());
        assertEquals("RTS-INT-012", first.entry().reasonCode());
        assertEquals(1, recorder.pendingSize());
        InteractionDiagReport nextTick = recorder.record(targetFacts("op1", InteractionDiagCodes.NO_PATH, 11L, Map.of()));
        InteractionDiagReport nextOp = recorder.record(targetFacts("op2", InteractionDiagCodes.NO_PATH, 10L, Map.of()));
        InteractionDiagReport nextCode = recorder.record(targetFacts("op1", InteractionDiagCodes.STUCK, 10L, Map.of()));
        assertNotSame(first, nextTick); assertNotSame(first, nextOp); assertNotSame(first, nextCode);
        assertEquals(4, emitted.size());
        assertEquals(4, recorder.pendingSize());
        assertEquals("op2", emitted.get(2).operationId());
        assertEquals("RTS-INT-013", nextCode.entry().reasonCode());
    }
    @Test
    void boundedRememberedTableEvictsOldestInInsertionOrderAndDoesNotPersistAcrossInstances() {
        List<InteractionDiagEvent> emitted = new ArrayList<>();
        InteractionDiagRecorder recorder = new InteractionDiagRecorder(emitted::add, new InteractionDiagPolicy(2, 20, 64, true));
        InteractionDiagReport first = recorder.record(targetFacts("op1", InteractionDiagCodes.NO_PATH, 1L, Map.of()));
        recorder.record(targetFacts("op2", InteractionDiagCodes.NO_PATH, 2L, Map.of()));
        recorder.record(targetFacts("op3", InteractionDiagCodes.NO_PATH, 3L, Map.of()));
        assertEquals(2, recorder.pendingSize());
        assertEquals(3, emitted.size());
        InteractionDiagReport again = recorder.record(targetFacts("op1", InteractionDiagCodes.NO_PATH, 1L, Map.of()));
        assertNotSame(first, again, "evicted key is a new diagnosis");
        assertEquals(2, recorder.pendingSize());
        assertEquals(4, emitted.size());
        InteractionDiagRecorder fresh = new InteractionDiagRecorder(emitted::add, new InteractionDiagPolicy(2, 20, 64, true));
        assertEquals(0, fresh.pendingSize());
        fresh.record(targetFacts("op3", InteractionDiagCodes.NO_PATH, 3L, Map.of()));
        assertEquals(5, emitted.size(), "dedupe table is instance-local, never global");
        recorder.clear();
        assertEquals(0, recorder.pendingSize());
    }
    @Test
    void invalidFactsHaveNoSideEffectsAndEmitterFailureKeepsCachedReport() {
        List<InteractionDiagEvent> emitted = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        InteractionDiagRecorder recorder = new InteractionDiagRecorder(e -> { calls.incrementAndGet(); if (calls.get() == 1) throw new IllegalStateException("secret"); else emitted.add(e); },
                InteractionDiagPolicy.standard());
        InteractionDiagReport cached = recorder.record(targetFacts("op1", InteractionDiagCodes.NO_PATH, 5L, Map.of()));
        assertEquals(1, recorder.pendingSize());
        assertEquals(1, calls.get());
        InteractionDiagReport duplicate = recorder.record(targetFacts("op1", InteractionDiagCodes.NO_PATH, 5L, Map.of()));
        assertSame(cached, duplicate);
        assertEquals(1, calls.get(), "failed emit is not retried for the same cached key");
        InteractionDiagFacts rejected = new InteractionDiagFacts("s1", "op1", InteractionDiagPhase.CLICK, InteractionDiagCodes.CLICK_TIMEOUT_UNKNOWN,
                WindowEvidenceBuilderTest.validEvidence(2), new ClickReceipt("op1", ClickStatus.REJECTED, 0,
                WindowEvidenceBuilderTest.goodIdentity(), WindowEvidenceBuilderTest.obs(2, Confidence.CONFIRMED), null), null,
                WindowEvidenceBuilderTest.obs(2, Confidence.CONFIRMED), ControlOwner.AUTO, 2L, Map.of());
        assertThrows(IllegalArgumentException.class, () -> recorder.record(rejected));
        assertEquals(1, recorder.pendingSize());
        assertEquals(1, calls.get());
        assertThrows(IllegalArgumentException.class, () -> new InteractionDiagFacts("s1", "op1", InteractionDiagPhase.PATH,
                InteractionDiagCodes.NO_PATH, null, null, null, WindowEvidenceBuilderTest.obs(2, Confidence.OBSERVED), ControlOwner.AUTO, 2L, Map.of("token", "x")));
        assertThrows(IllegalArgumentException.class, () -> new InteractionDiagFacts("", "op1", InteractionDiagPhase.PATH,
                InteractionDiagCodes.NO_PATH, null, null, null, WindowEvidenceBuilderTest.obs(2, Confidence.OBSERVED), ControlOwner.AUTO, 2L, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new InteractionDiagFacts("s1", "op1", InteractionDiagPhase.PATH,
                InteractionDiagCodes.NO_PATH, null, null, null, WindowEvidenceBuilderTest.obs(2, Confidence.OBSERVED), ControlOwner.AUTO, -1L, Map.of()));
        InteractionDiagRecorder tight = new InteractionDiagRecorder(emitted::add, new InteractionDiagPolicy(4, 20, 3, true));
        assertThrows(IllegalArgumentException.class, () -> tight.record(targetFacts("op1", InteractionDiagCodes.NO_PATH, 2L, Map.of("stage", "four"))));
        assertEquals(0, tight.pendingSize());
        assertTrue(emitted.isEmpty());
    }
}
