package com.gtnhrts.ai;

import com.google.gson.JsonObject;
import com.gtnhrts.task.TaskHub;
import com.gtnhrts.task.TaskSnapshotJson;
import com.gtnhrts.task.adapters.rts.RtsRuntimeTelemetry;
import com.gtnhrts.task.adapters.rts.RtsSources;

/**
 * 工单 / 任务中心（第一阶段：只读聚合）的 JSON 工具层。
 *
 * <p>把 RTS 现有的建设订单、供电工单、维护监视、合成队列快照成统一的 WorkOrder / Task 视图。
 * 只读，不写任何 RTS 状态；真正的工单存储 / 提交 / 调度是后续阶段。</p>
 */
final class JobStatusTools {
    private JobStatusTools() {}

    static String status() {
        TaskHub.Snapshot snap = RtsSources.hub().snapshot();
        JsonObject out = TaskSnapshotJson.toJson(snap);
        out.addProperty("tool", "autobuild_jobs_status");
        try {
            out.add("workflowConfig", com.gtnhrts.workflow.WorkflowRuntime.get().configSnapshot());
        } catch (Throwable t) {
            JsonObject e = new JsonObject();
            e.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            out.add("workflowConfig", e);
        }
        try {
            out.add("workflowGate", com.gtnhrts.workflow.WorkflowRuntime.get().gateSnapshot());
        } catch (Throwable t) {
            JsonObject e = new JsonObject();
            e.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            out.add("workflowGate", e);
        }
        try {
            out.add("runtime", RtsRuntimeTelemetry.snapshot());
        } catch (Throwable t) {
            JsonObject e = new JsonObject();
            e.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            out.add("runtime", e);
        }
        // SQLite：把这次快照同步进工单库（当前表 / 历史归档表 / 事件）
        try {
            com.gtnhrts.storage.RtsDatabase db = com.gtnhrts.storage.RtsDatabase.get();
            if (db != null) {
                com.gtnhrts.storage.WorkOrderStore store = new com.gtnhrts.storage.WorkOrderStore(db);
                int archived = store.sync(snap);
                out.addProperty("archivedNow", archived);
                out.addProperty("storedActive", store.listActive().size());
                out.addProperty("storedHistory", store.listHistory(0).size());
                out.addProperty("store", "sqlite");
            } else {
                out.addProperty("storeAvailable", false);
                out.addProperty("storeLastError", com.gtnhrts.storage.RtsDatabase.lastError());
            }
        } catch (Throwable t) {
            out.addProperty("storeError", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return out.toString();
    }
}
