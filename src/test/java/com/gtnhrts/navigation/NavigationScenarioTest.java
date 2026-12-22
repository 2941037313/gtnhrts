package com.gtnhrts.navigation;

import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.navigation.pathing.MoveType;
import com.gtnhrts.navigation.pathing.PathExecutor;
import com.gtnhrts.navigation.pathing.PathResult;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NavigationScenarioTest {
    private static final BlockPos3 START = new BlockPos3(0,86,0);

    private static PathResult route(FactoryWorld world, BlockPos3 start, Goal goal) {
        return new AStarPathFinder(start,goal,world).calculate(500,1000,Map.of(),true).orElseThrow();
    }

    @Test void machineDirectlyOverCeilingRequiresTheUpperFloor() {
        FactoryWorld world = new FactoryWorld(89,true);
        var bus = new BlockPos3(1,89,0);
        for (var goal : List.of(Goals.getToBlock(bus), new Goals.GoalAdjacentBlock(bus),
                Goals.composite(List.of(Goals.getToBlock(bus),Goals.block(bus.offset(1,0,0)))))) {
            assertTrue(goal.isInGoal(START));
            var path = route(world,START,goal);
            assertEquals(89,path.dest().y);
            assertTrue(path.moves.contains(MoveType.ELEVATOR_UP));
            var exec = new PathExecutor(path,false,false,false,world);
            assertFalse(exec.hasReachedGoal(START));
            assertTrue(exec.hasReachedGoal(path.dest()));
        }
    }

    @Test void continuousWallRequiresWalkingAroundIt() {
        var world = new FactoryWorld(100,false) {
            @Override protected boolean solid(int x,int y,int z) {
                return super.solid(x,y,z) || (x == 1 && Math.abs(z) < 2 && y >= 86 && y <= 89);
            }
        };
        var path = route(world,START,Goals.getToBlock(new BlockPos3(3,86,0)));
        assertTrue(path.positions.stream().anyMatch(p -> Math.abs(p.z) >= 2));
        assertNotEquals(START,path.dest());
    }

    @Test void rangeGoalMustLeaveDoorwayEvenWhenStartingInsideIt() {
        var world = new FactoryWorld(100,false) {
            @Override public boolean isDoorOrGate(int x,int y,int z) { return x == 0 && y == 87 && z == 0; }
        };
        var goal = Goals.near(START.offset(2,0,0),2);
        var path = route(world,START,goal);
        var exec = new PathExecutor(path,false,false,false,world);
        assertFalse(exec.hasReachedGoal(START));
        assertTrue(exec.hasReachedGoal(path.dest()));
        assertNotEquals(START,path.dest());
        assertEquals(START,route(world,START,Goals.block(START)).dest());
    }

    @Test void verticalRoundTripRequiresRealConnectionBetweenLayers() {
        var bus = new BlockPos3(6,103,0);
        var chest = new BlockPos3(-2,86,0);
        var world = new FactoryWorld(103,true);
        var up = route(world,START,new Goals.GoalAdjacentBlock(bus));
        assertEquals(103,up.dest().y);
        assertTrue(up.moves.contains(MoveType.ELEVATOR_UP));
        var down = route(world,up.dest(),Goals.getToBlock(chest));
        assertEquals(86,down.dest().y);
        assertTrue(down.moves.contains(MoveType.ELEVATOR_DOWN));
        var sealed = new FactoryWorld(103,false);
        assertTrue(new AStarPathFinder(START,new Goals.GoalAdjacentBlock(bus),sealed)
                .calculate(500,1000,Map.of(),true).isEmpty());
    }

    @Test void farAwayTargetCannotOverflowIntoInteractionRange() {
        for (int distance : new int[]{46341,65536}) {
            var target = START.offset(distance,0,0);
            assertFalse(Goals.getToBlock(target).isInGoal(START));
            assertFalse(Goals.near(target,2).isInGoal(START));
        }
    }
}
