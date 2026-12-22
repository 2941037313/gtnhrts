package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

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
