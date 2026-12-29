package com.rtsforeman.legacy.task.workflow;

/** 工作流节点的运行状态。 */
public enum WorkflowNodeState {
    /** 等下一次检查；条件不满足或任务完成。 */
    ARMED,
    /** 已派发 REFUEL 任务，等玩家装填动作结束。 */
    IN_FLIGHT,
    /** 背包没料，已派发从仓储取料动作，等取完后重新检查。 */
    FETCHING,
    /** 条件满足但暂时缺料 / 槽里是别的燃料 / 执行器忙。下轮重试。 */
    BLOCKED
}
