package com.gtnhrts.rts.automation.storage.recovery;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.autocore.transfer.recovery.*;
import com.gtnhrts.rts.automation.interact.diag.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RecoveryHarness {
    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    static final StorageId SOURCE = new StorageId("source"), DEST = new StorageId("dest"), SAME = new StorageId("same");
    static final StorageRef SRC_REF = new StorageRef(SOURCE, "vanilla.chest"), DST_REF = new StorageRef(DEST, "player.inventory"), SAME_REF = new StorageRef(SAME, "vanilla.chest");
    final ArrayDeque<TransferRecoveryReadOutcome> source = new ArrayDeque<>(), dest = new ArrayDeque<>();
    final List<StorageRef> reads = new ArrayList<>(), aborts = new ArrayList<>();
    final List<InteractionDiagEvent> events = new ArrayList<>();
    boolean throwOnRead;
    final InteractionDiagRecorder recorder = new InteractionDiagRecorder(events::add, InteractionDiagPolicy.standard());
    final TransferRecoveryAccess access = new TransferRecoveryAccess() {
        public TransferRecoveryReadOutcome read(StorageRef ref, long nowTick) {
            reads.add(ref);
            if (throwOnRead) throw new IllegalStateException("synthetic dependency unavailable");
            ArrayDeque<TransferRecoveryReadOutcome> queue = ref.id().equals(SOURCE) || ref.id().equals(SAME) ? source : dest;
            TransferRecoveryReadOutcome next = queue.poll();
            return next == null ? TransferRecoveryReadOutcome.failure(TransferRecoveryReadStatus.OPEN_FAILED, "RTS-INT-004", "auto", null, null) : next;
        }
        public void abort(StorageRef ref) { aborts.add(ref); }
    };
    final TransferRecoveryCoordinator coordinator;
    RecoveryHarness(TransferRecoveryPolicy policy) { coordinator = new TransferRecoveryCoordinator(access, recorder, policy); }
    RecoveryHarness() { this(TransferRecoveryPolicy.standard()); }
    static StorageSnapshot snap(StorageId id, int slot, long amount, Confidence confidence, long observedAt) {
        List<StorageEntry> entries = amount == 0 ? List.of() : List.of(new StorageEntry(new SlotRef(id, slot), STONE, amount,
                Unit.COUNT, 64, confidence, observedAt));
        return new StorageSnapshot(id, observedAt, 1L, Source.CONTAINER, confidence, entries, List.of());
    }
    static TransferRecoveryReadOutcome readSourceAt(long amount, long observedAt) { return TransferRecoveryReadOutcome.read(snap(SOURCE, 0, amount, Confidence.OBSERVED, observedAt), "reopen-s"); }
    static TransferRecoveryReadOutcome readDestAt(long amount, long observedAt) { return TransferRecoveryReadOutcome.read(snap(DEST, 0, amount, Confidence.OBSERVED, observedAt), "reopen-d"); }
    static TransferRecoveryReadOutcome openFailed() { return TransferRecoveryReadOutcome.failure(TransferRecoveryReadStatus.OPEN_FAILED, "RTS-INT-004", "reopen-failed", null, null); }
    static TransferPlan plan(String id, int steps, long amount) {
        List<TransferStep> list = new ArrayList<>();
        for (int i = 0; i < steps; i++) list.add(new TransferStep(i, new SlotRef(SOURCE, 0), new SlotRef(DEST, 0), STONE, amount, Unit.COUNT, false));
        return new TransferPlan(id, SRC_REF, DST_REF, TransferPolicy.exactDefault(), list, 0L);
    }
    static TransferRecoveryRecord record(String id, TransferPlan plan, long beforeSource, long beforeDest,
            List<TransferReceipt> receipts, Set<Integer> sent) {
        TransferRecoveryBaseline baseline = new TransferRecoveryBaseline(0L,
                snap(SOURCE, 0, beforeSource, Confidence.OBSERVED, 0L), snap(DEST, 0, beforeDest, Confidence.OBSERVED, 0L));
        return new TransferRecoveryRecord(id, plan, baseline, receipts, sent, 1L);
    }
    static TransferReceipt partialReceipt(TransferPlan plan, int step, long confirmed) {
        return new TransferReceipt(plan.planId() + "@" + step, step, STONE, plan.steps().get(step).amount(), confirmed, 0L,
                ReceiptState.PARTIAL, Map.of(), 1L);
    }
    static TransferRecoveryRecord partialRecord(String id) {
        TransferPlan p = plan(id, 1, 5); return record(id, p, 5, 0, List.of(partialReceipt(p, 0, 3)), Set.of(0));
    }
    static TransferRecoveryRecord sentNoReceipt(String id) { return record(id, plan(id, 1, 5), 5, 0, List.of(), Set.of(0)); }
    static TransferRecoveryRecord sameStorageRecord(String id) {
        TransferStep step = new TransferStep(0, new SlotRef(SAME, 0), new SlotRef(SAME, 1), STONE, 5, Unit.COUNT, false);
        TransferPlan p = new TransferPlan(id, SAME_REF, SAME_REF, TransferPolicy.exactDefault(), List.of(step), 0L);
        StorageSnapshot base = new StorageSnapshot(SAME, 0, 1L, Source.CONTAINER, Confidence.OBSERVED,
                List.of(new StorageEntry(new SlotRef(SAME, 0), STONE, 5, Unit.COUNT, 64, Confidence.OBSERVED, 0)), List.of());
        StorageSnapshot now = new StorageSnapshot(SAME, 10, 1L, Source.CONTAINER, Confidence.OBSERVED,
                List.of(new StorageEntry(new SlotRef(SAME, 1), STONE, 5, Unit.COUNT, 64, Confidence.OBSERVED, 10)), List.of());
        return new TransferRecoveryRecord(id, p, new TransferRecoveryBaseline(0, base, base), List.of(), Set.of(0), 1L);
    }
}

