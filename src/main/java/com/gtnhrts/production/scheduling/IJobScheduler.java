package com.gtnhrts.production.scheduling;

/**
 * 纯无副作用的单订单动态派工调度器接口。
 *
 * <p>输入只读战况快照 {@link SchedulingSnapshot}，输出唯一标准派工单 {@link DispatchIntent}。
 * 默认实现为模块化启发式调度器 {@link HeuristicJobScheduler}；未来如需接入滚动时域或微型约束求解器（CP-SAT 风格），
 * 只需新增此接口的实现即可平滑替换，无需修改执行账本或底层交互会话。
 */
@FunctionalInterface
public interface IJobScheduler {
    DispatchIntent decide(SchedulingSnapshot snapshot);
}
