package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.actions.CraftStationAction;
import com.gtnhrts.execution.actions.MultiblockProcessAction;
import com.gtnhrts.execution.actions.StorageDepositAction;
import com.gtnhrts.execution.actions.StorageFetchAction;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.nei.NeiCraftingOverlayHelper;
import com.gtnhrts.recipe.IRecipeSource;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless unit tests verifying crafting reliability, GUI fast-burst NBT/tool safety,
 * NEI 1-to-1 + shaped coordinate matching &amp; offset restoration, zero-walk 2x2 planning,
 * distance-aware 3x3 &amp; parallel sharding, Multi-Input Hatch stay-open + nearest-neighbor hatch routing,
 * and storage withdraw/eviction policies.
 */
class CraftReliabilityFixesTest {

    static class BaseMockOverlayHandler {
        protected int offsetx = 5;
        protected int offsety = 11;
    }

    static final class SubMockTinkersOverlayHandler extends BaseMockOverlayHandler {
        int getOx() {
            return offsetx;
        }

        int getOy() {
            return offsety;
        }
    }

    @Test
    void guiClickDriverFastBurstStopsBeforeNbtDamageableOrUnstackablePickup() {
        // Sensitive item classifier
        assertFalse(GuiClickDriver.CooldownPolicy.isSensitiveItem(false, false, 64));
        assertTrue(GuiClickDriver.CooldownPolicy.isSensitiveItem(true, false, 1), "Damageable GT tools are sensitive");
        assertTrue(GuiClickDriver.CooldownPolicy.isSensitiveItem(false, true, 64), "NBT-tagged IC2 items are sensitive");
        assertTrue(GuiClickDriver.CooldownPolicy.isSensitiveItem(false, false, 1), "Unstackable items are sensitive");

        // Normal stackable grid-fill clicks burst cleanly up to MAX_FAST_CRAFT_BURST (24)
        assertTrue(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 1, 24, true, GuiClickDriver.MODE_PICKUP, 10, true, false));
        assertTrue(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 23, 24, true, GuiClickDriver.MODE_PICKUP, 3, false, false));
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 24, 24, true, GuiClickDriver.MODE_PICKUP, 3, false, false));

        // CRITICAL: Must stop BEFORE polling a queued pickup of a GT tool / IC2 battery / unstackable item!
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 4, 24, true, GuiClickDriver.MODE_PICKUP, 15, true, true),
                "Fast burst must stop before picking up an NBT/damageable/unstackable item!");

        // Also refuse to burst when first op touched a sensitive item, cursor holds sensitive item, mode != PICKUP, or drop (-999)
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, true, false, 1, 24, true, GuiClickDriver.MODE_PICKUP, 2, false, false));
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, true, 1, 24, true, GuiClickDriver.MODE_PICKUP, 2, false, false));
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 1, 24, true, GuiClickDriver.MODE_SHIFT_CLICK, 0, true, false));
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 1, 24, true, GuiClickDriver.MODE_PICKUP, -999, false, false));

        // Once the deferred sensitive pickup executes on its own tick, 4-tick IC2 S32 recovery cooldown applies
        assertEquals(4, GuiClickDriver.CooldownPolicy.computePostClickCooldown(1, true, true, true));
        assertEquals(0, GuiClickDriver.CooldownPolicy.computePostClickCooldown(1, true, true, false));
    }

    @Test
    void craftStationBatchSafetyCapsByToolDurabilityAndPlayerOutputSlots() {
        // 1. Output slot capacity math (especially maxStackSize == 1 for machines/tools/buckets!)
        assertEquals(3, CraftStationAction.BatchSafetyPolicy.computeMaxOutputBatchesFitInPlayerSlots(3, 0, 1, 1),
                "Unstackable output (maxStackSize=1) with 3 empty slots fits at most 3 batches");
        assertEquals(6, CraftStationAction.BatchSafetyPolicy.computeMaxOutputBatchesFitInPlayerSlots(1, 8, 16, 4),
                "16-stack output with 1 empty slot + 8 mergeable items fits (16+8)/4 = 6 batches");
        assertEquals(32, CraftStationAction.BatchSafetyPolicy.computeMaxOutputBatchesFitInPlayerSlots(2, 0, 64, 4),
                "64-stack x4 output with 2 empty slots fits 128/4 = 32 batches");

        // 2. Safe batch cap before NEI / direct fill: respects BOTH tool durability AND player output space
        assertEquals(3, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(32, 3, 40, false),
                "GT tool with 3 safe craft uses must cap NEI/direct transfer to 3 so shift-click never shatters it");
        assertEquals(2, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(10, 20, 2, false),
                "Unstackable output with 2 empty player slots must cap NEI/direct transfer to 2");
        assertEquals(1, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(4, 10, 0, true),
                "0 currently empty slots still allows 1 batch when moving ingredients into the grid empties a player slot");
        assertEquals(0, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(4, 10, 0, false),
                "Completely full inventory that frees 0 slots on grid fill must return 0 instead of overflowing");

        // 3. Result collection verification: NEVER increment batchesCompleted when gainedItems == 0 and result sits in slot 0!
        assertEquals(0, CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches(0, 1, true),
                "Must NOT count batch as completed when gainedItems == 0 while result stack remains in craftResultSlot!");
        assertEquals(4, CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches(16, 4, false));
        assertEquals(1, CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches(0, 1, false));
    }

    @Test
    void neiOverlayMatcherEnforcesOneToOneAndShapedCoordinatesAndRestoresOffsets() {
        ItemKey plank = ItemKey.of("minecraft:planks", 0, "Oak Planks");
        ItemKey copper = ItemKey.of("gt:ingotCopper", 0, "Copper Ingot");

        // 1. 1-to-1 matching (`usedPs`): [Copper, Plank, Plank, Plank] MUST reject [Copper, Copper, Copper, Plank]!
        List<IngredientSpec> oneCopperThreePlanks = Arrays.asList(
                IngredientSpec.consumed(copper, 1),
                IngredientSpec.consumed(plank, 1),
                null,
                IngredientSpec.consumed(plank, 1),
                IngredientSpec.consumed(plank, 1));
        List<List<ItemKey>> wrongThreeCopperOnePlank = Arrays.asList(
                Collections.singletonList(copper),
                Collections.singletonList(copper),
                Collections.singletonList(copper),
                Collections.singletonList(plank));
        int[] rx4 = {25, 43, 25, 43};
        int[] ry4 = {6, 6, 24, 24};
        assertEquals(-1, NeiCraftingOverlayHelper.OverlayMatchPolicy.scorePositionedIngredients(
                oneCopperThreePlanks, wrongThreeCopperOnePlank, rx4, ry4, true),
                "1-to-1 usedPs tracking must reject recipe with wrong ingredient multiplicities");

        // 2. Shaped coordinate bonus: horizontal slab [(0,0),(0,1),(0,2)] beats vertical slab [(0,0),(1,0),(2,0)]!
        List<IngredientSpec> horizontalRow = Arrays.asList(
                IngredientSpec.consumed(plank, 1),
                IngredientSpec.consumed(plank, 1),
                IngredientSpec.consumed(plank, 1),
                null, null, null, null, null, null);
        List<List<ItemKey>> threePlanksPs = Arrays.asList(
                Collections.singletonList(plank),
                Collections.singletonList(plank),
                Collections.singletonList(plank));
        int verticalScore = NeiCraftingOverlayHelper.OverlayMatchPolicy.scorePositionedIngredients(
                horizontalRow, threePlanksPs, new int[]{25, 25, 25}, new int[]{6, 24, 42}, true);
        int horizontalScore = NeiCraftingOverlayHelper.OverlayMatchPolicy.scorePositionedIngredients(
                horizontalRow, threePlanksPs, new int[]{25, 43, 61}, new int[]{6, 6, 6}, true);
        assertTrue(verticalScore > 0);
        assertTrue(horizontalScore > verticalScore,
                "Exact shaped grid coordinates must outscore transposed/rotated recipe with identical multiset");

        // 3. Class-hierarchy protected field lookup & finally offset restoration
        SubMockTinkersOverlayHandler sharedHandler = new SubMockTinkersOverlayHandler();
        assertEquals(5, sharedHandler.getOx());
        assertEquals(11, sharedHandler.getOy());
        NeiCraftingOverlayHelper.OverlayMatchPolicy.OffsetSnapshot snap =
                NeiCraftingOverlayHelper.OverlayMatchPolicy.applyOffsets(sharedHandler, 121, 11);
        assertNotNull(snap, "Must locate protected offsetx/offsety on superclass via getDeclaredField");
        try {
            assertEquals(121, sharedHandler.getOx());
            assertEquals(11, sharedHandler.getOy());
        } finally {
            snap.restore();
        }
        assertEquals(5, sharedHandler.getOx(), "Shared NEI handler offsetx must be restored in finally");
        assertEquals(11, sharedHandler.getOy(), "Shared NEI handler offsety must be restored in finally");
    }

    @Test
    void plannerUsesZeroWalkInv2x2UnlessNearbyAndCapsTinkers3x3Distance() {
        ItemKey oakLog = ItemKey.of("minecraft:log", 0, "Oak Log");
        ItemKey oakPlank = ItemKey.of("minecraft:planks", 0, "Oak Planks");
        ItemKey chest = ItemKey.of("minecraft:chest", 0, "Chest");

        RecipeStep plank2x2 = new RecipeStep(
                "craft:plank_2x2", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(oakLog, 1)),
                Collections.emptyList(), false, oakPlank, 4, Collections.emptyList());
        RecipeStep chest3x3 = new RecipeStep(
                "craft:chest_3x3", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(oakPlank, 8)),
                Collections.emptyList(), true, chest, 1, Collections.emptyList());

        IRecipeSource src = target -> {
            if (oakPlank.matches(target)) return Collections.singletonList(plank2x2);
            if (chest.matches(target)) return Collections.singletonList(chest3x3);
            return Collections.emptyList();
        };
        Map<ItemKey, Integer> stock = Collections.singletonMap(oakLog, 4);
        BlockPos3 playerOrigin = new BlockPos3(0, 64, 0);

        // 1. CRAFTING_2X2 with distant Crafting Station at 45m -> MUST stay zero-walk INV2X2 (station == null)!
        WorldStation farStation = WorldStation.tinkersCraftingStation(new BlockPos3(45, 64, 0));
        ProductionPlan far2x2Plan = ProductionPlanner.plan(
                oakPlank, 8, true, stock, Collections.singletonList(farStation),
                src, Collections.emptyMap(), null, playerOrigin);
        assertTrue(far2x2Plan.success);
        assertNull(far2x2Plan.stages.get(0).station,
                "CRAFTING_2X2 must use zero-walk INV2X2 (station == null) when Crafting Station is > 4 blocks away");

        // 2. CRAFTING_2X2 with adjacent Tinkers' Crafting Station at 2m (<= 4m) -> allowed to use nearby station!
        WorldStation adjacentStation = WorldStation.tinkersCraftingStation(new BlockPos3(2, 64, 0));
        ProductionPlan near2x2Plan = ProductionPlanner.plan(
                oakPlank, 8, true, stock, Collections.singletonList(adjacentStation),
                src, Collections.emptyMap(), null, playerOrigin);
        assertTrue(near2x2Plan.success);
        assertEquals(adjacentStation.pos, near2x2Plan.stages.get(0).station.pos);

        // 3. CRAFTING_2X2 with origin == null (synthetic headless tests) -> cleanly returns null without NPE
        ProductionPlan headless2x2Plan = ProductionPlanner.plan(
                oakPlank, 8, stock, Collections.singletonList(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table")), src);
        assertTrue(headless2x2Plan.success);
        assertNull(headless2x2Plan.stages.get(0).station);

        // 4. CRAFTING_3X3: distant Tinkers' Crafting Station (35m) must NOT beat nearby Vanilla Crafting Table (3m)!
        WorldStation nearVanilla = WorldStation.craftingStation(new BlockPos3(3, 64, 0), "Vanilla Table");
        WorldStation farTinkers = WorldStation.tinkersCraftingStation(new BlockPos3(35, 64, 0));
        ProductionPlan chestFarTc = ProductionPlanner.plan(
                chest, 1, true, stock, Arrays.asList(farTinkers, nearVanilla),
                src, Collections.emptyMap(), null, playerOrigin);
        assertTrue(chestFarTc.success);
        ProductionPlan.PlannedStage chestStage1 = chestFarTc.stages.get(chestFarTc.stages.size() - 1);
        assertEquals(nearVanilla.pos, chestStage1.station.pos,
                "35m Tinkers' Crafting Station must NOT override 3m Vanilla Crafting Table (delta 32m > 10m)");

        // 5. CRAFTING_3X3: local Tinkers' Crafting Station within <= 10m difference (9m vs 3m, delta 6m) DOES win!
        WorldStation localTinkers = WorldStation.tinkersCraftingStation(new BlockPos3(9, 64, 0));
        ProductionPlan chestLocalTc = ProductionPlanner.plan(
                chest, 1, true, stock, Arrays.asList(nearVanilla, localTinkers),
                src, Collections.emptyMap(), null, playerOrigin);
        assertTrue(chestLocalTc.success);
        ProductionPlan.PlannedStage chestStage2 = chestLocalTc.stages.get(chestLocalTc.stages.size() - 1);
        assertEquals(localTinkers.pos, chestStage2.station.pos,
                "Tinkers' Crafting Station within <= 10m distance difference should be preferred");
    }

    @Test
    void plannerParallelPeerShardingSkipsDistantFurnaceForShortStages() {
        ItemKey ironOre = ItemKey.of("minecraft:iron_ore", 0, "Iron Ore");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        RecipeStep smelt = new RecipeStep(
                "smelt:iron", RecipeStep.Kind.SMELTING, "vanilla:furnace",
                0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(ironOre, 1)),
                Collections.emptyList(), false, ironIngot, 1, Collections.emptyList());
        IRecipeSource src = t -> ironIngot.matches(t) ? Collections.singletonList(smelt) : Collections.emptyList();

        WorldStation primaryFurnace = WorldStation.vanillaFurnace(new BlockPos3(0, 64, 0));
        WorldStation adjacentFurnace = WorldStation.vanillaFurnace(new BlockPos3(2, 64, 0));
        WorldStation forgottenFarFurnace = WorldStation.vanillaFurnace(new BlockPos3(85, 64, 0));
        List<WorldStation> furnaces = Arrays.asList(primaryFurnace, adjacentFurnace, forgottenFarFurnace);

        // Short stage: 4 ingots * 200t = 800 ticks (< 1600t) -> shards ONLY across local furnaces (0 and 2), skipping 85m!
        ProductionPlan shortPlan = ProductionPlanner.plan(
                ironIngot, 4, Collections.singletonMap(ironOre, 64), furnaces, src);
        assertTrue(shortPlan.success);
        assertEquals(2, shortPlan.stages.size(), "800t stage must shard across the 2 local furnaces and skip the 85m furnace");
        for (ProductionPlan.PlannedStage st : shortPlan.stages) {
            assertNotEquals(forgottenFarFurnace.pos, st.station.pos);
        }

        // Long bulk stage: 12 ingots * 200t = 2400 ticks (>= 1600t) -> distant peer is allowed to join!
        ProductionPlan longPlan = ProductionPlanner.plan(
                ironIngot, 12, Collections.singletonMap(ironOre, 64), furnaces, src);
        assertTrue(longPlan.success);
        assertEquals(3, longPlan.stages.size(), "Long >=1600t bulk stage may shard across all 3 furnaces");
    }

    @Test
    void multiblockHatchPolicyStaysOpenOnMultiInputHatchAndOrdersNearestNeighbor() {
        BlockPos3 quadHatch = new BlockPos3(10, 65, 10);
        List<BlockPos3> singleMultiHatch = Collections.singletonList(quadHatch);

        // Quadruple / Nonuple Multi-Input Hatch (size == 1): stays open across fluids 1..3 without closing GUI!
        assertTrue(MultiblockProcessAction.HatchOrderPolicy.shouldStayOpenForNextFluid(
                quadHatch, singleMultiHatch, 1, 4, 0));
        assertTrue(MultiblockProcessAction.HatchOrderPolicy.shouldStayOpenForNextFluid(
                quadHatch, singleMultiHatch, 3, 4, 0));
        assertFalse(MultiblockProcessAction.HatchOrderPolicy.shouldStayOpenForNextFluid(
                quadHatch, singleMultiHatch, 4, 4, 0), "Must close once all queued fluids have been poured");

        // Distinct single-fluid hatches: closes to walk to hatch #2
        BlockPos3 secondHatch = new BlockPos3(12, 65, 10);
        assertFalse(MultiblockProcessAction.HatchOrderPolicy.shouldStayOpenForNextFluid(
                quadHatch, Arrays.asList(quadHatch, secondHatch), 1, 2, 0));

        // Nearest-neighbor hatch ordering from live player feet + nextTargetHint resolution
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        BlockPos3 hFar = new BlockPos3(10, 64, 0);
        BlockPos3 hNear = new BlockPos3(2, 64, 0);
        BlockPos3 hMid = new BlockPos3(5, 64, 0);
        List<BlockPos3> ordered = MultiblockProcessAction.HatchOrderPolicy.orderNearestNeighbor(
                Arrays.asList(hFar, hNear, hMid), feet);
        assertEquals(Arrays.asList(hNear, hMid, hFar), ordered,
                "Multiblock hatches must be visited in greedy nearest-neighbor order from player feet");
        assertEquals(hMid, MultiblockProcessAction.HatchOrderPolicy.resolveNextHint(ordered, 0, Collections.emptyList()));
        assertEquals(quadHatch, MultiblockProcessAction.HatchOrderPolicy.resolveNextHint(ordered, 2, singleMultiHatch));
    }

    @Test
    void storageFetchConstructorContract256CapAndDepositTieredEviction() {
        BlockPos3 chest = new BlockPos3(4, 64, 4);
        BlockPos3 nextChest = new BlockPos3(6, 64, 4);
        ItemKey iron = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");

        StorageFetchAction twoArg = new StorageFetchAction(chest, Collections.singletonMap(iron, 16));
        assertEquals(chest, twoArg.getChestPos());
        assertNull(twoArg.getNextTargetHint());

        StorageFetchAction threeArg = new StorageFetchAction(chest, Collections.singletonMap(iron, 16), nextChest);
        assertEquals(nextChest, threeArg.getNextTargetHint());
        BlockPos3 machineHint = new BlockPos3(12, 64, 0);
        threeArg.setNextTargetHint(machineHint);
        assertEquals(machineHint, threeArg.getNextTargetHint());

        // 256 withdraw packet budget (raised from 64 so multi-item AE2/Drawer batches don't close mid-batch)
        assertEquals(256, StorageFetchAction.MAX_WITHDRAW_PACKETS_PER_VISIT);
        assertTrue(StorageFetchAction.WithdrawCapPolicy.canSendNextWithdraw(64));
        assertTrue(StorageFetchAction.WithdrawCapPolicy.canSendNextWithdraw(255));
        assertFalse(StorageFetchAction.WithdrawCapPolicy.canSendNextWithdraw(256));

        // StorageDepositAction tiered eviction priority: stackable clutter < hotbar clutter < fluid cells < buckets < tools < protected
        int mainClutter = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 64, false, false, false);
        int hotbarClutter = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 64, false, false, true);
        int stackableFluidCells = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 64, false, true, false);
        int singleFluidBucket = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 1, false, true, false);
        int singleTool = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 1, true, false, false);
        int protectedSlot = StorageDepositAction.EvictionPolicy.scoreCandidate(true, false, true, 64, false, false, false);

        assertTrue(mainClutter < hotbarClutter);
        assertTrue(hotbarClutter < stackableFluidCells);
        assertTrue(stackableFluidCells < singleFluidBucket);
        assertTrue(singleFluidBucket < singleTool,
                "Stackable clutter and fluid containers must be evicted strictly BEFORE single-item tools!");
        assertEquals(Integer.MAX_VALUE, protectedSlot);
    }
}
