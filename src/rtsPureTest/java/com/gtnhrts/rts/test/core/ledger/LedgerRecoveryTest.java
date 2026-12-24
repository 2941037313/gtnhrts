package com.gtnhrts.rts.test.core.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.core.ledger.LedgerCodes;
import com.gtnhrts.rts.core.ledger.LedgerRecords;
import com.gtnhrts.rts.core.ledger.ReservationLedgerImpl;
import com.gtnhrts.rts.test.core.ledger.testkit.FakeTaskLookup;
import com.gtnhrts.rts.test.core.ledger.testkit.FixedClock;
import com.gtnhrts.rts.test.core.ledger.testkit.InMemoryLedgerLog;
import com.gtnhrts.rts.test.core.ledger.testkit.LedgerFixtures;
import com.gtnhrts.rts.test.core.ledger.testkit.RecordingSink;
import java.util.UUID;
import java.util.List;
import org.junit.jupiter.api.Test;

final class LedgerRecoveryTest {

    private static final ItemKey IRON = LedgerFixtures.item("minecraft:iron_ingot", 0);
    private static final ItemKey COPPER = LedgerFixtures.item("minecraft:copper_ingot", 0);
    private static final StorageId CHEST = LedgerFixtures.storage("chest");
    private static final SlotRef SLOT0 = LedgerFixtures.slot("chest", 0);
    private static final SlotRef SLOT1 = LedgerFixtures.slot("chest", 1);
    private static final SlotRef SLOT2 = LedgerFixtures.slot("chest", 2);
    private static final StorageId OUT = LedgerFixtures.storage("out");

