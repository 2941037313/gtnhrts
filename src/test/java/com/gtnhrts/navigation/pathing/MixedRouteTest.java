package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.FactoryWorld;
import com.gtnhrts.navigation.FlightSafety;
import com.gtnhrts.navigation.FlightZone;
import com.gtnhrts.navigation.MovementStrategy;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.navigation.MovementStrategy.*;
import static com.gtnhrts.navigation.pathing.PathResult.Transition.*;
import static org.junit.jupiter.api.Assertions.*;

class MixedRouteTest {
    private static final BlockPos3 START = new BlockPos3(0,86,0);
    private static final BlockPos3 END = START.offset(40,0,0);
    private static class Floor extends FactoryWorld {
        Floor() { super(121,false); }
        @Override public boolean isLoaded(int x,int z) { return x >= -4 && x <= 45 && Math.abs(z) <= 14; }
        @Override public boolean isPlainFloor(int x,int y,int z) {
            return isLoaded(x,z) && y == 86 && !solid(x,y,z) && !isDoorway(x,y,z);
        }
    }

    private static PathResult route(Floor world, MovementStrategy strategy, boolean airborne, boolean equipped,
                                    BlockPos3 from, BlockPos3 to, FlightZone... zones) {
        return route(world, strategy, FlightSafety.SAFE, airborne, equipped, from, to, zones);
    }

    private static PathResult route(Floor world, MovementStrategy strategy, FlightSafety safety,
                                    boolean airborne, boolean equipped, BlockPos3 from, BlockPos3 to, FlightZone... zones) {
        var plan = new FlightPlan(world,from,strategy,safety,airborne,equipped,List.of(zones),null);
        var path = new AStarPathFinder(from,Goals.block(to),world,null,plan)
                .calculate(1000,1500,Map.of(),true).orElseThrow();
        assertEquals(path.positions.size(),path.moves.size()+1);
        return path;
    }

    @Test void walkAndFlyThroughUprightGlassButOnlyDescendAfterClearingIt() {
        var world = new Floor() {
            @Override public boolean requiresUpright(int x, int y, int z) {
                return x == 4 && z == 0 && y >= 86 && y <= 89;
            }
            @Override protected boolean solid(int x, int y, int z) {
                return super.solid(x, y, z) || x == 4 && !requiresUpright(x, y, z);
            }
        };
        var plan = new FlightPlan(world, START.up(1), MovementStrategy.FLIGHT, FlightSafety.SAFE,
                true, true, List.of(), null);
        assertTrue(plan.clear(4, 87, 0));
        assertFalse(plan.canDescendInto(4, 86, 0));
        assertTrue(plan.canDescendInto(5, 86, 0));
        var beyond = START.offset(6, 0, 0);
        var walk = route(world, MovementStrategy.WALK, false, false, START, beyond);
        assertTrue(walk.reachedGoal);
        assertTrue(walk.positions.contains(START.offset(4,0,0)));
        var air = route(world, MovementStrategy.FLIGHT, true, true, START.up(1), beyond);
        assertTrue(air.reachedGoal);
        for (int i = 0; i < air.moves.size(); i++)
            if (air.moves.get(i) == MoveType.FLIGHT_DOWN) assertNotEquals(4, air.positions.get(i).x);
    }

    @Test void accessibleUpperMachinePositionIsUsableEvenWhenTheEightPreferredPositionsAreBelowTheFloor() {
        var world = new Floor();
        var options = new java.util.LinkedHashSet<BlockPos3>();
        for (int i = 0; i < 8; i++) options.add(new BlockPos3(10 + i % 3, 83, i / 3));
        var upper = new BlockPos3(10, 86, 0);
        options.add(upper);
        var goal = new Goals.VisibleStand(upper.offset(1, -1, 0), options, false);
        var path = new AStarPathFinder(START, goal, world, null, null)
                .calculate(1000, 1500, Map.of(), true).orElseThrow();
        assertTrue(path.reachedGoal);
        assertEquals(upper, path.dest());
    }

    @Test void forcedWalkFirstLandsSafelyThenTraversesTheFactoryWithoutTakingOff() {
        var world = new Floor();
        var landing = route(world, WALK, true, true, START.up(2), END);
        assertEquals(LAND, landing.transition);
        assertEquals(START, landing.dest());
        var walk = route(world, WALK, false, true, landing.dest(), END);
        assertEquals(NONE, walk.transition);
        assertTrue(walk.reachedGoal);
        assertEquals(END, walk.dest());
    }

