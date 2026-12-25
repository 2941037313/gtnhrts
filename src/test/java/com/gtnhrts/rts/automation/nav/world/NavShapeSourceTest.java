package com.gtnhrts.rts.automation.nav.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.nav.NavAabb;
import com.gtnhrts.rts.autocore.nav.NavBlock;
import com.gtnhrts.rts.autocore.nav.NavShapeSource;
import com.gtnhrts.rts.autocore.nav.NavWorld;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Headless shape-port tests. Real Forge Block/AxisAlignedBB geometry is compiled and present in
 * MinecraftNavShapeSource, but cannot be initialized/run in this pure JVM harness.
 */
final class NavShapeSourceTest {
    private static final Observation OBS = new Observation(5L, 7L, "test", Confidence.OBSERVED);
    private static final BlockPos POS = new BlockPos(4, 64, 6);

    private static BlockView view(boolean loaded, String id) {
        return new BlockView(POS, id, "m0", loaded, true, true, false, true, true, Set.of(), OBS);
    }

    @Test
    void realMinecraftShapeSourceNeverTouchesWorldForUnloadedOrFailedSnapshotCell() {
        MinecraftNavShapeSource source = new MinecraftNavShapeSource();
        NavBlock unknown = source.shapeOf(view(false, "rts:unloaded"), 0L);
        assertEquals(POS, unknown.pos());
        assertFalse(unknown.loaded(), "unloaded snapshot placeholder is unknown, never air");
        assertTrue(unknown.collision().isEmpty(), "no collision boxes are invented for an unloaded cell");
        assertFalse(unknown.passableAir());
        assertEquals("rts:unloaded", unknown.blockId());
        assertThrows(IllegalArgumentException.class, () -> source.shapeOf(null, 0L));
        assertThrows(IllegalArgumentException.class, () -> new MinecraftNavShapeSource(null));
    }

    @Test
    void liveFactoriesAreConstructibleWithoutTouchingMinecraftState() {
        assertNotNull(NavWorldFactory.live());
        assertNotNull(NavPlanningFacade.live(new com.gtnhrts.rts.core.runtime.Clock() {
            @Override public long epochMillis() { return 0L; }
            @Override public long monotonicNanos() { return 0L; }
        }));
    }

    @Test
    void injectedShapePortIsSourceOfBoxesNotBlockIdAndFlagsArePreserved() {
        BlockView view = view(true, "arbitrary:not-guessed-from-name");
        NavShapeSource port = (v, tick) -> {
            assertEquals(23L, tick);
            return new NavBlock(v.pos(), true, List.of(new NavAabb(0, 0, 0, 1, 0.5, 1)),
                    false, false, false, false, false, true, v.blockId());
        };
        NavBlock shape = port.shapeOf(view, 23L);
        assertEquals(0.5, shape.collision().get(0).maxY());
        assertTrue(shape.blocksSight());
        assertFalse(shape.ladder());
        assertFalse(shape.water());
        assertThrows(UnsupportedOperationException.class, () -> shape.collision().clear());
    }
}
