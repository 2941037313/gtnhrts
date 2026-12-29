package com.gtnhrts.building.power;

import com.gtnhrts.building.construction.AreaBox;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1锛歁inecraftPowerGrid 鐨勫垎绫?閭绘帴绂佸尯/绔彛鎵╂锛岀敤鍋?PowerGridView 鍋氭棤澶存祴璇曘€?*/
class MinecraftPowerGridTest {
    private static final class FakeView implements PowerGridView {
        final Map<BlockPos3, Cell> cells = new HashMap<>();
        final Map<BlockPos3, Integer> fronts = new HashMap<>();
        Cell defaultCell = Cell.AIR;

        FakeView set(int x, int y, int z, Cell c) {
            cells.put(new BlockPos3(x, y, z), c);
            return this;
        }

        FakeView front(int x, int y, int z, int dir) {
            fronts.put(new BlockPos3(x, y, z), dir);
            return this;
        }

        @Override
        public Cell cellAt(int x, int y, int z) {
            Cell c = cells.get(new BlockPos3(x, y, z));
            return c == null ? defaultCell : c;
        }

        @Override
        public int frontFacing(int x, int y, int z) {
            Integer f = fronts.get(new BlockPos3(x, y, z));
            return f == null ? -1 : f;
        }
    }

    private static List<BlockPos3> pts(BlockPos3... p) {
        return Arrays.asList(p);
    }

    @Test
    void classifiesAirDevicesCablesObstaclesAndUnloaded() {
        FakeView view = new FakeView()
                .set(0, 0, 0, PowerGridView.Cell.DEVICE)
                .set(2, 0, 0, PowerGridView.Cell.DEVICE)
                .set(1, 1, 0, PowerGridView.Cell.OBSTACLE)
                .set(1, -1, 0, PowerGridView.Cell.OTHER_CABLE)
                .set(1, 0, 1, PowerGridView.Cell.OUR_CABLE)
                .set(1, 0, -1, PowerGridView.Cell.UNLOADED);
        PowerGrid grid = MinecraftPowerGrid.build(view, new AreaBox(0, 0, 0, 2, 0, 0), 0, 0,
                pts(new BlockPos3(0, 0, 0)), pts(new BlockPos3(2, 0, 0)), null);

        assertEquals(PowerGrid.SOURCE, grid.kindAt(0, 0, 0));
        assertEquals(PowerGrid.SINK, grid.kindAt(2, 0, 0));
        assertEquals(PowerGrid.OPEN, grid.kindAt(1, 0, 0));
        assertEquals(PowerGrid.BLOCKED, grid.kindAt(1, 1, 0));
        assertEquals(PowerGrid.EXISTING_CABLE, grid.kindAt(1, -1, 0), "other cables are pre-existing cables");
        assertEquals(PowerGrid.EXISTING_CABLE, grid.kindAt(1, 0, 1), "our cables are pre-existing cables");
        assertEquals(PowerGrid.UNLOADED, grid.kindAt(1, 0, -1));
        assertEquals(PowerGrid.OPEN, grid.kindAt(0, 1, 0), "plain air is the only routable kind");
    }

    @Test
    void foreignMachineAndCableNeighboursAreHardHazardsButOwnEndpointsAreNot() {
        FakeView view = new FakeView()
                .set(0, 0, 0, PowerGridView.Cell.DEVICE)
                .set(4, 0, 0, PowerGridView.Cell.DEVICE)
                .set(2, 1, 0, PowerGridView.Cell.DEVICE)
                .set(2, 0, 1, PowerGridView.Cell.OTHER_CABLE)
                .set(3, 1, 0, PowerGridView.Cell.DEVICE)
                .front(2, 1, 0, PowerDirs.DOWN)
                .front(3, 1, 0, PowerDirs.DOWN);
        PowerGrid grid = MinecraftPowerGrid.build(view, new AreaBox(0, 0, 0, 4, 0, 0), 0, 0,
                pts(new BlockPos3(0, 0, 0)), pts(new BlockPos3(4, 0, 0)),
                pts(new BlockPos3(3, 1, 0)));

        int atMiddle = grid.hazardAt(new BlockPos3(2, 0, 0));
        assertTrue((atMiddle & PowerGrid.HAZARD_FOREIGN_MACHINE) != 0, "adjacent foreign GT machine is a hard hazard");
        assertTrue((atMiddle & PowerGrid.HAZARD_FOREIGN_CABLE) != 0, "adjacent existing cable is a hard hazard");
        assertTrue((atMiddle & PowerGrid.COST_FRONT) != 0, "cell in front of the foreign machine is a soft cost");

        int nearSource = grid.hazardAt(new BlockPos3(1, 0, 0));
        assertTrue((nearSource & PowerGrid.HARD_HAZARDS) == 0,
                "cells adjacent to our own source/sink must stay usable for the port connection");

        int nearFriendly = grid.hazardAt(new BlockPos3(3, 0, 0));
        assertTrue((nearFriendly & PowerGrid.HAZARD_FOREIGN_MACHINE) == 0,
                "friendly machines (same multiblock) must not block the port cell");
        assertTrue((nearFriendly & PowerGrid.HAZARD_FOREIGN_CABLE) == 0);
        assertTrue((nearFriendly & PowerGrid.COST_FRONT) != 0, "front face soft cost still applies to friendly machines");
        assertTrue((nearFriendly & PowerGrid.HARD_HAZARDS) == 0);
    }

