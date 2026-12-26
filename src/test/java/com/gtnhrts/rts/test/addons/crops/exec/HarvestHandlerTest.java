package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.crops.exec.*;
import com.gtnhrts.rts.addons.crops.model.*;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class HarvestHandlerTest {
    private static CropExecTestSupport.Fixture mature() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.HARVEST);
        f.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1")
                .plant(true, true, true, false, false, CropTestFixtures.sp("tomato")).build());
        return f;
    }
    @Test
    void maturePlannedSpeciesHarvestRecordsActualDropsAndStoredTotals() {
        CropExecTestSupport.Fixture f = mature();
        Map<ItemKey, Integer> stored = new LinkedHashMap<>();
        stored.put(CropTestFixtures.key("test:product_tomato"), 3);
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 2, 0, 3, 3,
                stored, List.of("r-harvest", "r-store"), -1, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.COMPLETED, r.status(), r.toString());
        assertEquals("", r.code());
        assertEquals("2", r.evidence().get(CropExecEvidence.HARVESTED));
        assertEquals("3", r.evidence().get(CropExecEvidence.DROPS_SEEN));
        assertEquals("3", r.evidence().get(CropExecEvidence.STORED));
        assertEquals("2", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals("r-harvest,r-store", r.evidence().get(CropExecEvidence.RECEIPT_IDS));
        assertEquals(1, f.world.applyCalls);
        assertEquals("harvest", f.world.lastArgs.kind().substring(6));
    }
    @Test
    void neighbourSpeciesDisplayBuildingOrImmatureIsNeverHarvested() {
        CropExecTestSupport.Fixture species = mature();
        species.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1")
                .plant(true, true, true, false, false, CropTestFixtures.sp("other")).build());
        InstructionResult s = species.run(1L);
        assertEquals(InstructionStatus.FAILED, s.status());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, s.code());
        assertEquals(0, species.world.applyCalls);

        CropExecTestSupport.Fixture display = mature();
        display.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1")
                .plant(true, true, true, false, true, CropTestFixtures.sp("tomato")).build());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, display.run(1L).code());
        assertEquals(0, display.world.applyCalls);

        CropExecTestSupport.Fixture building = mature();
        building.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").building(true)
                .plant(true, true, true, false, false, CropTestFixtures.sp("tomato")).build());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, building.run(1L).code());
        assertEquals(0, building.world.applyCalls);

        CropExecTestSupport.Fixture immature = mature();
        immature.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1")
                .plant(true, false, true, false, false, CropTestFixtures.sp("tomato")).build());
        InstructionResult i = immature.run(1L);
        assertEquals(CropExecDiagnostics.SITE_REQUIREMENT, i.code());
        assertEquals(0, immature.world.applyCalls);
        assertFalse(immature.stock.reserveCalls > 0);
    }
    @Test
    void dropsSeenButNotStoredIsPartial107WithConfirmedHarvestOnly() {
        CropExecTestSupport.Fixture f = mature();
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 2, 0, 3, 1,
                Map.of(CropTestFixtures.key("test:product_tomato"), 1), List.of("r-harvest"), -1, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.PARTIAL, r.status());
        assertEquals(CropExecDiagnostics.DROPS_NOT_STORED, r.code());
        assertEquals("2", r.evidence().get(CropExecEvidence.HARVESTED));
        assertEquals("3", r.evidence().get(CropExecEvidence.DROPS_SEEN));
        assertEquals("1", r.evidence().get(CropExecEvidence.STORED));
        assertEquals("2", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(1, f.world.applyCalls);
        assertEquals(0, f.stock.reserveCalls, "harvest never invents seed stock use");
    }
    @Test
    void reportedLostDropsOrReceiptPartialAreNotCountedAsSuccess() {
        CropExecTestSupport.Fixture f = mature();
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 2, 2, 4, 2,
                Map.of(), List.of("r-harvest"), -1, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.PARTIAL, r.status());
        assertEquals(CropExecDiagnostics.DROPS_NOT_STORED, r.code());
        assertEquals("2", r.evidence().get(CropExecEvidence.LOST_AMOUNT));
        assertEquals("2", r.evidence().get(CropExecEvidence.STORED));

        CropExecTestSupport.Fixture partial = mature();
        partial.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.PARTIAL, 1, 0, 2, 1,
                Map.of(), List.of("r-partial"), -1, "");
        InstructionResult p = partial.run(1L);
        assertEquals(InstructionStatus.PARTIAL, p.status());
        assertEquals(CropExecDiagnostics.DROPS_NOT_STORED, p.code());
        assertEquals("1", p.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(1, partial.world.applyCalls);
    }
    @Test
    void unconfirmedLostWindowIsUncertain106NeverReplayedOrCounted() {
        CropExecTestSupport.Fixture f = mature();
        f.world.receipt = CropWorldActions.ActionReceipt.unconfirmed("window-lost", List.of("r-timeout"));
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.UNCERTAIN, r.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, r.code());
        assertEquals("0", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(1, f.world.applyCalls);
        assertEquals(InstructionStatus.UNCERTAIN, f.handler.tick(f.ctx).status());
        assertEquals(1, f.world.applyCalls);
        assertEquals(0, f.stock.settleCalls);
    }
    @Test
    void harvestToolUnknownOrInsufficientFails105BeforeAnyWorldAction() {
        CropExecTestSupport.Fixture unknown = mature();
        unknown.world.tool = new ToolDurabilityGuard.ToolState(true, false, "", -1, 1, 1);
        InstructionResult u = unknown.run(1L);
        assertEquals(InstructionStatus.FAILED, u.status());
        assertEquals(CropExecDiagnostics.TOOL_DURABILITY, u.code());
        assertEquals(0, unknown.world.applyCalls);

        CropExecTestSupport.Fixture worn = mature();
        worn.world.tool = ToolDurabilityGuard.ToolState.observed("test:hoe", 1, 1, 1);
        InstructionResult w = worn.run(1L);
        assertEquals(CropExecDiagnostics.TOOL_DURABILITY, w.code());
        assertEquals("0", w.evidence().get(CropExecEvidence.TOOL_REMAINING));
        assertEquals(0, worn.world.applyCalls);
    }
}
