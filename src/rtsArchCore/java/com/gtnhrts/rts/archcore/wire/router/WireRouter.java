package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.wire.WireResult;
import com.gtnhrts.rts.api.wire.WiringRouter;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;

/** The single WiringRouter implementation; P098 supplies the verified type catalog. */
public final class WireRouter implements WiringRouter {
    private final WireRoutingPlanner planner;

    public WireRouter(WireTypeCatalog catalog) {
        this(WireCostModel.standard(), catalog);
    }

    public WireRouter(WireCostModel cost, WireTypeCatalog catalog) {
        this.planner = new WireRoutingPlanner(cost, catalog);
    }

    @Override
    public WireResult route(WiringSpec spec, BuildWorldView view, CancelToken cancel) {
        if (spec == null || view == null) {
            return new WireFailure(WireFailure.CODE_NO_ROUTE, null, "invalid-request").result();
        }
        if (view instanceof WireObservedView observed) {
            return planner.route(spec, WireWaypoints.empty(), WireRouterView.of(observed), cancel);
        }
        return planner.route(spec, WireWaypoints.empty(), WireRouterView.of(view), cancel);
    }
}
