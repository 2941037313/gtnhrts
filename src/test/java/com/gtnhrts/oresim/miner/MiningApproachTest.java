package com.gtnhrts.oresim.miner;

import com.gtnhrts.baritone.api.BlockPos3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MiningApproachTest {
    private static final MiningApproach.Terrain HILL = new MiningApproach.Terrain() {
        public int travelY(int x, int z) { return 70; }
        public int surfaceY(int x, int z) { return 70; }
        public boolean usableShaftFloor(int x, int y, int z) { return true; }
    };

    @Test
    void distantHighVeinUsesGroundWaypointsAndNeverClimbsIntoAir() {
        MiningApproach route = new MiningApproach(595,610,-700,-685,84);
        BlockPos3 feet = new BlockPos3(594,68,-647);
        assertTrue(route.select(feet,HILL));
        assertEquals(MiningApproach.Leg.TRAVEL,route.leg);
        assertEquals(70,route.target.y);
        assertTrue(route.target.z < feet.z);
        BlockPos3 waypoint = route.target;
        assertTrue(route.select(feet.offset(-3,6,0),HILL));
        assertEquals(waypoint,route.target);
        route.arrived();
        assertTrue(route.select(waypoint,HILL));
        assertEquals(MiningApproach.Leg.ENTRY,route.leg);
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
        assertEquals(48,route.target.y);
        assertTrue(route.target.x < 5 && route.target.z < 5);
    }
    @Test
    void usesFarBankWhenIntermediateWaypointIsUnderWater() {
        MiningApproach.Terrain river = new MiningApproach.Terrain() {
            public int travelY(int x, int z) { return x >= 42 ? 64 : -1; }
            public int surfaceY(int x, int z) { return 64; }
            public boolean usableShaftFloor(int x, int y, int z) { return true; }
        };
        MiningApproach route = new MiningApproach(75, 85, 0, 10, 40);
        assertTrue(route.select(new BlockPos3(0, 64, 2), river));
        assertEquals(MiningApproach.Leg.TRAVEL, route.leg);
        assertTrue(route.target.x >= 42);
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
}
