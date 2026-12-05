package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.ActiveMachineRun;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.actions.ChestIndexAction;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless unit tests verifying smart task scheduling, zero-walk virtual backpacks,
 * multi-chest shopping sweeps, live nearest-station rebinding, projected craft-chain accounting,
 * travel-vs-wait inline ROI, friendly stall diagnostics, and storage cache hydration.
 */
class SmartSchedulerOptimizationTest {

    @Test
    void zeroWalkCarriedBackpacksHaveZeroDistanceAndTierZeroRouting() {
        BlockPos3 feet = new BlockPos3(120, 64, -240);
        BlockPos3 backpackMain = new BlockPos3(2, WorldStation.VIRTUAL_BACKPACK_Y, 0);
        BlockPos3 backpackWorn = new BlockPos3(0, WorldStation.VIRTUAL_BACKPACK_Y, 1);
        BlockPos3 physicalNear = new BlockPos3(123, 64, -240);
        BlockPos3 physicalFar = new BlockPos3(160, 64, -240);

        assertTrue(WorldStation.isZeroWalkVirtualStorage(WorldStation.AE2_WIRELESS_POS));
        assertTrue(WorldStation.isZeroWalkVirtualStorage(backpackMain));
        assertTrue(WorldStation.isZeroWalkVirtualStorage(backpackWorn));
        assertFalse(WorldStation.isZeroWalkVirtualStorage(physicalNear));
        assertFalse(WorldStation.isZeroWalkVirtualStorage(null));

        assertEquals(0.0D, WorldStation.effectiveStorageDistSq(backpackMain, feet));
        assertEquals(0.0D, StationRegistry.effectiveStorageDistSq(backpackMain, feet));
        assertEquals(0.0D, ChestIndexAction.Routing.travelScore(feet, backpackMain));
        assertEquals(0.0D, ChestIndexAction.Routing.travelScore(feet, backpackWorn));

        // Tier 0 routing: AE2 Wireless + carried backpacks go FIRST and NEVER shift player position away from feet!
        Set<BlockPos3> findItPriority = new HashSet<>(Collections.singletonList(physicalFar));
        List<BlockPos3> ordered = ChestIndexAction.Routing.sortNearestNeighbor(
                Arrays.asList(physicalNear, physicalFar, backpackMain, WorldStation.AE2_WIRELESS_POS),
                feet, findItPriority);
        assertEquals(
                Arrays.asList(WorldStation.AE2_WIRELESS_POS, backpackMain, physicalFar, physicalNear),
                ordered);

        // StorageSelector: carried backpack (0 footsteps) must beat physical chest 3m away!
        BlockPos3 chosenFetch = StationRegistry.StorageSelector.selectBestFetch(
                Arrays.asList(
                        new StationRegistry.StorageSelector.FetchCandidate(physicalNear, 2, 3, true, 128),
                        new StationRegistry.StorageSelector.FetchCandidate(backpackMain, 1, 0, true, 64)),
                feet);
        assertEquals(backpackMain, chosenFetch,
                "Carried virtual backpack must have 0 walk cost instead of a y=-1100 vertical penalty");

        // Deposit selector must skip virtual backpacks (y=-1100) while still honoring physical chests & AE2 Wireless
        BlockPos3 chosenDeposit = StationRegistry.StorageSelector.selectBestDeposit(
                Arrays.asList(
                        new StationRegistry.StorageSelector.DepositCandidate(backpackMain, 27),
                        new StationRegistry.StorageSelector.DepositCandidate(physicalNear, 18)),
                feet, 6);
        assertEquals(physicalNear, chosenDeposit,
                "Overflow deposits must target world chests or AE2 Wireless, never carried backpack virtual coords");
    }

