package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.crops.exec.*;
import com.gtnhrts.rts.addons.crops.model.*;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import com.gtnhrts.rts.api.core.*;
import org.junit.jupiter.api.Test;

final class ReplenishParentHandlerTest {
    private static CropExecTestSupport.Fixture fixture(int planned, int alive, int available, int keep) {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.REPLENISH_PARENT);
        f.world.plannedParents = planned;
        f.stock.available = available;
        f.stock.keep = keep;
        java.util.List<CropWorldActions.CellObservation> cells = new java.util.ArrayList<>();
        for (int i = 0; i < alive; i++) {
            cells.add(CropExecTestSupport.cell("0:1,64,1").plant(true, true, true, true, false,
                    CropTestFixtures.sp("tomato")).build());
        }
        cells.add(CropExecTestSupport.cell("0:1,64,1").build());
        if (alive > 0) {
            // The alive parent is also the target plant cell in the neutral observation.
            cells.set(0, CropExecTestSupport.cell("0:1,64,1").plant(true, true, true, true, false,
                    CropTestFixtures.sp("tomato")).build());
            cells.remove(cells.size() - 1);
        }
        f.world.cells = cells;
        return f;
    }
    @Test
    void replenishesOnlyDeficitReservesExactSeedAndReportsConfirmedPlantedAmount() {
        CropExecTestSupport.Fixture f = fixture(3, 1, 5, 1);
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 2, 0, 0, 0,
                java.util.Map.of(), java.util.List.of("r-parent"), -1, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.COMPLETED, r.status(), r.toString());
        assertEquals("2", r.evidence().get(CropExecEvidence.PLANTED));
        assertEquals("2", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(2, f.stock.lastReserved);
        assertEquals(2, f.stock.lastReserved);
        assertEquals(2, f.stock.lastConsumed);
        assertEquals(3, f.stock.available, "only the actual deficit is consumed");
        assertEquals(0, f.stock.reservedByThis);
        assertEquals(1, f.world.applyCalls);
    }
    @Test
    void noDeficitIsReadOnlyAlreadySatisfiedWithNoReservationOrWorldAction() {
        CropExecTestSupport.Fixture f = fixture(3, 3, 5, 1);
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.COMPLETED, r.status(), r.toString());
        assertEquals("0", r.evidence().get(CropExecEvidence.PLANTED));
        assertEquals("parents-already-sufficient", r.evidence().get(CropExecEvidence.CHECKED));
        assertEquals(0, f.stock.inspectCalls);
        assertEquals(0, f.stock.reserveCalls);
        assertEquals(0, f.world.applyCalls);
    }
    @Test
    void consumingWouldBreachKeepLastParentsIsRejected108WithZeroConsumptionOrAction() {
        CropExecTestSupport.Fixture f = fixture(3, 1, 2, 1);
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.FAILED, r.status());
        assertEquals(CropExecDiagnostics.LAST_SOURCE_PROTECTED, r.code());
        assertEquals("0", r.evidence().get(CropExecEvidence.PLANTED));
        assertEquals("0", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(0, f.stock.reserveCalls);
        assertEquals(0, f.world.applyCalls);
        assertEquals(2, f.stock.available);
        assertEquals(0, f.stock.settleCalls);
    }
    @Test
    void actualStockShortageOrUnknownNeverFallsBackToSeedBankOrCatalogRecords() {
        CropExecTestSupport.Fixture shortStock = fixture(3, 1, 1, 0);
        shortStock.stock.known = false;
        InstructionResult unknown = shortStock.run(1L);
        assertEquals(InstructionStatus.FAILED, unknown.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, unknown.code());
        assertEquals(0, shortStock.stock.reserveCalls);
        assertEquals(0, shortStock.world.applyCalls);

        CropExecTestSupport.Fixture guarded = fixture(3, 1, 1, 1);
        InstructionResult g = guarded.run(1L);
        assertEquals(CropExecDiagnostics.LAST_SOURCE_PROTECTED, g.code());
        assertEquals(0, guarded.world.applyCalls);
        assertEquals(1, guarded.stock.available);
    }
    @Test
    void partialConfirmedParentPlantingSettlesOnlyConfirmedAndReleasesRest() {
        CropExecTestSupport.Fixture f = fixture(3, 1, 5, 1);
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.PARTIAL, 1, 0, 0, 0,
                java.util.Map.of(), java.util.List.of("r-partial"), -1, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.PARTIAL, r.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, r.code());
        assertEquals("1", r.evidence().get(CropExecEvidence.PLANTED));
        assertEquals(1, f.stock.lastConsumed);
        assertEquals(2, f.stock.lastReserved);
        assertEquals(4, f.stock.available);
        assertEquals(0, f.stock.reservedByThis);
        assertEquals(1, f.world.applyCalls);
    }
    @Test
    void unconfirmedOrFailedSettlementNeverClaimsStockOrReplaysWorldAction() {
        CropExecTestSupport.Fixture unconfirmed = fixture(3, 1, 5, 1);
        unconfirmed.world.receipt = CropWorldActions.ActionReceipt.unconfirmed("lost-ack", java.util.List.of("r-u"));
        InstructionResult u = unconfirmed.run(1L);
        assertEquals(InstructionStatus.UNCERTAIN, u.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, u.code());
        assertEquals("0", u.evidence().get(CropExecEvidence.PLANTED));
        assertEquals(0, unconfirmed.stock.settleCalls);
        assertEquals(1, unconfirmed.world.applyCalls);
        assertEquals(InstructionStatus.UNCERTAIN, unconfirmed.handler.tick(unconfirmed.ctx).status());
        assertEquals(1, unconfirmed.world.applyCalls);

        CropExecTestSupport.Fixture unsettled = fixture(3, 1, 5, 1);
        unsettled.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 2, 0, 0, 0,
                java.util.Map.of(), java.util.List.of("r-world"), -1, "");
        unsettled.stock.confirmSettle = false;
        InstructionResult s = unsettled.run(1L);
        assertEquals(InstructionStatus.UNCERTAIN, s.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, s.code());
        assertEquals("2", s.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(1, unsettled.world.applyCalls);
    }
}
