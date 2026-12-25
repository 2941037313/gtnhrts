package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.LoadState;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable execution receipt: explicit confirmed placement/readback sets and conservative load flags. */
public record WireExecReceipt(
        String wiringId, TaskId taskId, int dimension, String routeHash, List<GridPos> placedCells,
        List<GridPos> reusedCells, List<GridPos> alreadyMatchedCells, List<GridPos> verifiedCells,
        Map<GridPos, LoadState> loadStates, Map<ItemKey, Integer> materialsUsed,
        Map<ItemKey, Integer> leftover, String failureCode, GridPos failureAt, String detail,
        boolean loadVerified, WireExecEvidence evidence, long observedAtTick, long worldRevision) {
    public WireExecReceipt {
        if (wiringId == null || wiringId.isBlank() || dimension < 0 || routeHash == null
                || observedAtTick < 0 || worldRevision < 0) throw new IllegalArgumentException("receipt header");
        Objects.requireNonNull(taskId, "taskId");
        placedCells = List.copyOf(Objects.requireNonNull(placedCells, "placedCells"));
        reusedCells = List.copyOf(Objects.requireNonNull(reusedCells, "reusedCells"));
        alreadyMatchedCells = List.copyOf(Objects.requireNonNull(alreadyMatchedCells, "alreadyMatchedCells"));
        verifiedCells = List.copyOf(Objects.requireNonNull(verifiedCells, "verifiedCells"));
        loadStates = Map.copyOf(Objects.requireNonNull(loadStates, "loadStates"));
        materialsUsed = amounts(materialsUsed, "materialsUsed");
        leftover = amounts(leftover, "leftover");
        Objects.requireNonNull(evidence, "evidence");
        if (loadVerified) {
            if (loadStates.isEmpty()) throw new IllegalArgumentException("loadVerified requires non-empty explicit states");
            for (LoadState state : loadStates.values()) {
                if (state != LoadState.VERIFIED) {
                    throw new IllegalArgumentException("loadVerified requires every cell VERIFIED");
                }
            }
        }
        if (failureCode != null && failureCode.isBlank()) throw new IllegalArgumentException("failureCode");
    }
    private static Map<ItemKey, Integer> amounts(Map<ItemKey, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<ItemKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> entry : source.entrySet()) {
            ItemKey key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer amount = Objects.requireNonNull(entry.getValue(), name + " amount");
            if (amount < 0 || amount == 0) throw new IllegalArgumentException(name + " amount must be positive");
            copy.put(key, amount);
        }
        return java.util.Collections.unmodifiableMap(copy);
    }
}
