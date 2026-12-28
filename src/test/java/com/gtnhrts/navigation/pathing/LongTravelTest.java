package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.FactoryWorld;
import com.gtnhrts.navigation.FlightZone;
import com.gtnhrts.navigation.MovementStrategy;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.navigation.MovementStrategy.*;
import static com.gtnhrts.navigation.pathing.PathResult.Transition.*;
import static org.junit.jupiter.api.Assertions.*;

class LongTravelTest {
    private static final BlockPos3 START = new BlockPos3(-719,83,-185);
    private static final BlockPos3 END = new BlockPos3(1000,83,1000);

    /** 每次预取时视野以玩家当前所在位置为中心，不能提前看见终点。 */
    private static class Landscape extends FactoryWorld {
        final BlockPos3 center;
        final int radius;
        Landscape(BlockPos3 center, int radius) {
            super(83,false);
            this.center = center;
            this.radius = radius;
        }
        public boolean isLoaded(int x,int z) {
            return Math.abs(x-center.x) <= radius && Math.abs(z-center.z) <= radius;
        }
        public int surfaceHeight(int x,int z) { return 83; }
        protected boolean solid(int x,int y,int z) { return y < surfaceHeight(x,z); }
        public boolean isPlainFloor(int x,int y,int z) {
            return isLoaded(x,z) && y == surfaceHeight(x,z) && !solid(x,y,z) && !isDoorway(x,y,z);
        }
    }

    private static PathResult route(Landscape world, BlockPos3 from, Goal goal, MovementStrategy mode,
                                    boolean flying, FlightZone... zones) {
        var flight = mode == WALK ? null : new FlightPlan(world,from,mode,flying,true,List.of(zones),null);
        return new AStarPathFinder(from,goal,world,null,flight).calculate(1500,4000).orElseThrow();
    }

    @Test void longDistanceTracksTheBearingAndSplicesBeforeTheLoadedEdge() {
        for (var mode : List.of(WALK, SMART, FLIGHT)) {
            var goal = Goals.block(END);
            var world = new Landscape(START,144);
            var path = route(world,START,goal,mode,false);
            if (mode != WALK) {
                assertEquals(TAKE_OFF, path.transition);
                var after = new PathExecutor(path,false,false,false,world).afterTakeoff(START.offset(0,2,0));
                assertNotNull(after);
                path = after.getPath();
                assertEquals(128,path.dest().y);
            }
            assertEquals(START.x + 132, path.dest().x);
            assertEquals(START.z + 91, path.dest().z);
            int joins = 0;
            while (!path.reachedGoal) {
                assertTrue(++joins < 40, "no progress");
                assertSame(goal,path.goal);
                assertNotNull(path.cruise);
                assertEquals(NONE,path.transition);
                assertEquals(mode == WALK ? 83 : 128, path.dest().y);
                assertFalse(path.needsContinuation(0,.8));
                int index = path.moves.size() - 24;
                assertTrue(path.needsContinuation(index,.8));
                world = new Landscape(path.positions.get(index),144);
                var next = route(world,path.dest(),goal,mode,mode != WALK);
                assertEquals(path.dest(),next.start());
                assertTrue(next.dest().distSq(END) < path.dest().distSq(END));
                assertNotNull(path.forwardAim(next));
                assertTrue(path.atJoin(path.dest().offset(1,0,1),true));
                assertFalse(path.atJoin(path.dest().offset(0,0,-3),true));
                assertFalse(path.atJoin(path.dest().offset(1,1,1),true));
                path = next;
            }
            assertTrue(joins >= 10);
            assertEquals(END,path.dest());
            assertFalse(path.needsContinuation(path.moves.size()-1,1.5));
            if (mode != WALK) assertEquals(128,path.positions.get(path.cruise.last()).y);
        }
    }

