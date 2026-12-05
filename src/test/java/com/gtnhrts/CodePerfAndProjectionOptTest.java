package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.GtnhToolMatchLogic;
import com.gtnhrts.execution.actions.BlockPlaceAction;
import com.gtnhrts.execution.actions.MineBlockAction;
import com.gtnhrts.projection.DemolitionManager;
import com.gtnhrts.projection.MultiblockStructureExtractor;
import com.gtnhrts.projection.ProjectionMath;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.world.GtMachineInspector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless JUnit 5 verification suite for hot-path zero-allocation item/ingredient matching,
 * sentinel-backed reflection handle caching, tick-1 zero-pathfind multi-block placement &amp; demolition,
 * and per-frame zero-allocation 3D projection rendering.
 *
 * <p>Strictly zero {@code net.minecraft.*} or {@code org.lwjgl.*} imports or runtime classloading.</p>
 */
class CodePerfAndProjectionOptTest {

    // =========================================================================
    //  1. Zero-Allocation Hot-Path Caching (ItemKey, IngredientSpec, MatchLogic)
    // =========================================================================

    @Test
    void itemKeyPrecomputesHashCanonicalKeyAndFluidMetadataWithFastFailEquals() {
        Set<String> mutableTags = new LinkedHashSet<>(Arrays.asList("plateBronze", "plateAnyBronze"));
        ItemKey solidA = new ItemKey("gregtech:gt.metaitem.01", 17300, "Bronze Plate", mutableTags);
        ItemKey solidB = ItemKey.of("gregtech:gt.metaitem.01", 17300, "青铜板");
        ItemKey solidDiffMeta = ItemKey.of("gregtech:gt.metaitem.01", 11035, "Copper Ingot");
        ItemKey wildcardGt = ItemKey.of("gregtech:gt.metaitem.01", ItemKey.WILDCARD_META, "Any GT MetaItem");

        // Mutating caller's input set must never mutate ItemKey.oreTags
        mutableTags.add("ingotIron");
        assertFalse(solidA.hasOreTag("ingotIron"));
        assertTrue(solidA.hasOreTag("plateBronze"));

        // Precomputed canonicalKey returns the exact same cached String instance across repeated calls
        assertEquals("gregtech:gt.metaitem.01@17300", solidA.canonicalKey());
        assertSame(solidA.canonicalKey(), solidA.canonicalKey());

        // Precomputed hashCode & equals ignore displayName/oreTags and fast-fail on mismatched hash
        assertEquals(solidA.hashCode(), solidB.hashCode());
        assertEquals(solidA, solidB);
        assertNotEquals(solidA, solidDiffMeta);
        assertFalse(solidA.isFluid());
        assertFalse(solidA.isSmelteryFluid());
        assertNull(solidA.getFluidName());
        assertNull(solidA.getSmelteryFluidName());

        // Wildcard & exact matching
        assertTrue(solidA.matches(solidB));
        assertTrue(solidA.matches(wildcardGt));
        assertTrue(wildcardGt.matches(solidA));
        assertFalse(solidA.matches(solidDiffMeta));

        // Fluid & Smeltery fluid precomputed kind flags and substring caching
        ItemKey steam = ItemKey.fluid("Steam", "Steam");
        assertTrue(steam.isFluid());
        assertFalse(steam.isSmelteryFluid());
        assertEquals("steam", steam.getFluidName());
        assertSame(steam.getFluidName(), steam.getFluidName());
        assertNull(steam.getSmelteryFluidName());
        assertEquals("fluid:steam@0", steam.canonicalKey());

        ItemKey moltenBronze = ItemKey.smelteryFluid("Bronze.Molten", "Molten Bronze");
        assertFalse(moltenBronze.isFluid());
        assertTrue(moltenBronze.isSmelteryFluid());
        assertEquals("bronze.molten", moltenBronze.getSmelteryFluidName());
        assertSame(moltenBronze.getSmelteryFluidName(), moltenBronze.getSmelteryFluidName());
        assertNull(moltenBronze.getFluidName());
        assertEquals("ticfluid:bronze.molten@0", moltenBronze.canonicalKey());
    }

