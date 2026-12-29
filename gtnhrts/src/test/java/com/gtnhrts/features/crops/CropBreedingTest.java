package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.util.*;
import java.io.File;
import com.gtnhrts.api.ui.RegionDrawDraft;
import static org.junit.jupiter.api.Assertions.*;

class CropBreedingTest {
    @Test void sugarCaneCanMutateThroughPoolButDirectRecipeWinsWhenAvailable() {
        String cane = "cropsnh:sugarCane", target = "cropsnh:stickyCane", jungle = "cropsnh:bonsaiJungle";
        CropMutationEdge direct = new CropMutationEdge(target, Arrays.asList(jungle, cane));
        List<CropsNhPlanner.MutationPoolDef> pools = Collections.singletonList(
                new CropsNhPlanner.MutationPoolDef("reed", Arrays.asList(cane, target)));
        List<CropMutationEdge> chain = CropsNhPlanner.planMutationChain(Collections.singleton(cane),
                target, Collections.singletonList(direct), pools,
                (out, pool, known, recipes) -> CropsNhRegistryBridge.chooseBestPoolParents(out, pool, known, recipes, null));
        assertEquals(1, chain.size());
        assertTrue(chain.get(0).poolMutation);
        assertEquals(Arrays.asList(cane, cane), chain.get(0).parents);
        assertSame(direct, CropsNhPlanner.planMutationChain(new HashSet<>(Arrays.asList(jungle, cane)),
                target, Collections.singletonList(direct), pools).get(0));
    }

    private static CropsNhPlanner.CropPlotState plot(int x, String id, boolean doubled) {
        return new CropsNhPlanner.CropPlotState(new BlockPos3(x,64,0), id, 1,1,1, id != null, doubled, false);
    }