    @Test void routeOverHighRidgeAndNoFlyFactoryStaysHighUntilDryLanding() {
        var origin = new BlockPos3(0,83,0);
        var factory = new FlightZone("roof",22,82,-5,46,135,5,true);
        var world = new Landscape(origin,170) {
            public int surfaceHeight(int x,int z) { return x > 60 && x < 75 ? 138 : 83; }
            public boolean isWater(int x,int y,int z) { return x == 150 && z == 0 && y == 83; }
        };
        var ground = new Goals.GroundNear(150,0,2);
        var air = route(world,origin,ground,FLIGHT,false,factory).afterTakeoff;
        assertNotNull(air);
        assertTrue(air.reachedGoal);
        assertFalse(air.cruise.riseClear());
        assertTrue(air.positions.get(air.cruise.first()).y > 138);
        for (var p : air.positions) {
            assertFalse(world.solid(p.x,p.y,p.z));
            assertFalse(FlightZone.contains(List.of(factory),p.x,p.y,p.z));
        }
        assertEquals(83,air.dest().y);
        assertFalse(ground.canFinishAt(world,air.dest(),false));
        assertTrue(ground.canFinishAt(world,air.dest(),true));
        assertFalse(ground.canFinishAt(world,air.dest().offset(0,42,0),true));
    }

    @Test void groundAndStrictRoutesNeverMistakeTheIntermediatePointForArrival() {
        var world = new Landscape(START,18);
        var ground = new Goals.GroundNear(END.x,END.z,3);
        var flight = route(world,START,ground,SMART,false).afterTakeoff;
        assertNotNull(flight);
        assertFalse(flight.reachedGoal);
        assertFalse(ground.canStopAt(world,flight.dest()));
        assertSame(ground, flight.goal);
        assertTrue(new AStarPathFinder(START,ground,world).calculate(300,600,Map.of(),true).isEmpty());
    }

    @Test void obstructedWalkFindsAWayAroundTheWallInsteadOfAimingAtTheChunkCorner() {
        var world = new Landscape(START,52) {
            protected boolean solid(int x,int y,int z) {
                return super.solid(x,y,z) || x == START.x + 9 && z <= START.z + 10 && z >= START.z - 9 && y < 90;
            }
        };
        var path = route(world,START,Goals.block(END),WALK,false);
        assertFalse(path.reachedGoal);
        assertTrue(path.positions.stream().noneMatch(p -> world.solid(p.x,p.y,p.z)));
        assertEquals(START.x + 44, path.dest().x);
        assertEquals(START.z + 30, path.dest().z);
        assertNull(path.cruise);
    }

    @Test void onlyAlignedUninterruptedCruisesSteerAcrossTheirJoint() {
        var start = new BlockPos3(0,83,0);
        var goal = Goals.block(new BlockPos3(-900,83,-200));
        var leg = route(new Landscape(start,70),start,goal,WALK,false);
        var nextWorld = new Landscape(leg.dest(),80);
        var next = route(nextWorld,leg.dest(),goal,WALK,false);
        var exec = new PathExecutor(leg, false, false, false, nextWorld);
        assertFalse(exec.atJoin(leg.dest().offset(-1,0,0)));
        exec.prepareContinuation(next);
        assertTrue(exec.atJoin(leg.dest().offset(-1,0,0)));
        assertFalse(exec.hasReachedGoal(leg.dest()));
        exec.prepareContinuation(null);
        assertFalse(exec.atJoin(leg.dest().offset(-1,0,0)));
        assertNull(leg.forwardAim(route(nextWorld,leg.dest(),Goals.block(END),WALK,false)));
        var turn = new PathResult(List.of(leg.dest(),leg.dest().offset(0,0,1)),
                List.of(MoveType.TRAVERSE_SOUTH),goal,false,2,0,NONE,new DirectPath.Cruise(0,1,false,false));
        assertNull(leg.forwardAim(turn));
    }

    @Test void fastTravelDoesNotBrakeOrReleaseForwardAtLoadedChunkSeams() {
        simulateStraight(WALK,.13,0);
        simulateStraight(WALK,.38,0);
        simulateStraight(FLIGHT,.05,0);
        simulateStraight(FLIGHT,.02,.18);
    }