final class TransferRecoveryCoordinatorTest {
    private static final TransferRecoveryPolicy QUICK = new TransferRecoveryPolicy(256, 2L, 2);
    @Test void beginSameIntentIsIdempotentAndSecondActiveIntentIsRejectedUntilTerminal() {
        RecoveryHarness h = new RecoveryHarness(QUICK);
        TransferRecoveryRecord record = RecoveryHarness.partialRecord("same-active");
        TransferRecoveryHandle first = h.coordinator.begin(record, 1L);
        assertSame(first, h.coordinator.begin(record, 2L));
        assertThrows(IllegalStateException.class, () -> h.coordinator.begin(RecoveryHarness.sentNoReceipt("other"), 2L));
        h.source.add(RecoveryHarness.readSourceAt(5, 2));
        first.tick(2);
        first.cancel();
        TransferRecoveryHandle next = h.coordinator.begin(RecoveryHarness.sentNoReceipt("next"), 3L);
        assertNotSame(first, next); assertEquals(TransferRecoveryPhase.IDLE, next.phase());
    }
    @Test void cancelDuringReadOnlyReopenAbortsOnlyCurrentDestinationAndIsIdempotent() {
        RecoveryHarness h = new RecoveryHarness(QUICK);
        TransferRecoveryRecord record = RecoveryHarness.partialRecord("cancel-read");
        TransferRecoveryHandle handle = h.coordinator.begin(record, 1L);
        h.source.add(RecoveryHarness.readSourceAt(5, 1));
        assertNull(handle.tick(1)); assertEquals(TransferRecoveryPhase.READING_DEST, handle.phase()); assertEquals(List.of(RecoveryHarness.SRC_REF), h.reads);
        TransferRecoveryOutcome cancelled = handle.cancel();
        assertEquals(TransferRecoveryPhase.CANCELLED, cancelled.phase()); assertEquals(List.of(RecoveryHarness.DST_REF), h.aborts);
        assertEquals(cancelled, handle.cancel()); assertEquals(List.of(RecoveryHarness.DST_REF), h.aborts, "cancel is idempotent");
        assertEquals(1, h.reads.size(), "cancel does not issue another read");
        assertTrue(h.coordinator.begin(RecoveryHarness.sameStorageRecord("after-cancel"), 2L).phase() == TransferRecoveryPhase.IDLE);
    }
    @Test void sameTickAndTerminalTicksAreIdempotentAndDoNotRepeatReadsOrEvents() {
        RecoveryHarness h = new RecoveryHarness(QUICK); TransferRecoveryHandle handle = h.coordinator.begin(RecoveryHarness.partialRecord("idem"), 10L);
        h.source.add(RecoveryHarness.readSourceAt(2, 10)); h.dest.add(RecoveryHarness.readDestAt(3, 10));
        assertNull(handle.tick(10)); assertNull(handle.tick(10)); assertEquals(1, h.reads.size());
        assertNull(handle.tick(11)); assertEquals(TransferRecoveryPhase.RECONCILING, handle.phase()); assertEquals(2, h.reads.size());
        assertNull(handle.tick(11)); assertEquals(2, h.reads.size());
        TransferRecoveryOutcome done = handle.tick(12); assertEquals(TransferRecoveryPhase.DONE, done.phase()); assertEquals(2, h.reads.size());
        assertEquals(done, handle.tick(12)); assertEquals(done, handle.tick(11)); assertEquals(2, h.reads.size());
        assertEquals(0, h.events.size()); assertEquals(0, h.aborts.size());
    }
    @Test void dependencyThrowFailsClosedWithNoReportAndNoRetry() {
        RecoveryHarness h = new RecoveryHarness(QUICK); h.throwOnRead = true;
        TransferRecoveryHandle handle = h.coordinator.begin(RecoveryHarness.partialRecord("failure"), 1L);
        TransferRecoveryOutcome failed = handle.tick(1);
        assertEquals(TransferRecoveryPhase.FAILED, failed.phase()); assertNull(failed.report()); assertFalse(failed.needsAttention()); assertFalse(failed.newPlanAllowed());
        assertEquals(List.of("RTS-INT-004"), failed.diagnosticCodes()); assertEquals(1, h.reads.size());
        assertEquals(failed, handle.tick(2)); assertEquals(1, h.reads.size());
    }
    @Test void sameStorageUsesOneReadAndSharesSnapshotForBothEndpoints() {
        RecoveryHarness h = new RecoveryHarness(QUICK); TransferRecoveryHandle handle = h.coordinator.begin(RecoveryHarness.sameStorageRecord("same"), 1L);
        StorageSnapshot shared = RecoveryHarness.snap(RecoveryHarness.SAME, 1, 5, Confidence.OBSERVED, 1L);
        h.source.add(TransferRecoveryReadOutcome.read(shared, "same-session"));
        assertNull(handle.tick(1)); assertEquals(TransferRecoveryPhase.RECONCILING, handle.phase()); assertEquals(1, h.reads.size());
        TransferRecoveryOutcome outcome = handle.tick(2); assertEquals(TransferRecoveryPhase.DONE, outcome.phase());
        assertEquals(TransferRecoveryStatus.RECONCILED, outcome.report().status()); assertEquals(5, outcome.report().verdicts().get(0).confirmed());
        assertEquals(1, h.reads.size()); assertEquals(0, h.aborts.size());
    }
}
