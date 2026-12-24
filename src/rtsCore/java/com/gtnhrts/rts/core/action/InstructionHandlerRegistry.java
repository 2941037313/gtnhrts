package com.gtnhrts.rts.core.action;

import com.gtnhrts.rts.api.core.InstructionHandler;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Startup-time registry of instruction handlers, unique by non-empty kind; first registration wins. */
public final class InstructionHandlerRegistry {

    private final Map<String, InstructionHandler> handlers = new LinkedHashMap<>();

    public void register(InstructionHandler handler) {
        Objects.requireNonNull(handler, "handler");
        String kind = handler.kind();
        if (kind == null || kind.isEmpty()) {
            throw new IllegalArgumentException("handler kind must not be empty");
        }
        if (handlers.containsKey(kind)) {
            throw new IllegalArgumentException("duplicate instruction handler kind: " + kind);
        }
        handlers.put(kind, handler);
    }

    public Optional<InstructionHandler> find(String kind) {
        if (kind == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(handlers.get(kind));
    }

    public Set<String> kinds() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(handlers.keySet()));
    }

    public int size() {
        return handlers.size();
    }
}
