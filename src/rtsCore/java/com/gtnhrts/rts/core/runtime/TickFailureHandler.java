package com.gtnhrts.rts.core.runtime;

/** Receives isolated listener failures from {@link TickPipeline}. */
public interface TickFailureHandler {

    void onFailure(String listenerName, long tick, Throwable failure);
}
