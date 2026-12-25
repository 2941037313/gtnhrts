package com.gtnhrts.rts.automation.nav.world;

import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.nav.NavPlanner;
import com.gtnhrts.rts.autocore.nav.NavShapeSource;
import com.gtnhrts.rts.autocore.nav.NavWorld;
import com.gtnhrts.rts.core.runtime.Clock;

/**
 * Read-only facade: compile a snapshot through a shape source and invoke pure planning. Building
 * adapters is main-thread; pure planning itself has no Minecraft, world, thread or player access.
 */
public final class NavPlanningFacade {
    private final NavWorldFactory factory;
    private final NavPlanner planner;

    public NavPlanningFacade(Clock clock, NavShapeSource shapes) {
        if (shapes == null) throw new IllegalArgumentException("shapes");
        this.factory = new NavWorldFactory(shapes);
        this.planner = new NavPlanner(clock);
    }

    public static NavPlanningFacade live(Clock clock) {
        return new NavPlanningFacade(clock, new MinecraftNavShapeSource());
    }

    public NavWorldFactory factory() {
        return factory;
    }

    public NavWorld compile(WorldSnapshot snapshot) {
        return factory.build(snapshot);
    }

    public Path plan(NavWorld world, NavigationRequest request) {
        return planner.plan(world, request);
    }

    public Path compileAndPlan(WorldSnapshot snapshot, NavigationRequest request) {
        if (snapshot == null || request == null) throw new IllegalArgumentException("plan input");
        NavWorld world = compile(snapshot);
        return planner.plan(world, request);
    }
}
