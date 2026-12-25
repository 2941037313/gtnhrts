package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StorageUpgradePlanTest {
    private static final ItemKey UPGRADE = ItemKey.of("JABBA:upgradeCore", 0, "存储升级");
    private static final ItemKey BARREL = ItemKey.of("JABBA:barrel", 0, "更好的桶");
    private static final ItemKey DRAWER = ItemKey.of("StorageDrawers:fullDrawers1", 0, "抽屉");
    private static final ItemKey PISTON = ItemKey.of("gregtech:gt.metaitem.01", 32640, "电动活塞（LV）");
    private static final ItemKey PLANK = ItemKey.of("minecraft:planks", 0);
    private static final ItemKey MOTOR = ItemKey.of("gregtech:gt.metaitem.01", 32600);
    private static final ItemKey PLATE = ItemKey.of("test:steel_plate");
    private static final ItemKey CABLE = ItemKey.of("test:tin_cable");
    private static final ItemKey ROD = ItemKey.of("test:steel_rod");
    private static final ItemKey GEAR = ItemKey.of("test:steel_gear");
    private final List<WorldStation> stations = List.of(
            WorldStation.craftingStation(new BlockPos3(-19, 66, -32), "工作台"),
            WorldStation.gtMachine(new BlockPos3(-21, 66, -32), "gt.recipe.assembler", "基础组装机", 1, 1, 2));
    private final Map<ItemKey, Integer> stock = new LinkedHashMap<>(Map.of(
            PLATE, 3, ROD, 2, CABLE, 2, MOTOR, 1, GEAR, 1));

    private List<RecipeStep> recipes(ItemKey target) {
        if (UPGRADE.equals(target)) return List.of(new RecipeStep("upgrade", RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.assembler", 1, 2, 1200, List.of(IngredientSpec.consumed(BARREL, 1),
                IngredientSpec.consumed(PISTON, 1), IngredientSpec.circuit(2)), List.of(), false, UPGRADE, 3, List.of()));
        if (PISTON.equals(target)) {
            var plate = IngredientSpec.consumed(PLATE, 1);
            var rod = IngredientSpec.consumed(ROD, 1);
            var cable = IngredientSpec.consumed(CABLE, 1);
            var motor = IngredientSpec.consumed(MOTOR, 1);
            var gear = IngredientSpec.consumed(GEAR, 1);
            return List.of(new RecipeStep("lv-piston", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                    0, -1, 1, List.of(IngredientSpec.consumed(PLATE, 3), IngredientSpec.consumed(ROD, 2),
                    IngredientSpec.consumed(CABLE, 2), motor, gear),
                    List.of(plate, plate, plate, cable, rod, gear, cable, rod, motor), true, PISTON, 1, List.of()));
        }
        if (BARREL.equals(target)) return List.of(new RecipeStep("make-barrel", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1, List.of(IngredientSpec.consumed(PLANK, 8)),
                List.of(), true, BARREL, 1, List.of()));
        return List.of();
    }

    @Test void existingBarrelIsReservedForTheAssemblerAndVisibleInTheTree() {
        stock.put(BARREL, 1);
        var plan = ProductionPlanner.plan(UPGRADE, 1, stock, stations, this::recipes);
        assertTrue(plan.success, plan.summary);
        assertEquals(List.of(PISTON, UPGRADE), plan.stages.stream().map(s -> s.recipe.primaryOutput).toList());
        assertEquals(1, plan.baseResourcesUsed.get(BARREL));
        assertTrue(plan.rootTree.children.stream().anyMatch(c -> BARREL.equals(c.item) && c.fromStockCount == 1));
        var assembler = plan.stages.get(1);
        assertEquals(3, assembler.expectedOutputCount);
        assertEquals(Map.of(BARREL, 1, PISTON, 1), assembler.consumedInputs);
        assertEquals(2, assembler.recipe.requiredCircuit);
        assertTrue(assembler.dependsOn.contains(0));
    }

    @Test void missingBarrelRequiresAnotherStageOrBlocksTheOrder() {
        stock.put(DRAWER, 1);
        var blocked = ProductionPlanner.plan(UPGRADE, 1, stock, stations, this::recipes);
        assertFalse(blocked.success, blocked.summary);
        assertTrue(blocked.missing.stream().anyMatch(m -> PLANK.equals(m.item) || BARREL.equals(m.item)));
        stock.put(PLANK, 8);
        var plan = ProductionPlanner.plan(UPGRADE, 1, stock, stations, this::recipes);
        assertTrue(plan.success, plan.summary);
        assertEquals(3, plan.stages.size());
        assertTrue(plan.stages.subList(0, 2).stream().anyMatch(s -> BARREL.equals(s.recipe.primaryOutput)));
        assertTrue(plan.stages.get(2).dependsOn.containsAll(List.of(0, 1)));
        assertEquals(Map.of(BARREL, 1, PISTON, 1), plan.stages.get(2).consumedInputs);
        assertEquals(8, plan.baseResourcesUsed.get(PLANK));
    }

    @Test void aRecipeThatActuallyNeedsDrawersOnlyCraftsTheShortfall() {
        // 单独模拟指定抽屉的配方，不能拿截图里另一种容器抵扣。
        var target = ItemKey.of("test:drawer_upgrade");
        var upgrade = new RecipeStep("drawer-upgrade", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, 2, 1200, List.of(IngredientSpec.consumed(DRAWER, 2), IngredientSpec.circuit(2)),
                List.of(), false, target, 1, List.of());
        var drawer = new RecipeStep("drawer", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(PLANK, 8)), List.of(), true, DRAWER, 1, List.of());
        var plan = ProductionPlanner.plan(target, 1, Map.of(BARREL, 1, DRAWER, 1, PLANK, 8), stations,
                key -> target.equals(key) ? List.of(upgrade) : DRAWER.equals(key) ? List.of(drawer) : List.of());
        assertTrue(plan.success, plan.summary);
        assertEquals(List.of(DRAWER, target), plan.stages.stream().map(s -> s.recipe.primaryOutput).toList());
        assertEquals(1, plan.stages.get(0).batches);
        assertEquals(2, plan.stages.get(1).consumedInputs.get(DRAWER));
        assertEquals(1, plan.baseResourcesUsed.get(DRAWER));
        assertFalse(plan.baseResourcesUsed.containsKey(BARREL));
    }
}
