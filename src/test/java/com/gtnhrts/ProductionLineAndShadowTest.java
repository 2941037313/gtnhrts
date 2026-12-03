package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.lines.AdaptiveHarvestTracker;
import com.gtnhrts.lines.ProductionLine;
import com.gtnhrts.lines.ProductionLineRecipeBridge;
import com.gtnhrts.lines.ProductionLineStore;
import com.gtnhrts.lines.VirtualMachineShadow;
import com.gtnhrts.recipe.IRecipeSource;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java unit tests for Zone-Locked Explicit Multi-Port Production Lines (Single-Machine Proxy +
 * Client-Side Virtual Machine Shadow Simulator, Multi-Port Black-Box Lines, Output-Only Passive Lines)
 * and 4-Tier Zero-Manual-Timer Adaptive Harvesting.
 */
class ProductionLineAndShadowTest {

    @Test
    void regionLockAndExplicitMultiPortIsolationEnforceZeroAutoGuessRules() {
        ProductionLineStore store = ProductionLineStore.get();
        store.clearAllInMemory();
        try {
            ItemKey ironOre = ItemKey.of("minecraft:iron_ore", 0, "Iron Ore");
            ItemKey coal = ItemKey.of("minecraft:coal", 0, "Coal");
            ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
            ItemKey stoneDust = ItemKey.of("gregtech:gt.metaitem.01", 2299, "Stone Dust");

            // Black-Box region [10,4,10 .. 18,8,18] with dedicated coal input port, generic input port,
            // dedicated iron output port, and generic byproduct output port
            PassiveBlacklistStore.Region bbRegion = new PassiveBlacklistStore.Region("OreLine", 10, 4, 10, 18, 8, 18);
            BlockPos3 inGeneric = new BlockPos3(10, 4, 10);
            BlockPos3 inCoal = new BlockPos3(10, 4, 11);
            BlockPos3 internalMachine = new BlockPos3(14, 5, 14);
            BlockPos3 internalBuffer = new BlockPos3(15, 5, 14);
            BlockPos3 outIron = new BlockPos3(18, 4, 10);
            BlockPos3 outGeneric = new BlockPos3(18, 4, 11);

            ProductionLine bb = ProductionLine.blackBox(
                    "bb_ore", "矿处黑箱线", bbRegion,
                    Arrays.asList(
                            ProductionLine.PortBinding.generic(inGeneric, ProductionLine.PortRole.INPUT_PORT),
                            ProductionLine.PortBinding.filtered(inCoal, ProductionLine.PortRole.INPUT_PORT,
                                    new HashSet<>(Collections.singletonList(coal.canonicalKey())), "Coal In")),
                    Arrays.asList(
                            ProductionLine.PortBinding.filtered(outIron, ProductionLine.PortRole.OUTPUT_PORT,
                                    new HashSet<>(Collections.singletonList(ironIngot.canonicalKey())), "Iron Out"),
                            ProductionLine.PortBinding.generic(outGeneric, ProductionLine.PortRole.OUTPUT_PORT)),
                    Collections.singletonList(new ProductionLine.LineRecipe(
                            "smelt_ore",
                            Arrays.asList(new RecipeStep.ItemAmount(ironOre, 1), new RecipeStep.ItemAmount(coal, 1)),
                            Arrays.asList(new RecipeStep.ItemAmount(ironIngot, 2), new RecipeStep.ItemAmount(stoneDust, 1)))));
            store.putLine(bb);

            // Passive ethylene line [30,4,10 .. 36,8,16] with output port at (36,4,10)
            ItemKey ethylene = ItemKey.fluid("ethylene", "Ethylene");
            BlockPos3 passInternal = new BlockPos3(33, 5, 13);
            BlockPos3 passOut = new BlockPos3(36, 4, 10);
            ProductionLine passive = ProductionLine.passive(
                    "pass_eth", "乙烯被动线",
                    new PassiveBlacklistStore.Region("Ethylene", 30, 4, 10, 36, 8, 16),
                    Collections.singletonList(ProductionLine.PortBinding.generic(passOut, ProductionLine.PortRole.OUTPUT_PORT)),
                    Collections.singletonList(ethylene));
            store.putLine(passive);

            // 1. Internal machines & internal buffer chests 100% locked
            assertTrue(store.isBlockedFromPublicMachine(internalMachine));
            assertTrue(store.isBlockedFromPublicStorageFetch(internalBuffer));
            assertTrue(store.isBlockedFromPublicDeposit(internalBuffer));
            assertTrue(store.isBlockedFromPublicMachine(passInternal));
            assertTrue(store.isBlockedFromPublicDeposit(passInternal));

            // 2. INPUT_PORTs: blocked from public fetch AND public deposit
            assertTrue(store.isBlockedFromPublicStorageFetch(inGeneric));
            assertTrue(store.isBlockedFromPublicDeposit(inGeneric));
            assertTrue(store.isBlockedFromPublicStorageFetch(inCoal));
            assertTrue(store.isBlockedFromPublicDeposit(inCoal));

            // 3. OUTPUT_PORTs: ALWAYS blocked from public deposit; PASSIVE output port stays readable
            assertTrue(store.isBlockedFromPublicDeposit(outIron));
            assertTrue(store.isBlockedFromPublicDeposit(passOut));
            assertFalse(store.isBlockedFromPublicStorageFetch(passOut), "Passive OUTPUT_PORT must remain readable!");

            // 4. Dedicated filtered ports beat generic ports on routing
            assertEquals(inCoal, bb.findBestInputPortFor(coal).pos);
            assertEquals(inGeneric, bb.findBestInputPortFor(ironOre).pos);
            assertEquals(Collections.singletonList(outIron),
                    Collections.singletonList(bb.findOutputPortsFor(ironIngot).get(0).pos));
            assertEquals(outGeneric, bb.findOutputPortsFor(stoneDust).get(0).pos);

            // 5. Unrelated outside block is completely unaffected
            BlockPos3 outside = new BlockPos3(100, 4, 100);
            assertFalse(store.isBlockedFromPublicMachine(outside));
            assertFalse(store.isBlockedFromPublicStorageFetch(outside));
            assertFalse(store.isBlockedFromPublicDeposit(outside));
        } finally {
            store.clearAllInMemory();
        }
    }

