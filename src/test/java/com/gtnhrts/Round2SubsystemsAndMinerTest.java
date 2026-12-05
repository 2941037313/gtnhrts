package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.BinaryHeapOpenSet;
import com.gtnhrts.baritone.pathing.IWorldView;
import com.gtnhrts.baritone.pathing.MobilityMath;
import com.gtnhrts.baritone.pathing.PathNode;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.bees.BeeBreedingPlanner;
import com.gtnhrts.crops.CropsFarmBuilderPlanner;
import com.gtnhrts.crops.CropsFarmZone;
import com.gtnhrts.crops.CropsNhPlanner;
import com.gtnhrts.oresim.OreSimConfig;
import com.gtnhrts.oresim.miner.BaritoneOreMiner.GoalMineOre;
import com.gtnhrts.oresim.miner.BaritoneOreMiner.MinerScoringPolicy;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.thaumcraft.Tc4ResearchPuzzleSolver;
import org.junit.jupiter.api.Test;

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
 * Pure-Java headless regression &amp; performance verification suite for Round 2 Subsystems &amp; Miner:
 * <ul>
 *   <li>{@code BaritoneOreMiner}: tight buried-ore cardinal/vertical goal, pocket locality &amp; Y-slice scoring,
 *       post-break filler drop filter;</li>
 *   <li>{@code OreSimConfig}: lock-free immutable {@code enabledVeins} volatile snapshot;</li>
 *   <li>{@code CropsFarmBuilderPlanner} &amp; {@code CropsNhPlanner}: concentric clockwise {@code sortInteriorToRim},
 *       boustrophedon (snake) build steps, {@code playerFeet} proximity tie-breaking, {@code 0.9375} farmland Y snap;</li>
 *   <li>{@code BeeBreedingPlanner}: unreachable-pair {@code null} guard, fractional chance normalization,
 *       loaded-princess drone-only pool, 3x3x3 Alveary multiblock cluster dedup, nearest ready apiary selection;</li>
 *   <li>{@code Tc4ResearchPuzzleSolver}: shared-subtree synthesis pool depletion, multi-hex scarce-primal bridge guard,
 *       packed {@code long} state keys, and {@code playerPool} vs {@code bonusPool} combine packet flag planning;</li>
 *   <li>{@code MobilityMath} &amp; {@code BinaryHeapOpenSet}: 0-EU jetpack safety, {@code allowFlying} harness gating,
 *       OpenBlocks Elevator {@code <= 4} solid-block &amp; headspace rules, and {@code initialCapacity=1} half-swap heap.</li>
 * </ul>
 */
class Round2SubsystemsAndMinerTest {

    // ==================== 1. BaritoneOreMiner: Buried-Ore Tight Goal & Locality Scoring ====================

