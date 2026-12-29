package com.rtsforeman.legacy.task.workflow;

import com.rtsforeman.legacy.task.BlockedReason;
import com.rtsforeman.legacy.task.Task;
import com.rtsforeman.legacy.task.TaskKind;
import com.rtsforeman.legacy.task.TaskState;
import com.rtsforeman.legacy.task.WorkOrder;
import com.rtsforeman.legacy.task.WorkOrderState;
import com.rtsforeman.legacy.task.WorkflowInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条工作流型工单的持久化记录（docs/workorder-core-v1.md §1.1 / §1.8）。
 *
 * <p>记录本身是纯 Java 值对象，Gson 直接持久化成 SQLite workflow_orders.json；
 * 绑定的工单定义 / 规则和解析后的参数（item、阈值、满量、检查周期、取料策略）都随实例记录，
 * {@link #toWorkOrder()} 给出统一只读视图。</p>
 *
 * <p>工作流工单没有 goal、没有 DONE：只要锅炉还在就一直是 ACTIVE（目标消失后运行时会删除
 * 这条记录，TaskHub 的 WorkOrderStore 会按“从快照消失”把它归档成 STOPPED）。它每个触发生成
 * 的 REFUEL Task 才是会 DONE / FAILED 的一次性任务。</p>
 */
public final class WorkflowOrderRecord {
    public static final int MAX_KEPT_TASKS = 8;

    public String id = "";
    public String worldKey = "";
    public int dim;
    public int x;
    public int y;
    public int z;
    public String targetName = "";
    public String title = "";
    /** 来源配置：工作流定义 id 与触发它的规则 id。 */
    public String definitionId = "";
    public String ruleId = "";
    public String template = "";
    public String targetKind = "";
    /** 由 definition.params 解析出的补料参数（不是代码常量）。 */
    public String itemId = "";
    public int itemMeta;
    public int triggerGap;
    public int fillTo;
    public int intervalTicks;
    public int minWaterMb;
    public String sourcePolicy = "";
    public WorkOrderState state = WorkOrderState.ACTIVE;
    public long createdAt;
    public long updatedAt;
    /** 下一个任务编号；递增并随记录落盘，重开不会复用旧任务 id。 */
    public int nextTaskSeq;
    public Node node = new Node();
    public List<TaskEntry> tasks = new ArrayList<>();

    public static final class Node {
        public String id = "refuel";
        public WorkflowNodeState state = WorkflowNodeState.ARMED;
        public int lastCount = -1;
        public int lastGap = -1;
        /** 本次 IN_FLIGHT 派发之前的槽内煤炭数（用来算这次实际补入的数量）。 */
        public int beforeCount = -1;
        public long lastCheckedAt;
        public long nextCheckAt;
        public long lastFiredAt;
        public int consecutiveFailures;
        public String lastError = "";
        public String currentTaskId = "";
    }

    /** 工作流节点派发的一次性 REFUEL 任务的持久化形态。 */
    public static final class TaskEntry {
        public String id = "";
        public TaskKind kind = TaskKind.REFUEL;
        public String title = "";
        public TaskState state = TaskState.QUEUED;
        public String phase = "";
        public int progressDone;
        public int progressTotal;
        public String progressUnit = "个";
        public String blockedCode = "";
        public String blockedText = "";
        public String detail = "";
        public int attempts;
        public long createdAt;
        public long updatedAt;

        public Task toTask(String workOrderId) {
            Task t = new Task(id, workOrderId,
                    kind == null ? TaskKind.REFUEL : kind, title);
            t.state = state == null ? TaskState.QUEUED : state;
            t.phase = phase == null ? "" : phase;
            t.progressDone = progressDone;
            t.progressTotal = progressTotal;
            t.progressUnit = progressUnit == null ? "" : progressUnit;
            t.detail = detail == null ? "" : detail;
            t.attempts = attempts;
            t.createdAt = createdAt;
            t.updatedAt = updatedAt;
            t.readOnly = false;
            t.emittedBy = "refuel";
            if (blockedCode != null && !blockedCode.isEmpty()) {
                t.blockedReason = new BlockedReason(blockedCode, blockedText == null ? "" : blockedText);
            }
            return t;
        }

        public void clearBlocked() {
            blockedCode = "";
            blockedText = "";
        }
    }

    public TaskEntry task(String taskId) {
        if (taskId == null || taskId.isEmpty() || tasks == null) return null;
        for (TaskEntry t : tasks) if (t != null && taskId.equals(t.id)) return t;
        return null;
    }

    public TaskEntry lastTask() {
        if (tasks == null || tasks.isEmpty()) return null;
        return tasks.get(tasks.size() - 1);
    }

    /** 新建并登记一个 REFUEL 任务（只保留最近 MAX_KEPT_TASKS 条，避免长期工单无限增长）。 */
    public TaskEntry addTask(String taskTitle, long nowMs) {
        TaskEntry t = new TaskEntry();
        nextTaskSeq++;
        t.id = id + ":t" + nextTaskSeq;
        t.title = taskTitle == null ? "" : taskTitle;
        t.createdAt = nowMs;
        t.updatedAt = nowMs;
        if (tasks == null) tasks = new ArrayList<>();
        tasks.add(t);
        while (tasks.size() > MAX_KEPT_TASKS) {
            TaskEntry old = tasks.remove(0);
            if (old != null && old.id != null && old.id.equals(node == null ? null : node.currentTaskId)) {
                // 绝不丢掉在途任务（正常情况下最多只有一条，且不会被 trim 掉）。
                tasks.add(old);
                break;
            }
        }
        return t;
    }

    public WorkflowInfo toWorkflowInfo() {
        WorkflowInfo w = new WorkflowInfo();
        w.templateId = template == null ? "" : template;
        w.definitionId = definitionId == null ? "" : definitionId;
        w.ruleId = ruleId == null ? "" : ruleId;
        Node n = node == null ? new Node() : node;
        w.nodeId = n.id == null ? "" : n.id;
        w.nodeState = n.state == null ? "" : n.state.name();
        w.targetDim = dim;
        w.targetX = x;
        w.targetY = y;
        w.targetZ = z;
        w.targetName = targetName == null ? "" : targetName;
        w.itemId = itemId == null ? "" : itemId;
        w.itemMeta = itemMeta;
        w.triggerGap = triggerGap;
        w.fillTo = fillTo;
        w.intervalTicks = intervalTicks;
        w.minWaterMb = minWaterMb;
        w.sourcePolicy = sourcePolicy == null ? "" : sourcePolicy;
        w.lastCount = n.lastCount;
        w.lastGap = n.lastGap;
        w.lastCheckedAt = n.lastCheckedAt;
        w.nextCheckAt = n.nextCheckAt;
        w.lastFiredAt = n.lastFiredAt;
        w.consecutiveFailures = n.consecutiveFailures;
        w.lastError = n.lastError == null ? "" : n.lastError;
        w.currentTaskId = n.currentTaskId == null ? "" : n.currentTaskId;
        return w;
    }

    /** 提供给 TaskHub / 外部页面的统一只读视图（工作流工单 goal 必须为 null）。 */
    public WorkOrder toWorkOrder() {
        WorkOrder wo = new WorkOrder(id, title == null ? "" : title, template,
                "workflow", false);
        wo.state = state == null ? WorkOrderState.ACTIVE : state;
        wo.goal = null;
        wo.createdAt = createdAt;
        wo.updatedAt = updatedAt;
        wo.workflow = toWorkflowInfo();
        if (tasks != null) {
            for (TaskEntry t : tasks) {
                if (t != null) wo.addTask(t.toTask(id));
            }
        }
        return wo;
    }
}