    @Test
    void virtualMachineShadowFreezesWhenInactivePredictsEarlyAndCalibratesSpeed() {
        ItemKey ironPlate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "Iron Plate");
        VirtualMachineShadow sh = new VirtualMachineShadow("proxy_bender", new BlockPos3(10, 4, 10));

        // LV recipe (100 ticks) on HV machine (tier 3 vs tier 1 -> 2 overclocks -> 25 ticks!)
        int ocDur = VirtualMachineShadow.computeOverclockedDuration(100, 1, 3);
        assertEquals(25, ocDur);

        // Feed 10 batches (each produces 1 Iron Plate in 25 ticks)
        sh.enqueueFedWork(ironPlate, 1, Collections.emptyList(), ocDur, 10);
        assertEquals(10, sh.getQueuedBatchCount());

        // 1. Machine light OFF (power outage) -> 200 ticks pass, ZERO false progress!
        for (int i = 0; i < 200; i++) {
            sh.tick(false);
        }
        assertEquals(0, sh.getPredictedOutputCount(ironPlate));
        assertEquals(10, sh.getQueuedBatchCount());

        // 2. Machine light ON for 50 ticks -> exactly 2 Iron Plates predicted while 8 remain queued!
        for (int i = 0; i < 50; i++) {
            sh.tick(true);
        }
        assertEquals(2, sh.getPredictedOutputCount(ironPlate));
        assertEquals(8, sh.getQueuedBatchCount());

        // 3. Real container open reveals World Accelerator actually produced 8 Iron Plates in those 50 ticks (4.0x)!
        Map<ItemKey, Integer> realChest = new LinkedHashMap<>();
        realChest.put(ironPlate, 8);
        sh.reconcileWithRealOutput(realChest, ironPlate, 1);
        // Predicted cache force-overwritten to exact ground truth (8), and speedFactor smoothly calibrated upward!
        assertEquals(8, sh.getPredictedOutputCount(ironPlate));
        assertTrue(sh.getSpeedFactor() > 1.8D, "speedFactor should auto-calibrate upward toward 4x, got " + sh.getSpeedFactor());