    @Test void aJumpOverTheFirstStairDoesNotCommitTheSecondAscentUntilSupported() {
        var low = new BlockPos3(6, 66, 90);
        var middle = low.offset(0, 1, -1);
        var upper = middle.offset(1, 1, 0);
        var path = new PathResult(List.of(low, middle, upper),
                List.of(MoveType.ASCEND_NORTH, MoveType.ASCEND_EAST), Goals.block(upper), true, 3, 0);
        var walk = new PathExecutor(path, false, false, false);
        walk.advanceLanding(middle, 67.18, false, false);
        assertEquals(0, walk.getIndex());
        assertFalse(walk.lostStairSupport(low));
        walk.advanceLanding(middle, 67, false, true);
        assertEquals(1, walk.getIndex());
        assertTrue(walk.lostStairSupport(low));
        assertTrue(walk.hasBlockedWalkingStep());
        assertTrue(walk.isFailed());
    }

    @Test void steppingOntoTheLandingImmediatelyExposesTheNextMove() {
        var upper = START.offset(1,1,0);
        var level = upper.offset(1,0,0);
        var bottom = level.offset(1,-1,0);
        var path = new PathResult(List.of(START,upper,level,bottom),
                List.of(MoveType.ASCEND_EAST,MoveType.TRAVERSE_EAST,MoveType.DESCEND_EAST),
                Goals.block(bottom),true,4,0);
        var walk = new PathExecutor(path,false,false);
        walk.advanceLanding(START,START.y,false,true);
        assertEquals(0,walk.getIndex());
        walk.advanceLanding(upper,upper.y,false,true);
        assertFalse(walk.isFinished());
        assertEquals(MoveType.TRAVERSE_EAST,path.moves.get(walk.getIndex()));
        var down = new PathExecutor(new PathResult(List.of(level,bottom),List.of(MoveType.DESCEND_EAST),
                Goals.block(bottom),true,2,0),false,false);
        down.advanceLanding(bottom,bottom.y+.6,false,true);
        assertFalse(down.isFinished());
        down.advanceLanding(bottom,bottom.y+.1,false,true);
        assertTrue(down.isFinished());
    }

    @Test void aRemoteStationUsesCruiseButKeepsTheRealReachCheck() {
        var world = new Landscape(START,210);
        var station = START.offset(165,0,0);
        var goal = Goals.getToBlock(station);
        var first = route(world,START,goal,FLIGHT,false);
        assertEquals(TAKE_OFF,first.transition);
        var path = first.afterTakeoff;
        assertTrue(path.positions.get(path.cruise.first()).y > START.y + 8);
        assertNotEquals(station,path.dest());
        assertTrue(goal.canStopAt(world,path.dest()));
        assertFalse(goal.canStopAt(world,path.positions.get(path.cruise.last())));
        var noPower = new FlightPlan(world,START,FLIGHT,false,false,List.of(),null);
        var walk = new AStarPathFinder(START,goal,world,null,noPower).calculate(1000,2000).orElseThrow();
        assertEquals(NONE,walk.transition);
        assertTrue(walk.positions.stream().allMatch(p -> p.y == START.y));
    }

    @Test void rememberedObstacleAffectsOnlyTheLegThatActuallyCrossesIt() {
        var world = new Landscape(START,96);
        var goal = Goals.block(START.offset(600,0,0));
        var costs = Map.of(AStarPathFinder.packNodeKey(START.x+2,START.y,START.z),
                Map.of(AStarPathFinder.packNodeKey(START.x+3,START.y,START.z),40.0));
        var first = new AStarPathFinder(START,goal,world).calculate(500,2000,costs).orElseThrow();
        assertNull(first.cruise);
        assertTrue(first.positions.stream().anyMatch(p -> p.z != START.z));
        var after = new AStarPathFinder(START.offset(5,0,0),goal,world).calculate(500,2000,costs).orElseThrow();
        assertNotNull(after.cruise);
        assertFalse(after.reachedGoal);
    }

