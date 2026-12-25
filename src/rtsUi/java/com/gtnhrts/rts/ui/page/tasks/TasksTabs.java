package com.gtnhrts.rts.ui.page.tasks;

/** Four in-page tabs of the single {@code tasks} page; never additional PageIds. */
public enum TasksTabs {
    TASKS("tasks", "rts.ui.tasks.tab.tasks"), QUEUE("queue", "rts.ui.tasks.tab.queue"),
    OVERVIEW("overview", "rts.ui.tasks.tab.overview"), DIAGNOSTICS("diagnostics", "rts.ui.tasks.tab.diagnostics");
    public final String id, labelKey;
    TasksTabs(String id, String labelKey) { this.id = id; this.labelKey = labelKey; }
    public static TasksTabs parse(String id) {
        if (id != null) for (TasksTabs t : values()) if (t.id.equals(id)) return t;
        return TASKS;
    }
}
