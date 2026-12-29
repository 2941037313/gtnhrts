package com.rtsforeman.legacy.task.workflow;

/**
 * 一条规则配置：什么事件 + 什么目标类型 → 开启哪条工单定义。
 * 例：TARGET_REGISTERED + coal_boiler → 开启「燃煤锅炉补煤」。
 */
public final class WorkflowRuleRecord {
    public String id = "";
    public String name = "";
    public boolean enabled = true;
    public String triggerKind = "";
    public String targetKind = "";
    public String workflowDefinitionId = "";
    public long updatedAt;
}
