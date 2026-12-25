package com.gtnhrts.rts.api.plan;

import java.util.List;
import java.util.Objects;

/** C05 Tinkers tool job projection. */
public record ToolJob(String toolId, ToolOperation operation, List<String> partKeys, String stationRef,
        ToolJobState state, List<Receipt> receipts) {
    public ToolJob {
        requireText(toolId, "toolId");
        Objects.requireNonNull(operation, "operation");
        partKeys = List.copyOf(Objects.requireNonNull(partKeys, "partKeys"));
        requireText(stationRef, "stationRef");
        Objects.requireNonNull(state, "state");
        receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
