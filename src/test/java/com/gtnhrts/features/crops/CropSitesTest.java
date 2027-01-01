package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropDispatch.Job;
import com.gtnhrts.features.crops.CropSchedule.Field;
import com.gtnhrts.features.crops.CropSchedule.Step;
import com.gtnhrts.features.crops.CropSchedule.Work;
import com.gtnhrts.features.crops.CropsFarmBuilderPlanner.FarmLayout;
import com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge;
import com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CropSitesTest {
    @Test void weedThenMatureTargetWithoutRevisitingTheSamePlantOverAndOver() {
        var feet = new BlockPos3(0,65,0);
        var close = new CropPlotState(feet.up(),"reed",1,1,1,true,false,false);
        var far = new CropPlotState(feet.offset(6,0,0),"reed",1,1,1,true,false,false);
        var weed = new CropPlotState(feet.offset(9,0,0),"weed",1,1,1,false,false,true);
        var work = List.of(far,close,weed);
        var recent = new HashMap<BlockPos3,Long>();
        assertSame(weed,CropSites.nextPlant(work,feet,recent,1000));
        recent.put(weed.pos,1000L);
        assertSame(close,CropSites.nextPlant(work,feet,recent,1100));
        recent.put(close.pos,1100L);
        assertSame(far,CropSites.nextPlant(work,feet,recent,1150));
        assertSame(far,CropSites.nextPlant(List.of(close,far),feet,recent,5000));
        assertFalse(CropSites.canTend(close,null));
        assertFalse(CropSites.canTend(new CropPlotState(feet,"reed",1,1,1,true,false,false,true,0,true),"reed"));
    }

    private final Field north = field("north",0,true), south = field("south",12,true);
    private final CropMutationEdge edge = new CropMutationEdge("sticky",List.of("cane","cane"));

    private static Field field(String name,int x,boolean loaded) {
        return new Field(new CropsFarmZone(name,name,x,0,x+8,8,65,null), List.of(),loaded);
    }

    private static FarmLayout layout(Field field, int x, int z) {
        var zone = field.zone();
        var center = new BlockPos3(zone.minX+x,zone.y,z);
        var left = center.offset(-1,0,0);
        var right = center.offset(1,0,0);
        return new FarmLayout(zone,List.of(zone.centerPos().down()),List.of(left.down(),right.down(),center.down()),
                List.of(left,right),List.of(center), (left.x + left.z) & 1);
    }

    private static List<FarmLayout> layouts(Step step) {
        List<FarmLayout> areas = new ArrayList<>();
        for (int x = 1; x <= 7; x += 3) for (int z = 1; z <= 7; z += 3)
            areas.add(layout(step.field(),x,z));
        return areas;
    }

    private Job first() {
        return new Job(new Step(north,Work.CROSS,"sticky",edge,1),layout(north,1,1));
    }

    @Test void repeatedCrossesShareWaterButNeverParentsOrCenters() {
        var jobs = CropSites.expand(List.of(north),List.of(first()),CropSitesTest::layouts);
        assertEquals(8,jobs.size());
        Set<BlockPos3> soil = new HashSet<>();
        for (var job : jobs) {
            assertEquals("sticky",job.step().target());
            for (var p : job.area().farmlandSoilPositions) {
                assertTrue(soil.add(p));
                assertNotEquals(north.zone().centerPos().down(),p);
            }
        }
    }

    @Test void levelsOnTwoFarmsWithNoWorkInUnloadedChunks() {
        var step = new Step(north,Work.LEVEL,"wheat",null,1);
        var jobs = CropSites.expand(List.of(north,south,field("far",30,false)),
                List.of(new Job(step,layout(north,1,1))),CropSitesTest::layouts);
        assertEquals(16,jobs.size());
        assertTrue(jobs.stream().allMatch(j -> j.step().work() == Work.LEVEL));
        assertTrue(jobs.stream().allMatch(j -> j.step().field().loaded()));
        assertSame(south,jobs.get(1).step().field());
        assertSame(north,jobs.get(2).step().field());
    }

    @Test void unrelatedBranchesKeepTheirInitialPlots() {
        var other = new Job(new Step(south,Work.CROSS,"another",new CropMutationEdge("another",
                List.of("oak","vine")),1),layout(south,1,1));
        var jobs = CropSites.expand(List.of(north,south),List.of(first(),other),CropSitesTest::layouts);
        for (var j : jobs) assertEquals(j.step().field() == north ? "sticky" : "another",j.step().target());
    }

    @Test void disallowCrossContaminationAndWaterConflicts() {
        var sites = new CropSites();
        assertTrue(sites.claim(first().area()));
        assertFalse(sites.claim(layout(north,1,2)));
        assertFalse(sites.claim(layout(north,3,1)));
        assertFalse(sites.claim(layout(north,4,4)));
        assertTrue(sites.claim(layout(north,4,1)));
    }

    @Test void reserveExactSeatsAndNeverBorrowFromNextPlot() {
        var job = first();
        var parent = job.area().parentCropPositions.get(0);
        var other = parent.offset(0,0,3);
        var live = new HashMap<BlockPos3,CropPlotState>();
        live.put(other,new CropPlotState(other,"cane",1,1,1,true,false,false));
        assertEquals(Map.of("cane",2),CropSites.missing(job,live));
        live.put(parent,new CropPlotState(parent,"cropsnh:cane",1,1,1,false,false,false));
        assertEquals(Map.of("cane",1),CropSites.missing(job,live));
        var stock = new HashMap<>(Map.of("cane",1));
        assertFalse(CropSites.book(stock,Map.of("cane",1,"vine",1)));
        assertEquals(1,stock.get("cane"));
        assertTrue(CropSites.book(stock,CropSites.missing(job,live)));
        assertFalse(CropSites.book(stock,CropSites.missing(job,live)));
    }

    @Test void aSingleStarterExpandsOnlyAfterRealSeedsArrive() {
        var a = first();
        var second = new Job(a.step(),layout(north,4,1),true);
        var third = new Job(a.step(),layout(north,7,1),true);
        var waiting = List.of(second,third);
        var fields = Set.of("north");
        var initial = CropSites.allocate(List.of(a),waiting,Map.of("cropsnh:cane",1),fields,Map.of());
        assertTrue(initial.start().isEmpty());
        assertEquals(Set.of("cane"),initial.multiply());
        var plots = new HashMap<BlockPos3,CropPlotState>();
        for (var p : a.area().parentCropPositions)
            plots.put(p,new CropPlotState(p,"cane",1,1,1,true,false,false));
        var next = CropSites.allocate(List.of(a),waiting,Map.of("cane",3),fields,plots);
        assertEquals(List.of(second),next.start());
        assertEquals(2,next.booked().get("cane"));
        assertEquals(Set.of("cane"),next.multiply());
        var full = CropSites.allocate(List.of(a),waiting,Map.of("cane",4),fields,plots);
        assertEquals(waiting,full.start());
        assertTrue(full.multiply().isEmpty());
    }

    @Test void levelTwoFieldsWithEstablishedParentsAndNoPortableSeeds() {
        var site = new Job(new Step(south,Work.LEVEL,"cane",null,1),layout(south,1,1),true);
        var plots = new HashMap<BlockPos3,CropPlotState>();
        for (var pos : site.area().parentCropPositions)
            plots.put(pos,new CropPlotState(pos,"cane",1,1,1,true,false,false));
        assertTrue(CropSites.allocate(List.of(),List.of(site),Map.of(),Set.of("north"),plots).start().isEmpty());
        assertEquals(List.of(site),CropSites.allocate(List.of(),List.of(site),Map.of(),Set.of("south"),plots).start());
    }

    @Test void weedsThenMatureOffspringThenRepairsBeforeWaiting() {
        var job = first();
        var live = new HashMap<BlockPos3,CropPlotState>();
        var center = job.area().crossCropPositions.get(0);
        int repair = CropSites.priority(job,live);
        for (var pos : job.area().parentCropPositions)
            live.put(pos,new CropPlotState(pos,"cane",1,1,1,true,false,false));
        live.put(center,new CropPlotState(center,null,1,1,1,false,true,false));
        assertTrue(CropSites.priority(job,live) < repair);
        live.put(center,new CropPlotState(center,"sticky",1,1,1,true,false,false));
        int harvest = CropSites.priority(job,live);
        assertTrue(harvest > repair);
        live.put(center,new CropPlotState(center,null,1,1,1,false,false,true));
        assertTrue(CropSites.priority(job,live) > harvest);
    }

    private static List<Job> smallField(Work work) {
        var zone = new CropsFarmZone("small","杂交农田 #1",3099,1019,3102,1022,63,null);
        var field = new Field(zone,List.of(),true);
        var step = work == Work.LEVEL ? new Step(field,work,"bonsaiOak",null,1)
                : new Step(field,work,"sticky",new CropMutationEdge("sticky",List.of("cane","cane")),1);
        List<FarmLayout> corners = new ArrayList<>();
        for (int x : List.of(zone.minX,zone.maxX)) for (int z : List.of(zone.minZ,zone.maxZ)) {
            var center = new BlockPos3(x,zone.y,z);
            var a = center.offset(x == zone.minX ? 1 : -1,0,0);
            var b = center.offset(0,0,z == zone.minZ ? 1 : -1);
            corners.add(new FarmLayout(zone,List.of(),List.of(a.down(),b.down(),center.down()),
                    List.of(a,b),List.of(center),(a.x+a.z)&1));
        }
        // 中间候选如果先抢到位置，会同时挡住两个边角位。
        var center = new BlockPos3(3100,63,1021);
        var a = center.offset(-1,0,0);
        var b = center.offset(0,0,-1);
        var middle = new FarmLayout(zone,List.of(),List.of(a.down(),b.down(),center.down()),
                List.of(a,b),List.of(center),1);
        var options = new ArrayList<CropBed.Choice>();
        options.add(new CropBed.Choice(middle,9));
        for (var corner : corners) options.add(new CropBed.Choice(corner,9));
        options.sort(CropBed.Choice.ORDER);
        return CropSites.expand(List.of(field),List.of(new Job(step,corners.get(0))),
                s -> options.stream().map(CropBed.Choice::layout).toList());
    }

    @Test void fourByFourCanLevelFourPairsOrCrossFourPairs() {
        for (var work : List.of(Work.LEVEL,Work.CROSS)) {
            var jobs = smallField(work);
            assertEquals(4,jobs.size());
            Set<BlockPos3> occupied = new HashSet<>();
            for (Job job : jobs) {
                assertEquals(work,job.step().work());
                for (var p : job.area().farmlandSoilPositions) assertTrue(occupied.add(p));
            }
            assertEquals(12,occupied.size());
        }
    }

    @Test void existingOakPairExpandsOnlyWhenSeedsArrive() {
        var jobs = smallField(Work.LEVEL);
        var first = jobs.get(0);
        var planted = new HashMap<BlockPos3,CropPlotState>();
        for (var p : first.area().parentCropPositions)
            planted.put(p,new CropPlotState(p,"bonsaiOak",1,1,1,false,false,false));
        for (int n : List.of(0,1,2,3,4,5,6,25)) {
            var allocation = CropSites.allocate(List.of(first),jobs.subList(1,jobs.size()),
                    Map.of("bonsaiOak",n),Set.of("small"),planted);
            assertEquals(Math.min(3,n/2),allocation.start().size());
            assertEquals(n < 6,!allocation.multiply().isEmpty());
        }
    }
}
