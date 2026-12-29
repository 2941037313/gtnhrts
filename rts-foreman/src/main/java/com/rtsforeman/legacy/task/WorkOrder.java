package com.rtsforeman.legacy.task;

import java.util.ArrayList;
import java.util.List;

/**
 * 工单（docs/workorder-core-v1.md §1.1）。
 *
 * <p>工单 = 目标：一次性工单有 {@link #goal}（产物 / 完成条件）；工作流工单没有产物、没有
 * DONE（{@link #goal} 为 null）。第一阶段只有 RTS 域快照出来的只读视图。</p>
 */
public final class WorkOrder {
    public final String id;
    public final String title;
    /** 入口 / 工作流模板：build / flatten / roof / power / maintain / produce … */
    public final String template;
    /** 产生这条快照的源：rts.build / rts.power / rts.maintenance / rts.produce */
    public final String source;
    /** 产物 / 完成条件；只有一次性工单有，工作流工单为 null。 */
    public String goal;
    public WorkOrderState state = WorkOrderState.ACTIVE;
    public final boolean readOnly;
    public long createdAt;
    public long updatedAt;
    public final List<Task> tasks = new ArrayList<>();
    /**
     * 工作流型工单的运行态（节点 / 阈值 / 最近观察）；一次性工单为 null。
     * 运行状态、参数和节点状态由 workflow 运行时写入；核心调度只读。
     */
    public WorkflowInfo workflow;

    public WorkOrder(String id, String title, String template, String source, boolean readOnly) {
        this.id = id;
        this.title = title == null ? "" : title;
        this.template = template == null ? "" : template;
        this.source = source == null ? "" : source;
        this.readOnly = readOnly;
    }

    public Task addTask(Task task) {
        if (task != null) tasks.add(task);
        return task;
    }

    public Task task(String id) {
        for (Task t : tasks) if (t.id.equals(id)) return t;
        return null;
    }
}
