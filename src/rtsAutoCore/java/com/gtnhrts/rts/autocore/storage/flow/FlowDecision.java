package com.gtnhrts.rts.autocore.storage.flow;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Pure next-batch MOVE or terminal DONE decision; it never reserves, clicks or writes state. */
public record FlowDecision(Kind kind, StorageId from, StorageId to, ResourceKey item, long amount,
        FlowConstraints constraints, FlowTerminal terminal, String errorCode, Map<String, String> evidence) {
    public enum Kind { MOVE, DONE }

    public FlowDecision {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(constraints, "constraints");
        Objects.requireNonNull(errorCode, "errorCode");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        Objects.requireNonNull(evidence, "evidence");
        for (Map.Entry<String, String> entry : evidence.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "evidence key"),
                    Objects.requireNonNull(entry.getValue(), "evidence value"));
        }
        evidence = Collections.unmodifiableMap(copy);
        if (kind == Kind.MOVE) {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(item, "item");
            if (amount <= 0 || terminal != null || !errorCode.isEmpty()) {
                throw new IllegalArgumentException("MOVE requires positive amount and no terminal/error");
            }
        } else {
            if (terminal == null) {
                throw new IllegalArgumentException("DONE requires terminal");
            }
            if (amount != 0 || item != null || from != null || to != null) {
                throw new IllegalArgumentException("DONE must not carry move fields");
            }
        }
    }
}
