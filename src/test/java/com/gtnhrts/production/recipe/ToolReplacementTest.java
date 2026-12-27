package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ToolReplacementTest {
    private static final ItemKey OLD = ItemKey.of("TConstruct:pickaxe#tic=3,0,0", 0, "矿镐 | 甲+乙");
    private static final ItemKey MID = ItemKey.of("TConstruct:pickaxe#tic=2,0,0");
    private static final ItemKey NEW = ItemKey.of("TConstruct:pickaxe#tic=2,2,0");
    private static final ItemKey HEAD = ItemKey.of("TConstruct:pickaxeHead", 2, "铁镐头");
    private static final ItemKey ROD = ItemKey.of("TConstruct:toolRod", 2);
    private static final ToolReplacement FIRST = new ToolReplacement(OLD, HEAD, MID, "a", "b", 2, 0);
    private static final ToolReplacement NEXT = new ToolReplacement(MID, ROD, NEW, "b", "c", 2, 0);
    private static final List<WorldStation> STATIONS = List.of(WorldStation.ticToolStation(new BlockPos3(2, 64, 0)));
    private static final Map<String, String> PINS = Map.of(MID.canonicalKey(), FIRST.recipeId(),
            NEW.canonicalKey(), NEXT.recipeId());

    // 即使旧工具和新工具都能单独造出来，换件也不应走这些配方。
    private static final IRecipeSource ASSEMBLY = key -> !key.registryId.contains("#tic=") ? List.of()
            : List.of(new RecipeStep("assemble", RecipeStep.Kind.TIC_TOOL_ASSEMBLY, "tconstruct:tool_station",
                    0, -1, 5, List.of(IngredientSpec.consumed(ROD, 1)), List.of(), false, key, 1, List.of()));

    private static ProductionPlan plan(Map<ItemKey, Integer> stock, Map<String, String> pins) {
        return ProductionPlanner.plan(NEW, 1, true, stock, STATIONS, ASSEMBLY, pins);
    }

    @Test
    void usesOriginalAndOnlyChangedParts() {
        var plan = plan(Map.of(OLD, 1, HEAD, 1, ROD, 1), PINS);
        assertTrue(plan.success, plan.summary);
        assertEquals(List.of(FIRST.recipeId(), NEXT.recipeId()),
                plan.stages.stream().map(s -> s.recipe.recipeId).toList());
        assertEquals(Map.of(OLD, 1, HEAD, 1), plan.stages.get(0).consumedInputs);
        assertEquals(Map.of(MID, 1, ROD, 1), plan.stages.get(1).consumedInputs);
    }

    @Test
    void oldToolOrPartMissingNeverFallsBackToAssembly() {
        assertFalse(plan(Map.of(ROD, 5, HEAD, 1), PINS).success);
        assertFalse(plan(Map.of(OLD, 1, ROD, 5), PINS).success);
        assertFalse(plan(Map.of(OLD, 1, ROD, 5), Map.of(NEW.canonicalKey(), "tic_replace:bad")).success);
        assertTrue(plan(Map.of(ROD, 5), Map.of()).success);
    }

    @Test
    void alreadyReplacedPartCanResumeOnForge() {
        var plan = ProductionPlanner.plan(NEW, 1, true, Map.of(MID, 1, ROD, 1),
                List.of(WorldStation.ticToolForge(new BlockPos3(0, 64, 0))), ASSEMBLY, PINS);
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals(NEXT.recipeId(), plan.stages.get(0).recipe.recipeId);
        assertEquals(2, plan(Map.of(OLD, 1, MID, 1, HEAD, 1, ROD, 1), PINS).stages.size());
    }

    @Test
    void stepsAreOrderLocalImmutableAndCannotMergeWithFreshCrafts() {
        var queue = new ProductionQueue();
        var route = List.of(FIRST, NEXT);
        assertEquals(0, queue.addToolUpgrade(route, null));
        assertEquals(-1, queue.addToolUpgrade(route, null));
        assertEquals(1, queue.addOrIncrement(NEW, null, 2));
        assertEquals(1, queue.setOrAdd(NEW, null, 3));
        var upgrade = queue.getEntries().get(0);
        assertFalse(queue.setCountByEntryId(upgrade.entryId, 2));
        queue.adjustCount(0, 1);
        assertEquals(1, upgrade.previewWithCount(8).getCount());
        assertEquals(PINS, queue.getEffectivePinnedRecipes(upgrade.previewWithCount(8)));
        upgrade.setCount(64);
        upgrade.setRoutePin(NEW, "assemble");
        assertEquals(1, upgrade.getCount());
        assertEquals(PINS, queue.getEffectivePinnedRecipes(upgrade));
        assertEquals(3, queue.getEntries().get(1).getCount());
        assertTrue(queue.getEffectivePinnedRecipes(queue.getEntries().get(1)).isEmpty());
        assertTrue(queue.manualPins().isEmpty());
    }

    @Test
    void resumeUsesTheActualHalfFinishedToolEvenWithSpareOfOldMaterial() {
        var route = ToolReplacement.route(NEW, PINS);
        assertEquals(List.of(FIRST, NEXT), route);
        var spareAndPartlyUpgraded = java.util.Set.of("other", "b");
        assertEquals(0, ToolReplacement.nextStep(route, "", java.util.Set.of("a", "other"), false));
        assertEquals(-1, ToolReplacement.nextStep(route, "", spareAndPartlyUpgraded, false));
        assertEquals(1, ToolReplacement.nextStep(route, "", spareAndPartlyUpgraded, true));
        assertEquals(1, ToolReplacement.nextStep(route, "b", java.util.Set.of("a", "b"), true));
        assertEquals(0, ToolReplacement.nextStep(route, "a", java.util.Set.of("a", "b"), true));
        assertEquals(2, ToolReplacement.nextStep(route, "", java.util.Set.of("c"), true));
        assertEquals(-1, ToolReplacement.nextStep(route, "", java.util.Set.of("other"), true));
    }

    @Test
    void duplicatePartsKeepBothSlotsAcrossRecovery() {
        var secondPlate = new ToolReplacement(OLD, HEAD, MID, "a", "b", 3, 17);
        assertEquals(secondPlate, ToolReplacement.read(MID, secondPlate.recipeId()));
        assertThrows(IllegalArgumentException.class, () -> new ToolReplacement(OLD, HEAD, MID, "a", "b", 1, 17));
        assertThrows(IllegalArgumentException.class, () -> new ToolReplacement(OLD, HEAD, MID, "a", "b", 2, 36));
    }

    @Test
    void recoveryKeepsNamesAndChecksTheOrderOfParts() {
        var saved = ToolReplacement.read(MID, FIRST.recipeId());
        assertEquals(FIRST, saved);
        assertEquals(OLD.displayName, saved.original().displayName);
        assertEquals(HEAD.displayName, saved.part().displayName);
        var wrong = new ToolReplacement(MID, ROD, NEW, "different", "c", 2, 0);
        assertFalse(plan(Map.of(OLD, 1, HEAD, 1, ROD, 1),
                Map.of(MID.canonicalKey(), FIRST.recipeId(), NEW.canonicalKey(), wrong.recipeId())).success);
    }
}
