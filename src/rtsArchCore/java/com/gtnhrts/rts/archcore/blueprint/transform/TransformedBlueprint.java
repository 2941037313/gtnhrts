package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Transformed blueprint result. sourceLocals maps transformed local -> original local.
 * A blocked transform has valid=false, empty cells and empty sourceLocals.
 */
public record TransformedBlueprint(Blueprint source, Transform transform, GridPos size,
        Map<GridPos, BlueprintCell> cells, Map<GridPos, GridPos> sourceLocals, BlueprintAnchor anchor,
        boolean valid, List<BlueprintIssue> issues) {
    public TransformedBlueprint {
        Objects.requireNonNull(source); Objects.requireNonNull(transform); Objects.requireNonNull(size);
        cells = Map.copyOf(Objects.requireNonNull(cells)); sourceLocals = Map.copyOf(Objects.requireNonNull(sourceLocals));
        Objects.requireNonNull(anchor); issues = List.copyOf(Objects.requireNonNull(issues));
        if (!valid && (!cells.isEmpty() || !sourceLocals.isEmpty())) throw new IllegalArgumentException("invalid transform cannot expose cells");
    }
    public Optional<GridPos> sourceLocalOf(GridPos transformedLocal) { return Optional.ofNullable(sourceLocals.get(transformedLocal)); }
    public Optional<GridPos> transformedLocalOf(GridPos sourceLocal) {
        for (Map.Entry<GridPos,GridPos> e : sourceLocals.entrySet()) if (e.getValue().equals(sourceLocal)) return Optional.of(e.getKey());
        return Optional.empty();
    }
}
