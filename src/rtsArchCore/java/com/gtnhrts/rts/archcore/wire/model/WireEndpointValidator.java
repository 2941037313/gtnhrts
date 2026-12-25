package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WiringSpec;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Endpoint/model/path admission rules (024 endpoint, 023 model, 022 hard path limits). */
public final class WireEndpointValidator {

    private WireEndpointValidator() {
    }

    /** Validates catalog/type and all endpoints; does not need a path or world. */
    public static WireRuleCheck check(WiringSpec spec, WireTypeCatalog catalog) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(catalog, "catalog");
        List<WireRuleIssue> issues = new ArrayList<>();
        Optional<WireTypeSpec> found = catalog.find(spec.family(), spec.cableId());
        if (found.isEmpty()) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_UNSUPPORTED, null, "unsupported-model"));
            return WireRuleCheck.failed(issues);
        }
        WireTypeSpec type = found.get();
        WireFamilyRule rule = WireFamilyRules.rule(spec.family());
        if (rule.endpointPieceRequired() && type.endpointPiece().isEmpty()) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_UNSUPPORTED, null, "endpoint-piece-missing"));
        }
        if (spec.endpoints().size() < 2) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, null, "endpoint-count"));
        }
        Set<GridPos> seenPositions = new HashSet<>();
        for (WireEndpoint endpoint : spec.endpoints()) {
            if (endpoint == null) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, null, "endpoint-null"));
                continue;
            }
            GridPos pos = endpoint.pos();
            if (endpoint.family() != spec.family() || !endpoint.cableId().equals(spec.cableId())) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "endpoint-model-mismatch"));
            }
            if (!seenPositions.add(pos)) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "duplicate-endpoint"));
            }
            if (spec.constraints().avoid().contains(pos)) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "endpoint-avoid"));
            }
            if (type.endpointPiece().isEmpty() && rule.endpointPieceRequired()) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_UNSUPPORTED, pos, "endpoint-piece-missing"));
            }
        }
        return issues.isEmpty() ? WireRuleCheck.ok() : WireRuleCheck.failed(issues);
    }

    /** Full pre-graph path validation: 6-adjacency, uniqueness, endpoints, ports, limits, avoid. */
    public static WireRuleCheck checkPath(WiringSpec spec, WireTypeCatalog catalog, List<GridPos> path) {
        WireRuleCheck endpoints = check(spec, catalog);
        List<WireRuleIssue> issues = new ArrayList<>(endpoints.issues());
        if (path == null || path.isEmpty()) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, null, "path-empty"));
            return WireRuleCheck.failed(issues);
        }
        Set<GridPos> cells = new HashSet<>();
        for (int index = 0; index < path.size(); index++) {
            GridPos pos = path.get(index);
            if (pos == null) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, null, "path-null"));
                return WireRuleCheck.failed(issues);
            }
            if (!cells.add(pos)) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "path-repeat"));
            }
            if (index > 0 && WireConnections.direction(path.get(index - 1), pos) == null) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "path-not-adjacent"));
            }
        }
        WireConstraints constraints = spec.constraints();
        if (path.size() > WireConstraints.WIRE_MAX_LENGTH || path.size() > constraints.maxLength()) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_NO_ROUTE,
                    path.size() > 0 ? path.get(path.size() - 1) : null, "length-exceeded"));
        }
        if (path.size() > WireConstraints.WIRE_MAX_NODES) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_NO_ROUTE, path.get(path.size() - 1), "nodes-exceeded"));
        }
        int bends = 0;
        for (int index = 1; index + 1 < path.size(); index++) {
            Face in = WireConnections.direction(path.get(index), path.get(index - 1));
            Face out = WireConnections.direction(path.get(index), path.get(index + 1));
            if (in != out) {
                bends++;
            }
        }
        if (bends > WireConstraints.WIRE_MAX_BENDS || bends > constraints.maxBends()) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_NO_ROUTE, path.get(0), "bends-exceeded"));
        }
        Optional<WireTypeSpec> type = catalog.find(spec.family(), spec.cableId());
        for (WireEndpoint endpoint : spec.endpoints()) {
            if (endpoint == null) {
                continue;
            }
            GridPos pos = endpoint.pos();
            if (!cells.contains(pos)) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "endpoint-not-in-path"));
            }
            GridPos port = WireConnections.neighbor(pos, endpoint.side());
            if (cells.contains(port)) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "port-in-path"));
            }
            int index = path.indexOf(pos);
            if (index >= 0) {
                for (GridPos neighbour : new GridPos[] {
                        index > 0 ? path.get(index - 1) : null,
                        index + 1 < path.size() ? path.get(index + 1) : null}) {
                    if (neighbour != null && WireConnections.direction(pos, neighbour) == endpoint.side()) {
                        issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "side-with-path"));
                    }
                }
            }
            if (spec.constraints().avoid().contains(pos) && !issues.stream().anyMatch(issue ->
                    issue.detail().equals("endpoint-avoid") && pos.equals(issue.pos()))) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "endpoint-avoid"));
            }
        }
        for (GridPos pos : path) {
            if (!isEndpoint(spec, pos) && spec.constraints().avoid().contains(pos)) {
                issues.add(new WireRuleIssue(WireRuleIssue.WIRE_NO_ROUTE, pos, "avoided-cell"));
            }
        }
        if (type.isPresent() && path.size() == 1 && spec.endpoints().size() >= 2) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_ENDPOINT_INVALID, path.get(0), "path-too-short"));
        }
        return issues.isEmpty() ? WireRuleCheck.ok() : WireRuleCheck.failed(issues);
    }

    static boolean isEndpoint(WiringSpec spec, GridPos pos) {
        for (WireEndpoint endpoint : spec.endpoints()) {
            if (endpoint != null && endpoint.pos().equals(pos)) {
                return true;
            }
        }
        return false;
    }

    static Face endpointSide(WiringSpec spec, GridPos pos) {
        for (WireEndpoint endpoint : spec.endpoints()) {
            if (endpoint != null && endpoint.pos().equals(pos)) {
                return endpoint.side();
            }
        }
        return null;
    }
}
