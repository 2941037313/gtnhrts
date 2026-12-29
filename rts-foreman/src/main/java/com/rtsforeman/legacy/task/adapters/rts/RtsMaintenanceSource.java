package com.rtsforeman.legacy.task.adapters.rts;

import com.rtsforeman.legacy.building.maintenance.MaintenanceService;
import com.rtsforeman.legacy.building.maintenance.MaintenanceSnapshot;
import com.rtsforeman.legacy.building.maintenance.WatchState;
import com.rtsforeman.legacy.task.BlockedReason;
import com.rtsforeman.legacy.task.Task;
import com.rtsforeman.legacy.task.TaskKind;
import com.rtsforeman.legacy.task.TaskState;
import com.rtsforeman.legacy.task.WorkOrder;
import com.rtsforeman.legacy.task.WorkOrderSource;
import com.rtsforeman.legacy.task.WorkOrderState;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 RTS 维护监视（S5 StationWatch）快照成 WorkOrder / Task 只读视图：
 * 每条 watch → 一条 template=maintain 的 WorkOrder（长驻 / 工作流型，没有产物 goal）+ 一条 MAINTAIN 任务。
 */
public final class RtsMaintenanceSource implements WorkOrderSource {
    public static final String ID = "rts.maintenance";
    public static final RtsMaintenanceSource INSTANCE = new RtsMaintenanceSource();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public List<WorkOrder> snapshot() {
        List<WorkOrder> out = new ArrayList<>();
        MaintenanceSnapshot snap = MaintenanceService.get().snapshot();
        if (snap != null && snap.entries != null) {
            for (MaintenanceSnapshot.Entry e : snap.entries) if (e != null) out.add(adapt(e));
        }
        return out;
    }

    public static WorkOrder adapt(MaintenanceSnapshot.Entry e) {
        String name = e.displayName == null || e.displayName.trim().isEmpty() ? e.id : e.displayName;
        WorkOrder wo = new WorkOrder("rts.maintain:" + e.id, "维护 " + name, "maintain", ID, true);
        wo.goal = null; // 工作流型：没有产物
        wo.createdAt = e.createdAt;
        wo.updatedAt = e.lastCheckedAt;
        wo.state = orderState(e.state, e.enabled);

        Task task = new Task(wo.id + ":maintain", wo.id, TaskKind.MAINTAIN, "维护 " + name);
        task.state = taskState(e.state, e.enabled);
        task.phase = e.state == null ? "" : e.state.name();
        task.attempts = e.repairAttempts;
        task.refId = e.id;
        task.createdAt = e.createdAt;
        task.updatedAt = e.lastCheckedAt;
        task.detail = e.detail == null ? "" : e.detail;
        if (e.state != null && e.state.isProblem()) {
            task.blockedReason = new BlockedReason(
                    e.lastIssueCode == null ? "MAINTENANCE_PROBLEM" : e.lastIssueCode,
                    e.detail == null ? "" : e.detail);
        }
        wo.addTask(task);
        return wo;
    }

    public static WorkOrderState orderState(WatchState s, boolean enabled) {
        if (!enabled) return WorkOrderState.STOPPED;
        if (s == null) return WorkOrderState.ACTIVE;
        switch (s) {
            case PAUSED: return WorkOrderState.PAUSED;
            case DISABLED: return WorkOrderState.STOPPED;
            case MISSING:
            case REPAIR_FAILED: return WorkOrderState.BROKEN;
            case NEED_MAINTENANCE:
            case UNPOWERED:
            case BLOCKED:
            case CHANGED:
            case REPAIRING: return WorkOrderState.DEGRADED;
            default: return WorkOrderState.ACTIVE;
        }
    }

    public static TaskState taskState(WatchState s, boolean enabled) {
        if (!enabled) return TaskState.CANCELLED;
        if (s == null) return TaskState.QUEUED;
        switch (s) {
            case PAUSED: return TaskState.PAUSED;
            case DISABLED: return TaskState.CANCELLED;
            case REPAIRING: return TaskState.RUNNING;
            case NEED_MAINTENANCE:
            case UNPOWERED:
            case BLOCKED:
            case MISSING:
            case CHANGED:
            case REPAIR_FAILED: return TaskState.BLOCKED;
            default: return TaskState.QUEUED;
        }
    }
}
