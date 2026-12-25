package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WireResult;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireConnections;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRule;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRules;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WireReuseDecision;
import com.gtnhrts.rts.archcore.wire.model.WireSiteClass;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;

/** Deterministic bounded orthogonal A* with P096 admission, reuse, via points and multi-leg trees. */
public final class WireRoutingPlanner {
    private final WireCostModel cost;
    private final WireTypeCatalog catalog;
    private final WireReusePlanner reuse = null;

    public WireRoutingPlanner() {
        this(WireCostModel.standard(), WireTypeCatalog.EMPTY);
    }

    public WireRoutingPlanner(WireCostModel cost, WireTypeCatalog catalog) {
        this.cost = Objects.requireNonNull(cost, "cost");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    public WireResult route(WiringSpec spec, BuildWorldView view, CancelToken cancel) {
        return route(spec, WireWaypoints.empty(), WireRouterView.of(view), cancel);
    }

    public WireResult route(WiringSpec spec, WireObservedView view, CancelToken cancel) {
        return route(spec, WireWaypoints.empty(), WireRouterView.of(view), cancel);
    }

    public WireResult route(WiringSpec spec, WireWaypoints via, WireObservedView view, CancelToken cancel) {
        return route(spec, via, WireRouterView.of(view), cancel);
    }

    public WireResult route(WiringSpec spec, WireWaypoints via, WireRouterView view, CancelToken cancel) {
        CancelToken token = cancel == null ? CancelToken.none() : cancel;
        if (spec == null || view == null || via == null) {
            return new WireFailure(WireFailure.CODE_NO_ROUTE, null, "invalid-request").result();
        }
        if (token.isCancelled()) {
            throw new CancellationException();
        }
        var endpointCheck = com.gtnhrts.rts.archcore.wire.model.WireEndpointValidator.check(spec, catalog);
        if (!endpointCheck.valid()) {
            return WireFailure.fromIssue(endpointCheck.primary()).result();
        }
        var guard = WireConstraintGuard.violation(spec);
        if (guard.isPresent()) {
            return guard.get().result();
        }
        var viaCheck = via.validate(spec);
        if (viaCheck.isPresent()) {
            return viaCheck.get().result();
        }
        if (spec.endpoints().size() > 2) {
            var branch = WireBranchPlanner.eligibility(spec);
            if (branch.isPresent()) {
                return branch.get().result();
            }
        }
        WireTypeSpec type = catalog.find(spec.family(), spec.cableId()).orElseThrow();
        WireFamilyRule family = WireFamilyRules.rule(spec.family());
        WireRouterBudget budget = WireRouterBudget.effective(spec.constraints());
        long startRevision = view.revision();
        Map<GridPos, Face> endpointSides = new LinkedHashMap<>();
        Set<GridPos> endpoints = new HashSet<>();
        Set<GridPos> ports = new HashSet<>();
        for (WireEndpoint endpoint : spec.endpoints()) {
            endpointSides.put(endpoint.pos(), endpoint.side());
            endpoints.add(endpoint.pos());
            ports.add(WireConnections.neighbor(endpoint.pos(), endpoint.side()));
        }
        Set<GridPos> viaSet = new HashSet<>(via.points());
        List<GridPos> routePoints = new ArrayList<>();
        routePoints.add(spec.endpoints().get(0).pos());
        routePoints.addAll(via.points());
        if (spec.endpoints().size() == 2) {
            routePoints.add(spec.endpoints().get(1).pos());
        } else {
            for (int index = 1; index < spec.endpoints().size(); index++) {
                routePoints.add(spec.endpoints().get(index).pos());
            }
        }
        List<GridPos> fullPath = new ArrayList<>();
        Set<GridPos> history = new HashSet<>();
        Face previousIncoming = null;
        long totalCost = 0L;
        int totalBends = 0;
        for (int legIndex = 0; legIndex + 1 < routePoints.size(); legIndex++) {
            GridPos start = routePoints.get(legIndex);
            GridPos goal = routePoints.get(legIndex + 1);
            Face initialIncoming = legIndex == 0 ? null : previousIncoming;
            int initialBends = totalBends;
            long initialCost = totalCost;
            int initialSteps = fullPath.isEmpty() ? 1 : fullPath.size();
            LegResult leg = search(spec, type, family, view, budget, token, start, goal, initialIncoming,
                    initialBends, initialCost, initialSteps, endpointSides, endpoints, ports, viaSet,
                    history, startRevision);
            if (leg.failure != null) {
                return leg.failure.result();
            }
            WireLeg routed = leg.leg;
            if (fullPath.isEmpty()) {
                fullPath.addAll(routed.path());
            } else {
                fullPath.addAll(routed.path().subList(1, routed.path().size()));
            }
            history.addAll(routed.path());
            totalBends = routed.bends();
            totalCost = routed.cost();
            previousIncoming = WireConnections.direction(routed.path().get(routed.path().size() - 2), goal);
            totalBends = routed.bends();
        }
        if (token.isCancelled()) {
            throw new CancellationException();
        }
        if (view.revision() != startRevision) {
            return new WireFailure(WireFailure.CODE_NO_ROUTE, spec.endpoints().get(0).pos(), "world-changed").result();
        }
        return WireRouteAssembler.assemble(spec, fullPath, catalog, view);
    }

    private LegResult search(WiringSpec spec, WireTypeSpec type, WireFamilyRule family, WireRouterView view,
            WireRouterBudget budget, CancelToken cancel, GridPos start, GridPos goal, Face initialIncoming,
            int initialBends, long initialCost, int initialSteps, Map<GridPos, Face> endpointSides,
            Set<GridPos> endpoints, Set<GridPos> ports, Set<GridPos> viaSet, Set<GridPos> history,
            long expectedRevision) {
        TreeMap<GridPos, WireFailure> blockers = new TreeMap<>(Comparator.comparingInt(GridPos::x)
                .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z));
        WireSearchQueue queue = new WireSearchQueue(goal, cost);
        Map<StateKey, WireSearchState> best = new HashMap<>();
        Map<StateKey, StateKey> parent = new HashMap<>();
        StateKey startKey = new StateKey(start, initialIncoming, initialBends);
        WireSearchState startState = new WireSearchState(start, initialIncoming, initialBends, initialCost, initialSteps);
        int startBits = WireConnections.bit(WireConnections.opposite(initialIncoming == null ? Face.DOWN : initialIncoming));
        if (initialIncoming == null) {
            Face side = endpointSides.get(start);
            startBits = side == null ? 0 : WireConnections.bit(side);
        }
        CellCheck startCheck = checkCell(spec, type, family, view, start, startBits, endpointSides.containsKey(start),
                endpoints, ports, viaSet, expectedRevision);
        if (startCheck.failure != null) {
            return LegResult.failed(startCheck.failure);
        }
        best.put(startKey, startState);
        parent.put(startKey, null);
        queue.offer(startState);
        int expanded = 0;
        boolean sawMaxLength = false;
        boolean sawMaxBends = false;
        while (!queue.isEmpty()) {
            if ((expanded & 63) == 0) {
                if (cancel.isCancelled()) {
                    throw new CancellationException();
                }
                if (view.revision() != expectedRevision) {
                    return LegResult.failed(new WireFailure(WireFailure.CODE_NO_ROUTE,
                            spec.endpoints().get(0).pos(), "world-changed"));
                }
            }
            if (expanded >= budget.maxNodes()) {
                return LegResult.failed(new WireFailure(WireFailure.CODE_NO_ROUTE, goal, "max-nodes"));
            }
            WireSearchState state = queue.poll();
            StateKey key = new StateKey(state.pos(), state.incoming(), state.bends());
            if (!state.equals(best.get(key))) {
                continue;
            }
            expanded++;
            if (state.pos().equals(goal)) {
                List<GridPos> path = new ArrayList<>();
                StateKey cursor = key;
                while (cursor != null) {
                    path.add(cursor.pos);
                    cursor = parent.get(cursor);
                }
                java.util.Collections.reverse(path);
                return LegResult.ok(new WireLeg(start, goal, path, state.bends(), state.cost()));
            }
            for (Face move : Face.values()) {
                GridPos delta = WireConnections.delta(move);
                long nx = (long) state.pos().x() + delta.x();
                long ny = (long) state.pos().y() + delta.y();
                long nz = (long) state.pos().z() + delta.z();
                if (nx < Integer.MIN_VALUE || nx > Integer.MAX_VALUE || ny < Integer.MIN_VALUE
                        || ny > Integer.MAX_VALUE || nz < Integer.MIN_VALUE || nz > Integer.MAX_VALUE) {
                    continue;
                }
                GridPos next = new GridPos((int) nx, (int) ny, (int) nz);
                if (history.contains(next) && !next.equals(goal)) {
                    continue;
                }
                if (state.pos().equals(start) && endpointSides.get(start) == move) {
                    continue;
                }
                if (next.equals(goal) && endpointSides.containsKey(goal)
                        && WireConnections.direction(goal, state.pos()) == endpointSides.get(goal)) {
                    continue;
                }
                int newBends = state.bends() + (state.incoming() != null && state.incoming() != move ? 1 : 0);
                if (newBends > budget.maxBends()) {
                    sawMaxBends = true;
                    continue;
                }
                int newSteps = state.steps() + 1;
                if (newSteps > budget.maxLength()) {
                    sawMaxLength = true;
                    continue;
                }
                int pathBits = WireConnections.bit(WireConnections.opposite(move));
                Face sideAtNext = endpointSides.get(next);
                if (sideAtNext != null) {
                    pathBits |= WireConnections.bit(sideAtNext);
                }
                CellCheck check = checkCell(spec, type, family, view, next, pathBits, sideAtNext != null,
                        endpoints, ports, viaSet, expectedRevision);
                if (check.failure != null) {
                    blockers.putIfAbsent(next, check.failure);
                    continue;
                }
                long newCost = state.cost() + cost.step(check.reused);
                if (newBends > state.bends() && state.incoming() != null) {
                    newCost += cost.bend();
                }
                if (check.crossing) {
                    newCost += cost.junction() + cost.crossJunction();
                } else if (check.junction) {
                    newCost += cost.junction();
                }
                StateKey nextKey = new StateKey(next, move, newBends);
                WireSearchState nextState = new WireSearchState(next, move, newBends, newCost, newSteps);
                WireSearchState old = best.get(nextKey);
                if (old != null && (old.cost() < newCost || old.cost() == newCost && old.steps() <= newSteps)) {
                    continue;
                }
                best.put(nextKey, nextState);
                parent.put(nextKey, key);
                queue.offer(nextState);
            }
        }
        if (!blockers.isEmpty()) {
            WireFailure topology = blockers.values().stream()
                    .filter(f -> f.code().equals(WireFailure.CODE_UNSUPPORTED)).findFirst().orElse(null);
            if (topology != null) {
                return LegResult.failed(topology);
            }
            WireFailure cross = blockers.values().stream()
                    .filter(f -> f.code().equals(WireFailure.CODE_CROSS)).findFirst().orElse(null);
            if (cross != null) {
                return LegResult.failed(cross);
            }
            WireFailure endpoint = blockers.values().stream()
                    .filter(f -> f.code().equals(WireFailure.CODE_ENDPOINT)).findFirst().orElse(null);
            if (endpoint != null) {
                return LegResult.failed(endpoint);
            }
            return LegResult.failed(blockers.firstEntry().getValue());
        }
        if (sawMaxBends) {
            return LegResult.failed(new WireFailure(WireFailure.CODE_NO_ROUTE, goal, "max-bends"));
        }
        if (sawMaxLength) {
            return LegResult.failed(new WireFailure(WireFailure.CODE_NO_ROUTE, goal, "max-length"));
        }
        return LegResult.failed(new WireFailure(WireFailure.CODE_NO_ROUTE, goal, "no-route"));
    }

