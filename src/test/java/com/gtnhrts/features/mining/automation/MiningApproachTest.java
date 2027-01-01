package com.gtnhrts.features.mining.automation;

import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MiningApproachTest {
    @Test void dropsUseReachableCellsAroundTheActualLandingPoint() {
        var pos = new BlockPos3(-3, 65, 8);
        var goal = Goals.pickup(pos, -2.95, 8.5);
        assertTrue(goal.isInGoal(pos));
        assertTrue(goal.isInGoal(-4, 65, 8));
        assertTrue(goal.isInGoal(-3, 65, 9));
        assertFalse(goal.isInGoal(-2, 65, 8));
        assertFalse(goal.isInGoal(-3, 66, 8));
    }

    private static final MiningApproach.Terrain HILL = new MiningApproach.Terrain() {
        public int travelY(int x, int z) { return 70; }
        public int surfaceY(int x, int z) { return 70; }
        public boolean usableShaftFloor(int x, int y, int z) { return true; }
    };

    @Test
    void tightEntranceCanUseItsNeighbourAfterOneColumnFails() {
        MiningApproach route = new MiningApproach(0,2,0,1,40);
        BlockPos3 feet = new BlockPos3(-4,70,0);
        assertTrue(route.select(feet,HILL));
        assertEquals(new BlockPos3(0,70,0),route.target);
        assertTrue(route.tryTunnel());
        assertTrue(route.select(feet,HILL));
        route.reject();
        assertTrue(route.select(feet,HILL));
        assertEquals(new BlockPos3(1,70,0),route.target);
        route.reject();
        assertFalse(route.select(feet,HILL));
    }

    @Test
    void staircaseDoesNotStartWhenOnlyAnIntermediateFloorIsSafe() {
        MiningApproach.Terrain cave = new MiningApproach.Terrain() {
            public int travelY(int x, int z) { return 40; }
            public int surfaceY(int x, int z) { return 80; }
            public boolean usableShaftFloor(int x, int y, int z) { return y == 43; }
        };
        MiningApproach route = new MiningApproach(0,4,0,4,51);
        BlockPos3 feet = new BlockPos3(1,40,1);
        assertTrue(route.select(feet,cave));
        route.arrived();
        assertFalse(route.select(feet,cave));
        assertNull(route.target);
    }

    @Test
    void opensAHorizontalTunnelWhenTheVeinHasNoOpenEntrance() {
        MiningApproach.Terrain stone = new MiningApproach.Terrain() {
            public int travelY(int x, int z) { return -1; }
            public int surfaceY(int x, int z) { return 80; }
            public int tunnelY(int x, int z) { return z == 4 ? 42 : -1; }
            public boolean usableShaftFloor(int x, int y, int z) { return true; }
        };
        MiningApproach route = new MiningApproach(50, 60, 0, 10, 36);
        BlockPos3 feet = new BlockPos3(0,42,4);
        assertTrue(route.select(feet, stone));
        assertEquals(MiningApproach.Leg.ENTRY, route.leg);
        assertTrue(route.digging());
        assertTrue(route.tunnelBounds().contains(12,43,4));
        assertFalse(route.tunnelBounds().contains(12,41,4));
        assertFalse(route.tunnelBounds().contains(12,42,18));
        BlockPos3 entry = route.target;
        route.arrived();
        assertTrue(route.select(entry, stone));
        assertEquals(MiningApproach.Leg.DESCEND, route.leg);
        assertNull(route.tunnelBounds());
    }

    @Test
    void unreachableWalkingEntranceGetsOneDiggingAttemptBeforeChangingEntrance() {
        MiningApproach route = new MiningApproach(0,12,0,12,40);
        BlockPos3 feet = new BlockPos3(-5,70,3);
        assertTrue(route.select(feet,HILL));
        BlockPos3 first = route.target;
        assertFalse(route.digging());
        assertTrue(route.tryTunnel());
        assertTrue(route.select(feet,HILL));
        assertEquals(first,route.target);
        assertTrue(route.digging());
        assertFalse(route.tryTunnel());
        route.reject();
        assertTrue(route.select(feet,HILL));
        assertNotEquals(first,route.target);
        assertFalse(route.digging());
    }

    @Test
    void distantLoadedVeinGetsOneEntranceGoalAndNeverClimbsIntoAir() {
        MiningApproach route = new MiningApproach(595,610,-700,-685,84);
        BlockPos3 feet = new BlockPos3(594,68,-647);
        assertTrue(route.select(feet,HILL));
        assertEquals(MiningApproach.Leg.ENTRY,route.leg);
        assertEquals(70,route.target.y);
        assertTrue(route.entry.x >= 595 && route.entry.z < -685);
        BlockPos3 entry = route.entry;
        route.arrived();
        assertTrue(route.select(entry,HILL));
        assertTrue(route.ready);
    }

    @Test
    void failedShaftAndOscillatingApproachSelectAnotherEntrance() {
        MiningApproach route = new MiningApproach(0,20,0,20,40);
        BlockPos3 feet = new BlockPos3(-2,70,8);
        assertTrue(route.select(feet,HILL));
        BlockPos3 entry = route.entry;
        boolean stalled = false;
        for (int i=0;i<310;i++) stalled = route.stalled(feet.offset(i%2,0,0),0);
        assertTrue(stalled);
        route.arrived();
        assertTrue(route.select(entry,HILL));
        assertEquals(MiningApproach.Leg.DESCEND,route.leg);
        assertEquals(62,route.target.y);
        route.reject();
        assertTrue(route.select(entry,HILL));
        assertEquals(MiningApproach.Leg.ENTRY,route.leg);
        assertTrue(route.entry.dist(entry) >= 3);
        assertFalse(route.ready);
    }

    @Test
    void undergroundArrivalCanAscendInsideTheVein() {
        MiningApproach.Terrain cave = new MiningApproach.Terrain() {
            public int travelY(int x,int z) { return 40; }
            public int surfaceY(int x,int z) { return 92; }
            public boolean usableShaftFloor(int x,int y,int z) { return true; }
        };
        MiningApproach route = new MiningApproach(0,5,0,5,63);
        BlockPos3 feet = new BlockPos3(1,40,1);
        assertTrue(route.select(feet,cave));
        assertEquals(MiningApproach.Leg.ENTRY,route.leg);
        route.arrived();
        assertTrue(route.select(feet,cave));
        assertEquals(MiningApproach.Leg.ASCEND,route.leg);
        assertEquals(63,route.target.y);
        assertTrue(route.target.x < 5 && route.target.z < 5);
    }
    @Test
    void targetsTheDistantEntranceEvenWhenACloserBankIsAvailable() {
        MiningApproach.Terrain river = new MiningApproach.Terrain() {
            public int travelY(int x, int z) { return x >= 42 ? 64 : -1; }
            public int surfaceY(int x, int z) { return 64; }
            public boolean usableShaftFloor(int x, int y, int z) { return true; }
        };
        MiningApproach route = new MiningApproach(175, 185, 0, 10, 40);
        assertTrue(route.select(new BlockPos3(0, 64, 2), river));
        assertEquals(MiningApproach.Leg.ENTRY, route.leg);
        assertEquals(new BlockPos3(175, 64, 2), route.target);
    }

    @Test
    void leavingTheShaftAtWorkingHeightRequiresEnteringTheVeinAgain() {
        MiningApproach route = new MiningApproach(0, 20, 0, 20, 62);
        BlockPos3 feet = new BlockPos3(0, 70, 10);
        assertTrue(route.select(feet, HILL));
        route.arrived();
        assertTrue(route.select(feet, HILL));
        route.onLand(new BlockPos3(-3, 62, 10));
        assertTrue(route.select(new BlockPos3(-3, 62, 10), HILL));
        assertFalse(route.ready);
        assertEquals(MiningApproach.Leg.ENTRY, route.leg);
    }

    @Test void deepVeinUsesBoundedStairsWithActualLandings() {
        var terrain = new MiningApproach.Terrain() {
            public int travelY(int x, int z) { return 89; }
            public int surfaceY(int x, int z) { return 89; }
            public boolean usableShaftFloor(int x, int y, int z) { return y != 81 && x != 3; }
        };
        var route = new MiningApproach(0, 10, 0, 9, 41);
        var feet = new BlockPos3(2,89,1);
        assertTrue(route.select(feet, terrain));
        route.arrived();
        int segments = 0;
        while (feet.y > 41) {
            assertTrue(route.select(feet, terrain));
            assertFalse(route.ready);
            var target = route.target;
            assertTrue(target.y >= 41 && feet.y > target.y && feet.y - target.y <= 8);
            assertTrue(target.x >= 0 && target.x < 10 && target.z >= 0 && target.z < 9);
            assertTrue(target.x != feet.x || target.z != feet.z);
            assertTrue(terrain.usableShaftFloor(target.x, target.y, target.z));
            assertTrue(++segments <= 10);
            feet = target;
            route.arrived();
        }
        assertTrue(route.select(feet, terrain));
        assertTrue(route.ready);
        assertNull(route.target);
    }

    @Test void failedDirectDescentShortensThenStopsWithoutProgress() {
        var route = new MiningApproach(0,12,0,12,63);
        var feet = new BlockPos3(1,70,1);
        assertTrue(route.select(feet, HILL));
        route.arrived();
        for (int i = 0; i < 4; i++) {
            assertTrue(route.select(feet, HILL));
            if (i == 0) assertEquals(63, route.target.y);
            else assertTrue(route.target.y > 63);
            assertEquals(i < 3, route.retryDescent(feet));
        }
        assertTrue(route.exhausted());
        assertFalse(route.select(feet, HILL));
    }

    @Test void realDepthProgressRenewsRetryBudget() {
        var route = new MiningApproach(0,12,0,12,40);
        var feet = new BlockPos3(1,70,1);
        assertTrue(route.select(feet, HILL));
        route.arrived();
        for (int i = 0; i < 6; i++) {
            assertTrue(route.select(feet, HILL));
            if (i == 3) {
                feet = route.target;
                route.arrived();
            } else assertTrue(route.retryDescent(feet));
        }
        assertFalse(route.exhausted());
    }

    @Test void searchOnlyMovesEligibleMainInventoryToolsWhenHotbarCannotHarvest() {
        assertEquals(-1, OreMiningController.spareTool(false, i -> i == 8 || i == 9));
        assertEquals(9, OreMiningController.spareTool(true, i -> i == 8 || i == 9));
        assertEquals(35, OreMiningController.spareTool(true, i -> i == 35));
        assertEquals(-1, OreMiningController.spareTool(true, i -> i == 36));
    }

    @Test void repeatedSearchForSameLandingCannotResetStallTimer() {
        var route = new MiningApproach(0,12,0,12,40);
        var feet = new BlockPos3(1,70,1);
        assertTrue(route.select(feet, HILL));
        route.arrived();
        for (int i = 0; i < 300; i++) {
            assertTrue(route.select(feet, HILL));
            assertFalse(route.stalled(feet, 0));
        }
        assertTrue(route.stalled(feet, 0));
        assertTrue(route.retryDescent(feet));
        assertTrue(route.select(feet, HILL));
        assertFalse(route.stalled(feet, 0));
    }
}