    @Test void strategiesConsiderShortTripsHeightAndAvailableEquipment() {
        var floor = new Floor();
        assertEquals(NONE,route(floor,SMART,false,true,START,START.offset(5,0,0)).transition);
        assertEquals(TAKE_OFF,route(floor,FLIGHT,false,true,START,START.offset(5,0,0)).transition);
        assertEquals(TAKE_OFF,route(floor,SMART,false,true,START,END).transition);
        assertEquals(TAKE_OFF,route(floor,SMART,false,true,START,START.offset(1,5,0)).transition);
        assertTrue(route(floor,WALK,false,true,START,END).reachedGoal);
        assertTrue(route(floor,FLIGHT,false,false,START,END).reachedGoal);
        var down = route(floor,WALK,true,true,START.offset(0,4,0),END);
        assertEquals(LAND,down.transition);
        assertEquals(START,down.dest());
    }

    @Test void flightUsesTheAirLegAlreadyCalculatedForTakeoffAndAvoidsTheLowDoorLintel() {
        var direct = route(new Floor(),FLIGHT,false,true,START,END);
        assertEquals(START.offset(0,1,0),direct.afterTakeoff.start());
        assertEquals(END,direct.afterTakeoff.dest());
        assertNotNull(direct.afterTakeoff.cruise);
        assertEquals(direct.afterTakeoff.moves.size()+1,direct.afterTakeoff.positions.size());
        var room = new Floor() {
            @Override protected boolean solid(int x,int y,int z) {
                return super.solid(x,y,z) || x == 20 && y >= 89 && y < 96;
            }
        };
        var toMachine = route(room,FLIGHT,false,true,START,END);
        assertEquals(TAKE_OFF,toMachine.transition);
        var air = toMachine.afterTakeoff;
        assertNotNull(air);
        var launch = new PathExecutor(toMachine);
        var joined = launch.afterTakeoff(air.positions.get(2));
        assertNotNull(joined);
        assertEquals(2, joined.getIndex());
        assertSame(air, joined.getPath());
        assertNull(launch.afterTakeoff(air.start().offset(0, -1, 0)));
        assertEquals(air.moves.size()+1,air.positions.size());
        assertTrue(air.positions.stream().noneMatch(p -> p.x == 20 && p.y == 87));
    }

    @Test void preferFlightPicksAnEyeLevelHoverBesideTheFurnaceBeforeTheStairs() {
        var bus = START.offset(9,3,0);
        var air = bus.offset(-1,-1,0);
        var stairs = bus.offset(-1,-3,0);
        var hover = MobilityMath.scoreVantageCandidate(air,bus,START,4,0,0,false,null,false)
                + MobilityMath.flightVantageAdjustment(air,bus,START,false,true);
        var ground = MobilityMath.scoreVantageCandidate(stairs,bus,START,4,0,0,false,null,false)
                + MobilityMath.flightVantageAdjustment(stairs,bus,START,true,true);
        assertTrue(hover + 18 < ground);
        assertEquals(6,MobilityMath.flightVantageAdjustment(air,bus,START,false,false));
    }

    @Test void smartTravelComparesTheEquippedGroundAndAirSpeeds() {
        var slowJet = new Floor() {
            @Override public double flightSpeedMultiplier() { return .5; }
        };
        var fastBoots = new Floor() {
            @Override public double movementSpeedMultiplier() { return 4; }
            @Override public double flightSpeedMultiplier() { return 3; }
        };
        for (var world : List.of(slowJet,fastBoots)) {
            assertEquals(NONE,route(world,SMART,false,true,START,END).transition);
            assertEquals(TAKE_OFF,route(world,FLIGHT,false,true,START,END).transition);
        }
        assertEquals(FlightMotion.Lift.ASCEND,FlightMotion.vertical(-.17,-.10,false,false));
        assertEquals(FlightMotion.Lift.COAST,FlightMotion.vertical(.15,.09,false,false));
    }

