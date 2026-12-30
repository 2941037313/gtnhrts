package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.screen.LiquidWidgets.MenuOption;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RecipeMenuTest {
    private final ItemKey hammer = ItemKey.of("tool:hammer");
    private final ItemKey stone = ItemKey.of("minecraft:cobblestone");
    private final ItemKey gravel = ItemKey.of("minecraft:gravel");
    private final RecipeStep step = new RecipeStep("gravel", RecipeStep.Kind.CRAFTING_3X3, "crafting", 0, -1, 1,
            List.of(IngredientSpec.tool(List.of(hammer), "hammer"), IngredientSpec.consumed(stone, 1)),
            List.of(), false, gravel, 1, List.of());

    @Test void hammerChoicesStayDistinctFromMenuThroughEightPlateOrder() {
        var reusable = GtCraftTools.Role.HARD_HAMMER.key();
        var disposable = ItemKey.of("gregtech:gt.ggfab.d1", 2, "一次性锻造锤");
        var gold = ItemKey.of("test:gold");
        var plate = ItemKey.of("test:plateGold");
        var tools = IngredientSpec.tool(List.of(disposable, reusable), "hammer");
        var ingot = IngredientSpec.consumed(gold, 1);
        var grid = List.of(tools, ingot, ingot);
        var craft = new RecipeStep("test:plates", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                grid, grid, true, plate, 1, List.of());
        IRecipeSource source = item -> item.equals(plate) ? List.of(craft) : List.of();
        var items = Map.of(gold, 277, reusable.withCraftUses(50), 1);
        var stock = new RecipeStock(items);
        var choices = ProductionPlanner.treeRecipeChoices(plate, source, List.of()).recipes();
        assertEquals(2, choices.size());
        var durable = choices.get(0);
        var first = stock.bill(durable, 8);
        var other = stock.bill(choices.get(1), 8);
        assertEquals(reusable, first.tool().key());
        assertEquals("1/1", first.tool().quantity());
        assertEquals(disposable, other.tool().key());
        assertEquals("0/8", other.tool().quantity());
        var pin = PinnedRecipeSpec.encodeMenuChoice(durable, null, items);
        var plan = ProductionPlanner.plan(plate, 8, true, items, List.of(), source,
                Map.of(plate.canonicalKey(), pin), null, null);
        assertTrue(plan.success, plan.summary);
        assertEquals(List.of(reusable), plan.stages.get(0).requiredTools);
        assertEquals(16, plan.baseResourcesUsed.get(gold));
        assertFalse(plan.baseResourcesUsed.containsKey(disposable));
    }

    @Test void kitTierPickerIncludesIconAndLabelButLeavesToggleAndQuantityButtonsAlone() {
        assertFalse(MultiblockKitSidebar.modelArea(22, 226, false));
        for (int x : List.of(23, 36, 51, 100, 183)) assertTrue(MultiblockKitSidebar.modelArea(x, 226, false));
        assertFalse(MultiblockKitSidebar.modelArea(184, 226, false));
        assertFalse(MultiblockKitSidebar.modelArea(216, 226, false));
        assertTrue(MultiblockKitSidebar.modelArea(216, 226, true));
    }

    @Test void headerReservesFourIconsIndependentOfTranslatedButtonLabels() {
        assertEquals(104, LiquidWidgets.recipeHeaderWidth(180, 4) - LiquidWidgets.recipeHeaderWidth(180, 0));
        assertTrue(LiquidWidgets.recipeHeaderWidth(280, 4) <= 432);
        assertEquals(Icon.EDIT, MenuOption.editInputs(stone, null).icon);
        var on = MenuOption.stock(true, false, null);
        var off = MenuOption.stock(false, false, null);
        assertEquals(Icon.STORAGE, on.icon);
        assertTrue(on.selected);
        assertFalse(off.selected);
        assertEquals("使用库存（已开启）", on.label);
        assertEquals("使用库存（已关闭）", off.label);
        var order = MenuOption.separateOrder(stone, 25, null);
        assertEquals(Icon.QUEUE_ADD, order.icon);
        assertEquals("先做此项 ×25", order.label);
        assertFalse(order.subLabel.isBlank());
        assertEquals(Icon.SAVE, MenuOption.savePattern(false, null).icon);
        assertEquals(Icon.CHECK, MenuOption.savePattern(true, null).icon);
    }

    @Test void matchingMachineHoverHasOneTitleAndOneBill() {
        var dust = ItemKey.of("test:dust", 0, "硼玻璃粉");
        var glass = ItemKey.fluid("molten.glass", "熔融硼玻璃");
        var recipe = new RecipeStep("extract", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor", 0, -1, 24,
                List.of(IngredientSpec.consumed(dust, 1)), List.of(), false, glass, 144, List.of());
        var stock = new RecipeStock(Map.of());
        var row = RecipeMenuRow.compare(recipe, RecipeMenuRow.Equipment.MATCHED, null, stock, 28080);
        var hint = RecipeChoiceGrid.hint(row);
        assertEquals(row.station() + " · 3:54", hint.title());
        assertEquals("硼玻璃粉 0/195 → 熔融硼玻璃 28080 L", hint.details());
        var missing = RecipeMenuRow.compare(recipe, RecipeMenuRow.Equipment.MISSING, null, stock, 28080);
        assertEquals(hint.title() + " · 缺少设备", RecipeChoiceGrid.hint(missing).title());
    }

    @Test void machineGridDoesNotHideEitherSectionOrOverflowThePreviewAtAnyDensity() {
        for (var density : UiDensity.values()) {
            int pitch = density.station + 8, row = pitch + RecipeMenuRow.QUANTITY_HEIGHT + RecipeMenuRow.TIME_HEIGHT;
            for (int width : new int[]{149, 212, 413}) {
                int columns = Math.max(1, width / pitch);
                for (int height : new int[]{91, 150, 316}) {
                    var both = RecipeChoiceGrid.fit(width, height, pitch, density.slot, columns, columns + 1, 100);
                    assertEquals(columns, both.columns());
                    assertEquals(23 + row, both.availableHeight());
                    assertEquals(23 + row * 2, both.missingHeight());
                    assertEquals(46 + row * 3, both.height());
                    assertTrue(both.detail() == 0 || both.detail() + 23 + row <= height);
                    assertTrue(both.rows() <= 3);
                    var absent = RecipeChoiceGrid.fit(width, height, pitch, density.slot, 0, 1, 2);
                    assertEquals(0, absent.availableHeight());
                    assertEquals(23 + row, absent.height());
                    var available = RecipeChoiceGrid.fit(width, height, pitch, density.slot, 1, 0, 2);
                    assertEquals(0, available.missingHeight());
                    assertEquals(23 + row, available.height());
                }
            }
        }
    }

    @Test void fourIngotsBeforeEightThenShorterRuntimeAtTheSameDemand() {
        var stock = new RecipeStock(Map.of(stone, 56, hammer, 1));
        var eight = method(stock, 1, 5);
        var fourSlow = method(stock, 2, 100);
        var fourFast = method(stock, 2, 40);
        assertEquals("56/4", fourFast.recipe.bill().preview().quantity());
        assertEquals(4, fourFast.recipe.bill().consumption());
        assertEquals("0:08", fourFast.recipe.duration());
        assertEquals(List.of(fourFast, fourSlow, eight),
                RecipeChoiceGrid.ordered(List.of(eight, fourSlow, fourFast)));
    }

    @Test void detailStripShowsMaterialNameAndQuantityEvenWithThirteenMatchedRecipes() {
        var ingot = ItemKey.of("test:ingot", 0, "充能合金锭");
        var rod = ItemKey.of("test:rod", 0, "充能合金杆");
        var lathe = new RecipeStep("lathe", RecipeStep.Kind.GT_MACHINE, "lathe", 1, -1, 272,
                List.of(IngredientSpec.consumed(ingot, 1)), List.of(), false, rod, 1, List.of());
        var row = RecipeMenuRow.compare(lathe, RecipeMenuRow.Equipment.MATCHED, null, new RecipeStock(Map.of(ingot, 56)), 8);
        assertEquals("充能合金锭", row.inputs().get(0).label());
        assertEquals("56/8", row.inputs().get(0).material().quantity());
        for (var density : UiDensity.values()) {
            var layout = RecipeChoiceGrid.fit(378, 220, density.station + 8, density.slot, 13, 0, 1);
            assertEquals(1, layout.rows());
            assertTrue(layout.detail() + 23 + layout.rowPitch() <= 220);
        }
    }

    private LiquidWidgets.MenuOption method(RecipeStock stock, int output, int ticks) {
        var recipe = new RecipeStep("method" + ticks, RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe", 0, -1, ticks,
                step.inputs, List.of(), false, gravel, output, List.of());
        var row = RecipeMenuRow.compare(recipe, RecipeMenuRow.Equipment.MATCHED, null, stock, 8);
        return LiquidWidgets.MenuOption.recipe(row, false, () -> {});
    }

    @Test void stockForNineGarnetsMeansFiveMissingAndTwoOfFiveOreInStock() {
        var node = new RecipeTreeNode(gravel, 9, 4, 5, step, null, 5, false, false, "", List.of());
        var snapshot = Map.of(stone, 2, hammer, 1, gravel, 4);
        var row = RecipeMenuRow.compare(step, RecipeMenuRow.Equipment.MATCHED, null,
                new RecipeStock(snapshot), RecipeStock.demand(node, false));
        assertEquals(9, RecipeStock.demand(node, true), "Ordering more products must not count old products");
        assertEquals(5, row.bill().batches());
        assertEquals("2/5", row.bill().preview().quantity());
        assertEquals(stone, row.bill().preview().key(), "The ore takes precedence over the tool");
        assertEquals("1/1", row.inputs().get(0).material().quantity());
        assertEquals(RecipeStock.Supply.PARTIAL, row.bill().supply());
        assertEquals("5", row.output().badge());
        assertEquals(64, RecipeStock.count(Map.of(stone, 64), RecipeTreeNode.fromStock(stone, 1, false).item));
        assertEquals("64/1", new RecipeStock(Map.of(stone, 64)).bill(step, 1).preview().quantity());
    }

    @Test void listUsesWholeBatchesAndNeverSpendsTheSameMaterialTwice() {
        var liquid = ItemKey.fluid("glass", "Glass");
        var recipe = new RecipeStep("slab", RecipeStep.Kind.GT_MACHINE, "press", 0, 2, 1,
                List.of(IngredientSpec.circuit(2), IngredientSpec.consumedAny(List.of(gravel, stone), 1, "stone"),
                        IngredientSpec.consumed(gravel, 1), IngredientSpec.consumed(liquid, 36)),
                List.of(), false, ItemKey.of("test:slab"), 2, List.of());
        var bill = new RecipeStock(Map.of(stone, 2, gravel, 3, liquid, 108)).bill(recipe, 5);
        assertEquals(3, bill.batches());
        assertEquals(3, bill.inputs().size());
        assertEquals(stone, bill.preview().key());
        assertEquals("2/3", bill.inputs().get(0).quantity());
        assertEquals("3/3", bill.inputs().get(1).quantity());
        assertEquals("108/108L", bill.inputs().get(2).quantity());
        assertEquals(RecipeStock.Supply.PARTIAL, bill.supply());
        var exact = new RecipeStock(Map.of(gravel, 6, liquid, 108)).bill(recipe, 5);
        assertEquals(RecipeStock.Supply.ENOUGH, exact.supply());
        assertEquals(Integer.MAX_VALUE, RecipeStock.multiply(1000, 3_000_000));
    }

    @Test void equipmentAndMaterialsSortWithoutChangingTheChosenRecipeOrItsAction() {
        var matched = RecipeMenuRow.Equipment.MATCHED;
        var unavailable = RecipeMenuRow.Equipment.MISSING;
        var full = new RecipeStock(Map.of(stone, 5, hammer, 1));
        var some = new RecipeStock(Map.of(stone, 2));
        var none = new RecipeStock(Map.of());
        boolean[] called = {false};
        var absent = LiquidWidgets.MenuOption.recipe(RecipeMenuRow.compare(step, unavailable, null, full, 5), false, () -> {});
        var empty = LiquidWidgets.MenuOption.recipe(RecipeMenuRow.compare(step, matched, null, none, 5), false, () -> {});
        var chosen = LiquidWidgets.MenuOption.recipe(RecipeMenuRow.compare(step, matched, null, some, 5), true, () -> called[0] = true);
        var ready = LiquidWidgets.MenuOption.recipe(RecipeMenuRow.compare(step, matched, null, full, 5), false, () -> {});
        var tie = LiquidWidgets.MenuOption.recipe(RecipeMenuRow.compare(step, matched, null, full, 5), false, () -> {});
        var rows = RecipeChoiceGrid.ordered(List.of(empty, chosen, ready, tie, absent));
        assertEquals(List.of(ready, tie, chosen, empty, absent), rows);
        assertTrue(rows.get(2).selected);
        assertFalse(called[0]);
        rows.get(2).onSelect.run();
        assertTrue(called[0]);
    }

    @Test void singleCraftAndPlannedBatchAreDistinct() {
        var row = RecipeMenuRow.of(step, null);
        assertEquals("◇", row.inputs().get(0).badge());
        assertEquals(stone, row.inputs().get(1).key());
        assertEquals("", row.output().badge());
        var stage = new ProductionPlan.PlannedStage(0, step, null, 9, 9, Map.of(stone, 9), List.of(hammer));
        var batch = RecipeMenuRow.of(step, stage);
        assertEquals("9", batch.inputs().get(0).badge());
        assertEquals(hammer, batch.inputs().get(1).key());
        assertEquals("9", batch.output().badge());
        assertTrue(batch.height(104) > batch.height(321));
    }

    @Test void platePreviewAndAutomaticIronChoiceAgreeWithoutReplacingExplicitMaterials() {
        var ic2 = plate("IC2:itemPlates", 4, "plateIron");
        var gt = plate("gregtech:gt.metaitem.01", 17, "plateIron");
        var wrought = plate("gregtech:gt.metaitem.01", 18, "plateWroughtIron");
        var deadCopper = plate("IC2:itemPlates", 0, "plateCopper");
        var copper = plate("gregtech:gt.metaitem.01", 19, "plateCopper");
        var recipe = new RecipeStep("device", RecipeStep.Kind.CRAFTING_2X2, "crafting", 0, -1, 1,
                List.of(IngredientSpec.consumedAny(List.of(ic2, wrought, gt), 1, "iron"),
                        IngredientSpec.consumedAny(List.of(deadCopper, copper), 1, "copper")),
                List.of(), false, gravel, 1, List.of());
        var row = RecipeMenuRow.of(recipe, null);
        assertEquals(gt, IngredientSpec.consumedAny(List.of(wrought, ic2, gt), 1, "iron").displayAlternative());
        var any = plate("IC2:itemPlates", 1, "plateAnyIron");
        var grade = plate("gregtech:gt.metaitem.01", 18, "plateAnyIron");
        assertEquals(any, IngredientSpec.consumedAny(List.of(any, grade), 1, "any").displayAlternative());
        assertEquals(gt, row.inputs().get(0).key());
        assertEquals(copper, row.inputs().get(1).key());
        var pin = PinnedRecipeSpec.encodeMenuChoice(recipe, null);
        var selected = PinnedRecipeSpec.narrowStepToPinnedInputs(recipe, pin);
        assertEquals(List.of(gt), selected.inputs.get(0).alternatives);
        assertEquals(List.of(deadCopper, copper), selected.inputs.get(1).alternatives);
        var manual = PinnedRecipeSpec.encodeWithFocusedInputs(recipe, List.of(
                PinnedRecipeSpec.SlotInput.single(ic2, 1), PinnedRecipeSpec.SlotInput.single(deadCopper, 1)));
        var locked = PinnedRecipeSpec.narrowStepToPinnedInputs(recipe, manual);
        assertEquals(ic2, RecipeMenuRow.of(locked, null).inputs().get(0).key());
        assertEquals(deadCopper, RecipeMenuRow.of(locked, null).inputs().get(1).key());
    }

    private static ItemKey plate(String registry, int meta, String ore) {
        return new ItemKey(registry, meta, ore, java.util.Set.of(ore));
    }

    @Test void circuitAppearsOnceAndFluidHasExactTooltip() {
        var mix = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, "mixer", 2, 7, 20,
                List.of(IngredientSpec.circuit(7), IngredientSpec.consumed(ItemKey.fluid("water"), 1000)),
                List.of(), false, ItemKey.fluid("coolant"), 1250, List.of());
        var row = RecipeMenuRow.of(mix, null);
        assertEquals(2, row.inputs().size());
        assertEquals(ItemKey.of("gregtech:gt.integrated_circuit", 7), row.inputs().get(0).key());
        assertTrue(row.inputs().get(0).badge().isEmpty());
        assertFalse(row.inputs().get(0).tooltip().contains("#"));
        assertEquals(ItemKey.of("gregtech:gt.integrated_circuit", 3), RecipeMenuRow.Cell.circuit(3).key());
        assertEquals("1kL", row.inputs().get(1).badge());
        assertEquals("1.2kL", row.output().badge());
        assertTrue(row.output().tooltip().contains("1250 L"));
    }

    @Test void inventoryHitTestIncludesEmptySlotsAndSeparatesHotbar() {
        for (int size : new int[] {28, 37}) {
            var grid = new TerminalInventoryGrid(14, 35, size);
            for (int cell = 0; cell < 36; cell++) {
                int x = grid.x(cell), y = grid.y(cell);
                int idx = cell < 27 ? cell + 9 : cell - 27;
                assertEquals(idx, grid.at(x, y));
                assertEquals(idx, grid.at(x + size - 3, y + size - 3));
                assertEquals(-1, grid.at(x + size - 1, y));
            }
            assertEquals(-1, grid.at(14, 35 + 3 * size + 4));
            assertEquals(-1, grid.at(13, 35));
        }
    }
}
