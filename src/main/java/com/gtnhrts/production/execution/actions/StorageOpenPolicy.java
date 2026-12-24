package com.gtnhrts.production.execution.actions;

/** 一次开箱动作内的等待预算。只在从未收到窗口时重试。 */
record StorageOpenPolicy(int initialTicks, int retries) {
    StorageOpenPolicy {
        initialTicks = Math.max(10, Math.min(200, initialTicks));
        retries = Math.max(0, Math.min(5, retries));
    }

    int timeout(int previousTimeouts) {
        return Math.min(200, initialTicks * (1 + previousTimeouts));
    }

    boolean retry(int timeouts, boolean receivedWindow) {
        return !receivedWindow && timeouts <= retries;
    }
}