    @Test void crossingTwoFactoriesWalksOutThenFliesThenLandsOutside() {
        var floor = new Floor();
        var a = new FlightZone("A",-2,85,-12,6,95,12,true);
        var b = new FlightZone("B",33,85,-12,45,95,12,true);
        var walk = route(floor,SMART,false,true,START,END,a,b);
        assertEquals(TAKE_OFF,walk.transition);
        assertEquals(7,walk.dest().x);
        assertEquals(walk.dest().offset(0,1,0),walk.afterTakeoff.start());
        assertEquals(LAND,walk.afterTakeoff.transition);
        assertEquals(32,walk.afterTakeoff.dest().x);
        assertFalse(walk.reachedGoal);
        assertTrue(walk.positions.stream().allMatch(p -> p.y == START.y));
        var flight = route(floor,SMART,true,true,walk.dest().offset(0,1,0),END,a,b);
        assertEquals(LAND,flight.transition);
        assertEquals(32,flight.dest().x);
        assertTrue(flight.positions.stream().noneMatch(p -> FlightZone.contains(List.of(a,b),p.x,p.y,p.z)));
        var last = route(floor,SMART,false,true,flight.dest(),END,a,b);
        assertTrue(last.reachedGoal);
        assertEquals(END,last.dest());
        assertNotNull(walk.cruise);
        assertNotNull(last.cruise);
        assertNotNull(route(floor,FLIGHT,false,true,flight.dest(),END,a,b).cruise);
    }

    @Test void exactRoofBoundaryIsAllowedAndFlightEdgesCannotCutAnInsideCorner() {
        var floor = new Floor();
        var box = new FlightZone("roof",10,85,-10,30,90,10,true);
        var path = route(floor,FLIGHT,true,true,START.offset(0,1,0),END,box);
        assertTrue(path.reachedGoal);
        assertTrue(path.positions.stream().filter(p -> p.x >= 10 && p.x <= 30).allMatch(p -> p.y == 91));
        FlightPlan plan = new FlightPlan(floor,START,FLIGHT,true,true,List.of(box),null);
        assertFalse(plan.corridor(9,87,10,10,11));
        assertTrue(plan.corridor(9,91,10,10,11));
        var inside = route(floor,FLIGHT,false,true,START.offset(11,0,0),START.offset(14,0,0),box);
        assertTrue(inside.reachedGoal);
        assertTrue(inside.positions.stream().allMatch(p -> p.y == START.y));
    }

    @Test void switchedToWalkingRightOverAPipeFindsANearbyLanding() {
        var floor = new Floor() {
            @Override public boolean isFlightHazard(int x,int y,int z) {
                return x == 0 && y == 86 && z == 0;
            }
        };
        var approach = route(floor,WALK,true,true,START.offset(0,6,0),END);
        assertEquals(LAND, approach.transition);
        assertEquals(86, approach.dest().y);
        assertEquals(2, Math.max(Math.abs(approach.dest().x), Math.abs(approach.dest().z)));
        assertTrue(approach.positions.stream().noneMatch(p -> FlightPlan.nearHazard(floor,p.x,p.y,p.z)));
    }

    @Test void cableAtShoulderAndPipeUnderFootDisallowLowPasses() {
        var floor = new Floor() {
            @Override public boolean isFlightHazard(int x,int y,int z) {
                return x == 14 && y == 87 && z == 0 || x == 24 && y == 88 && z == 1;
            }
        };
        var plan = new FlightPlan(floor,START,FLIGHT,true,true,List.of(),null);
        assertFalse(plan.clear(14,88,0));
        assertFalse(plan.clear(24,87,0));
        assertFalse(plan.clear(23,88,0));
        assertFalse(plan.clear(24,89,0));
        assertFalse(plan.clear(23,86,0));
        assertTrue(plan.clear(24,90,0));
        var path = route(floor,FLIGHT,true,true,START.offset(0,1,0),END);
        assertTrue(path.positions.stream().allMatch(p -> plan.clear(p.x,p.y,p.z)));
        assertTrue(path.positions.stream().anyMatch(p -> p.y >= 90));
    }

    private static class ConduitRows extends Floor {
        final int lower, upper;
        final boolean hover;

        ConduitRows(int lower, int gap, boolean hover) {
            this.lower = lower;
            this.upper = lower + gap + 1;
            this.hover = hover;
        }

        @Override public boolean isFlightHazard(int x,int y,int z) {
            return x >= 12 && x <= 19 && Math.abs(z) <= 1 && (y == lower || y == upper);
        }
        @Override public boolean isFlightConduit(int x,int y,int z) { return isFlightHazard(x,y,z); }
        @Override public boolean holdsAltitude() { return hover; }
        @Override protected boolean solid(int x,int y,int z) {
            return isFlightHazard(x,y,z) || super.solid(x,y,z);
        }
    }

