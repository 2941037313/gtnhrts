package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropPageState.Mode;
import com.gtnhrts.features.crops.CropSchedule.Field;
import com.gtnhrts.features.crops.CropSchedule.Work;
import com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge;
import com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CropScheduleTest {
    private static final Field NORTH = field("north",0);
    private static final Field SOUTH = field("south",8);
    private static final CropRoute ROUTE = new CropRoute(List.of(
            edge("jungle","oak","vine"),edge("spruce","oak","pumpkin"),edge("rubber","jungle","spruce")),Set.of());

    private static CropMutationEdge edge(String target,String a,String b) {
        return new CropMutationEdge(target,List.of(a,b));
    }

    private static Field field(String name,int x) {
        return new Field(new CropsFarmZone(name,name,x,0,x+4,4,65,null),List.of(),true);
    }

    private static CropSchedule.Wave next(Map<String,Integer> stock,Field... fields) {
        return new CropSchedule(List.of(fields),stock).next(ROUTE,"rubber",Mode.SEED,1);
    }

    @Test void aSingleSharedStarterIsMultipliedBeforeUsingTwoFields() {
        var wave = next(Map.of("oak",1,"vine",1,"pumpkin",1),NORTH,SOUTH);
        assertEquals(1,wave.jobs().size());
        var job = wave.jobs().get(0);
        assertEquals(Work.MULTIPLY,job.work());
        assertEquals("oak",job.target());
        assertEquals(2,job.quantity());
    }

    @Test void twoPortableStartersAllowParallelWorkButNeverPrematurelyDispatchTheGoal() {
        var steps = next(Map.of("cropsnh:oak",2,"vine",1,"pumpkin",1),NORTH,SOUTH).jobs();
        assertEquals(List.of("jungle","spruce"),steps.stream().map(CropSchedule.Step::target).toList());
        assertNotEquals(steps.get(0).field().zone().id,steps.get(1).field().zone().id);
        assertTrue(steps.stream().allMatch(j -> j.work() == Work.CROSS));
    }

    @Test void singleFieldCanAdvanceEvenWithAnIndependentMissingParent() {
        var wave = next(Map.of("oak",1,"pumpkin",1),SOUTH);
        assertEquals(1,wave.jobs().size());
        assertEquals("spruce",wave.jobs().get(0).target());
        assertSame(SOUTH,wave.jobs().get(0).field());
    }

    @Test void plantIsUsedInItsOwnFieldAndIsNotAvailableInUnloadedFields() {
        var p = new CropPlotState(SOUTH.zone().centerPos(),"oak",1,1,1,true,false,false);
        var farm = new Field(SOUTH.zone(),List.of(p),true);
        var step = next(Map.of("vine",1),NORTH,farm).jobs().get(0);
        assertSame(farm,step.field());
        var missing = next(Map.of("vine",1),NORTH,new Field(SOUTH.zone(),List.of(p),false));
        assertTrue(missing.jobs().isEmpty());
        assertTrue(missing.waiting().get(0).contains("区块"));
    }

    @Test void matureButUnableToBreedDoesNotCountAsAReadyParent() {
        var left = new BlockPos3(0,65,0);
        var right = new BlockPos3(2,65,0);
        var mid = new BlockPos3(1,65,0);
        var plots = List.of(new CropPlotState(left,"a",1,1,1,true,false,false,false),
                new CropPlotState(right,"b",1,1,1,true,false,false,true),
                new CropPlotState(mid,null,1,1,1,false,false,false));
        var act = CropsNhPlanner.computeNextAction(CropsNhPlanner.Mode.AUTO_MUTATE,plots,"out",List.of("a","b"),
                21,31,1,0,false,Set.of(),0,List.of(left,right),List.of(mid),left);
        assertNotEquals(CropsNhPlanner.ActionType.PLACE_CROSS_STICKS,act.type);
    }

    @Test void onlySelectedFieldsAndModeArePersisted(@TempDir File tmp) {
        var store = CropsFarmZoneStore.createIsolatedForTest(new File(tmp,"fields.properties"));
        store.putZone(NORTH.zone());
        store.putZone(SOUTH.zone());
        assertEquals(Mode.SEED,CropPageState.load(store).selectedMode());
        CropPageState.addField(store,"north");
        CropPageState.addField(store,"south");
        var page = CropPageState.load(store);
        assertEquals(List.of(SOUTH.zone(),NORTH.zone()),page.fields(store));
        page.toggle("south");
        page.selectMode(Mode.BULK);
        page.amount = 30;
        page.save(store);
        var restored = CropPageState.load(store);
        assertEquals(Mode.BULK,restored.selectedMode());
        assertEquals(30,restored.amount);
        assertEquals(List.of(NORTH.zone()),restored.fields(store));
        restored.toggle("north");
        assertTrue(restored.fields(store).isEmpty());
    }

    @Test void ownedTargetCollectsLevelsOrMultipliesAccordingToMode() {
        for (var mode : Mode.values()) {
            var job = new CropSchedule(List.of(NORTH),Map.of("rubber",1))
                    .next(ROUTE,"rubber",mode,8).jobs().get(0);
            assertEquals(switch (mode) {
                case SEED -> Work.COLLECT;
                case BULK -> Work.MULTIPLY;
                case IMPROVE, LEVEL -> Work.LEVEL;
            },job.work());
            assertEquals(mode == Mode.BULK ? 8 : 1,job.quantity());
        }
    }

    @Test void bulkAndStatOnlyDoNotStartUnrequestedCrosses() {
        for (var mode : List.of(Mode.BULK,Mode.LEVEL)) {
            var wave = new CropSchedule(List.of(NORTH),Map.of("jungle",1,"spruce",1))
                    .next(ROUTE,"rubber",mode,3);
            assertTrue(wave.jobs().isEmpty());
            assertTrue(wave.waiting().get(0).contains("原种"));
        }
    }

    @Test void noSiteForFirstBranchDoesNotPreventOtherBranchOnOnlyField() {
        var wave = new CropSchedule(List.of(NORTH),Map.of("oak",1,"vine",1,"pumpkin",1))
                .next(ROUTE,"rubber",Mode.SEED,1,j -> !"jungle".equals(j.target()));
        assertEquals(1,wave.jobs().size());
        assertEquals("spruce",wave.jobs().get(0).target());
    }

    @Test void chooseOtherFieldIfOnlyOneHasTheRightSubstrate() {
        var wave = new CropSchedule(List.of(NORTH,SOUTH),Map.of("oak",1,"vine",1))
                .next(ROUTE,"rubber",Mode.SEED,1,j -> SOUTH.equals(j.field()));
        assertEquals(1,wave.jobs().size());
        assertSame(SOUTH,wave.jobs().get(0).field());
    }

    @Test void harvestScatteredPlantBeforeTryingToMoveIt() {
        var a = new BlockPos3(0,65,0);
        var other = new BlockPos3(4,65,4);
        var nearby = new BlockPos3(2,65,0);
        var field = new Field(NORTH.zone(),List.of(
                new CropPlotState(a,"oak",1,1,1,true,false,false),
                new CropPlotState(other,"vine",1,1,1,true,false,false)),true);
        var step = new CropSchedule.Step(field,Work.CROSS,"jungle",ROUTE.steps().get(0),1);
        assertEquals("vine",CropDispatch.remoteParent(step,List.of(a,nearby),Map.of()));
        assertNull(CropDispatch.remoteParent(step,List.of(a,nearby),Map.of("vine",1)));
    }

    @Test void unloadedFieldCannotContributeImaginarySeeds() {
        var field = new Field(NORTH.zone(),List.of(),false);
        var wave = next(Map.of("oak",2,"pumpkin",1,"vine",1),field);
        assertTrue(wave.jobs().isEmpty());
        assertFalse(wave.waiting().isEmpty());
    }

    @Test void onlyOurConfirmedCrossMayDiscardASickUnwantedResultWithoutASeedBackup() {
        var cross = NORTH.zone().centerPos();
        var bad = new CropPlotState(cross,"slimeplant",1,1,1,false,false,false,false,0,true);
        var clear = CropsNhPlanner.ActionType.CLEAR_UNWANTED_CROP;
        assertTrue(CropSeedBank.isUnwantedOffspring(cross,bad,"stickyCane",clear));
        assertFalse(CropSeedBank.isUnwantedOffspring(null,bad,"stickyCane",clear));
        assertFalse(CropSeedBank.isUnwantedOffspring(cross.offset(1,0,0),bad,"stickyCane",clear));
        assertFalse(CropSeedBank.isUnwantedOffspring(cross,bad,"slimeplant",clear));
        assertFalse(CropSeedBank.isUnwantedOffspring(cross,bad,"stickyCane",
                CropsNhPlanner.ActionType.CLEAR_WRONG_PARENT));
    }

    @Test void canBreedIsAuthoritativeEvenWhenThePlantIsSick() {
        var pos = new BlockPos3(2,4,2);
        var ready = new CropPlotState(pos,"oak",8,10,19,true,false,false,true,0,true);
        var blocked = new CropPlotState(pos,"oak",8,10,19,true,false,false,false,0,true);
        assertTrue(ready.readyParent());
        assertTrue(ready.usablePlant());
        assertFalse(blocked.readyParent());
        assertFalse(blocked.usablePlant());
        var f = new Field(NORTH.zone(),List.of(ready),true);
        assertEquals(1,f.count("oak"));
    }
}
