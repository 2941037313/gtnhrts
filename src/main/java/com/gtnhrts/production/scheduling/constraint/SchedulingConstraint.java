package com.gtnhrts.production.scheduling.constraint;

import com.gtnhrts.production.scheduling.SchedulingSnapshot;

/**
 * 统一调度硬约束接口：所有业务规则（依赖、工作站并发、机器节拍、原料与箱存、背包空槽等）
 * 均以独立约束对象注册到规划器中，统一参与候选动作过滤与多步推演校验。
 */
public interface SchedulingConstraint {

    /** 约束可读标识名（用于单测诊断与决策轨迹留痕）。 */
    String name();

    /**
     * 校验在给定规划状态 {@code state} 下执行 {@code action} 是否满足本约束。
     * 返回 {@code false} 表示该动作在当前状态下非法，必须被规划器剪枝淘汰。
     */
    boolean isSatisfied(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot);
}
