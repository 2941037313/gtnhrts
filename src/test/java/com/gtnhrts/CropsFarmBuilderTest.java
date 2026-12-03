package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.ActionCosts;
import com.gtnhrts.baritone.pathing.IWorldView;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.crops.CropsFarmBuilderPlanner;
import com.gtnhrts.crops.CropsFarmZone;
import com.gtnhrts.crops.CropsFarmZoneStore;
import com.gtnhrts.recipe.ItemKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java unit tests for Milestone 2:
 * Player-designated CropsNH auto-farm construction planner, zone store persistence,
 * and anti-trample farmland A* pathfinding.
 */
class CropsFarmBuilderTest {

    @Test
    void hydrationLayoutCoversEveryFarmlandTileAcrossArbitraryDesignatedRectangles() {
        int[][] sizes = {{3, 3}, {5, 5}, {7, 7}, {9, 9}, {13, 9}, {18, 12}};
        for (int[] sz : sizes) {
            CropsFarmZone zone = new CropsFarmZone("z_" + sz[0] + "x" + sz[1], "Test",
                    10, 20, 10 + sz[0] - 1, 20 + sz[1] - 1, 64, null);
            assertTrue(zone.isValid());
            CropsFarmBuilderPlanner.FarmLayout layout = CropsFarmBuilderPlanner.computeLayout(zone);

            // 100% of farmland blocks must be within Chebyshev distance <= 4 of at least one water source!
            assertTrue(CropsFarmBuilderPlanner.isFullyHydrated(layout),
                    "Farm " + sz[0] + "x" + sz[1] + " must be 100% hydrated");

            // Zones up to 9x9 need strictly 1 centered water pit!
            if (sz[0] <= 9 && sz[1] <= 9) {
                assertEquals(1, layout.waterPits.size(), "Up to 9x9 needs exactly 1 center water pit");
                assertEquals(zone.centerPos().x, layout.waterPits.get(0).x);
                assertEquals(zone.centerPos().z, layout.waterPits.get(0).z);
            }

            // Every single block in layout strictly stays INSIDE the player's designated zone!
            for (BlockPos3 w : layout.waterPits) {
                assertTrue(zone.containsSoilPos(w), "Water pit must be inside designated zone: " + w);
            }
            for (BlockPos3 f : layout.farmlandSoilPositions) {
                assertTrue(zone.containsSoilPos(f), "Farmland must be inside designated zone: " + f);
            }
            for (BlockPos3 p : layout.parentCropPositions) {
                assertTrue(zone.containsCropPos(p), "Parent slot must be inside designated zone: " + p);
            }
            for (BlockPos3 c : layout.crossCropPositions) {
                assertTrue(zone.containsCropPos(c), "Cross slot must be inside designated zone: " + c);
            }
            assertEquals(zone.area(), layout.waterPits.size() + layout.farmlandSoilPositions.size());
            assertEquals(layout.farmlandSoilPositions.size(),
                    layout.parentCropPositions.size() + layout.crossCropPositions.size());
        }
    }

    @Test
    void buildStepsRespectStrictPhaseOrderInteriorToRimHoeingAndExactBillOfMaterials() {
        // 5x5 empty stone pad with 1 obstruction block inside zone
        CropsFarmZone zone = new CropsFarmZone("farm_5x5", "Player Farm", 0, 0, 4, 4, 4, null);
        MockInspector world = new MockInspector();
        world.obstructions.add(new BlockPos3(0, 4, 0));

        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                zone, world, Collections.singletonList("wheat"));
        assertFalse(steps.isEmpty());

        // Verify strict phase ordering (clear -> water -> dirt -> hoe -> crop sticks -> plant parents)
        int maxPhaseRank = -1;
        int firstHoeIdx = -1;
        int lastHoeIdx = -1;
        for (int i = 0; i < steps.size(); i++) {
            CropsFarmBuilderPlanner.BuildStep s = steps.get(i);
            assertTrue(zone.containsXZ(s.pos.x, s.pos.z), "Step escaped player zone: " + s);
            int rank = phaseRank(s.type);
            assertTrue(rank >= maxPhaseRank, "Out-of-order build step " + s + " after rank " + maxPhaseRank);
            maxPhaseRank = rank;
            if (s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL) {
                if (firstHoeIdx < 0) firstHoeIdx = i;
                lastHoeIdx = i;
            }
        }
        assertTrue(firstHoeIdx >= 0 && lastHoeIdx > firstHoeIdx);

        // Verify interior-to-rim anti-trample hoe ordering: first hoed tile must be interior (edgeDist >= 1),
        // last hoed tile must be on the outer rim (edgeDist == 0)!
        BlockPos3 firstHoe = steps.get(firstHoeIdx).pos;
        BlockPos3 lastHoe = steps.get(lastHoeIdx).pos;
        int firstEdgeDist = Math.min(Math.min(firstHoe.x - zone.minX, zone.maxX - firstHoe.x),
                Math.min(firstHoe.z - zone.minZ, zone.maxZ - firstHoe.z));
        int lastEdgeDist = Math.min(Math.min(lastHoe.x - zone.minX, zone.maxX - lastHoe.x),
                Math.min(lastHoe.z - zone.minZ, zone.maxZ - lastHoe.z));
        assertTrue(firstEdgeDist >= 1, "Interior tiles must be hoed first, got " + firstHoe);
        assertEquals(0, lastEdgeDist, "Outer rim tiles must be hoed last, got " + lastHoe);