        // 4. Harvesting 5 plates updates shadow cache cleanly to 3 remaining
        sh.recordHarvested(ironPlate, 5);
        assertEquals(3, sh.getPredictedOutputCount(ironPlate));
    }

    @Test
    void twoHundredConcurrentVirtualMachineShadowsTickUnderOneMillisecondPerTick() {
        ItemKey gear = ItemKey.of("gregtech:gt.metaitem.01", 31032, "Iron Gear");
        List<VirtualMachineShadow> fleet = new ArrayList<>(200);
        for (int i = 0; i < 200; i++) {
            VirtualMachineShadow sh = new VirtualMachineShadow("fleet_" + i, new BlockPos3(i, 4, 0));
            sh.enqueueFedWork(gear, 1, Collections.emptyList(), 40, 100);
            fleet.add(sh);
        }
        long startNs = System.nanoTime();
        for (int tick = 0; tick < 1000; tick++) {
            boolean active = (tick % 10) != 0; // 90% active
            for (int i = 0; i < fleet.size(); i++) {
                fleet.get(i).tick(active);
            }
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        // 200 machines * 1000 ticks = 200,000 shadow ticks must finish well below 250ms (<0.25ms/tick even on slow CI!)
        assertTrue(elapsedMs < 250L, "200 virtual machines x 1000 ticks took too long: " + elapsedMs + "ms");
        assertEquals(22, fleet.get(0).getPredictedOutputCount(gear)); // 900 active ticks / 40 = 22
    }

    @Test
    void adaptiveHarvestTrackerSelectsAllFourZeroManualTimerTiersCorrectly() {
        // Tier 1: Client-synced Drawer / Barrel / GT Super Chest -> 0-open direct sync
        assertEquals(AdaptiveHarvestTracker.Tier.CLIENT_SYNCED_DIRECT,
                AdaptiveHarvestTracker.selectTier(false, true, 50, 400.0D, true));
        // Tier 2: Normal chest, baseline=0, dist<=16, FindIt available -> silent FindIt probe
        assertEquals(AdaptiveHarvestTracker.Tier.FINDIT_PROBE,
                AdaptiveHarvestTracker.selectTier(false, false, 0, 100.0D, true));
        // Tier 3: Normal chest, baseline>0 or dist>16 -> EMA + capped exponential backoff
        assertEquals(AdaptiveHarvestTracker.Tier.BACKOFF_EMA,
                AdaptiveHarvestTracker.selectTier(false, false, 12, 100.0D, true));
        assertEquals(AdaptiveHarvestTracker.Tier.BACKOFF_EMA,
                AdaptiveHarvestTracker.selectTier(false, false, 0, 400.0D, true));
        // Tier 4: AE2 output -> in-place adaptive AE2 terminal check
        assertEquals(AdaptiveHarvestTracker.Tier.AE2_ADAPTIVE,
                AdaptiveHarvestTracker.selectTier(true, false, 0, 0.0D, true));

        // Verify exponential backoff grows smoothly and caps at MAX_BACKOFF_TICKS
        AdaptiveHarvestTracker t3 = new AdaptiveHarvestTracker(AdaptiveHarvestTracker.Tier.BACKOFF_EMA, 80.0D);
        int prev = t3.getTicksUntilNextProbe();
        for (int i = 0; i < 6; i++) {
            t3.recordEmptyProbe();
        }
        assertTrue(t3.getTicksUntilNextProbe() >= prev);
        assertTrue(t3.getTicksUntilNextProbe() <= AdaptiveHarvestTracker.MAX_BACKOFF_TICKS);
    }

    @Test
    void plannerPlansThroughBlackBoxAndPassiveLinesAndPersistsRoundTrip(@TempDir Path tmpDir) {
        ItemKey rawOre = ItemKey.of("gregtech:gt.blockores", 32, "Iron Ore");
        ItemKey steelIngot = ItemKey.of("gregtech:gt.metaitem.01", 11305, "Steel Ingot");
        ItemKey byproduct = ItemKey.of("gregtech:gt.metaitem.01", 2032, "Tiny Iron Dust");
        ItemKey oxygen = ItemKey.fluid("oxygen", "Oxygen");

        ProductionLine bb = ProductionLine.blackBox(
                "bb_steel", "钢材黑箱线",
                new PassiveBlacklistStore.Region("SteelBox", 0, 4, 0, 8, 8, 8),
                Collections.singletonList(ProductionLine.PortBinding.generic(new BlockPos3(0, 4, 0), ProductionLine.PortRole.INPUT_PORT)),
                Collections.singletonList(ProductionLine.PortBinding.generic(new BlockPos3(8, 4, 0), ProductionLine.PortRole.OUTPUT_PORT)),
                Collections.singletonList(new ProductionLine.LineRecipe(
                        "ore_to_steel",
                        Collections.singletonList(new RecipeStep.ItemAmount(rawOre, 2)),
                        Arrays.asList(new RecipeStep.ItemAmount(steelIngot, 3), new RecipeStep.ItemAmount(byproduct, 1)))));

        ProductionLine passive = ProductionLine.passive(
                "pass_o2", "氧气被动线",
                new PassiveBlacklistStore.Region("O2Box", 20, 4, 0, 26, 8, 6),
                Collections.singletonList(ProductionLine.PortBinding.ae2Output()),
                Collections.singletonList(oxygen));

        ProductionLine proxy = ProductionLine.singleMachineProxy(
                "proxy_1", "外挂折弯机", new BlockPos3(40, 4, 0),
                Collections.singletonList(ProductionLine.PortBinding.generic(new BlockPos3(40, 5, 0), ProductionLine.PortRole.INPUT_PORT)),
                Collections.singletonList(ProductionLine.PortBinding.generic(new BlockPos3(40, 3, 0), ProductionLine.PortRole.OUTPUT_PORT)),
                null);

        // 1. Disk atomic save + reload round-trip
        File saveFile = tmpDir.resolve("lines_test.properties").toFile();
        Map<String, ProductionLine> toSave = new LinkedHashMap<>();
        toSave.put(bb.id, bb);
        toSave.put(passive.id, passive);
        toSave.put(proxy.id, proxy);
        Map<String, Double> cycles = new LinkedHashMap<>();
        cycles.put("bb_steel:ore_to_steel", 145.5D);
        ProductionLineStore.saveToFile(saveFile, toSave, cycles);

        Map<String, ProductionLine> loaded = new LinkedHashMap<>();
        Map<String, Double> loadedCycles = new LinkedHashMap<>();
        ProductionLineStore.loadFromFile(saveFile, loaded, loadedCycles);
        assertEquals(3, loaded.size());
        assertEquals(ProductionLine.Mode.BLACK_BOX, loaded.get("bb_steel").mode);
        assertEquals(ProductionLine.Mode.PASSIVE, loaded.get("pass_o2").mode);
        assertTrue(loaded.get("pass_o2").outputPorts.get(0).isAe2());
        assertEquals(ProductionLine.Mode.SINGLE_MACHINE_PROXY, loaded.get("proxy_1").mode);
        assertEquals(new BlockPos3(40, 4, 0), loaded.get("proxy_1").machinePos);
        assertEquals(145.5D, loadedCycles.get("bb_steel:ore_to_steel"), 0.05D);

        // 2. ProductionPlanner plans through BLACK_BOX (even targeting secondary byproduct!) & PASSIVE lines!
        List<ProductionLine> allLines = new ArrayList<>(loaded.values());
        List<WorldStation> stations = ProductionLineRecipeBridge.buildVirtualLineStations(allLines);
        IRecipeSource src = target -> ProductionLineRecipeBridge.findRecipesProducing(target, allLines, null);

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(rawOre, 10);
        ProductionPlan bbPlan = ProductionPlanner.plan(steelIngot, 6, true, stock, stations, src);
        assertTrue(bbPlan.success, "Black-box plan should succeed: " + bbPlan.summary);
        assertEquals(1, bbPlan.stages.size());
        assertEquals(RecipeStep.Kind.BLACKBOX_LINE, bbPlan.stages.get(0).recipe.kind);
        assertEquals(2, bbPlan.stages.get(0).batches); // 2 batches * 3 = 6 steel ingots

        ProductionPlan passivePlan = ProductionPlanner.plan(oxygen, 4000, true, Collections.emptyMap(), stations, src);
        assertTrue(passivePlan.success, "Passive line plan should succeed with 0 raw stock: " + passivePlan.summary);
        assertEquals(1, passivePlan.stages.size());
        assertEquals(RecipeStep.Kind.PASSIVE_LINE, passivePlan.stages.get(0).recipe.kind);
    }
}
