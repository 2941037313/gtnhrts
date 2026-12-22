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

    @Test void surplusPourIntoSolidLimitedHatchIsAllowedWhenRemainingFluidCoversOtherHatchesAndStages() {
        // 32,000 L 水槽灌入第 1 个 16,000 L 高炉输入仓（本仓需 6,000 L，第 2 仓需 6,000 L）：余量 16,000 >= 6,000，放行！
        assertTrue(FluidGuiHelper.canAbsorbSurplusInTank(true, false, 16000, 6000, 32000, 6000));
        // 32,000 L 水槽灌入 16,000 L 仓后，剩余 16,000 L 仍满足另一仓 6,000 L + 后续工序 10,000 L
        assertTrue(FluidGuiHelper.canAbsorbSurplusInTank(true, false, 16000, 6000, 32000, 16000));
        // 18,000 L 水槽灌入 16,000 L 仓后只剩 2,000 L < 另一仓 6,000 L，必须拒绝以免饿死第二仓！
        assertFalse(FluidGuiHelper.canAbsorbSurplusInTank(true, false, 16000, 6000, 18000, 6000));
        // 纯流体配方（无固体限产）禁止超量倾倒
        assertFalse(FluidGuiHelper.canAbsorbSurplusInTank(false, false, 16000, 6000, 32000, 0));
        // 多流体反应禁止超量倾倒
        assertFalse(FluidGuiHelper.canAbsorbSurplusInTank(true, true, 16000, 6000, 32000, 0));
    }

    @Test void preHatchDecantSkipsWhenSolidLimitedTankCoversHatchAndRemainingStages() {
        // 4连工业高炉 2 号仓：本仓需 16,000 L，HV 仓容 24,000 L / EV 仓容 32,000 L，量子缸余 64,000 L，第二批还需 32,000 L
        assertTrue(FluidGuiHelper.shouldSkipPreHatchDecant(false, true, false, 16000, 24000, 64000, 64000, 32000));
        assertTrue(FluidGuiHelper.shouldSkipPreHatchDecant(false, true, false, 16000, 32000, 64000, 64000, 32000));
        // 若输入仓容量极大（如 64,000 L），一次倒光会饿死第二批 32,000 L -> 必须分装
        assertFalse(FluidGuiHelper.shouldSkipPreHatchDecant(false, true, false, 16000, 64000, 64000, 64000, 32000));
        // 纯流体或多流体配方 -> 不可跳过分装
        assertFalse(FluidGuiHelper.shouldSkipPreHatchDecant(false, false, false, 16000, 24000, 64000, 64000, 32000));
        assertFalse(FluidGuiHelper.shouldSkipPreHatchDecant(false, true, true, 16000, 24000, 64000, 64000, 32000));
        // 已有 <= 分配量的小容器 -> 直接跳过分装
        assertTrue(FluidGuiHelper.shouldSkipPreHatchDecant(true, false, true, 16000, 64000, 64000, 64000, 32000));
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
