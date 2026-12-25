package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WiringSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Explicit junction gate; crossing/branching never becomes a junction by adjacency alone. */
public final class WireJunctionRule {

    private WireJunctionRule() {
    }

    public static Optional<WireJunction> create(GridPos pos, WiringSpec spec, WireTypeSpec type, int mask,
            Set<String> networkIds, boolean connectsNetworks) {
        if (pos == null || spec == null || type == null || networkIds == null || networkIds.isEmpty()
                || mask == 0 || mask > WireConnections.ALL || type.family() != spec.family()
                || !WireFamilyRules.supportsJunction(spec.family()) || !spec.junctionAllowed()
                || type.junctionPiece().isEmpty()) {
            return Optional.empty();
        }
        for (String id : networkIds) {
            if (id == null || id.isBlank()) {
                return Optional.empty();
            }
        }
        return Optional.of(new WireJunction(pos, type.family(), networkIds, mask, connectsNetworks));
    }

    /** Checks that a junction is explicit, has a piece, compatible family and non-zero mask. */
    public static WireRuleCheck validate(WiringSpec spec, WireTypeSpec type, WireJunction junction) {
        List<WireRuleIssue> issues = new ArrayList<>();
        if (spec == null || type == null || junction == null) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_UNSUPPORTED, null, "junction-invalid"));
        } else if (type.family() != spec.family() || junction.family() != type.family()) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_UNSUPPORTED, junction.pos(), "junction-family-mismatch"));
        } else if (!WireFamilyRules.supportsJunction(spec.family()) || !spec.junctionAllowed()) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_UNSUPPORTED, junction.pos(), "junction-unsupported"));
        } else if (type.junctionPiece().isEmpty()) {
            issues.add(new WireRuleIssue(WireRuleIssue.WIRE_UNSUPPORTED, junction.pos(), "junction-piece-missing"));
        }
        return issues.isEmpty() ? WireRuleCheck.ok() : WireRuleCheck.failed(issues);
    }
}
