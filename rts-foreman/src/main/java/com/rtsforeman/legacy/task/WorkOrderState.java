package com.rtsforeman.legacy.task;

/**
 * 工单状态（§1.10）。
 *
 * <p>一次性工单可以走到 {@link #DONE} / {@link #FAILED}；工作流工单没有 DONE，用
 * {@link #DEGRADED} / {@link #BROKEN} 表示坏了，{@link #STOPPED} 表示用户结束。</p>
 */
public enum WorkOrderState {
    ACTIVE, PAUSED, DEGRADED, BROKEN, DONE, FAILED, CANCELLED, STOPPED;

    public boolean isTerminal() {
        return this == DONE || this == FAILED || this == CANCELLED || this == STOPPED;
    }
}
