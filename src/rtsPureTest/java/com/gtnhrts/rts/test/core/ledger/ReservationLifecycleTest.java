package com.gtnhrts.rts.test.core.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.resource.FluidKey;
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
import org.junit.jupiter.api.Test;

final class ReservationLifecycleTest {

    @Test
    void reserveConfirmPartialReleaseConservesRemainingBalance() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task1 = LedgerFixtures.task(1);
        TaskId task2 = LedgerFixtures.task(2);
        FakeTaskLookup tasks = LedgerFixtures.tasks(scope, task1, task2);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null, sink,
                new FixedClock(1_000L));
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        ItemKey copper = LedgerFixtures.item("minecraft:copper_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot0 = LedgerFixtures.slot("chest", 0);
        SlotRef slot1 = LedgerFixtures.slot("chest", 1);
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 20L, Confidence.CONFIRMED),
                LedgerFixtures.entry(slot1, copper, 10L, Confidence.CONFIRMED)));
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 1L));

        Reservation reservation = ledger.reserve(
                LedgerFixtures.stock(task1, slot0, iron, 10L), 10L);
        assertEquals(ReservationState.RESERVED, reservation.state());
        assertEquals(10L, reservation.remaining());
        assertEquals(0L, reservation.loadedAmount());
        assertEquals(0L, reservation.confirmedAmount());
        assertEquals(0L, reservation.expiresAtTick());
        assertEquals(1, log.lineCount(scope));
        assertEquals(10L, ledger.available(iron, MatchMode.EXACT, 10L));

        ReservationDeniedException insufficient = assertThrows(ReservationDeniedException.class,
                () -> ledger.reserve(new ReservationRequest(task2, ReservationKind.OUTPUT,
                        MatchMode.EXACT, new com.gtnhrts.rts.api.resource.ResourceAmount(iron, 11L,
                                iron.unit()), null, false, 0L), 10L));
        assertEquals(LedgerCodes.INSUFFICIENT, insufficient.errorCode());
        assertEquals(1, log.lineCount(scope));
        assertTrue(ledger.reservations(task2).isEmpty());

        Reservation partial = ledger.confirm(reservation.id(), 6L, 11L);
        assertEquals(ReservationState.RESERVED, partial.state());
        assertEquals(4L, partial.remaining());
        assertEquals(6L, partial.confirmedAmount());
        assertEquals(0L, partial.loadedAmount());
        assertEquals(11L, partial.updatedAtTick());
        assertEquals(16L, ledger.available(iron, MatchMode.EXACT, 11L));
        assertEquals(1, ledger.reservations(task1).size());
        assertEquals(partial, ledger.findReservation(reservation.id()).orElseThrow());
        assertEquals(2, log.lineCount(scope));

        ReservationDeniedException tooMuchRelease = assertThrows(ReservationDeniedException.class,
                () -> ledger.release(reservation.id(), 5L, "rts.core.ledger.test.release", 12L));
        assertEquals(LedgerCodes.INVALID, tooMuchRelease.errorCode());
        assertEquals(2, log.lineCount(scope));
        assertEquals(partial, ledger.findReservation(reservation.id()).orElseThrow());

        Reservation releasedThree = ledger.release(
                reservation.id(), 3L, "rts.core.ledger.test.release", 12L);
        assertEquals(ReservationState.RESERVED, releasedThree.state());
        assertEquals(1L, releasedThree.remaining());
        assertEquals(3L, releasedThree.releasedAmount());
        assertEquals(6L, releasedThree.confirmedAmount());
        assertEquals(3, log.lineCount(scope));

        Reservation confirmed = ledger.release(
                reservation.id(), 1L, "rts.core.ledger.test.release", 13L);
        assertEquals(ReservationState.CONFIRMED, confirmed.state());
        assertEquals(0L, confirmed.remaining());
        assertEquals(4L, confirmed.releasedAmount());
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 13L));
        assertEquals(4, log.lineCount(scope));
        ReservationDeniedException terminal = assertThrows(ReservationDeniedException.class,
                () -> ledger.confirm(reservation.id(), 1L, 14L));
        assertEquals(LedgerCodes.INVALID, terminal.errorCode());
        assertEquals(4, log.lineCount(scope));
        assertEquals(confirmed, ledger.findReservation(reservation.id()).orElseThrow());
    }

    @Test
    void loadedPortionOnlyReleasesUnoccupiedAmountAndKeepsEvidence() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(2_000L));
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        ItemKey copper = LedgerFixtures.item("minecraft:copper_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot0 = LedgerFixtures.slot("chest", 0);
        SlotRef slot1 = LedgerFixtures.slot("chest", 1);
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 20L, Confidence.CONFIRMED),
                LedgerFixtures.entry(slot1, copper, 10L, Confidence.CONFIRMED)));
        Reservation r = ledger.reserve(LedgerFixtures.stock(task, slot0, iron, 10L), 1L);
        Reservation loaded = ledger.markLoaded(r.id(), 6L, 2L);
        assertEquals(ReservationState.LOADED, loaded.state());
        assertEquals(6L, loaded.loadedAmount());
        assertEquals(10L, loaded.remaining());
        assertEquals(2, log.lineCount(scope));

        assertCode(LedgerCodes.INVALID, () -> ledger.release(r.id(), 5L, "rts.x.y", 3L));
        assertCode(LedgerCodes.INVALID, () -> ledger.markLoaded(r.id(), 5L, 3L));
        assertEquals(2, log.lineCount(scope));
        assertEquals(loaded, ledger.findReservation(r.id()).orElseThrow());

        Reservation lostPart = ledger.markLost(r.id(), 4L, "rts.core.ledger.test.lost", 3L);
        assertEquals(ReservationState.LOADED, lostPart.state());
        assertEquals(6L, lostPart.remaining());
        assertEquals(2L, lostPart.loadedAmount());
        assertEquals(4L, lostPart.lostAmount());
        assertEquals(3, log.lineCount(scope));
        assertEquals(1, sink.count(LedgerCodes.LOST, LedgerCodes.KEY_LOST));
        assertEquals(1L, sink.events.stream()
                .filter(event -> LedgerCodes.KEY_LOST.equals(event.fields().get("messageKey")))
                .count());

        Reservation lostAll = ledger.confirm(r.id(), 6L, 4L);
        assertEquals(ReservationState.LOST, lostAll.state());
        assertEquals(0L, lostAll.remaining());
        assertEquals(6L, lostAll.confirmedAmount());
        assertEquals(0L, lostAll.loadedAmount());

        Reservation copperReservation = ledger.reserve(
                LedgerFixtures.stock(task, slot1, copper, 10L), 5L);
        Reservation directConfirm = ledger.confirm(copperReservation.id(), 4L, 6L);
        assertEquals(ReservationState.RESERVED, directConfirm.state());
        assertEquals(6L, directConfirm.remaining());
        assertEquals(4L, directConfirm.confirmedAmount());
        Reservation completed = ledger.release(
                copperReservation.id(), 6L, "rts.core.ledger.test.release", 7L);
        assertEquals(ReservationState.CONFIRMED, completed.state());
        assertEquals(0L, completed.remaining());
        assertEquals(4L, completed.confirmedAmount());
        assertEquals(6L, completed.releasedAmount());
        assertFalse(completed.remaining() > 0L);
    }

    @Test
    void invalidRequestsArgumentsAndTransitionsHaveNoSideEffects() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        TaskId foreign = LedgerFixtures.task(2);
        FakeTaskLookup tasks = new FakeTaskLookup()
                .add(task, scope, com.gtnhrts.rts.api.core.TaskState.RUNNING)
                .add(foreign, ScopeId.solo("other-save"), com.gtnhrts.rts.api.core.TaskState.RUNNING);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log, tasks, null, sink,
                new FixedClock(1_000L));
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot = LedgerFixtures.slot("chest", 0);

        assertCode(LedgerCodes.NO_OBSERVATION, () -> ledger.available(iron, MatchMode.EXACT, 0L));
        assertCode(LedgerCodes.NO_OBSERVATION, () -> ledger.reserve(
                LedgerFixtures.stock(task, slot, iron, 1L), 0L));
        assertCode(LedgerCodes.NOT_FOUND, () -> ledger.reserve(
                LedgerFixtures.stock(LedgerFixtures.task(99), slot, iron, 1L), 0L));
        assertCode(LedgerCodes.NOT_FOUND, () -> ledger.reserve(
                LedgerFixtures.stock(foreign, slot, iron, 1L), 0L));
        tasks.throwOnScope = true;
        assertCode(LedgerCodes.NOT_FOUND, () -> ledger.reserve(
                LedgerFixtures.stock(task, slot, iron, 1L), 0L));
        tasks.throwOnScope = false;

        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot, iron, 20L, Confidence.CONFIRMED)));
        assertCode(LedgerCodes.MATCH_UNSUPPORTED, () -> ledger.available(
                iron, MatchMode.RECIPE_EQUIVALENT, 0L));
        assertCode(LedgerCodes.MATCH_UNSUPPORTED, () -> ledger.reserve(
                LedgerFixtures.request(task, ReservationKind.STOCK, MatchMode.ORE_EQUIVALENT,
                        iron, 1L, slot, false, 0L), 0L));
        assertEquals(0, log.lineCount(scope));
        assertEquals(3L, sink.count(LedgerCodes.NOT_FOUND, LedgerCodes.KEY_INCONSISTENT));
        assertCode(LedgerCodes.INVALID, () -> ledger.reserve(
                LedgerFixtures.request(task, ReservationKind.OUTPUT, MatchMode.EXACT,
                        iron, 1L, new SlotRef(chest, -1), false, 0L), 0L));
        assertCode(LedgerCodes.INVALID, () -> ledger.reserve(
                LedgerFixtures.request(task, ReservationKind.SUPPLY, MatchMode.EXACT,
                        iron, 1L, slot, false, 0L), 0L));
        assertCode(LedgerCodes.INVALID, () -> ledger.reserve(
                LedgerFixtures.stock(task, slot, iron, 1L), -1L));
        assertCode(LedgerCodes.INVALID, () -> ledger.reserve(
                LedgerFixtures.request(task, ReservationKind.SUPPLY, MatchMode.EXACT,
                        iron, 1L, null, false, 5L), Long.MAX_VALUE - 1L));
        assertThrows(IllegalArgumentException.class, () -> LedgerFixtures.request(task,
                ReservationKind.SUPPLY, MatchMode.EXACT, iron, 0L, null, false, 0L));
        assertEquals(0, log.lineCount(scope));
        assertThrows(NullPointerException.class, () -> ledger.reserve(null, 0L));
        assertThrows(NullPointerException.class, () -> ledger.findReservation(null));
        assertThrows(NullPointerException.class, () -> ledger.findClaim(null));

        Reservation supply = ledger.reserve(LedgerFixtures.request(task,
                ReservationKind.SUPPLY, MatchMode.EXACT, iron, 5L, null, false, 0L), 1L);
        assertEquals(ReservationState.RESERVED, supply.state());
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 1L));
        assertCode(LedgerCodes.INVALID, () -> ledger.markLoaded(supply.id(), 0L, 2L));
        assertCode(LedgerCodes.INVALID, () -> ledger.markLoaded(supply.id(), 6L, 2L));
        assertCode(LedgerCodes.INVALID, () -> ledger.confirm(supply.id(), 6L, 2L));
        assertCode(LedgerCodes.INVALID, () -> ledger.release(supply.id(), 6L, "rts.x.y", 2L));
        assertCode(LedgerCodes.INVALID, () -> ledger.markLost(supply.id(), 0L, "rts.x.y", 2L));
        assertCode(LedgerCodes.INVALID, () -> ledger.release(supply.id(), 1L, "rts.x.y", 0L));
        assertThrows(NullPointerException.class, () -> ledger.release(supply.id(), 1L, null, 2L));
        assertEquals(1, log.lineCount(scope));
        assertEquals(supply, ledger.findReservation(supply.id()).orElseThrow());
    }

    private static void assertCode(String code, org.junit.jupiter.api.function.Executable call) {
        ReservationDeniedException failure = assertThrows(ReservationDeniedException.class, call);
        assertEquals(code, failure.errorCode());
    }
}
