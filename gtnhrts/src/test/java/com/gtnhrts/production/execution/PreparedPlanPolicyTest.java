package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仿真 prepared-plan 的新鲜度/回退口径（纯 Java 无头测试）：
 * 只有 target/数量/求解上下文/所需库存全部一致才允许直接复用；任何变化都必须退回普通重规划。
 */
class PreparedPlanPolicyTest {
    private static final ItemKey TARGET = ItemKey.of("test:sim_target");
    private static final ItemKey PLATE = ItemKey.of("test:sim_plate");
    private static final ItemKey SCRAP = ItemKey.of("test:sim_scrap");
    private static final List<?> CONTEXT = List.of("session-1", 7L, "en", "feet", "stations");

    /** 一条有真实工序的成功计划：每批消耗 2 个 PLATE（让 PlanStock.same 的门槛生效）。 */
    private static ProductionPlan plan(ItemKey target, int count, Map<ItemKey, Integer> stock) {
        RecipeStep recipe = new RecipeStep("sim-step", RecipeStep.Kind.CRAFTING_3X3, "craft", 0, -1, 1,
                List.of(IngredientSpec.consumed(PLATE, 2)), List.of(), false, target, 1, List.of());
        ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1,
                Map.of(PLATE, 2), List.of());
        return ProductionPlan.ok(target, count, List.of(stage), Map.of(PLATE, 2), stock, null);
    }

    @Test
    void freshWhenContextCountAndRequiredStockMatch() {
        Map<ItemKey, Integer> stock = Map.of(PLATE, 3);
        ProductionPlan plan = plan(TARGET, 1, stock);
        assertTrue(PreparedPlanPolicy.fresh(plan, TARGET, 1, CONTEXT, CONTEXT, stock, stock, null));
        // 库存变多不影响已经算好的路线（PlanStock 只看是否跨过够用界线）。
        assertTrue(PreparedPlanPolicy.fresh(plan, TARGET, 1, CONTEXT, CONTEXT, stock, Map.of(PLATE, 40), null));
        // 多出无关物品也不影响。
        assertTrue(PreparedPlanPolicy.fresh(plan, TARGET, 1, CONTEXT, CONTEXT, stock,
                Map.of(PLATE, 3, SCRAP, 99), null));
    }

    @Test
    void stockDroppingBelowRequiredAmountInvalidates() {
        Map<ItemKey, Integer> stock = Map.of(PLATE, 3);
        ProductionPlan plan = plan(TARGET, 1, stock);
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 1, CONTEXT, CONTEXT, stock, Map.of(PLATE, 1), null),
                "库存从 3 掉到 1（低于需要 2）必须使 prepared plan 过期");
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 1, CONTEXT, CONTEXT, stock, Map.of(), null));
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 1, CONTEXT, CONTEXT, stock, Map.of(PLATE, 1, SCRAP, 9), null));
    }

    @Test
    void newlyAvailableRequiredMaterialInvalidates() {
        Map<ItemKey, Integer> before = Map.of();
        ProductionPlan plan = plan(TARGET, 1, before);
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 1, CONTEXT, CONTEXT, before, Map.of(PLATE, 2), null),
                "计划需要的材料从无到有（可能改变最佳路线）必须重规划");
    }

    @Test
    void contextTargetCountAndNullSafety() {
        Map<ItemKey, Integer> stock = Map.of(PLATE, 3);
        ProductionPlan plan = plan(TARGET, 2, stock);
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 2,
                CONTEXT, List.of("session-1", 8L, "en", "feet", "stations"), stock, stock, null),
                "站点/配方索引/语言/会话等上下文变化 → 过期");
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 1, CONTEXT, CONTEXT, stock, stock, null),
                "订单数量变化 → 过期");
        assertFalse(PreparedPlanPolicy.fresh(plan, ItemKey.of("test:other"), 2, CONTEXT, CONTEXT, stock, stock, null),
                "目标变化 → 过期");
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 2, null, CONTEXT, stock, stock, null));
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 2, CONTEXT, null, stock, stock, null));
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 2, CONTEXT, CONTEXT, null, stock, null));
        assertFalse(PreparedPlanPolicy.fresh(plan, TARGET, 2, CONTEXT, CONTEXT, stock, null, null));
        assertFalse(PreparedPlanPolicy.fresh(null, TARGET, 2, CONTEXT, CONTEXT, stock, stock, null));
    }

    @Test
    void failedForeignAndZeroStagePlans() {
        Map<ItemKey, Integer> stock = Map.of(PLATE, 3);
        ProductionPlan failed = ProductionPlan.fail(TARGET, 1, stock, List.of(), null, "blocked");
        assertFalse(PreparedPlanPolicy.fresh(failed, TARGET, 1, CONTEXT, CONTEXT, stock, stock, null),
                "失败计划永远不能作为 prepared plan 直接执行");
        ProductionPlan otherTarget = plan(ItemKey.of("test:other"), 1, stock);
        assertFalse(PreparedPlanPolicy.fresh(otherTarget, TARGET, 1, CONTEXT, CONTEXT, stock, stock, null));

        // 无工序计划（目标已被库存完全覆盖）：与 CraftPlanning.stale 同口径，库存完全不变才算新鲜。
        ProductionPlan covered = ProductionPlan.ok(TARGET, 1, List.of(), Map.of(), stock, null);
        assertTrue(PreparedPlanPolicy.fresh(covered, TARGET, 1, CONTEXT, CONTEXT, stock, stock, null));
        assertFalse(PreparedPlanPolicy.fresh(covered, TARGET, 1, CONTEXT, CONTEXT, stock,
                Map.of(PLATE, 2), null));
    }
}
