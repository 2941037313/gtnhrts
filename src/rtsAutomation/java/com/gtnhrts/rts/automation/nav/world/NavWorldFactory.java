package com.gtnhrts.rts.automation.nav.world;

import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.nav.NavShapeSource;
import com.gtnhrts.rts.autocore.nav.NavWorld;
import com.gtnhrts.rts.autocore.nav.NavWorldBuilder;

/**
 * Main-thread composition seam. Pure compilation consumes only the injected read-only shape
 * source; live() uses the real Minecraft collision adapter and never loads chunks or writes blocks.
 */
public final class NavWorldFactory {
    private final NavShapeSource shapes;

    public NavWorldFactory(NavShapeSource shapes) {
        if (shapes == null) throw new IllegalArgumentException("shapes");
        this.shapes = shapes;
    }

    public static NavWorldFactory live() {
        return new NavWorldFactory(new MinecraftNavShapeSource());
    }

    public NavWorld build(WorldSnapshot snapshot) {
        if (snapshot == null) throw new IllegalArgumentException("snapshot");
        if (shapes instanceof MinecraftNavShapeSource live && !live.dimensionMatches(snapshot.dimension())) {
            throw new IllegalArgumentException("RTS-INT-007 live world/snapshot dimension mismatch");
        }
        return NavWorldBuilder.build(snapshot, shapes);
    }

    /** Returns the old immutable world only when both snapshot revision and dimension still match. */
    public NavWorld reuseOrBuild(NavWorld old, WorldSnapshot snapshot) {
        if (snapshot == null) throw new IllegalArgumentException("snapshot");
        if (old != null && old.worldRevision() == snapshot.revision() && old.dimension() == snapshot.dimension()) {
            return old;
        }
        return build(snapshot);
    }
}