    @Test
    void replayRestoresLedgerAndRebuildDowngradesOnlyUnverifiedLoaded() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task1 = LedgerFixtures.task(1);
        TaskId task2 = LedgerFixtures.task(2);
        TaskId child = LedgerFixtures.task(3);
        FakeTaskLookup tasks = LedgerFixtures.tasks(scope, task1, task2, child)
                .link(task1, child);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink firstSink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null, firstSink,
                new FixedClock(100L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 20L, Confidence.CONFIRMED),
                LedgerFixtures.entry(SLOT1, COPPER, 5L, Confidence.CONFIRMED),
                LedgerFixtures.entry(SLOT2, IRON, 10L, Confidence.CONFIRMED)));

        Reservation loaded = ledger.reserve(LedgerFixtures.stock(task1, SLOT0, IRON, 10L), 1L);
        loaded = ledger.markLoaded(loaded.id(), 6L, 2L);
        Reservation lostReservation = ledger.reserve(LedgerFixtures.stock(task2, SLOT2, IRON, 4L), 2L);
        lostReservation = ledger.markLost(lostReservation.id(), 4L, "rts.x.y", 3L);
        Reservation confirmedOutput = ledger.reserve(new ReservationRequest(task2,
                ReservationKind.OUTPUT, MatchMode.EXACT,
                new ResourceAmount(COPPER, 5L, COPPER.unit()), null, false, 0L), 3L);
        confirmedOutput = ledger.confirm(confirmedOutput.id(), 5L, 4L);
        SupplyClaim claim = ledger.createClaim(task1, child, IRON, 8L, 5L);
        claim = ledger.deliverClaim(claim.claimId(), 3L, OUT, 6L);
        InstructionId inFlightId = InstructionId.of(UUID.fromString(
                "00000000-0000-0000-0000-000000000501"));
        ledger.noteInFlight(inFlightId, IRON, 5L, 7L);
        assertEquals(12L, ledger.available(IRON, MatchMode.EXACT, 7L));
        assertEquals(1, firstSink.count(LedgerCodes.LOST, LedgerCodes.KEY_LOST));
        int before = log.lineCount(scope);
        assertEquals(9, before);

        RecordingSink replaySink = new RecordingSink();
        ReservationLedgerImpl replayed = new ReservationLedgerImpl(scope, log, tasks, null,
                replaySink, new FixedClock(200L));
        Reservation restoredLoaded = replayed.findReservation(loaded.id()).orElseThrow();
        assertEquals(ReservationState.LOADED, restoredLoaded.state());
        assertEquals(6L, restoredLoaded.loadedAmount());
        assertEquals(ReservationState.LOST,
                replayed.findReservation(lostReservation.id()).orElseThrow().state());
        assertEquals(ReservationState.CONFIRMED,
                replayed.findReservation(confirmedOutput.id()).orElseThrow().state());
        SupplyClaim restoredClaim = replayed.findClaim(claim.claimId()).orElseThrow();
        assertEquals(ClaimState.AVAILABLE, restoredClaim.state());
        assertEquals(3L, restoredClaim.deliveredAmount());
        replayed.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 20L, Confidence.CONFIRMED),
                LedgerFixtures.entry(SLOT1, COPPER, 5L, Confidence.CONFIRMED),
                LedgerFixtures.entry(SLOT2, IRON, 10L, Confidence.CONFIRMED)));
        assertEquals(12L, replayed.available(IRON, MatchMode.EXACT, 8L));
        assertTrue(replaySink.events.isEmpty());

        replayed.rebuild(10L);
        Reservation downgraded = replayed.findReservation(loaded.id()).orElseThrow();
        assertEquals(ReservationState.RESERVED, downgraded.state());
        assertEquals(0L, downgraded.loadedAmount());
        assertEquals(10L, downgraded.remaining());
        assertEquals(10L, downgraded.updatedAtTick());
        assertEquals(ReservationState.LOST,
                replayed.findReservation(lostReservation.id()).orElseThrow().state());
        assertEquals(ReservationState.CONFIRMED,
                replayed.findReservation(confirmedOutput.id()).orElseThrow().state());
        assertEquals(ClaimState.AVAILABLE,
                replayed.findClaim(claim.claimId()).orElseThrow().state());
        assertEquals(before, log.lineCount(scope));
        assertEquals(1L, replaySink.count(LedgerCodes.PRESENT_MISMATCH,
                LedgerCodes.KEY_LOADED_DOWNGRADED));
        assertEquals(Severity.WARN, replaySink.events.get(0).severity());
        assertEquals(12L, replayed.available(IRON, MatchMode.EXACT, 10L));

        replayed.rebuild(11L);
        assertEquals(before, log.lineCount(scope));
        assertEquals(1, replaySink.events.size());
        Reservation reloaded = replayed.markLoaded(loaded.id(), 2L, 12L);
        assertEquals(ReservationState.LOADED, reloaded.state());
        assertEquals(2L, reloaded.loadedAmount());
        assertEquals(before + 1, log.lineCount(scope));
        assertEquals(12L, replayed.available(IRON, MatchMode.EXACT, 12L));
    }

    @Test
    void corruptUnknownOrIncompleteLedgerLinesFailClosedWithoutTruncation() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        InMemoryLedgerLog nonLedger = new InMemoryLedgerLog();
        nonLedger.append(scope, "{\"record\":\"other\",\"payload\":\"ignored\"}");
        RecordingSink ignoredSink = new RecordingSink();
        ReservationLedgerImpl ignored = new ReservationLedgerImpl(scope, nonLedger,
                LedgerFixtures.tasks(scope, task), null, ignoredSink, new FixedClock(1L));
        assertTrue(ignored.reservations(task).isEmpty());
        assertTrue(ignoredSink.events.isEmpty());
        assertEquals(1, nonLedger.lineCount(scope));

        String[] badLines = {
                "{not-json",
                "{\"record\":\"ledger\",\"v\":1,\"op\":\"BOGUS\",\"atTick\":1}",
                "{\"record\":\"ledger\",\"v\":1,\"op\":\"MARK_LOADED\",\"atTick\":1}"
        };
        for (String line : badLines) {
            InMemoryLedgerLog log = new InMemoryLedgerLog();
            log.append(scope, line);
            RecordingSink sink = new RecordingSink();
            ReservationDeniedException failure = assertThrows(ReservationDeniedException.class,
                    () -> new ReservationLedgerImpl(scope, log,
                            LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(1L)));
            assertEquals(LedgerCodes.INCONSISTENT, failure.errorCode());
            assertEquals(LedgerCodes.KEY_RECORD_UNREADABLE, failure.messageKey());
            assertEquals(1, log.lineCount(scope));
            assertEquals(1, log.appendAttempts);
            assertEquals(1L, sink.count(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_RECORD_UNREADABLE));
            assertEquals(Severity.ERROR, sink.events.get(0).severity());
        }
    }

    @Test
    void appendFailureLeavesMemoryUnchangedAndExpiryCanBeRetried() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task1 = LedgerFixtures.task(1);
        TaskId task2 = LedgerFixtures.task(2);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task1, task2), null, sink, new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED),
                LedgerFixtures.entry(SLOT1, IRON, 10L, Confidence.CONFIRMED)));
        log.failNextAppend = true;
        ReservationDeniedException failed = assertThrows(ReservationDeniedException.class,
                () -> ledger.reserve(LedgerFixtures.stock(task1, SLOT0, IRON, 5L), 1L));
        assertEquals(LedgerCodes.INCONSISTENT, failed.errorCode());
        assertEquals(LedgerCodes.KEY_PERSIST_FAILED, failed.messageKey());
        assertTrue(ledger.reservations(task1).isEmpty());
        assertEquals(20L, ledger.available(IRON, MatchMode.EXACT, 1L));
        assertEquals(0, log.lineCount(scope));
        assertEquals(1, log.appendAttempts);
        assertEquals(1L, sink.count(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_PERSIST_FAILED));
        assertEquals(Severity.ERROR, sink.events.get(0).severity());

        Reservation retried = ledger.reserve(LedgerFixtures.stock(task1, SLOT0, IRON, 5L), 1L);
        assertEquals(ReservationState.RESERVED, retried.state());
        assertEquals(1, log.lineCount(scope));
        assertEquals(15L, ledger.available(IRON, MatchMode.EXACT, 1L));

        Reservation expiring = ledger.reserve(new ReservationRequest(task2,
                ReservationKind.STOCK, MatchMode.EXACT,
                new ResourceAmount(IRON, 5L, IRON.unit()), SLOT1, false, 3L), 1L);
        assertEquals(2, log.lineCount(scope));
        log.failNextAppend = true;
        ReservationDeniedException expireFailure = assertThrows(ReservationDeniedException.class,
                () -> ledger.available(IRON, MatchMode.EXACT, 4L));
        assertEquals(LedgerCodes.KEY_PERSIST_FAILED, expireFailure.messageKey());
        assertEquals(ReservationState.RESERVED,
                ledger.findReservation(expiring.id()).orElseThrow().state());
        assertEquals(0L, ledger.findReservation(expiring.id()).orElseThrow().releasedAmount());
        assertEquals(2, log.lineCount(scope));

        assertEquals(15L, ledger.available(IRON, MatchMode.EXACT, 4L));
        Reservation expired = ledger.findReservation(expiring.id()).orElseThrow();
        assertEquals(ReservationState.RELEASED, expired.state());
        assertEquals(5L, expired.releasedAmount());
        assertEquals(4L, expired.updatedAtTick());
        assertEquals(3, log.lineCount(scope));
        assertEquals(1L, sink.count(LedgerCodes.EXPIRED, LedgerCodes.KEY_EXPIRED));
        assertEquals(2L, sink.count(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_PERSIST_FAILED));
    }

    @Test
    void negativeAvailabilityMarksInconsistentUntilSuccessfulRebuild() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        Reservation reservation = ledger.reserve(LedgerFixtures.stock(task, SLOT0, IRON, 10L), 1L);
        ledger.observe(LedgerFixtures.snapshot(CHEST, 2L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 5L, Confidence.CONFIRMED)));
        assertCode(LedgerCodes.INCONSISTENT,
                () -> ledger.available(IRON, MatchMode.EXACT, 2L));
        assertCode(LedgerCodes.INCONSISTENT, () -> ledger.markLoaded(reservation.id(), 1L, 2L));
        assertEquals(1, log.lineCount(scope));

        ledger.observe(LedgerFixtures.snapshot(CHEST, 3L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 12L, Confidence.CONFIRMED)));
        assertCode(LedgerCodes.INCONSISTENT,
                () -> ledger.available(IRON, MatchMode.EXACT, 3L));
        ledger.rebuild(3L);
        assertEquals(2L, ledger.available(IRON, MatchMode.EXACT, 3L));
        assertEquals(1, log.lineCount(scope));
        assertEquals(0L, sink.count(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_INCONSISTENT));
        Reservation reloaded = ledger.markLoaded(reservation.id(), 1L, 4L);
        assertEquals(ReservationState.LOADED, reloaded.state());
        assertEquals(2, log.lineCount(scope));
    }

    @Test
    void rebuildKeepsInconsistencyFlagWhenStillNegativeOrOverflowing() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        ledger.reserve(LedgerFixtures.stock(task, SLOT0, IRON, 10L), 1L);
        ledger.observe(LedgerFixtures.snapshot(CHEST, 2L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 5L, Confidence.CONFIRMED)));
        assertCode(LedgerCodes.INCONSISTENT,
                () -> ledger.available(IRON, MatchMode.EXACT, 2L));
        ledger.rebuild(3L);
        assertCode(LedgerCodes.INCONSISTENT,
                () -> ledger.available(IRON, MatchMode.EXACT, 3L));
        assertEquals(1, log.lineCount(scope));
        assertEquals(1L, sink.count(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_INCONSISTENT));
        assertEquals(Severity.ERROR,
                sink.events.get(sink.events.size() - 1).severity());

        ledger.observe(LedgerFixtures.snapshot(CHEST, 3L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, Long.MAX_VALUE, Confidence.CONFIRMED),
                LedgerFixtures.entry(SLOT1, IRON, 1L, Confidence.CONFIRMED)));
        ledger.rebuild(4L);
        assertCode(LedgerCodes.INCONSISTENT,
                () -> ledger.available(IRON, MatchMode.EXACT, 4L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 4L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        ledger.rebuild(5L);
        assertEquals(0L, ledger.available(IRON, MatchMode.EXACT, 5L));
        assertEquals(1, log.lineCount(scope));
    }

    @Test
    void multiChangeTransactionIsOneAtomicBatchAppend() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task1 = LedgerFixtures.task(1);
        TaskId task2 = LedgerFixtures.task(2);
        FakeTaskLookup tasks = LedgerFixtures.tasks(scope, task1, task2);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null, sink,
                new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED),
                LedgerFixtures.entry(SLOT1, IRON, 10L, Confidence.CONFIRMED)));
        Reservation expiring = ledger.reserve(new ReservationRequest(task1,
                ReservationKind.STOCK, MatchMode.EXACT,
                new ResourceAmount(IRON, 5L, IRON.unit()), SLOT0, false, 3L), 1L);
        assertEquals(1, log.lineCount(scope));

        log.failNextAppend = true;
        ReservationDeniedException failure = assertThrows(ReservationDeniedException.class,
                () -> ledger.reserve(LedgerFixtures.stock(task2, SLOT1, IRON, 5L), 4L));
        assertEquals(LedgerCodes.INCONSISTENT, failure.errorCode());
        assertEquals(LedgerCodes.KEY_PERSIST_FAILED, failure.messageKey());
        assertEquals(1, log.lineCount(scope));
        assertEquals(2, log.appendAttempts);
        assertEquals(ReservationState.RESERVED,
                ledger.findReservation(expiring.id()).orElseThrow().state());
        assertEquals(5L, ledger.findReservation(expiring.id()).orElseThrow().remaining());
        assertTrue(ledger.reservations(task2).isEmpty());
        assertEquals(1L, sink.count(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_PERSIST_FAILED));

        Reservation replacement = ledger.reserve(
                LedgerFixtures.stock(task2, SLOT1, IRON, 5L), 4L);
        assertEquals(2, log.lineCount(scope));
        assertEquals(3, log.appendAttempts);
        Reservation expired = ledger.findReservation(expiring.id()).orElseThrow();
        assertEquals(ReservationState.RELEASED, expired.state());
        assertEquals(5L, expired.releasedAmount());
        assertEquals(0L, expired.remaining());
        assertEquals(4L, expired.updatedAtTick());
        String batchLine = log.lines().get(1);
        assertTrue(batchLine.contains("\"op\":\"BATCH\""));
        assertTrue(batchLine.contains("\"op\":\"EXPIRE\""));
        assertTrue(batchLine.contains("\"op\":\"RESERVE\""));

        RecordingSink replaySink = new RecordingSink();
        ReservationLedgerImpl replayed = new ReservationLedgerImpl(scope, log, tasks, null,
                replaySink, new FixedClock(2L));
        assertEquals(ReservationState.RELEASED,
                replayed.findReservation(expiring.id()).orElseThrow().state());
        assertEquals(ReservationState.RESERVED,
                replayed.findReservation(replacement.id()).orElseThrow().state());
        assertEquals(2, log.lineCount(scope));
        assertTrue(replaySink.events.isEmpty());
    }

    @Test
    void rebuildExpiresAndSweepsWithoutAppendingLogs() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId owner = LedgerFixtures.task(1);
        TaskId parent = LedgerFixtures.task(2);
        TaskId child = LedgerFixtures.task(3);
        FakeTaskLookup tasks = LedgerFixtures.tasks(scope, owner, parent, child)
                .link(parent, child);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null, sink,
                new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        Reservation expiring = ledger.reserve(new ReservationRequest(owner,
                ReservationKind.STOCK, MatchMode.EXACT,
                new ResourceAmount(IRON, 5L, IRON.unit()), SLOT0, false, 3L), 1L);
        SupplyClaim pending = ledger.createClaim(parent, child, IRON, 4L, 1L);
        assertEquals(2, log.lineCount(scope));
        tasks.setState(child, TaskState.FAILED);

        ledger.rebuild(4L);
        Reservation expired = ledger.findReservation(expiring.id()).orElseThrow();
        assertEquals(ReservationState.RELEASED, expired.state());
        assertEquals(5L, expired.releasedAmount());
        assertEquals(4L, expired.updatedAtTick());
        assertEquals(ClaimState.RELEASED,
                ledger.findClaim(pending.claimId()).orElseThrow().state());
        assertEquals(2, log.lineCount(scope));
        assertEquals(2, log.appendAttempts);
        assertEquals(1L, sink.count(LedgerCodes.EXPIRED, LedgerCodes.KEY_EXPIRED));
        assertEquals(1L, sink.count(LedgerCodes.CLAIM_INVALID, LedgerCodes.KEY_CLAIM_RELEASED));
        assertEquals(10L, ledger.available(IRON, MatchMode.EXACT, 4L));
        assertEquals(2, log.lineCount(scope));
    }

    @Test
    void rebuildBeforeAnyObservationKeepsStockUnknownAndDoesNotSetInconsistent() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        ReservationLedgerImpl origin = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task), null, new RecordingSink(),
                new FixedClock(1L));
        origin.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        origin.reserve(LedgerFixtures.stock(task, SLOT0, IRON, 5L), 1L);
        assertEquals(1, log.lineCount(scope));

        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl recovered = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(2L));
        recovered.rebuild(2L);
        assertEquals(1, log.lineCount(scope));
        assertEquals(1, log.appendAttempts);
        assertTrue(sink.events.isEmpty());
        assertCode(LedgerCodes.NO_OBSERVATION,
                () -> recovered.available(IRON, MatchMode.EXACT, 2L));
        recovered.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        assertEquals(5L, recovered.available(IRON, MatchMode.EXACT, 2L));
        recovered.rebuild(3L);
        assertEquals(1, log.lineCount(scope));
        assertTrue(sink.events.isEmpty());
    }

    @Test
    void replayRejectsIllegalReservationTransitionsAndInitialShapes() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        ReservationId id = new ReservationId(UUID.fromString(
                "00000000-0000-0000-0000-000000000777"));
        Reservation initial = new Reservation(id, task, ReservationKind.STOCK, IRON, 10L, 0L, 0L,
                0L, 0L, ReservationState.RESERVED, SLOT0, 1L, 0L);
        String reserve = LedgerRecords.encodeReservation(LedgerRecords.RESERVE, initial, false);
        String loaded = LedgerRecords.encodeReservation(LedgerRecords.MARK_LOADED,
                new Reservation(id, task, ReservationKind.STOCK, IRON, 10L, 6L, 0L, 0L, 0L,
                        ReservationState.LOADED, SLOT0, 2L, 0L), false);
        String forgedLoaded = LedgerRecords.encodeReservation(LedgerRecords.MARK_LOADED,
                new Reservation(id, task, ReservationKind.STOCK, IRON, 10L, 0L, 5L, 0L, 0L,
                        ReservationState.RESERVED, SLOT0, 2L, 0L), false);
        String forgedConfirm = LedgerRecords.encodeReservation(LedgerRecords.CONFIRM,
                new Reservation(id, task, ReservationKind.STOCK, IRON, 10L, 6L, 4L, 0L, 0L,
                        ReservationState.LOADED, SLOT0, 3L, 0L), false);
        Reservation ttlInitial = new Reservation(id, task, ReservationKind.STOCK, IRON, 10L,
                0L, 0L, 0L, 0L, ReservationState.RESERVED, SLOT0, 1L, 3L);
        String ttlReserve = LedgerRecords.encodeReservation(
                LedgerRecords.RESERVE, ttlInitial, false);
        String forgedExpire = LedgerRecords.encodeReservation(LedgerRecords.EXPIRE,
                new Reservation(id, task, ReservationKind.STOCK, IRON, 10L, 0L, 0L, 5L, 0L,
                        ReservationState.RESERVED, SLOT0, 3L, 3L), false);
        Reservation supplyWithSlot = new Reservation(id, task, ReservationKind.SUPPLY, IRON, 10L,
                0L, 0L, 0L, 0L, ReservationState.RESERVED, SLOT0, 1L, 0L);
        String illegalSupply = LedgerRecords.encodeReservation(
                LedgerRecords.RESERVE, supplyWithSlot, false);
        FluidKey water = LedgerFixtures.fluid("water");
        Reservation fractionalWhole = new Reservation(id, task, ReservationKind.STOCK, water,
                1_500L, 0L, 0L, 0L, 0L, ReservationState.RESERVED, SLOT0, 1L, 0L);
        String illegalWhole = LedgerRecords.encodeReservation(
                LedgerRecords.RESERVE, fractionalWhole, true);

        List<List<String>> badLogs = List.of(
                List.of(reserve, forgedLoaded),
                List.of(reserve, loaded, forgedConfirm),
                List.of(ttlReserve, forgedExpire),
                List.of(illegalSupply),
                List.of(illegalWhole));
        for (List<String> lines : badLogs) {
            InMemoryLedgerLog log = new InMemoryLedgerLog();
            for (String line : lines) {
                log.append(scope, line);
            }
            RecordingSink sink = new RecordingSink();
            ReservationDeniedException failure = assertThrows(ReservationDeniedException.class,
                    () -> new ReservationLedgerImpl(scope, log,
                            LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(1L)));
            assertEquals(LedgerCodes.INCONSISTENT, failure.errorCode());
            assertEquals(LedgerCodes.KEY_RECORD_UNREADABLE, failure.messageKey());
            assertEquals(lines.size(), log.lineCount(scope));
            assertEquals(1L, sink.count(LedgerCodes.INCONSISTENT,
                    LedgerCodes.KEY_RECORD_UNREADABLE));
        }
    }

    @Test
    void replayRestoresEveryClaimTransition() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId parent = LedgerFixtures.task(1);
        TaskId child = LedgerFixtures.task(2);
        FakeTaskLookup tasks = LedgerFixtures.tasks(scope, parent, child).link(parent, child);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null,
                new RecordingSink(), new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        SupplyClaim partial = ledger.createClaim(parent, child, IRON, 4L, 1L);
        ledger.deliverClaim(partial.claimId(), 4L, OUT, 2L);
        ledger.consumeClaim(partial.claimId(), 2L, 3L);
        SupplyClaim released = ledger.createClaim(parent, child, IRON, 3L, 4L);
        ledger.deliverClaim(released.claimId(), 1L, OUT, 5L);
        ledger.releaseClaim(released.claimId(), 3L, "rts.x.y", 6L);
        SupplyClaim lost = ledger.createClaim(parent, child, IRON, 3L, 7L);
        ledger.deliverClaim(lost.claimId(), 2L, OUT, 8L);
        ledger.loseClaim(lost.claimId(), 3L, "rts.x.y", 9L);
        SupplyClaim consumed = ledger.createClaim(parent, child, IRON, 2L, 10L);
        ledger.deliverClaim(consumed.claimId(), 2L, OUT, 11L);
        ledger.consumeClaim(consumed.claimId(), 2L, 12L);
        assertEquals(12, log.lineCount(scope));

        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl replayed = new ReservationLedgerImpl(scope, log, tasks, null, sink,
                new FixedClock(2L));
        SupplyClaim a = replayed.findClaim(partial.claimId()).orElseThrow();
        assertEquals(ClaimState.AVAILABLE, a.state());
        assertEquals(2L, a.deliveredAmount());
        assertEquals(2L, a.consumedAmount());
        SupplyClaim b = replayed.findClaim(released.claimId()).orElseThrow();
        assertEquals(ClaimState.RELEASED, b.state());
        assertEquals(1L, b.deliveredAmount());
        assertEquals(0L, b.consumedAmount());
        SupplyClaim c = replayed.findClaim(lost.claimId()).orElseThrow();
        assertEquals(ClaimState.LOST, c.state());
        assertEquals(2L, c.deliveredAmount());
        SupplyClaim d = replayed.findClaim(consumed.claimId()).orElseThrow();
        assertEquals(ClaimState.CONSUMED, d.state());
        assertEquals(0L, d.deliveredAmount());
        assertEquals(2L, d.consumedAmount());
        replayed.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        assertEquals(8L, replayed.available(IRON, MatchMode.EXACT, 12L));
        assertEquals(12, log.lineCount(scope));
        assertTrue(sink.events.isEmpty());
    }

    @Test
    void diagnosticSinkFailureNeverBlocksPersistedMutation() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        sink.throwOnEmit = true;
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(CHEST, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(SLOT0, IRON, 10L, Confidence.CONFIRMED)));
        Reservation reservation = ledger.reserve(LedgerFixtures.stock(task, SLOT0, IRON, 5L), 1L);
        Reservation lostPart = ledger.markLost(reservation.id(), 1L, "rts.x.y", 2L);
        assertEquals(ReservationState.RESERVED, lostPart.state());
        assertEquals(4L, lostPart.remaining());
        assertEquals(1L, lostPart.lostAmount());
        assertEquals(2, log.lineCount(scope));
        assertCode(LedgerCodes.NOT_FOUND, () -> ledger.reserve(
                LedgerFixtures.stock(LedgerFixtures.task(99), SLOT0, IRON, 1L), 3L));
        assertEquals(2, log.lineCount(scope));
    }

    private static void assertCode(String code, org.junit.jupiter.api.function.Executable call) {
        ReservationDeniedException failure = assertThrows(ReservationDeniedException.class, call);
        assertEquals(code, failure.errorCode());
    }
}
