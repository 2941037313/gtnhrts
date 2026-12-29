package com.rtsforeman.legacy.task.adapters.rts;

import com.rtsforeman.legacy.building.construction.BuildOrder;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
import com.rtsforeman.legacy.building.power.PowerTicket;
import com.rtsforeman.legacy.building.power.PowerTicketManager;
import com.rtsforeman.legacy.task.BlockedReason;
import com.rtsforeman.legacy.task.Task;
import com.rtsforeman.legacy.task.TaskKind;
import com.rtsforeman.legacy.task.TaskState;
import com.rtsforeman.legacy.task.WorkOrder;
import com.rtsforeman.legacy.task.WorkOrderSource;
import com.rtsforeman.legacy.task.WorkOrderState;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 把 RTS 供电工单快照成 WorkOrder / Task 只读视图。
 *
 * <p>已经挂在某个建设订单上的供电工单（ownerOrderId 命中现有 BuildOrder）会被折叠进那条建设
 * WorkOrder 的 POWER 任务里，这里跳过避免重复；独立供电工单（没有 owner 或 owner 已不在订单列表）
 * 单独成一条 WorkOrder。</p>
 */
public final class RtsPowerTicketSource implements WorkOrderSource {
    public static final String ID = "rts.power";
    public static final RtsPowerTicketSource INSTANCE = new RtsPowerTicketSource();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public List<WorkOrder> snapshot() {
        List<WorkOrder> out = new ArrayList<>();
        Set<String> orderIds = new HashSet<>();
        List<BuildOrder> orders = BuildOrderManager.get().getOrders();
        if (orders != null) {
            for (BuildOrder o : orders) if (o != null && o.id != null) orderIds.add(o.id);
        }
        List<PowerTicket> tickets = PowerTicketManager.get().tickets();
        if (tickets != null) {
            for (PowerTicket t : tickets) {
                if (t == null) continue;
                String owner = t.ownerOrderId();
                if (owner != null && !owner.isEmpty() && orderIds.contains(owner)) continue;
                out.add(adapt(t));
            }
        }
        return out;
    }

    public static WorkOrder adapt(PowerTicket t) {
        String owner = t.ownerOrderId();
        String label = owner != null && !owner.isEmpty() ? "订单 " + owner : t.id();
        WorkOrder wo = new WorkOrder("rts.power:" + t.id(), "供电 " + label, "power", ID, true);
        wo.goal = "接通供电";
        wo.createdAt = t.createdAt();
        wo.updatedAt = t.updatedAt();
        wo.state = orderState(t.state());

        Task task = new Task(wo.id + ":power", wo.id, TaskKind.POWER, "供电 " + label);
        task.state = taskState(t.state());
        task.phase = t.state() == null ? "" : t.state().name();
        task.attempts = t.attempts();
        task.refId = t.id();
        task.createdAt = t.createdAt();
        task.updatedAt = t.updatedAt();
        task.detail = RtsBuildOrderSource.join(t.detail(), t.lastError());
        if (task.state == TaskState.BLOCKED || task.state == TaskState.FAILED) {
            String err = t.lastError() == null ? "" : t.lastError().trim();
            String code = err.isEmpty()
                    ? (t.state() == null ? "POWER_BLOCKED" : "POWER_" + t.state().name())
                    : err;
            task.blockedReason = new BlockedReason(
                    code, RtsBuildOrderSource.firstNonEmpty(t.detail(), t.lastError()));
        }
        wo.addTask(task);
        return wo;
    }

    public static WorkOrderState orderState(PowerTicket.State s) {
        if (s == null) return WorkOrderState.ACTIVE;
        switch (s) {
            case DONE: return WorkOrderState.DONE;
            case FAILED: return WorkOrderState.FAILED;
            case CANCELLED: return WorkOrderState.CANCELLED;
            case BLOCKED: return WorkOrderState.DEGRADED;
            default: return WorkOrderState.ACTIVE;
        }
    }

    public static TaskState taskState(PowerTicket.State s) {
        if (s == null) return TaskState.QUEUED;
        switch (s) {
            case PLANNING: return TaskState.PLANNING;
            case PLACING:
            case CONNECTING:
            case VERIFYING: return TaskState.RUNNING;
            case BLOCKED: return TaskState.BLOCKED;
            case DONE: return TaskState.DONE;
            case FAILED: return TaskState.FAILED;
            case CANCELLED: return TaskState.CANCELLED;
            default: return TaskState.QUEUED;
        }
    }
}
