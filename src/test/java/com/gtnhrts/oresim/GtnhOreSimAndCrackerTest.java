package com.gtnhrts.oresim;

import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.oresim.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.oresim.math.PureFnv1a64;
import com.gtnhrts.oresim.math.PureXstr;
import com.gtnhrts.oresim.seedcracker.GtnhSeedCrackerMath;
import com.gtnhrts.oresim.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.oresim.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.oresim.seedcracker.SeedObservations.StructureType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless JUnit 5 verification of GTNH 2.9.0 OreSim PRNG/hash bit-exactness,
 * ore chunk grid math, vein simulation, and 1.7.10 + GTNH SeedCracker lifting.
 */
public class GtnhOreSimAndCrackerTest {

    @Test
    public void testPureXstrMatchesGt5uXstrSpecBitForBit() {
        // Seed 0 maps to 42 per gregtech.api.objects.XSTR bytecode
        PureXstr zero = new PureXstr(0L);
        assertEquals(42L, zero.getSeed());

        // Exact reference xorshift64 (<<21, >>>35, <<4) transitions
        long[] seeds = {0L, 1L, 42L, -1234567890123456789L, 0x5DEECE66DL, Long.MAX_VALUE, Long.MIN_VALUE};
        for (long seed : seeds) {
            PureXstr pure = new PureXstr(seed);
            long ref = (seed == 0L) ? 42L : seed;
            assertEquals(ref, pure.getSeed(), "Initial seed mismatch for " + seed);

            for (int i = 0; i < 64; i++) {
                ref ^= (ref << 21);
                ref ^= (ref >>> 35);
                ref ^= (ref << 4);
                int exp100 = ((int) ref) % 100;
                if (exp100 < 0) exp100 = -exp100;
                assertEquals(exp100, pure.nextInt(100), "nextInt(100) mismatch at step " + i);

                ref ^= (ref << 21);
                ref ^= (ref >>> 35);
                ref ^= (ref << 4);
                int exp24 = (int) (ref & ((1L << 24) - 1L));
                assertEquals(exp24, pure.next(24), "next(24) mismatch at step " + i);

                ref ^= (ref << 21);
                ref ^= (ref >>> 35);
                ref ^= (ref << 4);
                float expF = ((int) (ref & ((1L << 24) - 1L))) * (1.0F / (float) (1 << 24));
                assertEquals(expF, pure.nextFloat(), 0.0F, "nextFloat mismatch at step " + i);
                assertEquals(ref, pure.getSeed(), "seed state mismatch at step " + i);
            }
        }
    }

    @Test
    public void testPureFnv1a64MatchesGtnhLibSignedByteExtension() {
        long h = PureFnv1a64.initialState();
        assertEquals(0xcbf29ce484222325L, h);

        // Verify signed byte i2l widening: (byte)0x80 -> -128L (NOT +128L!)
        byte neg = (byte) 0x80;
        long expectedSigned = (h ^ (long) neg) * 1099511628211L;
        long wrongUnsigned = (h ^ (neg & 0xFFL)) * 1099511628211L;
        assertEquals(expectedSigned, PureFnv1a64.hashStep(h, neg));
        assertNotEquals(wrongUnsigned, PureFnv1a64.hashStep(h, neg));

        // Verify big-endian int/long stepping matches byte-by-byte signed hashStep
        long testVal = 0x80FF00AA55CC9911L;
        long manual = h;
        for (int shift = 56; shift >= 0; shift -= 8) {
            byte b = (byte) ((testVal >>> shift) & 0xFF);
            manual = (manual ^ (long) b) * 1099511628211L;
        }
        assertEquals(manual, PureFnv1a64.hashStep(h, testVal));
    }

    @Test
    public void testGtnhOreChunkGridModes() {
        // EQUAL_SPACING: floorMod(cx, 3) == 1 && floorMod(cz, 3) == 1
        assertTrue(GtnhOreSimMath.isOreChunk(1, 1, OregenMode.EQUAL_SPACING));
        assertTrue(GtnhOreSimMath.isOreChunk(4, -2, OregenMode.EQUAL_SPACING));
        assertTrue(GtnhOreSimMath.isOreChunk(-2, -5, OregenMode.EQUAL_SPACING));
        assertFalse(GtnhOreSimMath.isOreChunk(-1, -1, OregenMode.EQUAL_SPACING));
        assertFalse(GtnhOreSimMath.isOreChunk(0, 1, OregenMode.EQUAL_SPACING));

        // AXIS_SYMMETRICAL: abs(cx) % 3 == 1 && abs(cz) % 3 == 1
        assertTrue(GtnhOreSimMath.isOreChunk(1, 1, OregenMode.AXIS_SYMMETRICAL));
        assertTrue(GtnhOreSimMath.isOreChunk(-1, -1, OregenMode.AXIS_SYMMETRICAL));
        assertTrue(GtnhOreSimMath.isOreChunk(-4, 4, OregenMode.AXIS_SYMMETRICAL));
        assertFalse(GtnhOreSimMath.isOreChunk(-2, -2, OregenMode.AXIS_SYMMETRICAL));
    }

