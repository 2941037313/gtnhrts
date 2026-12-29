package com.rtsforeman.legacy.task;

/** 任务统一状态（docs/workorder-core-v1.md §1.2）；各 RTS 域的细节阶段放 Task.phase。 */
public enum TaskState {
    QUEUED, PLANNING, RUNNING, BLOCKED, DONE, FAILED, CANCELLED, PAUSED;

    public boolean isTerminal() {
        return this == DONE || this == FAILED || this == CANCELLED;
    }

    /** 把 RTS 域的字面状态宽松解析；不认识的按 null。 */
    public static TaskState parse(String raw) {
        if (raw == null) return null;
        try {
            return valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