    private CellCheck checkCell(WiringSpec spec, WireTypeSpec type, WireFamilyRule family, WireRouterView view,
            GridPos pos, int pathBits, boolean endpoint, Set<GridPos> endpoints, Set<GridPos> ports,
            Set<GridPos> viaSet, long expectedRevision) {
        if (endpoints.contains(pos) && !endpoint) {
            return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "occupied"));
        }
        if (ports.contains(pos) || spec.constraints().avoid().contains(pos)) {
            return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "avoided"));
        }
        if (!view.loaded(pos)) {
            return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "unloaded"));
        }
        WireSiteClass site = view.site(pos, spec, type);
        switch (site) {
            case FREE, REPLACEABLE -> {
                if (minimumSeparationViolated(spec, view, pos, endpoint, viaSet)) {
                    return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "min-separation"));
                }
                return CellCheck.ok(false, false, false);
            }
            case SAME_WIRE -> {
                WireReuseDecision decision = WireReusePlanner.decide(view, spec, type, pos, pathBits, endpoint,
                        false, expectedRevision);
                if (decision == WireReuseDecision.REUSE) {
                    return CellCheck.ok(true, false, false);
                }
                if (decision == WireReuseDecision.CROSS_NOT_CONNECTED) {
                    return CellCheck.blocked(new WireFailure(WireFailure.CODE_CROSS, pos, "cable-mismatch"));
                }
                if (decision == WireReuseDecision.STALE) {
                    return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "unloaded"));
                }
                return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "occupied"));
            }
            case OTHER_WIRE -> {
                if (!family.supportsJunction()) {
                    return CellCheck.blocked(new WireFailure(WireFailure.CODE_UNSUPPORTED, pos, "junction-unsupported"));
                }
                if (!spec.junctionAllowed()) {
                    return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "junction-required"));
                }
                if (type.junctionPiece().isEmpty()) {
                    return CellCheck.blocked(new WireFailure(WireFailure.CODE_UNSUPPORTED, pos, "junction-piece-missing"));
                }
                if (minimumSeparationViolated(spec, view, pos, endpoint, viaSet)) {
                    return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "min-separation"));
                }
                return CellCheck.ok(false, false, true);
            }
            case MACHINE -> {
                return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "machine"));
            }
            case AVOID -> {
                return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "avoided"));
            }
            case UNLOADED -> {
                return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "unloaded"));
            }
            default -> {
                return CellCheck.blocked(new WireFailure(WireFailure.CODE_NO_ROUTE, pos, "unknown-site"));
            }
        }
    }

    private boolean minimumSeparationViolated(WiringSpec spec, WireRouterView view, GridPos pos, boolean endpoint,
            Set<GridPos> viaSet) {
        int separation = spec.constraints().minSeparation();
        if (separation <= 1 || endpoint || viaSet.contains(pos)) {
            return false;
        }
        for (int dx = -(separation - 1); dx <= separation - 1; dx++) {
            for (int dy = -(separation - 1); dy <= separation - 1; dy++) {
                int remaining = separation - 1 - Math.abs(dx) - Math.abs(dy);
                if (remaining < 0) {
                    continue;
                }
                for (int dz = -remaining; dz <= remaining; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    long nx = (long) pos.x() + dx;
                    long ny = (long) pos.y() + dy;
                    long nz = (long) pos.z() + dz;
                    if (nx < Integer.MIN_VALUE || nx > Integer.MAX_VALUE || ny < Integer.MIN_VALUE
                            || ny > Integer.MAX_VALUE || nz < Integer.MIN_VALUE || nz > Integer.MAX_VALUE) {
                        continue;
                    }
                    GridPos other = new GridPos((int) nx, (int) ny, (int) nz);
                    String cable = view.cableIdAt(other);
                    if (cable != null && !cable.isBlank() && !cable.equals(spec.cableId())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void record(TreeMap<GridPos, WireFailure> blockers, GridPos pos, String code, String detail) {
        blockers.putIfAbsent(pos, new WireFailure(code, pos, detail));
    }

    private static final class CellCheck {
        final WireFailure failure;
        final boolean reused;
        final boolean junction;
        final boolean crossing;

        private CellCheck(WireFailure failure, boolean reused, boolean junction, boolean crossing) {
            this.failure = failure;
            this.reused = reused;
            this.junction = junction;
            this.crossing = crossing;
        }

        static CellCheck ok(boolean reused, boolean junction, boolean crossing) {
            return new CellCheck(null, reused, junction, crossing);
        }

        static CellCheck blocked(WireFailure failure) {
            return new CellCheck(failure, false, false, false);
        }
    }

    private static final class LegResult {
        final WireLeg leg;
        final WireFailure failure;

        private LegResult(WireLeg leg, WireFailure failure) {
            this.leg = leg;
            this.failure = failure;
        }

        static LegResult ok(WireLeg leg) {
            return new LegResult(leg, null);
        }

        static LegResult failed(WireFailure failure) {
            return new LegResult(null, failure);
        }
    }

    private record StateKey(GridPos pos, Face incoming, int bends) {
    }
}
