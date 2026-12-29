package com.gtnhrts.world;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BlastFurnacePowerTest {
    private static final BlockPos3 LEFT = new BlockPos3(0, 60, 0);
    private static final BlockPos3 RIGHT = new BlockPos3(2, 60, 2);
    private static final BlockPos3 COMMON = new BlockPos3(1, 60, 2);
    private static final String EBF = "gt.recipe.blastfurnace";
    private static final ItemKey DUST = ItemKey.of("test:gallium_arsenide_dust");
    private static final ItemKey INGOT = ItemKey.of("test:gallium_arsenide_ingot");

    private static int durationAt(int tier, int heat) {
        var furnace = WorldStation.gtMultiblock(LEFT, EBF, "EBF", tier, 1000, heat, false,
                List.of(), List.of(COMMON), List.of(RIGHT), List.of(), List.of());
        var recipe = new RecipeStep("alloy", RecipeStep.Kind.GT_MACHINE, EBF, 2, -1, 1800, false, false,
                800, List.of(IngredientSpec.consumed(DUST, 1)), null, false, INGOT, 1, List.of());
        return WorldStation.estimateDurationTicksOn(furnace, recipe, 1);
    }

    @Test void surplusHeatUpgradesExistingOverclocksOnly() {
        assertEquals(800, durationAt(2, 5400));
        assertEquals(400, durationAt(3, 1801));
        assertEquals(400, durationAt(3, 3599));
        assertEquals(200, durationAt(3, 3600));
        assertEquals(200, durationAt(3, 5400));
        assertEquals(100, durationAt(4, 3600));
        assertEquals(50, durationAt(4, 5400));
    }

    private static MultiblockPower inspect(BlockPos3 controller, int backZ, Set<BlockPos3> hatches) {
        MultiblockPower power = new MultiblockPower();
        MultiblockPower.visitBlastFurnaceBase(controller, 0, backZ, pos -> {
            if (hatches.contains(pos)) power.add(pos, 32, 2);
        });
        return power;
    }

    private static boolean canSmelt(BlockPos3 pos, MultiblockPower power, int heat) {
        int back = LEFT.equals(pos) ? 1 : -1;
        WorldStation machine = WorldStation.gtMultiblock(pos, EBF, "EBF", power.processingTier(), 1000,
                power.blastFurnaceHeat(heat, 1801), false, List.of(),
                List.of(pos.offset(-back, 0, 0)), List.of(pos.offset(0, 0, back)), List.of(), List.of());
        RecipeStep recipe = new RecipeStep("ebf:gaas", RecipeStep.Kind.GT_MACHINE, EBF,
                2, 1, 1200, false, false, 1200, List.of(IngredientSpec.consumed(DUST, 1)),
                List.of(), false, INGOT, 1, List.of());
        return ProductionPlanner.plan(INGOT, 1, Map.of(DUST, 1), List.of(machine),
                key -> key.equals(INGOT) ? List.of(recipe) : List.of()).success;
    }

    @Test
    void oppositeFacingFurnacesCanBothUseTheSharedBottomHatch() {
        // 共墙仓更靠近右炉，左炉同样能使用它来凑齐两个 LV 仓。
        Set<BlockPos3> hatches = Set.of(COMMON, LEFT.offset(0, 0, 2), RIGHT.offset(0, 0, -2));
        assertTrue(canSmelt(LEFT, inspect(LEFT, 1, hatches), 0));
        assertTrue(canSmelt(RIGHT, inspect(RIGHT, -1, hatches), 0));
        assertFalse(canSmelt(LEFT, inspect(LEFT, 1, hatches), 1199));
    }

    @Test
    void singleLvCannotBorrowAPrivateHatchOrCountTheSameHatchTwice() {
        Set<BlockPos3> hatches = Set.of(COMMON, RIGHT.offset(0, 0, -2), COMMON.offset(0, 1, 0));
        MultiblockPower left = inspect(LEFT, 1, hatches);
        left.add(COMMON, 32, 2);
        assertFalse(canSmelt(LEFT, left, 1801));
        assertTrue(canSmelt(RIGHT, inspect(RIGHT, -1, hatches), 1801));
    }

    @Test
    void onlyEightNonControllerBottomPositionsAreEligibleInEveryOrientation() {
        for (int[] dir : new int[][]{{0, 1}, {0, -1}, {1, 0}, {-1, 0}, {0, 0}}) {
            Set<BlockPos3> positions = new HashSet<>();
            MultiblockPower.visitBlastFurnaceBase(LEFT, dir[0], dir[1], positions::add);
            assertEquals(dir[0] == 0 && dir[1] == 0 ? 0 : 8, positions.size());
            assertFalse(positions.contains(LEFT));
            BlockPos3 center = LEFT.offset(dir[0], 0, dir[1]);
            for (BlockPos3 p : positions) {
                assertEquals(LEFT.y, p.y);
                assertTrue(Math.abs(p.x - center.x) <= 1 && Math.abs(p.z - center.z) <= 1);
            }
        }
    }
}
