package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRules;
import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WireReuseDecision;
import com.gtnhrts.rts.archcore.wire.model.WireReuseRule;
import com.gtnhrts.rts.archcore.wire.model.WireSiteClass;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;

/** P096 reuse rule adapter; degraded view can only provide a count lower bound, never bits. */
public final class WireReusePlanner {
    private WireReusePlanner() {
    }

    public static WireReuseDecision decide(WireRouterView view, WiringSpec spec, WireTypeSpec type,
            GridPos pos, int pathBits, boolean endpoint, boolean junction, long expectedRevision) {
        WireSiteClass site = view.site(pos, spec, type);
        if (!view.loaded(pos)) {
            return WireReuseDecision.STALE;
        }
        if (site == WireSiteClass.OTHER_WIRE) {
            return WireReuseDecision.CROSS_NOT_CONNECTED;
        }
        if (site == WireSiteClass.FREE || site == WireSiteClass.REPLACEABLE) {
            return WireReuseDecision.REUSE;
        }
        if (site != WireSiteClass.SAME_WIRE || !spec.reuseExisting()) {
            return WireReuseDecision.OCCUPIED;
        }
        if (view.isFull()) {
            WireObservedCell cell = view.wire(pos).orElse(null);
            if (cell == null) {
                return WireReuseDecision.STALE;
            }
            return WireReuseRule.evaluate(type, spec, cell, pathBits, endpoint, junction,
                    view.revision(), expectedRevision);
        }
        if (view.connectionsAt(pos) > type.maxConnections()) {
            return WireReuseDecision.UNSUPPORTED;
        }
        if (endpoint && WireFamilyRules.rule(type.family()).endpointPieceRequired()) {
            return WireReuseDecision.UNSUPPORTED;
        }
        return WireReuseDecision.REUSE;
    }

    public static boolean mayReuseSite(WireSiteClass site) {
        return site == WireSiteClass.SAME_WIRE;
    }
}
