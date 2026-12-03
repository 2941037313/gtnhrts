package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.IWorldView;
import com.gtnhrts.baritone.pathing.MoveType;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.bees.BeeBreedingPlanner;
import com.gtnhrts.crops.CropsNhPlanner;
import com.gtnhrts.execution.HotItemSafetyHelper;
import com.gtnhrts.execution.JobRecoveryManager;
import com.gtnhrts.recipe.IRecipeSource;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.thaumcraft.Tc4ResearchPuzzleSolver;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive headless verification &amp; hidden-bug chaos fuzzing for Task Book Items 1–12 &amp; 14.
 */
public class TaskBookFeaturesAndChaosTest {

    // ======================== Item 1: Yield-First & Critical-Path Early-Start ========================

    @Test
    void yieldFirstPrefersHigherYieldMachineOverLowYieldShortcutWhenStockSufficient() {
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey ironPlate = ItemKey.of("gt:plate_iron", 0, "Iron Plate");

        RecipeStep craftLowYield = new RecipeStep(
                "craft_plate", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 10,
                Collections.singletonList(IngredientSpec.consumed(ironIngot, 2)),
                Collections.emptyList(), false, ironPlate, 1, Collections.emptyList());
        RecipeStep hammerMedYield = new RecipeStep(
                "hammer_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 1, -1, 16,
                Collections.singletonList(IngredientSpec.consumed(ironIngot, 3)),
                Collections.emptyList(), false, ironPlate, 2, Collections.emptyList());
        RecipeStep benderHighYield = new RecipeStep(
                "bender_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender", 1, 1, 24,
                Collections.singletonList(IngredientSpec.consumed(ironIngot, 1)),
                Collections.emptyList(), false, ironPlate, 1, Collections.emptyList());

        List<RecipeStep> recipes = Arrays.asList(craftLowYield, hammerMedYield, benderHighYield);
        IRecipeSource src = target -> target.matches(ironPlate) ? recipes : Collections.emptyList();

        List<WorldStation> stations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Craft"),
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.hammer", "LV Hammer", 1, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.metalbender", "LV Bender", 1, 2, 1)
        );
        Map<ItemKey, Integer> stock = Collections.singletonMap(ironIngot, 1000);

        ProductionPlan plan = ProductionPlanner.plan(ironPlate, 16, stock, stations, src);
        assertTrue(plan.success, plan.summary);
        assertEquals("bender_plate", plan.stages.get(0).recipe.recipeId,
                "Yield-first planner must select 1:1 Bender over 1.5:1 Hammer and 2:1 Crafting Table!");
        assertEquals(16, plan.baseResourcesUsed.get(ironIngot), "Should consume only 16 ingots for 16 plates");
    }

    @Test
    void criticalPathSchedulesSlowOxygenElectrolyzerFirstAtStageZero() {
        ItemKey water = ItemKey.fluid("water", "Water");
        ItemKey oxygen = ItemKey.fluid("oxygen", "Oxygen");
        ItemKey iron = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey ironPlate = ItemKey.of("gt:plate_iron", 0, "Iron Plate");
        ItemKey silicon = ItemKey.of("gt:silicon", 0, "Silicon");
        ItemKey steel = ItemKey.of("gt:steel", 0, "Steel");
        ItemKey finalUnit = ItemKey.of("gt:hv_unit", 0, "HV Unit");

        // Slow 20,000-tick Water Electrolyzer -> Oxygen
        RecipeStep electrolyzeO2 = new RecipeStep(
                "elec_o2", RecipeStep.Kind.GT_MACHINE, "gt.recipe.electrolyzer", 1, -1, 20000,
                Collections.singletonList(IngredientSpec.consumed(water, 3000)),
                Collections.emptyList(), false, oxygen, 1000, Collections.emptyList());
        // Fast 20-tick Bender -> Iron Plate
        RecipeStep bendPlate = new RecipeStep(
                "bend_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender", 1, 1, 20,
                Collections.singletonList(IngredientSpec.consumed(iron, 1)),
                Collections.emptyList(), false, ironPlate, 1, Collections.emptyList());
        // Medium 400-tick EBF using Iron + Oxygen -> Steel
        RecipeStep ebfSteel = new RecipeStep(
                "ebf_steel", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace", 1, -1, 400,
                Arrays.asList(IngredientSpec.consumed(iron, 1), IngredientSpec.consumed(oxygen, 1000)),
                Collections.emptyList(), false, steel, 1, Collections.emptyList());
        // Final Assembler combining Plate + Steel + Silicon (note Plate listed FIRST in recipe inputs!)
        RecipeStep assembleFinal = new RecipeStep(
                "asm_final", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler", 1, -1, 100,
                Arrays.asList(IngredientSpec.consumed(ironPlate, 4), IngredientSpec.consumed(silicon, 1), IngredientSpec.consumed(steel, 1)),
                Collections.emptyList(), false, finalUnit, 1, Collections.emptyList());

        Map<ItemKey, List<RecipeStep>> map = new HashMap<>();
        map.put(oxygen, Collections.singletonList(electrolyzeO2));
        map.put(ironPlate, Collections.singletonList(bendPlate));
        map.put(steel, Collections.singletonList(ebfSteel));
        map.put(finalUnit, Collections.singletonList(assembleFinal));
        IRecipeSource src = t -> map.getOrDefault(t, Collections.emptyList());

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(0, 64, 0), "gt.recipe.electrolyzer", "LV Electrolyzer", 1, 1, -1),
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.metalbender", "LV Bender", 1, 2, 1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.blastfurnace", "EBF", 1, 3, -1),
                WorldStation.gtMachine(new BlockPos3(3, 64, 0), "gt.recipe.assembler", "LV Assembler", 1, 4, -1)
        );
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(water, 10000);
        stock.put(iron, 64);
        stock.put(silicon, 16);

        ProductionPlan plan = ProductionPlanner.plan(finalUnit, 1, stock, stations, src);
        assertTrue(plan.success, plan.summary);
        assertEquals("elec_o2", plan.stages.get(0).recipe.recipeId,
                "Slow Oxygen Electrolyzer must be ordered at stage 0 ahead of fast Bender!");
        assertTrue(plan.getCriticalPathTicks(0) >= 20500,
                "Critical path should propagate downstream EBF + Assembler duration (got " + plan.getCriticalPathTicks(0) + ")");
    }

    // ======================== Item 2: Anti-Hot-Ingot / Anti-Scald ========================

    @Test
    void hotItemSafetyDetectsGtHotIngotsAndIgnoresNormalItems() {
        assertTrue(HotItemSafetyHelper.isHotKey(ItemKey.of("gregtech:gt.metaitem.01", 12302, "Hot Kanthal Ingot")));
        assertTrue(HotItemSafetyHelper.isHotKey(new ItemKey("gregtech:gt.metaitem.01", 12028, "热钛锭",
                Collections.singleton("ingotHotTitanium"))));
        assertFalse(HotItemSafetyHelper.isHotKey(ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot")));
        assertFalse(HotItemSafetyHelper.isHotKey(ItemKey.of("gregtech:gt.metaitem.01", 11302, "Kanthal Ingot")));
        assertFalse(HotItemSafetyHelper.isHotKey(ItemKey.fluid("oxygen", "Oxygen")));
    }

    @Test
    void antiScaldDefersHotItemsUntilAllNonHotInputsFetchedWhenUnprotected() {
        ItemKey quantumEye = ItemKey.of("gregtech:gt.metaitem.01", 32724, "Quantum Eye");
        ItemKey moltenGaAs = ItemKey.fluid("molten.galliumarsenide", "Molten Gallium Arsenide");
        ItemKey hotTungsten = ItemKey.of("gregtech:gt.metaitem.01", 12081, "Hot Tungsten Ingot");

        Map<ItemKey, Integer> mixed = new java.util.LinkedHashMap<>();
        mixed.put(quantumEye, 4);
        mixed.put(moltenGaAs, 576);
        mixed.put(hotTungsten, 1);

        // Unprotected player: MUST defer hot molten fluid & hot ingot until non-hot Quantum Eye is fetched first!
        Map<ItemKey, Integer> unprotectedFirst = HotItemSafetyHelper.filterDeferredHotDeficits(mixed, false);
        assertEquals(1, unprotectedFirst.size());
        assertTrue(unprotectedFirst.containsKey(quantumEye));
        assertFalse(unprotectedFirst.containsKey(moltenGaAs));
        assertFalse(unprotectedFirst.containsKey(hotTungsten));

        // Once all non-hot inputs are already in hand, hot-only deficits ARE allowed immediately before loading machine!
        Map<ItemKey, Integer> hotOnly = new java.util.LinkedHashMap<>();
        hotOnly.put(moltenGaAs, 576);
        Map<ItemKey, Integer> unprotectedFinal = HotItemSafetyHelper.filterDeferredHotDeficits(hotOnly, false);
        assertEquals(1, unprotectedFinal.size());
        assertTrue(unprotectedFinal.containsKey(moltenGaAs));

        // Heat-protected player (gloves/hazmat/fire resistance): fetches everything in one trip
        Map<ItemKey, Integer> protectedTrip = HotItemSafetyHelper.filterDeferredHotDeficits(mixed, true);
        assertEquals(3, protectedTrip.size());
    }

    // ======================== Item 4: Interruption Recovery Persistence ========================

    @Test
    void recoverySnapshotRoundTripsAndComputesExactRemaining(@TempDir Path tempDir) {
        File file = tempDir.resolve("recovery_test.properties").toFile();
        ItemKey mainframe = ItemKey.of("gregtech:gt.metaitem.01", 32706, "IV Mainframe");
        List<BlockPos3> inFlight = Arrays.asList(new BlockPos3(10, 64, -5), new BlockPos3(14, 64, -2));
        JobRecoveryManager.RecoverySnapshot orig = new JobRecoveryManager.RecoverySnapshot(
                mainframe, 4, 2, true, inFlight, 123456789L);

        JobRecoveryManager.writeSnapshot(file, orig);
        JobRecoveryManager.RecoverySnapshot loaded = JobRecoveryManager.readSnapshot(file);
        assertNotNull(loaded);
        assertEquals(mainframe.registryId, loaded.target.registryId);
        assertEquals(mainframe.meta, loaded.target.meta);
        assertEquals(4, loaded.originalCount);
        assertEquals(2, loaded.baselineInvCount);
        assertTrue(loaded.queueMode);
        assertEquals(2, loaded.inFlightMachines.size());
        // Baseline was 2; player now holds 5 -> 3 produced so far -> 1 remaining!
        assertEquals(1, loaded.computeRemaining(5));
        assertEquals(0, loaded.computeRemaining(6));
    }

    // ======================== Item 7: GTNH Mobility Pathfinding ========================

    @Test
    void pathfinderUsesOpenBlocksElevatorBetweenSeparatedFloors() {
        IWorldView world = new MockMobilityWorld(false, false, 3) {
            @Override
            public boolean canWalkOn(int x, int y, int z) {
                return y == 9 || y == 21; // Two floors separated by solid slab at y=21!
            }
            @Override
            public boolean canWalkThrough(int x, int y, int z) {
                return y != 9 && y != 21;
            }
            @Override
            public boolean isElevatorBlock(int x, int y, int z) {
                return x == 3 && z == 0 && (y == 9 || y == 21);
            }
            @Override
            public int findMatchingElevatorY(int x, int elevY, int z, boolean up) {
                if (x == 3 && z == 0 && elevY == 9 && up) return 21;
                if (x == 3 && z == 0 && elevY == 21 && !up) return 9;
                return -1;
            }
        };

        AStarPathFinder pf = new AStarPathFinder(0, 10, 0, Goals.block(new BlockPos3(6, 22, 0)), world);
        Optional<PathResult> opt = pf.calculate(2000L, 4000L);
        assertTrue(opt.isPresent() && opt.get().reachedGoal, "Should reach 2nd floor via OpenBlocks Elevator!");
        assertTrue(opt.get().moves.contains(MoveType.ELEVATOR_UP), "Path must include MoveType.ELEVATOR_UP");
    }

    @Test
    void pathfinderUsesJetpackFlightAcrossChasmAndQuantumBootsSafeFall() {
        // 1. Jetpack flight across a 6-block bottomless chasm + 5-block vertical climb
        IWorldView jetWorld = new MockMobilityWorld(true, false, 40) {
            @Override
            public boolean canWalkOn(int x, int y, int z) {
                return (x <= 1 && y == 9) || (x >= 8 && y == 14);
            }
            @Override
            public boolean canWalkThrough(int x, int y, int z) {
                return !canWalkOn(x, y, z);
            }
        };
        Optional<PathResult> jetPath = new AStarPathFinder(0, 10, 0, Goals.block(new BlockPos3(9, 15, 0)), jetWorld).calculate(2000L, 4000L);
        assertTrue(jetPath.isPresent() && jetPath.get().reachedGoal, "Jetpack should fly across chasm & ascend!");
        assertTrue(jetPath.get().moves.contains(MoveType.FLIGHT_UP));

        // 2. Quantum Boots fall immunity (15-block drop without water)
        IWorldView quantumWorld = new MockMobilityWorld(false, true, 40) {
            @Override
            public boolean canWalkOn(int x, int y, int z) {
                return (x <= 2 && y == 29) || (x >= 3 && y == 14);
            }
            @Override
            public boolean canWalkThrough(int x, int y, int z) {
                return !canWalkOn(x, y, z);
            }
        };
        Optional<PathResult> qPath = new AStarPathFinder(0, 30, 0, Goals.block(new BlockPos3(5, 15, 0)), quantumWorld).calculate(2000L, 4000L);
        assertTrue(qPath.isPresent() && qPath.get().reachedGoal, "Quantum Boots should allow safe 15-block drop!");
    }

    // ======================== Item 9: CropsNH Auto-Breeding & Stat-Leveling ========================

    @Test
    void cropsNhPlansMultiStepMutationAndEnforcesWeedAndStatSafety() {
        List<CropsNhPlanner.CropMutationEdge> muts = Arrays.asList(
                new CropsNhPlanner.CropMutationEdge("stickreed", Arrays.asList("wheat", "reed")),
                new CropsNhPlanner.CropMutationEdge("ferru", Arrays.asList("stickreed", "redwheat")),
                new CropsNhPlanner.CropMutationEdge("diareed", Arrays.asList("ferru", "stickreed"))
        );
        Set<String> owned = new HashSet<>(Arrays.asList("wheat", "reed", "redwheat"));
        List<CropsNhPlanner.CropMutationEdge> chain = CropsNhPlanner.planMutationChain(owned, "diareed", muts);
        assertEquals(3, chain.size());
        assertEquals("stickreed", chain.get(0).outputCrop);
        assertEquals("ferru", chain.get(1).outputCrop);
        assertEquals("diareed", chain.get(2).outputCrop);

        // Weed ALWAYS takes priority #1
        List<CropsNhPlanner.CropPlotState> withWeed = Arrays.asList(
                new CropsNhPlanner.CropPlotState(new BlockPos3(0, 64, 0), "ferru", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(1, 64, 0), null, 0, 0, 0, false, false, true)
        );
        CropsNhPlanner.FarmAction weedAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.STAT_LEVEL, withWeed, "ferru", Collections.emptyList(), 21, 31, 0);
        assertEquals(CropsNhPlanner.ActionType.REMOVE_WEED, weedAct.type);

        // Dangerous Gr=25 offspring rejected; superior Gr=18/Ga=24 offspring harvested to upgrade parent
        List<CropsNhPlanner.CropPlotState> statPlots = Arrays.asList(
                new CropsNhPlanner.CropPlotState(new BlockPos3(0, 64, 0), "ferru", 10, 12, 2, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(2, 64, 0), "ferru", 12, 14, 1, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(1, 64, 0), "ferru", 18, 24, 0, true, false, false)
        );
        CropsNhPlanner.FarmAction upAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.STAT_LEVEL, statPlots, "ferru", Collections.emptyList(), 21, 31, 0);
        assertEquals(CropsNhPlanner.ActionType.HARVEST_UPGRADE_PARENT, upAct.type);

        // Odd-coordinate parent parity auto-detection + namespace-agnostic crop ID ("cropsnh:wheat" vs "wheat"):
        // Parents at (-23,4,1000) & (-21,4,1000) have (x+z)&1 == 1 and namespaced ID "cropsnh:wheat"!
        List<CropsNhPlanner.CropPlotState> oddPlots = Arrays.asList(
                new CropsNhPlanner.CropPlotState(new BlockPos3(-23, 4, 1000), "cropsnh:wheat", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(-22, 4, 1000), null, 0, 0, 0, false, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(-21, 4, 1000), "cropsnh:wheat", 10, 10, 0, true, false, false)
        );
        CropsNhPlanner.FarmAction oddAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.STAT_LEVEL, oddPlots, "wheat", Collections.emptyList(), 21, 31, 0);
        assertEquals(CropsNhPlanner.ActionType.PLACE_CROSS_STICKS, oddAct.type);
        assertEquals(new BlockPos3(-22, 4, 1000), oddAct.targetPos);

        // Multi-Input Hatch tank capacity honor (1 Quadruple Input Hatch = 4 distinct fluid input tanks!)
        WorldStation quadLcr = WorldStation.gtMultiblock(
                new BlockPos3(0, 4, 0), "gt.recipe.largechemicalreactor", "LCR", 5, 1169, 0, false,
                Arrays.asList("gt.recipe.chemicalreactor", "gt:fl_in_cap=4"),
                Collections.singletonList(new BlockPos3(1, 4, 0)),
                Collections.singletonList(new BlockPos3(-1, 4, 0)),
                Collections.singletonList(new BlockPos3(0, 4, 1)),
                Collections.singletonList(new BlockPos3(0, 5, 1)));
        assertEquals(4, quadLcr.getInputFluidTankCapacity());
    }

    // ======================== Item 10: Automated Bee Breeding ========================

    @Test
    void beeBreederPlansImperialChainAndPurifiesHybrids() {
        List<BeeBreedingPlanner.BeeMutationEdge> muts = Arrays.asList(
                new BeeBreedingPlanner.BeeMutationEdge("Forest", "Meadows", "Common", 15.0F, Collections.emptyList()),
                new BeeBreedingPlanner.BeeMutationEdge("Common", "Forest", "Cultivated", 12.0F, Collections.emptyList()),
                new BeeBreedingPlanner.BeeMutationEdge("Common", "Cultivated", "Noble", 10.0F, Collections.emptyList()),
                new BeeBreedingPlanner.BeeMutationEdge("Noble", "Cultivated", "Majestic", 8.0F, Collections.emptyList()),
                new BeeBreedingPlanner.BeeMutationEdge("Noble", "Majestic", "Imperial", 8.0F, Collections.emptyList())
        );
        Set<String> owned = new HashSet<>(Arrays.asList("Forest", "Meadows"));
        List<BeeBreedingPlanner.BeeMutationEdge> path = BeeBreedingPlanner.planBreedingPath(owned, "Imperial", muts);
        assertEquals(5, path.size());
        assertEquals("Common", path.get(0).resultSpecies);
        assertEquals("Imperial", path.get(4).resultSpecies);

        // When an Imperial hybrid already exists, chooseBestPair must prioritize purifying it!
        List<BeeBreedingPlanner.BeeCandidate> inv = Arrays.asList(
                new BeeBreedingPlanner.BeeCandidate(9, true, false, "Noble", "Noble", true, 2),
                new BeeBreedingPlanner.BeeCandidate(10, true, false, "Imperial", "Majestic", true, 2),
                new BeeBreedingPlanner.BeeCandidate(11, false, false, "Majestic", "Majestic", true, 2),
                new BeeBreedingPlanner.BeeCandidate(12, false, false, "Imperial", "Noble", true, 2)
        );
        BeeBreedingPlanner.PairChoice pair = BeeBreedingPlanner.chooseBestPair(inv, "Noble", "Majestic", "Imperial");
        assertNotNull(pair);
        assertTrue(pair.purifyingTarget);
        assertEquals(10, pair.princess.slotIndex);
        assertEquals(12, pair.drone.slotIndex);
    }

    // ======================== Item 11: Thaumcraft 4 Auto-Research Solver ========================

    @Test
    void tc4SolverConnectsMultiRootHexGridAndSynthesizesMissingAspects() {
        Tc4ResearchPuzzleSolver.AspectGraph g = new Tc4ResearchPuzzleSolver.AspectGraph();
        // Primals
        for (String p : new String[]{"aer", "terra", "ignis", "aqua", "ordo", "perditio"}) {
            g.addAspect(p, null, null);
        }
        // Standard TC4 compounds
        g.addAspect("lux", "aer", "ignis");
        g.addAspect("motus", "aer", "ordo");
        g.addAspect("potentia", "ordo", "ignis");
        g.addAspect("victus", "aqua", "terra");
        g.addAspect("metallum", "terra", "vitreus");
        g.addAspect("vitreus", "terra", "ordo");
        g.addAspect("instrumentum", "humanus", "ordo");
        g.addAspect("humanus", "bestia", "cognitio");
        g.addAspect("bestia", "motus", "victus");
        g.addAspect("cognitio", "ignis", "spiritus");
        g.addAspect("spiritus", "victus", "mortuus");
        g.addAspect("mortuus", "aqua", "perditio");
        g.addAspect("praecantatio", "vacuos", "potentia");
        g.addAspect("vacuos", "aer", "perditio");

        // Radius-3 hex grid with 3 disconnected roots: lux@(-2,0), victus@(2,0), praecantatio@(0,2)
        Map<Tc4ResearchPuzzleSolver.HexCoord, String> board = new LinkedHashMap<>();
        for (int q = -3; q <= 3; q++) {
            for (int r = -3; r <= 3; r++) {
                if (Math.abs(q + r) <= 3) {
                    board.put(new Tc4ResearchPuzzleSolver.HexCoord(q, r), null);
                }
            }
        }
        // Punch a blocked hole right at the center (0,0) to test obstacle routing!
        board.remove(new Tc4ResearchPuzzleSolver.HexCoord(0, 0));

        Tc4ResearchPuzzleSolver.HexCoord r1 = new Tc4ResearchPuzzleSolver.HexCoord(-2, 0);
        Tc4ResearchPuzzleSolver.HexCoord r2 = new Tc4ResearchPuzzleSolver.HexCoord(2, 0);
        Tc4ResearchPuzzleSolver.HexCoord r3 = new Tc4ResearchPuzzleSolver.HexCoord(0, 2);
        board.put(r1, "lux");
        board.put(r2, "victus");
        board.put(r3, "praecantatio");
        Set<Tc4ResearchPuzzleSolver.HexCoord> roots = new HashSet<>(Arrays.asList(r1, r2, r3));

        // Give ONLY primal aspects (0 compounds!) so solver MUST combine compounds when needed!
        Map<String, Integer> pool = new HashMap<>();
        pool.put("aer", 20);
        pool.put("terra", 20);
        pool.put("ignis", 20);
        pool.put("aqua", 20);
        pool.put("ordo", 20);
        pool.put("perditio", 20);

        Tc4ResearchPuzzleSolver.SolveResult res = Tc4ResearchPuzzleSolver.solve(board, roots, g, pool);
        assertTrue(res.solved, res.message);
        assertFalse(res.placements.isEmpty(), "Should place bridging aspects");

        // Replay placements and verify every placed hex is legally linked and ALL 3 roots form 1 connected component!
        Map<Tc4ResearchPuzzleSolver.HexCoord, String> checkBoard = new LinkedHashMap<>(board);
        for (Tc4ResearchPuzzleSolver.PlaceStep ps : res.placements) {
            assertTrue(checkBoard.containsKey(ps.coord), "Placed on playable hex");
            assertNull(checkBoard.get(ps.coord), "Must not overwrite existing hex");
            checkBoard.put(ps.coord, ps.aspectTag);
        }
        // BFS from r1 across valid linked aspects must reach both r2 and r3
        Set<Tc4ResearchPuzzleSolver.HexCoord> vis = new HashSet<>();
        java.util.ArrayDeque<Tc4ResearchPuzzleSolver.HexCoord> q = new java.util.ArrayDeque<>();
        vis.add(r1);
        q.add(r1);
        while (!q.isEmpty()) {
            Tc4ResearchPuzzleSolver.HexCoord cur = q.poll();
            String ca = checkBoard.get(cur);
            for (int d = 0; d < 6; d++) {
                Tc4ResearchPuzzleSolver.HexCoord nb = cur.neighbor(d);
                String na = checkBoard.get(nb);
                if (na != null && g.areLinked(ca, na) && vis.add(nb)) {
                    q.add(nb);
                }
            }
        }
        assertTrue(vis.contains(r2) && vis.contains(r3), "All 3 TC4 roots must be legally connected!");
    }

    // ======================== Item 12: Passive Production Line Blacklist ========================

    @Test
    void passiveBlacklistIsolatesSingleBlocksRegionsAndMultiblocks(@TempDir Path tempDir) {
        PassiveBlacklistStore store = PassiveBlacklistStore.get();
        store.clearAllInMemory();
        BlockPos3 single = new BlockPos3(10, 64, 10);
        store.addBlock(single);
        store.addRegion(new PassiveBlacklistStore.Region("乙烯被动线", 20, 60, 20, 30, 70, 30));

        assertTrue(store.isBlacklisted(single));
        assertTrue(store.isBlacklisted(new BlockPos3(25, 65, 25)));
        assertFalse(store.isBlacklisted(new BlockPos3(5, 64, 5)));

        // Multiblock whose controller is outside the box, but its Output Hatch is inside -> MUST be blacklisted!
        WorldStation mb = WorldStation.gtMultiblock(
                new BlockPos3(19, 64, 25), "gt.recipe.largechemicalreactor",
                "LCR", 3, 100, 0, false, Collections.emptyList(),
                Collections.singletonList(new BlockPos3(18, 64, 25)),
                Collections.singletonList(new BlockPos3(20, 64, 25)),
                Collections.emptyList(), Collections.emptyList());
        assertTrue(store.isStationBlacklisted(mb));

        // Persistence round-trip
        File f = tempDir.resolve("bl.properties").toFile();
        PassiveBlacklistStore.saveToFile(f, store.getBlockedPositions(), store.getBlockedRegions());
        Set<BlockPos3> loadedPos = new HashSet<>();
        List<PassiveBlacklistStore.Region> loadedReg = new ArrayList<>();
        PassiveBlacklistStore.loadFromFile(f, loadedPos, loadedReg);
        assertEquals(1, loadedPos.size());
        assertEquals(1, loadedReg.size());
        assertEquals("乙烯被动线", loadedReg.get(0).label);
        store.clearAllInMemory();
    }

    @Test
    void faultInjectionBlacklistAndDangerousCropGrowthRejection() {
        // 1. Dangerous CropsNH Gr=25 offspring MUST be cleared (never promoted!)
        List<CropsNhPlanner.CropPlotState> dangerousPlots = Arrays.asList(
                new CropsNhPlanner.CropPlotState(new BlockPos3(0, 64, 0), "ferru", 10, 12, 1, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(2, 64, 0), "ferru", 12, 14, 1, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(1, 64, 0), "ferru", 25, 31, 0, true, false, false)
        );
        CropsNhPlanner.FarmAction rejectAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.STAT_LEVEL, dangerousPlots, "ferru", Collections.emptyList(), 21, 31, 0);
        assertEquals(CropsNhPlanner.ActionType.CLEAR_UNWANTED_CROP, rejectAct.type,
                "Offspring with Gr=25 (> safe cap 21) must be cleared to prevent weed spread!");

        // 2. When a fast Bender is blacklisted, ProductionPlanner given filtered stations falls back to Hammer cleanly!
        PassiveBlacklistStore bl = PassiveBlacklistStore.get();
        bl.clearAllInMemory();
        BlockPos3 benderPos = new BlockPos3(2, 64, 0);
        bl.addBlock(benderPos);
        List<WorldStation> allStations = Arrays.asList(
                WorldStation.gtMachine(benderPos, "gt.recipe.metalbender", "Passive Bender", 1, 2, 1),
                WorldStation.gtMachine(new BlockPos3(5, 64, 0), "gt.recipe.hammer", "Free Hammer", 1, 1, -1)
        );
        List<WorldStation> activeStations = new ArrayList<>();
        for (WorldStation s : allStations) {
            if (!bl.isStationBlacklisted(s)) activeStations.add(s);
        }
        ItemKey iron = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey plate = ItemKey.of("gt:plate_iron", 0, "Iron Plate");
        List<RecipeStep> recipes = Arrays.asList(
                new RecipeStep("bender_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender", 1, 1, 20,
                        Collections.singletonList(IngredientSpec.consumed(iron, 1)), Collections.emptyList(), false, plate, 1, Collections.emptyList()),
                new RecipeStep("hammer_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 1, -1, 16,
                        Collections.singletonList(IngredientSpec.consumed(iron, 3)), Collections.emptyList(), false, plate, 2, Collections.emptyList())
        );
        ProductionPlan plan = ProductionPlanner.plan(plate, 2, Collections.singletonMap(iron, 100), activeStations,
                t -> t.matches(plate) ? recipes : Collections.emptyList());
        assertTrue(plan.success);
        assertEquals("hammer_plate", plan.stages.get(0).recipe.recipeId,
                "Blacklisted passive Bender must be skipped cleanly in favor of non-blacklisted Hammer!");
        bl.clearAllInMemory();
    }

    // ======================== Item 14: Hidden-Bug Chaos / Fuzz Stress Suite ========================

    @Test
    void chaosFuzzComplexMultiBranchGtnhRecipeGraphsNeverCyclesOrCorruptsDag() {
        Random rng = new Random(20261127L);
        List<WorldStation> stations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Craft"),
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.metalbender", "HV Bender", 3, 1, 1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.electrolyzer", "HV Electrolyzer", 3, 2, -1),
                WorldStation.gtMachine(new BlockPos3(3, 64, 0), "gt.recipe.assembler", "HV Assembler", 3, 3, -1),
                WorldStation.gtMachine(new BlockPos3(4, 64, 0), "gt.recipe.chemicalreactor", "HV Chem", 3, 4, -1)
        );
        String[] machines = {"gt.recipe.metalbender", "gt.recipe.electrolyzer", "gt.recipe.assembler", "gt.recipe.chemicalreactor"};

        for (int trial = 0; trial < 50; trial++) {
            // Generate a 16-item layered GTNH-like graph + deliberate recycling & mutual cycles!
            ItemKey[] items = new ItemKey[16];
            for (int i = 0; i < 4; i++) items[i] = ItemKey.of("raw:mat_" + i, 0, "Raw" + i);
            for (int i = 4; i < 16; i++) {
                items[i] = (i % 5 == 0) ? ItemKey.fluid("fl_" + i, "Fluid" + i)
                        : ItemKey.of("mid:item_" + i, 0, "Item" + i);
            }
            Map<ItemKey, List<RecipeStep>> byOut = new HashMap<>();
            for (int i = 4; i < 16; i++) {
                int variants = 1 + rng.nextInt(3);
                List<RecipeStep> list = new ArrayList<>();
                for (int v = 0; v < variants; v++) {
                    int inCount = 1 + rng.nextInt(2);
                    List<IngredientSpec> ins = new ArrayList<>();
                    for (int k = 0; k < inCount; k++) {
                        int depIdx = rng.nextInt(i);
                        int qty = items[depIdx].isFluid() ? (144 * (1 + rng.nextInt(4))) : (1 + rng.nextInt(3));
                        ins.add(IngredientSpec.consumed(items[depIdx], qty));
                    }
                    int outQty = items[i].isFluid() ? 1000 : (1 + rng.nextInt(2));
                    int dur = 20 + rng.nextInt(4000);
                    String mid = machines[rng.nextInt(machines.length)];
                    list.add(new RecipeStep("r_" + trial + "_" + i + "_" + v, RecipeStep.Kind.GT_MACHINE, mid,
                            1 + rng.nextInt(3), -1, dur, ins, Collections.emptyList(), false, items[i], outQty, Collections.emptyList()));
                }
                // Inject deliberate cycle / recycle trap on every 3rd node to stress cycle guards!
                if (i < 15 && i % 3 == 0) {
                    list.add(new RecipeStep("trap_cycle_" + i, RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                            1, -1, 10, Collections.singletonList(IngredientSpec.consumed(items[i + 1], 1)),
                            Collections.emptyList(), false, items[i], 1, Collections.emptyList()));
                }
                byOut.put(items[i], list);
            }
            Map<ItemKey, Integer> stock = new LinkedHashMap<>();
            for (int i = 0; i < 4; i++) stock.put(items[i], 5000);
            IRecipeSource src = t -> byOut.getOrDefault(t, Collections.emptyList());

            ProductionPlan plan = ProductionPlanner.plan(items[15], 1 + rng.nextInt(3), stock, stations, src);
            assertNotNull(plan);
            if (plan.success) {
                for (int s = 0; s < plan.stages.size(); s++) {
                    ProductionPlan.PlannedStage st = plan.stages.get(s);
                    assertEquals(s, st.stageIndex);
                    for (int dep : st.dependsOn) {
                        assertTrue(dep >= 0 && dep < s, "DAG must remain strictly acyclic (dep=" + dep + ", s=" + s + ")");
                        assertTrue(plan.getCriticalPathTicks(dep) >= plan.getCriticalPathTicks(s),
                                "Critical path must be strictly monotonic along every DAG edge!");
                    }
                }
            }
        }
    }

    @Test
    void parallelMultiStationShardingSplitsLargeFurnaceBatchAcrossPeerStations() {
        ItemKey ore = ItemKey.of("gt:crushed_iron", 0, "Crushed Iron");
        ItemKey ingot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey block = ItemKey.of("minecraft:iron_block", 0, "Iron Block");

        List<WorldStation> stations = Arrays.asList(
                WorldStation.vanillaFurnace(new BlockPos3(0, 4, 0)),
                WorldStation.vanillaFurnace(new BlockPos3(1, 4, 0)),
                WorldStation.vanillaFurnace(new BlockPos3(2, 4, 0)),
                WorldStation.vanillaFurnace(new BlockPos3(3, 4, 0)),
                WorldStation.craftingStation(new BlockPos3(-1, 4, 0), "Crafting Table")
        );

        RecipeStep smelt = new RecipeStep("smelt_iron", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(ore, 1)), Collections.emptyList(), false,
                ingot, 1, Collections.emptyList());
        RecipeStep compress = new RecipeStep("craft_block", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(ingot, 9)), Collections.emptyList(), false,
                block, 1, Collections.emptyList());

        ProductionPlan plan = ProductionPlanner.plan(block, 2,
                Collections.singletonMap(ore, 64), stations,
                t -> t.matches(ingot) ? Collections.singletonList(smelt)
                        : (t.matches(block) ? Collections.singletonList(compress) : Collections.emptyList()));

        assertTrue(plan.success);
        // 18 iron ingots split evenly across 4 furnaces -> 5, 5, 4, 4 + 1 crafting stage = 5 stages total!
        assertEquals(5, plan.stages.size(), "18-batch smelting should shard across all 4 peer furnaces + 1 craft stage");
        int totalIngots = 0;
        Set<BlockPos3> distinctFurnaces = new HashSet<>();
        for (int i = 0; i < 4; i++) {
            ProductionPlan.PlannedStage st = plan.stages.get(i);
            assertEquals(RecipeStep.Kind.SMELTING, st.recipe.kind);
            distinctFurnaces.add(st.station.pos);
            totalIngots += st.expectedOutputCount;
        }
        assertEquals(4, distinctFurnaces.size(), "Each sharded smelting stage must target a distinct furnace!");
        assertEquals(18, totalIngots, "Total sharded output must match exact 18 ingots!");
        assertEquals(new HashSet<>(Arrays.asList(0, 1, 2, 3)), plan.stages.get(4).dependsOn,
                "Downstream Iron Block craft must depend on all 4 sharded furnace stages!");
    }

    @Test
    void partialIngotStockDoesNotCrowdOutOreSmeltingWithRecyclingOrBlockUnpacking() {
        // Pure token classifier check for Vanilla Furnace recycling vs clean feedstocks
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isFurnaceRecycleInputToken("minecraft:iron_door item.dooriron iron door"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isFurnaceRecycleInputToken("minecraft:iron_chestplate item.chestplateiron"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isFurnaceRecycleInputToken("gregtech:gt.metaitem.01 plateiron"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:anvil tile.anvil anvil", false));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:piston tile.pistonbase piston", false));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableRecycleInputToken("gregtech:gt.metaitem.03 crushediron ore", false));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isFurnaceRecycleInputToken("gregtech:gt.metaitem.01 crushedpyrite ore"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isFurnaceRecycleInputToken("dreamcraft:item.claybucketunfired unfired clay bucket"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isFurnaceRecycleInputToken("minecraft:log tile.log.oak oak wood"));

        // Planner regression: 4x Iron Ingot in stock + 20 recycling recipes + 25 Chisel/Block unpacking recipes + 1 Crushed Ore smelting
        ItemKey crushedOre = ItemKey.of("gt:crushed_pyrite", 0, "Crushed Pyrite Ore");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey ironPlate = ItemKey.of("gt:plate_iron", 0, "Iron Plate");
        ItemKey ironBlock = ItemKey.of("minecraft:iron_block", 0, "Block of Iron");

        List<RecipeStep> ingotRecipes = new ArrayList<>();
        // 20 circular furnace recycling recipes (e.g. Iron Plate / Armor / Doors -> Iron Ingot)
        for (int i = 0; i < 20; i++) {
            ingotRecipes.add(new RecipeStep("furnace_recycle_" + i, RecipeStep.Kind.SMELTING, "vanilla:furnace",
                    0, -1, 0, false, true, 200,
                    Collections.singletonList(IngredientSpec.consumed(ironPlate, 1)),
                    Collections.emptyList(), false, ironIngot, 1, Collections.emptyList()));
        }
        // 25 Chisel/Storage Block 1->9 unpacking recipes (not in stock!)
        Map<ItemKey, List<RecipeStep>> byOut = new HashMap<>();
        for (int i = 0; i < 25; i++) {
            ItemKey chiselBlk = ItemKey.of("chisel:iron_block", i, "Chisel Iron Block #" + i);
            ingotRecipes.add(new RecipeStep("unpack_chisel_" + i, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                    0, -1, 1, Collections.singletonList(IngredientSpec.consumed(chiselBlk, 1)),
                    Collections.emptyList(), false, ironIngot, 9, Collections.emptyList()));
            byOut.put(chiselBlk, Collections.singletonList(new RecipeStep("chisel_var_" + i, RecipeStep.Kind.CRAFTING_2X2,
                    "vanilla:crafting_table", 0, -1, 1, Collections.singletonList(IngredientSpec.consumed(ironBlock, 1)),
                    Collections.emptyList(), false, chiselBlk, 1, Collections.emptyList())));
        }
        // Standard 1x Iron Block -> 9x Iron Ingot & 9x Iron Ingot -> 1x Iron Block
        ingotRecipes.add(new RecipeStep("unpack_block", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(IngredientSpec.consumed(ironBlock, 1)),
                Collections.emptyList(), false, ironIngot, 9, Collections.emptyList()));
        byOut.put(ironBlock, Collections.singletonList(new RecipeStep("pack_block", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1, Collections.singletonList(IngredientSpec.consumed(ironIngot, 9)),
                Collections.emptyList(), false, ironBlock, 1, Collections.emptyList())));
        // Clean primary smelting recipe LAST in the list!
        ingotRecipes.add(new RecipeStep("smelt_crushed_pyrite", RecipeStep.Kind.SMELTING, "vanilla:furnace",
                0, -1, 200, Collections.singletonList(IngredientSpec.consumed(crushedOre, 1)),
                Collections.emptyList(), false, ironIngot, 1, Collections.emptyList()));
        byOut.put(ironIngot, ingotRecipes);

        byOut.put(ironPlate, Collections.singletonList(new RecipeStep("craft_iron_plate", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1, Collections.singletonList(IngredientSpec.consumed(ironIngot, 2)),
                Collections.emptyList(), false, ironPlate, 1, Collections.emptyList())));

        List<WorldStation> stations = Arrays.asList(
                WorldStation.vanillaFurnace(new BlockPos3(0, 4, 0)),
                WorldStation.craftingStation(new BlockPos3(1, 4, 0), "Crafting Table")
        );
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ironIngot, 4);
        stock.put(crushedOre, 200);

        ProductionPlan plan = ProductionPlanner.plan(ironPlate, 7, stock, stations,
                t -> byOut.getOrDefault(t, Collections.emptyList()));
        assertTrue(plan.success, "Must cleanly smelt Crushed Pyrite despite 4x Iron Ingot stock + 45 recycle/unpack traps: " + plan.summary);
        assertEquals(2, plan.stages.size(), "Expected 1 smelting stage (10 ingots) + 1 plate crafting stage (7 plates)");
        assertEquals("smelt_crushed_pyrite", plan.stages.get(0).recipe.recipeId);
        assertEquals(10, plan.stages.get(0).expectedOutputCount);
        assertEquals("craft_iron_plate", plan.stages.get(1).recipe.recipeId);
    }

    @Test
    void betterMachinePriorityRetiresOlderMachinesAndShardsUpToSixteenPeers() {
        // 1. Machine speed ranking: Multi-Smelter > IV > EV > HV > MV > LV > High-Pressure Steam > Bronze Steam > Vanilla
        WorldStation vanilla = WorldStation.vanillaFurnace(new BlockPos3(0, 4, 0));
        WorldStation bronzeSteam = WorldStation.gtMachine(new BlockPos3(1, 4, 0), "gt.recipe.furnace", "Steam Furnace", 1, 103, -1);
        WorldStation hpSteam = WorldStation.gtMachine(new BlockPos3(2, 4, 0), "gt.recipe.furnace", "High Pressure Steam Furnace", 1, 104, -1);
        WorldStation lvElec = WorldStation.gtMachine(new BlockPos3(3, 4, 0), "gt.recipe.furnace", "Basic Electric Furnace", 1, 310, -1);
        WorldStation hvElec = WorldStation.gtMachine(new BlockPos3(4, 4, 0), "gt.recipe.furnace", "Advanced Electric Furnace II", 3, 312, -1);
        WorldStation multiSmelter = WorldStation.gtMultiblock(
                new BlockPos3(5, 4, 0), "gt.recipe.multismelter", "Multi Smelter", 3, 1003, 0, false,
                Arrays.asList("gt.recipe.furnace", "vanilla:furnace"),
                Collections.singletonList(new BlockPos3(5, 4, 1)),
                Collections.singletonList(new BlockPos3(5, 4, -1)),
                Collections.emptyList(), Collections.emptyList());

        assertTrue(multiSmelter.getMachineSpeedRank() > hvElec.getMachineSpeedRank());
        assertTrue(hvElec.getMachineSpeedRank() > lvElec.getMachineSpeedRank());
        assertTrue(lvElec.getMachineSpeedRank() > hpSteam.getMachineSpeedRank());
        assertTrue(hpSteam.getMachineSpeedRank() > bronzeSteam.getMachineSpeedRank());
        assertTrue(bronzeSteam.getMachineSpeedRank() > vanilla.getMachineSpeedRank());

        // 2a. Tier-upgrade assist rule: when 1x MV + 8x LV Bending Machines exist (upgrading to 8x MV),
        //     priority goes to MV (2x speed-weighted share), while all 8x LV machines assist in parallel!
        ItemKey ironPlate = ItemKey.of("gt:plate_iron", 0, "Iron Plate");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        RecipeStep bendPlate = new RecipeStep("bend_iron_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender", 1, -1, 100,
                Collections.singletonList(IngredientSpec.consumed(ironIngot, 1)), Collections.emptyList(), false,
                ironPlate, 1, Collections.emptyList());
        List<WorldStation> upgradingBenders = new ArrayList<>();
        upgradingBenders.add(WorldStation.gtMachine(new BlockPos3(0, 4, 0), "gt.recipe.bender", "Advanced Bending Machine", 2, 222, -1));
        for (int i = 0; i < 8; i++) {
            upgradingBenders.add(WorldStation.gtMachine(new BlockPos3(i + 1, 4, 0), "gt.recipe.bender", "Basic Bending Machine", 1, 221, -1));
        }
        // Single batch strictly picks the 1x MV machine first
        ProductionPlan singleMvPlan = ProductionPlanner.plan(ironPlate, 1, Collections.singletonMap(ironIngot, 64), upgradingBenders,
                t -> t.matches(ironPlate) ? Collections.singletonList(bendPlate) : Collections.emptyList());
        assertTrue(singleMvPlan.success);
        assertEquals(1, singleMvPlan.stages.size());
        assertEquals(2, singleMvPlan.stages.get(0).station.tier, "Single batch must prioritize the higher-tier MV machine!");

        // Large batch (20 plates): 1x MV (weight 2 -> 4 plates) + 8x LV (weight 1 -> 2 plates each) = all 9 finish simultaneously!
        ProductionPlan assistPlan = ProductionPlanner.plan(ironPlate, 20, Collections.singletonMap(ironIngot, 64), upgradingBenders,
                t -> t.matches(ironPlate) ? Collections.singletonList(bendPlate) : Collections.emptyList());
        assertTrue(assistPlan.success);
        assertEquals(9, assistPlan.stages.size(), "1x MV + 8x LV during upgrade must all work in parallel!");
        assertEquals(2, assistPlan.stages.get(0).station.tier, "MV machine must be first stage!");
        assertEquals(4, assistPlan.stages.get(0).expectedOutputCount, "2x faster MV machine gets 4 batches while each LV gets 2!");

        // 2b. Once enough top-tier machines exist (4x MV + 8x LV), retire all 8x LV and run strictly across the 4x MV!
        List<WorldStation> upgradedBenders = new ArrayList<>(upgradingBenders);
        for (int i = 1; i <= 3; i++) {
            upgradedBenders.add(WorldStation.gtMachine(new BlockPos3(i, 4, 2), "gt.recipe.bender", "Advanced Bending Machine", 2, 222, -1));
        }
        ProductionPlan retiredLvPlan = ProductionPlanner.plan(ironPlate, 16, Collections.singletonMap(ironIngot, 64), upgradedBenders,
                t -> t.matches(ironPlate) ? Collections.singletonList(bendPlate) : Collections.emptyList());
        assertTrue(retiredLvPlan.success);
        assertEquals(4, retiredLvPlan.stages.size(), "Once 4x MV exist, all 8x older LV machines must be retired!");
        for (ProductionPlan.PlannedStage st : retiredLvPlan.stages) {
            assertEquals(2, st.station.tier);
            assertEquals(4, st.expectedOutputCount);
        }

        // 2c. Obsolete Vanilla Furnaces (rank=1) are ALWAYS retired once powered Steam/HP Furnaces exist!
        ItemKey ore = ItemKey.of("gt:iron_ore", 0, "Iron Ore");
        ItemKey ingot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        RecipeStep smelt = new RecipeStep("smelt_iron", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(ore, 1)), Collections.emptyList(), false,
                ingot, 1, Collections.emptyList());
        List<WorldStation> mixedFurnaces = Arrays.asList(
                vanilla,
                WorldStation.vanillaFurnace(new BlockPos3(0, 4, 1)),
                bronzeSteam,
                WorldStation.gtMachine(new BlockPos3(1, 4, 1), "gt.recipe.furnace", "Steam Furnace", 1, 103, -1),
                hpSteam,
                WorldStation.gtMachine(new BlockPos3(2, 4, 1), "gt.recipe.furnace", "High Pressure Steam Furnace", 1, 104, -1),
                WorldStation.gtMachine(new BlockPos3(2, 4, 2), "gt.recipe.furnace", "High Pressure Steam Furnace", 1, 104, -1),
                WorldStation.gtMachine(new BlockPos3(2, 4, 3), "gt.recipe.furnace", "High Pressure Steam Furnace", 1, 104, -1)
        );
        ProductionPlan hpPlan = ProductionPlanner.plan(ingot, 16, Collections.singletonMap(ore, 64), mixedFurnaces,
                t -> t.matches(ingot) ? Collections.singletonList(smelt) : Collections.emptyList());
        assertTrue(hpPlan.success);
        assertEquals(4, hpPlan.stages.size(), "4x High Pressure Steam Furnaces retire Bronze Steam & Vanilla Furnaces!");
        for (ProductionPlan.PlannedStage st : hpPlan.stages) {
            assertEquals(15, st.station.getMachineSpeedRank());
            assertEquals(4, st.expectedOutputCount);
        }

        // 3. 16x Bricked Blast Furnaces shard 32x Steel into 16 parallel stages of 2x Steel each!
        ItemKey steel = ItemKey.of("gt:ingot_steel", 0, "Steel Ingot");
        ItemKey coke = ItemKey.of("rc:fuel_coke", 0, "Coal Coke");
        RecipeStep bbfSteel = new RecipeStep("bbf_steel", RecipeStep.Kind.GT_MACHINE, "gt.recipe.primitiveblastfurnace",
                0, -1, 1200, Arrays.asList(IngredientSpec.consumed(ingot, 1), IngredientSpec.consumed(coke, 1)),
                Collections.emptyList(), false, steel, 1, Collections.emptyList());
        List<WorldStation> bbfs = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            bbfs.add(WorldStation.gtMachine(new BlockPos3(i * 2, 4, 0), "gt.recipe.primitiveblastfurnace",
                    "Bricked Blast Furnace", 0, 140, -1));
        }
        Map<ItemKey, Integer> bbfStock = new LinkedHashMap<>();
        bbfStock.put(ingot, 64);
        bbfStock.put(coke, 64);
        ProductionPlan bbfPlan = ProductionPlanner.plan(steel, 32, bbfStock, bbfs,
                t -> t.matches(steel) ? Collections.singletonList(bbfSteel) : Collections.emptyList());
        assertTrue(bbfPlan.success);
        assertEquals(16, bbfPlan.stages.size(), "32x Steel must shard across all 16 Bricked Blast Furnaces (2 each)!");

        // 4. 4x Coke Ovens shard 4x Charcoal (despite Creosote Oil byproduct fluid!) across all 4 Coke Ovens!
        ItemKey log = ItemKey.of("minecraft:log", 0, "Oak Log");
        ItemKey charcoal = ItemKey.of("minecraft:coal", 1, "Charcoal");
        ItemKey creosote = ItemKey.fluid("creosote", "Creosote Oil");
        RecipeStep cokeRecipe = new RecipeStep("coke_charcoal", RecipeStep.Kind.GT_MACHINE, "gt.recipe.cokeoven",
                0, -1, 1800, Collections.singletonList(IngredientSpec.consumed(log, 1)),
                Collections.emptyList(), false, charcoal, 1,
                Collections.singletonList(new RecipeStep.ItemAmount(creosote, 250)));
        List<WorldStation> cokeOvens = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(0, 5, 0), "gt.recipe.cokeoven", "Coke Oven", 0, 236, -1),
                WorldStation.gtMachine(new BlockPos3(3, 5, 0), "gt.recipe.cokeoven", "Coke Oven", 0, 236, -1),
                WorldStation.gtMachine(new BlockPos3(6, 5, 0), "gt.recipe.cokeoven", "Coke Oven", 0, 236, -1),
                WorldStation.gtMachine(new BlockPos3(9, 5, 0), "gt.recipe.cokeoven", "Coke Oven", 0, 236, -1)
        );
        ProductionPlan cokePlan = ProductionPlanner.plan(charcoal, 4, Collections.singletonMap(log, 64), cokeOvens,
                t -> t.matches(charcoal) ? Collections.singletonList(cokeRecipe) : Collections.emptyList());
        assertTrue(cokePlan.success);
        assertEquals(4, cokePlan.stages.size(), "4x Charcoal with Creosote byproduct must shard across all 4 Coke Ovens!");
    }

    @Test
    void cauldronWashingUnlocksRawRedstoneAndRetiresWhenLvCentrifugeInstalled() {
        ItemKey rawRedstone = ItemKey.of("gt:raw_redstone", 0, "Raw Redstone Ore");
        ItemKey impureRedstone = ItemKey.of("gt:impure_redstone", 0, "Impure Redstone Dust");
        ItemKey redstone = ItemKey.of("minecraft:redstone", 0, "Redstone Dust");

        RecipeStep crush = new RecipeStep("crush_redstone", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(IngredientSpec.consumed(rawRedstone, 1)),
                Collections.emptyList(), false, impureRedstone, 5, Collections.emptyList());
        RecipeStep cauldronWash = new RecipeStep("cauldron_redstone", RecipeStep.Kind.CAULDRON_WASH, "gt.recipe.cauldron",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumed(impureRedstone, 1)),
                Collections.emptyList(), false, redstone, 1, Collections.emptyList());
        RecipeStep lvCentrifuge = new RecipeStep("centrifuge_redstone", RecipeStep.Kind.GT_MACHINE, "gt.recipe.centrifuge",
                1, -1, 40, Collections.singletonList(IngredientSpec.consumed(impureRedstone, 1)),
                Collections.emptyList(), false, redstone, 1, Collections.emptyList());

        Map<ItemKey, List<RecipeStep>> byOut = new HashMap<>();
        byOut.put(impureRedstone, Collections.singletonList(crush));
        byOut.put(redstone, Arrays.asList(cauldronWash, lvCentrifuge));
        IRecipeSource src = t -> byOut.getOrDefault(t, Collections.emptyList());

        // Stone/Steam Age (only Cauldron): plans cleanly through Cauldron Washing!
        List<WorldStation> steamStations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 4, 0), "Craft"),
                WorldStation.cauldron(new BlockPos3(1, 4, 0))
        );
        ProductionPlan steamPlan = ProductionPlanner.plan(redstone, 20, Collections.singletonMap(rawRedstone, 64), steamStations, src);
        assertTrue(steamPlan.success, steamPlan.summary);
        assertEquals(RecipeStep.Kind.CAULDRON_WASH, steamPlan.stages.get(1).recipe.kind);

        // LV Age (Cauldron + LV Centrifuge): LV Centrifuge automatically retires Cauldron!
        List<WorldStation> lvStations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 4, 0), "Craft"),
                WorldStation.cauldron(new BlockPos3(1, 4, 0)),
                WorldStation.gtMachine(new BlockPos3(2, 4, 0), "gt.recipe.centrifuge", "Basic Centrifuge", 1, 361, -1)
        );
        ProductionPlan lvPlan = ProductionPlanner.plan(redstone, 20, Collections.singletonMap(rawRedstone, 64), lvStations, src);
        assertTrue(lvPlan.success, lvPlan.summary);
        assertEquals("centrifuge_redstone", lvPlan.stages.get(1).recipe.recipeId,
                "LV Centrifuge must automatically retire Stone/Steam Age Cauldron washing!");
    }

    @Test
    void powerBudgetSkipsUnderpoweredSteamMachineAndEnablesOnceBoilersSufficient() {
        ItemKey copper = ItemKey.of("gt:ingotCopper", 0, "Copper Ingot");
        ItemKey tin = ItemKey.of("gt:ingotTin", 0, "Tin Ingot");
        ItemKey bronzeDust = ItemKey.of("gt:dustBronze", 0, "Bronze Dust");
        ItemKey bronzeIngot = ItemKey.of("gt:ingotBronze", 0, "Bronze Ingot");

        RecipeStep dustCraft = new RecipeStep(
                "craft_bronze_dust", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(IngredientSpec.consumed(copper, 3), IngredientSpec.consumed(tin, 1)),
                Collections.emptyList(), false, bronzeDust, 3, Collections.emptyList());
        RecipeStep furnaceSmelt = new RecipeStep(
                "furnace_bronze", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(bronzeDust, 1)),
                Collections.emptyList(), false, bronzeIngot, 1, Collections.emptyList());
        RecipeStep alloySmelt = new RecipeStep(
                "steam_alloy_bronze", RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter", 1, -1, 200,
                Arrays.asList(IngredientSpec.consumed(copper, 3), IngredientSpec.consumed(tin, 1)),
                Collections.emptyList(), false, bronzeIngot, 4, Collections.emptyList());

        Map<ItemKey, List<RecipeStep>> byOut = new HashMap<>();
        byOut.put(bronzeDust, Collections.singletonList(dustCraft));
        byOut.put(bronzeIngot, Arrays.asList(alloySmelt, furnaceSmelt));
        IRecipeSource src = t -> byOut.getOrDefault(t, Collections.emptyList());

        Map<ItemKey, Integer> stock = new HashMap<>();
        stock.put(copper, 64);
        stock.put(tin, 32);

        // Underpowered Steam Alloy Smelter (only 1 boiler = 6 L/t < 32 L/t): skipped cleanly -> uses Furnace!
        WorldStation underpoweredAlloy = WorldStation.gtMachine(
                new BlockPos3(2, 4, 0), "gt.recipe.alloysmelter", "Steam Alloy Smelter", 1, 118, -1)
                .withExtraTag("gt:steam_bronze").withExtraTag("gt:underpowered");
        List<WorldStation> lowSteamStations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 4, 0), "Craft"),
                WorldStation.vanillaFurnace(new BlockPos3(1, 4, 0)),
                underpoweredAlloy
        );
        ProductionPlan lowSteamPlan = ProductionPlanner.plan(bronzeIngot, 12, stock, lowSteamStations, src);
        assertTrue(lowSteamPlan.success, lowSteamPlan.summary);
        assertTrue(lowSteamPlan.stages.stream().noneMatch(s -> "gt.recipe.alloysmelter".equals(s.recipe.machineId)),
                "Underpowered Steam Alloy Smelter must be skipped so it never starves and restarts!");

        // Properly powered Steam Alloy Smelter (8 boilers = 48 L/t >= 32 L/t): selected for 3:4 yield!
        WorldStation poweredAlloy = WorldStation.gtMachine(
                new BlockPos3(2, 4, 0), "gt.recipe.alloysmelter", "Steam Alloy Smelter", 1, 118, -1)
                .withExtraTag("gt:steam_bronze");
        List<WorldStation> okSteamStations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 4, 0), "Craft"),
                WorldStation.vanillaFurnace(new BlockPos3(1, 4, 0)),
                poweredAlloy
        );
        ProductionPlan okSteamPlan = ProductionPlanner.plan(bronzeIngot, 12, stock, okSteamStations, src);
        assertTrue(okSteamPlan.success, okSteamPlan.summary);
        assertEquals("steam_alloy_bronze", okSteamPlan.stages.get(0).recipe.recipeId,
                "Powered Steam Alloy Smelter must immediately win once boiler L/t >= demand!");
    }

    @Test
    void chiselCarvingUnlocksVanillaGlassFromClearGlassAndRetiresWhenAlloySmelterMoldAvailable() {
        ItemKey glassDust = ItemKey.of("gt:dust_glass", 0, "Glass Dust");
        ItemKey clearGlass = ItemKey.of("TConstruct:GlassBlock", 0, "Clear Glass");
        ItemKey vanillaGlass = ItemKey.of("minecraft:glass", 0, "Glass");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey stick = ItemKey.of("minecraft:stick", 0, "Stick");
        ItemKey ironChisel = ItemKey.of("chisel:chisel", ItemKey.WILDCARD_META, "Chisel");
        ItemKey moldBlock = ItemKey.of("gt:mold_block", 0, "Mold (Block)");

        RecipeStep craftChisel = new RecipeStep("craft_chisel", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Arrays.asList(IngredientSpec.consumed(ironIngot, 1), IngredientSpec.consumed(stick, 1)),
                Collections.emptyList(), false, ironChisel, 1, Collections.emptyList());
        RecipeStep smeltClear = new RecipeStep("smelt_clear_glass", RecipeStep.Kind.SMELTING, "vanilla:furnace",
                0, -1, 200, Collections.singletonList(IngredientSpec.consumed(glassDust, 1)),
                Collections.emptyList(), false, clearGlass, 1, Collections.emptyList());
        RecipeStep chiselToVanilla = new RecipeStep("chisel:glass:clear->vanilla", RecipeStep.Kind.CHISEL, "chisel:chisel",
                0, -1, 10, Arrays.asList(IngredientSpec.consumed(clearGlass, 1),
                        IngredientSpec.tool(Collections.singletonList(ironChisel), "Chisel")),
                Collections.emptyList(), false, vanillaGlass, 1, Collections.emptyList());
        RecipeStep alloyGlass = new RecipeStep("alloy_smelter_glass", RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter",
                1, -1, 120, Arrays.asList(IngredientSpec.consumed(glassDust, 1),
                        IngredientSpec.nonConsumedCatalyst(moldBlock)),
                Collections.emptyList(), false, vanillaGlass, 1, Collections.emptyList());

        Map<ItemKey, List<RecipeStep>> byOut = new HashMap<>();
        byOut.put(ironChisel, Collections.singletonList(craftChisel));
        byOut.put(clearGlass, Collections.singletonList(smeltClear));
        byOut.put(vanillaGlass, Arrays.asList(alloyGlass, chiselToVanilla));
        IRecipeSource src = t -> byOut.getOrDefault(t, Collections.emptyList());

        List<WorldStation> stations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 4, 0), "Craft"),
                WorldStation.vanillaFurnace(new BlockPos3(1, 4, 0)),
                WorldStation.gtMachine(new BlockPos3(2, 4, 0), "gt.recipe.alloysmelter", "Steam Alloy Smelter", 1, 118, -1)
                        .withExtraTag("gt:steam_bronze")
        );

        // 1. Pre-Mold (Tier 0.5 A Clear View): auto-crafts Iron Chisel, smelts Clear Glass, and chisels into Vanilla Glass!
        Map<ItemKey, Integer> preMoldStock = new HashMap<>();
        preMoldStock.put(glassDust, 16);
        preMoldStock.put(ironIngot, 8);
        preMoldStock.put(stick, 8);
        ProductionPlan chiselPlan = ProductionPlanner.plan(vanillaGlass, 6, preMoldStock, stations, src);
        assertTrue(chiselPlan.success, chiselPlan.summary);
        assertTrue(chiselPlan.stages.stream().anyMatch(s -> s.recipe.kind == RecipeStep.Kind.CHISEL),
                "Pre-Mold Vanilla Glass must use native Chisel carving!");
        assertTrue(chiselPlan.stages.stream().anyMatch(s -> s.recipe.primaryOutput.matches(ironChisel)),
                "Missing Iron Chisel must be auto-crafted as a reusable tool!");

        // 2. Post-Mold (has Mold Block in stock): Steam Alloy Smelter wins over Chisel automatically!
        Map<ItemKey, Integer> postMoldStock = new HashMap<>(preMoldStock);
        postMoldStock.put(moldBlock, 1);
        ProductionPlan alloyPlan = ProductionPlanner.plan(vanillaGlass, 6, postMoldStock, stations, src);
        assertTrue(alloyPlan.success, alloyPlan.summary);
        assertEquals("alloy_smelter_glass", alloyPlan.stages.get(0).recipe.recipeId,
                "Steam Alloy Smelter + Mold (Block) must automatically replace Chisel once Mold is crafted!");
    }

    @Test
    void waterSourceRefillsEmptyClayBucketsForConcreteAndFirebricks() {
        ItemKey clayEmpty = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Fired Clay Bucket");
        ItemKey clayWater = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater", 0, "Water Clay Bucket");
        ItemKey concreteBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketConcrete", 0, "Concrete Clay Bucket");
        ItemKey firebrick = ItemKey.of("gt:firebrick", 0, "Firebrick");
        ItemKey gypsum = ItemKey.of("gt:dust_gypsum", 0, "Gypsum Dust");
        ItemKey firebricksBlock = ItemKey.of("gregtech:gt.blockcasings4", 15, "Firebricks");

        RecipeStep fillWater = new RecipeStep("water_fill:clay_bucket", RecipeStep.Kind.WATER_FILL, "gtnhrts:water_source",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumed(clayEmpty, 1)),
                Collections.emptyList(), false, clayWater, 1, Collections.emptyList());
        RecipeStep mixConcrete = new RecipeStep("craft_concrete", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(IngredientSpec.consumed(clayWater, 1)),
                Collections.emptyList(), false, concreteBucket, 1, Collections.emptyList());
        RecipeStep craftFirebricks = new RecipeStep("craft_firebricks", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, Arrays.asList(
                        IngredientSpec.consumed(firebrick, 6),
                        IngredientSpec.consumed(gypsum, 2),
                        IngredientSpec.consumed(concreteBucket, 1)),
                Collections.emptyList(), false, firebricksBlock, 1, Collections.emptyList());

        Map<ItemKey, List<RecipeStep>> byOut = new HashMap<>();
        byOut.put(clayWater, Collections.singletonList(fillWater));
        byOut.put(concreteBucket, Collections.singletonList(mixConcrete));
        byOut.put(firebricksBlock, Collections.singletonList(craftFirebricks));
        IRecipeSource src = t -> byOut.getOrDefault(t, Collections.emptyList());

        List<WorldStation> stations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 4, 0), "Craft"),
                WorldStation.waterSource(new BlockPos3(2, 5, 0))
        );
        Map<ItemKey, Integer> stock = new HashMap<>();
        stock.put(clayEmpty, 12);
        stock.put(firebrick, 72);
        stock.put(gypsum, 24);

        ProductionPlan plan = ProductionPlanner.plan(firebricksBlock, 8, stock, stations, src);
        assertTrue(plan.success, plan.summary);
        assertEquals(RecipeStep.Kind.WATER_FILL, plan.stages.get(0).recipe.kind,
                "Stage 0 must refill empty Fired Clay Buckets at the Railcraft Water Tank / Water Source!");
        assertEquals(8, plan.stages.get(0).expectedOutputCount);
    }

    @Test
    void concurrencyPowerThrottleNeverExceedsBoilerSteamOrGeneratorEuBudget() {
        // 1. Steam budget = 42 L/t (7 active Small Coal Boilers):
        //    First machine (Steam Alloy Smelter, 32 L/t) allowed (0 + 32 <= 42);
        //    Concurrent Steam Furnace (8 L/t) allowed (32 + 8 = 40 <= 42);
        //    Concurrent Steam Macerator (16 L/t) THROTTLED (32 + 16 = 48 > 42 -> zero restarts!).
        assertTrue(WorldStation.canDispatchWithinPowerBudget(
                0, 32, 42, 42, 0, 0, 0, 0));
        assertTrue(WorldStation.canDispatchWithinPowerBudget(
                32, 8, 42, 42, 0, 0, 0, 0));
        assertFalse(WorldStation.canDispatchWithinPowerBudget(
                32, 16, 42, 42, 0, 0, 0, 0),
                "Must throttle extra concurrent Steam machine when active draw + demand > active Boiler L/t!");

        // 2. Upgraded Steam budget = 84 L/t (14 active Small Coal Boilers):
        //    Alloy Smelter (32) + 2x Macerator (32) + 2x Furnace (16) = 80 <= 84 ALLOWED; +16 (96 > 84) THROTTLED!
        assertTrue(WorldStation.canDispatchWithinPowerBudget(
                64, 16, 84, 84, 0, 0, 0, 0));
        assertFalse(WorldStation.canDispatchWithinPowerBudget(
                80, 16, 84, 84, 0, 0, 0, 0));

        // 3. Electric budget = 128 EU/t (4x LV Steam Turbines, no battery):
        //    3 running (96 EU/t) + 1 more LV machine (32 EU/t) = 128 <= 128 ALLOWED; 5th (160 > 128) THROTTLED!
        assertTrue(WorldStation.canDispatchWithinPowerBudget(
                0, 0, 0, 0, 96, 32, 128, 0));
        assertFalse(WorldStation.canDispatchWithinPowerBudget(
                0, 0, 0, 0, 128, 32, 128, 0),
                "Must throttle extra concurrent LV/MV/HV/EV/IV machine past live Generator EU/t!");
        //    With charged >= 32,768 EU battery buffer, brief burst headroom up to 1.5x (192 EU/t) is permitted!
        assertTrue(WorldStation.canDispatchWithinPowerBudget(
                0, 0, 0, 0, 128, 32, 128, 65536));
    }

    @Test
    void smelteryCastingFullStockNeverLosesToChiselAndHotKeysCatchMoltenAndCryoCells() {
        // Bug #66: 5000/5000 mB molten glass in Tinkers' Smeltery MUST choose Casting Basin over Chisel loop!
        ItemKey moltenGlass = ItemKey.smelteryFluid("glass.molten", "Molten Glass [Smeltery]");
        ItemKey clearGlass = ItemKey.of("TConstruct:GlassBlock", 0, "Clear Glass");
        ItemKey vanillaGlass = ItemKey.of("minecraft:glass", 0, "Glass");
        ItemKey ironChisel = ItemKey.of("chisel:chisel", 0, "Chisel");

        RecipeStep castBasin = new RecipeStep("tic_cast_glass", RecipeStep.Kind.TIC_CASTING_BASIN, "tconstruct:casting_basin",
                0, -1, 100, Collections.singletonList(IngredientSpec.consumed(moltenGlass, 1000)),
                Collections.emptyList(), false, clearGlass, 1, Collections.emptyList());
        RecipeStep chiselClear = new RecipeStep("chisel_clear", RecipeStep.Kind.CHISEL, "chisel:chisel",
                0, -1, 10, Arrays.asList(
                        IngredientSpec.consumed(vanillaGlass, 1),
                        IngredientSpec.tool(Collections.singletonList(ironChisel), "Chisel")),
                Collections.emptyList(), false, clearGlass, 1, Collections.emptyList());
        RecipeStep chiselVanilla = new RecipeStep("chisel_vanilla", RecipeStep.Kind.CHISEL, "chisel:chisel",
                0, -1, 10, Arrays.asList(
                        IngredientSpec.consumed(clearGlass, 1),
                        IngredientSpec.tool(Collections.singletonList(ironChisel), "Chisel")),
                Collections.emptyList(), false, vanillaGlass, 1, Collections.emptyList());

        Map<ItemKey, List<RecipeStep>> byOut = new HashMap<>();
        byOut.put(clearGlass, Arrays.asList(chiselClear, castBasin));
        byOut.put(vanillaGlass, Collections.singletonList(chiselVanilla));
        IRecipeSource src = t -> byOut.getOrDefault(t, Collections.emptyList());

        List<WorldStation> stations = Arrays.asList(
                WorldStation.ticSmeltery(new BlockPos3(0, 5, 0)),
                WorldStation.ticCastingBasin(new BlockPos3(2, 4, 0), new BlockPos3(0, 5, 0), new BlockPos3(2, 5, 0))
        );
        Map<ItemKey, Integer> stock = new HashMap<>();
        stock.put(moltenGlass, 5000);
        stock.put(ironChisel, 1);

        // Exactly 5x (full 5000/5000 stock -> stockReadiness=220) MUST succeed via Casting Basin!
        ProductionPlan p5 = ProductionPlanner.plan(vanillaGlass, 5, stock, stations, src);
        assertTrue(p5.success, "5x Glass with 5000mB molten glass must succeed: " + p5.summary);
        assertEquals(RecipeStep.Kind.TIC_CASTING_BASIN, p5.stages.get(0).recipe.kind);

        // Bug #72 + Batch Fix #37: HotItemSafetyHelper catches molten/steam/cryo fluid cell AND raw fluid keys & BartWorks hot ingots
        assertTrue(HotItemSafetyHelper.isHotKey(ItemKey.of("IC2:itemFluidCell#fluid=molten.steel", 0, "Molten Steel Cell")));
        assertTrue(HotItemSafetyHelper.isHotKey(ItemKey.of("IC2:itemFluidCell#fluid=liquid_oxygen", 0, "Liquid Oxygen Cell")));
        assertTrue(HotItemSafetyHelper.isHotKey(ItemKey.fluid("molten.redstone", "熔融红石")));
        assertTrue(HotItemSafetyHelper.isHotKey(ItemKey.fluid("molten.stainlesssteel", "熔融不锈钢")));
        assertTrue(HotItemSafetyHelper.isHotKey(ItemKey.fluid("liquid_oxygen", "液氧")));
        assertTrue(HotItemSafetyHelper.isHotKey(ItemKey.fluid("steam", "蒸汽")));
        assertFalse(HotItemSafetyHelper.isHotKey(ItemKey.fluid("water", "水")));
        assertFalse(HotItemSafetyHelper.isHotKey(ItemKey.fluid("oxygen", "氧")));
        assertTrue(HotItemSafetyHelper.isHotKey(ItemKey.of("bartworks:gt.bwMetaGeneratedingotHot", 42, "Hot Indium Ingot")));
        assertFalse(HotItemSafetyHelper.isHotKey(ItemKey.of("IC2:itemFluidCell#fluid=water", 0, "Water Cell")));

        // Feature #75/#76: AE2 Wireless Terminal virtual station always has distance 0 from any base coordinates!
        BlockPos3 farBase = new BlockPos3(500, 64, -900);
        assertEquals(0.0, WorldStation.effectiveStorageDistSq(WorldStation.AE2_WIRELESS_POS, farBase));
        assertTrue(WorldStation.effectiveStorageDistSq(new BlockPos3(505, 64, -900), farBase) > 0.0);
        assertTrue(RtsConfig.stationScanRadius >= 96 && RtsConfig.storageScanRadius >= 96,
                "Default scan radius must cover large multiplayer bases (>= 96 blocks)!");
    }

    @Test
    void smelteryNeverRecyclesGtMoldsUnderChineseLocaleAndAe2TerminalRequiresPanelFaceHit() {
        // Bug #88: GT Molds (32300..32399), plates, gears, tools, machines MUST NEVER be melted in Tinkers' Smeltery,
        // even under Chinese localization where displayName lacks English "mold" / "shape"!
        assertTrue(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metaitem.01", 32306, "gt.metaitem.01.32306", "模具（锭）", ""));
        assertTrue(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metaitem.01", 32302, "gt.metaitem.01.32302", "模具（外壳）", ""));
        assertTrue(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metaitem.01", 32303, "gt.metaitem.01.32303", "模具（齿轮）", ""));
        assertTrue(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metaitem.01", 17305, "gt.metaitem.01.17305", "钢板", "plateSteel"));
        assertTrue(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metatool.01", 16, "gt.metatool.01.16", "扳手", ""));
        // Raw ingots, dusts, nuggets, ores, and slime/glue remain allowed!
        assertFalse(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metaitem.01", 11305, "gt.metaitem.01.11305", "钢锭", "ingotSteel"));
        assertFalse(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metaitem.01", 11301, "gt.metaitem.01.11301", "黄铜锭", "ingotBrass"));
        assertFalse(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metaitem.01", 2305, "gt.metaitem.01.2305", "钢粉", "dustSteel"));
        assertFalse(com.gtnhrts.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "minecraft:iron_ingot", 0, "item.ingotIron", "铁锭", "ingotIron"));

        // Bug #90: AE2 ME Crafting Terminal mounted on NORTH face (nx=0, ny=0, nz=-1, ordinal=2) of (-92, 4, 1006):
        // Clicking the center Glass Cable on the EAST side from (-88.5, 5.62, 1003.5) MUST be rejected!
        assertFalse(com.gtnhrts.projection.ProjectionMath.isValidAe2TerminalPanelHit(
                -88.5, 5.62, 1003.5, -92, 4, 1006, -91.375, 4.5, 1006.5, 5, 0, 0, -1, 2),
                "Grazing the center AE2 Glass Cable must NOT count as clicking a NORTH-mounted Terminal!");
        // Standing behind (SOUTH of) the Terminal MUST be rejected!
        assertFalse(com.gtnhrts.projection.ProjectionMath.isValidAe2TerminalPanelHit(
                -91.5, 5.62, 1008.5, -92, 4, 1006, -91.5, 4.5, 1006.06, 2, 0, 0, -1, 2));
        // Standing in front (NORTH) at (-91.5, 5.62, 1005.5) hitting the NORTH panel (z=1006.06) MUST succeed!
        assertTrue(com.gtnhrts.projection.ProjectionMath.isValidAe2TerminalPanelHit(
                -91.5, 5.62, 1005.5, -92, 4, 1006, -91.5, 4.5, 1006.06, 2, 0, 0, -1, 2));

        // Bug #94: Hot molten fluid cell carried in inventory MUST match planned fluid:<name> consumer inputs
        // (e.g. Cupronickel Coil Assembler consuming fluid:molten.tin) so AntiScald hands off instead of offloading in a loop!
        ItemKey moltenTinCell = ItemKey.of("IC2:itemFluidCell#fluid=molten.tin", 0, "通用流体单元");
        ItemKey moltenTinFluid = ItemKey.fluid("molten.tin", "熔融锡");
        ItemKey moltenLeadFluid = ItemKey.fluid("molten.lead", "熔融铅");
        assertEquals("molten.tin", HotItemSafetyHelper.extractContainedFluidName(moltenTinCell));
        assertTrue(HotItemSafetyHelper.hotItemMatchesInput(moltenTinCell, moltenTinFluid),
                "Molten Tin cell MUST match fluid:molten.tin stage input!");
        assertTrue(HotItemSafetyHelper.hotItemMatchesInput(moltenTinFluid, moltenTinCell));
        assertFalse(HotItemSafetyHelper.hotItemMatchesInput(moltenTinCell, moltenLeadFluid));

        // Bug #95 / #123: GT machine OreDict wildcard inputs expand dreamcraft:CircuitLV..UV & craftingLens*,
        // NOT concrete circuit items like gt.metaitem.03@32079 inside Circuit Assembler recipes!
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isGtOreExpandableInput(
                "dreamcraft:CircuitLV", java.util.Collections.singletonList("circuitBasic")));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isGtOreExpandableInput(
                "gregtech:gt.metaitem.01", java.util.Collections.singletonList("circuitGood")));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isGtOreExpandableInput(
                "gregtech:gt.metaitem.01", java.util.Collections.singletonList("ingotSteel")));

        // Bug #97a + User Directive: Completely ban ALL disassembly/recycling recipes (plates/gears/rods/pistons/machines/casings!)
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.metaitem.01", 32640, "gregtech:gt.metaitem.01 gt.metaitem.01.32640 电动活塞（lv）", false));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.metaitem.01", 17305, "gregtech:gt.metaitem.01 gt.metaitem.01.17305 钢板 platesteel", false));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.metaitem.02", 31343, "gregtech:gt.metaitem.02 gt.metaitem.02.31343 钴黄铜齿轮", false));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.blockmachines", 291, "gregtech:gt.blockmachines gt.blockmachines.291 基础车床", false));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.blockcasings", 11, "gregtech:gt.blockcasings 隔热机械方块", false));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.metaitem.01", 11057, "gregtech:gt.metaitem.01 gt.metaitem.01.11057 锡锭 ingottin", false));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.metaitem.03", 5500, "gregtech:gt.metaitem.03 gt.metaitem.03.5500 粗钻石矿石 raworediamond", false));
        // Tier-1 Whitelist: Bricks, Nether Bricks, Clay, Glass, Stone, Wood MUST stay allowed for forward maceration!
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isLegitForwardCrushInput("minecraft:brick", 0));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isLegitForwardCrushInput("minecraft:brick_block", 0));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isLegitForwardCrushInput("minecraft:netherbrick", 0));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isLegitForwardCrushInput("minecraft:glass", 0));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isLegitForwardCrushInput("minecraft:clay", 0));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isLegitForwardCrushInput("gregtech:gt.blockmachines", 291));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isLegitForwardCrushInput("gregtech:gt.metaitem.01", 32640));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isLegitForwardCrushInput("gregtech:gt.metaitem.01", 17305));

        // Bug #97b: 1-slot LV Macerator MUST reject mOutputs[1] byproduct recipes while 4-slot HV Macerator accepts them!
        ItemKey tinDust = ItemKey.of("gregtech:gt.metaitem.01", 2057, "Tin Dust");
        ItemKey rawTin = ItemKey.of("gregtech:gt.metaitem.01", 11057, "Tin Ingot");
        ItemKey oreByprod = ItemKey.of("gregtech:gt.metaitem.01", 5032, "Crushed Iron");
        RecipeStep slot1Byproduct = new RecipeStep("mac_byprod", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
                1, -1, 0, false, false, 10000, 0, 1, 200,
                Collections.singletonList(IngredientSpec.consumed(oreByprod, 1)),
                Collections.emptyList(), false, tinDust, 2, Collections.emptyList());
        RecipeStep slot0Primary = new RecipeStep("mac_primary", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
                1, -1, 0, false, false, 10000, 0, 0, 200,
                Collections.singletonList(IngredientSpec.consumed(rawTin, 1)),
                Collections.emptyList(), false, tinDust, 1, Collections.emptyList());
        WorldStation lvMac = WorldStation.gtMachine(new BlockPos3(0, 4, 0), "gt.recipe.macerator", "LV Macerator", 1, 301, -1)
                .withExtraTag("gt:out_slots=1");
        WorldStation hvMac = WorldStation.gtMachine(new BlockPos3(1, 4, 0), "gt.recipe.macerator", "HV Macerator", 3, 303, -1)
                .withExtraTag("gt:out_slots=4");
        Map<ItemKey, Integer> macStock = new HashMap<>();
        macStock.put(oreByprod, 10);
        macStock.put(rawTin, 10);
        IRecipeSource macSrc = t -> t.matches(tinDust) ? Arrays.asList(slot1Byproduct, slot0Primary) : Collections.emptyList();
        ProductionPlan lvPlan = ProductionPlanner.plan(tinDust, 2, macStock, Collections.singletonList(lvMac), macSrc);
        assertTrue(lvPlan.success);
        assertEquals("mac_primary", lvPlan.stages.get(0).recipe.recipeId,
                "1-slot LV Macerator MUST reject slot-1 byproduct recipe and choose slot-0 primary!");
        ProductionPlan hvPlan = ProductionPlanner.plan(tinDust, 2, macStock, Collections.singletonList(hvMac), macSrc);
        assertTrue(hvPlan.success);
        assertEquals("mac_byprod", hvPlan.stages.get(0).recipe.recipeId,
                "4-slot HV Macerator MUST accept slot-1 byproduct recipe!");
    }

    @Test
    void guiClickDriverPacesIc2NbtAndDamageablePickupsWithoutSlowingNormalStackables() {
        // Normal stackable pickup (e.g. wires, plates, chests) keeps full 20 Hz throughput (cooldown = 0)
        assertEquals(0, com.gtnhrts.execution.gui.GuiClickDriver.CooldownPolicy.computePostClickCooldown(1, true, true, false));
        // Placement click (not picking up from non-empty slot) keeps full 20 Hz throughput
        assertEquals(0, com.gtnhrts.execution.gui.GuiClickDriver.CooldownPolicy.computePostClickCooldown(1, true, false, true));
        // Final click in queue (no remaining follow-up ops) needs no extra delay
        assertEquals(0, com.gtnhrts.execution.gui.GuiClickDriver.CooldownPolicy.computePostClickCooldown(1, false, true, true));
        // IC2 damageable / NBT / unstackable pickup with follow-up placement waits 4 ticks for S32->C0F sync!
        assertEquals(4, com.gtnhrts.execution.gui.GuiClickDriver.CooldownPolicy.computePostClickCooldown(1, true, true, true));
        // Respects larger user-configured clickCooldownTicks (e.g. 6 -> base=5 > 4)
        assertEquals(5, com.gtnhrts.execution.gui.GuiClickDriver.CooldownPolicy.computePostClickCooldown(6, true, true, true));
    }

    private abstract static class MockMobilityWorld implements IWorldView {
        private final boolean canFly;
        private final boolean stepAssist;
        private final int maxFall;

        MockMobilityWorld(boolean canFly, boolean stepAssist, int maxFall) {
            this.canFly = canFly;
            this.stepAssist = stepAssist;
            this.maxFall = maxFall;
        }

        @Override public boolean isLoaded(int x, int z) { return true; }
        @Override public boolean isWater(int x, int y, int z) { return false; }
        @Override public boolean isClimbable(int x, int y, int z) { return false; }
        @Override public boolean isDoorOrGate(int x, int y, int z) { return false; }
        @Override public boolean isDangerous(int x, int y, int z) { return false; }
        @Override public boolean isFallingBlock(int x, int y, int z) { return false; }
        @Override public double getBreakCostTicks(int x, int y, int z) { return Double.POSITIVE_INFINITY; }
        @Override public boolean canPlaceAt(int x, int y, int z) { return false; }
        @Override public boolean allowBreak() { return false; }
        @Override public boolean allowPlace() { return false; }
        @Override public boolean allowSprint() { return true; }
        @Override public int maxFallHeight() { return maxFall; }
        @Override public double placeBlockPenalty() { return 20.0; }
        @Override public boolean canFlyOrJetpack() { return canFly; }
        @Override public boolean hasStepAssist() { return stepAssist; }
    }
}
