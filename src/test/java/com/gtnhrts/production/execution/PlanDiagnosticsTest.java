package com.gtnhrts.production.execution;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanDiagnosticsTest {
    private final ItemKey copper = ItemKey.of("test:copper", 0, "铜");
    private final ItemKey wire = ItemKey.of("test:wire", 0, "细导线");
    private final ItemKey fluid = ItemKey.fluid("molten.polyethylene");
    private final ItemKey target = ItemKey.of("test:part", 0, "组件");
    private final WorldStation station = WorldStation.gtMachine(new BlockPos3(10, 65, 33),
            "gt.recipe.assembler", "组装机", 2, 101, 3);
    private final RecipeStep recipe = new RecipeStep("part-id", RecipeStep.Kind.GT_MACHINE,
            "gt.recipe.assembler", 1, 3, 60,
            List.of(IngredientSpec.consumed(wire, 8), IngredientSpec.consumed(fluid, 144)),
            null, false, target, 1, List.of());

    @Test void describesSelectedBranchesStockAndRealStageDependencies() {
        var draw = new RecipeStep("draw-id", RecipeStep.Kind.GT_MACHINE, "gt.recipe.wiremill", 1, -1, 30,
                List.of(IngredientSpec.consumed(copper, 1)), null, false, wire, 4, List.of());
        var branch = new RecipeTreeNode(wire, 8, 4, 4, draw, null, 1, false, false, "",
                List.of(RecipeTreeNode.fromStock(copper, 1, false)));
        var root = new RecipeTreeNode(target, 1, 0, 1, recipe, station, 1, false, false, "",
                List.of(branch, RecipeTreeNode.fromStock(fluid, 144, false)));
        var first = new ProductionPlan.PlannedStage(0, draw, null, 1, 4, Map.of(copper, 1), List.of());
        var second = new ProductionPlan.PlannedStage(1, recipe, station, 1, 1, Map.of(wire, 8, fluid, 144),
                List.of(), Set.of(0));
        var plan = ProductionPlan.ok(target, 1, List.of(first, second), Map.of(), Map.of(), root);
        var job = new ProductionJob(plan);
        job.setPlanSource("手选配方=true 扫描工作站=182");
        String live = job.diagnosticDetail();
        assertTrue(live.contains("手选配方=true 扫描工作站=182"));
        assertTrue(live.contains("#2 待执行 依赖=[1]"));
        assertTrue(live.contains("单次需求=[细导线 ×8"));
        String detail = PlanDiagnostics.describe(plan, new boolean[]{true, false}, Set.of(1));
        for (String expected : List.of("#1 parent=0 组件", "#2 parent=1 细导线", "#3 parent=2 铜",
                "#4 parent=1", "need=8 stock=4 earlier=0 make=4", "id=part-id", "id=draw-id",
                "circuit=3", "组装机@", "#1 完成", "#2 执行中 依赖=[1]", "×144 L")) {
            assertTrue(detail.contains(expected), () -> expected + "\n" + detail);
        }
    }

    private static RecipeStep craft(ItemKey output, IngredientSpec... inputs) {
        return new RecipeStep(output.registryId, RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(inputs), List.of(), false, output, 1, List.of());
    }

    private static ProductionPlan boards(int count, ItemKey input, int stock, boolean stockOnly) {
        var board = ItemKey.of("test:board", 0, "电路板");
        var resistor = ItemKey.of("test:resistor", 0, "电阻");
        var tube = ItemKey.of("test:tube", 0, "真空管");
        var recipes = List.of(craft(board, consumed(resistor, 2), consumed(tube, 2)),
                craft(resistor, consumed(input, 2)), craft(tube, consumed(input, 2)));
        var order = new ProductionQueue.QueueEntry(board, null, count);
        if (stockOnly) order.setStockOnly(input, true);
        return ProductionPlanner.plan(board, count, true, stock == 0 ? Map.of() : Map.of(input, stock), List.of(),
                key -> recipes.stream().filter(r -> r.primaryOutput.equals(key)).toList(),
                new ProductionQueue().getEffectivePinnedRecipes(order));
    }

    @ParameterizedTest
    @ValueSource(ints = {26, 24})
    void reportsStockOnlyWireTotalAndBothComponentShortfalls(int count) {
        var fineWire = ItemKey.of("gregtech:gt.metaitem.02", 19035, "细铜导线");
        var plan = boards(count, fineWire, 0, true);
        String detail = PlanDiagnostics.describe(plan, null, Set.of());
        int total = count * 8;
        assertEquals(1, plan.missing.size(), detail);
        assertEquals(total, plan.missing.get(0).missingCount, detail);
        assertEquals(2, detail.lines().filter(line -> line.endsWith(" [缺失] 只用库存，缺少 " + count * 4)).count(), detail);
        assertEquals("缺料 细铜导线 [gregtech:gt.metaitem.02@19035] ×" + total + " 只用库存，共缺 " + total,
                detail.lines().filter(line -> line.startsWith("缺料 ")).findFirst().orElseThrow(), detail);
    }

    @Test void reportsUnequalShortfallsAfterDebitingStockOnce() {
        var plan = boards(26, wire, 17, false);
        String detail = PlanDiagnostics.describe(plan, null, Set.of());
        assertTrue(detail.contains("需要 104，已有 17，前序提供 0，还缺 87"), detail);
        assertTrue(detail.contains("need=104 stock=0 earlier=0 make=0 [缺失]"), detail);
        assertEquals(191, plan.missing.get(0).missingCount, detail);
        assertEquals("共缺 191", plan.missing.get(0).reason, detail);
    }

    @Test void keepsStockOnlyAndFluidUnitsAfterPartialAllocation() {
        String language = RtsI18n.getLanguageOverrideForTest();
        try {
            RtsI18n.setLanguageOverrideForTest("en_US");
            var plan = boards(24, fluid, 16, true);
            String detail = PlanDiagnostics.describe(plan, null, Set.of());
            assertEquals(176, plan.missing.get(0).missingCount, detail);
            assertEquals("Stock only, total shortfall 176 L", plan.missing.get(0).reason, detail);
            assertTrue(detail.contains("Stock only. Need 96, in stock 16, from earlier batches 0, short 80 L"), detail);
            assertTrue(detail.contains("Stock only, short by 96 L"), detail);
        } finally {
            RtsI18n.setLanguageOverrideForTest(language);
        }
    }

    @Test void preservesIncompleteBranchWhenPlanningFailedBeforeAnyStage() {
        var leaf = RecipeTreeNode.missingLeaf(fluid, 144, 44, false, "储罐不足");
        var root = new RecipeTreeNode(target, 1, 0, 0, recipe, station, 1, false, true, "", List.of(leaf));
        var plan = ProductionPlan.fail(target, 1, Map.of(fluid, 44),
                List.of(new ProductionPlan.MissingRequirement(fluid, 100, "缺口")), root, "原料不足");
        String detail = PlanDiagnostics.describe(plan, null, Set.of());
        for (String expected : List.of("规划=失败", "×100 缺口", "#2 parent=1", "need=144 stock=44", "[缺失]", "储罐不足")) {
            assertTrue(detail.contains(expected), () -> expected + "\n" + detail);
        }
    }
}
