package com.gtnhrts.interaction.open;

/** 一次开箱动作内的等待预算。只在从未收到窗口时重试。 */
public record StorageOpenPolicy(int initialTicks, int retries) {
    public StorageOpenPolicy {
        initialTicks = Math.max(10, Math.min(200, initialTicks));
        retries = Math.max(0, Math.min(5, retries));
    }

    public int timeout(int previousTimeouts) {
        return Math.min(200, initialTicks * (1 + previousTimeouts));
    }

    public boolean retry(int timeouts, boolean receivedWindow) {
        return !receivedWindow && timeouts <= retries;
    }
}
