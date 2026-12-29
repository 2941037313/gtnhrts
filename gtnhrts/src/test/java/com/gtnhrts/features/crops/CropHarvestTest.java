package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CropHarvestTest {
    private static final BlockPos3 POS = new BlockPos3(1,65,1);
    private static final ItemKey REEDS = ItemKey.of("minecraft:reeds",0);
    private static final ItemKey BAG = ItemKey.of("cropsnh:genericSeed#seed=cropsnh:reed,12,13,2,1",0);

    @Test void materialAndFinishedBagsAreSeparate() {
        assertFalse(CropSeedBank.hasBag(Map.of(REEDS,64), "reed"));
        assertFalse(CropSeedBank.hasBag(Map.of(REEDS,64,BAG,0), "reed"));
        assertFalse(CropSeedBank.hasBag(Map.of(BAG,8), "stickyReed"));
        assertTrue(CropSeedBank.hasBag(Map.of(BAG,1), "reed"));
        assertFalse(CropSeedBank.hasBag(Map.of(ItemKey.of("other:seed#seed=reed,1,1,1",0),1), "reed"));
    }

    @Test void collectPlantsAlternativesButCanFetchFinishedBags() {
        var field = new CropSchedule.Field(new CropsFarmZone("a","a",0,0,4,4,65,null),List.of(),true);
        var route = new CropRoute(List.of(),Set.of());
        for (boolean hasBag : List.of(false,true)) {
            var tasks = new CropSchedule(List.of(field),Map.of("reed",8), id -> hasBag)
                    .next(route,"reed",CropPageState.Mode.SEED,1);
            assertEquals(hasBag ? CropSchedule.Work.COLLECT : CropSchedule.Work.MULTIPLY, tasks.jobs().get(0).work());
        }
    }

    @Test void rankingUsesConvenienceOnlyToBreakTies() {
        assertTrue(CropSeedBank.rank(101,true,false,false) > CropSeedBank.rank(100,true,true,true));
        assertTrue(CropSeedBank.rank(100,true,false,false) > CropSeedBank.rank(100,false,false,true));
        assertTrue(CropSeedBank.rank(100,true,true,false) > CropSeedBank.rank(100,true,false,true));
        assertTrue(CropSeedBank.rank(100,true,true,true) > CropSeedBank.rank(100,true,true,false));
    }

    @Test void storageSelectsSameSpeciesBeforeConsideringAttributes() {
        var other = ItemKey.of("cropsnh:genericSeed#seed=stickyReed,31,31,31,1",0);
        var weak = ItemKey.of("cropsnh:genericSeed#seed=reed,1,1,1,1",0);
        var stores = List.of(Map.entry(POS,Map.of(REEDS,64,other,1,weak,1)), Map.entry(POS.up(),Map.of(BAG,1)));
        var goal = new CropBreeding.StatGoal(21,31,1);
        assertEquals(BAG,CropsFarmBuilderAction.resolveBestAvailableSeedKey("reed",stores,goal,true));
        assertNull(CropsFarmBuilderAction.resolveBestAvailableSeedKey("reed",List.of(Map.entry(POS,Map.of(REEDS,8))),null,true));
    }

    @Test void pickupOnlyFollowsActualSameCropBagAndWaitsForLag() {
        assertFalse(CropPickup.matches("reed","reed",false));
        assertFalse(CropPickup.matches("reed","stickyReed",true));
        assertTrue(CropPickup.matches("reed","cropsnh:reed",true));
        assertTrue(CropPickup.waitForDrop(12,0,false));
        assertFalse(CropPickup.waitForDrop(24,0,false));
        assertTrue(CropPickup.waitForDrop(30,25,false));
        assertFalse(CropPickup.waitForDrop(30,25,true));
        assertFalse(CropPickup.waitForDrop(45,25,false));
    }

    @Test void neverRemoveLastSickPlantWithoutBackup() {
        var sick = new CropPlotState(POS,"reed",4,5,6,false,false,false,false,0,true);
        var sick2 = new CropPlotState(POS.up(),"reed",4,5,6,false,false,false,false,0,true);
        var healthy = new CropPlotState(POS.up(),"reed",4,5,6,false,false,false);
        assertTrue(CropSeedBank.needsBackup(List.of(sick,sick2),sick,0));
        assertFalse(CropSeedBank.needsBackup(List.of(sick,healthy),sick,0));
        assertFalse(CropSeedBank.needsBackup(List.of(sick),sick,1));
    }

    @Test void releaseAutomaticSneakWhenStandingBesideThorns() {
        assertFalse(CropFooting.needsSneak(false,true,false,false));
        assertTrue(CropFooting.needsSneak(true,true,false,false));
        assertTrue(CropFooting.needsSneak(false,true,true,false));
        assertTrue(CropFooting.needsSneak(false,false,false,true));
    }

    @Test void delayedPlantingChecksTheActualCropAndStopsAfterThreeAttempts() {
        var planting = new CropPlanting();
        var reed = new CropPlotState(POS,"reed",1,1,1,false,false,false);
        planting.sent(POS,"stickyReed",0);
        assertEquals(CropPlanting.Result.WAIT,planting.check(null,24));
        assertEquals(CropPlanting.Result.CHANGED,planting.check(reed,25));
        assertFalse(planting.pending());
        planting.sent(POS,"reed",50);
        assertEquals(CropPlanting.Result.CONFIRMED,planting.check(reed,55));
        for (int i=1;i<=3;i++) {
            planting.sent(POS,"reed",i*100);
            assertEquals(i == 3 ? CropPlanting.Result.FAILED : CropPlanting.Result.RETRY,planting.check(null,i*100+40));
        }
    }
}
