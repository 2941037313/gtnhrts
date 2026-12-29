package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.PlanStock;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;

import java.util.List;
import java.util.Map;

/**
 * 仿真求解结果的 prepared-plan 新鲜度判定（纯 Java，零 Minecraft 运行时依赖，可无头单测）。
 *
 * <p>仿真在后台用当时的库存/站点/配方上下文求解并 replay 出真实 {@link ProductionPlan}。
 * 真正下单时只有在该计划仍与当前快照一致时才允许直接复用 {@link TaskManager} 的
 * {@code applyQueuePlan} 成功分支；否则（库存、站点、配方、设置、语言或会话变化）
 * 一律退回现有普通重规划，绝不硬执行过期计划。</p>
 */
public final class PreparedPlanPolicy {
    private PreparedPlanPolicy() {}

    /**
     * @param plan            仿真 replay 产出的成功计划
     * @param target          当前订单目标
     * @param count           当前订单数量（= plan.targetCount）
     * @param preparedContext 求解时的 {@code QueuePlanCache.context(...)} 快照
     * @param liveContext     当前 {@code QueuePlanCache.context(...)}（含会话/配方索引/语言/站点/禁用配方/任务提示）
     * @param preparedStock   求解时的库存快照
     * @param liveStock       当前库存快照
     * @param emptyCell       通用流体单元 key（与现有 {@link PlanStock} 口径一致，可空）
     */
    public static boolean fresh(ProductionPlan plan, ItemKey target, int count,
                                List<?> preparedContext, List<?> liveContext,
                                Map<ItemKey, Integer> preparedStock, Map<ItemKey, Integer> liveStock,
                                ItemKey emptyCell) {
        if (plan == null || !plan.success || plan.target == null || target == null
                || !plan.target.equals(target)) {
            return false;
        }
        if (plan.targetCount != count) return false;
        if (preparedContext == null || liveContext == null || !preparedContext.equals(liveContext)) return false;
        if (preparedStock == null || liveStock == null) return false;
        // 与 CraftPlanning.stale 同口径：没有任何工序的计划（目标已被库存完全覆盖）对库存变化最敏感。
        if (plan.stages.isEmpty()) return preparedStock.equals(liveStock);
        return new PlanStock(List.of(plan), emptyCell).same(preparedStock, liveStock);
    }
}
