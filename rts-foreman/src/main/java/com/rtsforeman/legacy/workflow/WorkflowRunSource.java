package com.rtsforeman.legacy.workflow;

import com.rtsforeman.legacy.task.Task;
import com.rtsforeman.legacy.task.TaskState;
import com.rtsforeman.legacy.task.WorkOrder;
import com.rtsforeman.legacy.task.WorkOrderSource;
import com.rtsforeman.legacy.task.WorkOrderState;

import java.util.ArrayList;
import java.util.List;

/**
 * 工单来源：把「工作流触发后生成的工单」（{@link WorkflowRun}，`wfrun:…`）快照成统一的
 * {@link WorkOrder} 视图 —— 出现在工单页 / {@code autobuild_jobs_status} / WorkOrderStore 归档。
 *
 * <p>工作流定义本身不是工单；只有它触发出来的、带任务列表的工单才是。旧的常驻 `flow:*`
 * 工作流不再作为工单来源（{@link WorkflowRuntime} 不再 implements WorkOrderSource）。</p>
 */
public final class WorkflowRunSource implements WorkOrderSource {
    public static final String SOURCE_ID = "workflow";
    public static final WorkflowRunSource INSTANCE = new WorkflowRunSource();

    private WorkflowRunSource() {}

    @Override
    public String id() {
        return SOURCE_ID;
    }

    @Override
    public List<WorkOrder> snapshot() {
        List<WorkOrder> out = new ArrayList<>();
        List<WorkflowRun> runs;
        try {
            runs = WorkflowRuntime.get().snapshotRuns();
        } catch (Throwable t) {
            return out;
        }
        if (runs == null) return out;
        for (WorkflowRun r : runs) {
            if (r == null || r.id == null || r.id.isEmpty()) continue;
            try {
                out.add(toWorkOrder(r));
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static WorkOrder toWorkOrder(WorkflowRun r) {
        WorkOrder wo = new WorkOrder(r.id, r.title(), "workflow", SOURCE_ID, false);
        wo.state = mapState(r.state);
        wo.createdAt = r.createdAt;
        wo.updatedAt = r.updatedAt;
        if (r.tasks != null) {
            for (WorkflowRun.Task rt : r.tasks) {
                if (rt == null) continue;
                // 工作流任务用文字 kind（FILL_WATER / CLEAR_ASH / REFUEL），不给 TaskKind 枚举加常量
                Task t = new Task(rt.id, r.id, rt.kind, rt.title);
                t.state = mapTaskState(rt.state);
                t.detail = rt.detail == null ? "" : rt.detail;
                t.progressDone = rt.progressDone;
                t.progressTotal = rt.progressTotal;
                t.progressUnit = rt.progressUnit == null ? "" : rt.progressUnit;
                t.readOnly = false;
                t.createdAt = r.createdAt;
                t.updatedAt = r.updatedAt;
                t.emittedBy = r.workflowId;
                wo.addTask(t);
            }
        }
        return wo;
    }

    private static WorkOrderState mapState(String state) {
        if (WorkflowRun.STATE_DONE.equals(state)) return WorkOrderState.DONE;
        if (WorkflowRun.STATE_FAILED.equals(state)) return WorkOrderState.FAILED;
        if (WorkflowRun.STATE_BLOCKED.equals(state)) return WorkOrderState.BROKEN;
        if (WorkflowRun.STATE_CANCELLED.equals(state)) return WorkOrderState.CANCELLED;
        return WorkOrderState.ACTIVE;
    }

    private static TaskState mapTaskState(String state) {
        if ("RUNNING".equals(state)) return TaskState.RUNNING;
        if ("DONE".equals(state)) return TaskState.DONE;
        if ("FAILED".equals(state)) return TaskState.FAILED;
        if ("BLOCKED".equals(state)) return TaskState.BLOCKED;
        if ("CANCELLED".equals(state)) return TaskState.CANCELLED;
        return TaskState.QUEUED;
    }
}
