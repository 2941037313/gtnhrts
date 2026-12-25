package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.wire.WiringSpec;
import java.util.Objects;

/** Pure safe-continuation rule; it never widens an existing cell beyond its max connections. */
public final class WireReuseRule {

    private WireReuseRule() {
    }

    public static WireReuseDecision evaluate(WireTypeSpec type, WiringSpec spec, WireObservedCell existing,
            int newBits, boolean endpoint, boolean junction) {
        return evaluate(type, spec, existing, newBits, endpoint, junction, 0L, -1L);
    }

    /**
     * expectedRevision&lt;0 skips the revision staleness check; otherwise a mismatch is STALE.
     * Same family/type/block/meta only. Existing junction without a matching junction role,
     * endpoint piece requirements, laser bends without an existing mirror and over-connection
     * are UNSUPPORTED; a different wire is CROSS_NOT_CONNECTED; reuse disabled is OCCUPIED.
     */
    public static WireReuseDecision evaluate(WireTypeSpec type, WiringSpec spec, WireObservedCell existing,
            int newBits, boolean endpoint, boolean junction, long observedRevision, long expectedRevision) {
        if (type == null || spec == null || existing == null) {
            return WireReuseDecision.UNSUPPORTED;
        }
        WireConnections.requireMask(newBits);
        if (expectedRevision >= 0L && observedRevision != expectedRevision) {
            return WireReuseDecision.STALE;
        }
        if (!existing.loaded()) {
            return WireReuseDecision.STALE;
        }
        if (!existing.isWire()) {
            return WireReuseDecision.OCCUPIED;
        }
        if (!existing.cableId().equals(spec.cableId()) || existing.blockId().equals(type.blockId()) == false
                || existing.meta() != type.meta() || type.family() != spec.family()) {
            return WireReuseDecision.CROSS_NOT_CONNECTED;
        }
        if (!spec.reuseExisting()) {
            return WireReuseDecision.OCCUPIED;
        }
        WireFamilyRule rule = WireFamilyRules.rule(type.family());
        if (existing.junction() != junction) {
            return WireReuseDecision.UNSUPPORTED;
        }
        if (endpoint && rule.endpointPieceRequired()) {
            return WireReuseDecision.UNSUPPORTED;
        }
        int merged = existing.connectionMask() | newBits;
        if (WireConnections.count(merged) > type.maxConnections()) {
            return WireReuseDecision.UNSUPPORTED;
        }
        if (rule.cornerRequiresMirror() && WireConnections.isCorner(merged)) {
            if (type.cornerPiece().isEmpty() || !WireConnections.isCorner(existing.connectionMask())) {
                return WireReuseDecision.UNSUPPORTED;
            }
        }
        return WireReuseDecision.REUSE;
    }
}