    @Test
    void ingredientSpecIndexes512AlternativesInO1WithExactAndWildcardParity() {
        ItemKey singleKey = ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        IngredientSpec smallSpec = IngredientSpec.consumed(singleKey, 4);
        assertFalse(smallSpec.isIndexedLookup(), "Specs with < 4 alternatives should avoid HashSet overhead");
        assertTrue(smallSpec.accepts(singleKey));
        assertFalse(smallSpec.accepts(ItemKey.of("minecraft:stone", 0)));

        // Build a 512-alternative OreDictionary/Chisel/GT ingredient including a wildcard log entry
        List<ItemKey> alts = new ArrayList<>(512);
        for (int i = 0; i < 510; i++) {
            alts.add(ItemKey.of("chisel:marble_pillar", i, "Marble Variant #" + i));
        }
        alts.add(ItemKey.of("minecraft:log", ItemKey.WILDCARD_META, "Any Oak/Birch Log"));
        alts.add(ItemKey.fluid("water", "Water"));

        IngredientSpec largeSpec = IngredientSpec.consumedAny(alts, 2, "512-Way Building Block");
        assertTrue(largeSpec.isIndexedLookup(), "Specs with >= 4 alternatives must build O(1) lookup index");

        // Every exact alternative matches in O(1)
        for (int i = 0; i < 510; i++) {
            assertTrue(largeSpec.accepts(ItemKey.of("chisel:marble_pillar", i)),
                    "Must accept indexed alternative at meta=" + i);
        }
        // Unlisted metadata on same registryId must be rejected
        assertFalse(largeSpec.accepts(ItemKey.of("chisel:marble_pillar", 999)));
        // Wildcard candidate against concrete alternative registryId must be accepted (matches ItemKey.matches)
        assertTrue(largeSpec.accepts(ItemKey.of("chisel:marble_pillar", ItemKey.WILDCARD_META)));
        // Concrete sub-meta candidate against wildcard alternative must be accepted
        assertTrue(largeSpec.accepts(ItemKey.of("minecraft:log", 2)));
        // Fluid & completely unrelated registryIds
        assertTrue(largeSpec.accepts(ItemKey.fluid("water")));
        assertFalse(largeSpec.accepts(ItemKey.fluid("lava")));
        assertFalse(largeSpec.accepts(ItemKey.of("gregtech:gt.metaitem.01", 17300)));
        assertFalse(largeSpec.accepts(null));
    }

