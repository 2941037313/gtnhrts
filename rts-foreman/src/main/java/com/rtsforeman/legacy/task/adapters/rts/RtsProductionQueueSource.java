package com.rtsforeman.legacy.task.adapters.rts;

import com.rtsforeman.legacy.production.execution.ProductionJob;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.task.Task;
import com.rtsforeman.legacy.task.TaskKind;
import com.rtsforeman.legacy.task.TaskState;
import com.rtsforeman.legacy.task.WorkOrder;
import com.rtsforeman.legacy.task.WorkOrderSource;
import com.rtsforeman.legacy.task.WorkOrderState;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 RTS 合成队列（ProductionQueue）快照成 WorkOrder / Task 只读视图：
 * 每个队列条目 → template=produce 的 WorkOrder + 一条 CRAFT 任务。
 * 当前正在执行的那个条目是 RUNNING，其余 QUEUED。
 */
public final class RtsProductionQueueSource implements WorkOrderSource {
    public static final String ID = "rts.produce";
    public static final RtsProductionQueueSource INSTANCE = new RtsProductionQueueSource();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public List<WorkOrder> snapshot() {
        List<WorkOrder> out = new ArrayList<>();
        ProductionQueue q = ProductionQueue.get();
        TaskManager tm = TaskManager.get();
        ProductionJob job = tm.getActiveJob();
        List<ProductionQueue.QueueEntry> entries = q.getEntries();
        if (entries != null) {
            for (ProductionQueue.QueueEntry e : entries) {
                if (e == null) continue;
                boolean executing;
                try {
                    executing = tm.isExecutingEntry(e);
                } catch (Throwable ignored) {
                    executing = false;
                }
                out.add(adapt(e, executing, job));
            }
        }
        return out;
    }

    public static WorkOrder adapt(ProductionQueue.QueueEntry e, boolean executing, ProductionJob job) {
        String name = e.target == null || e.target.displayName == null || e.target.displayName.isEmpty()
                ? (e.target == null ? "?" : e.target.registryId)
                : e.target.displayName;
        String title = "制造 " + name + " × " + e.getCount();
        WorkOrder wo = new WorkOrder("rts.produce:" + e.entryId, title, "produce", ID, true);
        wo.goal = title;
        wo.state = WorkOrderState.ACTIVE;

        Task task = new Task(wo.id + ":craft", wo.id, TaskKind.CRAFT, title);
        task.state = executing ? TaskState.RUNNING : TaskState.QUEUED;
        task.progressTotal = e.getCount();
        task.progressUnit = "item";
        task.refId = e.entryId;
        if (executing && job != null) {
            if (job.getState() != null) task.phase = job.getState().name();
            String step = job.getCurrentStepText();
            task.detail = step == null ? "" : step;
            try {
                ProductionPlan plan = job.getPlan();
                if (plan != null && plan.stages != null && !plan.stages.isEmpty()) {
                    task.progressDone = job.getCompletedStageCount();
                    task.progressTotal = plan.stages.size();
                    task.progressUnit = "stage";
                }
            } catch (Throwable ignored) {
            }
        }
        wo.addTask(task);
        return wo;
    }
}
