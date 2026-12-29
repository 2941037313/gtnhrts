package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class DirectCellFillTest {
    @Test
    void moltenCellsUseTheRegisteredVolumeAndStopAtTheOrderLimit() {
        int[] scale = InGameRecipeSource.CokeOvenBucketPolicy.computeGtTankContainerScale(216, 144, 1);
        assertArrayEquals(new int[] { 2, 3 }, scale);
        assertEquals(3, MachineProcessAction.directFillCount(432, 144, 3, 64));
        assertEquals(1, MachineProcessAction.directFillCount(216, 144, 3, 64));
        assertEquals(0, MachineProcessAction.directFillCount(143, 144, 3, 64));
        assertEquals(2, MachineProcessAction.directFillCount(432, 144, 2, 64));
        assertEquals(1, MachineProcessAction.directFillCount(432, 144, 3, 1));
        assertEquals(0, MachineProcessAction.directFillCount(432, 1000, 1, 1));
    }

    @Test
    void fullInventoryMergesOnlyMatchingFilledCells() {
        assertTrue(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 12, 64, "molten.plastic", 144, "molten.plastic", 432, 144));
        assertFalse(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 12, 64, "molten.plastic", 432, "molten.plastic", 432, 144));
        assertFalse(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 12, 64, "ethylene", 144, "molten.plastic", 432, 144));
    }

    @Test
    void directFillUsesMachineOutputTankButOrdinaryCellOutputDoesNot() {
        ItemKey target = ItemKey.of("gregtech:gt.metaitem.99#fluid=molten.plastic", 874, "熔融聚乙烯单元");
        String id = InGameRecipeSource.CokeOvenBucketPolicy.buildGtTankFillRecipeId(3, true, target.canonicalKey(), 0);
        RecipeStep direct = new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, "gt.recipe.chemicalreactor",
                1, 1, 1, Collections.emptyList(), null, false, target, 3, null);
        RecipeStep canned = new RecipeStep("fluid_can:" + target.canonicalKey(), RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.canner", 1, -1, 1, Collections.emptyList(), null, false, target, 1, null);
        assertEquals("molten.plastic", MachineProcessAction.getActualOutputTankFluid(direct));
        assertNull(MachineProcessAction.getActualOutputTankFluid(canned));
        assertEquals(0, MachineProcessAction.getExpectedOutputTankFluidMb(canned, 1));
    }
}
