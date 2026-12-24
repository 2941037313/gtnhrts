package com.gtnhrts.rts.api.wire;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable routed path: ordered 6-adjacent axis cells, connection counts per cell, required
 * blocks/wire ids per cell, load verification state per cell and total material cost. Collections
 * are immutable copies; connection counts and material amounts are non-negative. Different wires
 * never share a cell unless an explicit junction is allowed, and crossing is not connection.
 */
public record WireRoute(
        List<GridPos> path,
        Map<GridPos, Integer> connections,
        Map<GridPos, String> requiredBlocks,
        Map<GridPos, LoadState> loadStates,
        Map<ItemKey, Integer> materialCost) {

    public WireRoute {
        path = List.copyOf(Objects.requireNonNull(path, "path"));
        connections = Map.copyOf(Objects.requireNonNull(connections, "connections"));
        requiredBlocks = Map.copyOf(Objects.requireNonNull(requiredBlocks, "requiredBlocks"));
        loadStates = Map.copyOf(Objects.requireNonNull(loadStates, "loadStates"));
        materialCost = Map.copyOf(Objects.requireNonNull(materialCost, "materialCost"));
        for (Map.Entry<GridPos, Integer> entry : connections.entrySet()) {
            if (entry.getValue() < 0) {
                throw new IllegalArgumentException("connection counts must be >= 0");
            }
        }
        for (Map.Entry<ItemKey, Integer> entry : materialCost.entrySet()) {
            if (entry.getValue() < 0) {
                throw new IllegalArgumentException("material amounts must be >= 0");
            }
        }
    }
}
