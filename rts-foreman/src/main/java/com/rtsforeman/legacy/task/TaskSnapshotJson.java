package com.rtsforeman.legacy.task;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 把 TaskHub 快照写成 JSON（autobuild_jobs_status / 外部页面「工单」tab 用）。纯 Java + Gson。 */
public final class TaskSnapshotJson {
    private TaskSnapshotJson() {}

    public static JsonObject toJson(TaskHub.Snapshot snap) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("readOnly", true);
        out.addProperty("sampledAt", snap.sampledAt);
        out.add("summary", summary(snap.orders));
        JsonArray arr = new JsonArray();
        for (WorkOrder wo : snap.orders) arr.add(order(wo));
        out.add("orders", arr);
        JsonArray errors = new JsonArray();
        for (Map.Entry<String, String> e : snap.sourceErrors.entrySet()) {
            JsonObject ej = new JsonObject();
            ej.addProperty("source", e.getKey());
            ej.addProperty("error", e.getValue() == null ? "" : e.getValue());
            errors.add(ej);
        }
        out.add("sourceErrors", errors);
        return out;
    }

    public static JsonObject summary(List<WorkOrder> orders) {
        JsonObject s = new JsonObject();
        int orderCount = orders == null ? 0 : orders.size();
        int taskCount = 0;
        Map<String, Integer> orderStates = new LinkedHashMap<>();
        Map<String, Integer> taskStates = new LinkedHashMap<>();
        if (orders != null) {
            for (WorkOrder wo : orders) {
                if (wo == null) continue;
                orderStates.merge(wo.state == null ? "UNKNOWN" : wo.state.name(), 1, Integer::sum);
                if (wo.tasks == null) continue;
                for (Task t : wo.tasks) {
                    if (t == null) continue;
                    taskCount++;
                    taskStates.merge(t.state == null ? "UNKNOWN" : t.state.name(), 1, Integer::sum);
                }
            }
        }
        s.addProperty("orders", orderCount);
        s.addProperty("tasks", taskCount);
        s.add("ordersByState", counts(orderStates));
        s.add("tasksByState", counts(taskStates));
        return s;
    }

    private static JsonObject counts(Map<String, Integer> map) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, Integer> e : map.entrySet()) o.addProperty(e.getKey(), e.getValue());
        return o;
    }

    private static JsonObject order(WorkOrder wo) {
        JsonObject j = new JsonObject();
        if (wo == null) return j;
        j.addProperty("id", wo.id);
        j.addProperty("title", wo.title);
        j.addProperty("template", wo.template);
        j.addProperty("source", wo.source);
        j.addProperty("state", wo.state == null ? "UNKNOWN" : wo.state.name());
        if (wo.goal != null) j.addProperty("goal", wo.goal);
        j.addProperty("readOnly", wo.readOnly);
        j.addProperty("createdAt", wo.createdAt);
        j.addProperty("updatedAt", wo.updatedAt);
        if (wo.workflow != null) j.add("workflow", workflow(wo.workflow));
        JsonArray arr = new JsonArray();
        if (wo.tasks != null) for (Task t : wo.tasks) arr.add(task(t));
        j.add("tasks", arr);
        return j;
    }

    private static JsonObject workflow(WorkflowInfo w) {
        JsonObject j = new JsonObject();
        j.addProperty("templateId", w.templateId == null ? "" : w.templateId);
        j.addProperty("definitionId", w.definitionId == null ? "" : w.definitionId);
        j.addProperty("ruleId", w.ruleId == null ? "" : w.ruleId);
        j.addProperty("nodeId", w.nodeId == null ? "" : w.nodeId);
        j.addProperty("nodeState", w.nodeState == null ? "" : w.nodeState);
        JsonObject target = new JsonObject();
        target.addProperty("dim", w.targetDim);
        target.addProperty("x", w.targetX);
        target.addProperty("y", w.targetY);
        target.addProperty("z", w.targetZ);
        target.addProperty("name", w.targetName == null ? "" : w.targetName);
        j.add("target", target);
        j.addProperty("itemId", w.itemId == null ? "" : w.itemId);
        j.addProperty("itemMeta", w.itemMeta);
        j.addProperty("triggerGap", w.triggerGap);
        j.addProperty("fillTo", w.fillTo);
        j.addProperty("intervalTicks", w.intervalTicks);
        j.addProperty("minWaterMb", w.minWaterMb);
        j.addProperty("sourcePolicy", w.sourcePolicy == null ? "" : w.sourcePolicy);
        j.addProperty("lastCount", w.lastCount);
        j.addProperty("lastGap", w.lastGap);
        j.addProperty("lastCheckedAt", w.lastCheckedAt);
        j.addProperty("nextCheckAt", w.nextCheckAt);
        j.addProperty("lastFiredAt", w.lastFiredAt);
        j.addProperty("consecutiveFailures", w.consecutiveFailures);
        j.addProperty("lastError", w.lastError == null ? "" : w.lastError);
        j.addProperty("currentTaskId", w.currentTaskId == null ? "" : w.currentTaskId);
        return j;
    }

    private static JsonObject task(Task t) {
        JsonObject j = new JsonObject();
        if (t == null) return j;
        j.addProperty("id", t.id);
        j.addProperty("workOrderId", t.workOrderId);
        j.addProperty("kind", t.kindText != null && !t.kindText.isEmpty()
                ? t.kindText : (t.kind == null ? "" : t.kind.name()));
        j.addProperty("title", t.title);
        j.addProperty("state", t.state == null ? "UNKNOWN" : t.state.name());
        j.addProperty("phase", t.phase == null ? "" : t.phase);
        j.addProperty("priority", t.priority);
        j.addProperty("progressDone", t.progressDone);
        j.addProperty("progressTotal", t.progressTotal);
        j.addProperty("progressUnit", t.progressUnit == null ? "" : t.progressUnit);
        if (t.blockedReason != null) {
            JsonObject b = new JsonObject();
            b.addProperty("code", t.blockedReason.code);
            b.addProperty("text", t.blockedReason.text);
            JsonArray sh = new JsonArray();
            for (String s : t.blockedReason.shortages) sh.add(new JsonPrimitive(s));
            b.add("shortages", sh);
            j.add("blockedReason", b);
        }
        if (t.parentTaskId != null && !t.parentTaskId.isEmpty()) j.addProperty("parentTaskId", t.parentTaskId);
        if (t.emittedBy != null && !t.emittedBy.isEmpty()) j.addProperty("emittedBy", t.emittedBy);
        j.addProperty("refId", t.refId == null ? "" : t.refId);
        j.addProperty("detail", t.detail == null ? "" : t.detail);
        j.addProperty("attempts", t.attempts);
        j.addProperty("createdAt", t.createdAt);
        j.addProperty("updatedAt", t.updatedAt);
        j.addProperty("readOnly", t.readOnly);
        if (t.dependsOn != null && !t.dependsOn.isEmpty()) {
            JsonArray d = new JsonArray();
            for (String id : t.dependsOn) d.add(new JsonPrimitive(id));
            j.add("dependsOn", d);
        }
        return j;
    }
}