    @Test void sameSpeciesNeedsTwoPhysicalParentsAndOnlyOneUpgrade() {
        String id = "cropsnh:sugarCane";
        List<String> parents = Arrays.asList(id, id);
        List<CropsNhPlanner.CropPlotState> plots = new ArrayList<>(Arrays.asList(plot(0,id,false),plot(1,null,false)));
        assertFalse(CropBreeding.reserveForCross(1,0,plots,id,parents));
        assertTrue(CropBreeding.reserveForCross(1,1,plots,id,parents));
        java.util.function.Supplier<CropsNhPlanner.ActionType> next = () -> CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.AUTO_MUTATE, plots, "cropsnh:stickyCane", parents, 21,31,1,
                0,false,Collections.emptySet(),0).type;
        assertEquals(CropsNhPlanner.ActionType.WAIT_GROWTH, next.get());
        plots.add(plot(2,id,false));
        assertTrue(CropBreeding.reserveForCross(1,0,plots,id,parents));
        assertEquals(CropsNhPlanner.ActionType.PLACE_CROSS_STICKS, next.get());
        plots.set(1,plot(1,null,true));
        assertEquals(CropsNhPlanner.ActionType.WAIT_GROWTH, next.get());
    }

    @Test void waitForCrossStickSyncAndStopOnRepeatedFailure() {
        CrossStickPlacement pending = new CrossStickPlacement();
        CropsNhPlanner.CropPlotState single = plot(1,null,false);
        pending.sent(single.pos,true,0);
        assertEquals(CrossStickPlacement.Result.WAIT,pending.check(null,5));
        assertEquals(CrossStickPlacement.Result.CONFIRMED,pending.check(single,10));
        pending.sent(single.pos,false,11);
        assertEquals(CrossStickPlacement.Result.WAIT,pending.check(single,35));
        assertEquals(CrossStickPlacement.Result.CONFIRMED,pending.check(plot(1,null,true),36));
        assertFalse(pending.pending());
        pending.sent(single.pos,false,40);
        assertEquals(CrossStickPlacement.Result.OCCUPIED,pending.check(plot(1,"cropsnh:sugarCane",false),45));
        for (int i = 1; i <= 3; i++) {
            pending.sent(single.pos,false,i*100);
            assertEquals(i == 3 ? CrossStickPlacement.Result.FAILED : CrossStickPlacement.Result.RETRY,
                    pending.check(single,i*100+60));
        }
    }

    @Test void restoresCropAndFieldsWithoutPickingFirstCatalogItem(@TempDir File tmp) {
        File f = new File(tmp,"fields.properties");
        CropsFarmZoneStore store = CropsFarmZoneStore.createIsolatedForTest(f);
        CropPageState page = CropPageState.load(store);
        assertEquals("",page.target);
        store.putZone(new CropsFarmZone("a","甲",0,0,4,4,65,null));
        store.putZone(new CropsFarmZone("b","乙",6,0,10,4,65,null));
        page.target = "cropsnh:lemon";
        page.main = "a";
        page.parallel.add("b");
        page.growth = 15;
        page.improve = false;
        page.save(store);
        store.loadFromFile(f);
        CropPageState restored = CropPageState.load(store);
        assertEquals("cropsnh:lemon",restored.target);
        assertEquals("a",restored.main);
        assertEquals(Collections.singleton("b"),restored.parallel);
        assertEquals(15,restored.growth);
        assertFalse(restored.improve);
        CropPageState.selectZone(store,"b");
        assertTrue(CropPageState.load(store).parallel.isEmpty());
        assertEquals("b",CropPageState.load(store).main);
        store.removeZone("b");
        assertEquals("",CropPageState.load(store).main);
        assertEquals("cropsnh:lemon",CropPageState.load(store).target);
    }

    @Test void farmDraftUsesGroundCornersAndKeepsInvalidSelectionEditable() {
        BlockPos3 a = new BlockPos3(5,63,5);
        RegionDrawDraft draft = RegionDrawDraft.beginFarm("甲","a");
        try {
            assertTrue(RegionDrawDraft.drawingFarm());
            assertTrue(draft.isRedraw());
            assertEquals(64,RegionDrawDraft.farmCropY(a,new BlockPos3(3,63,3)));
            assertEquals(-1,RegionDrawDraft.farmCropY(a,new BlockPos3(6,63,7)));
            assertFalse(RegionDrawDraft.commitActive(a,new BlockPos3(8,64,8)).ok);
            assertSame(draft,RegionDrawDraft.getActive());
        } finally {
            RegionDrawDraft.clear();
        }
        assertFalse(RegionDrawDraft.drawingFarm());
    }

    @Test void onlyIndependentBranchesRunTogether() {
        CropMutationEdge a = new CropMutationEdge("a",Arrays.asList("x","y"));
        CropMutationEdge b = new CropMutationEdge("b",Arrays.asList("x","z"));
        CropMutationEdge goal = new CropMutationEdge("goal",Arrays.asList("a","b"));
        List<CropMutationEdge> chain = Arrays.asList(a,b,goal);
        Set<String> stock = new HashSet<>(Arrays.asList("cropsnh:x","y","z"));
        assertEquals(Arrays.asList(a,b),CropBreeding.ready(chain,stock,3));
        assertEquals(Collections.singletonList(a),CropBreeding.ready(chain,stock,1));
        stock.add("a");
        assertEquals(Collections.singletonList(b),CropBreeding.ready(chain,stock,2));
        stock.add("b");
        assertEquals(Collections.singletonList(goal),CropBreeding.ready(chain,stock,2));
    }

    @Test void sharedParentsLeaveSeedsForWaitingFieldsAfterFirstPlanting() {
        assertFalse(CropBreeding.spareForOtherFields(1,2,false));
        assertTrue(CropBreeding.spareForOtherFields(1,0,true));
        assertTrue(CropBreeding.spareForOtherFields(2,2,true));
        assertFalse(CropBreeding.spareForOtherFields(3,2,true));
    }

    @Test void betterSeedInHandStopsRepeatedHarvestOfSameOffspring() {
        List<CropsNhPlanner.CropPlotState> plots = Arrays.asList(
                new CropsNhPlanner.CropPlotState(new BlockPos3(0,4,0),"a",2,2,1,true,false,false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(1,4,0),"a",6,7,1,true,true,false));
        CropsNhPlanner.FarmAction a = CropsNhPlanner.computeNextAction(CropsNhPlanner.Mode.STAT_LEVEL,
                plots,"a",Collections.singletonList("a"),21,31,1,CropsNhPlanner.statScore(6,7,1,21,31,1),
                true,Collections.singleton("a"),0);
        assertNotEquals(CropsNhPlanner.ActionType.HARVEST_UPGRADE_PARENT,a.type);
    }

    @Test void boundariesIncludeSoilButExcludeNeighbors() {
        CropsFarmZone z = new CropsFarmZone("a","a",0,0,4,4,65,null);
        assertTrue(CropBreeding.inBounds(z,new BlockPos3(0,63,4)));
        assertFalse(CropBreeding.inBounds(z,new BlockPos3(0,62,4)));
        assertFalse(CropBreeding.inBounds(z,new BlockPos3(5,65,4)));
        assertTrue(CropBreeding.overlap(z,new CropsFarmZone("b","",4,4,9,9,68,null)));
        assertFalse(CropBreeding.overlap(z,new CropsFarmZone("c","",5,4,9,9,65,null)));
    }

    @Test void levelingRequiresActualTargetAndHandlesOldZeroRe() {
        assertTrue(CropBreeding.meets(21,31,1,21,31,0));
        assertFalse(CropBreeding.meets(20,31,1,21,31,1));
        assertTrue(CropBreeding.meets(22,31,1,21,31,1));
        assertFalse(CropBreeding.meets(21,30,1,21,31,1));
        assertTrue(CropBreeding.meets(21,31,2,21,31,1));
        assertFalse(CropBreeding.meets(21,31,0,21,31,0));
    }

    @Test void allThreeStatsAreIndependentMinimums() {
        var goal = new CropBreeding.StatGoal(23, 25, 28);
        int targetScore = goal.score(new int[]{23, 25, 28});
        for (int gr : List.of(22, 23, 31)) {
            for (int ga : List.of(24, 25, 31)) {
                for (int re : List.of(27, 28, 31)) {
                    boolean meets = gr >= 23 && ga >= 25 && re >= 28;
                    assertEquals(meets, goal.accepts(gr, ga, re));
                    assertEquals(meets, goal.score(new int[]{gr, ga, re}) == targetScore);
                }
            }
        }
        var perfect = new CropBreeding.StatGoal(31, 31, 31);
        assertFalse(perfect.accepts(31, 31, 30));
        assertFalse(perfect.accepts(31, 30, 31));
        assertFalse(perfect.accepts(30, 31, 31));
        assertTrue(perfect.accepts(31, 31, 31));
    }

    @Test void lostParentRackIsRestoredBeforeReplacingTheSurvivor() {
        var left = plot(0,null,false);
        var center = plot(1,null,false);
        var right = plot(2,"oak",false);
        List<CropsNhPlanner.CropPlotState> plots = new ArrayList<>(List.of(center,right));
        var seats = List.of(left.pos,right.pos);
        java.util.function.Supplier<CropsNhPlanner.FarmAction> next = () -> CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.STAT_LEVEL,plots,"oak",List.of(),31,31,31,200,false,Set.of("oak"),
                0,seats,List.of(center.pos),null);
        assertEquals(CropsNhPlanner.ActionType.RESTORE_PARENT_STICK,next.get().type);
        assertEquals(left.pos,next.get().targetPos);
        plots.add(left);
        assertEquals(CropsNhPlanner.ActionType.PLANT_PARENT_SEED,next.get().type);
        assertEquals(left.pos,next.get().targetPos);
        plots.set(2,plot(0,"oak",false));
        assertEquals(CropsNhPlanner.ActionType.REPLACE_WEAKEST_PARENT,next.get().type);
    }

    @Test void lostParentUsesFixedRoleAndLeavesOtherCellsAlone() {
        var left = plot(0,"oak",false);
        var center = plot(1,null,true);
        var right = plot(2,null,false);
        var action = CropsNhPlanner.computeNextAction(CropsNhPlanner.Mode.AUTO_MUTATE,
                List.of(left,center),"spruce",List.of("oak","pumpkin"),31,31,31,0,false,Set.of(),
                0,List.of(left.pos,right.pos),List.of(center.pos),null);
        assertEquals(CropsNhPlanner.ActionType.RESTORE_PARENT_STICK,action.type);
        assertEquals(right.pos,action.targetPos);
        assertEquals("pumpkin",action.cropHint);
    }

    @Test void growthCanReach31WithoutChangingExistingTargets(@TempDir File tmp) {
        File file = new File(tmp, "fields.properties");
        var store = CropsFarmZoneStore.createIsolatedForTest(file);
        CropPageState page = CropPageState.load(store);
        assertEquals(21, page.growth);
        for (int gr : List.of(1, 21, 23, 24, 25, 30, 31)) {
            page.growth = gr;
            page.save(store);
            store.loadFromFile(file);
            assertEquals(gr, CropPageState.load(store).growth);
            assertTrue(CropBreeding.meets(gr, 31, 1, gr, 31, 1));
        }
        assertEquals(1, CropBreeding.clampGrowth(0));
        assertEquals(31, CropBreeding.clampGrowth(32));
        assertFalse(CropBreeding.meets(32, 31, 1, 32, 31, 1));
    }

    @Test void seedRankingAndCompletionFollowChosenGrowth() {
        var cap = new CropBreeding.StatGoal(31, 31, 1);
        var previous = new CropBreeding.StatGoal(23, 31, 1);
        int[] high = {31, 31, 1}, low = {23, 31, 1};
        assertTrue(cap.score(high) > cap.score(low));
        assertEquals(previous.score(low), previous.score(high));
        assertTrue(cap.accepts(31, 31, 1));
        assertFalse(cap.accepts(30, 31, 1));
        assertFalse(cap.accepts(31, 30, 1));
        assertTrue(cap.accepts(31, 31, 2));
        assertTrue(previous.accepts(31, 31, 1));

        Map<String,int[]> bank = new HashMap<>();
        assertTrue(CropBreeding.record(bank, "x", low));
        assertTrue(CropBreeding.record(bank, "x", high));
        assertArrayEquals(high, bank.get("x"));
        assertTrue(CropBreeding.record(bank, "x", new int[]{31,31,31}));
        assertFalse(CropBreeding.record(bank, "x", high));
    }

    @Test void offspringAtOrAboveTheMinimumIsHarvestedEvenWhenParentsQualify() {
        var left = new CropsNhPlanner.CropPlotState(new BlockPos3(0,64,0),"x",30,31,1,true,false,false);
        var right = new CropsNhPlanner.CropPlotState(new BlockPos3(2,64,0),"x",30,31,1,true,false,false);
        var child = new CropsNhPlanner.CropPlotState(new BlockPos3(1,64,0),"x",31,31,1,true,false,false);
        var plots = List.of(left, right, child);
        for (int gr : List.of(23, 31)) {
            var action = CropsNhPlanner.computeNextAction(CropsNhPlanner.Mode.STAT_LEVEL, plots,
                    "x", List.of("x"), gr, 31, 1, Integer.MIN_VALUE, false, Set.of(), 0);
            assertEquals(CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION, action.type);
            assertEquals(child.pos, action.targetPos);
        }
    }

    @Test void keepImmatureOffspringAboveGoalAndUpgradeWhenOnlyResistanceImproves() {
        var parent = new CropsNhPlanner.CropPlotState(new BlockPos3(0,64,0),"x",23,31,25,true,false,false);
        var pos = new BlockPos3(1,64,0);
        var child = new CropsNhPlanner.CropPlotState(pos,"x",31,31,26,false,false,false);
        var wait = CropsNhPlanner.computeNextAction(CropsNhPlanner.Mode.STAT_LEVEL, List.of(parent, child),
                "x", List.of("x"), 23, 31, 25, Integer.MIN_VALUE, false, Set.of(), 0);
        assertEquals(CropsNhPlanner.ActionType.WAIT_GROWTH, wait.type);

        var mature = new CropsNhPlanner.CropPlotState(pos,"x",31,31,26,true,false,false);
        var upgrade = CropsNhPlanner.computeNextAction(CropsNhPlanner.Mode.STAT_LEVEL, List.of(parent, mature),
                "x", List.of("x"), 23, 31, 31, Integer.MIN_VALUE, false, Set.of(), 0);
        assertEquals(CropsNhPlanner.ActionType.HARVEST_UPGRADE_PARENT, upgrade.type);
        assertEquals(pos, upgrade.targetPos);
    }

    @Test void bankRetainsBestAndHistoryDoesNotCreateInventory() {
        Map<String,int[]> bank = new HashMap<>();
        assertTrue(CropBreeding.record(bank,"x",new int[]{21,31,1}));
        assertFalse(CropBreeding.record(bank,"x",new int[]{21,29,1}));
        assertArrayEquals(new int[]{21,31,1},bank.get("x"));
        List<CropMutationEdge> chain = Collections.singletonList(new CropMutationEdge("a",Arrays.asList("x","y")));
        assertTrue(CropBreeding.ready(chain,Collections.singleton("y"),2).isEmpty());
        assertEquals("缺亲本 x",CropBreeding.missing("a",Collections.singleton("y"),chain,Collections.emptyList()).get(0));
    }

    @Test void zoneDataSurvivesReloadAndCancelDoesNotClearBank(@TempDir File tmp) {
        File f = new File(tmp,"zone.properties");
        CropsFarmZoneStore store = CropsFarmZoneStore.createIsolatedForTest(f);
        store.putZone(new CropsFarmZone("farm","田",0,0,4,4,65,null));
        store.putBreeding("rotation","test");
        store.putBreeding("seeds","seed");
        store.loadFromFile(f);
        assertEquals("test",store.getBreeding("rotation"));
        store.putBreeding("rotation",null);
        store.loadFromFile(f);
        assertNull(store.getBreeding("rotation"));
        assertEquals("seed",store.getBreeding("seeds"));
        assertEquals("田",store.getZone("farm").name);
    }
}
