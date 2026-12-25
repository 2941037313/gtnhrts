package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WiringSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Read-only expected-graph versus observed-world validation; never checks load or writes. */
public final class WireGraphValidator {

    private WireGraphValidator() {
    }

    public static WireRuleCheck validate(WiringSpec spec, WireGraph expected, WireObservedView observed) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(expected, "expected");
        if (observed == null) {
            return WireRuleCheck.failed(List.of(issue(WireRuleIssue.WIRE_NO_ROUTE, null, "observation-missing")));
        }
        List<WireRuleIssue> issues = new ArrayList<>();
        Map<GridPos, WireRequiredPiece> pieces = new LinkedHashMap<>();
        for (WireRequiredPiece piece : expected.requiredPieces()) {
            pieces.put(piece.pos(), piece);
        }
        WireFamilyRule rule = WireFamilyRules.rule(spec.family());
        for (WireGraphNode node : expected.nodes()) {
            GridPos pos = node.pos();
            if (!observed.loaded(pos)) {
                issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "unloaded"));
                continue;
            }
            Optional<WireObservedCell> found = observed.wireAt(pos);
            WireObservedCell cell = found == null ? null : found.orElse(null);
            if (cell == null || !cell.loaded()) {
                issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "missing-block"));
                continue;
            }
            if (cell.cableId() == null || !cell.cableId().equals(node.cableId())) {
                issues.add(issue(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, pos, "cable-mismatch"));
                continue;
            }
            WireRequiredPiece piece = pieces.get(pos);
            if (piece != null && (!piece.blockId().equals(cell.blockId()) || piece.meta() != cell.meta())) {
                issues.add(issue(WireRuleIssue.WIRE_NO_ROUTE, pos, "block-mismatch"));
            }
            int ports = 0;
            for (WireEndpoint endpoint : spec.endpoints()) {
                if (endpoint != null && endpoint.pos().equals(pos)) {
                    ports |= WireConnections.bit(endpoint.side());
                }
            }
            if ((cell.connectionMask() & ports) != ports) {
                issues.add(issue(WireRuleIssue.WIRE_ENDPOINT_INVALID, pos, "missing-port"));
            }
            int allowed = node.mask();
            if (rule.connectionSource() == WireFamilyRule.ConnectionSource.AUTO) {
                for (Face face : Face.values()) {
                    int bit = WireConnections.bit(face);
                    if ((allowed & bit) != 0) {
                        continue;
                    }
                    Optional<WireObservedCell> neighbour = observed.wireAt(WireConnections.neighbor(pos, face));
                    if (neighbour != null && neighbour.isPresent() && neighbour.get().loaded()
                            && node.cableId().equals(neighbour.get().cableId())) {
                        allowed |= bit;
                    }
                }
            }
            if ((cell.connectionMask() & ~allowed) != 0) {
                issues.add(issue(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, pos, "unexpected-connections"));
            }
            if ((node.mask() & ~cell.connectionMask()) != 0) {
                if (((node.mask() & ~cell.connectionMask()) & ports) != 0) {
                    // already reported as missing-port with higher priority
                } else {
                    issues.add(issue(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, pos, "missing-connections"));
                }
            }
            if (cell.junction() != node.junction()) {
                issues.add(issue(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, pos, "junction-mismatch"));
            }
        }
        if (!expected.isConnected()) {
            issues.add(issue(WireRuleIssue.WIRE_CROSS_NOT_CONNECTED, null, "endpoints-disconnected"));
        }
        return issues.isEmpty() ? WireRuleCheck.ok() : WireRuleCheck.failed(issues);
    }

    private static WireRuleIssue issue(String code, GridPos pos, String detail) {
        return new WireRuleIssue(code, pos, detail);
    }
}
