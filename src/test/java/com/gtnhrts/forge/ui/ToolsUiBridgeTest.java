package com.gtnhrts.forge.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.nav.NavAabb;
import com.gtnhrts.rts.autocore.nav.NavBlock;
import com.gtnhrts.rts.automation.nav.world.NavPlanningFacade;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.ui.commander.ToolsPage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ToolsUiBridgeTest {
    private static final BlockPos ORE = new BlockPos(5, 63, 0);
    private static final Clock CLOCK = new Clock() {
        public long epochMillis() { return 0; }
        public long monotonicNanos() { return 0; }
    };

    @Test void exposedOreOnlyAndRealApproachPlanner() {
        var world = snapshot(false);
        var blocks = ToolsUiBridge.inspect(world, false, null, null, 1);
        assertEquals(121, blocks.targets().size());
        assertEquals(new BlockPos(0, 63, 0), blocks.targets().get(0).pos());
        var ores = ToolsUiBridge.inspect(world, true, null, null, 1);
        assertEquals(1, ores.targets().size(), "fully enclosed diamond ore must not appear");
        var target = ores.targets().get(0);
        assertEquals(ORE, target.pos());
        assertEquals(BlockFace.UP, target.face());
        assertNull(ores.route());
        var planner = new NavPlanningFacade(CLOCK, (b, tick) -> new NavBlock(b.pos(), true,
                b.passable() ? List.of() : List.of(new NavAabb(0, 0, 0, 1, 1, 1)),
                false, false, false, false, false, b.blocksSight(), b.blockId()));
        var path = ToolsUiBridge.inspect(world, true, target, planner, 4).route();
        assertEquals(NavigationStatus.PLANNED, path.status(), path.diagnosticCode());
        assertEquals(4, path.generation());
        assertTrue(path.nodes().size() > 1);
        assertEquals(world.player().feet(), path.nodes().get(0).pos());
        assertEquals(path.standingSpot().feet(), path.nodes().get(path.nodes().size() - 1).pos());
        assertEquals(ORE, path.target().pos().pos());
    }

    @Test void partialObservationsAndChangedTargetsNeverCompileRoutes() {
        var planner = new NavPlanningFacade(CLOCK, (b, tick) -> { throw new AssertionError("unexpected compile"); });
        var world = snapshot(false);
        var target = ToolsUiBridge.inspect(world, true, null, null, 1).targets().get(0);
        var changed = new ToolsPage.Target(ORE, target.block(), "m1", target.face());
        assertNull(ToolsUiBridge.inspect(world, true, changed, planner, 1).route());
        var partial = ToolsUiBridge.inspect(snapshot(true), true, target, planner, 1);
        assertTrue(partial.partial());
        assertTrue(partial.targets().isEmpty(), "unloaded neighbour is not an exposed face");
        assertNull(partial.route());
    }

    private static WorldSnapshot snapshot(boolean partial) {
        var obs = new Observation(12, 3, "test", partial ? Confidence.UNKNOWN : Confidence.OBSERVED);
        var player = new PlayerView(new WorldPos(0, new BlockPos(0, 65, 0)), new WorldPos(0, new BlockPos(0, 64, 0)),
                BlockFace.EAST, true, false, 0);
        var blocks = new ArrayList<BlockView>();
        for (int x = -5; x <= 5; x++) for (int z = -5; z <= 5; z++) for (int y = 59; y <= 69; y++) {
            var pos = new BlockPos(x, y, z);
            boolean air = y > 63;
            boolean loaded = !(partial && pos.equals(new BlockPos(5, 64, 0)));
            String id = pos.equals(ORE) ? "gregtech:gt.blockores" : pos.equals(new BlockPos(1, 61, 1))
                    ? "minecraft:diamond_ore" : air ? "minecraft:air" : "minecraft:stone";
            blocks.add(new BlockView(pos, loaded ? id : "", "m0", loaded, air, !air, !air, !air, air, Set.of(), obs));
        }
        return new WorldSnapshot(3, 0, 12, obs, player, blocks, List.of());
    }
}