    @Test
    void buriedOreTightGoalNeverStopsBehindStoneWallAndTunnelsAdjacent() {
        BlockPos3 ore = new BlockPos3(5, 30, 0);
        Goal goal = MinerScoringPolicy.createTightMineGoal(ore);
        assertTrue(goal instanceof GoalMineOre);

        // Old GoalNear(2) satisfied (3, 30, 0) behind a stone wall at (4, 30, 0) -> GoalMineOre MUST reject it!
        assertFalse(goal.isInGoal(3, 30, 0), "2 blocks away behind a stone wall must NOT satisfy GoalMineOre");
        assertFalse(goal.isInGoal(4, 30, 1), "Diagonal (|dx|+|dz|==2) behind corner stone must NOT satisfy GoalMineOre");
        assertFalse(goal.isInGoal(5, 30, 0), "Standing inside the ore itself must NOT satisfy GoalMineOre");

        // Valid cardinal & vertical positions that expose a face of the ore
        assertTrue(goal.isInGoal(4, 30, 0), "Cardinal west at same Y exposes west face");
        assertTrue(goal.isInGoal(4, 29, 0), "Cardinal west at dy=-1 exposes west face to player head");
        assertTrue(goal.isInGoal(4, 31, 0), "Cardinal west at dy=+1");
        assertTrue(goal.isInGoal(5, 28, 0), "Directly beneath (dy=-2) exposes bottom face above player head");
        assertTrue(goal.isInGoal(5, 31, 0), "Directly above (dy=+1) exposes top face underfoot");

        // Verify A* with allowBreak=true actually breaks through solid wall x=4 to reach cardinal x=4!
        IWorldView tunnelWorld = new IWorldView() {
            @Override public boolean isLoaded(int x, int z) { return Math.abs(x) <= 16 && Math.abs(z) <= 16; }
            @Override public boolean canWalkOn(int x, int y, int z) { return y == 29 || (x >= 4 && (y == 30 || y == 31) && z == 0); }
            @Override public boolean canWalkThrough(int x, int y, int z) {
                if (y == 29) return false;
                if (x >= 4 && (y == 30 || y == 31) && Math.abs(z) <= 2) return false; // solid stone wall & buried vein
                return true;
            }
            @Override public boolean isWater(int x, int y, int z) { return false; }
            @Override public boolean isClimbable(int x, int y, int z) { return false; }
            @Override public boolean isDoorOrGate(int x, int y, int z) { return false; }
            @Override public boolean isDangerous(int x, int y, int z) { return false; }
            @Override public boolean isFallingBlock(int x, int y, int z) { return false; }
            @Override public boolean isFarmland(int x, int y, int z) { return false; }
            @Override public double getBreakCostTicks(int x, int y, int z) {
                return (y >= 30 && y <= 31) ? 10.0D : 1_000_000.0D;
            }
            @Override public boolean canPlaceAt(int x, int y, int z) { return false; }
            @Override public boolean allowBreak() { return true; }
            @Override public boolean allowPlace() { return false; }
            @Override public boolean allowSprint() { return true; }
            @Override public int maxFallHeight() { return 3; }
            @Override public double placeBlockPenalty() { return 20.0D; }
        };

        Optional<PathResult> opt = new AStarPathFinder(new BlockPos3(2, 30, 0), goal, tunnelWorld).calculate(1500L, 3000L);
        assertTrue(opt.isPresent() && opt.get().reachedGoal, "A* must tunnel into tight mining goal");
        BlockPos3 end = opt.get().positions.get(opt.get().length() - 1);
        assertTrue(MinerScoringPolicy.isInTightMineGoal(ore.x, ore.y, ore.z, end.x, end.y, end.z),
                "Final tunnel node must stand immediately adjacent to buried ore, got " + end);
    }

