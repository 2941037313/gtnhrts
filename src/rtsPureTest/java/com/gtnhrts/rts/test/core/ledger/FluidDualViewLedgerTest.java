package com.gtnhrts.rts.test.core.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.core.ledger.LedgerCodes;
import com.gtnhrts.rts.core.ledger.ReservationLedgerImpl;
import com.gtnhrts.rts.test.core.ledger.testkit.FixedClock;
import com.gtnhrts.rts.test.core.ledger.testkit.InMemoryLedgerLog;
import com.gtnhrts.rts.test.core.ledger.testkit.LedgerFixtures;
import com.gtnhrts.rts.test.core.ledger.testkit.RecordingSink;
import org.junit.jupiter.api.Test;

final class FluidDualViewLedgerTest {

    private static final FluidKey WATER = LedgerFixtures.fluid("water");
    private static final ItemKey BUCKET = LedgerFixtures.item("minecraft:water_bucket", 0);
    private static final StorageId TANK = LedgerFixtures.storage("gt.tank");
    private static final SlotRef TANK0 = LedgerFixtures.slot("gt.tank", 0);
    private static final SlotRef TANK1 = LedgerFixtures.slot("gt.tank", 1);

    @Test
    void wholeUnitFluidReservationRejectsNonMultipleMutationsWith008() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task), null, new RecordingSink(), new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(TANK, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(TANK0, WATER, 10_000L, Confidence.CONFIRMED)));

        Reservation first = reserveWhole(ledger, task, 1_000L, 1L);
        assertThrowsCode(LedgerCodes.WHOLE_UNIT, () -> ledger.markLoaded(first.id(), 500L, 2L));
        assertThrowsCode(LedgerCodes.WHOLE_UNIT, () -> ledger.markLoaded(first.id(), 1_001L, 2L));
        Reservation loaded = ledger.markLoaded(first.id(), 1_000L, 2L);
        assertEquals(ReservationState.LOADED, loaded.state());
        assertEquals(1_000L, loaded.loadedAmount());
        assertThrowsCode(LedgerCodes.WHOLE_UNIT, () -> ledger.confirm(first.id(), 500L, 3L));
        assertThrowsCode(LedgerCodes.WHOLE_UNIT, () -> ledger.release(first.id(), 500L, "rts.x.y", 3L));
        assertThrowsCode(LedgerCodes.WHOLE_UNIT, () -> ledger.markLost(first.id(), 500L, "rts.x.y", 3L));
        assertEquals(loaded, ledger.findReservation(first.id()).orElseThrow());
        Reservation confirmed = ledger.confirm(first.id(), 1_000L, 3L);
        assertEquals(ReservationState.CONFIRMED, confirmed.state());
        assertEquals(0L, confirmed.remaining());

        Reservation second = reserveWhole(ledger, task, 1_000L, 4L);
        assertThrowsCode(LedgerCodes.WHOLE_UNIT, () -> ledger.release(second.id(), 500L, "rts.x.y", 5L));
        Reservation released = ledger.release(second.id(), 1_000L, "rts.x.y", 5L);
        assertEquals(ReservationState.RELEASED, released.state());
        assertEquals(1_000L, released.releasedAmount());

        Reservation third = reserveWhole(ledger, task, 2_000L, 6L);
        assertThrowsCode(LedgerCodes.WHOLE_UNIT, () -> ledger.markLost(third.id(), 500L, "rts.x.y", 7L));
        Reservation partlyLost = ledger.markLost(third.id(), 1_000L, "rts.x.y", 7L);
        assertEquals(ReservationState.RESERVED, partlyLost.state());
        assertEquals(1_000L, partlyLost.remaining());
        assertEquals(1_000L, partlyLost.lostAmount());
        Reservation lost = ledger.markLost(third.id(), 1_000L, "rts.x.y", 8L);
        assertEquals(ReservationState.LOST, lost.state());
        assertEquals(0L, lost.remaining());
        assertEquals(2_000L, lost.lostAmount());

        assertEquals(8, log.lineCount(scope));
        assertEquals(10_000L, ledger.available(WATER, MatchMode.EXACT, 8L));
        assertThrowsCode(LedgerCodes.WHOLE_UNIT, () -> ledger.reserve(
                new ReservationRequest(task, ReservationKind.STOCK, MatchMode.EXACT,
                        new ResourceAmount(WATER, 500L, WATER.unit()), TANK0, true, 0L), 9L));
        assertEquals(8, log.lineCount(scope));
    }

    @Test
    void nonWholeUnitFluidUsesMilliBucketAmountsWithoutRounding() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task = LedgerFixtures.task(1);
        InMemoryLedgerLog log = new InMemoryLedgerLog();
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, log,
                LedgerFixtures.tasks(scope, task), null, new RecordingSink(), new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(TANK, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(TANK0, WATER, 5_000L, Confidence.CONFIRMED)));
        Reservation reservation = ledger.reserve(new ReservationRequest(task,
                ReservationKind.STOCK, MatchMode.EXACT,
                new ResourceAmount(WATER, 1_500L, WATER.unit()), TANK0, false, 0L), 1L);
        Reservation loaded = ledger.markLoaded(reservation.id(), 700L, 2L);
        assertEquals(700L, loaded.loadedAmount());
        Reservation confirmed = ledger.confirm(reservation.id(), 300L, 3L);
        assertEquals(300L, confirmed.confirmedAmount());
        assertEquals(400L, confirmed.loadedAmount());
        assertEquals(1_200L, confirmed.remaining());
        Reservation released = ledger.release(reservation.id(), 400L, "rts.x.y", 4L);
        assertEquals(800L, released.remaining());
        assertEquals(400L, released.loadedAmount());
        Reservation lost = ledger.markLost(reservation.id(), 500L, "rts.x.y", 5L);
        assertEquals(300L, lost.remaining());
        assertEquals(0L, lost.loadedAmount());
        assertEquals(500L, lost.lostAmount());
        assertEquals(ReservationState.RESERVED, lost.state());
        Reservation done = ledger.confirm(reservation.id(), 300L, 6L);
        assertEquals(ReservationState.LOST, done.state());
        assertEquals(0L, done.remaining());
        assertEquals(600L, done.confirmedAmount());
        assertEquals(400L, done.releasedAmount());
        assertEquals(500L, done.lostAmount());
        assertEquals(5_000L, ledger.available(WATER, MatchMode.EXACT, 6L));
        assertEquals(6, log.lineCount(scope));
    }

    @Test
    void fluidMilliBucketAndContainerViewsShareSlotLockButNotKeyOrAmount() {
        ScopeId scope = LedgerFixtures.scope();
        TaskId task1 = LedgerFixtures.task(1);
        TaskId task2 = LedgerFixtures.task(2);
        ReservationLedgerImpl ledger = new ReservationLedgerImpl(scope, new InMemoryLedgerLog(),
                LedgerFixtures.tasks(scope, task1, task2), null, new RecordingSink(),
                new FixedClock(1L));
        ledger.observe(LedgerFixtures.snapshot(TANK, 1L, Confidence.CONFIRMED,
                LedgerFixtures.entry(TANK0, WATER, 10_000L, Confidence.CONFIRMED),
                LedgerFixtures.entry(TANK1, BUCKET, 2L, Confidence.CONFIRMED)));
        assertEquals(10_000L, ledger.available(WATER, MatchMode.EXACT, 1L));
        assertEquals(2L, ledger.available(BUCKET, MatchMode.EXACT, 1L));

        Reservation water = reserveWhole(ledger, task1, 1_000L, 1L);
        Reservation stacked = reserveWhole(ledger, task1, 2_000L, 2L);
        assertEquals(3_000L, water.remaining() + stacked.remaining());
        assertEquals(7_000L, ledger.available(WATER, MatchMode.EXACT, 2L));
        assertThrowsCode(LedgerCodes.SLOT_CONFLICT, () -> reserveWhole(ledger, task2, 1_000L, 3L));
        assertThrowsCode(LedgerCodes.SLOT_CONFLICT, () -> ledger.reserve(new ReservationRequest(
                task1, ReservationKind.STOCK, MatchMode.EXACT,
                new ResourceAmount(BUCKET, 1L, BUCKET.unit()), TANK0, false, 0L), 3L));
        assertThrowsCode(LedgerCodes.SLOT_CONFLICT, () -> ledger.reserve(new ReservationRequest(
                task2, ReservationKind.OUTPUT, MatchMode.EXACT,
                new ResourceAmount(WATER, 1_000L, WATER.unit()), TANK0, true, 0L), 3L));

        Reservation bucket = ledger.reserve(new ReservationRequest(task2, ReservationKind.STOCK,
                MatchMode.EXACT, new ResourceAmount(BUCKET, 1L, BUCKET.unit()), TANK1,
                false, 0L), 3L);
        assertEquals(ReservationState.RESERVED, bucket.state());
        assertEquals(1L, ledger.available(BUCKET, MatchMode.EXACT, 3L));
        assertEquals(7_000L, ledger.available(WATER, MatchMode.EXACT, 3L));
        // Aggregate virtual slots are allowed for OUTPUT and still observe the exact key.
        Reservation aggregate = ledger.reserve(new ReservationRequest(task1,
                ReservationKind.OUTPUT, MatchMode.EXACT,
                new ResourceAmount(WATER, 1_000L, WATER.unit()), null,
                true, 0L), 4L);
        assertEquals(ReservationState.RESERVED, aggregate.state());
        assertEquals(6_000L, ledger.available(WATER, MatchMode.EXACT, 4L));
    }

    private static Reservation reserveWhole(
            ReservationLedgerImpl ledger, TaskId task, long amount, long tick) {
        return ledger.reserve(new ReservationRequest(task, ReservationKind.STOCK, MatchMode.EXACT,
                new ResourceAmount(WATER, amount, WATER.unit()), TANK0, true, 0L), tick);
    }

    private static void assertThrowsCode(String code, org.junit.jupiter.api.function.Executable call) {
        ReservationDeniedException failure = assertThrows(ReservationDeniedException.class, call);
        assertEquals(code, failure.errorCode());
    }
}
