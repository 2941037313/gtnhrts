package com.rtsforeman.legacy.task.adapters.rts;

import com.rtsforeman.legacy.building.construction.BuildOrder;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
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
 * 把 RTS 建设订单快照成我们的 WorkOrder / Task 只读视图（第一阶段：只看，不改 RTS）。
 *
 * <p>映射：BuildOrder → 一个 WorkOrder（template = build / flatten / roof），主任务 kind 对应
 * BUILD / FLATTEN / ROOF；进入供电阶段（Stage.POWER 或 POWER_* 状态）时主任务记 DONE，
 * 并多一条 POWER 任务。状态细节放 phase，统一状态走 TaskState。</p>
 */
public final class RtsBuildOrderSource implements WorkOrderSource {
    public static final String ID = "rts.build";
    public static final RtsBuildOrderSource INSTANCE = new RtsBuildOrderSource();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public List<WorkOrder> snapshot() {
        List<WorkOrder> out = new ArrayList<>();
        List<BuildOrder> orders = BuildOrderManager.get().getOrders();
        if (orders != null) {
            for (BuildOrder o : orders) if (o != null) out.add(adapt(o));
        }
        return out;
    }

    public static WorkOrder adapt(BuildOrder o) {
        boolean roof = o.isRoof();
        boolean flattenOnly = !roof && o.isFlattenOnly();
        TaskKind kind = roof ? TaskKind.ROOF : (flattenOnly ? TaskKind.FLATTEN : TaskKind.BUILD);
        String template = roof ? "roof" : (flattenOnly ? "flatten" : "build");
        String title;
        if (roof) title = "顶棚 " + safe(o.areaLabel);
        else if (flattenOnly) title = "整平 " + safe(o.areaLabel);
        else title = "建造 " + safe(o.deviceId) + " × " + o.count;

        WorkOrder wo = new WorkOrder("rts.build:" + o.id, title, template, ID, true);
        wo.goal = title;
        wo.createdAt = o.createdAt;
        wo.updatedAt = o.getUpdatedAt();
        BuildOrder.State s = o.getState();
        boolean powerStage = isPowerState(s) || o.getStage() == BuildOrder.Stage.POWER;
        wo.state = orderState(s);

        Task main = new Task(wo.id + ":main", wo.id, kind, title);
        main.state = powerStage ? TaskState.DONE : taskState(s);
        main.phase = (o.getStage() == null ? "" : o.getStage().name() + "/") + (s == null ? "" : s.name());
        main.progressDone = o.getProgressDone();
        main.progressTotal = o.getProgressTotal();
        main.attempts = o.getAttempts();
        main.createdAt = o.createdAt;
        main.updatedAt = o.getUpdatedAt();
        main.refId = o.id;
        main.detail = join(o.getDetail(), o.getLastError());
        wo.addTask(main);

        if (powerStage) {
            Task power = new Task(wo.id + ":power", wo.id, TaskKind.POWER, "供电 " + safe(o.areaLabel));
            power.state = powerTaskState(s);
            power.phase = s == null ? "" : s.name();
            power.createdAt = o.createdAt;
            power.updatedAt = o.getUpdatedAt();
            power.attempts = o.getAttempts();
            power.refId = o.getPowerTicketId() == null ? o.id : o.getPowerTicketId();
            power.detail = firstNonEmpty(o.getPowerWarning(), o.getDetail(), o.getLastError());
            if (power.state == TaskState.BLOCKED || power.state == TaskState.FAILED) {
                power.blockedReason = new BlockedReason(s == null ? "POWER_BLOCKED" : s.name(), power.detail);
            }
            wo.addTask(power);
        }
        return wo;
    }

    public static boolean isPowerState(BuildOrder.State s) {
        return s == BuildOrder.State.POWER_PLANNING
                || s == BuildOrder.State.POWER_WIRING
                || s == BuildOrder.State.POWER_BLOCKED;
    }

    /** BuildOrder.State → 我们的 WorkOrderState。 */
    public static WorkOrderState orderState(BuildOrder.State s) {
        if (s == null) return WorkOrderState.ACTIVE;
        switch (s) {
            case DONE: return WorkOrderState.DONE;
            case FAILED: return WorkOrderState.FAILED;
            case CANCELLED: return WorkOrderState.CANCELLED;
            case POWER_BLOCKED: return WorkOrderState.DEGRADED;
            default: return WorkOrderState.ACTIVE;
        }
    }

    /** BuildOrder.State → 主任务的统一 TaskState（供电阶段的主任务单独记 DONE）。 */
    public static TaskState taskState(BuildOrder.State s) {
        if (s == null) return TaskState.QUEUED;
        switch (s) {
            case QUEUED: return TaskState.QUEUED;
            case DONE: return TaskState.DONE;
            case FAILED: return TaskState.FAILED;
            case CANCELLED: return TaskState.CANCELLED;
            case POWER_BLOCKED: return TaskState.BLOCKED;
            default: return TaskState.RUNNING;
        }
    }

    /** 供电阶段 POWER_* → POWER 任务的统一 TaskState。 */
    public static TaskState powerTaskState(BuildOrder.State s) {
        if (s == null) return TaskState.QUEUED;
        switch (s) {
            case POWER_PLANNING: return TaskState.PLANNING;
            case POWER_WIRING: return TaskState.RUNNING;
            case POWER_BLOCKED: return TaskState.BLOCKED;
            case DONE: return TaskState.DONE;
            case FAILED: return TaskState.FAILED;
            case CANCELLED: return TaskState.CANCELLED;
            default: return TaskState.QUEUED;
        }
    }

    static String safe(String s) {
        return s == null ? "" : s;
    }

    static String join(String a, String b) {
        String x = safe(a).trim();
        String y = safe(b).trim();
        if (x.isEmpty()) return y;
        if (y.isEmpty()) return x;
        return x + " | " + y;
    }

    static String firstNonEmpty(String... values) {
        if (values != null) {
            for (String v : values) if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
}
