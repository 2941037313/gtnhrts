package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.crops.exec.*;
import com.gtnhrts.rts.addons.crops.model.*;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import com.gtnhrts.rts.api.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ClearHandlerTest {
    private static CropExecTestSupport.Fixture fixture() {
        CropExecTestSupport.Fixture f = new CropExecTestSupport.Fixture(CropExecKinds.CLEAR);
        f.world.tool = ToolDurabilityGuard.ToolState.observed("test:shovel", 10, 2, 1);
        f.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1")
                .plant(true, true, true, false, false, CropTestFixtures.sp("tomato")).build());
        return f;
    }
    @Test
    void plannedClearWithReadableSafeShovelRecordsClearedAndToolRemaining() {
        CropExecTestSupport.Fixture f = fixture();
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 1, 0, 0, 0,
                Map.of(), List.of("r-clear"), -1, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.COMPLETED, r.status(), r.toString());
        assertEquals("", r.code());
        assertEquals("1", r.evidence().get(CropExecEvidence.CLEARED));
        assertEquals("8", r.evidence().get(CropExecEvidence.TOOL_REMAINING));
        assertEquals("1", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(1, f.world.applyCalls);
        assertEquals("clear", f.world.lastArgs.kind().substring(6));
    }
    @Test
    void allowShovelFalseOrMissingToolInterfaceFailsClosedWithoutAction() {
        CropExecTestSupport.Fixture denied = fixture();
        Instruction deniedIns = new Instruction(CropExecTestSupport.IID, CropExecTestSupport.TASK,
                CropExecKinds.CLEAR, Map.of("fieldId", "field-1", "pos", "0:1,64,1", "reason", "replant",
                "allowShovel", "false"), InstructionPolicy.world(100, true));
        InstructionResult d = denied.handler.begin(denied.ctx, deniedIns);
        assertEquals(InstructionStatus.FAILED, d.status());
        assertEquals(CropExecDiagnostics.MATERIAL_UNAVAILABLE, d.code());
        assertEquals(0, denied.world.applyCalls);

        CropExecTestSupport.Fixture none = fixture();
        none.world.tool = ToolDurabilityGuard.ToolState.none();
        InstructionResult n = none.run(1L);
        assertEquals(InstructionStatus.FAILED, n.status());
        assertEquals(CropExecDiagnostics.TOOL_DURABILITY, n.code());
        assertEquals(0, none.world.applyCalls);
    }
    @Test
    void unreadableWornOrWouldBreakToolFails105NoDestructiveAction() {
        for (ToolDurabilityGuard.ToolState tool : List.of(
                new ToolDurabilityGuard.ToolState(true, false, "test:shovel", -1, 2, 1),
                ToolDurabilityGuard.ToolState.observed("test:shovel", 0, 2, 1),
                ToolDurabilityGuard.ToolState.observed("test:shovel", 2, 2, 1),
                new ToolDurabilityGuard.ToolState(true, true, "test:shovel", 10, 0, 1))) {
            CropExecTestSupport.Fixture f = fixture();
            f.world.tool = tool;
            InstructionResult r = f.run(1L);
            assertEquals(InstructionStatus.FAILED, r.status(), tool.toString());
            assertEquals(CropExecDiagnostics.TOOL_DURABILITY, r.code(), tool.toString());
            assertEquals(0, f.world.applyCalls, tool.toString());
            assertEquals(0, f.stock.reserveCalls);
        }
    }
    @Test
    void receiptThatLeavesToolAtOrBelowThresholdStopsPartial105RetainingConfirmedClear() {
        CropExecTestSupport.Fixture f = fixture();
        f.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.CONFIRMED, 1, 0, 0, 0,
                Map.of(), List.of("r-clear"), 0, "");
        InstructionResult r = f.run(1L);
        assertEquals(InstructionStatus.PARTIAL, r.status());
        assertEquals(CropExecDiagnostics.TOOL_DURABILITY, r.code());
        assertEquals("1", r.evidence().get(CropExecEvidence.CLEARED));
        assertEquals("1", r.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals("0", r.evidence().get(CropExecEvidence.TOOL_REMAINING));
        assertEquals(1, f.world.applyCalls, "confirmed partial destruction is preserved, never rolled back");
    }
    @Test
    void protectedBuildingDisplayOrNonPlannedCellsNeverClearedWithoutShovelAction() {
        CropExecTestSupport.Fixture building = fixture();
        building.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").building(true).build());
        InstructionResult b = building.run(1L);
        assertEquals(InstructionStatus.FAILED, b.status());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, b.code());
        assertEquals(0, building.world.applyCalls);

        CropExecTestSupport.Fixture display = fixture();
        display.world.cells = List.of(CropExecTestSupport.cell("0:1,64,1").displayCrop(true).build());
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, display.run(1L).code());
        assertEquals(0, display.world.applyCalls);

        CropExecTestSupport.Fixture outside = fixture();
        outside.world.planned = false;
        assertEquals(CropExecDiagnostics.NOT_PLANNED_TARGET, outside.run(1L).code());
        assertEquals(0, outside.world.applyCalls);
    }
    @Test
    void unconfirmedOrPartialWithoutConfirmedAmountIsNeverReportedAsClearedOrReplayed() {
        CropExecTestSupport.Fixture unconfirmed = fixture();
        unconfirmed.world.receipt = CropWorldActions.ActionReceipt.unconfirmed("lost-window", List.of("r-lost"));
        InstructionResult u = unconfirmed.run(1L);
        assertEquals(InstructionStatus.UNCERTAIN, u.status());
        assertEquals(CropExecDiagnostics.RECEIPT_UNCONFIRMED, u.code());
        assertEquals("0", u.evidence().get(CropExecEvidence.CONFIRMED_AMOUNT));
        assertEquals(1, unconfirmed.world.applyCalls);
        assertEquals(InstructionStatus.UNCERTAIN, unconfirmed.handler.tick(unconfirmed.ctx).status());
        assertEquals(1, unconfirmed.world.applyCalls);

        CropExecTestSupport.Fixture zero = fixture();
        zero.world.receipt = new CropWorldActions.ActionReceipt(CropWorldActions.Status.PARTIAL, 0, 1, 0, 0,
                Map.of(), List.of("r-zero"), -1, "");
        InstructionResult z = zero.run(1L);
        assertEquals(InstructionStatus.PARTIAL, z.status());
        assertEquals("0", z.evidence().get(CropExecEvidence.CLEARED));
        assertEquals("1", z.evidence().get(CropExecEvidence.LOST_AMOUNT));
        assertEquals(1, zero.world.applyCalls);
    }
}
