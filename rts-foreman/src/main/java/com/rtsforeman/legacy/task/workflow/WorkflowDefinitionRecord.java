package com.rtsforeman.legacy.task.workflow;

import com.google.gson.JsonObject;

/** 一条可持久化的工作流工单配置（输入：模板 + 参数）。 */
public final class WorkflowDefinitionRecord {
    public String id = "";
    public String name = "";
    /** 通用模板：v1 支持 refuel。 */
    public String template = "";
    public boolean enabled = true;
    public JsonObject params = new JsonObject();
    public long updatedAt;
}
