package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.GtCraftTools.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

public class GtCraftToolsTest {
    public static final ItemKey HAMMER = Role.HARD_HAMMER.key();
    public static final ItemKey IRON = ItemKey.of("test:iron");
    public static final ItemKey BRONZE = ItemKey.of("test:bronze");
    public static final ItemKey BLANK = ItemKey.of("test:blank");
    public static final ItemKey OUT = ItemKey.of("test:plate");
    public static final ItemKey JACK = ItemKey.of(GtCraftTools.ID, 130);
    public static final IngredientSpec TOOL = IngredientSpec.tool(List.of(JACK, HAMMER), "Jackhammer");
    public static final RecipeStep IRON_TOOL = craft("iron", HAMMER, consumed(IRON, 6)).withToolMaterial("Iron", null);
    public static final RecipeStep BRONZE_TOOL = craft("bronze", HAMMER, consumed(BRONZE, 6)).withToolMaterial("Bronze", null);
    public static final RecipeStep PLATE = craft("forge", OUT, consumed(BLANK, 1), TOOL);
    public static final IRecipeSource SOURCE = recipes(PLATE, IRON_TOOL, BRONZE_TOOL, craft("air", JACK, consumed(IRON, 1)));

    static RecipeStep craft(String id, ItemKey output, IngredientSpec... inputs) {
        return new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                List.of(inputs), List.of(inputs), true, output, 1, List.of());
    }

    static IRecipeSource recipes(RecipeStep... steps) {
        return item -> Arrays.stream(steps).filter(r -> r.primaryOutput.equals(item)).toList();
    }

    public static ProductionPlan plan(int count, Map<ItemKey, Integer> stock, Map<String, String> pins) {
        return ProductionPlanner.plan(OUT, count, true, stock, List.of(), SOURCE, pins);
    }

    @Test void toolboxIsAHintAndNeverAReplacementForAnActualHammer() {
        var toolbox = ItemKey.of("gregtech:gt.Item_Toolbox", 0);
        var pins = Map.of(ProductionQueue.MANUAL_TREE_KEY, "1", OUT.canonicalKey(),
                PinnedRecipeSpec.encodeIndexedChoice(PLATE));
        var missing = plan(1, Map.of(toolbox, 1, BLANK, 1), pins);
        assertFalse(missing.success);
        assertTrue(missing.missing.stream().noneMatch(ProductionPlan.MissingRequirement::missingPattern),
                missing.summary);
        String text = missing.availabilitySummary();
        assertTrue(missing.quantityShortage(0).contains(text));
        assertTrue(text.contains("工具箱") || text.contains("toolbox"), text);
        assertTrue(plan(1, Map.of(toolbox, 1, HAMMER.withCraftUses(8), 1, BLANK, 1), pins).success);
    }

    @Test void partialToolRunsFirstEvenWhenReplacementMaterialIsAvailable() {
        var old = HAMMER.withCraftUses(32);
        var plan = plan(64, Map.of(old, 1, BLANK, 64, IRON, 12), Map.of());
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals(List.of(old), plan.stages.get(0).requiredTools);
        assertNull(GtCraftTools.AUTO.firstChoice(plan, Map.of()));
        assertFalse(plan.baseResourcesUsed.containsKey(IRON));
        assertTrue(plan.rootTree.children.stream().anyMatch(n -> n.catalyst && n.statusNote.contains("32")));
        var spare = plan(32, Map.of(JACK.withCraftUses(1), 1, BLANK, 32), Map.of());
        assertTrue(spare.success, spare.summary);
        assertEquals(List.of(JACK), spare.stages.get(0).requiredTools);
        assertNull(GtCraftTools.AUTO.firstChoice(spare, Map.of()));
    }

    @Test void configuredToolPreferencePlansReplacementUpfrontWhenDurabilityIsShort() {
        var pins = GtCraftTools.AUTO.with(Role.HARD_HAMMER, "Bronze").planningInput(Map.of());
        // 手头锤子仅剩 1 次耐久，但订单需 6 次且玩家已配置青铜锤偏好 -> 下单期即提前排入补做青铜锤工序，避免中途碎裂重规划
        var upfront = plan(6, Map.of(HAMMER.withCraftUses(1), 1, BLANK, 6, BRONZE, 6), pins);
        assertTrue(upfront.success, upfront.summary);
        assertEquals(2, upfront.stages.size(), "应提前规划替换工具 + 目标加工两道工序");
        assertEquals(HAMMER, upfront.stages.get(0).recipe.primaryOutput);
        assertEquals("Bronze", upfront.stages.get(0).recipe.toolMaterial());
        assertEquals(6, upfront.baseResourcesUsed.get(BRONZE));
        assertTrue(upfront.stages.get(1).dependsOn.contains(upfront.stages.get(0).stageIndex));

        // 若手头锤子剩余耐久刚好足够（6 >= 6），绝不浪费材料多做一把
        var sufficient = plan(6, Map.of(HAMMER.withCraftUses(6), 1, BLANK, 6, BRONZE, 6), pins);
        assertTrue(sufficient.success, sufficient.summary);
        assertEquals(1, sufficient.stages.size(), "耐久足够时不应提前多做替换工具");
        assertFalse(sufficient.baseResourcesUsed.containsKey(BRONZE));
    }

    @Test void previewIsReadOnlyAndChosenMaterialNeverFallsBack() {
        var stock = Map.of(IRON, 12, BRONZE, 6, BLANK, 32);
        var proposal = plan(32, stock, Map.of());
        assertTrue(proposal.success, proposal.summary);
        assertNull(GtCraftTools.AUTO.get(Role.HARD_HAMMER));
        assertEquals(Role.HARD_HAMMER, GtCraftTools.AUTO.firstChoice(proposal, Map.of()));
        var preferences = GtCraftTools.AUTO.with(Role.HARD_HAMMER, "Bronze");
        var pins = preferences.planningInput(Map.of());
        var selected = plan(32, stock, pins);
        assertTrue(selected.success, selected.summary);
        assertEquals("Bronze", selected.stages.get(0).recipe.toolMaterial());
        assertEquals(6, selected.baseResourcesUsed.get(BRONZE));
        assertFalse(selected.baseResourcesUsed.containsKey(IRON));
        assertNull(preferences.firstChoice(selected, pins));
        var blocked = plan(32, Map.of(IRON, 12, BRONZE, 1, BLANK, 32), pins);
        assertFalse(blocked.success);
        assertTrue(blocked.missing.stream().anyMatch(m -> BRONZE.equals(m.item) && m.missingCount == 5), blocked.summary);
        assertTrue(blocked.availabilitySummary().contains("5"), blocked.availabilitySummary());
        assertTrue(plan(32, Map.of(BLANK, 32, HAMMER.withCraftUses(32), 1), pins).success);
    }

    @Test void onlyTheReplacementIsMissingAndNoMaterialIsEnoughYet() {
        var stock = Map.of(BLANK, 32, BRONZE, 1);
        var empty = plan(32, stock, Map.of());
        assertFalse(empty.success);
        assertEquals(Role.HARD_HAMMER, GtCraftTools.AUTO.firstChoice(empty, Map.of()));
        var tools = GtCraftTools.AUTO.with(Role.HARD_HAMMER, "Bronze");
        var pins = tools.planningInput(Map.of());
        var paused = plan(32, stock, pins);
        assertFalse(paused.success);
        assertNull(tools.firstChoice(paused, pins));
        assertTrue(paused.availabilitySummary().contains("5"), paused.availabilitySummary());
        assertNull(GtCraftTools.AUTO.firstChoice(plan(32, Map.of(), Map.of()), Map.of()));
    }

    @Test void explicitOutputAndManualRouteHavePriorityOverAutomaticMaterial() {
        var pins = GtCraftTools.AUTO.with(Role.HARD_HAMMER, "Bronze");
        var stock = Map.of(IRON, 6, BLANK, 1);
        var target = ProductionPlanner.plan(HAMMER, 1, true, stock, List.of(), SOURCE, pins.planningInput(Map.of()));
        assertTrue(target.success, target.summary);
        assertNull(GtCraftTools.AUTO.firstChoice(target, Map.of()));
        var manual = Map.of(HAMMER.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(IRON_TOOL));
        var order = plan(1, stock, pins.planningInput(manual));
        assertTrue(order.success, order.summary);
        assertEquals("Iron", order.stages.get(0).recipe.toolMaterial());
        assertNull(GtCraftTools.AUTO.firstChoice(order, manual));
        assertTrue(ProductionPlanner.plan(JACK, 1, true, stock, List.of(), SOURCE, Map.of()).success);
        var manualJack = plan(1, stock, Map.of(JACK.canonicalKey(), "air"));
        assertTrue(manualJack.success, manualJack.summary);
        assertEquals(JACK, manualJack.stages.get(0).recipe.primaryOutput);
    }

    @Test void missingHandToolCannotBootstrapItselfThroughAnotherMode() {
        var recursive = craft("loop", HAMMER, TOOL, consumed(IRON, 1)).withToolMaterial("Iron", null);
        var source = recipes(PLATE, recursive, craft("jack", JACK, consumed(IRON, 1)));
        var order = ProductionPlanner.plan(OUT, 1, true, Map.of(IRON, 5, BLANK, 1), List.of(), source, Map.of());
        assertFalse(order.success);
        assertNoAdvanced(order.rootTree, List.of(JACK), ItemKey.of("test:unused"));
        assertTrue(order.availabilitySummary().contains(Role.HARD_HAMMER.title()), order.availabilitySummary());
    }

    @Test void chemicalReactorShortageDoesNotExpandDisposablePoweredOrPocketTools() {
        ItemKey driver = Role.SCREWDRIVER.key(), file = Role.FILE.key();
        var disposable = ItemKey.of("gregtech:gt.ggfab.d1", 1);
        var advanced = List.of(150, 152, 154, 190, 202, 184, 130).stream().map(m -> ItemKey.of(GtCraftTools.ID, m)).toList();
        var reactor = craft("reactor", OUT, IngredientSpec.tool(List.of(advanced.get(0), advanced.get(1),
                advanced.get(2), advanced.get(3), driver), "LV screwdriver"));
        var screwdriver = craft("driver", driver, IngredientSpec.tool(List.of(disposable, file, advanced.get(4),
                advanced.get(5)), "file"), consumed(IRON, 1)).withToolMaterial("Iron", null);
        var fileRecipe = craft("file", file, consumed(BRONZE, 2)).withToolMaterial("Bronze", null);
        var source = recipes(reactor, screwdriver, fileRecipe, craft("disposable", disposable, consumed(JACK, 1)),
                craft("electric", advanced.get(0), consumed(IRON, 1)));
        var plan = ProductionPlanner.plan(OUT, 1, true, Map.of(IRON, 1), List.of(), source, Map.of());
        assertFalse(plan.success, plan.summary);
        assertTrue(plan.missing.stream().anyMatch(m -> m.item.equals(BRONZE)), plan.summary);
        assertNoAdvanced(plan.rootTree, advanced, disposable);
        assertEquals(List.of(), GtCraftTools.replacements(reactor.inputs.get(0), Set.of(driver), key -> false));
        assertTrue(GtCraftTools.replacements(IngredientSpec.tool(advanced, "advanced"), Set.of(), key -> false).isEmpty());
    }

    private static void assertNoAdvanced(RecipeTreeNode node, List<ItemKey> advanced, ItemKey disposable) {
        assertFalse(advanced.contains(node.item) || disposable.equals(node.item), node.item.displayName);
        node.children.forEach(n -> assertNoAdvanced(n, advanced, disposable));
    }

    @Test void worldsPreferencesReopenChangeClearAndReplaceStaleRecovery(@TempDir Path dir) {
        var a = dir.resolve("a.json").toFile();
        var b = dir.resolve("b.json").toFile();
        var queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(a);
        assertTrue(queue.setToolPreference(Role.HARD_HAMMER, "Bronze"));
        assertTrue(queue.setToolPreference(Role.FILE, "Iron"));
        var oldPins = queue.toolPreferences().planningInput(Map.of("a", "pin"));
        queue.useSuccessfulRecipeWorld(b);
        assertNull(queue.toolPreferences().get(Role.HARD_HAMMER));
        assertEquals(Map.of("a", "pin"), queue.toolPreferences().planningInput(oldPins));
        assertTrue(queue.setToolPreference(Role.HARD_HAMMER, "Iron"));
        queue.useSuccessfulRecipeWorld(a);
        assertEquals("Bronze", queue.toolPreferences().get(Role.HARD_HAMMER));
        assertTrue(queue.setToolPreference(Role.HARD_HAMMER, "Steel"));
        assertEquals("Steel", GtCraftTools.fromPlanningInput(queue.toolPreferences().planningInput(oldPins)).get(Role.HARD_HAMMER));
        assertTrue(queue.setToolPreference(Role.HARD_HAMMER, null));
        queue.useSuccessfulRecipeWorld(null);
        queue.useSuccessfulRecipeWorld(a);
        assertNull(queue.toolPreferences().get(Role.HARD_HAMMER));
        assertEquals("Iron", queue.toolPreferences().get(Role.FILE));
    }
}
