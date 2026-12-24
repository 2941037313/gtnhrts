package com.gtnhrts.rts.test.core.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.core.ledger.LedgerCodes;
import com.gtnhrts.rts.core.ledger.ReservationLedgerImpl;
import com.gtnhrts.rts.test.core.ledger.testkit.FakeTaskLookup;
import com.gtnhrts.rts.test.core.ledger.testkit.FixedClock;
import com.gtnhrts.rts.test.core.ledger.testkit.InMemoryLedgerLog;
import com.gtnhrts.rts.test.core.ledger.testkit.LedgerFixtures;
import com.gtnhrts.rts.test.core.ledger.testkit.RecordingSink;
import java.util.List;
import org.junit.jupiter.api.Test;

final class SupplyClaimTest {

    private static final ItemKey IRON = LedgerFixtures.item("minecraft:iron_ingot", 0);
    private static final StorageId CHEST = LedgerFixtures.storage("chest");
    private static final SlotRef SLOT = LedgerFixtures.slot("chest", 0);
    private static final StorageId OUT = LedgerFixtures.storage("delivery-out");

    @Test
    void pendingClaimIsNotStockAndDeliveredHoldMovesWithConsumeReleaseAndLose() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId parent = LedgerFixtures.task(1);
        TaskId child = LedgerFixtures.task(2);
        FakeTaskLookup tasks = LedgerFixtures.tasks(scope, parent, child).link(parent, child);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null, sink,
                new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT, IRON, 40L, Confidence.CONFIRMED)));

        SupplyClaim pending = ledger.createClaim(parent, child, IRON, 10L, 1L);
        assertEquals(ClaimState.PENDING, pending.state());
        assertEquals(0L, pending.deliveredAmount());
        assertEquals(0L, pending.consumedAmount());
        assertEquals(40L, ledger.available(IRON, MatchMode.EXACT, 1L));
        assertTrue(ledger.reservations(parent).isEmpty());
        assertTrue(ledger.findReservation(pending.claimId()).isEmpty());
        assertEquals(List.of(pending), ledger.claimsOfParent(parent));
        assertEquals(pending, ledger.findClaim(pending.claimId()).orElseThrow());
        assertEquals(1, log.lineCount(scope));

        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.consumeClaim(pending.claimId(), 1L, 2L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.deliverClaim(pending.claimId(), 11L, OUT, 2L));
        assertEquals(1, log.lineCount(scope));

        SupplyClaim available = ledger.deliverClaim(pending.claimId(), 4L, OUT, 2L);
        assertEquals(ClaimState.AVAILABLE, available.state());
        assertEquals(4L, available.deliveredAmount());
        assertEquals(OUT, available.deliveryStorage());
        assertEquals(36L, ledger.available(IRON, MatchMode.EXACT, 2L));
        assertTrue(ledger.reservations(parent).isEmpty());
        assertTrue(ledger.findReservation(pending.claimId()).isEmpty());
        assertEquals(2, log.lineCount(scope));

        SupplyClaim more = ledger.deliverClaim(pending.claimId(), 2L, OUT, 3L);
        assertEquals(6L, more.deliveredAmount());
        assertEquals(34L, ledger.available(IRON, MatchMode.EXACT, 3L));
        SupplyClaim consumedPart = ledger.consumeClaim(pending.claimId(), 3L, 4L);
        assertEquals(ClaimState.AVAILABLE, consumedPart.state());
        assertEquals(3L, consumedPart.deliveredAmount());
        assertEquals(3L, consumedPart.consumedAmount());
        assertEquals(37L, ledger.available(IRON, MatchMode.EXACT, 4L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.consumeClaim(pending.claimId(), 4L, 5L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.releaseClaim(pending.claimId(), 3L, "rts.core.ledger.test.close", 5L));
        int countBefore = log.lineCount(scope);
        SupplyClaim released = ledger.releaseClaim(pending.claimId(), 7L,
                "rts.core.ledger.test.close", 5L);
        assertEquals(ClaimState.RELEASED, released.state());
        assertEquals(3L, released.deliveredAmount());
        assertEquals(3L, released.consumedAmount());
        assertEquals(40L, ledger.available(IRON, MatchMode.EXACT, 5L));
        assertEquals(countBefore + 1, log.lineCount(scope));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.releaseClaim(pending.claimId(), 7L, "rts.x.y", 6L));
        assertEquals(1, sink.count(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_CLAIM_RELEASED));

        SupplyClaim full = ledger.createClaim(parent, child, IRON, 5L, 7L);
        ledger.deliverClaim(full.claimId(), 5L, OUT, 8L);
        assertEquals(35L, ledger.available(IRON, MatchMode.EXACT, 8L));
        SupplyClaim halfConsumed = ledger.consumeClaim(full.claimId(), 2L, 9L);
        assertEquals(3L, halfConsumed.deliveredAmount());
        assertEquals(2L, halfConsumed.consumedAmount());
        assertEquals(37L, ledger.available(IRON, MatchMode.EXACT, 9L));
        SupplyClaim consumed = ledger.consumeClaim(full.claimId(), 3L, 10L);
        assertEquals(ClaimState.CONSUMED, consumed.state());
        assertEquals(0L, consumed.deliveredAmount());
        assertEquals(5L, consumed.consumedAmount());
        assertEquals(40L, ledger.available(IRON, MatchMode.EXACT, 10L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.consumeClaim(full.claimId(), 1L, 11L));

        SupplyClaim lostClaim = ledger.createClaim(parent, child, IRON, 4L, 12L);
        ledger.deliverClaim(lostClaim.claimId(), 4L, OUT, 13L);
        assertEquals(36L, ledger.available(IRON, MatchMode.EXACT, 13L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.loseClaim(lostClaim.claimId(), 3L, "rts.x.y", 14L));
        SupplyClaim lost = ledger.loseClaim(lostClaim.claimId(), 4L, "rts.x.y", 14L);
        assertEquals(ClaimState.LOST, lost.state());
        assertEquals(40L, ledger.available(IRON, MatchMode.EXACT, 14L));
        assertEquals(1, sink.count(LedgerCodes.LOST, LedgerCodes.KEY_CLAIM_LOST));
        assertEquals(3, ledger.claimsOfParent(parent).size());
    }

    @Test
    void illegalClaimRelationsScopesAndArgumentsAreRejected() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId parent = LedgerFixtures.task(1);
        TaskId child = LedgerFixtures.task(2);
        TaskId stranger = LedgerFixtures.task(3);
        TaskId doneParent = LedgerFixtures.task(4);
        TaskId doneChild = LedgerFixtures.task(5);
        TaskId failedChild = LedgerFixtures.task(6);
        TaskId cancelledChild = LedgerFixtures.task(7);
        TaskId foreign = LedgerFixtures.task(8);
        FakeTaskLookup tasks = new FakeTaskLookup()
                .add(parent, scope, TaskState.RUNNING)
                .add(child, scope, TaskState.RUNNING)
                .add(stranger, scope, TaskState.RUNNING)
                .add(doneParent, scope, TaskState.COMPLETED)
                .add(doneChild, scope, TaskState.RUNNING)
                .add(failedChild, scope, TaskState.FAILED)
                .add(cancelledChild, scope, TaskState.CANCELLED)
                .add(foreign, ScopeId.solo("other-save"), TaskState.RUNNING)
                .link(parent, child)
                .link(doneParent, doneChild)
                .link(parent, failedChild)
                .link(parent, cancelledChild);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink taskSink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null,
                taskSink, new FixedClock(1L));

        assertCode(LedgerCodes.NOT_FOUND,
                () -> ledger.createClaim(parent, LedgerFixtures.task(99), IRON, 1L, 1L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.createClaim(parent, stranger, IRON, 1L, 1L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.createClaim(parent, foreign, IRON, 1L, 1L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.createClaim(doneParent, doneChild, IRON, 1L, 1L));
        assertCode(LedgerCodes.NOT_FOUND,
                () -> ledger.createClaim(parent, LedgerFixtures.task(99), IRON, 1L, 1L));
        FakeTaskLookup failing = new FakeTaskLookup()
                .add(parent, scope, TaskState.RUNNING)
                .add(child, scope, TaskState.RUNNING)
                .link(parent, child);
        failing.throwOnExists = true;
        RecordingSink failingSink = new RecordingSink();
        ReservationLedgerImpl failingLedger = new ReservationLedgerImpl(scope,
                new InMemoryLedgerLog(), failing, null, failingSink, new FixedClock(1L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> failingLedger.createClaim(parent, child, IRON, 1L, 1L));
        assertTrue(failingSink.count(LedgerCodes.CLAIM_INVALID,
                LedgerCodes.KEY_INCONSISTENT) >= 1L);
        assertTrue(taskSink.count(LedgerCodes.NOT_FOUND, LedgerCodes.KEY_INCONSISTENT) >= 2L);
        failing.throwOnExists = false;
        failing.throwOnScope = true;
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> failingLedger.createClaim(parent, child, IRON, 1L, 1L));
        failing.throwOnScope = false;
        failing.throwOnDirect = true;
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> failingLedger.createClaim(parent, child, IRON, 1L, 1L));
        failing.throwOnDirect = false;
        failing.throwOnState = true;
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> failingLedger.createClaim(parent, child, IRON, 1L, 1L));
        assertEquals(4L, failingSink.count(LedgerCodes.CLAIM_INVALID,
                LedgerCodes.KEY_INCONSISTENT));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.createClaim(parent, failedChild, IRON, 1L, 1L));
        assertCode(LedgerCodes.CLAIM_INVALID,
                () -> ledger.createClaim(parent, cancelledChild, IRON, 1L, 1L));
        assertCode(LedgerCodes.INVALID,
                () -> ledger.createClaim(parent, child, IRON, 0L, 1L));
        assertCode(LedgerCodes.INVALID,
                () -> ledger.createClaim(parent, child, IRON, -1L, 1L));
        assertThrows(NullPointerException.class,
                () -> ledger.createClaim(null, child, IRON, 1L, 1L));
        assertThrows(NullPointerException.class,
                () -> ledger.createClaim(parent, child, null, 1L, 1L));
        assertThrows(NullPointerException.class,
                () -> ledger.deliverClaim(null, 1L, OUT, 1L));
        assertThrows(NullPointerException.class,
                () -> ledger.consumeClaim(null, 1L, 1L));
        assertEquals(0, log.lineCount(scope));
    }

    @Test
    void cleanupReleasesOnlyUnsettledClaimsOnTerminalParentOrStoppedChild() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId parent1 = LedgerFixtures.task(1);
        TaskId child1 = LedgerFixtures.task(2);
        TaskId parent2 = LedgerFixtures.task(3);
        TaskId child2 = LedgerFixtures.task(4);
        TaskId parent3 = LedgerFixtures.task(5);
        TaskId child3 = LedgerFixtures.task(6);
        TaskId parent4 = LedgerFixtures.task(7);
        TaskId child4 = LedgerFixtures.task(8);
        TaskId parent5 = LedgerFixtures.task(9);
        TaskId child5 = LedgerFixtures.task(10);
        FakeTaskLookup tasks = LedgerFixtures.tasks(scope, parent1, child1, parent2, child2,
                parent3, child3, parent4, child4, parent5, child5)
                .link(parent1, child1).link(parent2, child2).link(parent3, child3)
                .link(parent4, child4).link(parent5, child5);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null, sink,
                new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT, IRON, 40L, Confidence.CONFIRMED)));

        SupplyClaim failedChildClaim = ledger.createClaim(parent1, child1, IRON, 8L, 1L);
        ledger.deliverClaim(failedChildClaim.claimId(), 3L, OUT, 2L);
        SupplyClaim pendingTerminalParent = ledger.createClaim(parent2, child2, IRON, 4L, 2L);
        SupplyClaim activeClaim = ledger.createClaim(parent4, child4, IRON, 6L, 2L);
        ledger.deliverClaim(activeClaim.claimId(), 6L, OUT, 3L);
        assertEquals(31L, ledger.available(IRON, MatchMode.EXACT, 3L));
        SupplyClaim consumedBeforeFailure = ledger.createClaim(parent5, child5, IRON, 2L, 3L);
        ledger.deliverClaim(consumedBeforeFailure.claimId(), 2L, OUT, 4L);
        ledger.consumeClaim(consumedBeforeFailure.claimId(), 2L, 5L);
        assertEquals(31L, ledger.available(IRON, MatchMode.EXACT, 5L));
        int logBeforeSweep = log.lineCount(scope);

        tasks.setState(child1, TaskState.FAILED);
        tasks.setState(parent2, TaskState.COMPLETED);
        tasks.setState(child5, TaskState.FAILED);
        assertEquals(34L, ledger.available(IRON, MatchMode.EXACT, 6L));
        SupplyClaim releasedA = ledger.findClaim(failedChildClaim.claimId()).orElseThrow();
        SupplyClaim releasedB = ledger.findClaim(pendingTerminalParent.claimId()).orElseThrow();
        assertEquals(ClaimState.RELEASED, releasedA.state());
        assertEquals(ClaimState.RELEASED, releasedB.state());
        assertEquals(3L, releasedA.deliveredAmount());
        assertEquals(0L, releasedB.deliveredAmount());
        assertEquals(ClaimState.AVAILABLE, ledger.findClaim(activeClaim.claimId()).orElseThrow()
                .state());
        assertEquals(ClaimState.CONSUMED,
                ledger.findClaim(consumedBeforeFailure.claimId()).orElseThrow().state());
        assertEquals(logBeforeSweep + 1, log.lineCount(scope));
        String batchLine = log.lines().get(log.lines().size() - 1);
        assertTrue(batchLine.contains("\"op\":\"BATCH\""));
        assertTrue(batchLine.contains(failedChildClaim.claimId().canonical()));
        assertTrue(batchLine.contains(pendingTerminalParent.claimId().canonical()));
        assertEquals(2L, sink.count(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_CLAIM_RELEASED));
        int afterSweep = log.lineCount(scope);
        int notices = sink.events.size();
        assertEquals(34L, ledger.available(IRON, MatchMode.EXACT, 7L));
        assertEquals(afterSweep, log.lineCount(scope));
        assertEquals(notices, sink.events.size());

        SupplyClaim cancelledParentClaim = ledger.createClaim(parent3, child3, IRON, 5L, 8L);
        assertEquals(ClaimState.PENDING, cancelledParentClaim.state());
        tasks.setState(parent3, TaskState.CANCELLED);
        assertEquals(34L, ledger.available(IRON, MatchMode.EXACT, 9L));
        assertEquals(ClaimState.RELEASED,
                ledger.findClaim(cancelledParentClaim.claimId()).orElseThrow().state());
        assertEquals(3L, sink.count(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_CLAIM_RELEASED));
    }

    private static void assertCode(String code, org.junit.jupiter.api.function.Executable call) {
        ReservationDeniedException failure = assertThrows(ReservationDeniedException.class, call);
        assertEquals(code, failure.errorCode());
    }
}
