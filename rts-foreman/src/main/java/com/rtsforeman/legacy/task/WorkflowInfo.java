package com.rtsforeman.legacy.task;

/**
 * 工作流型工单的运行态快照（docs/workorder-core-v1.md §1.7–1.8）。
 *
 * <p>v1 只有「燃煤锅炉补煤」一个模板：节点读锅炉的煤炭槽，缺口大于阈值就派发一个
 * {@link TaskKind#REFUEL} 任务补到满。这个对象只是展示 / 持久化用的值，不包含任何
 * Minecraft 类型；节点状态的推进在 workflow 运行时里。</p>
 */
public final class WorkflowInfo {
    /** 模板 id：refuel。 */
    public String templateId = "";
    /** 产生这条实例的工单配置 id 与规则配置 id。 */
    public String definitionId = "";
    public String ruleId = "";
    /** 节点 id：refuel。 */
    public String nodeId = "";
    /** ARMED / IN_FLIGHT / BLOCKED。 */
    public String nodeState = "";
    public int targetDim;
    public int targetX;
    public int targetY;
    public int targetZ;
    public String targetName = "";
    /** 目标燃料的物品 id / meta（v1 默认 minecraft:coal @ 0）。 */
    public String itemId = "";
    public int itemMeta;
    /** 缺口严格大于该值才触发补煤。 */
    public int triggerGap;
    /** 补满时的目标槽内数量（同样也是槽位堆叠上限）。 */
    public int fillTo;
    /** 周期检查间隔（tick）。 */
    public int intervalTicks;
    /** 目标水位低于此值不触发；0 = 不检查。 */
    public int minWaterMb;
    /** 取料策略：inventory_then_storage 等。 */
    public String sourcePolicy = "";
    /** 最近一次读取到的槽内煤炭数量；-1 = 还没读到。 */
    public int lastCount = -1;
    public int lastGap = -1;
    /** 以下 tick 值来自目标所在世界的 totalWorldTime。 */
    public long lastCheckedAt;
    public long nextCheckAt;
    public long lastFiredAt;
    public int consecutiveFailures;
    public String lastError = "";
    public String currentTaskId = "";
}
