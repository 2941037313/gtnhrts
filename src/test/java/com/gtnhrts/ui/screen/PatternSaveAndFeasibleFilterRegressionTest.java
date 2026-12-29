package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 回归测试：
 * ① 另存为样板刷新期间保持当前订单的只读展示树（不闪空帧、不误执行旧计划、切换订单不串树、菜单外点击不穿透）；
 * ② 后台验算 API 继续遵守样板限制。玩家选方始终看到完整的设备分组和本单/保存模式。
 */
class PatternSaveAndFeasibleFilterRegressionTest {
    private static final ItemKey IRON_ORE = ItemKey.of("minecraft:iron_ore", 0, "Iron Ore");
    private static final ItemKey IRON_INGOT = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
    private static final ItemKey IRON_DUST = ItemKey.of("gregtech:gt.metaitem.01", 2032, "Iron Dust");
    private static final ItemKey IRON_PLATE = ItemKey.of("gregtech:gt.metaitem.01", 17032, "Iron Plate");
    private static final ItemKey COPPER_INGOT = ItemKey.of("gregtech:gt.metaitem.01", 11035, "Copper Ingot");

    private static WorldStation furnaceStation(BlockPos3 pos) {
        return new WorldStation(pos, StationType.VANILLA_FURNACE, "vanilla:furnace", "Furnace", 0, -1, -1);
    }

    @Test void quantityRefreshKeepsOnlyAnExistingPartialOrderButtonUntilChecked() {
        assertEquals(0, RecipeWorkspace.displayedSmaller(-1, false, 0));
        assertEquals(0, RecipeWorkspace.displayedSmaller(0, true, 0));
        assertEquals(5, RecipeWorkspace.displayedSmaller(0, true, 5));
        assertEquals(5, RecipeWorkspace.displayedSmaller(-1, false, 5));
        assertEquals(2, RecipeWorkspace.displayedSmaller(2, false, 5));
        assertEquals(0, RecipeWorkspace.displayedSmaller(0, false, 5));
    }

    @Test
    void pendingRefreshKeepsDisplayOnlyPlanForSameOrderAndNeverLeaksAcrossOrders() {
        ProductionQueue queue = new ProductionQueue();
        int idxA = queue.addOrIncrement(IRON_INGOT, null, 2);
        int idxB = queue.addOrIncrement(COPPER_INGOT, null, 2);
        ProductionQueue.QueueEntry orderA = queue.getEntries().get(idxA);
        ProductionQueue.QueueEntry orderB = queue.getEntries().get(idxB);

        RecipeStep smeltIron = new RecipeStep("furnace:iron", RecipeStep.Kind.SMELTING, "vanilla:furnace",
                0, -1, 100, List.of(IngredientSpec.consumed(IRON_ORE, 1)), List.of(), false, IRON_INGOT, 1, List.of());
        WorldStation furnace = furnaceStation(new BlockPos3(1, 64, 1));
        ProductionPlan planA = ProductionPlanner.plan(IRON_INGOT, 2, true, Map.of(IRON_ORE, 4),
                List.of(furnace), k -> k.equals(IRON_INGOT) ? List.of(smeltIron) : List.of(), Map.of());
        assertTrue(planA.success);
        orderA.setLastPlan(planA);

        // 模拟存为样板触发 patternsChanged：orderA.lastPlan 被清空，异步预览处于 pending
        orderA.setLastPlan(null);
        ProductionPlan staleSame = RecipeWorkspace.resolveDisplayPlan(orderA, null, null, true, orderA, planA);
        assertSame(planA, staleSame, "same order during pending refresh must retain previous plan for display");
        assertNull(orderA.getLastPlan(), "stale display plan must NOT be written back to order.lastPlan");

        // 切换到另一个订单时绝不能串用旧订单的展示树
        ProductionPlan switched = RecipeWorkspace.resolveDisplayPlan(orderB, null, null, true, orderA, planA);
        assertNull(switched, "switching to another order must never inherit the previous order's stale plan");

        // 预览结束后若仍无新计划，不再继续展示过时树
        ProductionPlan afterPending = RecipeWorkspace.resolveDisplayPlan(orderA, null, null, false, orderA, planA);
        assertNull(afterPending, "stale display plan must clear once pending refresh finishes");

        // 新计划到达后立即返回新计划
        ProductionPlan refreshed = ProductionPlanner.plan(IRON_INGOT, 2, true, Map.of(),
                List.of(furnace), k -> k.equals(IRON_INGOT) ? List.of(smeltIron) : List.of(), Map.of());
        ProductionPlan live = RecipeWorkspace.resolveDisplayPlan(orderA, null, refreshed, true, orderA, planA);
        assertSame(refreshed, live, "freshly computed plan must take precedence immediately");
    }

