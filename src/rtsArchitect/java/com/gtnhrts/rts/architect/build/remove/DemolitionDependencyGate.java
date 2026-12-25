package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.DemolitionOrder;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import com.gtnhrts.rts.archcore.safety.DependencyNode;
import com.gtnhrts.rts.archcore.safety.DependencyOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Consumes P086 DependencyPlanner output only; does not rescan structures or reorder unknown edges. */
public final class DemolitionDependencyGate {
    public record Check(boolean ok, String code, String reason, List<DemolitionTarget> ordered) { }
    private DemolitionDependencyGate() { }
    public static Check plan(DemolitionOrder order, DependencyOrder dependencyOrder) {
        Objects.requireNonNull(order);
        if (dependencyOrder == null || !dependencyOrder.valid() || dependencyOrder.code() != null && !dependencyOrder.code().isEmpty())
            return new Check(false, "RTS-BLD-032", "dependencyInvalid", List.of());
        Map<GridPos,DemolitionTarget> byPos = new LinkedHashMap<>(); for (DemolitionTarget t : order.targets()) byPos.put(t.pos(), t);
        List<DemolitionTarget> ordered = new ArrayList<>(); Set<GridPos> seen = new java.util.LinkedHashSet<>();
        for (DependencyNode node : dependencyOrder.nodes()) {
            DemolitionTarget t = byPos.get(node.cell());
            if (t != null && seen.add(node.cell())) ordered.add(t);
        }
        if (ordered.size() != byPos.size()) return new Check(false, "RTS-BLD-032", "dependencyIncomplete", List.of());
        return new Check(true, "", "", List.copyOf(ordered));
    }
    /** The next target must be the first still-present target in P086 demolition order; controller never passes early. */
    public static boolean isNext(DemolitionOrder order, DependencyOrder dependencyOrder, DemolitionTarget target, Set<GridPos> alreadyHandled) {
        Check c = plan(order, dependencyOrder); if (!c.ok() || target == null || alreadyHandled == null) return false;
        for (DemolitionTarget t : c.ordered()) if (!alreadyHandled.contains(t.pos())) return t.pos().equals(target.pos());
        return false;
    }
}
