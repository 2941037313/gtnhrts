package com.gtnhrts.task;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 第一阶段工单核心（只读聚合）的模型 / 汇总 / JSON 测试。纯 Java，无 Minecraft 运行时。 */
class TaskHubTest {

    private static WorkOrder order(String id, WorkOrderState state, Task... tasks) {
        WorkOrder wo = new WorkOrder(id, "工单 " + id, "build", "test", true);
        wo.state = state;
        for (Task t : tasks) wo.addTask(t);
        return wo;
    }

    private static Task task(String id, TaskState state) {
        Task t = new Task(id, "w", TaskKind.BUILD, "任务 " + id);
        t.state = state;
        return t;
    }

    @Test
    void snapshotMergesSourcesAndRecordsFailures() {
        WorkOrderSource a = new WorkOrderSource() {
            @Override public String id() { return "a"; }
            @Override public List<WorkOrder> snapshot() {
                return Collections.singletonList(order("w1", WorkOrderState.ACTIVE,
                        task("t1", TaskState.RUNNING)));
            }
        };
        WorkOrderSource broken = new WorkOrderSource() {
            @Override public String id() { return "broken"; }
            @Override public List<WorkOrder> snapshot() {
                throw new IllegalStateException("boom");
            }
        };

        TaskHub hub = TaskHub.of(a, broken);
        TaskHub.Snapshot snap = hub.snapshot();

        assertEquals(1, snap.orders.size());
        assertEquals("w1", snap.orders.get(0).id);
        assertEquals(1, snap.sourceErrors.size());
        assertTrue(snap.sourceErrors.get("broken").contains("boom"));
        assertEquals(2, hub.sources().size());
    }

    @Test
    void summaryCountsOrdersAndTasks() {
        TaskHub.Snapshot snap = new TaskHub.Snapshot(123L,
                List.of(order("w1", WorkOrderState.ACTIVE,
                                task("t1", TaskState.RUNNING), task("t2", TaskState.QUEUED)),
                        order("w2", WorkOrderState.DONE, task("t3", TaskState.DONE))),
                Collections.emptyMap());
        JsonObject json = TaskSnapshotJson.toJson(snap);
        JsonObject summary = json.getAsJsonObject("summary");
        assertEquals(2, summary.get("orders").getAsInt());
        assertEquals(3, summary.get("tasks").getAsInt());
        assertEquals(1, summary.getAsJsonObject("ordersByState").get("ACTIVE").getAsInt());
        assertEquals(1, summary.getAsJsonObject("ordersByState").get("DONE").getAsInt());
        assertEquals(1, summary.getAsJsonObject("tasksByState").get("RUNNING").getAsInt());
        assertEquals(1, summary.getAsJsonObject("tasksByState").get("QUEUED").getAsInt());
        assertEquals(1, summary.getAsJsonObject("tasksByState").get("DONE").getAsInt());
        assertTrue(json.get("readOnly").getAsBoolean());
        assertEquals(0, json.getAsJsonArray("sourceErrors").size());
    }

    @Test
    void jsonCarriesTaskDetailBlockedReasonAndGoal() {
        Task t = task("t1", TaskState.BLOCKED);
        t.phase = "POWER_BLOCKED";
        t.progressDone = 2;
        t.progressTotal = 5;
        t.attempts = 3;
        t.refId = "rts-1";
        t.blockedReason = new BlockedReason("POWER_BLOCKED", "找不到电源");
        WorkOrder wo = order("w1", WorkOrderState.DEGRADED, t);
        wo.goal = "建 1 台熔炉";

        JsonObject json = TaskSnapshotJson.toJson(new TaskHub.Snapshot(
                1L, List.of(wo), Collections.emptyMap()));
        JsonObject oj = json.getAsJsonArray("orders").get(0).getAsJsonObject();
        assertEquals("建 1 台熔炉", oj.get("goal").getAsString());
        assertEquals("DEGRADED", oj.get("state").getAsString());
        JsonObject tj = oj.getAsJsonArray("tasks").get(0).getAsJsonObject();
        assertEquals("POWER_BLOCKED", tj.get("phase").getAsString());
        assertEquals(2, tj.get("progressDone").getAsInt());
        assertEquals(5, tj.get("progressTotal").getAsInt());
        assertEquals(3, tj.get("attempts").getAsInt());
        assertEquals("rts-1", tj.get("refId").getAsString());
        assertEquals("POWER_BLOCKED", tj.getAsJsonObject("blockedReason").get("code").getAsString());
        assertEquals("找不到电源", tj.getAsJsonObject("blockedReason").get("text").getAsString());
    }

    @Test
    void workflowWorkOrderHasNoGoal() {
        WorkOrder wo = new WorkOrder("w", "维护 x", "maintain", "test", true);
        assertNull(wo.goal);
        assertNotNull(wo.state);
    }
}
