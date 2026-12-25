package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Compiles only snapshot blocks through the injected shape port; never reads Minecraft world. */
public final class NavWorldBuilder {
    private NavWorldBuilder() { }

    public static NavWorld build(WorldSnapshot snapshot, NavShapeSource shapes) {
        if (snapshot == null || shapes == null) throw new IllegalArgumentException("RTS-NAV-003");
        List<NavBlock> compiled = new ArrayList<>();
        Set<com.gtnhrts.rts.api.world.BlockPos> seen = new HashSet<>();
        for (BlockView view : snapshot.blocks()) {
            if (view == null || !seen.add(view.pos())) throw new IllegalArgumentException("RTS-NAV-003 duplicate/missing block");
            NavBlock shape;
            try {
                shape = shapes.shapeOf(view, snapshot.tick());
            } catch (RuntimeException failure) {
                throw new IllegalArgumentException("RTS-INT-007 shape source unavailable");
            }
            if (shape == null || !shape.pos().equals(view.pos())) {
                throw new IllegalArgumentException("RTS-NAV-003 shape identity mismatch");
            }
            if (!view.loaded() && shape.loaded()) {
                throw new IllegalArgumentException("RTS-NAV-003 unloaded view cannot become loaded shape");
            }
            compiled.add(shape);
        }
        return new NavWorld(snapshot.revision(), snapshot.dimension(), compiled);
    }
}
