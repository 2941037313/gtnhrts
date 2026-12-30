package com.gtnhrts.production.scheduling;

/**
 * 纯无副作用的单订单动态派工调度器接口。
 *
 * <p>{@link HeuristicJobScheduler} 根据只读快照 {@link SchedulingSnapshot} 返回一个工单
 * {@link DispatchIntent}。执行层核实回执后再派发下一步。
 */
@FunctionalInterface
public interface IJobScheduler {
    DispatchIntent decide(SchedulingSnapshot snapshot);
}
