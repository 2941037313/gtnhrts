package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.crops.exec.*;
import com.gtnhrts.rts.addons.crops.model.*;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class PlantHandlerTest {
    @Test
    void plantReservesExactCatalogSeedPlantsOnceSettlesConfirmedAmountAndReportsEvidence() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 1, 0, 0, 0,
                Map.of(), List.of("r-plant"), -1, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.COMPLETED, r.status(), r.toString());
        assertEquals("", r.code());
        assertEquals("1", r.evidence().get(CropExecEvidence.PLANTED));
        assertEquals("1", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(f.seedToken(), r.evidence().get(CropExecEvidence.SEED_KEY));
        assertEquals("test:tomato", r.evidence().get(CropExecEvidence.SPECIES));
        assertEquals("r-plant", r.evidence().get(CropExecEvidence.RECEIPT_IDS));
        assertEquals(1, f.stock.inspectCalls);
        assertEquals(1, f.stock.reserveCalls);
        assertEquals(1, f.stock.settleCalls);
        assertEquals(1, f.stock.lastConsumed);
        assertEquals(1, f.stock.lastReserved);
        assertEquals(1, f.world.applyCalls);
        assertEquals(9, f.stock.available);
        assertEquals(0, f.stock.reservedByThis);
        assertEquals("plant", f.world.lastArgs.kind().substring(6));
    }

    @Test
    void insufficientUnknownOrNonCatalogSeedFailsBeforeReservationOrWorldAction() {
        CropExecTestSupport.Fixture shortStock = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        shortStock.stock.available = 0;
        InstructionResult s = shortStock.run(1L);
        assertEquals(InstructionStatus.FAILED, s.status());
        assertEquals(CropExecDiagnostics.MATERIAL_UNAVAILABLE, s.code());
        assertEquals("0", s.evidence().get(CropExecEvidence.PLANTED));
        assertEquals(0, shortStock.stock.reserveCalls);
        assertEquals(0, shortStock.world.applyCalls);

        CropExecTestSupport.Fixture unknown = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        unknown.stock.known = false;
        InstructionResult u = unknown.run(1L);
        assertEquals(InstructionStatus.FAILED, u.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, u.code());
        assertEquals(0, unknown.stock.reserveCalls);
        assertEquals(0, unknown.world.applyCalls);

        CropExecTestSupport.Fixture wrong = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        wrong.ctx.services.remove(CropCatalog.class);
        InstructionResult w = wrong.run(1L);
        assertEquals(InstructionStatus.FAILED, w.status());
        assertEquals(CropExecDiagnostics.MATERIAL_UNAVAILABLE, w.code());
        assertEquals(0, wrong.stock.reserveCalls);
        assertEquals(0, wrong.world.applyCalls);
        // Seed bank history is never a fallback: absent catalog is fail-closed.
    }

    @Test
    void plantedSiteOrSeedTokenMismatchFailsClosedWithoutStockOrWorldAction() {
        CropExecTestSupport.Fixture planted = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        planted.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").plant(true, false, true, false, false,
                CropTestFixtures.sp("tomato")).build());
        InstructionResult p = planted.run(1L);
        assertEquals(InstructionStatus.FAILED, p.status());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, p.code());
        assertEquals(0, planted.stock.reserveCalls);
        assertEquals(0, planted.world.applyCalls);

        CropExecTestSupport.Fixture display = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        display.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").displayCrop(true).build());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, display.run(1L).code());
        assertEquals(0, display.world.applyCalls);
    }

    @Test
    void missingSiteFactsReturn102AndZeroReservation() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        f.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").water(false).build());
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.FAILED, r.status());
        assertEquals(CropExecDiagnostics.SITE_REQUIREMENT, r.code());
        assertTrue(r.evidence().get(CropExecEvidence.CHECKED).contains("water"));
        assertEquals(0, f.stock.reserveCalls);
        assertEquals(0, f.world.applyCalls);
        assertEquals(10, f.stock.available);
    }

    @Test
    void unconfirmedWorldReceiptIsUncertainKeepsReservationAndNeverReplays() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        f.world.receipt = CropWorldActions.ActionReceipt.unconfirmed("lost-ack", List.of("r-lost"));
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.UNCERTAIN, r.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, r.code());
        assertEquals("0", r.evidence().get(CropExecEvidence.PLANTED));
        assertEquals(1, f.stock.reserveCalls);
        assertEquals(0, f.stock.settleCalls, "ambiguous seed use is not released as if unconsumed");
        assertEquals(1, f.world.applyCalls);
        assertEquals(InstructionStatus.UNCERTAIN, f.handler.tick(f.ctx).status());
        assertEquals(1, f.world.applyCalls, "same InstructionId never replays plant/click");
        assertEquals(1, f.stock.reserveCalls);
    }

    @Test
    void rejectedWorldActionReleasesReservationAndPartialUsesOnlyConfirmedAmount() {
        CropExecTestSupport.Fixture rejected = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        rejected.world.receipt = CropWorldActions.ActionReceipt.rejected("RTS-INT-004");
        InstructionResult r = rejected.run(1L);
        assertEquals(InstructionStatus.FAILED, r.status());
        assertEquals("RTS-INT-004", r.code());
        assertEquals(1, rejected.stock.settleCalls);
        assertEquals(0, rejected.stock.lastConsumed);
        assertEquals(10, rejected.stock.available);

        CropExecTestSupport.Fixture partial = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        partial.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.PARTIAL, 1, 1, 0, 0,
                Map.of(), List.of("r-partial"), -1, "");
        InstructionResult p = partial.run(1L);
        assertEquals(InstructionStatus.PARTIAL, p.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, p.code());
        assertEquals("1", p.evidence().get(CropExecEvidence.PLANTED));
        assertEquals("1", p.evidence().get(CropExecEvidence.LOST_AMOUNT));
        assertEquals(1, partial.stock.lastConsumed);
        assertEquals(0, partial.stock.reservedByThis);
    }

    @Test
    void missingPortsAndInvalidArgsFailClosedWithoutPhysicalAction() {
        CropExecTestSupport.Fixture noWorld = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        noWorld.ctx.services.remove(CropWorldActions.class);
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, noWorld.run(1L).code());
        assertEquals(0, noWorld.stock.reserveCalls);

        CropExecTestSupport.Fixture noStock = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        noStock.ctx.services.remove(CropStockActions.class);
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, noStock.run(1L).code());
        assertEquals(0, noStock.world.applyCalls);

        CropExecTestSupport.Fixture invalid = new CropExecTestSupport.Fixture(CropExecKinds.PLANT);
        Instruction bad = new Instruction(CropExecTestSupport.IID, CropExecTestSupport.TASK, CropExecKinds.PLANT,
                Map.of("fieldId", "field-1", "pos", "0:1,64,1", "seedToken", "x", "expectedSpecies", "BadSpecies",
                        "unknownKey", "1"), InstructionPolicy.world(100, true));
        InstructionResult r = invalid.handler.begin(invalid.ctx, bad);
        assertEquals(InstructionStatus.FAILED, r.status());
        assertEquals(CropExecDiagnostics.INVALID_ARGS, r.code());
        assertEquals(0, invalid.world.inspectCalls);
        assertEquals(CropExecKinds.handlers().stream().map(InstructionHandler::kind).distinct().count(), 5L);
    }
}
