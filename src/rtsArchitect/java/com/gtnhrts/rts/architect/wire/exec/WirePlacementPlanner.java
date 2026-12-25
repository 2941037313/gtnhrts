package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireConnections;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRule;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRules;
import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WirePiece;
import com.gtnhrts.rts.archcore.wire.model.WireRuleIssue;
import com.gtnhrts.rts.archcore.wire.model.WireSiteClass;
import com.gtnhrts.rts.archcore.wire.model.WireSiteRules;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WireRoute;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Pure P096/P097-informed ordering: no routing decisions, no world writes, no clock/random. */
public final class WirePlacementPlanner {
    public record PlanResult(WirePlacementPlan plan, List<WireRuleIssue> issues) {
        public PlanResult {
            plan = Objects.requireNonNull(plan, "plan");
            issues = List.copyOf(issues);
        }
        public boolean ok() { return issues.isEmpty(); }
    }
    private WirePlacementPlanner() { }

    public static PlanResult plan(WiringSpec spec, WireRoute route, WireTypeCatalog catalog,
            WireObservedView observed) {
        List<WirePlacementStep> steps = new ArrayList<>();
        List<GridPos> reused = new ArrayList<>();
        List<GridPos> matched = new ArrayList<>();
        if (spec == null || route == null || catalog == null || observed == null) {
            return invalid(null, "plan-input");
        }
        Optional<WireTypeSpec> foundType = catalog.find(spec.family(), spec.cableId());
        if (foundType.isEmpty()) return invalid(null, "unsupported-model", WireRuleIssue.WIRE_UNSUPPORTED);
        WireTypeSpec type = foundType.get();
        WireFamilyRule family = WireFamilyRules.rule(spec.family());
        List<GridPos> path = route.path();
        if (path.size() < 2) return invalid(path.isEmpty() ? null : path.get(0), "route-empty");
        Map<GridPos, Face> endpointSides = new LinkedHashMap<>();
        for (WireEndpoint endpoint : spec.endpoints()) endpointSides.put(endpoint.pos(), endpoint.side());
        Set<GridPos> processed = new LinkedHashSet<>();
        Set<GridPos> plannedNew = new LinkedHashSet<>();
        for (int index = 0; index < path.size(); index++) {
            GridPos pos = path.get(index);
            if (pos == null || !observed.loaded(pos)) return invalid(pos, "unloaded");
            if (!processed.add(pos)) continue;
            int base = 0;
            if (index > 0) base |= WireConnections.bit(WireConnections.direction(pos, path.get(index - 1)));
            if (index + 1 < path.size()) base |= WireConnections.bit(WireConnections.direction(pos, path.get(index + 1)));
            Face side = endpointSides.get(pos);
            if (side != null) base |= WireConnections.bit(side);
            WireSiteClass site = WireSiteRules.classify(observed, pos, type);
            Optional<WireObservedCell> existing = observed.wireAt(pos);
            if (site == WireSiteClass.SAME_WIRE || site == WireSiteClass.OTHER_WIRE) {
                if (site == WireSiteClass.OTHER_WIRE || existing.isEmpty()) {
                    return invalid(pos, "other-wire-cross", WireRuleIssue.WIRE_CROSS_NOT_CONNECTED);
                }
                WireObservedCell cell = existing.get();
                boolean covers = (cell.connectionMask() & base) == base
                        && Integer.bitCount(cell.connectionMask()) <= type.maxConnections();
                if (covers) {
                    matched.add(pos);
                    steps.add(WirePlacementStep.skipped(pos, pos, Face.DOWN, type.blockId(), type.itemKey(),
                            false, true, cell.connectionMask()));
                } else if (spec.reuseExisting()) {
                    reused.add(pos);
                    steps.add(WirePlacementStep.skipped(pos, pos, Face.DOWN, type.blockId(), type.itemKey(),
                            true, false, cell.connectionMask() | base));
                } else {
                    return invalid(pos, "occupied");
                }
                continue;
            }
            if (site == WireSiteClass.UNLOADED) return invalid(pos, "unloaded");
            if (site == WireSiteClass.AVOID) return invalid(pos, "avoided-site");
            if (site == WireSiteClass.MACHINE) return invalid(pos, "machine-site");
            if (!WireSiteRules.mayPlaceNew(site)) return invalid(pos, "site-not-free-or-replaceable");
            GridPos support = null;
            Face face = null;
            if (side != null && index == 0) {
                GridPos port = WireConnections.neighbor(pos, side);
                if (!observed.loaded(port)) return invalid(pos, "endpoint-port-unloaded");
                support = port;
                face = WireConnections.opposite(side);
            } else if (index > 0 && processed.contains(path.get(index - 1))) {
                support = path.get(index - 1);
                face = WireConnections.direction(support, pos);
            }
            if (support == null) {
                List<GridPos> candidates = new ArrayList<>();
                for (GridPos prior : processed) if (adjacent(prior, pos)) candidates.add(prior);
                candidates.sort((a, b) -> {
                    int c = Integer.compare(a.x(), b.x());
                    if (c != 0) return c;
                    c = Integer.compare(a.y(), b.y());
                    if (c != 0) return c;
                    c = Integer.compare(a.z(), b.z());
                    if (c != 0) return c;
                    return b.x() == 0 ? 0 : 0;
                });
                if (!candidates.isEmpty()) {
                    support = candidates.get(0);
                    face = WireConnections.direction(support, pos);
                }
            }
            if (support == null || face == null) return invalid(pos, "no-support");
            String piece = type.blockId();
            ItemKey item = type.itemKey();
            if (side != null && type.endpointPiece().isPresent()) {
                WirePiece p = type.endpointPiece().get();
                piece = p.blockId(); item = p.itemKey();
            } else if (Integer.bitCount(base) > 2 && type.junctionPiece().isPresent()) {
                WirePiece p = type.junctionPiece().get();
                piece = p.blockId(); item = p.itemKey();
            } else if (family.cornerRequiresMirror() && WireConnections.isCorner(base)
                    && type.cornerPiece().isPresent()) {
                WirePiece p = type.cornerPiece().get();
                piece = p.blockId(); item = p.itemKey();
            }
            String expectedState = "wire-mask:" + base;
            LinkedHashMap<String, String> args = new LinkedHashMap<>();
            args.put("dim", Integer.toString(spec.dimension()));
            args.put("x", Integer.toString(support.x()));
            args.put("y", Integer.toString(support.y()));
            args.put("z", Integer.toString(support.z()));
            args.put("face", face.name());
            args.put("itemToken", item.canonical());
            args.put("expectedBlockId", piece);
            args.put("expectedStateKey", expectedState);
            args.put("sneak", "false");
            steps.add(new WirePlacementStep(pos, support, face, piece, item, false, false, base, args));
            plannedNew.add(pos);
        }
        return new PlanResult(new WirePlacementPlan(steps, reused, matched), List.of());
    }

    private static boolean adjacent(GridPos a, GridPos b) {
        return Math.abs(a.x() - b.x()) + Math.abs(a.y() - b.y()) + Math.abs(a.z() - b.z()) == 1;
    }

    private static PlanResult invalid(GridPos pos, String detail) {
        return invalid(pos, detail, WireRuleIssue.WIRE_NO_ROUTE);
    }
    private static PlanResult invalid(GridPos pos, String detail, String code) {
        return new PlanResult(new WirePlacementPlan(List.of(), List.of(), List.of()),
                List.of(new WireRuleIssue(code, pos, detail)));
    }
}