    @Test
    void recipeAndContextPopupsConsumeOutsideClicksToPreventClickThrough() {
        LiquidWidgets widgets = new LiquidWidgets();
        RecipeStep smelt = new RecipeStep("furnace:iron", RecipeStep.Kind.SMELTING, "vanilla:furnace",
                0, -1, 100, List.of(IngredientSpec.consumed(IRON_ORE, 1)), List.of(), false, IRON_INGOT, 1, List.of());
        RecipeMenuRow row = RecipeMenuRow.of(smelt, null);
        boolean[] selected = {false};
        boolean[] editing = {false};

        var recipe = LiquidWidgets.MenuOption.recipe(row, false, () -> selected[0] = true);
        var materials = LiquidWidgets.MenuOption.action("改用料", RtsIcons.Icon.EDIT, false, () -> editing[0] = true);
        widgets.openRecipeMenu("recipe_choices", 100, 100, "Iron Ingot", List.of(materials), List.of(recipe));
        assertTrue(widgets.isPopupOpen("recipe_choices"));

        // 菜单外点击关闭弹出层，并必须吞掉本次点击（返回 true）避免穿透到下方终端标签页
        boolean consumed = widgets.handleMouseClicked(5, 5, 0);
        assertTrue(consumed, "outside click on recipe menu must be consumed to prevent click-through");
        assertFalse(widgets.isPopupOpen(), "outside click must close the recipe popup");
        assertFalse(selected[0], "outside click must not trigger a recipe row");
        assertFalse(editing[0], "outside click must not open the material editor");

        // 无锚点上下文菜单同样吞掉外部点击
        widgets.openContextMenu("ctx", 120, 120, "Menu", List.of(LiquidWidgets.MenuOption.action("选项A", null, false, () -> {})));
        assertTrue(widgets.handleMouseClicked(5, 5, 0),
                "outside click on context menu must also be consumed");
        assertFalse(widgets.isPopupOpen());
    }

    @Test
    void materialMenuCarriesTheActualFluidItsVolumeAndSelection() {
        ItemKey solder = ItemKey.fluid("molten.solderingalloy", "Soldering alloy");
        boolean[] triggered = {false};
        var option = LiquidWidgets.MenuOption.material(solder, "144 L", true, () -> triggered[0] = true);
        assertSame(solder, option.material);
        assertEquals(solder.displayName, option.label);
        assertEquals("144 L", option.subLabel);
        assertTrue(option.selected);
        assertNull(option.recipe);
        var widgets = new LiquidWidgets();
        widgets.openContextMenu("editor_material", 100, 100, "Choose fluid", List.of(option));
        assertTrue(widgets.handleMouseClicked(5, 5, 0));
        assertFalse(triggered[0]);
        assertFalse(widgets.isPopupOpen());
    }

    @Test
    void inventoryPatternFilterKeepsRealStockAndNeverDuplicatesAProduct() {
        var stock = Map.of(IRON_PLATE, 16, IRON_DUST, 32);
        var patterns = Map.of(IRON_PLATE.canonicalKey(), IRON_PLATE, COPPER_INGOT.canonicalKey(), COPPER_INGOT);
        var searchHits = List.of(IRON_ORE, IRON_PLATE, COPPER_INGOT);
        var allPatterns = TerminalCatalog.rows(stock, patterns, searchHits, "", TerminalCatalog.Filter.PATTERNS,
                TerminalCatalog.Sort.COUNT);
        assertEquals(List.of(new TerminalCatalog.Row(IRON_PLATE, 16, true),
                new TerminalCatalog.Row(COPPER_INGOT, 0, true)), allPatterns);
        assertEquals(List.of(allPatterns.get(0)), TerminalCatalog.rows(stock, patterns, searchHits, "",
                TerminalCatalog.Filter.PATTERNS, TerminalCatalog.Sort.COUNT, true, false));
        assertTrue(TerminalCatalog.rows(stock, patterns, List.of(), "no-such-pattern",
                TerminalCatalog.Filter.PATTERNS, TerminalCatalog.Sort.COUNT).isEmpty());
    }