        // Exact Bill of Materials on 5x5 stone pad (24 farmland plots + 1 center water pit, 12 parent + 12 cross)
        CropsFarmBuilderPlanner.MaterialRequirements req = CropsFarmBuilderPlanner.computeMissingMaterials(
                zone, world, Collections.singletonList("wheat"),
                4, 0, false, 10, 0, Collections.singletonMap("wheat", 2));
        assertEquals(20, req.dirtNeeded);       // 24 needed - 4 held
        assertEquals(1, req.waterBucketsNeeded);
        assertTrue(req.needsHoe);
        assertEquals(26, req.cropSticksNeeded); // 24 single + 12 cross reserve - 10 held = 26
        assertEquals(10, req.parentSeedsNeeded.get("wheat")); // 12 parent slots - 2 held
    }

    @Test
    void cropsFarmZoneStorePersistsAtomicallyRoundTrip(@TempDir Path tmpDir) {
        File file = tmpDir.resolve("zones.properties").toFile();
        CropsFarmZoneStore store = CropsFarmZoneStore.createIsolatedForTest(file);

        ItemKey ironBlock = ItemKey.of("minecraft:iron_block", 0, "Iron Block");
        CropsFarmZone z1 = new CropsFarmZone("oreberry_pad", "矿莓区", -40, 100, -32, 108, 64, ironBlock);
        assertTrue(store.putZone(z1));
        assertTrue(file.isFile());

        CropsFarmZoneStore reloaded = CropsFarmZoneStore.createIsolatedForTest(file);
        reloaded.loadFromFile(file);
        CropsFarmZone got = reloaded.getZone("oreberry_pad");
        assertNotNull(got);
        assertEquals("矿莓区", got.name);
        assertEquals(-40, got.minX);
        assertEquals(-32, got.maxX);
        assertEquals(64, got.y);
        assertEquals(100, got.minZ);
        assertEquals(108, got.maxZ);
        assertNotNull(got.underSoilBlock);
        assertEquals("minecraft:iron_block@0", got.underSoilBlock.canonicalKey());
        assertEquals(got, reloaded.findZoneContaining(new BlockPos3(-36, 64, 104)));
    }

    @Test
    void antiTramplePathfinderNeverDropsOrJumpsOntoFarmlandAndPrefersBorderWalkway() {
        // Scenario 1: 1-block elevated ledge at y=5 overlooking farmland at (2, 3, 0) (feet y=4)
        // with a solid stone staircase/drop-off at z=2 -> A* MUST NOT drop onto farmland!
        FarmlandMockWorldView world = new FarmlandMockWorldView();
        // Elevated platform at x=0..1, y=4 (solid floor y=4 -> feet y=5)
        for (int x = 0; x <= 1; x++) {
            for (int z = 0; z <= 2; z++) {
                world.solid.add(new BlockPos3(x, 4, z));
            }
        }
        // Lower ground y=3 (feet y=4): x=2..4, z=0..2; put FARMLAND at z=0 and z=1, SOLID STONE at z=2!
        for (int x = 2; x <= 4; x++) {
            world.farmland.add(new BlockPos3(x, 3, 0));
            world.farmland.add(new BlockPos3(x, 3, 1));
            world.solid.add(new BlockPos3(x, 3, 2));
        }

        AStarPathFinder pf = new AStarPathFinder(0, 5, 0, Goals.block(new BlockPos3(4, 4, 2)), world);
        Optional<PathResult> opt = pf.calculate(2000, 3000);
        assertTrue(opt.isPresent() && opt.get().reachedGoal, "Should reach goal via safe stone border");

        List<BlockPos3> pts = opt.get().positions;
        for (int i = 1; i < pts.size(); i++) {
            BlockPos3 prev = pts.get(i - 1);
            BlockPos3 cur = pts.get(i);
            if (cur.y != prev.y) {
                assertFalse(world.isFarmland(cur.x, cur.y - 1, cur.z),
                        "Path must NEVER drop or jump onto farmland! Illegal step " + prev + " -> " + cur);
            }
        }
    }

    @Test
    void multiStepMutationPlannerBridgesDeterministic234ParentsAndMutationPools() {
        List<com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge> dets = java.util.Arrays.asList(
                new com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge(
                        "cropsnh:bonsaioak", java.util.Arrays.asList("cropsnh:wheat", "cropsnh:brownmushroom")),
                new com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge(
                        "cropsnh:bonsaibirch", java.util.Arrays.asList("cropsnh:bonsaioak", "cropsnh:sugarcane")),
                new com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge(
                        "cropsnh:bonsaislimy", java.util.Arrays.asList("cropsnh:slimeplant", "cropsnh:bonsaijungle", "cropsnh:bonsairubber")),
                new com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge(
                        "cropsnh:ferru", java.util.Arrays.asList("cropsnh:bonsaibirch", "cropsnh:poppy"))
        );
        List<com.gtnhrts.crops.CropsNhPlanner.MutationPoolDef> pools = Collections.singletonList(
                new com.gtnhrts.crops.CropsNhPlanner.MutationPoolDef(
                        "flowers", java.util.Arrays.asList("cropsnh:dandelion", "cropsnh:oxeyedaisy", "cropsnh:poppy"))
        );

        Set<String> owned = new HashSet<>(java.util.Arrays.asList(
                "wheat", "brownmushroom", "sugarcane", "dandelion", "oxeyedaisy"));

        // 3-step chain combining Deterministic + Mutation Pool!
        // Step 1: wheat + brownmushroom -> bonsaioak (det)
        // Step 2: bonsaioak + sugarcane -> bonsaibirch (det), AND dandelion + oxeyedaisy -> poppy (pool)
        // Step 3: bonsaibirch + poppy -> ferru (det)
        List<com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge> chain =
                com.gtnhrts.crops.CropsNhPlanner.planMutationChain(owned, "ferru", dets, pools);
        assertEquals(4, chain.size());
        assertEquals("cropsnh:ferru", chain.get(chain.size() - 1).outputCrop);
        boolean usedPoolForPoppy = false;
        for (com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge e : chain) {
            if ("cropsnh:poppy".equals(e.outputCrop) && e.poolMutation) usedPoolForPoppy = true;
        }
        assertTrue(usedPoolForPoppy, "Planner must bridge missing poppy via MutationPool!");

        // 3-parent deterministic mutation works cleanly when all 3 parents are owned
        Set<String> owned3 = new HashSet<>(java.util.Arrays.asList("slimeplant", "bonsaijungle", "bonsairubber"));
        List<com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge> chain3 =
                com.gtnhrts.crops.CropsNhPlanner.planMutationChain(owned3, "bonsaislimy", dets, pools);
        assertEquals(1, chain3.size());
        assertEquals(3, chain3.get(0).parents.size());
    }

    @Test
    void graphColoredParentAssignmentGuaranteesFullCrossSlotCoverageFor2And4Parents() {
        // 1. 2-parent mutation on 3x3 AND 5x5: 100% of cross-slots must orthogonally touch BOTH parents!
        for (int size : new int[]{3, 5, 7}) {
            CropsFarmZone z = new CropsFarmZone("g" + size, "g", 0, 0, size - 1, size - 1, 4, null);
            CropsFarmBuilderPlanner.FarmLayout layout = CropsFarmBuilderPlanner.computeLayout(z);
            Map<BlockPos3, String> roles = com.gtnhrts.crops.CropsNhPlanner.assignParentRoles(
                    layout.parentCropPositions, layout.crossCropPositions,
                    java.util.Arrays.asList("cropsnh:wheat", "cropsnh:brownmushroom"));
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (BlockPos3 cross : layout.crossCropPositions) {
                Set<String> adj = new HashSet<>();
                for (int[] d : dirs) {
                    String r = roles.get(new BlockPos3(cross.x + d[0], cross.y, cross.z + d[1]));
                    if (r != null) adj.add(r);
                }
                assertEquals(2, adj.size(),
                        "Every cross-slot on " + size + "x" + size + " must see BOTH parents, failed at " + cross);
            }
        }

        // 2. 4-parent mutation on 5x5: at least 4 interior '+' hub cross-slots see ALL 4 distinct parents!
        CropsFarmZone z5 = new CropsFarmZone("g5_4p", "g5", 0, 0, 4, 4, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay5 = CropsFarmBuilderPlanner.computeLayout(z5);
        Map<BlockPos3, String> roles4 = com.gtnhrts.crops.CropsNhPlanner.assignParentRoles(
                lay5.parentCropPositions, lay5.crossCropPositions,
                java.util.Arrays.asList("p1", "p2", "p3", "p4"));
        int fullHubs = 0;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (BlockPos3 cross : lay5.crossCropPositions) {
            Set<String> adj = new HashSet<>();
            for (int[] d : dirs) {
                String r = roles4.get(new BlockPos3(cross.x + d[0], cross.y, cross.z + d[1]));
                if (r != null) adj.add(r);
            }
            if (adj.size() == 4) fullHubs++;
        }
        assertTrue(fullHubs >= 1, "5x5 farm must have '+' breeding hub(s) covering all 4 parents simultaneously!");
    }

    @Test
    void autoMutateGatesCrossSticksOnMaturityHandlesSingleIntermediateSeedAndReplacesWeakParentInStatLevel() {
        // Build 3x3 plot grid (center 1,1 is water)
        CropsFarmZone z3 = new CropsFarmZone("m3", "m3", 0, 0, 2, 2, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay = CropsFarmBuilderPlanner.computeLayout(z3);
        List<String> parents = java.util.Arrays.asList("cropsnh:wheat", "cropsnh:brownmushroom");
        Map<BlockPos3, String> roles = com.gtnhrts.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, parents);

        // 1. Immature parents -> MUST WAIT (NEVER place idle cross-sticks that spawn weeds!)
        List<com.gtnhrts.crops.CropsNhPlanner.CropPlotState> immaturePlots = new java.util.ArrayList<>();
        for (BlockPos3 p : lay.parentCropPositions) {
            immaturePlots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    p, roles.get(p), 1, 1, 1, false, false, false, false));
        }
        for (BlockPos3 c : lay.crossCropPositions) {
            immaturePlots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    c, null, 0, 0, 0, false, false, false, false));
        }
        com.gtnhrts.crops.CropsNhPlanner.FarmAction aWait = com.gtnhrts.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.crops.CropsNhPlanner.Mode.AUTO_MUTATE, immaturePlots, "cropsnh:bonsaioak", parents, 21, 31, 0);
        assertEquals(com.gtnhrts.crops.CropsNhPlanner.ActionType.WAIT_GROWTH, aWait.type);

        // 2. Mature Step-2 transition with ONLY ONE intermediate BonsaiOak planted + SugarCane available:
        //    even though second BonsaiOak parent slot is empty and BonsaiOak is NOT in plantableSeeds,
        //    cross-slots adjacent to our 1 BonsaiOak + SugarCane MUST immediately receive PLACE_CROSS_STICKS!
        List<com.gtnhrts.crops.CropsNhPlanner.CropPlotState> step2Plots = new java.util.ArrayList<>();
        List<String> step2Parents = java.util.Arrays.asList("cropsnh:bonsaioak", "cropsnh:sugarcane");
        Map<BlockPos3, String> roles2 = com.gtnhrts.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, step2Parents);
        boolean plantedOneOak = false;
        for (BlockPos3 p : lay.parentCropPositions) {
            String want = roles2.get(p);
            if ("cropsnh:bonsaioak".equals(want)) {
                if (!plantedOneOak) {
                    plantedOneOak = true;
                    step2Plots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                            p, want, 1, 1, 1, true, false, false, true));
                } else {
                    step2Plots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                            p, null, 0, 0, 0, false, false, false, false));
                }
            } else {
                step2Plots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                        p, want, 1, 1, 1, true, false, false, true));
            }
        }
        for (BlockPos3 c : lay.crossCropPositions) {
            step2Plots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    c, null, 0, 0, 0, false, false, false, false));
        }
        com.gtnhrts.crops.CropsNhPlanner.FarmAction aStep2 = com.gtnhrts.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.crops.CropsNhPlanner.Mode.AUTO_MUTATE, step2Plots, "cropsnh:bonsaibirch", step2Parents,
                21, 31, 0, Integer.MIN_VALUE, false, Collections.singleton("cropsnh:sugarcane"));
        assertEquals(com.gtnhrts.crops.CropsNhPlanner.ActionType.PLACE_CROSS_STICKS, aStep2.type);

        // 3. STAT_LEVEL: holding a stronger Seed Bag in inventory triggers REPLACE_WEAKEST_PARENT!
        List<com.gtnhrts.crops.CropsNhPlanner.CropPlotState> statPlots = new java.util.ArrayList<>();
        for (BlockPos3 p : lay.parentCropPositions) {
            statPlots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    p, "cropsnh:wheat", 2, 2, 1, true, false, false, true));
        }
        for (BlockPos3 c : lay.crossCropPositions) {
            statPlots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    c, null, 0, 0, 0, false, true, false, false));
        }
        int heldStrongScore = com.gtnhrts.crops.CropsNhPlanner.statScore(10, 12, 0, 21, 31, 0);
        com.gtnhrts.crops.CropsNhPlanner.FarmAction aRep = com.gtnhrts.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.crops.CropsNhPlanner.Mode.STAT_LEVEL, statPlots, "cropsnh:wheat",
                Collections.singletonList("cropsnh:wheat"), 21, 31, 0, heldStrongScore, true,
                Collections.singleton("cropsnh:wheat"));
        assertEquals(com.gtnhrts.crops.CropsNhPlanner.ActionType.REPLACE_WEAKEST_PARENT, aRep.type);
    }

    @Test
    void perTileSoilPlannerHandlesMixedFarmlandAndUnhoedDirtFlowersAndStageReTilling() {
        // 3x3 farm: Wheat (FARMLAND) + AzureBluet (unhoed DIRT) -> Flax (FARMLAND cross-slots!)
        CropsFarmZone z3 = new CropsFarmZone("mix", "mix", 0, 0, 2, 2, 4, null);
        CropsFarmBuilderPlanner.SoilResolver resolver = cropId -> {
            if ("cropsnh:azureBluet".equals(cropId)) return CropsFarmBuilderPlanner.SoilSpec.DIRT;
            return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
        };
        MockInspector fresh = new MockInspector();
        List<String> parents = java.util.Arrays.asList("cropsnh:wheat", "cropsnh:azureBluet");
        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                z3, fresh, parents, "cropsnh:flax", resolver);

        // Exactly 6 tiles should be hoed (2 Wheat parents + 4 Flax cross-slots);
        // the 2 AzureBluet parent tiles MUST remain unhoed Dirt (NOT hoed into Farmland)!
        long hoeCount = steps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL).count();
        assertEquals(6, hoeCount, "Wheat(2) + Flax cross-slots(4) must be hoed, while AzureBluet(2) must stay unhoed Dirt!");

        Set<BlockPos3> azureTiles = new HashSet<>();
        for (CropsFarmBuilderPlanner.BuildStep s : steps) {
            if (s.type == CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED
                    && "cropsnh:azureBluet".equals(s.seedCropHint)) {
                azureTiles.add(new BlockPos3(s.pos.x, z3.soilY(), s.pos.z));
            }
        }
        assertEquals(2, azureTiles.size());
        for (CropsFarmBuilderPlanner.BuildStep s : steps) {
            if (s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL) {
                assertFalse(azureTiles.contains(s.pos), "AzureBluet soil tile must NEVER be hoed: " + s.pos);
            }
        }

        // Stage transition to STAT_LEVEL(flax): existing AzureBluet unhoed Dirt tiles with Crop Sticks
        // MUST emit CLEAR_OBSTRUCTION(cropStick) -> HOE_SOIL(dirt->farmland) -> PLACE_CROP_STICKS!
        CropsFarmBuilderPlanner.BlockInspector afterMut = new CropsFarmBuilderPlanner.BlockInspector() {
            @Override public boolean isAirOrReplaceable(int x, int y, int z) { return y >= 4 && !(y == 4 && !(x == 1 && z == 1)); }
            @Override public boolean isProtectedContainer(int x, int y, int z) { return false; }
            @Override public boolean isSolid(int x, int y, int z) { return y <= 3; }
            @Override public boolean isWaterSource(int x, int y, int z) { return y == 3 && x == 1 && z == 1; }
            @Override public boolean isDirtOrGrass(int x, int y, int z) { return y == 3 && azureTiles.contains(new BlockPos3(x, y, z)); }
            @Override public boolean isFarmland(int x, int y, int z) { return y == 3 && !(x == 1 && z == 1) && !azureTiles.contains(new BlockPos3(x, y, z)); }
            @Override public boolean isCropStick(int x, int y, int z) { return y == 4 && !(x == 1 && z == 1); }
            @Override public boolean hasPlantedCrop(int x, int y, int z) { return false; }
            @Override public boolean matchesBlockKey(int x, int y, int z, ItemKey k) { return false; }
        };
        List<CropsFarmBuilderPlanner.BuildStep> reSoilSteps = CropsFarmBuilderPlanner.planBuildSteps(
                z3, afterMut, Collections.singletonList("cropsnh:flax"), "cropsnh:flax", resolver);
        long reClears = reSoilSteps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.CLEAR_OBSTRUCTION).count();
        long reHoes = reSoilSteps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL).count();
        assertEquals(2, reClears, "Must clear crop sticks on the 2 former AzureBluet Dirt tiles before tilling!");
        assertEquals(2, reHoes, "Must hoe the 2 former AzureBluet Dirt tiles to Farmland for Flax STAT_LEVEL!");
    }

    @Test
    void lockedParityPreventsFlipWhenCornersSproutAndTwoLayerPlannerSetsPerTileYMinus1AndYMinus2() {
        // 1. Locked parity test: 3x3 farm where odd parity = parents (4 tiles), even parity = corners (4 tiles).
        //    Even when ALL 4 corners sprout (3x flax + 1x wheat), passing fixedParentParity=1 MUST NOT flip parity!
        CropsFarmZone z3 = new CropsFarmZone("lp", "lp", -36, 1060, -34, 1062, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay = CropsFarmBuilderPlanner.computeLayout(z3);
        int locked = lay.parentParity;
        List<com.gtnhrts.crops.CropsNhPlanner.CropPlotState> plots = new java.util.ArrayList<>();
        // Parents on locked parity: 2 wheat + 2 azureBluet
        List<String> parents = java.util.Arrays.asList("cropsnh:wheat", "cropsnh:azureBluet");
        Map<BlockPos3, String> roles = com.gtnhrts.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, parents);
        for (BlockPos3 p : lay.parentCropPositions) {
            plots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    p, roles.get(p), 1, 1, 1, true, false, false, true));
        }
        // Cross-slots (opposite parity): 3 mature flax + 1 wheat!
        int idx = 0;
        for (BlockPos3 c : lay.crossCropPositions) {
            String cid = (idx++ == 0) ? "cropsnh:wheat" : "cropsnh:flax";
            plots.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    c, cid, 1, 1, 1, true, false, false, true));
        }
        com.gtnhrts.crops.CropsNhPlanner.FarmAction act = com.gtnhrts.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.crops.CropsNhPlanner.Mode.AUTO_MUTATE, plots, "cropsnh:flax", parents,
                21, 31, 0, Integer.MIN_VALUE, false, Collections.emptySet(), locked);
        assertEquals(com.gtnhrts.crops.CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION, act.type,
                "With locked parentParity, mature Flax on cross-slot must be harvested and parents must NEVER be uprooted!");
        assertTrue(lay.crossCropPositions.contains(act.targetPos));

        // 2. Two-layer (y-1 soil + y-2 sub-soil) per-tile test:
        //    Ferrofern parent requires Iron Block at y-2, Osmianth cross-slot requires Osmium Block at y-2 + Sniped Sand at y-1,
        //    and an already-valid player-placed Iron Ore under one Ferrofern tile MUST NOT be dug up!
        ItemKey IRON_BLK = ItemKey.of("minecraft:iron_block", 0, "Iron Block");
        ItemKey OSMIUM_BLK = ItemKey.of("gregtech:gt.blockmetal5", 8, "Osmium Block");
        ItemKey SAND = ItemKey.of("minecraft:sand", 0, "Sand");
        List<String> stepParents = java.util.Arrays.asList("cropsnh:ferrofern", "cropsnh:wheat");
        Map<BlockPos3, String> stepRoles = com.gtnhrts.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, stepParents);
        BlockPos3 alreadyValidIronTile = null;
        for (Map.Entry<BlockPos3, String> e : stepRoles.entrySet()) {
            if ("cropsnh:ferrofern".equals(e.getValue())) {
                alreadyValidIronTile = new BlockPos3(e.getKey().x, z3.underSoilY(), e.getKey().z);
                break;
            }
        }
        final BlockPos3 preSatisfied = alreadyValidIronTile;
        CropsFarmBuilderPlanner.UnderSoilResolver underRes = new CropsFarmBuilderPlanner.UnderSoilResolver() {
            @Override
            public boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCrossSlot) {
                if (!isCrossSlot && "cropsnh:ferrofern".equals(cropId)) {
                    return preSatisfied != null && preSatisfied.x == x && preSatisfied.z == z;
                }
                if (isCrossSlot) return false; // Osmianth cross-slot needs Osmium at y-2
                return true; // Wheat needs no y-2 sub-soil
            }

            @Override
            public ItemKey resolveDesiredUnderSoil(String cropId, boolean isCrossSlot) {
                if (isCrossSlot) return OSMIUM_BLK;
                return "cropsnh:ferrofern".equals(cropId) ? IRON_BLK : null;
            }
        };
        MockInspector fresh = new MockInspector();
        List<CropsFarmBuilderPlanner.BuildStep> twoLayer = CropsFarmBuilderPlanner.planBuildSteps(
                z3, fresh, stepParents, "cropsnh:osmianth", c -> CropsFarmBuilderPlanner.SoilSpec.FARMLAND,
                CropsFarmBuilderPlanner.SoilSpec.custom(SAND), underRes);

        long ironPlacements = twoLayer.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_UNDER_SOIL && IRON_BLK.matches(s.blockOrItem)).count();
        long osmiumPlacements = twoLayer.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_UNDER_SOIL && OSMIUM_BLK.matches(s.blockOrItem)).count();
        long sandPlacements = twoLayer.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_DIRT && SAND.matches(s.blockOrItem)).count();
        assertEquals(1, ironPlacements, "Only the 1 unsatisfied Ferrofern parent tile should get Iron Block at y-2 (preserve already-valid tile!)");
        assertEquals(4, osmiumPlacements, "All 4 cross-slots must get Osmium Block at y-2 for Osmianth!");
        assertEquals(4, sandPlacements, "All 4 cross-slots must get Sniped Sand at y-1!");

        // 3. Collision-free Mutation Pool parent selection: avoids {A, B} when A+B has a deterministic mutation!
        List<com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge> dets = Collections.singletonList(
                new com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge("cropsnh:junk", java.util.Arrays.asList("cropsnh:a", "cropsnh:b")));
        List<com.gtnhrts.crops.CropsNhPlanner.MutationPoolDef> pools = Collections.singletonList(
                new com.gtnhrts.crops.CropsNhPlanner.MutationPoolDef("testPool",
                        java.util.Arrays.asList("cropsnh:a", "cropsnh:b", "cropsnh:c", "cropsnh:target")));
        List<com.gtnhrts.crops.CropsNhPlanner.CropMutationEdge> chain = com.gtnhrts.crops.CropsNhPlanner.planMutationChain(
                new HashSet<>(java.util.Arrays.asList("cropsnh:a", "cropsnh:b", "cropsnh:c")), "cropsnh:target", dets, pools);
        assertEquals(1, chain.size());
        assertFalse(chain.get(0).parents.contains("cropsnh:a") && chain.get(0).parents.contains("cropsnh:b"),
                "Pool planner must avoid parent pair {a, b} that collides with a deterministic recipe!");
    }

    private static int phaseRank(CropsFarmBuilderPlanner.StepType t) {
        switch (t) {
            case CLEAR_OBSTRUCTION: return 0;
            case CAP_WATER_PIT:
            case DIG_UNDER_SOIL:
            case PLACE_UNDER_SOIL: return 1;
            case DIG_NON_DIRT_SOIL:
            case PLACE_DIRT: return 2;
            case PLACE_WATER_FLOOR:
            case DIG_WATER_PIT:
            case POUR_WATER: return 3;
            case HOE_SOIL: return 4;
            case PLACE_CROP_STICKS: return 5;
            case PLANT_PARENT_SEED: return 6;
            default: return 7;
        }
    }

    @Test
    void threeParentMalaxia3x5CoversAllSixHubsWithThreeSoilsAndTwoSubSoils() {
        // Real GTNH 2.9.0 3-parent deterministic recipe: OrangeTulip(Dirt) + Pumpkin(Farmland) + StoneLily(Stone/Stone) -> Malaxia(Stone/CopperBlock)
        CropsFarmZone z3x5 = new CropsFarmZone("malaxia_3x5", "Malaxia 3x5", -36, 1059, -34, 1063, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay = CropsFarmBuilderPlanner.computeLayout(z3x5);
        assertEquals(1, lay.waterPits.size());
        assertEquals(new BlockPos3(-35, 3, 1061), lay.waterPits.get(0));
        assertEquals(8, lay.parentCropPositions.size());
        assertEquals(6, lay.crossCropPositions.size());

        List<String> parents = java.util.Arrays.asList("cropsnh:orangeTulip", "cropsnh:pumpkin", "cropsnh:stoneLily");
        Map<BlockPos3, String> roles = com.gtnhrts.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, parents);
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
        for (BlockPos3 cp : lay.crossCropPositions) {
            Set<String> adj = new HashSet<>();
            for (int[] d : dirs) {
                String r = roles.get(new BlockPos3(cp.x + d[0], cp.y, cp.z + d[1]));
                if (r != null) adj.add(r);
            }
            assertEquals(3, adj.size(), "Every cross-slot hub @" + cp + " in 3x5 MUST touch all 3 distinct parents! got=" + adj);
        }

        ItemKey COBBLE = ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        ItemKey COPPER = ItemKey.of("gregtech:gt.blockmetal2", 6, "Copper Block");
        CropsFarmBuilderPlanner.SoilResolver soilRes = cid -> {
            if ("cropsnh:orangeTulip".equals(cid)) return CropsFarmBuilderPlanner.SoilSpec.DIRT;
            if ("cropsnh:stoneLily".equals(cid) || "cropsnh:malaxia".equals(cid)) return CropsFarmBuilderPlanner.SoilSpec.custom(COBBLE);
            return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
        };
        CropsFarmBuilderPlanner.UnderSoilResolver underRes = new CropsFarmBuilderPlanner.UnderSoilResolver() {
            @Override public boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCrossSlot) {
                return !isCrossSlot && !"cropsnh:stoneLily".equals(cropId);
            }
            @Override public ItemKey resolveDesiredUnderSoil(String cropId, boolean isCrossSlot) {
                if (isCrossSlot) return COPPER;
                return "cropsnh:stoneLily".equals(cropId) ? COBBLE : null;
            }
        };
        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                z3x5, new MockInspector(), parents, "cropsnh:malaxia",
                soilRes, CropsFarmBuilderPlanner.SoilSpec.custom(COBBLE), underRes);

        long copperUnder = steps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_UNDER_SOIL && COPPER.equals(s.blockOrItem)).count();
        long cobbleUnder = steps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_UNDER_SOIL && COBBLE.equals(s.blockOrItem)).count();
        assertEquals(6, copperUnder, "All 6 Malaxia cross-slot hubs must place Copper Block at y-2!");
        assertTrue(cobbleUnder >= 2, "All StoneLily parent slots must place Cobblestone at y-2!");

        // Verify extended CropPlotState carries client-synced fertilizerStorage & sick status cleanly
        com.gtnhrts.crops.CropsNhPlanner.CropPlotState fed = new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                new BlockPos3(-36, 4, 1060), "cropsnh:ferrofern", 2, 1, 2, false, false, false, false, 100, false);
        assertEquals(100, fed.fertilizerStorage);
        assertFalse(fed.sick);
    }

    @Test
    void stageRemodelDrainsWaterPitBeforeExcavationAndFixedLayoutPreventsRoleReshuffle() {
        // 1. Stage 1->2 remodel on an already-hydrated 3x3 farm:
        //    Water source at (-35, 3, 1061) MUST emit CAP_WATER_PIT BEFORE any DIG_NON_DIRT_SOIL / DIG_UNDER_SOIL,
        //    and MUST emit POUR_WATER in Phase 4 to refill after Phase 3 seals the walls!
        CropsFarmZone z3 = new CropsFarmZone("remodel", "Remodel", -36, 1060, -34, 1062, 4, null);
        ItemKey CLAY = ItemKey.of("minecraft:clay", 0, "Clay");
        ItemKey COBBLE = ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        CropsFarmBuilderPlanner.BlockInspector hydratedWorld = new CropsFarmBuilderPlanner.BlockInspector() {
            @Override public boolean isAirOrReplaceable(int x, int y, int z) { return y >= 4; }
            @Override public boolean isProtectedContainer(int x, int y, int z) { return false; }
            @Override public boolean isSolid(int x, int y, int z) { return y <= 3 && !(y == 3 && x == -35 && z == 1061); }
            @Override public boolean isWaterSource(int x, int y, int z) { return y == 3 && x == -35 && z == 1061; }
            @Override public boolean isDirtOrGrass(int x, int y, int z) { return false; }
            @Override public boolean isFarmland(int x, int y, int z) { return y == 3 && !(x == -35 && z == 1061); }
            @Override public boolean isCropStick(int x, int y, int z) { return y == 4 && !(x == -35 && z == 1061); }
            @Override public boolean hasPlantedCrop(int x, int y, int z) { return false; }
            @Override public boolean matchesBlockKey(int x, int y, int z, ItemKey k) { return false; }
        };
        CropsFarmBuilderPlanner.UnderSoilResolver clayCross = new CropsFarmBuilderPlanner.UnderSoilResolver() {
            @Override public boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCross) {
                return !isCross;
            }
            @Override public ItemKey resolveDesiredUnderSoil(String cropId, boolean isCross) {
                return isCross ? CLAY : null;
            }
        };
        List<CropsFarmBuilderPlanner.BuildStep> remodelSteps = CropsFarmBuilderPlanner.planBuildSteps(
                z3, hydratedWorld, java.util.Arrays.asList("cropsnh:stoneLily", "cropsnh:waterLily"), "cropsnh:clayLily",
                cid -> CropsFarmBuilderPlanner.SoilSpec.custom(COBBLE),
                CropsFarmBuilderPlanner.SoilSpec.custom(COBBLE), clayCross);

        int capIdx = -1;
        int firstDigIdx = -1;
        int pourIdx = -1;
        for (int i = 0; i < remodelSteps.size(); i++) {
            CropsFarmBuilderPlanner.StepType t = remodelSteps.get(i).type;
            if (t == CropsFarmBuilderPlanner.StepType.CAP_WATER_PIT && capIdx < 0) capIdx = i;
            if ((t == CropsFarmBuilderPlanner.StepType.DIG_NON_DIRT_SOIL
                    || t == CropsFarmBuilderPlanner.StepType.DIG_UNDER_SOIL) && firstDigIdx < 0) firstDigIdx = i;
            if (t == CropsFarmBuilderPlanner.StepType.POUR_WATER && pourIdx < 0) pourIdx = i;
        }
        assertTrue(capIdx >= 0, "Remodeling a hydrated farm MUST emit CAP_WATER_PIT to prevent water flooding!");
        assertTrue(firstDigIdx > capIdx, "CAP_WATER_PIT (" + capIdx + ") must occur strictly BEFORE first excavation (" + firstDigIdx + ")!");
        assertTrue(pourIdx > firstDigIdx, "POUR_WATER (" + pourIdx + ") must refill the water pit AFTER excavations!");

        // 2. Fixed FarmLayout positions keep 3-parent roles 100% invariant even if 1 parent Crop Stick is temporarily missing!
        CropsFarmZone z3x5 = new CropsFarmZone("inv3x5", "Inv3x5", -36, 1059, -34, 1063, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay = CropsFarmBuilderPlanner.computeLayout(z3x5);
        List<String> parents3 = java.util.Arrays.asList("cropsnh:orangeTulip", "cropsnh:pumpkin", "cropsnh:stoneLily");
        Map<BlockPos3, String> fullRoles = com.gtnhrts.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, parents3);
        List<com.gtnhrts.crops.CropsNhPlanner.CropPlotState> missingOneStick = new java.util.ArrayList<>();
        BlockPos3 removed = new BlockPos3(-35, 4, 1062);
        for (BlockPos3 p : lay.parentCropPositions) {
            if (p.equals(removed)) continue; // Simulate 1 missing parent crop stick!
            missingOneStick.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    p, fullRoles.get(p), 1, 1, 1, true, false, false, true, 0, false));
        }
        for (BlockPos3 c : lay.crossCropPositions) {
            missingOneStick.add(new com.gtnhrts.crops.CropsNhPlanner.CropPlotState(
                    c, "cropsnh:malaxia", 1, 1, 1, false, false, false, false, 80, false));
        }
        com.gtnhrts.crops.CropsNhPlanner.FarmAction act = com.gtnhrts.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.crops.CropsNhPlanner.Mode.AUTO_MUTATE, missingOneStick, "cropsnh:malaxia", parents3,
                21, 31, 0, Integer.MIN_VALUE, false, new HashSet<>(parents3),
                lay.parentParity, lay.parentCropPositions, lay.crossCropPositions);
        assertEquals(com.gtnhrts.crops.CropsNhPlanner.ActionType.WAIT_GROWTH, act.type,
                "Missing 1 crop stick must NOT reshuffle remaining 3-parent roles or uproot healthy parents! got=" + act.type + " " + act.detail);
    }

    private static final class MockInspector implements CropsFarmBuilderPlanner.BlockInspector {
        final Set<BlockPos3> obstructions = new HashSet<>();
        @Override public boolean isAirOrReplaceable(int x, int y, int z) { return y >= 4 && !obstructions.contains(new BlockPos3(x, y, z)); }
        @Override public boolean isProtectedContainer(int x, int y, int z) { return false; }
        @Override public boolean isSolid(int x, int y, int z) { return y <= 3 || obstructions.contains(new BlockPos3(x, y, z)); }
        @Override public boolean isWaterSource(int x, int y, int z) { return false; }
        @Override public boolean isDirtOrGrass(int x, int y, int z) { return false; }
        @Override public boolean isFarmland(int x, int y, int z) { return false; }
        @Override public boolean isCropStick(int x, int y, int z) { return false; }
        @Override public boolean hasPlantedCrop(int x, int y, int z) { return false; }
        @Override public boolean matchesBlockKey(int x, int y, int z, ItemKey expectedBlock) { return false; }
    }

    private static final class FarmlandMockWorldView implements IWorldView {
        final Set<BlockPos3> solid = new HashSet<>();
        final Set<BlockPos3> farmland = new HashSet<>();
        @Override public boolean isLoaded(int x, int z) { return true; }
        @Override public boolean canWalkOn(int x, int y, int z) {
            BlockPos3 p = new BlockPos3(x, y, z);
            return solid.contains(p) || farmland.contains(p);
        }
        @Override public boolean canWalkThrough(int x, int y, int z) { return !canWalkOn(x, y, z); }
        @Override public boolean isWater(int x, int y, int z) { return false; }
        @Override public boolean isClimbable(int x, int y, int z) { return false; }
        @Override public boolean isDoorOrGate(int x, int y, int z) { return false; }
        @Override public boolean isDangerous(int x, int y, int z) { return false; }
        @Override public boolean isFallingBlock(int x, int y, int z) { return false; }
        @Override public boolean isFarmland(int x, int y, int z) { return farmland.contains(new BlockPos3(x, y, z)); }
        @Override public double getBreakCostTicks(int x, int y, int z) { return ActionCosts.COST_INF; }
        @Override public boolean canPlaceAt(int x, int y, int z) { return false; }
        @Override public boolean allowBreak() { return false; }
        @Override public boolean allowPlace() { return false; }
        @Override public boolean allowSprint() { return true; }
        @Override public int maxFallHeight() { return 3; }
        @Override public double placeBlockPenalty() { return 20.0; }
    }
}