    @Test void safeFlightAvoidsTwoAndThreeBlockGapsButUsesFourWithEitherStrategy() {
        for (var strategy : List.of(SMART,FLIGHT)) {
            for (int gap : List.of(2,3,4)) {
                var floor = new ConduitRows(87,gap,true);
                var start = START.offset(0,1,0);
                var plan = new FlightPlan(floor,start,strategy,true,true,List.of(),null);
                assertEquals(0,plan.straightClearance(15,88,0));
                var path = route(floor,strategy,true,true,start,END);
                assertTrue(path.reachedGoal);
                assertNotNull(path.cruise);
                assertNull(path.cruise.passage());
                assertTrue(path.positions.stream().allMatch(p -> plan.clear(p.x,p.y,p.z)));
                var crossing = path.positions.stream().filter(p -> p.x == 15).findFirst().orElseThrow();
                assertEquals(0,crossing.z);
                if (gap == 4) assertEquals(floor.lower + 2,crossing.y);
                else assertTrue(crossing.y >= floor.upper + 2);
            }
        }
    }

    @Test void aggressiveFlightStillObeysNoFlyZonesAndWalkOnly() {
        var floor = new ConduitRows(87,3,true);
        var zone = new FlightZone("shop",12,86,-1,19,89,1,true);
        var path = route(floor,FLIGHT,FlightSafety.AGGRESSIVE,true,true,START.offset(0,1,0),END,zone);
        assertTrue(path.reachedGoal);
        assertNull(path.cruise.passage());
        assertTrue(path.positions.stream().noneMatch(p -> zone.contains(p.x,p.y,p.z)));
        var walk = route(new Floor(),WALK,FlightSafety.AGGRESSIVE,false,true,START,END);
        assertEquals(NONE,walk.transition);
        assertTrue(walk.positions.stream().allMatch(p -> p.y == START.y));
    }

    @Test void narrowConduitGapsNeedAnAlignedStraightSection() {
        for (int gap : List.of(2,3,4)) {
            int lower = 87, upper = lower + gap + 1;
            var floor = new ConduitRows(lower,gap,true);
            var plan = new FlightPlan(floor,START,FLIGHT,FlightSafety.AGGRESSIVE,true,true,List.of(),null);
            assertFalse(plan.clear(15,lower + 1,0));
            assertFalse(plan.clear(15,upper - 2,0));
            assertEquals(gap == 4,plan.clear(15,lower + 2,0));
            var between = route(floor,FLIGHT,FlightSafety.AGGRESSIVE,true,true,START.offset(0,1,0),END);
            assertTrue(between.reachedGoal);
            assertNotNull(between.cruise);
            if (gap == 4) assertNull(between.cruise.passage());
            else assertEquals(new FlightPassage(lower + 1, upper), between.cruise.passage());
            for (var p : between.positions) {
                if (p.x < 12 || p.x > 19) continue;
                assertEquals(0,p.z);
                assertEquals(lower + (gap == 4 ? 2 : 1),p.y);
                assertEquals(gap,plan.straightClearance(p.x,p.y,p.z));
            }
        }
    }

    @Test void aPassageOnTheGroundIsNotSkippedToMaintainCruiseAltitude() {
        var floor = new ConduitRows(86,3,false);
        var path = route(floor,FLIGHT,FlightSafety.AGGRESSIVE,true,true,START.offset(0,1,0),END);
        assertEquals(new FlightPassage(87,90), path.cruise.passage());
    }

    @Test void cannotRelaxClearanceForLateralHazardsUnstablePacksOrNoFlyZones() {
        var bare = new ConduitRows(87,2,false);
        var wide = new ConduitRows(87,3,false);
        var tooTall = new ConduitRows(87,2,true) {
            @Override public double bodyHeight() { return 2.1; }
        };
        var vent = new ConduitRows(87,3,true) {
            @Override public boolean isFlightConduit(int x,int y,int z) { return false; }
        };
        var side = new ConduitRows(87,3,true) {
            @Override public boolean isFlightHazard(int x,int y,int z) {
                return x == 15 && y == 90 && z == 1 || super.isFlightHazard(x,y,z);
            }
        };
        for (var floor : List.of(bare,tooTall,vent,side)) {
            var plan = new FlightPlan(floor,START,FLIGHT,FlightSafety.AGGRESSIVE,true,true,List.of(),null);
            assertEquals(0,plan.straightClearance(15,88,0));
        }
        var zone = new FlightZone("ceiling",12,90,-1,19,95,1,true);
        var restricted = new FlightPlan(wide,START,FLIGHT,FlightSafety.AGGRESSIVE,true,true,List.of(zone),null);
        assertEquals(0,restricted.straightClearance(15,88,0));
        var path = route(bare,FLIGHT,FlightSafety.AGGRESSIVE,true,true,START.offset(0,1,0),END);
        assertTrue(path.reachedGoal);
        assertNull(path.cruise.passage());
        assertTrue(path.positions.stream().filter(p -> p.x == 15).allMatch(p -> p.y > bare.upper+1));
    }