    @Test
    public void testGtnhOreVeinSeedDependsOnlyOnLower48Bits() {
        long baseSeed = 0x1234_5678_9ABC_DEF0L;
        long sameLow48DifferentUpper16 = (0xBEEFL << 48) | (baseSeed & GtnhSeedCrackerMath.MASK_48);

        long oreSeed1 = GtnhOreSimMath.computeOreVeinSeed(baseSeed, 0, 13, -11);
        long oreSeed2 = GtnhOreSimMath.computeOreVeinSeed(sameLow48DifferentUpper16, 0, 13, -11);
        assertEquals(oreSeed1, oreSeed2, "GTNH oreveinSeed must depend exclusively on lower 48 bits of worldSeed");
    }

    @Test
    public void testSimulateVeinInChunkProducesDeterministicBlocks() {
        List<VeinDef> pool = createSyntheticPool();
        int totalWeight = pool.stream().mapToInt(v -> v.weight).sum();

        long worldSeed = 20261127L;
        long oreSeed = GtnhOreSimMath.computeOreVeinSeed(worldSeed, 0, 1, 1);
        VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(oreSeed, 0, pool, totalWeight, 1, 1);
        assertNotNull(roll);

        List<PredictedOre> oresA = new ArrayList<>();
        List<PredictedOre> oresB = new ArrayList<>();
        GtnhOreSimMath.simulateVeinInChunk(roll, 1, 1, oresA);
        GtnhOreSimMath.simulateVeinInChunk(roll, 1, 1, oresB);

        assertFalse(oresA.isEmpty(), "Center ore chunk should generate predicted ore blocks");
        assertEquals(oresA.size(), oresB.size());
        for (int i = 0; i < oresA.size(); i++) {
            PredictedOre a = oresA.get(i);
            PredictedOre b = oresB.get(i);
            assertEquals(a.x, b.x);
            assertEquals(a.y, b.y);
            assertEquals(a.z, b.z);
            assertEquals(a.materialId, b.materialId);
            // GT5u chunkified bounds: chunkX*16 + 2 .. chunkX*16 + 17
            assertTrue(a.x >= 18 && a.x < 34, "X out of chunkified +2..+17 bounds: " + a.x);
            assertTrue(a.z >= 18 && a.z < 34, "Z out of chunkified +2..+17 bounds: " + a.z);
            assertTrue(a.y >= roll.veinMinY - 1 && a.y <= roll.veinMinY + 7);
        }
    }

    @Test
    public void testStructureChunkPredictionMatchesJavaRandom1710() {
        long worldSeed = -483920194832194812L;
        long s48 = worldSeed & GtnhSeedCrackerMath.MASK_48;
        int rx = -3;
        int rz = 5;
        long salt = StructureType.DESERT_PYRAMID.salt;

        // Exact vanilla 1.7.10 MapGenScatteredFeature formula
        Random r = new Random((long) rx * 341873128712L + (long) rz * 132897987541L + worldSeed + salt);
        int expectedCx = rx * 32 + r.nextInt(24);
        int expectedCz = rz * 32 + r.nextInt(24);

        int[] actual = GtnhSeedCrackerMath.predictStructureChunk(s48, rx, rz, salt, 32, 24);
        assertEquals(expectedCx, actual[0]);
        assertEquals(expectedCz, actual[1]);

        StructureObs obs = new StructureObs(StructureType.DESERT_PYRAMID, expectedCx, expectedCz);
        assertTrue(obs.isValidRegionOffset());
        assertTrue(GtnhSeedCrackerMath.matchesStructureLow20(s48 & GtnhSeedCrackerMath.MASK_20, obs));
        assertTrue(GtnhSeedCrackerMath.matchesStructureFull(s48, obs));
    }