    @Test
    void hazardsSeeMachinesJustOutsideTheGridBoundary() {
        FakeView view = new FakeView()
                .set(0, 0, 0, PowerGridView.Cell.DEVICE)
                .set(2, 0, 0, PowerGridView.Cell.DEVICE)
                .set(-2, 0, 0, PowerGridView.Cell.DEVICE);
        PowerGrid grid = MinecraftPowerGrid.build(view, new AreaBox(0, 0, 0, 2, 0, 0), 0, 0,
                pts(new BlockPos3(0, 0, 0)), pts(new BlockPos3(2, 0, 0)), null);
        // ports expand the grid to x=-1..3; the machine at x=-2 is outside but still a hazard neighbour.
        assertTrue(grid.inBounds(-1, 0, 0));
        assertTrue((grid.hazardAt(new BlockPos3(-1, 0, 0)) & PowerGrid.HAZARD_FOREIGN_MACHINE) != 0);
    }

    @Test
    void sourcesAndSinksOutsideTheBoxExpandTheGridWithAOneCellRing() {
        FakeView view = new FakeView()
                .set(10, 0, 0, PowerGridView.Cell.DEVICE)
                .set(1, 0, 0, PowerGridView.Cell.DEVICE);
        PowerGrid grid = MinecraftPowerGrid.build(view, new AreaBox(0, 0, 0, 2, 0, 0), 0, 0,
                pts(new BlockPos3(10, 0, 0)), pts(new BlockPos3(1, 0, 0)), null);
        assertEquals(0, grid.minX);
        assertEquals(11, grid.minX + grid.sizeX - 1);
        assertEquals(-1, grid.minY);
        assertEquals(1, grid.minY + grid.sizeY - 1);
        assertEquals(-1, grid.minZ);
        assertEquals(1, grid.minZ + grid.sizeZ - 1);
        assertEquals(PowerGrid.SOURCE, grid.kindAt(10, 0, 0));
        assertEquals(PowerGrid.SINK, grid.kindAt(1, 0, 0));
        assertTrue(grid.inBounds(11, 0, 0), "ring cell next to an out-of-box source must be in the grid");
        assertEquals(PowerGrid.OPEN, grid.kindAt(11, 0, 0));
        assertEquals(PowerGrid.OPEN, grid.kindAt(9, 0, 0));
    }

    @Test
    void marginsExpandTheBoxHorizontallyAndVertically() {
        PowerGrid grid = MinecraftPowerGrid.build(new FakeView(), new AreaBox(0, 0, 0, 0, 0, 0), 2, 1,
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(), null);
        assertEquals(-2, grid.minX);
        assertEquals(-1, grid.minY);
        assertEquals(-2, grid.minZ);
        assertTrue(grid.inBounds(2, 1, 2));
        assertFalse(grid.inBounds(-3, 0, 0));
        assertFalse(grid.inBounds(0, 2, 0));
        assertEquals(PowerGrid.OPEN, grid.kindAt(-2, -1, -2));
    }

    @Test
    void unloadedCellsAreNeverOpenAndEndpointsOverrideTheirKind() {
        FakeView view = new FakeView();
        view.defaultCell = PowerGridView.Cell.UNLOADED;
        // source cell reports AIR but is still forced to SOURCE by the caller's endpoint list.
        view.set(0, 0, 0, PowerGridView.Cell.AIR);
        PowerGrid grid = MinecraftPowerGrid.build(view, new AreaBox(0, 0, 0, 2, 0, 0), 0, 0,
                pts(new BlockPos3(0, 0, 0)), pts(new BlockPos3(2, 0, 0)), null);
        assertEquals(PowerGrid.SOURCE, grid.kindAt(0, 0, 0));
        assertEquals(PowerGrid.SINK, grid.kindAt(2, 0, 0));
        assertEquals(PowerGrid.UNLOADED, grid.kindAt(1, 0, 0));
        assertEquals(PowerGrid.UNLOADED, grid.kindAt(-1, 0, 0));
        assertNotEquals(PowerGrid.OPEN, grid.kindAt(1, 0, 0));
    }

    @Test
    void nullViewEntriesAreTreatedAsUnloaded() {
        PowerGridView nulls = new PowerGridView() {
            @Override
            public Cell cellAt(int x, int y, int z) {
                return null;
            }
        };
        PowerGrid grid = MinecraftPowerGrid.build(nulls, new AreaBox(0, 0, 0, 0, 0, 0), 0, 0,
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(), null);
        assertEquals(PowerGrid.UNLOADED, grid.kindAt(0, 0, 0));
    }
}
