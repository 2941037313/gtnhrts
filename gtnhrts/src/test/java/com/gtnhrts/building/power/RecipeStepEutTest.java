package com.gtnhrts.building.power;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** RecipeStep.eut：默认 -1、withEut 不可变拷贝、与 euToTier/PowerDemand 超频口径一致。 */
class RecipeStepEutTest {
    private static RecipeStep sample() {
        ItemKey plate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "Iron Plate");
        ItemKey ingot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        return new RecipeStep("r1", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender", 1, 1, 40,
                Collections.singletonList(IngredientSpec.consumed(ingot, 1)), Collections.emptyList(),
                false, plate, 1, Collections.emptyList());
    }

    @Test
    void defaultEutIsUnknownAndOldConstructorsUnaffected() {
        RecipeStep step = sample();
        assertEquals(-1L, step.eut);
        assertEquals(1, step.minTier);
        assertEquals(40, step.durationTicks);
        assertEquals(1, step.requiredCircuit);
    }

    @Test
    void withEutReturnsCopyPreservingEverythingElse() {
        RecipeStep original = sample();
        RecipeStep with = original.withEut(30);
        assertEquals(30L, with.eut);
        assertEquals(-1L, original.eut, "original must stay immutable");
        assertEquals(original.recipeId, with.recipeId);
        assertEquals(original.kind, with.kind);
        assertEquals(original.machineId, with.machineId);
        assertEquals(original.minTier, with.minTier);
        assertEquals(original.requiredCircuit, with.requiredCircuit);
        assertEquals(original.durationTicks, with.durationTicks);
        assertEquals(original.inputs, with.inputs);
        assertEquals(original.primaryOutput, with.primaryOutput);
        assertEquals(original.primaryOutputCount, with.primaryOutputCount);
        // 0 是合法 EU/t；负数归一为 -1（未知）
        assertEquals(0L, with.withEut(0).eut);
        assertEquals(-1L, with.withEut(-7).eut);
        // 再次 withEut 覆盖旧值
        assertEquals(77L, with.withEut(77).eut);
    }

    @Test
    void recipeEutFlowsIntoPowerDemandOverclock() {
        RecipeStep step = sample().withEut(30);
        BlockPos3 pos = new BlockPos3(1, 2, 3);
        int recipeTier = RecipeStep.euToTier((int) step.eut);
        assertEquals(1, recipeTier);
        // LV 机器：30 EU/t、32V、1A
        PowerDemand lv = PowerDemand.fromRecipe(pos, "bender", 1, recipeTier, step.eut, step.recipeId);
        assertEquals(30L, lv.euPerTick);
        assertEquals(32, lv.effectiveVoltage());
        assertEquals(1, lv.amps);
        assertFalse(lv.estimated);
        assertEquals("recipe:r1", lv.demandSource);
        // MV 机器：超频一次 ×4 = 120 EU/t、128V、1A
        PowerDemand mv = PowerDemand.fromRecipe(pos, "bender", 2, recipeTier, step.eut, step.recipeId);
        assertEquals(120L, mv.euPerTick);
        assertEquals(128, mv.effectiveVoltage());
        assertEquals(1, mv.amps);
        // 200 EU/t 的 MV 档配方放入 HV：×4 = 800 EU/t、512V → ceil(800/512)=2A
        PowerDemand hv = PowerDemand.fromRecipe(pos, "bender", 3, 2, 200, "r2");
        assertEquals(800L, hv.euPerTick);
        assertEquals(2, hv.amps);
        // 估算 fallback 与实测需求可区分
        assertNotEquals(PowerDemand.fallback(pos, "m", 2).euPerTick, mv.euPerTick);
        assertFalse(sameInstance(step, step.withEut(30)));
    }

    private static boolean sameInstance(Object a, Object b) {
        return a == b;
    }
}
