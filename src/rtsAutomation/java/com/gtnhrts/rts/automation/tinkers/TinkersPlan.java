package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.plan.ToolOperation;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable result of pure Tinkers planning: status, ordered steps, needs and explicit gaps. */
public record TinkersPlan(
        Status status,
        ToolOperation operation,
        String targetToolId,
        List<TinkersStep> steps,
        Map<ItemKey, Integer> neededItems,
        Map<FluidKey, Integer> neededFluids,
        List<Gap> missing,
        String reasonKey,
        long revision) {

    public enum Status {
        READY, NEEDS_SELECTION, NEEDS_CONFIRMATION, UNCHANGED, UNAVAILABLE, UNSAFE_TOOL,
        MISSING_MATERIALS, MISSING_STATION, BLOCKED
    }

    /** Explicit gap: kind is one of ITEM/FLUID/STATION/RECIPE; key is a canonical id or enum name. */
    public record Gap(String kind, String key, long amount, String reasonKey) {
        public Gap {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(reasonKey, "reasonKey");
            if (!List.of("ITEM", "FLUID", "STATION", "RECIPE", "TOOL").contains(kind)) {
                throw new IllegalArgumentException("unknown gap kind");
            }
            if (amount <= 0) throw new IllegalArgumentException("gap amount must be positive");
            if (!reasonKey.startsWith("rts.automation.tinkers.")) throw new IllegalArgumentException("gap reason key");
        }
    }

    public TinkersPlan {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(operation, "operation");
        targetToolId = targetToolId == null ? "" : targetToolId;
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        neededItems = copyItems(neededItems);
        neededFluids = copyFluids(neededFluids);
        missing = List.copyOf(Objects.requireNonNull(missing, "missing"));
        Objects.requireNonNull(reasonKey, "reasonKey");
        if (!reasonKey.startsWith("rts.automation.tinkers.")) throw new IllegalArgumentException("reasonKey must be an rts.tinkers key");
        if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
    }

    public boolean ready() {
        return status == Status.READY;
    }

    private static Map<ItemKey, Integer> copyItems(Map<ItemKey, Integer> source) {
        Map<ItemKey, Integer> copy = new LinkedHashMap<>(Objects.requireNonNull(source, "neededItems"));
        return Collections.unmodifiableMap(copy);
    }

    private static Map<FluidKey, Integer> copyFluids(Map<FluidKey, Integer> source) {
        Map<FluidKey, Integer> copy = new LinkedHashMap<>(Objects.requireNonNull(source, "neededFluids"));
        return Collections.unmodifiableMap(copy);
    }
}