    @Test void rejectedApproachCannotClipTheUpperCableWhileTurning() {
        var floor = new ConduitRows(87,2,true);
        var start = START.offset(0,2,0);
        var plan = new FlightPlan(floor,start,FLIGHT,FlightSafety.AGGRESSIVE,true,true,List.of(),null);
        var blocked = Map.of(AStarPathFinder.packNodeKey(0,88,0),Map.of(AStarPathFinder.packNodeKey(1,88,0),50.0));
        var path = new AStarPathFinder(start,Goals.block(END),floor,null,plan)
                .calculate(1000,1500,blocked,true).orElseThrow();
        assertTrue(path.reachedGoal);
        assertFalse(plan.clear(11,88,2));
        assertEquals(2,plan.straightClearance(11,88,2));
        assertTrue(path.positions.stream().noneMatch(p -> FlightPlan.nearHazard(floor,p.x,p.y,p.z)));
    }

    @Test void passageChecksBodyHeightAndCoastingBeforeAllowingForwardInput() {
        var gap = new FlightPassage(66,68);
        assertEquals(66.1, gap.middle(1.8), 1e-7);
        assertEquals(FlightPassage.Entry.READY, gap.entry(66.1,1.8,0,0,true,false));
        // 悬停背包刚刚进入高度窗口时先松开升降键，确认真的停稳后才允许加速。
        assertFalse(gap.releaseHover(65.854,1.8,.10));
        assertTrue(gap.releaseHover(65.954,1.8,.10));
        assertTrue(gap.releaseHover(66.054,1.8,.10));
        assertTrue(gap.releaseHover(66.240,1.8,-.10));
        assertFalse(gap.canCoast(65.954,1.8,.02,.10,false,true));
        assertFalse(gap.canCoast(66.054,1.8,.02,.10,false,true));
        assertEquals(FlightPassage.Entry.READY, gap.entry(66.074,1.8,-.078,0,false,true));
        assertTrue(gap.canCoast(66.1,1.8,0,0,true,false));
        assertFalse(gap.canCoast(66.29,1.8,0,.19,true,false));
        assertFalse(gap.canCoast(66.1,1.8,-.04,0,true,false));
        assertFalse(gap.canCoast(66.1,1.8,-.078,.05,false,true));
        assertFalse(gap.canCoast(66.1,1.8,0,0,false,false));
        assertEquals(FlightPassage.Entry.ALIGN, gap.entry(65.95,1.8,.06,.10,true,false));
        assertEquals(FlightPassage.Entry.DETOUR, gap.entry(66.1,1.8,.05,.01,true,false));
        assertEquals(FlightPassage.Entry.DETOUR, gap.entry(66.1,1.98,0,0,true,false));
        assertEquals(FlightPassage.Entry.DETOUR, gap.entry(66.1,1.8,0,0,false,false));
        assertEquals(FlightPassage.Entry.READY, gap.entry(66.1,1.8,-.078,0,false,true));
        var wide = new FlightPassage(66,69);
        assertEquals(66.6,wide.middle(1.8),1e-7);
        assertEquals(FlightPassage.Entry.READY, wide.entry(66.6,1.8,.08,.12,false,false));
        assertEquals(FlightPassage.Entry.ALIGN, wide.entry(66.3,1.8,-.24,-.12,false,false));
    }

    @Test void diagonalRunStaysOnCourseButDoesNotSkipDoorsOrMissingGround() {
        var dest = START.offset(32,0,11);
        var path = route(new Floor(),WALK,false,false,START,dest);
        assertNotNull(path.cruise);
        for (var p : path.positions) assertEquals(p.x * 11.0 / 32,p.z,.501);
        var floor = new Floor() {
            @Override public boolean isDoorOrGate(int x,int y,int z) { return x == 12 && z == 4; }
        };
        assertNull(route(floor,WALK,false,false,START,dest).cruise);
        assertEquals(1,WalkProgress.throttle(10,.82));
        assertEquals(0,WalkProgress.throttle(1.9,.82));
        assertTrue(WalkProgress.throttle(.78,.61) < 0);
    }
}