    @Test
    void matchLogicZeroAllocationSolidFastPathMatchesFullItemKeySemantics() {
        // Already-normalized fluid names avoid reallocation
        String cleanFluid = "molten.steel";
        assertSame(cleanFluid, ItemKeyAdapter.MatchLogic.normalizeFluidName(cleanFluid));
        assertEquals("molten.steel", ItemKeyAdapter.MatchLogic.normalizeFluidName("fluid:Molten.Steel "));
        assertEquals("iron.molten", ItemKeyAdapter.MatchLogic.normalizeFluidName("ticfluid:Iron.Molten"));

        // Base registry prefix boundary check (must not confuse "ic2:item" with "ic2:itemCell")
        assertTrue(ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("IC2:itemFluidCell", "IC2:itemFluidCell"));
        assertTrue(ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("IC2:itemFluidCell", "IC2:itemFluidCell#fluid=water"));
        assertFalse(ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("IC2:itemFluid", "IC2:itemFluidCell"));
        assertFalse(ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("minecraft:stone", "minecraft:cobblestone"));

        // Exact solid, wildcard target, wildcard candidate, filled vs empty cells, and Tinkers' #tic= signatures
        ItemKey bronzePlate = ItemKey.of("gregtech:gt.metaitem.01", 17300, "Bronze Plate");
        ItemKey anyGtMeta = ItemKey.of("gregtech:gt.metaitem.01", ItemKey.WILDCARD_META, "Any");
        ItemKey emptyUfc = ItemKey.of("IC2:itemFluidCell", 0, "Empty UFC");
        ItemKey waterUfc = ItemKey.of("IC2:itemFluidCell#fluid=water", 0, "Water UFC");
        ItemKey ticPick = ItemKey.of("TConstruct:pickaxe#tic=2,1,5", 0, "Cobalt Pickaxe");

        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("gregtech:gt.metaitem.01", 17300, null, null, bronzePlate));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("gregtech:gt.metaitem.01", 11035, null, null, bronzePlate));
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("gregtech:gt.metaitem.01", 17300, null, null, anyGtMeta));
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("gregtech:gt.metaitem.01", ItemKey.WILDCARD_META, null, null, bronzePlate));

        // Empty cell != filled cell; case-insensitive raw fluid name matches #fluid=water without allocation
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, null, null, emptyUfc));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, null, null, waterUfc));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, "Water", null, emptyUfc));
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, "Water", null, waterUfc));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, "lava", null, waterUfc));

        // Tinkers' Construct tool signature
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("TConstruct:pickaxe", 45, null, "#tic=2,1,5", ticPick));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("TConstruct:pickaxe", 0, null, "#tic=1,1,1", ticPick));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("TConstruct:pickaxe", 0, null, null, ticPick));
    }

    // =========================================================================
    //  2. Sentinel-Backed Reflection Handle Caching (GtMachineInspector & Bridges)
    // =========================================================================

    private static class BaseSimulatedMachine {
        @SuppressWarnings("unused")
        private int mTemperature = 425;

        @SuppressWarnings("unused")
        private int secretOutput() {
            return 9000;
        }

        public int getMaxType() {
            return 4;
        }
    }

    private static final class SubSimulatedBoiler extends BaseSimulatedMachine {
    }

    @Test
    void reflectionCacheMemoizesInheritedMembersAndCachesNegativeLookupSentinels() throws Exception {
        SubSimulatedBoiler boiler = new SubSimulatedBoiler();

        // Inherited private field resolved once and cached identically
        assertFalse(GtMachineInspector.ReflectionCache.isFieldCached(SubSimulatedBoiler.class, "mTemperature"));
        Field f1 = GtMachineInspector.ReflectionCache.findField(SubSimulatedBoiler.class, "mTemperature");
        Field f2 = GtMachineInspector.ReflectionCache.findField(SubSimulatedBoiler.class, "mTemperature");
        assertNotNull(f1);
        assertSame(f1, f2, "Repeated findField must return exact cached Field handle");
        assertTrue(GtMachineInspector.ReflectionCache.isFieldCached(SubSimulatedBoiler.class, "mTemperature"));
        assertEquals(425, GtMachineInspector.ReflectionCache.readIntField(boiler, "mTemperature", 20));

        // Missing field stores negative-lookup sentinel so subsequent calls never re-walk hierarchy or throw
        assertNull(GtMachineInspector.ReflectionCache.findField(SubSimulatedBoiler.class, "nonExistentFieldXyz"));
        assertTrue(GtMachineInspector.ReflectionCache.isFieldCached(SubSimulatedBoiler.class, "nonExistentFieldXyz"),
                "Missing field must be recorded in negative-lookup cache");
        assertEquals(77, GtMachineInspector.ReflectionCache.readIntField(boiler, "nonExistentFieldXyz", 77));

        // Public & inherited declared methods cached with negative sentinel support
        Method mPub1 = GtMachineInspector.ReflectionCache.findMethod(SubSimulatedBoiler.class, "getMaxType");
        Method mPub2 = GtMachineInspector.ReflectionCache.findMethod(SubSimulatedBoiler.class, "getMaxType");
        assertNotNull(mPub1);
        assertSame(mPub1, mPub2);
        assertEquals(4, ((Number) mPub1.invoke(boiler)).intValue());

        Method mPriv = GtMachineInspector.ReflectionCache.findMethod(SubSimulatedBoiler.class, "secretOutput");
        assertNotNull(mPriv);
        assertEquals(9000, ((Number) mPriv.invoke(boiler)).intValue());

        assertNull(GtMachineInspector.ReflectionCache.findMethod(SubSimulatedBoiler.class, "missingMethodAbc"));
        assertTrue(GtMachineInspector.ReflectionCache.isMethodCached(SubSimulatedBoiler.class, "missingMethodAbc"));
    }

    // =========================================================================
    //  3. Zero-Pathfind In-Place Multi-Block Placement/Demolition & Render Polish
    // =========================================================================

    @Test
    void inPlacePlacementPredicateEnforcesHitboxNonOverlapReachAndLos() {
        // Player standing at (10.5, 64.0, 8.5) with eyeHeight=1.62 placing at (10, 64, 10) on UP face (10.5, 64.0, 10.5)
        assertTrue(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 64.0D, 8.5D, 1.62D,
                10, 64, 10,
                10.5D, 64.0D, 10.5D,
                4.15D, true));

        // Rejects when player 0.6x1.8 hitbox overlaps target block (standing at feet, head, or straddling edge x=10.8)
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 64.0D, 10.5D, 1.62D,
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, true));
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 63.0D, 10.5D, 1.62D,
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, true));
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                11.2D, 64.0D, 10.5D, 1.62D, // 11.2 - 0.3 = 10.9 < 11.0 -> overlaps X!
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, true));

        // Rejects obstructed LOS or out-of-reach targets
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 64.0D, 8.5D, 1.62D,
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, false));
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 64.0D, 3.5D, 1.62D,
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, true));

        // Tick-1 immediate execution policies for BlockPlaceAction & MineBlockAction
        assertTrue(BlockPlaceAction.VantageLogic.shouldPlaceImmediatelyOnTick1(true, 0));
        assertTrue(BlockPlaceAction.VantageLogic.shouldPlaceImmediatelyOnTick1(true, 8));
        assertFalse(BlockPlaceAction.VantageLogic.shouldPlaceImmediatelyOnTick1(true, 15));
        assertFalse(BlockPlaceAction.VantageLogic.shouldPlaceImmediatelyOnTick1(false, 0));

        assertTrue(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, 0, true));
        assertTrue(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, GtnhToolMatchLogic.SLOT_NONE, true));
        assertFalse(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, 12, true));
        assertFalse(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(false, 0, true));
        assertFalse(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, GtnhToolMatchLogic.SLOT_UNBREAKABLE, false));
        assertFalse(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, GtnhToolMatchLogic.SLOT_REJECTED_ONLY_AOE, false));
    }

    @Test
    void projectionSchedulerPlacesInPlaceSurroundingBlocksBeforeSteppingOffOwnFeet() {
        // Player stands at (10, 64, 10) inside a 3x3 floor blueprint at y=64:
        // Candidate 0 is directly at player's feet (distSq=0.0, inPlaceReady=false because of hitbox overlap),
        // Candidates 1 & 2 are adjacent at distSq=1.0 and 2.0 (inPlaceReady=true -> zero pathfind!).
        List<ProjectionMath.BuildCandidate> cands = Arrays.asList(
                new ProjectionMath.BuildCandidate(0, 64, true, true, 0.0, false),
                new ProjectionMath.BuildCandidate(1, 64, true, true, 2.0, true),
                new ProjectionMath.BuildCandidate(2, 64, true, true, 1.0, true)
        );
        assertEquals(2, ProjectionMath.selectNextCandidateIndex(cands),
                "Must place nearest non-overlapping inPlaceReady block first without walking off current spot");
    }

    @Test
    void demolitionPickNextTargetPrefersImmediateSafeTopDownReachBeforeWalkingAcrossRoom() {
        java.util.Map<BlockPos3, DemolitionManager.DemolitionTarget> targets = new java.util.LinkedHashMap<>();
        BlockPos3 feet = new BlockPos3(0, 64, 0);

        // Distant taller structure across the room (distSq = 144 + 9 = 153 > 18.0)
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(12, 67, 0), "FarRoof", null);
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(12, 66, 0), "FarWall", null);

        // Floor block directly under player's own feet (must NOT dig straight down first!)
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(0, 63, 0), "OwnFloor", null);

        // Nearby 3-block column at x=2 within immediate reach (distSq = 4..8 <= 18.0)
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(2, 64, 0), "NearBase", null);
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(2, 65, 0), "NearMid", null);
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(2, 66, 0), "NearTop", null);

        // Step 1: Picks NearTop (2,66,0) in immediate reach before walking 12 blocks to FarRoof (12,67,0)
        DemolitionManager.DemolitionTarget t1 = DemolitionManager.ReachPriorityPolicy.pickNextTargetFromMap(targets, feet);
        assertNotNull(t1);
        assertEquals(new BlockPos3(2, 66, 0), t1.pos);
        targets.remove(t1.pos);

        // Step 2: Now NearMid (2,65,0) has nothing above it -> mined immediately in place!
        DemolitionManager.DemolitionTarget t2 = DemolitionManager.ReachPriorityPolicy.pickNextTargetFromMap(targets, feet);
        assertNotNull(t2);
        assertEquals(new BlockPos3(2, 65, 0), t2.pos);
        targets.remove(t2.pos);

        // Step 3: Now NearBase (2,64,0) has nothing above it -> mined immediately in place!
        DemolitionManager.DemolitionTarget t3 = DemolitionManager.ReachPriorityPolicy.pickNextTargetFromMap(targets, feet);
        assertNotNull(t3);
        assertEquals(new BlockPos3(2, 64, 0), t3.pos);
        targets.remove(t3.pos);

        // Step 4: Nearby column finished; OwnFloor (0,63,0) is underfoot so FarRoof (12,67,0) top-down wins!
        DemolitionManager.DemolitionTarget t4 = DemolitionManager.ReachPriorityPolicy.pickNextTargetFromMap(targets, feet);
        assertNotNull(t4);
        assertEquals(new BlockPos3(12, 67, 0), t4.pos);
    }

    @Test
    void demolitionReachPolicyNeverUndercutsTallColumnWithOutOfReachUpperBlocks() {
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        // 7-high column at x=2 (y=64..70): y=67 is within distSq=13<=18, but y=68..70 are queued directly above it!
        List<BlockPos3> tower = Arrays.asList(
                new BlockPos3(2, 64, 0),
                new BlockPos3(2, 67, 0),
                new BlockPos3(2, 68, 0),
                new BlockPos3(2, 70, 0)
        );
        int chosen = DemolitionManager.ReachPriorityPolicy.selectNextPositionIndex(tower, feet);
        assertEquals(3, chosen, "Must NOT undercut y=67 while y=68 is queued directly above it; pick top y=70");

        // Also test n > 16 O(1) maxYByColumn path with distant low-Y blocks so index 3 (y=70) still wins
        List<BlockPos3> largeBatch = new ArrayList<>(tower);
        for (int k = 0; k < 20; k++) {
            largeBatch.add(new BlockPos3(20 + k, 64, 20));
        }
        assertEquals(3, DemolitionManager.ReachPriorityPolicy.selectNextPositionIndex(largeBatch, feet));
    }

    @Test
    void zeroAllocationArrowBufferAndRotationHelpersMatchCanonicalGeometry() {
        double[] buf = new double[18];
        int[][] dirs = {
                {0, 0, -1}, {1, 0, 0}, {0, 0, 1}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}
        };
        for (int[] d : dirs) {
            double[] expected = ProjectionMath.computeFacingFaceArrowSegments(12, 65, -8, d[0], d[1], d[2]);
            int written = ProjectionMath.computeFacingFaceArrowSegments(12, 65, -8, d[0], d[1], d[2], buf);
            assertEquals(18, written);
            assertArrayEquals(expected, buf, 1.0E-12D);
        }
        assertEquals(0, ProjectionMath.computeFacingFaceArrowSegments(0, 64, 0, 0, 0, 0, buf));

        for (int rot = -4; rot <= 7; rot++) {
            int[] expected = MultiblockStructureExtractor.PureMath.rotateOffset(3, -2, -5, rot);
            assertEquals(expected[0], ProjectionMath.rotateOffsetX(3, -5, rot));
            assertEquals(expected[2], ProjectionMath.rotateOffsetZ(3, -5, rot));
        }
    }

    @Test
    void sourceGuardsVerifyZeroPerFrameAllocationsAndCachedHotPaths() throws Exception {
        String adapterSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/recipe/ItemKeyAdapter.java")),
                StandardCharsets.UTF_8);
        assertTrue(adapterSrc.contains("ITEM_REGISTRY_CACHE"));
        assertTrue(adapterSrc.contains("ORE_TAGS_CACHE"));
        assertTrue(adapterSrc.contains("cachedUniversalFluidCellKey"));
        assertTrue(adapterSrc.contains("matchesSolidFast("));

        String rendererSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/projection/ProjectionRenderer.java")),
                StandardCharsets.UTF_8);
        assertFalse(rendererSrc.contains("new float[]{"),
                "ProjectionRenderer must use preallocated static RGB palettes instead of per-frame float[] allocations");
        assertFalse(rendererSrc.contains("new BlockPos3("),
                "ProjectionRenderer must not allocate temporary BlockPos3 instances per frame");
        assertTrue(rendererSrc.contains("copyProjectionsTo("));
        assertTrue(rendererSrc.contains("copyTargetsTo("));
        assertTrue(rendererSrc.contains("arrowSegsBuf"));

        String bridgeSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/compat/UnifiedStorageBridge.java")),
                StandardCharsets.UTF_8);
        assertFalse(bridgeSrc.contains("aeStack.getClass().getMethod("),
                "UnifiedStorageBridge must use cached Method handles when iterating ME ItemRepo");
    }
}
