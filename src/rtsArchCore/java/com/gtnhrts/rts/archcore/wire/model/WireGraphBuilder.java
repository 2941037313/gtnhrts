package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WiringSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Pure expected-graph builder; returns no partial graph when any rule fails. */
public final class WireGraphBuilder {

    private static final Comparator<GridPos> POS = Comparator.comparingInt(GridPos::x)
            .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);

    private WireGraphBuilder() {
    }

    public record Result(Optional<WireGraph> graph, List<WireRuleIssue> issues, List<WireJunction> junctions) {
        public Result {
            Objects.requireNonNull(graph, "graph");
            Objects.requireNonNull(issues, "issues");
            Objects.requireNonNull(junctions, "junctions");
            WireRuleCheck check = issues.isEmpty() ? WireRuleCheck.ok() : WireRuleCheck.failed(issues);
            issues = check.issues();
            junctions = List.copyOf(junctions);
            if (graph.isPresent() != issues.isEmpty()) {
                throw new IllegalArgumentException("graph present exactly when no issues exist");
            }
        }

        public boolean valid() {
            return graph.isPresent();
        }
    }

    private static final class State {
        final GridPos pos;
        final int index;
        final boolean endpoint;
        final int baseBits;
        final WireObservedCell existing;
        final int existingMask;
        boolean reused;
        boolean junction;
        boolean existingJunction;
        boolean otherWire;
        String externalNetwork;
        int mask;

        State(GridPos pos, int index, boolean endpoint, int baseBits, WireObservedCell existing) {
            this.pos = pos;
            this.index = index;
            this.endpoint = endpoint;
            this.baseBits = baseBits;
            this.existing = existing;
            this.existingMask = existing == null ? 0 : existing.connectionMask();
            this.mask = baseBits;
        }
    }

    public static Result build(WiringSpec spec, List<GridPos> path, WireTypeCatalog catalog,
            WireObservedView observed) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(catalog, "catalog");
        WireRuleCheck check = WireEndpointValidator.checkPath(spec, catalog, path);
        if (!check.valid()) {
            return new Result(Optional.empty(), check.issues(), List.of());
        }
        WireTypeSpec type = catalog.find(spec.family(), spec.cableId()).orElseThrow();
        WireFamilyRule family = WireFamilyRules.rule(spec.family());
        List<WireRuleIssue> issues = new ArrayList<>();
        List<State> states = new ArrayList<>();
        Map<GridPos, Face> endpointSides = new LinkedHashMap<>();
        for (WireEndpoint endpoint : spec.endpoints()) {
            endpointSides.put(endpoint.pos(), endpoint.side());
        }
        for (int index = 0; index < path.size(); index++) {
            GridPos pos = path.get(index);
            int baseBits = 0;
            if (index > 0) {
                baseBits |= WireConnections.bit(WireConnections.direction(pos, path.get(index - 1)));
            }
            if (index + 1 < path.size()) {
                baseBits |= WireConnections.bit(WireConnections.direction(pos, path.get(index + 1)));
            }
            Face side = endpointSides.get(pos);
            if (side != null) {
                baseBits |= WireConnections.bit(side);
            }
            WireObservedCell cell = observed == null ? null : observed.wireAt(pos).orElse(null);
            State state = new State(pos, index, side != null, baseBits, cell);
            states.add(state);
            WireSiteClass site = observed == null ? WireSiteClass.FREE
                    : WireSiteRules.classify(observed, pos, type);
            switch (site) {
                case FREE, REPLACEABLE -> state.mask = state.baseBits;
                case SAME_WIRE -> {
                    if (cell == null || !cell.loaded()) {
                        issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "wire-observation-missing"));
                        break;
                    }
                    if (!spec.reuseExisting()) {
                        issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "occupied"));
                        break;
                    }
                    if (observed.siteAt(pos) == WireSiteClass.MACHINE
                            && !spec.constraints().canPassThroughMachines()) {
                        issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "machine-pass-through-denied"));
                        break;
                    }
                    int merged = cell.connectionMask() | state.baseBits;
                    boolean willJunction = cell.junction() || WireConnections.count(merged) > 2;
                    WireReuseDecision decision = WireReuseRule.evaluate(type, spec, cell, state.baseBits,
                            state.endpoint, willJunction);
                    if (decision != WireReuseDecision.REUSE) {
                        issues.add(reuseIssue(decision, pos));
                        break;
                    }
                    state.reused = true;
                    state.mask = merged;
                    state.junction = willJunction;
                    state.existingJunction = cell.junction();
                }
                case OTHER_WIRE -> {
                    if (cell == null || !cell.loaded()) {
                        issues.add(issue(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, pos, "other-wire-unobserved"));
                        break;
                    }
                    state.otherWire = true;
                    state.mask = cell.connectionMask() | state.baseBits;
                    state.externalNetwork = "existing:" + (cell.cableId() == null ? cell.blockId() : cell.cableId());
                    state.junction = true;
                    if (!family.supportsJunction()) {
                        issues.add(issue(WireRuleIssue.WIRE_UNSUPPORTED, pos, "junction-unsupported"));
                    } else if (!spec.junctionAllowed()) {
                        issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "junction-required"));
                    } else if (type.junctionPiece().isEmpty()) {
                        issues.add(issue(WireRuleIssue.WIRE_UNSUPPORTED, pos, "junction-piece-missing"));
                    }
                }
                case MACHINE -> issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "machine"));
                case AVOID -> issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "avoided-site"));
                case UNLOADED -> issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "unloaded"));
                case UNKNOWN -> issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "unknown-site"));
                default -> issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "site-blocked"));
            }
            if (!issues.isEmpty()) {
                continue;
            }
            if (WireConnections.count(state.mask) > type.maxConnections()) {
                issues.add(issue(WireRuleIssue.WIRE_UNSUPPORTED, pos, "max-connections-exceeded"));
                continue;
            }
            boolean needsJunction = state.junction || WireConnections.count(state.mask) > 2;
            if (needsJunction) {
                if (!family.supportsJunction()) {
                    if (state.otherWire == false) {
                        issues.add(issue(WireRuleIssue.WIRE_UNSUPPORTED, pos, "junction-unsupported"));
                    }
                } else if (!spec.junctionAllowed()) {
                    if (!state.otherWire) {
                        issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "junction-required"));
                    }
                } else if (type.junctionPiece().isEmpty()) {
                    if (!state.otherWire) {
                        issues.add(issue(WireRuleIssue.WIRE_UNSUPPORTED, pos, "junction-piece-missing"));
                    }
                } else {
                    state.junction = true;
                }
            }
        }
        if (!issues.isEmpty()) {
            return new Result(Optional.empty(), issues, List.of());
        }
        String newNetwork = "wire:" + spec.wiringId();
        LinkedHashSet<String> mergedExternal = new LinkedHashSet<>();
        if (type.junctionConnects()) {
            for (State state : states) {
                if (state.otherWire && state.externalNetwork != null) {
                    mergedExternal.add(state.externalNetwork);
                }
            }
        }
        List<WireGraphNode> nodes = new ArrayList<>();
        List<WireRequiredPiece> pieces = new ArrayList<>();
        List<WireJunction> junctions = new ArrayList<>();
        for (State state : states) {
            LinkedHashSet<String> nets = new LinkedHashSet<>();
            nets.add(newNetwork);
            if (type.junctionConnects()) {
                nets.addAll(mergedExternal);
            }
            nodes.add(new WireGraphNode(state.pos, spec.family(), spec.cableId(), nets, state.mask,
                    state.endpoint, state.junction, state.reused));
            if (state.junction) {
                LinkedHashSet<String> junctionNets = new LinkedHashSet<>(nets);
                if (state.externalNetwork != null) {
                    junctionNets.add(state.externalNetwork);
                }
                Optional<WireJunction> junction = WireJunctionRule.create(state.pos, spec, type, state.mask,
                        junctionNets, type.junctionConnects());
                if (junction.isEmpty()) {
                    issues.add(issue(WireRuleIssue.WIRE_UNSUPPORTED, state.pos, "junction-rule-rejected"));
                } else {
                    junctions.add(junction.get());
                }
            }
            WireRequiredPiece piece = requiredPiece(state, type, family, path, endpointSides);
            if (piece != null) {
                pieces.add(piece);
            }
        }
        if (!issues.isEmpty()) {
            return new Result(Optional.empty(), issues, List.of());
        }
        List<WireGraphEdge> edges = new ArrayList<>();
        for (int index = 0; index + 1 < states.size(); index++) {
            State from = states.get(index);
            State to = states.get(index + 1);
            Face face = WireConnections.direction(from.pos, to.pos);
            boolean existing = from.reused && to.reused
                    && (from.existingMask & WireConnections.bit(face)) != 0
                    && (to.existingMask & WireConnections.bit(WireConnections.opposite(face))) != 0;
            edges.add(new WireGraphEdge(from.pos, to.pos, face, newNetwork, existing));
        }
        LinkedHashSet<GridPos> cells = new LinkedHashSet<>();
        for (State state : states) {
            cells.add(state.pos);
        }
        WireNetwork network = new WireNetwork(newNetwork, spec.family(), spec.cableId(), cells);
        return new Result(Optional.of(new WireGraph(nodes, edges, List.of(network), pieces)),
                List.of(), junctions);
    }

    private static WireRuleIssue reuseIssue(WireReuseDecision decision, GridPos pos) {
        return switch (decision) {
            case OCCUPIED -> issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "occupied");
            case CROSS_NOT_CONNECTED -> issue(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, pos, "cable-mismatch");
            case STALE -> issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "stale-observed");
            default -> issue(WireRuleIssue.WIRE_UNSUPPORTED, pos, "unsupported-reuse");
        };
    }

    private static WireRequiredPiece requiredPiece(State state, WireTypeSpec type, WireFamilyRule family,
            List<GridPos> path, Map<GridPos, Face> endpointSides) {
        if (state.endpoint && type.endpointPiece().isPresent()) {
            return piece(state.pos, type.endpointPiece().get(), WireRequiredPiece.PieceKind.ENDPOINT,
                    endpointSides.get(state.pos));
        }
        if (state.junction && type.junctionPiece().isPresent() && !state.existingJunction) {
            return piece(state.pos, type.junctionPiece().get(), WireRequiredPiece.PieceKind.JUNCTION, null);
        }
        if (!state.reused && family.cornerRequiresMirror() && WireConnections.isCorner(state.mask)) {
            if (type.cornerPiece().isEmpty()) {
                return null;
            }
            Face attach = state.index > 0
                    ? WireConnections.direction(state.pos, path.get(state.index - 1)) : null;
            return piece(state.pos, type.cornerPiece().get(), WireRequiredPiece.PieceKind.CORNER, attach);
        }
        if (!state.reused) {
            return new WireRequiredPiece(state.pos, type.blockId(), type.meta(), type.itemKey(), null,
                    WireRequiredPiece.PieceKind.CABLE);
        }
        return null;
    }

    private static WireRequiredPiece piece(GridPos pos, WirePiece piece, WireRequiredPiece.PieceKind kind,
            Face attach) {
        return new WireRequiredPiece(pos, piece.blockId(), piece.meta(), piece.itemKey(), attach, kind);
    }

    private static WireRuleIssue issue(String code, GridPos pos, String detail) {
        return new WireRuleIssue(code, pos, detail);
    }
}