    @Test
    void storageSelectorWidensClusterOnlyWhenMandatoryMatchesStrictlyIncrease() {
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        BlockPos3 chest2m = new BlockPos3(2, 64, 0);
        BlockPos3 chest8mAllMandatory = new BlockPos3(8, 64, 0);
        BlockPos3 chest8mUpcomingOnly = new BlockPos3(0, 64, 8);
        BlockPos3 chest35mFar = new BlockPos3(35, 64, 0);

        // 8m chest (<= minDist + 8.0 = 10.0) covering 3 mandatory items beats 2m chest covering only 1 mandatory item
        BlockPos3 consolidated = StationRegistry.StorageSelector.selectBestFetch(
                Arrays.asList(
                        new StationRegistry.StorageSelector.FetchCandidate(chest2m, 1, 0, true, 64),
                        new StationRegistry.StorageSelector.FetchCandidate(chest8mAllMandatory, 3, 1, true, 192)),
                feet);
        assertEquals(chest8mAllMandatory, consolidated,
                "Slightly further chest in same storage room covering strictly more mandatory items saves a chest open");

        // 8m chest with SAME mandatory count (1 == 1) and only extra upcoming matches must NOT skip 2m chest
        BlockPos3 keepNear = StationRegistry.StorageSelector.selectBestFetch(
                Arrays.asList(
                        new StationRegistry.StorageSelector.FetchCandidate(chest2m, 1, 0, true, 64),
                        new StationRegistry.StorageSelector.FetchCandidate(chest8mUpcomingOnly, 1, 5, true, 320)),
                feet);
        assertEquals(chest2m, keepNear);

        // Distant chest (35m > 2m + 8m) must NEVER preempt nearby chest
        BlockPos3 rejectCrossBase = StationRegistry.StorageSelector.selectBestFetch(
                Arrays.asList(
                        new StationRegistry.StorageSelector.FetchCandidate(chest35mFar, 4, 6, true, 512),
                        new StationRegistry.StorageSelector.FetchCandidate(chest2m, 1, 0, true, 64)),
                feet);
        assertEquals(chest2m, rejectCrossBase);
    }

