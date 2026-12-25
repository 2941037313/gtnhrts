package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Map;
import java.util.Objects;

/** C05 external IO binding with immutable baseline delta source. */
public record ExternalIoBinding(String bindingId, String lineId, IoRole role, GridPos portPos,
        Map<String, Integer> baseline, long observedAt) {
    public ExternalIoBinding {
        requireText(bindingId, "bindingId");
        requireText(lineId, "lineId");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(portPos, "portPos");
        Map<String, Integer> copy = Map.copyOf(Objects.requireNonNull(baseline, "baseline"));
        for (Map.Entry<String, Integer> entry : copy.entrySet()) {
            if (entry.getKey().isBlank() || entry.getValue() < 0) {
                throw new IllegalArgumentException("baseline keys must be non-blank and amounts >= 0");
            }
        }
        baseline = copy;
        if (observedAt < 0) {
            throw new IllegalArgumentException("observedAt must be >= 0");
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
