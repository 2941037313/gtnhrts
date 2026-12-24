package com.gtnhrts.rts.core.task.store;

/** Public fail-closed storage status; blocked means no further task writes are accepted. */
public record TaskStoreStatus(boolean blocked, String code, String messageKey) {

    public TaskStoreStatus {
        if (blocked) {
            if (code == null || code.isEmpty() || messageKey == null || messageKey.isEmpty()) {
                throw new IllegalArgumentException("blocked status requires code and messageKey");
            }
        } else if (code != null || messageKey != null) {
            throw new IllegalArgumentException("healthy status carries no code");
        }
    }

    public static TaskStoreStatus ok() {
        return new TaskStoreStatus(false, null, null);
    }

    public static TaskStoreStatus blocked(String code, String messageKey) {
        return new TaskStoreStatus(true, code, messageKey);
    }
}
