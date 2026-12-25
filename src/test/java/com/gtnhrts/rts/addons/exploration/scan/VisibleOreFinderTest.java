package com.gtnhrts.rts.addons.exploration.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.exploration.OreVision;
import com.gtnhrts.rts.api.exploration.OreVision.VisibleOre;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class VisibleOreFinderTest {

    private static final BlockPos ORE_POS = new BlockPos(0, 64, 0);
    private static final ScanScope SEARCH_BOX = ScanScope.of(-2, 60, -2, 2, 68, 2);

    @Test
    void exposesOnlyLoadedNonOpaqueNeighbourFacesAndNeverLookThroughAWall() {
        List<BlockView> blocks = List.of(
                ScanFixtures.ore(ORE_POS, ScanFixtures.ORE),
                ScanFixtures.air(new BlockPos(0, 65, 0)),
                ScanFixtures.air(new BlockPos(1, 64, 0)),
                ScanFixtures.glass(new BlockPos(-1, 64, 0)),
                ScanFixtures.stone(new BlockPos(0, 63, 0)),
                ScanFixtures.stone(new BlockPos(0, 64, -1)),
                ScanFixtures.unloaded(new BlockPos(0, 64, 1)));
        WorldSnapshot snapshot = ScanFixtures.snapshot(0, 40, 7, blocks);
        VisibleOreFinder finder = new VisibleOreFinder(ScanFixtures.IRON_ORE);
        List<VisibleOre> visible = finder.visibleOres(snapshot, SEARCH_BOX);

        assertEquals(1, visible.size());
        VisibleOre ore = visible.get(0);
        assertEquals(ORE_POS, ore.pos());
        assertEquals(ScanFixtures.ORE, ore.oreKey());
        assertEquals(Set.of(BlockFace.UP, BlockFace.EAST, BlockFace.WEST), ore.exposedFaces());
        assertEquals(ScanFixtures.observation(), ore.observation());
        assertEquals(visible, finder.visibleOres(snapshot, SEARCH_BOX));
    }

    @Test
    void fullyWalledOrMissingNeighbourOreIsNeverVisible() {
        List<BlockView> surrounded = new ArrayList<>();
        surrounded.add(ScanFixtures.ore(ORE_POS, ScanFixtures.ORE));
        surrounded.add(ScanFixtures.stone(new BlockPos(0, 65, 0)));
        surrounded.add(ScanFixtures.stone(new BlockPos(0, 63, 0)));
        surrounded.add(ScanFixtures.stone(new BlockPos(0, 64, 1)));
        surrounded.add(ScanFixtures.stone(new BlockPos(0, 64, -1)));
        surrounded.add(ScanFixtures.stone(new BlockPos(1, 64, 0)));
        surrounded.add(ScanFixtures.stone(new BlockPos(-1, 64, 0)));
        VisibleOreFinder finder = new VisibleOreFinder(ScanFixtures.IRON_ORE);
        assertTrue(finder.visibleOres(ScanFixtures.snapshot(0, 40, 7, surrounded), SEARCH_BOX).isEmpty());

        BlockPos blindOre = new BlockPos(4, 64, 4);
        WorldSnapshot alone = ScanFixtures.snapshot(0, 40, 7, List.of(ScanFixtures.ore(blindOre, ScanFixtures.ORE)));
        assertTrue(finder.visibleOres(alone, SEARCH_BOX).isEmpty());
        BlockView unloadedOre = new BlockView(ORE_POS, ScanFixtures.ORE, "0", false, false, false, true,
                false, false, Set.of("rts:unloaded"), ScanFixtures.observation());
        assertTrue(finder.visibleOres(ScanFixtures.snapshot(0, 40, 7, List.of(
                unloadedOre, ScanFixtures.air(new BlockPos(0, 65, 0)))), SEARCH_BOX).isEmpty());
    }

    @Test
    void resultsAreStableSortedAndLimitedToTheRequestedBoxAndOreMatcher() {
        BlockPos first = new BlockPos(0, 64, 0);
        BlockPos second = new BlockPos(1, 64, 0);
        BlockPos third = new BlockPos(10, 64, 0);
        WorldSnapshot snapshot = ScanFixtures.snapshot(0, 40, 7, List.of(
                ScanFixtures.ore(second, ScanFixtures.ORE),
                ScanFixtures.air(new BlockPos(1, 65, 0)),
                ScanFixtures.ore(third, ScanFixtures.ORE),
                ScanFixtures.air(new BlockPos(10, 65, 0)),
                ScanFixtures.ore(first, ScanFixtures.ORE),
                ScanFixtures.air(new BlockPos(0, 65, 0)),
                ScanFixtures.ore(new BlockPos(2, 64, 0), "gt:copper_ore"),
                ScanFixtures.air(new BlockPos(2, 65, 0))));
        VisibleOreFinder finder = new VisibleOreFinder(ScanFixtures.IRON_ORE);
        List<VisibleOre> visible = finder.visibleOres(snapshot,
                ScanScope.of(-1, 60, -1, 2, 68, 1));

        assertEquals(List.of(first, second), visible.stream().map(VisibleOre::pos).toList());
        assertTrue(visible.stream().allMatch(ore -> ore.oreKey().equals(ScanFixtures.ORE)));
        assertTrue(visible.stream().noneMatch(ore -> ore.pos().equals(third)));
        assertEquals(List.of(BlockFace.UP), visible.get(0).exposedFaces().stream().toList());

        VisibleOreFinder copperOnly = new VisibleOreFinder(block -> "gt:copper_ore".equals(block.blockId()));
        assertEquals(List.of(new BlockPos(2, 64, 0)), copperOnly.visibleOres(snapshot,
                ScanScope.of(-1, 60, -1, 2, 68, 1)).stream().map(VisibleOre::pos).toList());
        assertTrue(finder.visibleOres(snapshot, ScanScope.at(new BlockPos(50, 64, 50))).isEmpty());
    }

    @Test
    void visibleOreRequiresAtLeastOneExposedFace() {
        assertThrows(IllegalArgumentException.class,
                () -> new OreVision.VisibleOre(ORE_POS, ScanFixtures.ORE, Set.of(), ScanFixtures.observation()));
    }

}
