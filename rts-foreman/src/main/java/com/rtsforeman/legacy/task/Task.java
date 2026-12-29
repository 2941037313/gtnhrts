package com.rtsforeman.legacy.task;

import java.util.ArrayList;
import java.util.List;

/**
 * 工单核心的任务（v1 第一阶段 = 只读快照模型）。
 *
 * <p>Task 一律是同步可执行单元（一次性、执行到 DONE）；工作流节点的异步触发由后续阶段实现。
 * 这一阶段的 Task 都是从 RTS 域快照出来的只读视图（{@link #readOnly} = true），
 * 还不是可提交给执行器的对象。</p>
 */
public final class Task {
    public final String id;
    public final String workOrderId;
    public final TaskKind kind;
    /**
     * 工作流任务（FILL_WATER / CLEAR_ASH / REFUEL…）用文字 kind，不走 {@link TaskKind} 枚举。
     * 非空时优先于 {@link #kind} 用于序列化 / 展示。
     */
    public String kindText = "";
    public final String title;

    public TaskState state = TaskState.QUEUED;
    /** RTS 域里的细节阶段（如 PLACING / POWER_WIRING）；不参与统一状态词表。 */
    public String phase = "";
    public int priority;
    public int progressDone;
    public int progressTotal;
    public String progressUnit = "";
    public BlockedReason blockedReason;
    /** 依赖的前置任务 id（§1.9 needs 展开后的 dependsOn）。 */
    public final List<String> dependsOn = new ArrayList<>();
    public String parentTaskId;
    /** 由哪个工作流节点 / 观察器派发（后续阶段）。 */
    public String emittedBy;
    /** 对应 RTS 域对象的 id（BuildOrder id / PowerTicket id / 队列条目 id / watch id）。 */
    public String refId = "";
    public String detail = "";
    public int attempts;
    public long createdAt;
    public long updatedAt;
    /** 只读快照：由 RTS 域状态即时反射出来的视图，不是我们自己的可执行 Task。 */
    public boolean readOnly = true;

    public Task(String id, String workOrderId, TaskKind kind, String title) {
        this.id = id;
        this.workOrderId = workOrderId;
        this.kind = kind;
        this.title = title == null ? "" : title;
    }

    /** 工作流生成的工单：kind 用文字（不要给 TaskKind 枚举加热载常量）。 */
    public Task(String id, String workOrderId, String kindText, String title) {
        this.id = id;
        this.workOrderId = workOrderId;
        this.kind = null;
        this.kindText = kindText == null ? "" : kindText;
        this.title = title == null ? "" : title;
    }

    public boolean isTerminal() {
        return state != null && state.isTerminal();
    }
}
