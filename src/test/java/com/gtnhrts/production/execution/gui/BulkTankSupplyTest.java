package com.gtnhrts.production.execution.gui;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BulkTankSupplyTest {
    @Test void sharedLiquidIsAllowedWhenSolidsLimitTheAssemblerAndItCanBeDrained() {
        assertTrue(FluidGuiHelper.canReturnSurplus(true, true, 0, true, true, false, false, true));
        assertTrue(FluidGuiHelper.canReturnSurplus(true, true, 0, false, false, false, false, true));
        assertFalse(FluidGuiHelper.canReturnSurplus(false, true, 0, true, true, false, false, true));
        assertFalse(FluidGuiHelper.canReturnSurplus(true, false, 0, true, true, false, false, true));
        assertFalse(FluidGuiHelper.canReturnSurplus(true, true, 200, true, true, false, false, true));
        assertFalse(FluidGuiHelper.canReturnSurplus(true, true, 0, true, true, true, false, true));
        assertFalse(FluidGuiHelper.canReturnSurplus(true, true, 0, true, false, false, true, true));
        assertFalse(FluidGuiHelper.canReturnSurplus(true, true, 0, true, true, false, false, false));
    }

    @Test void assemblerReturnsTheVerifiedSurplusBeforeReleasingTheStation() {
        var assembler = WorldStation.gtMachine(new BlockPos3(3492, 63, 675), "gt.recipe.assembler", "Assembler II", 2, 101, 3);
        var wire = ItemKey.of("test:fine_wire");
        var plastic = ItemKey.fluid("molten.polyethylene");
        var recipe = new RecipeStep("example", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler", 1, 3, 60,
                List.of(IngredientSpec.consumed(wire, 8), IngredientSpec.consumed(plastic, 144)),
                null, false, ItemKey.of("test:part"), 1, List.of());
        var stage = new PlannedStage(0, recipe, assembler, 1, 1, Map.of(wire, 8, plastic, 144), List.of(), Set.of());
        var run = new ActiveMachineRun(stage, 0);
        assertTrue(run.hasSolidBatchLimit());
        run.borrowedFluid = plastic.getFluidName();
        run.borrowedMb = 32000 - 144;
        run.returnCarrier = ItemKey.of("test:empty_tank");
        run.collectedOutput = 1;
        assertFalse(run.canReleaseStation());
        run.confirmReturn(31000);
        assertEquals(856, run.borrowedMb);
        assertNotNull(run.returnCarrier);
        assertFalse(run.canReleaseStation());
        run.confirmReturn(856);
        assertNull(run.returnCarrier);
        assertNull(run.borrowedFluid);
        assertTrue(run.canReleaseStation());
    }
}