    @Test
    public void testSeedCrackerRecoversExact48BitAnd64BitSeedWithGtnhVeins() {
        List<VeinDef> pool = createSyntheticPool();
        int totalWeight = pool.stream().mapToInt(v -> v.weight).sum();

        // Construct a test 64-bit seed whose upper-28 bits fall in a fast-verifiable test window
        // while keeping full 48-bit LCG math & full 16-bit upper lift completely authentic!
        long upper16True = 0xCAFE;
        int upper28True = 0x0002_A7B; // inside [0x0002_000 .. 0x0004_000) window
        int low20True = 0xB4C93;
        long s48True = (((long) upper28True) << 20) | (low20True & GtnhSeedCrackerMath.MASK_20);
        long seed64True = (upper16True << 48) | s48True;

        // Synthesize 4 vanilla 1.7.10 structures from seed64True
        List<StructureObs> structs = new ArrayList<>();
        int[][] regions = {{0, 0}, {1, -1}, {-2, 1}, {2, 2}};
        StructureType[] types = {
                StructureType.DESERT_PYRAMID, StructureType.VILLAGE,
                StructureType.WITCH_HUT, StructureType.JUNGLE_TEMPLE
        };
        for (int i = 0; i < regions.length; i++) {
            int[] chunk = GtnhSeedCrackerMath.predictStructureChunk(
                    s48True, regions[i][0], regions[i][1], types[i].salt, 32, 24);
            structs.add(new StructureObs(types[i], chunk[0], chunk[1]));
        }

        // Synthesize 3 GTNH ore vein observations from seed64True
        List<GtnhVeinObs> veins = new ArrayList<>();
        for (int ox = 1; ox <= 13 && veins.size() < 3; ox += 3) {
            long oreSeed = GtnhOreSimMath.computeOreVeinSeed(seed64True, 0, ox, 1);
            if (!GtnhOreSimMath.rollChancePasses(oreSeed, 80)) continue;
            VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(oreSeed, 0, pool, totalWeight, ox, 1);
            assertNotNull(roll);
            veins.add(new GtnhVeinObs(0, "Overworld", ox, 1, roll.vein.internalName,
                    roll.veinMinY, roll.veinMinY + 5, 25));
        }
        assertFalse(veins.isEmpty());

        // Verify Stage 1 lower-20-bit lift narrows 1,048,576 down sharply and includes low20True
        int[] lowCandidates = GtnhSeedCrackerMath.findValidLow20(structs);
        assertTrue(lowCandidates.length >= 1 && lowCandidates.length <= 16,
                "4 structures should prune 2^20 down to <= 16 low20 candidates, got " + lowCandidates.length);
        boolean foundLow = false;
        for (int lc : lowCandidates) {
            if (lc == low20True) foundLow = true;
        }
        assertTrue(foundLow, "Stage 1 must contain exact low20 bits");

        // Verify Stage 2 cracks exact S48 using structures + GTNH veins
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicLong checked = new AtomicLong();
        AtomicLong total = new AtomicLong();
        List<Long> cracked48 = GtnhSeedCrackerMath.crackStructureSeeds48(
                structs, veins, pool, totalWeight, 80,
                0x0002_000, 0x0004_000, 8, cancelled, checked, total);
        assertEquals(1, cracked48.size(), "Expected unique S48 match in window");
        assertEquals(s48True, cracked48.get(0).longValue(), "Cracked S48 must match true lower 48 bits");

        // Verify Stage 3 lifts S48 -> exact 64-bit worldSeed across all 65,536 upper-16 prefixes
        // (2+ XSTR steps match UndergroundOil's getRandomFluid + getRandomAmount, diffusing all 64 bits!)
        PureXstr refOilA = new PureXstr(seed64True + 8267L * 3L);
        int oilA1 = refOilA.nextInt(1000), oilA2 = refOilA.next(24);
        PureXstr refOilB = new PureXstr(seed64True + 1L + 8267L * -2L);
        int oilB1 = refOilB.nextInt(1000), oilB2 = refOilB.next(24);
        List<Long> cracked64 = GtnhSeedCrackerMath.lift48To64(cracked48.get(0), cand64 -> {
            PureXstr a = new PureXstr(cand64 + 8267L * 3L);
            if (a.nextInt(1000) != oilA1 || a.next(24) != oilA2) return false;
            PureXstr b = new PureXstr(cand64 + 1L + 8267L * -2L);
            return b.nextInt(1000) == oilB1 && b.next(24) == oilB2;
        }, cancelled, 4);

        assertEquals(1, cracked64.size(), "Expected unique 64-bit seed lift");
        assertEquals(seed64True, cracked64.get(0).longValue(), "Lifted 64-bit seed must equal true worldSeed");
    }

