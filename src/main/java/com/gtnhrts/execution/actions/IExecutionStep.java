package com.gtnhrts.execution.actions;

import net.minecraft.client.Minecraft;

/**
 * Tick-driven client execution action (walking, opening a machine, inserting items, waiting, crafting).
 */
public interface IExecutionStep {
    enum Status {
        RUNNING,
        DONE,
        FAILED
    }

    Status tick(Minecraft mc);

    String getStatusText();

    default String getFailureReason() {
        return "";
    }

    default void cancel(Minecraft mc) {}
}
