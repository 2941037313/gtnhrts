package com.gtnhrts.rts.automation.step1.order;

/** User/queue actions accepted for one {@code step1.craft_order} task. */
public enum OrderQueueAction {
    PAUSE,
    RESUME,
    CANCEL,
    /** NEEDS_ATTENTION -> PAUSED so an explicit RESUME can be requested afterwards. */
    ACKNOWLEDGE;

    /** Maps the existing task command names used by W7's {@code AutomationRuntime.taskAction}. */
    public static OrderQueueAction fromCommandName(String name) {
        if (name == null) throw new IllegalArgumentException("name");
        return switch (name) {
            case "task.pause" -> PAUSE;
            case "task.resume" -> RESUME;
            case "task.cancel" -> CANCEL;
            case "task.acknowledge" -> ACKNOWLEDGE;
            default -> throw new IllegalArgumentException("unknown task action: " + name);
        };
    }
}