    @Test
    public void testTinkersConstructMultiStageAutoCraftingPlan() {
        // Headless test of the complete Tinkers' Construct auto-crafting chain:
        // Planks + Sticks + Flint -> Blank Pattern (2x2) -> Pickaxe Head / Tool Rod / Binding Patterns (Stencil Table, reusable!)
        // -> Flint Pickaxe Head + Wood Tool Rod + Wood Binding (Part Builder) -> Flint/Wood Pickaxe (Tool Station)!
        com.gtnhrts.recipe.ItemKey planks = com.gtnhrts.recipe.ItemKey.of("minecraft:planks", 0, "Oak Wood Planks");
        com.gtnhrts.recipe.ItemKey stick = com.gtnhrts.recipe.ItemKey.of("minecraft:stick", 0, "Stick");
        com.gtnhrts.recipe.ItemKey flint = com.gtnhrts.recipe.ItemKey.of("minecraft:flint", 0, "Flint");
        com.gtnhrts.recipe.ItemKey blankPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:blankPattern", 0, "Blank Pattern");
        com.gtnhrts.recipe.ItemKey headPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:woodPattern", 2, "Pickaxe Head Pattern");
        com.gtnhrts.recipe.ItemKey rodPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:woodPattern", 1, "Tool Rod Pattern");
        com.gtnhrts.recipe.ItemKey bindPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:woodPattern", 9, "Binding Pattern");
        com.gtnhrts.recipe.ItemKey flintHead = com.gtnhrts.recipe.ItemKey.of("TConstruct:pickaxeHead", 3, "Flint Pickaxe Head");
        com.gtnhrts.recipe.ItemKey woodRod = com.gtnhrts.recipe.ItemKey.of("TConstruct:toolRod", 0, "Wooden Tool Rod");
        com.gtnhrts.recipe.ItemKey woodBind = com.gtnhrts.recipe.ItemKey.of("TConstruct:binding", 0, "Wooden Binding");
        com.gtnhrts.recipe.ItemKey flintPick = com.gtnhrts.recipe.ItemKey.of("TConstruct:pickaxe#tic=3,0,0", 0, "Flint Pickaxe");

        java.util.Map<com.gtnhrts.recipe.ItemKey, List<com.gtnhrts.recipe.RecipeStep>> recipes = new java.util.HashMap<>();
        recipes.put(blankPat, java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft_blank", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(planks, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(stick, 2)),
                java.util.Collections.emptyList(), true, blankPat, 1, java.util.Collections.emptyList())));
        recipes.put(headPat, java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "st_head", com.gtnhrts.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(blankPat, 1)),
                java.util.Collections.emptyList(), false, headPat, 1, java.util.Collections.emptyList())));
        recipes.put(rodPat, java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "st_rod", com.gtnhrts.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(blankPat, 1)),
                java.util.Collections.emptyList(), false, rodPat, 1, java.util.Collections.emptyList())));
        recipes.put(bindPat, java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "st_bind", com.gtnhrts.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(blankPat, 1)),
                java.util.Collections.emptyList(), false, bindPat, 1, java.util.Collections.emptyList())));
        recipes.put(flintHead, java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "pb_head", com.gtnhrts.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                Arrays.asList(com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(headPat),
                        com.gtnhrts.recipe.IngredientSpec.consumed(flint, 2)),
                java.util.Collections.emptyList(), false, flintHead, 1, java.util.Collections.emptyList())));
        recipes.put(woodRod, java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "pb_rod", com.gtnhrts.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                Arrays.asList(com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(rodPat),
                        com.gtnhrts.recipe.IngredientSpec.consumed(planks, 1)),
                java.util.Collections.emptyList(), false, woodRod, 1, java.util.Collections.emptyList())));
        recipes.put(woodBind, java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "pb_bind", com.gtnhrts.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                Arrays.asList(com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(bindPat),
                        com.gtnhrts.recipe.IngredientSpec.consumed(planks, 1)),
                java.util.Collections.emptyList(), false, woodBind, 1, java.util.Collections.emptyList())));
        recipes.put(flintPick, java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "ts_pick", com.gtnhrts.recipe.RecipeStep.Kind.TIC_TOOL_ASSEMBLY, "tconstruct:tool_station", 0, -1, 5,
                Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(flintHead, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(woodRod, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(woodBind, 1)),
                java.util.Collections.emptyList(), false, flintPick, 1, java.util.Collections.emptyList())));

        java.util.Map<com.gtnhrts.recipe.ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(planks, 16);
        stock.put(stick, 16);
        stock.put(flint, 8);

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.ticStencilTable(new com.gtnhrts.baritone.api.BlockPos3(1, 64, 0)),
                com.gtnhrts.world.WorldStation.ticPartBuilder(new com.gtnhrts.baritone.api.BlockPos3(2, 64, 0)),
                com.gtnhrts.world.WorldStation.ticToolForge(new com.gtnhrts.baritone.api.BlockPos3(3, 64, 0)) // Tool Forge satisfies Tool Station!
        );

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                flintPick, 2, stock, stations,
                target -> recipes.getOrDefault(target, java.util.Collections.emptyList()));
        assertTrue(plan.success, "Expected Tinkers multi-stage plan to succeed: " + plan.summary);
        // Should reuse the 3 Wooden Patterns for crafting 2 Pickaxes (only 3 blank patterns needed, NOT 6!)
        int blankPatternsCrafted = 0;
        for (com.gtnhrts.recipe.ProductionPlan.PlannedStage st : plan.stages) {
            if (st.recipe.primaryOutput.equals(blankPat)) {
                blankPatternsCrafted += st.expectedOutputCount;
            }
        }
        assertEquals(3, blankPatternsCrafted, "Reusable Wooden Patterns should require only 3 Blank Patterns for 2x Pickaxe!");
    }

    @Test
    public void testTinkersSmelteryMetalCastAndMetalPickaxePlan() {
        // End-to-end planner DAG test:
        // Raw Paper + Planks + Cobblestone + Aluminum + Copper + Iron (ZERO Metal Casts!)
        // -> Blank Pattern -> Stencil -> Stone Pickaxe Head -> Smeltery Melt (Al + Cu) -> Alloy (AlBrass)
        // -> Casting Table (Pickaxe Head Cast) -> Smeltery Melt (Iron) -> Casting Table (Iron Pickaxe Head, reusing Cast!)
        // -> Tool Station -> 2x Iron/Wood Pickaxe!
        com.gtnhrts.recipe.ItemKey paper = com.gtnhrts.recipe.ItemKey.of("minecraft:paper", 0, "Paper");
        com.gtnhrts.recipe.ItemKey planks = com.gtnhrts.recipe.ItemKey.of("minecraft:planks", 0, "Oak Planks");
        com.gtnhrts.recipe.ItemKey cobble = com.gtnhrts.recipe.ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        com.gtnhrts.recipe.ItemKey alIngot = com.gtnhrts.recipe.ItemKey.of("gt:ingotAl", 0, "Aluminum Ingot");
        com.gtnhrts.recipe.ItemKey cuIngot = com.gtnhrts.recipe.ItemKey.of("gt:ingotCu", 0, "Copper Ingot");
        com.gtnhrts.recipe.ItemKey feIngot = com.gtnhrts.recipe.ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");

        com.gtnhrts.recipe.ItemKey blankPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:blankPattern", 0, "Blank Pattern");
        com.gtnhrts.recipe.ItemKey headPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:woodPattern", 2, "Pickaxe Head Pattern");
        com.gtnhrts.recipe.ItemKey rodPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:woodPattern", 1, "Tool Rod Pattern");
        com.gtnhrts.recipe.ItemKey bindPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:woodPattern", 9, "Binding Pattern");
        com.gtnhrts.recipe.ItemKey stoneHead = com.gtnhrts.recipe.ItemKey.of("TConstruct:pickaxeHead", 1, "Stone Pickaxe Head");
        com.gtnhrts.recipe.ItemKey anyHead = com.gtnhrts.recipe.ItemKey.of("TConstruct:pickaxeHead", com.gtnhrts.recipe.ItemKey.WILDCARD_META, "Any Pickaxe Head");
        com.gtnhrts.recipe.ItemKey headCast = com.gtnhrts.recipe.ItemKey.of("TConstruct:metalPattern", 2, "Pickaxe Head Cast");
        com.gtnhrts.recipe.ItemKey ironHead = com.gtnhrts.recipe.ItemKey.of("TConstruct:pickaxeHead", 2, "Iron Pickaxe Head");
        com.gtnhrts.recipe.ItemKey woodRod = com.gtnhrts.recipe.ItemKey.of("TConstruct:toolRod", 0, "Wooden Tool Rod");
        com.gtnhrts.recipe.ItemKey woodBind = com.gtnhrts.recipe.ItemKey.of("TConstruct:binding", 0, "Wooden Binding");
        com.gtnhrts.recipe.ItemKey ironPick = com.gtnhrts.recipe.ItemKey.of("TConstruct:pickaxe#tic=2,0,0", 0, "Iron Pickaxe");

        com.gtnhrts.recipe.ItemKey flAl = com.gtnhrts.recipe.ItemKey.smelteryFluid("aluminum.molten", "Molten Aluminum");
        com.gtnhrts.recipe.ItemKey flCu = com.gtnhrts.recipe.ItemKey.smelteryFluid("copper.molten", "Molten Copper");
        com.gtnhrts.recipe.ItemKey flAlBrass = com.gtnhrts.recipe.ItemKey.smelteryFluid("aluminumbrass.molten", "Molten Aluminum Brass");
        com.gtnhrts.recipe.ItemKey flIron = com.gtnhrts.recipe.ItemKey.smelteryFluid("iron.molten", "Molten Iron");

        java.util.List<com.gtnhrts.recipe.RecipeStep> allRecipes = Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep("craft_blank", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(paper, 4)),
                        java.util.Collections.emptyList(), true, blankPat, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("st_head", com.gtnhrts.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(blankPat, 1)),
                        java.util.Collections.emptyList(), false, headPat, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("st_rod", com.gtnhrts.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(blankPat, 1)),
                        java.util.Collections.emptyList(), false, rodPat, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("st_bind", com.gtnhrts.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(blankPat, 1)),
                        java.util.Collections.emptyList(), false, bindPat, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("pb_stone_head", com.gtnhrts.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(headPat),
                                com.gtnhrts.recipe.IngredientSpec.consumed(cobble, 2)),
                        java.util.Collections.emptyList(), false, stoneHead, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("pb_rod", com.gtnhrts.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(rodPat),
                                com.gtnhrts.recipe.IngredientSpec.consumed(planks, 1)),
                        java.util.Collections.emptyList(), false, woodRod, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("pb_bind", com.gtnhrts.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(bindPat),
                                com.gtnhrts.recipe.IngredientSpec.consumed(planks, 1)),
                        java.util.Collections.emptyList(), false, woodBind, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("melt_al", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(alIngot, 1)),
                        java.util.Collections.emptyList(), false, flAl, 144, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("melt_cu", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(cuIngot, 1)),
                        java.util.Collections.emptyList(), false, flCu, 144, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("alloy_albrass", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY, "tconstruct:smeltery", 0, -1, 10,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(flAl, 48),
                                com.gtnhrts.recipe.IngredientSpec.consumed(flCu, 16)),
                        java.util.Collections.emptyList(), false, flAlBrass, 64, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("cast_head_cast", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 40,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(flAlBrass, 144),
                                com.gtnhrts.recipe.IngredientSpec.consumed(anyHead, 1)),
                        java.util.Collections.emptyList(), false, headCast, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("melt_iron", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(feIngot, 1)),
                        java.util.Collections.emptyList(), false, flIron, 144, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("cast_iron_head", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 60,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(flIron, 144),
                                com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(headCast)),
                        java.util.Collections.emptyList(), false, ironHead, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("ts_iron_pick", com.gtnhrts.recipe.RecipeStep.Kind.TIC_TOOL_ASSEMBLY, "tconstruct:tool_station", 0, -1, 5,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(ironHead, 1),
                                com.gtnhrts.recipe.IngredientSpec.consumed(woodRod, 1),
                                com.gtnhrts.recipe.IngredientSpec.consumed(woodBind, 1)),
                        java.util.Collections.emptyList(), false, ironPick, 1, java.util.Collections.emptyList())
        );

        com.gtnhrts.recipe.IRecipeSource src = target -> {
            java.util.List<com.gtnhrts.recipe.RecipeStep> matches = new java.util.ArrayList<>();
            for (com.gtnhrts.recipe.RecipeStep r : allRecipes) {
                if (r.primaryOutput.matches(target)) matches.add(r);
            }
            return matches;
        };

        java.util.Map<com.gtnhrts.recipe.ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(paper, 16);
        stock.put(planks, 16);
        stock.put(cobble, 16);
        stock.put(alIngot, 4);
        stock.put(cuIngot, 4);
        stock.put(feIngot, 4);

        com.gtnhrts.baritone.api.BlockPos3 smPos = new com.gtnhrts.baritone.api.BlockPos3(0, 64, 0);
        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.ticStencilTable(new com.gtnhrts.baritone.api.BlockPos3(1, 64, 0)),
                com.gtnhrts.world.WorldStation.ticPartBuilder(new com.gtnhrts.baritone.api.BlockPos3(2, 64, 0)),
                com.gtnhrts.world.WorldStation.ticToolStation(new com.gtnhrts.baritone.api.BlockPos3(3, 64, 0)),
                com.gtnhrts.world.WorldStation.ticSmeltery(smPos),
                com.gtnhrts.world.WorldStation.ticCastingTable(
                        new com.gtnhrts.baritone.api.BlockPos3(0, 64, 2), smPos,
                        new com.gtnhrts.baritone.api.BlockPos3(0, 65, 2))
        );

        // Pass a dummy UFC key to verify ticfluid: NEVER triggers Universal Fluid Cell crafting!
        com.gtnhrts.recipe.ItemKey dummyUfc = com.gtnhrts.recipe.ItemKey.of("IC2:itemFluidCell", 0, "Universal Fluid Cell");
        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                ironPick, 2, true, stock, stations, src, java.util.Collections.emptyMap(), dummyUfc);
        assertTrue(plan.success, "Expected Metal Cast + Metal Pickaxe plan to succeed: " + plan.summary);
        assertEquals(-1, plan.fluidCellBootstrapStageIndex, "ticfluid: Smeltery stages must NOT trigger GT UFC bootstrap!");

        int castsMade = 0;
        int ironHeadsCast = 0;
        boolean hasAlloy = false;
        for (com.gtnhrts.recipe.ProductionPlan.PlannedStage st : plan.stages) {
            if (st.recipe.primaryOutput.equals(headCast)) castsMade += st.expectedOutputCount;
            if (st.recipe.primaryOutput.equals(ironHead)) ironHeadsCast += st.expectedOutputCount;
            if (st.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY) hasAlloy = true;
        }
        assertTrue(hasAlloy, "Plan should include TIC_SMELTERY_ALLOY stage for Aluminum Brass");
        assertEquals(1, castsMade, "Pickaxe Head Cast must be crafted ONCE and reused for both Iron Pickaxes!");
        assertEquals(2, ironHeadsCast, "Should cast 2x Iron Pickaxe Head using the single reusable cast");
    }

    @Test
    public void testTinkersCastingTableEnderPearlPlan() {
        // Casting Ender Pearl using Pan Cast (reusable) + 250 mB Molten Ender in Smeltery!
        com.gtnhrts.recipe.ItemKey enderDust = com.gtnhrts.recipe.ItemKey.of("gt:dustEnderPearl", 0, "Ender Pearl Dust");
        com.gtnhrts.recipe.ItemKey flEnder = com.gtnhrts.recipe.ItemKey.smelteryFluid("ender", "Liquified Ender");
        com.gtnhrts.recipe.ItemKey panCast = com.gtnhrts.recipe.ItemKey.of("TConstruct:metalPattern", 10, "Pan Cast");
        com.gtnhrts.recipe.ItemKey enderPearl = com.gtnhrts.recipe.ItemKey.of("minecraft:ender_pearl", 0, "Ender Pearl");

        java.util.List<com.gtnhrts.recipe.RecipeStep> recipes = Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep("melt_ender_dust", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(enderDust, 1)),
                        java.util.Collections.emptyList(), false, flEnder, 250, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("cast_ender_pearl", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 50,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(flEnder, 250),
                                com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(panCast)),
                        java.util.Collections.emptyList(), false, enderPearl, 1, java.util.Collections.emptyList())
        );
        com.gtnhrts.recipe.IRecipeSource src = target -> {
            java.util.List<com.gtnhrts.recipe.RecipeStep> matches = new java.util.ArrayList<>();
            for (com.gtnhrts.recipe.RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) matches.add(r);
            }
            return matches;
        };

        java.util.Map<com.gtnhrts.recipe.ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(panCast, 1);
        stock.put(enderDust, 4);

        com.gtnhrts.baritone.api.BlockPos3 smPos = new com.gtnhrts.baritone.api.BlockPos3(0, 64, 0);
        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.ticSmeltery(smPos),
                com.gtnhrts.world.WorldStation.ticCastingTable(
                        new com.gtnhrts.baritone.api.BlockPos3(0, 64, 2), smPos,
                        new com.gtnhrts.baritone.api.BlockPos3(0, 65, 2))
        );

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(enderPearl, 4, stock, stations, src);
        assertTrue(plan.success, "Expected Ender Pearl Casting Table plan to succeed: " + plan.summary);
        assertEquals(2, plan.stages.size(), "Should plan exactly 2 stages (Melt 4x Ender Dust -> Cast 4x Ender Pearl)");
        assertEquals(com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, plan.stages.get(0).recipe.kind);
        assertEquals(com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, plan.stages.get(1).recipe.kind);
        assertEquals(4, plan.stages.get(1).batches);
    }

    @Test
    public void testGtExtruderPreferredOverTinkersCastingTableWhenAvailable() {
        // When BOTH a GT Extruder AND a Tinkers' Smeltery + Casting Table are present,
        // the planner MUST prefer the faster GT Extruder over melting+casting in the Smeltery!
        com.gtnhrts.recipe.ItemKey feIngot = com.gtnhrts.recipe.ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        com.gtnhrts.recipe.ItemKey headCast = com.gtnhrts.recipe.ItemKey.of("TConstruct:metalPattern", 2, "Pickaxe Head Cast");
        com.gtnhrts.recipe.ItemKey ironHead = com.gtnhrts.recipe.ItemKey.of("TConstruct:pickaxeHead", 2, "Iron Pickaxe Head");
        com.gtnhrts.recipe.ItemKey flIron = com.gtnhrts.recipe.ItemKey.smelteryFluid("iron.molten", "Molten Iron");

        java.util.List<com.gtnhrts.recipe.RecipeStep> recipes = Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep("melt_iron", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(feIngot, 1)),
                        java.util.Collections.emptyList(), false, flIron, 144, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("cast_iron_head", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 60,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(flIron, 144),
                                com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(headCast)),
                        java.util.Collections.emptyList(), false, ironHead, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("gt_extrude_iron_head", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder", 1, -1, 20,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.consumed(feIngot, 1),
                                com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(headCast)),
                        java.util.Collections.emptyList(), false, ironHead, 1, java.util.Collections.emptyList())
        );
        com.gtnhrts.recipe.IRecipeSource src = target -> {
            java.util.List<com.gtnhrts.recipe.RecipeStep> out = new java.util.ArrayList<>();
            for (com.gtnhrts.recipe.RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) out.add(r);
            }
            return out;
        };

        java.util.Map<com.gtnhrts.recipe.ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(feIngot, 4);
        stock.put(headCast, 1);
        stock.put(flIron, 144); // Even when Molten Iron is ALREADY sitting in the Smeltery, GT Extruder wins!

        com.gtnhrts.baritone.api.BlockPos3 smPos = new com.gtnhrts.baritone.api.BlockPos3(0, 64, 0);
        List<com.gtnhrts.world.WorldStation> withExtruder = Arrays.asList(
                com.gtnhrts.world.WorldStation.ticSmeltery(smPos),
                com.gtnhrts.world.WorldStation.ticCastingTable(
                        new com.gtnhrts.baritone.api.BlockPos3(0, 64, 2), smPos,
                        new com.gtnhrts.baritone.api.BlockPos3(0, 65, 2)),
                com.gtnhrts.world.WorldStation.gtMachine(
                        new com.gtnhrts.baritone.api.BlockPos3(4, 64, 0), "gt.recipe.extruder", "LV Extruder", 1, 270, -1)
        );
        com.gtnhrts.recipe.ProductionPlan planExtruder = com.gtnhrts.recipe.ProductionPlanner.plan(ironHead, 1, stock, withExtruder, src);
        assertTrue(planExtruder.success, "Expected Extruder plan to succeed");
        assertEquals(1, planExtruder.stages.size());
        assertEquals(com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, planExtruder.stages.get(0).recipe.kind,
                "GT Extruder MUST be prioritized over Tinkers' Casting Table when present!");

        // Without Extruder, falls back seamlessly to Tinkers' Casting Table
        List<com.gtnhrts.world.WorldStation> withoutExtruder = Arrays.asList(
                com.gtnhrts.world.WorldStation.ticSmeltery(smPos),
                com.gtnhrts.world.WorldStation.ticCastingTable(
                        new com.gtnhrts.baritone.api.BlockPos3(0, 64, 2), smPos,
                        new com.gtnhrts.baritone.api.BlockPos3(0, 65, 2))
        );
        com.gtnhrts.recipe.ProductionPlan planCast = com.gtnhrts.recipe.ProductionPlanner.plan(ironHead, 1, stock, withoutExtruder, src);
        assertTrue(planCast.success, "Expected Casting Table fallback plan to succeed");
        assertEquals(com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, planCast.stages.get(0).recipe.kind);
    }

    @Test
    public void testTinkersCrossbowWithCustomBowstringMaterialMultiStagePlan() {
        // Verifies 4-part Tool Forge assembly (Crossbow) expanding custom BowstringMaterial (3x String + Bowstring Pattern)
        com.gtnhrts.recipe.ItemKey blankPat = com.gtnhrts.recipe.ItemKey.of("TConstruct:blankPattern", 0, "Blank Pattern");
        com.gtnhrts.recipe.ItemKey stringItem = com.gtnhrts.recipe.ItemKey.of("minecraft:string", 0, "String");
        com.gtnhrts.recipe.ItemKey patBowstring = com.gtnhrts.recipe.ItemKey.of("TConstruct:woodPattern", 23, "Bowstring Pattern");
        com.gtnhrts.recipe.ItemKey bowstring = com.gtnhrts.recipe.ItemKey.of("TConstruct:bowstring", 0, "String Bowstring");
        com.gtnhrts.recipe.ItemKey limb = com.gtnhrts.recipe.ItemKey.of("TConstruct:crossbowLimb", 10, "Cobalt Crossbow Limb");
        com.gtnhrts.recipe.ItemKey body = com.gtnhrts.recipe.ItemKey.of("TConstruct:crossbowBody", 9, "Paper Crossbow Body");
        com.gtnhrts.recipe.ItemKey binding = com.gtnhrts.recipe.ItemKey.of("TConstruct:toughBinding", 9, "Paper Tough Binding");
        com.gtnhrts.recipe.ItemKey crossbow = com.gtnhrts.recipe.ItemKey.of("TConstruct:Crossbow#tic=10,9,0,9", 0, "Cobalt Crossbow");

        List<com.gtnhrts.recipe.RecipeStep> recipes = Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep("tic_stencil:bowstring", com.gtnhrts.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                        Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(blankPat, 1)),
                        Collections.emptyList(), false, patBowstring, 1, Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("tic_custom_part:23:string->bowstring", com.gtnhrts.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                        Arrays.asList(com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(patBowstring),
                                com.gtnhrts.recipe.IngredientSpec.consumed(stringItem, 3)),
                        Collections.emptyList(), false, bowstring, 1, Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("tic_tool:crossbow", com.gtnhrts.recipe.RecipeStep.Kind.TIC_TOOL_ASSEMBLY, "tconstruct:tool_forge", 0, -1, 5,
                        Arrays.asList(
                                com.gtnhrts.recipe.IngredientSpec.consumed(limb, 1),
                                com.gtnhrts.recipe.IngredientSpec.consumed(body, 1),
                                com.gtnhrts.recipe.IngredientSpec.consumed(bowstring, 1),
                                com.gtnhrts.recipe.IngredientSpec.consumed(binding, 1)),
                        Collections.emptyList(), false, crossbow, 1, Collections.emptyList())
        );
        com.gtnhrts.recipe.IRecipeSource src = target -> {
            List<com.gtnhrts.recipe.RecipeStep> out = new ArrayList<>();
            for (com.gtnhrts.recipe.RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) out.add(r);
            }
            return out;
        };

        java.util.Map<com.gtnhrts.recipe.ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(blankPat, 1);
        stock.put(stringItem, 3);
        stock.put(limb, 1);
        stock.put(body, 1);
        stock.put(binding, 1);

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.ticStencilTable(new com.gtnhrts.baritone.api.BlockPos3(1, 64, 0)),
                com.gtnhrts.world.WorldStation.ticPartBuilder(new com.gtnhrts.baritone.api.BlockPos3(2, 64, 0)),
                com.gtnhrts.world.WorldStation.ticToolForge(new com.gtnhrts.baritone.api.BlockPos3(3, 64, 0))
        );

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(crossbow, 1, stock, stations, src);
        assertTrue(plan.success, "Crossbow with custom BowstringMaterial must plan cleanly: " + plan.summary);
        assertEquals(3, plan.stages.size(), "Expected Stencil -> PartBuilder(Bowstring) -> ToolForge(Crossbow)");
        assertEquals(com.gtnhrts.recipe.RecipeStep.Kind.TIC_STENCIL, plan.stages.get(0).recipe.kind);
        assertEquals(com.gtnhrts.recipe.RecipeStep.Kind.TIC_PART_BUILDER, plan.stages.get(1).recipe.kind);
        assertEquals(com.gtnhrts.recipe.RecipeStep.Kind.TIC_TOOL_ASSEMBLY, plan.stages.get(2).recipe.kind);
    }

    private static List<VeinDef> createSyntheticPool() {
        return Arrays.asList(
                new VeinDef("ore.mix.tin", "Tin Vein", 40, 120, 50, 5, 24,
                        824, "Cassiterite", 0xDCDCDC, 824, "Cassiterite", 0xDCDCDC,
                        57, "Tin", 0xCCCCCC, 805, "Asbestos", 0xE6E6E6),
                new VeinDef("ore.mix.iron", "Iron Vein", 10, 40, 120, 4, 24,
                        870, "Brown Limonite", 0xC86400, 871, "Yellow Limonite", 0xC8C800,
                        917, "Banded Iron", 0x915A5A, 872, "Malachite", 0x055F05),
                new VeinDef("ore.mix.copper", "Copper Vein", 10, 30, 80, 4, 24,
                        855, "Chalcopyrite", 0xA07828, 32, "Iron", 0xC8C8C8,
                        856, "Pyrite", 0x967828, 35, "Copper", 0xFF6400),
                new VeinDef("ore.mix.diamond", "Diamond Vein", 5, 20, 40, 6, 16,
                        865, "Graphite", 0x808080, 865, "Graphite", 0x808080,
                        500, "Diamond", 0xC8FFFF, 535, "Coal", 0x464646)
        );
    }
}