    /** 每刻先加速、移动，再施加阻力。模拟下一段搜索晚 5 刻才返回，不能提前关停上一段。 */
    private static void simulateStraight(MovementStrategy mode, double acceleration, double boost) {
        boolean flight = mode == FLIGHT;
        int y = flight ? 128 : 83;
        var from = new BlockPos3(START.x,y,START.z);
        var end = new BlockPos3(END.x,y,END.z);
        var goal = Goals.block(end);
        var world = new Landscape(from,144);
        var current = new PathExecutor(route(world,from,goal,mode,flight),false,false,flight,world);
        PathExecutor next = null;
        double x = from.x+.5, z = from.z+.5, vx = 0, vz = 0;
        int joins = 0, preparedAt = -1;
        for (int tick = 0; tick < 12000; tick++) {
            var feet = new BlockPos3((int)Math.floor(x),y,(int)Math.floor(z));
            if (goal.isInGoal(feet)) {
                assertTrue(joins >= 12);
                return;
            }
            if (next != null && tick == preparedAt) current.prepareContinuation(next.getPath());
            if (next != null && tick >= preparedAt && current.atJoin(feet)) {
                current = next;
                next = null;
                joins++;
            }
            var path = current.getPath();
            if (next == null && path.needsContinuation(current.getIndex(),Math.hypot(vx,vz))) {
                world = new Landscape(feet,144);
                next = new PathExecutor(route(world,path.dest(),goal,mode,flight),false,false,flight,world);
                preparedAt = tick+5;
            }
            var target = current.advanceStraight(x,y,z);
            double dx = target.x+.5-x, dz = target.z+.5-z, dist = Math.hypot(dx,dz);
            double yaw = Math.atan2(-dx,dz);
            float throttle;
            boolean sprint = false;
            if (flight) {
                var input = FlightMotion.horizontal(dx,dz,vx,vz,acceleration,true);
                yaw = Math.toRadians(input.yaw());
                throttle = input.forward();
                sprint = input.sprint();
            } else {
                throttle = WalkProgress.throttle(dist,(dx*vx+dz*vz)/Math.max(.001,dist));
            }
            if (Math.hypot(end.x+.5-x,end.z+.5-z) > 36) {
                assertEquals(1f,throttle,mode + " released forward at " + feet);
                if (flight) assertTrue(sprint, "braking at "+feet);
            }
            double thrust = throttle*.98*acceleration+(sprint?boost:0);
            vx -= Math.sin(yaw)*thrust;
            vz += Math.cos(yaw)*thrust;
            x += vx;
            z += vz;
            vx *= flight ? .91 : .6*.91;
            vz *= flight ? .91 : .6*.91;
        }
        fail("route stalled at "+x+", "+z+" after "+joins+" joins");
    }

    @Test void miningDownThroughRockCanStillFinishOnFootWithFlightEquipped() {
        var start = new BlockPos3(0,88,0);
        var end = new BlockPos3(7,41,-9);
        var world = new Landscape(start,144) {
            public int surfaceHeight(int x,int z) { return 88; }
            public boolean allowBreak() { return true; }
            public boolean permitsPathBreak(int x,int y,int z) {
                return x >= -10 && x <= 24 && z >= -26 && z <= 8 && y >= 41 && y <= 89;
            }
            public double getBreakCostTicks(int x,int y,int z) {
                return y >= 88 ? 0 : permitsPathBreak(x,y,z) ? 4 : ActionCosts.COST_INF;
            }
        };
        var flight = new FlightPlan(world,start,FLIGHT,false,true,List.of(),null);
        Goal layer = new Goal() {
            final Goal target = Goals.block(end);
            public BlockPos3 approachFrom(BlockPos3 p) { return Goals.approach(target,p); }
            public boolean isInGoal(int x,int y,int z) { return target.isInGoal(x,y,z); }
            public double heuristic(int x,int y,int z) { return target.heuristic(x,y,z); }
            public boolean allowsStep(int from,int to) { return to >= 41 || to >= from; }
        };
        var path = new AStarPathFinder(start,layer,world,null,flight).calculate(2000,4000,Map.of(),true).orElseThrow();
        assertEquals(NONE,path.transition);
        assertEquals(end,path.dest());
        assertTrue(path.reachedGoal);
        assertTrue(path.positions.stream().allMatch(p -> p.y >= 41));
    }
}
