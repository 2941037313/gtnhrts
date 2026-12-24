package com.gtnhrts.rts.test.core.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.core.ledger.LedgerCodes;
import com.gtnhrts.rts.core.ledger.ReservationLedgerImpl;
import com.gtnhrts.rts.test.core.ledger.testkit.FakeMatchResolver;
import com.gtnhrts.rts.test.core.ledger.testkit.FixedClock;
import com.gtnhrts.rts.test.core.ledger.testkit.InMemoryLedgerLog;
import com.gtnhrts.rts.test.core.ledger.testkit.LedgerFixtures;
import com.gtnhrts.rts.test.core.ledger.testkit.RecordingSink;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class AvailabilityFormulaTest {

    @Test
    void unknownEstimatedAndStaleRevisionsNeverOverrideUsableObservation() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, new InMemoryLedgerLog(),
                LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(1L));
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef chest0 = LedgerFixtures.slot("chest", 0);
        SlotRef chest1 = LedgerFixtures.slot("chest", 1);

        assertCode(LedgerCodes.NO_OBSERVATION,
                () -> ledger.available(iron, MatchMode.EXACT, 0L));
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.UNKNOWN,
                LedgerFixtures.entry(chest0, iron, 50L, Confidence.CONFIRMED)));
        assertCode(LedgerCodes.NO_OBSERVATION,
                () -> ledger.available(iron, MatchMode.EXACT, 0L));
        ledger.observe(LedgerFixtures.snapshot(chest, 2L, Confidence.ESTIMATED,
                LedgerFixtures.entry(chest0, iron, 50L, Confidence.CONFIRMED)));
        assertCode(LedgerCodes.NO_OBSERVATION,
                () -> ledger.available(iron, MatchMode.EXACT, 0L));

        ledger.observe(LedgerFixtures.snapshot(chest, 3L, Confidence.CONFIRMED,
                LedgerFixtures.entry(chest0, iron, 40L, Confidence.CONFIRMED),
                LedgerFixtures.entry(chest1, iron, 10L, Confidence.ESTIMATED)));
        assertEquals(40L, ledger.available(iron, MatchMode.EXACT, 0L));
        ledger.observe(LedgerFixtures.snapshot(chest, 4L, Confidence.UNKNOWN));
        assertEquals(40L, ledger.available(iron, MatchMode.EXACT, 0L));
        ledger.observe(LedgerFixtures.snapshot(chest, 2L, Confidence.CONFIRMED));
        assertEquals(40L, ledger.available(iron, MatchMode.EXACT, 0L));

        ledger.observe(LedgerFixtures.snapshot(chest, 5L, Confidence.CONFIRMED));
        assertEquals(0L, ledger.available(iron, MatchMode.EXACT, 0L));
        StorageId drawer = LedgerFixtures.storage("drawer");
        SlotRef drawer0 = LedgerFixtures.slot("drawer", 0);
        ledger.observe(LedgerFixtures.snapshot(drawer, 2L, Confidence.OBSERVED,
                LedgerFixtures.entry(drawer0, iron, 7L, Confidence.OBSERVED)));
        assertEquals(7L, ledger.available(iron, MatchMode.EXACT, 0L));
        ledger.observe(LedgerFixtures.snapshot(drawer, 2L, Confidence.CONFIRMED));
        ledger.observe(LedgerFixtures.snapshot(drawer, 1L, Confidence.CONFIRMED));
        assertEquals(7L, ledger.available(iron, MatchMode.EXACT, 0L));
    }

    @Test
    void formulaCountsOnHandOnceAndOnlyLoadedSupplyOrDeliveredHold() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId resourceTask = LedgerFixtures.task(1);
        TaskId supplyTask = LedgerFixtures.task(2);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, resourceTask, supplyTask), null,
                new RecordingSink(), new FixedClock(1L));
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        ItemKey copper = LedgerFixtures.item("minecraft:copper_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot0 = LedgerFixtures.slot("chest", 0);
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 40L, Confidence.CONFIRMED)));

        Reservation stock = ledger.reserve(LedgerFixtures.stock(resourceTask, slot0, iron, 10L), 1L);
        assertEquals(30L, ledger.available(iron, MatchMode.EXACT, 1L));
        Reservation supply = ledger.reserve(LedgerFixtures.request(supplyTask,
                ReservationKind.SUPPLY, MatchMode.EXACT, iron, 20L, null, false, 0L), 2L);
        assertEquals(30L, ledger.available(iron, MatchMode.EXACT, 2L));
        assertEquals(java.util.List.of(supply), ledger.reservations(supplyTask));
        assertEquals(supply, ledger.findReservation(supply.id()).orElseThrow());

        Reservation loaded = ledger.markLoaded(supply.id(), 20L, 3L);
        assertEquals(ReservationState.LOADED, loaded.state());
        assertEquals(10L, ledger.available(iron, MatchMode.EXACT, 3L));
        Reservation partlyConfirmed = ledger.confirm(supply.id(), 10L, 4L);
        assertEquals(ReservationState.LOADED, partlyConfirmed.state());
        assertEquals(10L, partlyConfirmed.remaining());
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 4L));
        Reservation done = ledger.confirm(supply.id(), 10L, 5L);
        assertEquals(ReservationState.CONFIRMED, done.state());
        assertEquals(30L, ledger.available(iron, MatchMode.EXACT, 5L));
        assertEquals(10L, stock.remaining());

        InstructionId instruction = InstructionId.of(UUID.fromString(
                "00000000-0000-0000-0000-000000000101"));
        int before = log.lineCount(scope);
        ledger.noteInFlight(instruction, iron, 5L, 6L);
        assertEquals(25L, ledger.available(iron, MatchMode.EXACT, 6L));
        assertEquals(before + 1, log.lineCount(scope));
        ledger.noteInFlight(instruction, iron, 5L, 6L);
        assertEquals(25L, ledger.available(iron, MatchMode.EXACT, 6L));
        assertEquals(before + 1, log.lineCount(scope));
        assertCode(LedgerCodes.SLOT_CONFLICT,
                () -> ledger.noteInFlight(instruction, iron, 6L, 6L));
        assertCode(LedgerCodes.SLOT_CONFLICT,
                () -> ledger.noteInFlight(instruction, copper, 5L, 6L));
        assertCode(LedgerCodes.PRESENT_MISMATCH,
                () -> ledger.noteInFlight(InstructionId.of(UUID.fromString(
                        "00000000-0000-0000-0000-000000000102")), iron, 26L, 6L));
        assertEquals(25L, ledger.available(iron, MatchMode.EXACT, 6L));
        assertEquals(before + 1, log.lineCount(scope));
        ledger.clearInFlight(instruction, 7L);
        assertEquals(30L, ledger.available(iron, MatchMode.EXACT, 7L));
        assertEquals(before + 2, log.lineCount(scope));
        ledger.clearInFlight(instruction, 8L);
        assertEquals(30L, ledger.available(iron, MatchMode.EXACT, 8L));
        assertEquals(before + 2, log.lineCount(scope));
    }

    @Test
    void slotLockAndAggregateLimitsRejectPartialEstablishment() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task1 = LedgerFixtures.task(1);
        TaskId task2 = LedgerFixtures.task(2);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task1, task2), null,
                new RecordingSink(), new FixedClock(1L));
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        ItemKey copper = LedgerFixtures.item("minecraft:copper_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot0 = LedgerFixtures.slot("chest", 0);
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 10L, Confidence.CONFIRMED)));

        Reservation first = ledger.reserve(LedgerFixtures.stock(task1, slot0, iron, 6L), 1L);
        assertEquals(6L, first.remaining());
        assertEquals(4L, ledger.available(iron, MatchMode.EXACT, 1L));
        assertCode(LedgerCodes.INSUFFICIENT,
                () -> ledger.reserve(LedgerFixtures.stock(task1, slot0, iron, 5L), 2L));
        assertEquals(1, ledger.reservations(task1).size());
        assertEquals(1, log.lineCount(scope));

        assertCode(LedgerCodes.INSUFFICIENT, () -> ledger.reserve(new ReservationRequest(task2,
                ReservationKind.OUTPUT, MatchMode.EXACT, new ResourceAmount(iron, 5L, iron.unit()),
                null, false, 0L), 2L));
        assertEquals(0, ledger.reservations(task2).size());
        assertEquals(1, log.lineCount(scope));
    }

    @Test
    void slotLocksRejectCrossTaskAndCrossKeySharing() {
        // Kept separate because the aggregate-only reservation in the previous test is impossible.
        ScopeId scope = LedgerFixtures.scope();
        TaskId task1 = LedgerFixtures.task(1);
        TaskId task2 = LedgerFixtures.task(2);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task1, task2), null,
                new RecordingSink(), new FixedClock(1L));
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        ItemKey copper = LedgerFixtures.item("minecraft:copper_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot0 = LedgerFixtures.slot("chest", 0);
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 10L, Confidence.CONFIRMED)));
        Reservation first = ledger.reserve(LedgerFixtures.stock(task1, slot0, iron, 6L), 1L);

        assertCode(LedgerCodes.SLOT_CONFLICT,
                () -> ledger.reserve(LedgerFixtures.stock(task2, slot0, iron, 1L), 2L));
        assertCode(LedgerCodes.SLOT_CONFLICT,
                () -> ledger.reserve(LedgerFixtures.stock(task1, slot0, copper, 1L), 2L));
        assertCode(LedgerCodes.SLOT_CONFLICT,
                () -> ledger.reserve(new ReservationRequest(task2, ReservationKind.OUTPUT,
                        MatchMode.EXACT, new ResourceAmount(iron, 1L, iron.unit()), slot0,
                        false, 0L), 2L));
        assertEquals(1, log.lineCount(scope));
        Reservation stacked = ledger.reserve(LedgerFixtures.stock(task1, slot0, iron, 4L), 2L);
        assertEquals(10L, first.remaining() + stacked.remaining());
        assertEquals(0L, ledger.available(iron, MatchMode.EXACT, 2L));
        assertCode(LedgerCodes.INSUFFICIENT,
                () -> ledger.reserve(LedgerFixtures.stock(task1, slot0, iron, 1L), 3L));
        assertEquals(2, ledger.reservations(task1).size());
        assertEquals(2, log.lineCount(scope));
    }

    @Test
    void recipeAndOreModesUseInjectedResolverAndStillDeductReservations() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task1 = LedgerFixtures.task(1);
        FakeMatchResolver resolver = new FakeMatchResolver();
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        ItemKey copper = LedgerFixtures.item("minecraft:copper_ingot", 0);
        resolver.group(iron, copper);
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, new InMemoryLedgerLog(),
                LedgerFixtures.tasks(scope, task1), resolver, new RecordingSink(),
                new FixedClock(1L));
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot0 = LedgerFixtures.slot("chest", 0);
        SlotRef slot1 = LedgerFixtures.slot("chest", 1);
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 30L, Confidence.CONFIRMED),
                LedgerFixtures.entry(slot1, copper, 5L, Confidence.CONFIRMED)));
        assertEquals(35L, ledger.available(copper, MatchMode.RECIPE_EQUIVALENT, 1L));
        assertEquals(35L, ledger.available(iron, MatchMode.ORE_EQUIVALENT, 1L));
        assertEquals(30L, ledger.available(iron, MatchMode.EXACT, 1L));
        assertEquals(5L, ledger.available(copper, MatchMode.EXACT, 1L));
        assertCode(LedgerCodes.MATCH_UNSUPPORTED, () -> ledger.reserve(
                LedgerFixtures.request(task1, ReservationKind.OUTPUT,
                        MatchMode.RECIPE_EQUIVALENT, iron, 1L, null, false, 0L), 1L));
        ledger.reserve(LedgerFixtures.stock(task1, slot0, iron, 10L), 2L);
        assertEquals(25L, ledger.available(copper, MatchMode.RECIPE_EQUIVALENT, 2L));
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 2L));
        assertEquals(5L, ledger.available(copper, MatchMode.EXACT, 2L));

        ReservationLedgerImpl withoutResolver = new ReservationLedgerImpl(scope,
                new InMemoryLedgerLog(), LedgerFixtures.tasks(scope, task1), null,
                new RecordingSink(), new FixedClock(1L));
        withoutResolver.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 30L, Confidence.CONFIRMED)));
        assertCode(LedgerCodes.MATCH_UNSUPPORTED,
                () -> withoutResolver.available(iron, MatchMode.RECIPE_EQUIVALENT, 1L));
        assertCode(LedgerCodes.MATCH_UNSUPPORTED,
                () -> withoutResolver.available(iron, MatchMode.ORE_EQUIVALENT, 1L));
    }

    @Test
    void duplicateSlotUsesLastEntryAndEmitsConsistencyWarning() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        RecordingSink sink = new RecordingSink();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, new InMemoryLedgerLog(),
                LedgerFixtures.tasks(scope, task), null, sink, new FixedClock(1L));
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot0 = LedgerFixtures.slot("chest", 0);
        SlotRef slot1 = LedgerFixtures.slot("chest", 1);
        StorageEntry first = LedgerFixtures.entry(slot0, iron, 10L, Confidence.CONFIRMED);
        StorageEntry last = LedgerFixtures.entry(slot0, iron, 20L, Confidence.CONFIRMED);
        StorageEntry estimated = LedgerFixtures.entry(slot1, iron, 5L, Confidence.ESTIMATED);
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                first, estimated, last));
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 1L));
        assertEquals(1, sink.count(LedgerCodes.INCONSISTENT, LedgerCodes.KEY_INCONSISTENT));
        assertEquals(Severity.WARN, sink.events.get(0).severity());
        assertEquals("chest", sink.events.get(0).fields().get("storageId"));
        assertEquals("1", sink.events.get(0).fields().get("duplicates"));
    }

    @Test
    void observedEmptyOrFilteredEmptyNeverClearsConfirmedStockOrCreatesObservation() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        ItemKey iron = LedgerFixtures.item("minecraft:iron_ingot", 0);
        StorageId chest = LedgerFixtures.storage("chest");
        SlotRef slot0 = LedgerFixtures.slot("chest", 0);
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, new InMemoryLedgerLog(),
                LedgerFixtures.tasks(scope, task), null, new RecordingSink(), new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 20L, Confidence.CONFIRMED)));
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 1L));
        ledger.observe(LedgerFixtures.snapshot(chest, 2L, Confidence.OBSERVED));
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 2L));
        ledger.observe(LedgerFixtures.snapshot(chest, 3L, Confidence.OBSERVED,
                LedgerFixtures.entry(slot0, iron, 99L, Confidence.ESTIMATED)));
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 3L));
        ledger.observe(LedgerFixtures.snapshot(chest, 4L, Confidence.CONFIRMED,
                LedgerFixtures.entry(slot0, iron, 99L, Confidence.ESTIMATED)));
        assertEquals(20L, ledger.available(iron, MatchMode.EXACT, 4L));

        ReservationLedgerImpl observedOnly = new ReservationLedgerImpl(scope,
                new InMemoryLedgerLog(), LedgerFixtures.tasks(scope, task), null,
                new RecordingSink(), new FixedClock(1L));
        observedOnly.observe(LedgerFixtures.snapshot(chest, 1L, Confidence.OBSERVED));
        assertCode(LedgerCodes.NO_OBSERVATION,
                () -> observedOnly.available(iron, MatchMode.EXACT, 1L));
        observedOnly.observe(LedgerFixtures.snapshot(chest, 2L, Confidence.OBSERVED,
                LedgerFixtures.entry(slot0, iron, 5L, Confidence.ESTIMATED)));
        assertCode(LedgerCodes.NO_OBSERVATION,
                () -> observedOnly.available(iron, MatchMode.EXACT, 2L));
        observedOnly.observe(LedgerFixtures.snapshot(chest, 3L, Confidence.CONFIRMED));
        assertEquals(0L, observedOnly.available(iron, MatchMode.EXACT, 3L));
    }

    private static void assertCode(String code, org.junit.jupiter.api.function.Executable call) {
        ReservationDeniedException failure = assertThrows(ReservationDeniedException.class, call);
        assertEquals(code, failure.errorCode());
    }
}