    @Test
    void shoppingSweepPolicyChainsNearbyStorageClusterWithoutMachinePingPong() {
        BlockPos3 drawer1 = new BlockPos3(1, 64, 0);
        BlockPos3 drawer2 = new BlockPos3(3, 64, 0);
        BlockPos3 drawer3 = new BlockPos3(6, 64, 0);
        BlockPos3 distantChest = new BlockPos3(32, 64, 0);

        Set<BlockPos3> visited = new HashSet<>(Collections.singletonList(drawer1));
        List<StationRegistry.StorageSelector.FetchCandidate> candidates = Arrays.asList(
                new StationRegistry.StorageSelector.FetchCandidate(drawer1, 2, 2, true, 128),
                new StationRegistry.StorageSelector.FetchCandidate(drawer2, 1, 0, true, 64),
                new StationRegistry.StorageSelector.FetchCandidate(drawer3, 0, 2, false, 128),
                new StationRegistry.StorageSelector.FetchCandidate(distantChest, 3, 4, true, 256));

        // Stop #2 from drawer1: picks drawer2 (remaining mandatory deficit within 14m)
        BlockPos3 stop2 = ProductionJob.ShoppingSweepPolicy.selectNextSweepChest(
                candidates, drawer1, visited, 1, 20, false);
        assertEquals(drawer2, stop2);
        visited.add(stop2);

        // Stop #3 from drawer2: mandatory deficits done -> chains drawer3 for upcoming inputs/tools within 14m!
        BlockPos3 stop3 = ProductionJob.ShoppingSweepPolicy.selectNextSweepChest(
                candidates, drawer2, visited, 2, 16, false);
        assertEquals(drawer3, stop3);
        visited.add(stop3);

        // Stop #4 from drawer3: only distantChest (26m > 14m) remains -> sweep ends cleanly!
        assertNull(ProductionJob.ShoppingSweepPolicy.selectNextSweepChest(
                candidates, drawer3, visited, 3, 14, false));

        // Guards: stop when carrying unprotected hot item, low free slots (<= 8), or >= 6 stops
        assertFalse(ProductionJob.ShoppingSweepPolicy.canContinueSweep(1, 20, true));
        assertFalse(ProductionJob.ShoppingSweepPolicy.canContinueSweep(1, 8, false));
        assertFalse(ProductionJob.ShoppingSweepPolicy.canContinueSweep(6, 20, false));
        assertTrue(ProductionJob.ShoppingSweepPolicy.canContinueSweep(5, 9, false));

        // Solid pre-fetch cap raised from 64 to Math.min(256, actualUpcomingDemand) within extraSlotBudget
        assertEquals(192, ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                0, 16, 192, 500, 64, false, 4));
        assertEquals(256, ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                0, 0, 400, 500, 64, false, 6));
        assertEquals(128, ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                0, 0, 192, 500, 64, false, 2),
                "Should clamp cleanly to 2 available slots (128 items) instead of skipping pre-fetch altogether");
        assertEquals(0, ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                0, 0, 4, 10, 1, false, 0),
                "Must take 0 optional items when extraSlotBudget is 0");
    }

    @Test
    void stationSelectionPolicyDynamicallyPicksNearestLiveStationAndHonorsOpenWorkbench() {
        BlockPos3 feet = new BlockPos3(50, 64, 50);
        WorldStation plannedFarTable = WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Spawn Table");
        WorldStation nearVanillaTable = WorldStation.craftingStation(new BlockPos3(52, 64, 50), "Workshop Table");
        WorldStation farTicTable = WorldStation.tinkersCraftingStation(new BlockPos3(80, 64, 50));
        WorldStation localTicTable = WorldStation.tinkersCraftingStation(new BlockPos3(57, 64, 50));

        ItemKey chestItem = ItemKey.of("minecraft:chest", 0, "Chest");
        ItemKey plank = ItemKey.of("minecraft:planks", 0, "Oak Planks");
        RecipeStep craft3x3 = new RecipeStep("test:chest", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(IngredientSpec.consumed(plank, 8)),
                null, true, chestItem, 1, Collections.emptyList());
        ProductionPlan.PlannedStage craftStage = new ProductionPlan.PlannedStage(
                0, craft3x3, plannedFarTable, 1, 1,
                Collections.singletonMap(plank, 8), Collections.emptyList());

        // 1. Far TiC table (30m away) must NOT beat local Vanilla Crafting Table (2m away)
        WorldStation picked = ProductionJob.StationSelectionPolicy.selectNearestNonMachineStation(
                Arrays.asList(plannedFarTable, nearVanillaTable, farTicTable),
                craftStage, feet, null, Collections.emptySet());
        assertEquals(nearVanillaTable.pos, picked.pos);

        // 2. Local TiC table within <= 8m of nearest workbench (7m vs 2m -> diff 5m <= 8m) is preferred
        WorldStation pickedTic = ProductionJob.StationSelectionPolicy.selectNearestNonMachineStation(
                Arrays.asList(plannedFarTable, nearVanillaTable, localTicTable),
                craftStage, feet, null, Collections.emptySet());
        assertEquals(localTicTable.pos, pickedTic.pos);

        // 3. Already-open Crafting Station GUI always wins immediately (0 walk, 0 GUI close!)
        WorldStation pickedOpen = ProductionJob.StationSelectionPolicy.selectNearestNonMachineStation(
                Arrays.asList(plannedFarTable, nearVanillaTable, localTicTable),
                craftStage, feet, plannedFarTable.pos, Collections.emptySet());
        assertEquals(plannedFarTable.pos, pickedOpen.pos);

        // 4. Cauldron & Water Source dynamically rebind to nearest station to live feet
        WorldStation farCauldron = WorldStation.cauldron(new BlockPos3(0, 64, 0));
        WorldStation nearCauldron = WorldStation.cauldron(new BlockPos3(51, 64, 52));
        ItemKey impureDust = ItemKey.of("gregtech:gt.metaitem.01", 3000, "Impure Iron Dust");
        ItemKey pureDust = ItemKey.of("gregtech:gt.metaitem.01", 2000, "Iron Dust");
        RecipeStep washStep = new RecipeStep("test:wash", RecipeStep.Kind.CAULDRON_WASH, "gt.recipe.cauldron",
                0, -1, 5, Collections.singletonList(IngredientSpec.consumed(impureDust, 1)),
                null, false, pureDust, 1, Collections.emptyList());
        ProductionPlan.PlannedStage washStage = new ProductionPlan.PlannedStage(
                0, washStep, farCauldron, 4, 4,
                Collections.singletonMap(impureDust, 4), Collections.emptyList());
        WorldStation pickedCauldron = ProductionJob.StationSelectionPolicy.selectNearestNonMachineStation(
                Arrays.asList(farCauldron, nearCauldron), washStage, feet, null, Collections.emptySet());
        assertEquals(nearCauldron.pos, pickedCauldron.pos);

        // 5. Casting Table only rebinds to another table on the SAME linked Smeltery
        BlockPos3 smelteryA = new BlockPos3(10, 65, 10);
        BlockPos3 smelteryB = new BlockPos3(50, 65, 50);
        WorldStation tableA1 = WorldStation.ticCastingTable(new BlockPos3(12, 64, 10), smelteryA, new BlockPos3(12, 65, 10));
        WorldStation tableA2Nearer = WorldStation.ticCastingTable(new BlockPos3(14, 64, 12), smelteryA, new BlockPos3(14, 65, 12));
        WorldStation tableBWrongSmeltery = WorldStation.ticCastingTable(new BlockPos3(51, 64, 50), smelteryB, new BlockPos3(51, 65, 50));
        RecipeStep castStep = new RecipeStep("test:cast", RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table",
                0, -1, 40, Collections.emptyList(), null, false, pureDust, 1, Collections.emptyList());
        ProductionPlan.PlannedStage castStage = new ProductionPlan.PlannedStage(
                0, castStep, tableA1, 1, 1, Collections.emptyMap(), Collections.emptyList());
        WorldStation pickedCast = ProductionJob.StationSelectionPolicy.selectNearestNonMachineStation(
                Arrays.asList(tableA1, tableA2Nearer, tableBWrongSmeltery), castStage, feet, null, Collections.emptySet());
        assertEquals(tableA2Nearer.pos, pickedCast.pos,
                "Must pick nearest Casting Table attached to the SAME Smeltery without crossing to an empty Smeltery");
    }

    @Test
    void projectedInventoryDeductsConsumedInputsBeforeCheckingChainedCraft() {
        WorldStation table = WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table");
        ItemKey bronzePlate = ItemKey.of("gregtech:gt.metaitem.01", 17300, "Bronze Plate");
        ItemKey bronzeHull = ItemKey.of("gregtech:gt.blockmachines", 1, "Bronze Machine Hull");
        ItemKey bronzePipe = ItemKey.of("gregtech:gt.blockmachines", 5121, "Bronze Fluid Pipe");
        ItemKey wrench = ItemKey.of("gregtech:gt.metatool.01", 16, "Wrench");

        RecipeStep hullStep = new RecipeStep("craft:hull", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(IngredientSpec.consumed(bronzePlate, 8)),
                null, true, bronzeHull, 1, Collections.emptyList());
        RecipeStep pipeStep = new RecipeStep("craft:pipe", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, Arrays.asList(IngredientSpec.consumed(bronzePlate, 6), IngredientSpec.nonConsumedCatalyst(wrench)),
                null, true, bronzePipe, 2, Collections.emptyList());

        ProductionPlan.PlannedStage stage0 = new ProductionPlan.PlannedStage(
                0, hullStep, table, 1, 1, Collections.singletonMap(bronzePlate, 8), Collections.emptyList());
        ProductionPlan.PlannedStage stage1 = new ProductionPlan.PlannedStage(
                1, pipeStep, table, 1, 2, Collections.singletonMap(bronzePlate, 6), Collections.singletonList(wrench));
        ProductionPlan plan = ProductionPlan.ok(
                bronzePipe, 2, Arrays.asList(stage0, stage1), Collections.emptyMap(), Collections.emptyMap(), null);

        // Player only holds 8 Bronze Plates: Stage 0 consumes all 8, leaving 0 (< 6 needed by Stage 1)!
        Map<ItemKey, Integer> invOnly8 = new LinkedHashMap<>();
        invOnly8.put(bronzePlate, 8);
        invOnly8.put(wrench, 1);
        assertFalse(ProductionJob.canChainNextCraftOnOpenStation(
                plan, new boolean[2], Collections.emptySet(), stage0, invOnly8),
                "Must NOT keep Crafting Table open when Stage 0 consumes the shared Bronze Plates needed by Stage 1");

        // Player holds all 14 Bronze Plates + Wrench -> 14 - 8 = 6 remaining >= 6 -> keep GUI open!
        Map<ItemKey, Integer> invAll14 = new LinkedHashMap<>();
        invAll14.put(bronzePlate, 14);
        invAll14.put(wrench, 1);
        assertTrue(ProductionJob.canChainNextCraftOnOpenStation(
                plan, new boolean[2], Collections.emptySet(), stage0, invAll14));
    }

    @Test
    void travelAwareDispatchPolicyUsesInlineFullModeWhenWalkExceedsCraftTime() {
        // 1.5s (30 ticks) or 3.0s (60 ticks) singleblock craft with nearest other work 30m away -> stay inline (Mode.FULL)!
        assertFalse(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                false, false, false, false, 30, true, 30.0D));
        assertFalse(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                false, false, false, false, 60, true, 30.0D));

        // 2.5s (50 ticks) craft with an adjacent parallel machine 2m away (roundTripTicks = 16) -> run async (LOAD_ONLY)!
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                false, false, false, false, 50, true, 2.0D));

        // Solo craft with zero other ready work stays inline up to 80 ticks (4s), async above 80 ticks
        assertFalse(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                false, false, false, false, 75, false, Double.POSITIVE_INFINITY));
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                false, false, false, false, 200, false, Double.POSITIVE_INFINITY));

        // Safety & correctness overrides: multiblock, unprotected hot output, chanced output, multi-stack always async
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                true, false, false, false, 20, false, Double.POSITIVE_INFINITY));
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                false, true, false, false, 20, false, Double.POSITIVE_INFINITY));
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                false, false, true, false, 20, false, Double.POSITIVE_INFINITY));
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldRunAsync(
                false, false, false, true, 20, false, Double.POSITIVE_INFINITY));

        // Adjacent collect preemption (<= 5.5m finished machine beats walking across base)
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldPreemptWithAdjacentCollect(4.0D, false));
        assertFalse(ProductionJob.TravelAwareDispatchPolicy.shouldPreemptWithAdjacentCollect(4.0D, true));
        assertFalse(ProductionJob.TravelAwareDispatchPolicy.shouldPreemptWithAdjacentCollect(8.0D, false));

        // ActiveMachineRun uses dynamically assigned higher-tier machine overclock for runtime estimation
        ItemKey plate = ItemKey.of("gregtech:gt.metaitem.01", 17300, "Bronze Plate");
        WorldStation lvBender = WorldStation.gtMachine(new BlockPos3(0, 64, 0), "gt.recipe.bender", "LV Bender", 1, 221, 1);
        WorldStation hvBender = WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.bender", "HV Bender", 3, 223, 1);
        RecipeStep bendStep = new RecipeStep("gt:bend", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender",
                1, 1, 80, Collections.emptyList(), null, false, plate, 1, Collections.emptyList());
        ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(
                0, bendStep, lvBender, 1, 1, Collections.emptyMap(), Collections.emptyList());
        ActiveMachineRun hvRun = new ActiveMachineRun(stage, hvBender, 100L);
        assertEquals(20, hvRun.estimatedAssignedDurationTicks(), "HV tier 3 overclocks LV tier 1 80t recipe by 4x to 20t");
    }

    @Test
    void stepTextReportsPauseAndFurnaceSuspendAndStallFormatterProducesFriendlyChinese() {
        ItemKey plank = ItemKey.of("minecraft:planks", 0, "橡木木板");
        RecipeStep step = new RecipeStep("craft:plank", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Collections.emptyList(), null, false, plank, 4, Collections.emptyList());
        ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(
                0, step, null, 1, 4, Collections.emptyMap(), Collections.emptyList());
        ProductionPlan plan = ProductionPlan.ok(
                plank, 4, Collections.singletonList(stage), Collections.emptyMap(), Collections.emptyMap(), null);

        ProductionJob job = new ProductionJob(plan);
        job.pauseByUser(null);
        assertTrue(job.isUserPaused());
        assertTrue(job.getCurrentStepText().contains("已暂停"), "Paused job step text must clearly report user pause");

        job.resumeFromPause();
        assertFalse(job.isUserPaused());

        job.setFurnaceSuspendedState(true, false);
        assertTrue(job.getCurrentStepText().contains("熔炉烧制挂起中"));
        job.setFurnaceSuspendedState(true, true);
        assertTrue(job.getCurrentStepText().contains("烧制已完成"));

        String friendly = ProductionJob.formatFriendlyStallMessage(
                "青铜板", "基础卷板机",
                Collections.singletonList("青铜锭 (0/2)"),
                Collections.singletonList("扳手"),
                Collections.emptyList(),
                true, false);
        assertTrue(friendly.contains("调度受阻（工序「青铜板」）"));
        assertTrue(friendly.contains("缺少材料 青铜锭 (0/2)"));
        assertTrue(friendly.contains("缺少工具/模具 扳手"));
        assertTrue(friendly.contains("无可用机器/工作站（基础卷板机）"));
        assertFalse(friendly.contains("MISS_IN"));
        assertFalse(friendly.contains("NO_FREE_STATION"));
    }

    @Test
    void storageCacheStorePersistsTimestampsAndHydratesOreTagsSafelyInHeadlessMode(@TempDir Path tempDir) {
        File cacheFile = tempDir.resolve("test_world_d0.dat").toFile();
        BlockPos3 chestPos = new BlockPos3(10, 64, -5);
        Set<String> ores = new LinkedHashSet<>(Arrays.asList("ingotBronze", "ingotAnyBronze"));
        ItemKey bronzeIngot = new ItemKey("gregtech:gt.metaitem.01", 11300, "Bronze Ingot", ores);
        ItemKey oxygenFluid = ItemKey.fluid("oxygen", "Oxygen");

        Map<BlockPos3, Map<ItemKey, Integer>> toSave = new LinkedHashMap<>();
        Map<ItemKey, Integer> chestMap = new LinkedHashMap<>();
        chestMap.put(bronzeIngot, 64);
        chestMap.put(oxygenFluid, 4000);
        toSave.put(chestPos, chestMap);

        Map<BlockPos3, Integer> freeSlots = Collections.singletonMap(chestPos, 19);
        long customTs = 1_700_000_123_456L;
        Map<BlockPos3, Long> timestamps = Collections.singletonMap(chestPos, customTs);

        StorageCacheStore.saveToFile(cacheFile, toSave, freeSlots, timestamps);

        Map<BlockPos3, Map<ItemKey, Integer>> loadedContents = new LinkedHashMap<>();
        Map<BlockPos3, Integer> loadedFree = new HashMap<>();
        Map<BlockPos3, Long> loadedTs = new HashMap<>();
        int count = StorageCacheStore.loadFromFile(cacheFile, loadedContents, loadedFree, loadedTs);

        assertEquals(1, count);
        assertEquals(19, loadedFree.get(chestPos));
        assertEquals(customTs, loadedTs.get(chestPos));

        Map<ItemKey, Integer> loadedChest = loadedContents.get(chestPos);
        assertNotNull(loadedChest);
        ItemKey loadedBronze = null;
        for (ItemKey k : loadedChest.keySet()) {
            if ("gregtech:gt.metaitem.01".equals(k.registryId) && k.meta == 11300) {
                loadedBronze = k;
                break;
            }
        }
        assertNotNull(loadedBronze);
        assertTrue(loadedBronze.hasOreTag("ingotBronze"), "Persisted/hydrated OreDict tags must survive cache reload");
        assertTrue(loadedBronze.hasOreTag("ingotAnyBronze"));
    }
}
