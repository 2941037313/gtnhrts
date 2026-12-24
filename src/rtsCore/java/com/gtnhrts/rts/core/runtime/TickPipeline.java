package com.gtnhrts.rts.core.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Ordered, failure-isolated tick listener pipeline.
 * Single-threaded by contract; reentrant dispatch and structural changes during dispatch are rejected.
 */
public final class TickPipeline {

    private final TickFailureHandler failureHandler;
    private final LinkedHashMap<String, TickListener> listeners = new LinkedHashMap<>();
    private boolean dispatching;

    public TickPipeline(TickFailureHandler failureHandler) {
        this.failureHandler = Objects.requireNonNull(failureHandler, "failureHandler");
    }

    public void add(TickListener listener) {
        Objects.requireNonNull(listener, "listener");
        if (dispatching) {
            throw new IllegalStateException("Cannot add a listener while TickPipeline is dispatching");
        }
        String name = Objects.requireNonNull(listener.name(), "listener.name");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Listener name must not be empty");
        }
        if (listeners.containsKey(name)) {
            throw new IllegalArgumentException("Duplicate tick listener name: " + name);
        }
        listeners.put(name, listener);
    }

    public boolean remove(String name) {
        Objects.requireNonNull(name, "name");
        if (dispatching) {
            throw new IllegalStateException("Cannot remove a listener while TickPipeline is dispatching");
        }
        return listeners.remove(name) != null;
    }

    public int dispatch(long tick) {
        if (dispatching) {
            throw new IllegalStateException("TickPipeline.dispatch is not reentrant");
        }
        dispatching = true;
        try {
            List<Map.Entry<String, TickListener>> snapshot = new ArrayList<>(listeners.entrySet());
            int failures = 0;
            for (Map.Entry<String, TickListener> entry : snapshot) {
                try {
                    entry.getValue().onTick(tick);
                } catch (Throwable failure) {
                    if (failure instanceof ThreadDeath) {
                        throw (ThreadDeath) failure;
                    }
                    failures++;
                    try {
                        failureHandler.onFailure(entry.getKey(), tick, failure);
                    } catch (Throwable ignored) {
                        // A failing reporter must not break isolation of later listeners.
                    }
                }
            }
            return failures;
        } finally {
            dispatching = false;
        }
    }

    public int size() {
        return listeners.size();
    }

    public List<String> names() {
        return List.copyOf(listeners.keySet());
    }
}
