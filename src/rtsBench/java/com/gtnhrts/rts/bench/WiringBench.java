package com.gtnhrts.rts.bench;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.*;
import com.gtnhrts.rts.archcore.wire.model.*;
import com.gtnhrts.rts.archcore.wire.router.*;
import java.util.*;

/** B6 real P097 constrained orthogonal router on a fixed 100x100x20 loaded site with wall gap. */
public final class WiringBench {
    private WiringBench() { }
    private static final int SX = 100, SY = 100, SZ = 20;
    private static WireObservedView site() {
        return new WireObservedView() {
            @Override public boolean loaded(GridPos pos) {
                return pos.x() >= 0 && pos.x() < SX && pos.y() >= 0 && pos.y() < SY && pos.z() >= 0 && pos.z() < SZ;
            }
            @Override public Optional<WireObservedCell> wireAt(GridPos pos) { return Optional.empty(); }
            @Override public WireSiteClass siteAt(GridPos pos) {
                if (pos.y() < 9 || pos.y() > 11 || pos.z() < 9 || pos.z() > 11)
                    return WireSiteClass.AVOID;
                if (pos.x() == 50 && pos.y() == 10 && pos.z() == 10)
                    return WireSiteClass.AVOID;
                return WireSiteClass.FREE;
            }
            @Override public long revision() { return 1L; }
        };
    }
    private static WireTypeCatalog catalog() {
        ItemKey cable = ItemKey.of("bench:cable", 0, "");
        WirePiece endpoint = new WirePiece("bench:endpoint", 0, ItemKey.of("bench:endpoint", 0, ""));
        WirePiece junction = new WirePiece("bench:junction", 0, ItemKey.of("bench:junction", 0, ""));
        return WireTypeCatalog.of(List.of(new WireTypeSpec(WiringFamily.GT_CABLE, "bench:tin", "bench:cable", 0, cable,
                Optional.empty(), Optional.of(junction), Optional.of(endpoint), false, 6)));
    }
    private static WiringSpec spec() {
        return new WiringSpec("bench-route", 0, WiringFamily.GT_CABLE, "bench:tin",
                List.of(new WireEndpoint(new GridPos(40, 10, 10), Face.DOWN, WiringFamily.GT_CABLE, "bench:tin"),
                        new WireEndpoint(new GridPos(60, 10, 10), Face.DOWN, WiringFamily.GT_CABLE, "bench:tin")),
                new WireConstraints(512, 256, Set.of(), false, 0), false, false);
    }
    public static BenchmarkResult b6(int warmup, int measure, String env) {
        WireRoutingPlanner planner = new WireRoutingPlanner(WireCostModel.standard(), catalog());
        WireObservedView view = site();
        WiringSpec spec = spec();
        WireResult checked = planner.route(spec, view, CancelToken.none());
        if (checked.route().isEmpty()) throw new AssertionError("B6 fixture did not route: " + checked);
        int length = checked.route().orElseThrow().path().size();
        AtomicBox box = new AtomicBox();
        Runnable workload = () -> {
            WireResult result = planner.route(spec, view, CancelToken.none());
            if (result.route().isEmpty()) throw new AssertionError("B6 route failed: " + result);
            WireRoute route = result.route().orElseThrow();
            GridPos first = route.path().get(0), last = route.path().get(route.path().size() - 1);
            if (!first.equals(new GridPos(40, 10, 10)) || !last.equals(new GridPos(60, 10, 10)) || route.path().size() > 512
                    || route.loadStates().values().stream().anyMatch(s -> s != LoadState.UNVERIFIED)) {
                throw new AssertionError("B6 route correctness/unverified-load contract failed: " + route);
            }
            box.value = route.path().size();
        };
        return BenchmarkResult.measure(BenchmarkScenario.B6, warmup, measure, length, 0L,
                "real P097 WireRoutingPlanner/WireCostModel; 100x100x20 loaded site, 3x3 y/z corridor with single AVOID at (50,10,10), endpoints (40,10,10)->(60,10,10); no old-wire reuse; router internal nodes not exposed, count=path length", workload, workload);
    }
    private static final class AtomicBox { long value; }
}