    @Test
    void feasibleFilterHonorsInventoryStationsAndForcePatternRestrictions() {
        RecipeStep smeltOre = new RecipeStep(
                "furnace:" + IRON_ORE.canonicalKey() + "->" + IRON_INGOT.canonicalKey(),
                RecipeStep.Kind.SMELTING, "vanilla:furnace",
                0, -1, 100, List.of(IngredientSpec.consumed(IRON_ORE, 1)), List.of(), false, IRON_INGOT, 1, List.of());
        RecipeStep smeltDust = new RecipeStep(
                "furnace:" + IRON_DUST.canonicalKey() + "->" + IRON_INGOT.canonicalKey(),
                RecipeStep.Kind.SMELTING, "vanilla:furnace",
                0, -1, 100, List.of(IngredientSpec.consumed(IRON_DUST, 1)), List.of(), false, IRON_INGOT, 1, List.of());
        RecipeStep bendPlate = new RecipeStep("gt:bender:plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender",
                1, 1, 40, List.of(IngredientSpec.consumed(IRON_INGOT, 1)), List.of(), false, IRON_PLATE, 1, List.of());

        List<RecipeStep> all = List.of(smeltOre, smeltDust, bendPlate);
        IRecipeSource source = k -> all.stream().filter(r -> r.primaryOutput.equals(k)).toList();

        WorldStation furnace = furnaceStation(new BlockPos3(1, 64, 1));
        WorldStation bender = new WorldStation(new BlockPos3(3, 64, 1), StationType.GT_SINGLEBLOCK,
                "gt.recipe.bender", "Bender", 1, -1, -1);

        // 库存只有铁矿，没有铁粉 -> 只有 smeltOre 可合成
        Map<ItemKey, Integer> stockOreOnly = Map.of(IRON_ORE, 4);
        List<ProductionPlan.PlannedStage> normalStages = new ArrayList<>();
        CraftingUiApi.collectFeasibleStages(IRON_INGOT, 2, IRON_INGOT, 2, stockOreOnly,
                List.of(furnace), source, Map.of(), null, new BlockPos3(0, 64, 0), () -> false, normalStages::add);
        assertEquals(1, normalStages.size());
        assertEquals(smeltOre.recipeId, normalStages.get(0).recipe.recipeId);

        // 强制使用样板模式：通过 ProductionQueue.setRequiresPatterns(true) 获取有效 pins；
        // 当中间产物铁锭没有保存样板时，即使库存有铁矿也不能偷偷绕过强制样板把铁板算作当前可合成！
        ProductionQueue strictQueue = new ProductionQueue();
        strictQueue.setRequirePatterns(true);
        int plateIdx = strictQueue.addOrIncrement(IRON_PLATE, null, 1);
        ProductionQueue.QueueEntry plateEntry = strictQueue.getEntries().get(plateIdx);
        Map<String, String> strictWithoutIngotPattern = strictQueue.getEffectivePinnedRecipes(plateEntry);
        List<ProductionPlan.PlannedStage> blockedByForcePattern = new ArrayList<>();
        CraftingUiApi.collectFeasibleStages(IRON_PLATE, 1, IRON_PLATE, 1, stockOreOnly,
                List.of(furnace, bender), source, strictWithoutIngotPattern, null, new BlockPos3(0, 64, 0),
                () -> false, blockedByForcePattern::add);
        assertTrue(blockedByForcePattern.isEmpty(),
                "force-pattern mode must not bypass missing intermediate pattern when filtering feasible recipes");

        // 为中间产物铁锭补齐样板后，铁板的卷板机配方即可通过筛选
        strictQueue.pinRecipe(IRON_INGOT, PinnedRecipeSpec.encodeIndexedChoice(smeltOre));
        Map<String, String> strictWithIngotPattern = strictQueue.getEffectivePinnedRecipes(plateEntry);
        List<ProductionPlan.PlannedStage> allowedWithPattern = new ArrayList<>();
        CraftingUiApi.collectFeasibleStages(IRON_PLATE, 1, IRON_PLATE, 1, stockOreOnly,
                List.of(furnace, bender), source, strictWithIngotPattern, null, new BlockPos3(0, 64, 0),
                () -> false, allowedWithPattern::add);
        assertEquals(1, allowedWithPattern.size());
        assertEquals(bendPlate.recipeId, allowedWithPattern.get(0).recipe.recipeId);
    }
}