    @Test
    void minerLocalityScoringKeepsActivePocketOverDistantExposedCaveOresAndIgnoresFillerDrops() {
        BlockPos3 feet = new BlockPos3(10, 40, 10);
        BlockPos3 lastMined = new BlockPos3(11, 40, 10);

        BlockPos3 pocketBuried = new BlockPos3(12, 40, 10);       // 2m away, 1m from lastMined, same Y-slice, buried
        BlockPos3 pocketOffSlice = new BlockPos3(12, 37, 10);     // 3 layers below Y-slice
        BlockPos3 distantCaveExposed = new BlockPos3(18, 40, 10); // 8m away down a cave, exposed to air!

        double scPocket = MinerScoringPolicy.scoreOreCandidate(pocketBuried, feet, lastMined, false);
        double scOffSlice = MinerScoringPolicy.scoreOreCandidate(pocketOffSlice, feet, lastMined, false);
        double scDistantCave = MinerScoringPolicy.scoreOreCandidate(distantCaveExposed, feet, lastMined, true);

        assertTrue(scPocket < scDistantCave,
                "Active <3m pocket ore (" + scPocket + ") must beat 8m distant cave ore (" + scDistantCave + ")");
        assertTrue(scPocket < scOffSlice,
                "Same Y-slice ore (" + scPocket + ") must beat -3Y off-slice ore (" + scOffSlice + ")");

        // Even with lastMined == null, a 2.2m buried ore beats a 6m exposed cave ore because exposed bonus is capped!
        double scNearNoHistory = MinerScoringPolicy.scoreOreCandidate(new BlockPos3(12, 40, 11), feet, null, false);
        double scFarExposedNoHistory = MinerScoringPolicy.scoreOreCandidate(new BlockPos3(16, 40, 10), feet, null, true);
        assertTrue(scNearNoHistory < scFarExposedNoHistory,
                "Capped exposed bonus must not let 6m cave ore beat 2.2m nearby pocket ore");

        // Composite pocket window excludes distant cave ore while active pocket still has ores
        List<BlockPos3> activeTargets = MinerScoringPolicy.selectActivePocketTargets(
                Arrays.asList(pocketBuried, distantCaveExposed),
                Arrays.asList(scPocket, scDistantCave), 16);
        assertEquals(Collections.singletonList(pocketBuried), activeTargets);

        // Post-break filler filter ignores tunnel waste but keeps Redstone, Glowstone, and GT crushed ores
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:cobblestone"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("tile.stonebrick"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:stone"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:dirt"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:gravel"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:netherrack"));
        assertFalse(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:redstone"), "Redstone must NEVER be ignored as 'stone'");
        assertFalse(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:glowstone_dust"));
        assertFalse(MinerScoringPolicy.isIgnoredFillerDrop("gregtech:gt.blockores"));
        assertFalse(MinerScoringPolicy.isIgnoredFillerDrop("gregtech:gt.metaitem.01"));

        // Lock-free OreSimConfig snapshot toggle verification
        OreSimConfig.disableAllVeins();
        assertFalse(OreSimConfig.isVeinEspEnabled("ore.mix.diamond"));
        OreSimConfig.setVeinEspEnabled("ore.mix.diamond", true);
        assertTrue(OreSimConfig.isVeinEspEnabled("ore.mix.diamond"));
        assertTrue(OreSimConfig.getEnabledVeinsSnapshot().contains("ore.mix.diamond"));
        OreSimConfig.disableAllVeins();
    }

    // ==================== 2. CropsNH: Clockwise Rim, Snake Steps, Proximity Tie-Break & 0.9375 Snap ====================

    @Test
    void concentricClockwiseSortInteriorToRimAndSnakeBuildEliminateCrossFarmSprints() {
        CropsFarmZone zone9 = new CropsFarmZone("z9", "9x9", 0, 0, 8, 8, 65, null);
        int perimeter = 2 * (zone9.widthX() - 1) + 2 * (zone9.lengthZ() - 1); // 32 blocks

        // 1. Collect outer rim (32 tiles) and verify clockwise perimeter walk is < 2x perimeter with ZERO >2m jumps!
        List<BlockPos3> outerRim = new ArrayList<>();
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 8; z++) {
                if (x == 0 || x == 8 || z == 0 || z == 8) {
                    outerRim.add(new BlockPos3(x, 64, z));
                }
            }
        }
        CropsFarmBuilderPlanner.sortInteriorToRim(outerRim, zone9);
        double rimWalkDist = totalPathDistance(outerRim);
        assertTrue(rimWalkDist < perimeter * 2.0D,
                "Outer rim walk distance should be ~1x perimeter (< 2x = " + (perimeter * 2) + "), got " + rimWalkDist);
        assertEquals(0, countLongSprints(outerRim, 2.5D),
                "Concentric clockwise outer rim must walk adjacent tiles with 0 cross-farm sprints!");

        // 2. Full 9x9 farm build (Dirt + Hoe + Crop Sticks + 2-parent Snake Planting) preserves interior-first
        //    anti-trample order AND eliminates the old 72 cross-farm sprints!
        CropsFarmBuilderPlanner.BlockInspector emptyStoneWorld = new CropsFarmBuilderPlanner.BlockInspector() {
            @Override public boolean isAirOrReplaceable(int x, int y, int z) { return y >= 65; }
            @Override public boolean isProtectedContainer(int x, int y, int z) { return false; }
            @Override public boolean isSolid(int x, int y, int z) { return y < 65; }
            @Override public boolean isWaterSource(int x, int y, int z) { return false; }
            @Override public boolean isDirtOrGrass(int x, int y, int z) { return y == 64 && !(x == 4 && z == 4); }
            @Override public boolean isFarmland(int x, int y, int z) { return false; }
            @Override public boolean isCropStick(int x, int y, int z) { return false; }
            @Override public boolean hasPlantedCrop(int x, int y, int z) { return false; }
            @Override public boolean matchesBlockKey(int x, int y, int z, ItemKey expectedBlock) { return false; }
        };

        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                zone9, emptyStoneWorld, Arrays.asList("wheat", "reed"));
        List<BlockPos3> hoePositions = new ArrayList<>();
        List<BlockPos3> allStepPositions = new ArrayList<>();
        for (CropsFarmBuilderPlanner.BuildStep s : steps) {
            allStepPositions.add(s.pos);
            if (s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL) {
                hoePositions.add(s.pos);
            }
        }
        assertEquals(80, hoePositions.size());
        // First hoed tile is interior (edgeDistance == 3 around center water), last hoed tile is outer rim (edgeDistance == 0)
        BlockPos3 firstHoe = hoePositions.get(0);
        BlockPos3 lastHoe = hoePositions.get(hoePositions.size() - 1);
        assertEquals(3, Math.min(Math.min(firstHoe.x, 8 - firstHoe.x), Math.min(firstHoe.z, 8 - firstHoe.z)));
        assertEquals(0, Math.min(Math.min(lastHoe.x, 8 - lastHoe.x), Math.min(lastHoe.z, 8 - lastHoe.z)));
        assertEquals(0, countLongSprints(hoePositions, 3.5D),
                "All 80 HOE_SOIL steps across 4 concentric rings must have 0 cross-farm sprints (>3.5m)");
        assertTrue(countLongSprints(allStepPositions, 4.5D) <= 4,
                "Full 9x9 farm build must have <= 4 phase-handoff transitions (>4.5m) instead of 72 sprints!");
    }

    @Test
    void cropsNhPlannerTieBreaksByPlayerFeetWithinTierAndSnapsFarmlandSeedDropY() {
        // 15/16-tall Farmland at y=64 drops Seed Bags at posY = 64.9375 -> must snap to walkable air y=65!
        assertEquals(65, CropsNhPlanner.computeSeedDropStandY(64.9375D));
        assertEquals(65, CropsNhPlanner.computeSeedDropStandY(65.0D));
        assertEquals(65, CropsNhPlanner.computeSeedDropStandY(65.125D));

        // Build 4 ready cross-slots with mature wheat/reed parents; player stands near (6, 65, 6)
        List<CropsNhPlanner.CropPlotState> plots = Arrays.asList(
                new CropsNhPlanner.CropPlotState(new BlockPos3(0, 65, 0), "wheat", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(1, 65, 1), "reed", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(1, 65, 0), null, 0, 0, 0, false, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(6, 65, 6), "wheat", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(7, 65, 7), "reed", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(7, 65, 6), null, 0, 0, 0, false, false, false)
        );
        List<String> parents = Arrays.asList("wheat", "reed");

        // Without playerFeet (null): preserves legacy first-in-list behavior -> (1, 65, 0)
        CropsNhPlanner.FarmAction legacyAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.AUTO_MUTATE, plots, "stickreed", parents, 21, 31, 0);
        assertEquals(CropsNhPlanner.ActionType.PLACE_CROSS_STICKS, legacyAct.type);
        assertEquals(new BlockPos3(1, 65, 0), legacyAct.targetPos);

        // With playerFeet at (7, 65, 5): picks nearest ready cross-slot (7, 65, 6) instead of sprinting to (1, 65, 0)!
        CropsNhPlanner.FarmAction nearAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.AUTO_MUTATE, plots, "stickreed", parents, 21, 31, 0, new BlockPos3(7, 65, 5));
        assertEquals(CropsNhPlanner.ActionType.PLACE_CROSS_STICKS, nearAct.type);
        assertEquals(new BlockPos3(7, 65, 6), nearAct.targetPos);

        // Higher-priority REMOVE_WEED at (0, 65, 1) still strictly beats closer lower-priority PLACE_CROSS_STICKS!
        List<CropsNhPlanner.CropPlotState> plotsWithDistantWeed = new ArrayList<>(plots);
        plotsWithDistantWeed.add(new CropsNhPlanner.CropPlotState(
                new BlockPos3(0, 65, 1), null, 0, 0, 0, false, false, true));
        CropsNhPlanner.FarmAction weedAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.AUTO_MUTATE, plotsWithDistantWeed, "stickreed", parents, 21, 31, 0,
                new BlockPos3(7, 65, 5));
        assertEquals(CropsNhPlanner.ActionType.REMOVE_WEED, weedAct.type);
        assertEquals(new BlockPos3(0, 65, 1), weedAct.targetPos);
    }

    // ==================== 3. BeeBreedingPlanner: Unreachable Guard, Drone Pool & Alveary Dedup ====================

    @Test
    void beePlannerRejectsUnreachablePairsFiltersLoadedPrincessPoolAndDeduplicatesAlvearies() {
        List<BeeBreedingPlanner.BeeCandidate> inv = Arrays.asList(
                new BeeBreedingPlanner.BeeCandidate(1, true, false, "Forest", "Forest", true, 2),
                new BeeBreedingPlanner.BeeCandidate(2, true, false, "Noble", "Majestic", true, 3),
                new BeeBreedingPlanner.BeeCandidate(3, false, false, "Meadows", "Forest", true, 2),
                new BeeBreedingPlanner.BeeCandidate(4, false, false, "Majestic", "Cultivated", true, 2)
        );

        // 1. Unreachable target (parentA=null, parentB=null, targetAlleles=0) MUST return null instead of breeding random bees!
        assertNull(BeeBreedingPlanner.chooseBestPair(inv, null, null, "Infinity"),
                "Unreachable bee species with 0 target alleles must return null instead of pairing random bees");

        // 2. Fractional 0..1 baseChance and 0..100 baseChance produce identical normalized path cost
        List<BeeBreedingPlanner.BeeMutationEdge> fracMuts = Arrays.asList(
                new BeeBreedingPlanner.BeeMutationEdge("Forest", "Meadows", "Common", 0.15F, Collections.emptyList()),
                new BeeBreedingPlanner.BeeMutationEdge("Forest", "Meadows", " CommonSlow", 0.02F, Collections.emptyList())
        );
        assertEquals(15, BeeBreedingPlanner.normalizeChancePercent(0.15F));
        assertEquals(15, BeeBreedingPlanner.normalizeChancePercent(15.0F));
        assertEquals(1, BeeBreedingPlanner.planBreedingPath(
                new HashSet<>(Arrays.asList("Forest", "Meadows")), "Common", fracMuts).size());

        // 3. When Forest princess (slot 1) is already in queenSlot, Noble princess (slot 2) in inventory MUST be excluded!
        BeeBreedingPlanner.BeeCandidate loadedForestP = inv.get(0);
        List<BeeBreedingPlanner.BeeCandidate> droneOnlyPool =
                BeeBreedingPlanner.buildDroneOnlyPoolForLoadedPrincess(loadedForestP, inv);
        assertEquals(3, droneOnlyPool.size(), "Pool must contain loadedPrincess + 2 drones only");
        BeeBreedingPlanner.PairChoice loadedChoice =
                BeeBreedingPlanner.chooseBestPair(droneOnlyPool, "Forest", "Meadows", "Common");
        assertNotNull(loadedChoice);
        assertEquals(1, loadedChoice.princess.slotIndex, "Must pair with the already-loaded princess in queenSlot");
        assertEquals(3, loadedChoice.drone.slotIndex);
        Set<String> owned = BeeBreedingPlanner.collectOwnedSpeciesFromPool(droneOnlyPool);
        assertTrue(owned.contains("Cultivated"), "Recessive secondarySpecies must be included in owned set");

        // 4. Two 3x3x3 Alveary multiblocks (27 + 27 = 54 TileAlveary blocks) collapse to exactly 2 exterior blocks!
        List<BlockPos3> alvearyBlocks = new ArrayList<>();
        for (int dx = 0; dx < 3; dx++) {
            for (int dy = 0; dy < 3; dy++) {
                for (int dz = 0; dz < 3; dz++) {
                    alvearyBlocks.add(new BlockPos3(10 + dx, 64 + dy, 20 + dz));
                    alvearyBlocks.add(new BlockPos3(20 + dx, 64 + dy, 20 + dz));
                }
            }
        }
        BlockPos3 feet = new BlockPos3(9, 64, 21);
        List<BlockPos3> deduped = BeeBreedingPlanner.deduplicateAlvearyClusters(alvearyBlocks, feet);
        assertEquals(2, deduped.size(), "54 blocks from two 3x3x3 Alvearies must deduplicate to 2 representatives");
        assertNotEquals(new BlockPos3(11, 65, 21), deduped.get(0), "Buried 3x3x3 center block must never be selected");
        assertNotEquals(new BlockPos3(21, 65, 21), deduped.get(1), "Buried 3x3x3 center block must never be selected");

        // Nearest ready apiary skips cooldown-locked apiary and selects the closest ready one to playerFeet
        Map<BlockPos3, Long> cooldowns = new HashMap<>();
        cooldowns.put(deduped.get(0), 5000L);
        assertEquals(deduped.get(1), BeeBreedingPlanner.selectNearestReadyApiary(deduped, cooldowns, 3000L, feet));
        assertEquals(deduped.get(0), BeeBreedingPlanner.selectNearestReadyApiary(deduped, cooldowns, 6000L, feet));
    }

    // ==================== 4. TC4 Solver: Shared-Subtree Depletion, Multi-Hex Pool & Bonus Flags ====================

    @Test
    void tc4SolverPreventsSharedSubtreeAndMultiHexDoubleSpendAndPlansBonusFlags() {
        Tc4ResearchPuzzleSolver.AspectGraph g = new Tc4ResearchPuzzleSolver.AspectGraph();
        for (String p : new String[]{"aer", "terra", "ignis", "aqua", "ordo", "perditio"}) {
            g.addAspect(p, null, null);
        }
        g.addAspect("motus", "aer", "ordo");
        g.addAspect("potentia", "ordo", "ignis");
        g.addAspect("vacuos", "aer", "perditio");
        // Compound whose left & right subtrees BOTH require "ordo" (needs 2x ordo total when motus=0 & potentia=0!)
        g.addAspect("dualordo", "motus", "potentia");

        // 1. Shared-subtree pool depletion: with only 1 "ordo", dualordo CANNOT be synthesized!
        Map<String, Integer> oneOrdoPool = new HashMap<>();
        oneOrdoPool.put("aer", 10);
        oneOrdoPool.put("ignis", 10);
        oneOrdoPool.put("ordo", 1);
        double impossibleCost = Tc4ResearchPuzzleSolver.simulateSynthesisCost("dualordo", g, oneOrdoPool);
        assertTrue(impossibleCost < 0.0D, "dualordo needing 2x ordo across subtrees must fail when ordo==1");
        assertEquals(1, oneOrdoPool.get("ordo").intValue(), "Failed synthesis simulation must leave pool intact");

        // With 2 "ordo", dualordo succeeds and atomically deducts 1 aer, 1 ignis, and 2 ordo!
        oneOrdoPool.put("ordo", 2);
        double okCost = Tc4ResearchPuzzleSolver.simulateSynthesisCost("dualordo", g, oneOrdoPool);
        assertTrue(okCost > 0.0D);
        assertEquals(0, oneOrdoPool.get("ordo").intValue());
        assertEquals(9, oneOrdoPool.get("aer").intValue());
        assertEquals(9, oneOrdoPool.get("ignis").intValue());

        // 2. Multi-hex bridge: aer@(0,0) -> (1,0) -> (2,0) -> (3,0) -> aer@(4,0) with ordo=1 and perditio=10!
        //    Path motus->ordo->motus needs 3x ordo (must be rejected mid-bridge!), routing via vacuos->perditio->vacuos!
        Map<Tc4ResearchPuzzleSolver.HexCoord, String> board = new LinkedHashMap<>();
        for (int q = 0; q <= 4; q++) {
            board.put(new Tc4ResearchPuzzleSolver.HexCoord(q, 0), null);
        }
        Tc4ResearchPuzzleSolver.HexCoord rStart = new Tc4ResearchPuzzleSolver.HexCoord(0, 0);
        Tc4ResearchPuzzleSolver.HexCoord rEnd = new Tc4ResearchPuzzleSolver.HexCoord(4, 0);
        board.put(rStart, "aer");
        board.put(rEnd, "aer");
        Set<Tc4ResearchPuzzleSolver.HexCoord> roots = new HashSet<>(Arrays.asList(rStart, rEnd));

        Map<String, Integer> scarceOrdoPool = new HashMap<>();
        scarceOrdoPool.put("aer", 10);
        scarceOrdoPool.put("ordo", 1);      // Scarce: only 1!
        scarceOrdoPool.put("perditio", 10); // Abundant!

        Tc4ResearchPuzzleSolver.SolveResult res = Tc4ResearchPuzzleSolver.solve(board, roots, g, scarceOrdoPool);
        assertTrue(res.solved, "Solver must avoid double-spending count==1 ordo mid-bridge: " + res.message);
        assertEquals(3, res.placements.size());

        // 3. Bonus-pool flag selection (ab1/ab2) for PacketAspectCombinationToServer
        Map<String, Integer> playerPool = new HashMap<>();
        playerPool.put("ignis", 2);
        playerPool.put("ordo", 1); // 1 in playerKnowledge
        Map<String, Integer> bonusPool = new HashMap<>();
        bonusPool.put("aer", 1);   // Only on table bonusAspects!
        bonusPool.put("ordo", 1);  // 1 backup on table bonusAspects!

        List<Tc4ResearchPuzzleSolver.CombineStep> combines = Arrays.asList(
                new Tc4ResearchPuzzleSolver.CombineStep("aer", "ordo", "motus"),      // aer from bonus (true), ordo from player (false)
                new Tc4ResearchPuzzleSolver.CombineStep("ordo", "ignis", "potentia"), // 2nd ordo from bonus (true), ignis from player (false)
                new Tc4ResearchPuzzleSolver.CombineStep("motus", "potentia", "dualordo") // both newly combined into playerKnowledge (false, false)
        );
        List<Tc4ResearchPuzzleSolver.CombinePacketPlan> flags =
                Tc4ResearchPuzzleSolver.planCombinePacketFlags(combines, playerPool, bonusPool);
        assertEquals(3, flags.size());
        assertTrue(flags.get(0).bonusAspect1 && !flags.get(0).bonusAspect2);
        assertTrue(flags.get(1).bonusAspect1 && !flags.get(1).bonusAspect2);
        assertFalse(flags.get(2).bonusAspect1 || flags.get(2).bonusAspect2);
    }

    // ==================== 5. MobilityMath: 0-EU Jetpack Safety, allowFlying & OpenBlocks Elevator ====================

    @Test
    void zeroEuJetpacksAndDisabledHarnessesNeverClaimFlightOrFallImmunity() {
        // Freshly crafted !hasNbt (0 EU) electric jetpacks MUST return canFly == false in Survival!
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "gravisuite:gravichestplate", false, true, false, false, false, 0, 0, 0.0D, false, false).canFly,
                "0-EU !hasNbt GraviChestPlate must not claim flight");
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "galaxyspace:item.spacesuit_jetplate", false, false, false, false, false, 0, 0, 0.0D, false, false).canFly,
                "0-EU !hasNbt Spacesuit JetPlate must not claim flight");
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "ic2:itemarmorjetpackelectric", false, false, false, false, false, 0, 0, 0.0D, false, false).canFly,
                "0-EU !hasNbt IC2 Electric Jetpack must not claim flight");
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "simplyjetpacks:jetpacks", true, false, false, false, false, 0, 0, 0.0D, false, false).canFly,
                "0-RF SimplyJetpack must not claim flight");

        // Charged electric jetpacks STILL fly properly
        assertTrue(MobilityMath.classifyFlightDescriptor(
                "ic2:itemarmorjetpackelectric", true, false, false, false, true, 0, 0, 15000.0D, false, false).canFly);
        assertTrue(MobilityMath.classifyFlightDescriptor(
                "simplyjetpacks:jetpacks", true, false, true, false, false, 0, 0, 50000.0D, false, false).canFly);

        // Thaumostatic Harness / Wings gated by live allowFlying when provided (12-arg overload)
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "thaumcraft:hoverharness", true, false, false, false, false, 0, 0, 0.0D, false, false, false).canFly,
                "Disabled/vis-empty Thaumostatic Harness (allowFlying=false) must not claim flight");
        assertTrue(MobilityMath.classifyFlightDescriptor(
                "thaumcraft:hoverharness", true, false, false, false, false, 0, 0, 0.0D, false, false, true).canFly,
                "Active Thaumostatic Harness (allowFlying=true) grants creative-like flight");
    }

    @Test
    void openBlocksElevatorEnforcesMaxFourSolidBlocksAndHeadspaceClearance() {
        Set<Integer> elevators = new HashSet<>(Arrays.asList(10, 22));
        Set<Integer> solids = new HashSet<>(Arrays.asList(14, 15, 16, 17)); // Exactly 4 intervening solid blocks

        MobilityMath.ElevatorColumnView col4Solids = new MobilityMath.ElevatorColumnView() {
            @Override public boolean isElevator(int y) { return elevators.contains(y); }
            @Override public int getMeta(int y) { return 3; }
            @Override public boolean isPassableHeadspace(int y) { return !solids.contains(y) && !elevators.contains(y); }
            @Override public boolean isSolidObstruction(int y) { return solids.contains(y); }
        };
        assertEquals(22, MobilityMath.findMatchingElevatorY(10, true, col4Solids),
                "<= 4 intervening solid blocks with clear headspace at y=23..24 must teleport to y=22");
        assertEquals(10, MobilityMath.findMatchingElevatorY(22, false, col4Solids),
                "Downward scan across the same 4 solid blocks with clear y=11..12 headspace must teleport to y=10");

        // Adding a 5th intervening solid block blocks OpenBlocks teleportation!
        solids.add(18);
        assertEquals(-1, MobilityMath.findMatchingElevatorY(10, true, col4Solids),
                "5 intervening solid blocks (> 4 limit) must reject elevator teleportation");

        // Restore <= 4 solids, but block head-height (ty + 2 = 24) above top elevator -> must reject!
        solids.remove(18);
        solids.add(24);
        assertEquals(-1, MobilityMath.findMatchingElevatorY(10, true, col4Solids),
                "Blocked headspace at ty + 2 (y=24) must reject elevator destination y=22");
    }

    // ==================== 6. BinaryHeapOpenSet: initialCapacity=1 Guard & Half-Swap Sift ====================

    @Test
    void binaryHeapOpenSetHandlesTinyInitialCapacityAndHalfSwapDecreaseKeyExactOrder() {
        Goal dummyGoal = Goals.block(new BlockPos3(0, 0, 0));
        BinaryHeapOpenSet heap = new BinaryHeapOpenSet(1); // Previously risked capacity < 2 edge failure!
        BinaryHeapOpenSet zeroCapHeap = new BinaryHeapOpenSet(0);
        assertTrue(heap.isEmpty() && zeroCapHeap.isEmpty());

        Random rng = new Random(20261204L);
        List<PathNode> nodes = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            PathNode n = new PathNode(i, 64, 0, dummyGoal);
            n.cost = 50.0D + rng.nextDouble() * 500.0D;
            n.combinedCost = n.cost;
            nodes.add(n);
            heap.insert(n);
        }
        assertEquals(200, heap.size());

        // Apply 80 random decrease-key updates exercising half-swap sift-up
        for (int k = 0; k < 80; k++) {
            PathNode n = nodes.get(rng.nextInt(nodes.size()));
            n.combinedCost -= rng.nextDouble() * 40.0D;
            heap.update(n);
            assertTrue(n.heapPosition >= 1 && n.heapPosition <= heap.size());
        }

        // Pop all 200 elements exercising half-swap sift-down and verify monotonic non-decreasing order
        double prev = Double.NEGATIVE_INFINITY;
        int popped = 0;
        while (!heap.isEmpty()) {
            PathNode min = heap.removeLowest();
            assertEquals(-1, min.heapPosition, "Popped node must reset heapPosition to -1");
            assertTrue(min.combinedCost >= prev,
                    "Heap popped out of order: " + min.combinedCost + " < " + prev);
            prev = min.combinedCost;
            popped++;
        }
        assertEquals(200, popped);
    }

    private static double totalPathDistance(List<BlockPos3> pts) {
        double sum = 0.0D;
        for (int i = 1; i < pts.size(); i++) {
            sum += Math.sqrt(pts.get(i).distSq(pts.get(i - 1)));
        }
        return sum;
    }

    private static int countLongSprints(List<BlockPos3> pts, double thresholdBlocks) {
        double threshSq = thresholdBlocks * thresholdBlocks;
        int sprints = 0;
        for (int i = 1; i < pts.size(); i++) {
            if (pts.get(i).distSq(pts.get(i - 1)) > threshSq) {
                sprints++;
            }
        }
        return sprints;
    }
}
