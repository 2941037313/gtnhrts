package com.gtnhrts.rts.automation.nav.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.nav.NavAabb;
import com.gtnhrts.rts.autocore.nav.NavBlock;
import com.gtnhrts.rts.autocore.nav.NavShapeSource;
import com.gtnhrts.rts.autocore.nav.NavWorld;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Neutral fake WorldSnapshot/shape source tests; no Minecraft classes are initialized or run. */
final class NavWorldFactoryTest {
    private static final Observation OBS = new Observation(5L, 7L, "test", Confidence.OBSERVED);
    private static final WorldPos START = new WorldPos(0, new BlockPos(0, 64, 0));
    private static final Clock ZERO = new Clock() {
        @Override public long epochMillis() { return 0L; }
        @Override public long monotonicNanos() { return 0L; }
    };

    private static BlockView view(int x, int y, int z, String id) {
        return new BlockView(new BlockPos(x, y, z), id, "m0", true, true, true, false, true, true, Set.of(), OBS);
    }

    private static List<BlockView> corridorViews() {
        List<BlockView> views = new ArrayList<>();
        for (int x = 0; x <= 2; x++) {
            views.add(view(x, 63, 0, "test:stone"));
            for (int y = 64; y <= 69; y++) {
                if (x == 1 && y == 64) continue;
                views.add(view(x, y, 0, "test:air"));
            }
        }
        views.add(view(1, 64, 0, "test:slab"));
        views.add(view(3, 64, 0, "test:machine"));
        return views;
    }

    /** Actual collision boxes come only from this injected port; IDs are synthetic test tags. */
    private static final NavShapeSource FAKE = (view, tick) -> {
        BlockPos p = view.pos();
        List<NavAabb> boxes = switch (view.blockId()) {
            case "test:stone", "test:machine" -> List.of(new NavAabb(0, 0, 0, 1, 1, 1));
            case "test:slab" -> List.of(new NavAabb(0, 0, 0, 1, 0.5, 1));
            default -> List.of();
        };
        return new NavBlock(p, view.loaded(), boxes, false, false, false,
                view.blockId().equals("test:water"), view.blockId().equals("test:lava"), view.blocksSight(), view.blockId());
    };

    private static WorldSnapshot snapshot(int revision, int dimension, List<BlockView> views) {
        PlayerView player = new PlayerView(START, START, BlockFace.NORTH, true, false, 0L);
        return new WorldSnapshot(revision, dimension, 5L, OBS, player, views, List.of());
    }

    @Test
    void factoryBuildsImmutableNavWorldFromSnapshotThroughInjectedShapePort() {
        NavWorldFactory factory = new NavWorldFactory(FAKE);
        WorldSnapshot snapshot = snapshot(7, 0, corridorViews());
        NavWorld world = factory.build(snapshot);
        assertEquals(7L, world.worldRevision());
        assertEquals(0, world.dimension());
        assertEquals(snapshot.blocks().size(), world.blocks().size());
        NavBlock slab = world.blockAt(new BlockPos(1, 64, 0)).orElseThrow();
        assertTrue(slab.loaded());
        assertEquals(0.5d, slab.collision().get(0).maxY());
        NavBlock machine = world.blockAt(new BlockPos(3, 64, 0)).orElseThrow();
        assertEquals("test:machine", machine.blockId());
        assertEquals(1.0d, machine.collision().get(0).maxY());
        assertThrows(UnsupportedOperationException.class, () -> world.blocks().clear());
        assertThrows(IllegalArgumentException.class, () -> new NavWorldFactory(null));
        assertThrows(IllegalArgumentException.class, () -> factory.build(null));
    }

    @Test
    void facadeCompilesSnapshotAndRunsPurePlannerOverSlabCorridor() {
        WorldSnapshot snapshot = snapshot(7, 0, corridorViews());
        NavigationRequest request = new NavigationRequest("facade-1", 4L, snapshot, START,
                new InteractionTarget(new WorldPos(0, new BlockPos(3, 64, 0)), BlockFace.WEST,
                        "test:machine", Set.of(), 1400L),
                new MovementPolicy(EnumSet.allOf(MoveKind.class), 20000, 250L, 3, 40, 1.5d, true));
        NavPlanningFacade facade = new NavPlanningFacade(ZERO, FAKE);
        Path path = facade.compileAndPlan(snapshot, request);
        assertEquals(NavigationStatus.PLANNED, path.status(), path.diagnosticCode());
        assertEquals("nav:facade-1:4", path.pathId());
        assertEquals(7L, path.worldRevision());
        assertEquals(List.of(MoveKind.WALK, MoveKind.WALK, MoveKind.WALK),
                path.nodes().stream().map(PathNode::move).toList());
        assertEquals(2.0d, path.standingSpot().cost());
        assertEquals(new BlockPos(2, 64, 0), path.standingSpot().feet().pos());
        assertNotNull(facade.factory());
        assertThrows(IllegalArgumentException.class, () -> new NavPlanningFacade(null, FAKE));
        assertThrows(IllegalArgumentException.class, () -> new NavPlanningFacade(ZERO, null));
        assertThrows(IllegalArgumentException.class, () -> facade.compileAndPlan(null, request));
    }

    @Test
    void revisionOrDimensionChangeRebuildsNeverReusesOldWorld() {
        NavWorldFactory factory = new NavWorldFactory(FAKE);
        WorldSnapshot first = snapshot(7, 0, corridorViews());
        NavWorld built = factory.build(first);
        assertSame(built, factory.reuseOrBuild(built, snapshot(7, 0, corridorViews())));
        NavWorld nextRev = factory.reuseOrBuild(built, snapshot(8, 0, corridorViews()));
        assertNotSame(built, nextRev);
        assertEquals(8L, nextRev.worldRevision());
        NavWorld otherDim = factory.reuseOrBuild(built, snapshot(7, 1, corridorViews()));
        assertNotSame(built, otherDim);
        assertEquals(1, otherDim.dimension());
        assertThrows(IllegalArgumentException.class, () -> factory.reuseOrBuild(built, null));
    }

    @Test
    void badShapeResultsRejectAsModelErrorsWithoutLeakingRawExceptionText() {
        WorldSnapshot snapshot = snapshot(7, 0, List.of(view(0, 64, 0, "test:air")));
        NavWorldFactory nullShape = new NavWorldFactory((v, tick) -> null);
        assertThrows(IllegalArgumentException.class, () -> nullShape.build(snapshot));
        NavWorldFactory wrongPos = new NavWorldFactory((v, tick) -> new NavBlock(new BlockPos(9, 9, 9),
                true, List.of(), false, false, false, false, false, false, "x"));
        assertThrows(IllegalArgumentException.class, () -> wrongPos.build(snapshot));
        NavWorldFactory throwsRaw = new NavWorldFactory((v, tick) -> {
            throw new IllegalStateException("secret world coordinates");
        });
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> throwsRaw.build(snapshot));
        assertFalse(failure.getMessage().contains("secret"));
        assertTrue(failure.getMessage().contains("RTS-INT-007"));
    }
}
