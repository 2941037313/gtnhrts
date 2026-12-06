package com.gtnhrts.crops;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.recipe.ItemKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure deterministic CropsNH Auto-Crossbreeding, Stat-Leveling &amp; Multi-Step Auto-Mutation Planner.
 *
 * <p>Supports:
 * <ul>
 *   <li>Multi-step shortest-hop BFS over BOTH 2/3/4-parent Deterministic Mutations and {@code IMutationPool}s;</li>
 *   <li>Graph-colored parent placement (2-parent {@code x & 1} striping guarantees 100% cross-slot coverage on ANY grid;
 *       3/4-parent {@code +} hub assignment guarantees every active cross-slot sees all 3 or 4 distinct parents);</li>
 *   <li>Anti-weed breeding readiness gating (double cross-sticks are placed ONLY once adjacent parents can breed);</li>
 *   <li>Automatic parent clearing when advancing mutation stages and automatic weakest-parent replacement during stat leveling.</li>
 * </ul>
 * 100% decoupled from Minecraft runtime for rigorous headless JUnit testing.</p>
 */
public final class CropsNhPlanner {
    public enum Mode {
        IDLE,
        STAT_LEVEL,
        AUTO_MUTATE
    }

    public enum ActionType {
        REMOVE_WEED,
        CLEAR_UNWANTED_CROP,
        CLEAR_WRONG_PARENT,
        REPLACE_WEAKEST_PARENT,
        PLACE_CROSS_STICKS,
        HARVEST_UPGRADE_PARENT,
        HARVEST_TARGET_MUTATION,
        PLANT_PARENT_SEED,
        GOAL_COMPLETED,
        WAIT_GROWTH
    }

    /** A deterministic (2-, 3-, or 4-parent) or pool-based CropsNH mutation step. */
    public static final class CropMutationEdge {
        public final String outputCrop;
        public final List<String> parents;
        public final boolean poolMutation;
        public final String poolName;
        public final List<ItemKey> requiredSubSoils;
        public final ItemKey preferredSoil;

        public CropMutationEdge(String outputCrop, List<String> parents) {
            this(outputCrop, parents, false, "", Collections.emptyList(), null);
        }

        public CropMutationEdge(String outputCrop,
                                List<String> parents,
                                boolean poolMutation,
                                String poolName,
                                List<ItemKey> requiredSubSoils,
                                ItemKey preferredSoil) {
            this.outputCrop = outputCrop != null ? outputCrop : "";
            this.parents = parents == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(parents));
            this.poolMutation = poolMutation;
            this.poolName = poolName != null ? poolName : "";
            this.requiredSubSoils = requiredSubSoils == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(requiredSubSoils));
            this.preferredSoil = preferredSoil;
        }

        @Override
        public String toString() {
            return String.join(" + ", parents) + " -> " + outputCrop
                    + (poolMutation ? (" [pool:" + poolName + "]") : "");
        }
    }

    /** CropsNH {@code IMutationPool}: crossing any 2 distinct members can mutate into any other member of the pool. */
    public static final class MutationPoolDef {
        public final String poolName;
        public final List<String> members;

        public MutationPoolDef(String poolName, List<String> members) {
            this.poolName = poolName != null ? poolName : "";
            this.members = members == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(members));
        }
    }

    public static final class CropPlotState {
        public final BlockPos3 pos;
        public final String cropId; // null if empty crop sticks
        public final int growth;
        public final int gain;
        public final int resistance;
        public final boolean mature;
        public final boolean crossCrop;
        public final boolean weed;
        /** True when this planted crop has reached CropsNH's crossing/breeding threshold (or is mature). */
        public final boolean canBreed;
        /** Client-synced CropsNH fertilizer storage (0..100) on this Crop Stick TileEntity. */
        public final int fertilizerStorage;
        /** True when this crop has caught CropsNH disease (growth rate stalled to 0) and needs Plant Cure / reset. */
        public final boolean sick;

        public CropPlotState(BlockPos3 pos, String cropId, int growth, int gain, int resistance,
                             boolean mature, boolean crossCrop, boolean weed) {
            this(pos, cropId, growth, gain, resistance, mature, crossCrop, weed, mature, 0, false);
        }

        public CropPlotState(BlockPos3 pos, String cropId, int growth, int gain, int resistance,
                             boolean mature, boolean crossCrop, boolean weed, boolean canBreed) {
            this(pos, cropId, growth, gain, resistance, mature, crossCrop, weed, canBreed, 0, false);
        }

        public CropPlotState(BlockPos3 pos, String cropId, int growth, int gain, int resistance,
                             boolean mature, boolean crossCrop, boolean weed, boolean canBreed,
                             int fertilizerStorage, boolean sick) {
            this.pos = pos;
            this.cropId = cropId;
            this.growth = growth;
            this.gain = gain;
            this.resistance = resistance;
            this.mature = mature;
            this.crossCrop = crossCrop;
            this.weed = weed;
            this.canBreed = canBreed || mature;
            this.fertilizerStorage = Math.max(0, fertilizerStorage);
            this.sick = sick;
        }

        public boolean isEmpty() {
            return cropId == null || cropId.isEmpty();
        }
    }

    public static final class FarmAction {
        public final ActionType type;
        public final BlockPos3 targetPos;
        public final String cropHint;
        public final String detail;

        public FarmAction(ActionType type, BlockPos3 targetPos, String cropHint, String detail) {
            this.type = type;
            this.targetPos = targetPos;
            this.cropHint = cropHint != null ? cropHint : "";
            this.detail = detail != null ? detail : "";
        }
    }

    private CropsNhPlanner() {}

    /** Backwards-compatible deterministic-only mutation planner. */
    public static List<CropMutationEdge> planMutationChain(Set<String> ownedCrops,
                                                           String targetCrop,
                                                           List<CropMutationEdge> allMutations) {
        return planMutationChain(ownedCrops, targetCrop, allMutations, Collections.emptyList());
    }

    /**
     * Multi-step layered BFS over BOTH CropsNH deterministic mutations (2-, 3-, and 4-parent) AND
     * {@link MutationPoolDef}s to find the shortest breeding sequence from {@code ownedCrops} to {@code targetCrop}.
     *
     * <p>Namespace-agnostic: {@code "bonsaioak"} matches {@code "cropsnh:bonsaioak"}. Prefers deterministic
     * mutations over pool mutations at equal depth because deterministic recipes have far higher success odds.</p>
     */
    /** Optional callback for choosing the optimal 2 parent crops inside a {@link MutationPoolDef} (avoiding deterministic collisions & maximizing soil/sub-soil sniping). */
    public interface PoolPairSelector {
        List<String> selectPair(String targetCrop,
                                MutationPoolDef pool,
                                List<String> knownMembers,
                                List<CropMutationEdge> deterministicMutations);
    }

    public static List<CropMutationEdge> planMutationChain(Set<String> ownedCrops,
                                                           String targetCrop,
                                                           List<CropMutationEdge> deterministicMutations,
                                                           List<MutationPoolDef> mutationPools) {
        return planMutationChain(ownedCrops, targetCrop, deterministicMutations, mutationPools, null);
    }

    private static final class PoolDiscoveryContext {
        final MutationPoolDef pool;
        final List<String> knownMembers;

        PoolDiscoveryContext(MutationPoolDef pool, List<String> knownMembers) {
            this.pool = pool;
            this.knownMembers = knownMembers;
        }
    }

    public static List<CropMutationEdge> planMutationChain(Set<String> ownedCrops,
                                                           String targetCrop,
                                                           List<CropMutationEdge> deterministicMutations,
                                                           List<MutationPoolDef> mutationPools,
                                                           PoolPairSelector poolPairSelector) {
        return planMutationChain(ownedCrops, targetCrop, deterministicMutations, mutationPools, poolPairSelector, null);
    }

    /**
     * Multi-step layered BFS over deterministic &amp; pool mutations.
     *
     * <p>During BFS expansion, {@code cropGrowableFilter} (when provided) filters pool parent candidates in O(1)
     * memoized time, while expensive {@code poolPairSelector} scoring (soil/sub-soil sniping) is deferred strictly
     * to the final extracted ancestor chain (1..6 steps instead of 150+ unrelated pool members).</p>
     */
    public static List<CropMutationEdge> planMutationChain(Set<String> ownedCrops,
                                                           String targetCrop,
                                                           List<CropMutationEdge> deterministicMutations,
                                                           List<MutationPoolDef> mutationPools,
                                                           PoolPairSelector poolPairSelector,
                                                           java.util.function.Predicate<String> cropGrowableFilter) {
        if (targetCrop == null || targetCrop.trim().isEmpty()) return Collections.emptyList();
        Set<String> ownedNorm = new LinkedHashSet<>();
        Map<String, String> normToCanonical = new HashMap<>();
        if (ownedCrops != null) {
            for (String s : ownedCrops) {
                if (s == null || s.trim().isEmpty()) continue;
                String n = normalizeId(s);
                ownedNorm.add(n);
                normToCanonical.putIfAbsent(n, s.trim());
            }
        }
        String targetNorm = normalizeId(targetCrop);
        if (ownedNorm.contains(targetNorm)) return Collections.emptyList();

        // Layered BFS: each wave unlocks crops reachable in +1 breeding generation
        Set<String> known = new LinkedHashSet<>(ownedNorm);
        Map<String, CropMutationEdge> producedBy = new HashMap<>();
        Map<String, PoolDiscoveryContext> poolContexts = new HashMap<>();
        Map<String, Boolean> growableMemo = cropGrowableFilter != null ? new HashMap<>() : null;

        List<CropMutationEdge> detList = deterministicMutations != null ? deterministicMutations : Collections.emptyList();
        List<MutationPoolDef> poolList = mutationPools != null ? mutationPools : Collections.emptyList();

        // Build deterministic 2-parent collision lookup so pool pairs NEVER accidentally trigger a deterministic recipe!
        Set<String> detPairs = new HashSet<>();
        for (CropMutationEdge de : detList) {
            if (de != null && de.parents.size() == 2) {
                String a = normalizeId(de.parents.get(0));
                String b = normalizeId(de.parents.get(1));
                detPairs.add(a.compareTo(b) <= 0 ? (a + "|" + b) : (b + "|" + a));
            }
        }

        boolean progressed = true;
        int maxDepth = 12;
        for (int depth = 0; depth < maxDepth && progressed && !known.contains(targetNorm); depth++) {
            progressed = false;
            Map<String, CropMutationEdge> waveDiscovered = new LinkedHashMap<>();
            Map<String, PoolDiscoveryContext> wavePoolContexts = new HashMap<>();

            // Pass 1 of this depth wave: deterministic mutations (strictly preferred over random pool rolls!)
            for (CropMutationEdge edge : detList) {
                if (edge == null || edge.outputCrop.isEmpty() || edge.parents.size() < 2) continue;
                String outNorm = normalizeId(edge.outputCrop);
                if (known.contains(outNorm)) continue;
                boolean allKnown = true;
                for (String p : edge.parents) {
                    if (p == null || !known.contains(normalizeId(p))) {
                        allKnown = false;
                        break;
                    }
                }
                if (allKnown) {
                    CropMutationEdge existing = waveDiscovered.get(outNorm);
                    if (existing == null || edge.parents.size() < existing.parents.size()) {
                        waveDiscovered.put(outNorm, edge);
                    }
                }
            }

            // Pass 2 of this depth wave: mutation pools (any 2 distinct known growable pool members can roll any other member)
            for (MutationPoolDef pool : poolList) {
                if (pool == null || pool.members.size() < 3) continue;
                List<String> knownMembers = new ArrayList<>();
                Set<String> seenNorm = new HashSet<>();
                for (String m : pool.members) {
                    if (m == null) continue;
                    String mn = normalizeId(m);
                    if (known.contains(mn) && seenNorm.add(mn)) {
                        String canon = normToCanonical.getOrDefault(mn, m);
                        if (cropGrowableFilter != null) {
                            Boolean ok = growableMemo.get(mn);
                            if (ok == null) {
                                ok = cropGrowableFilter.test(canon);
                                growableMemo.put(mn, ok);
                            }
                            if (!ok) continue;
                        }
                        knownMembers.add(canon);
                    }
                }
                if (knownMembers.size() < 2) continue;

                // Default collision-free pair (prefer a pair NOT matching any deterministic 2-parent recipe!)
                List<String> defaultPair = pickCollisionFreePair(knownMembers, detPairs);
                PoolDiscoveryContext poolCtx = poolPairSelector != null
                        ? new PoolDiscoveryContext(pool, Collections.unmodifiableList(new ArrayList<>(knownMembers)))
                        : null;

                for (String m : pool.members) {
                    if (m == null) continue;
                    String mn = normalizeId(m);
                    if (known.contains(mn) || waveDiscovered.containsKey(mn)) continue;
                    waveDiscovered.put(mn, new CropMutationEdge(
                            m, defaultPair, true, pool.poolName, Collections.emptyList(), null));
                    if (poolCtx != null) {
                        wavePoolContexts.put(mn, poolCtx);
                    }
                }
            }

            if (!waveDiscovered.isEmpty()) {
                for (Map.Entry<String, CropMutationEdge> e : waveDiscovered.entrySet()) {
                    known.add(e.getKey());
                    producedBy.put(e.getKey(), e.getValue());
                    normToCanonical.putIfAbsent(e.getKey(), e.getValue().outputCrop);
                }
                poolContexts.putAll(wavePoolContexts);
                progressed = true;
            }
        }

        if (!known.contains(targetNorm)) return Collections.emptyList();

        List<CropMutationEdge> chain = new ArrayList<>();
        Set<String> added = new HashSet<>();
        Set<String> visiting = new HashSet<>();
        collectChainRecursive(targetNorm, ownedNorm, producedBy, poolContexts, poolPairSelector, detList, visiting, added, chain);
        return chain;
    }

    private static List<String> pickCollisionFreePair(List<String> knownMembers, Set<String> detPairs) {
        for (int i = 0; i < knownMembers.size(); i++) {
            for (int j = i + 1; j < knownMembers.size(); j++) {
                String a = normalizeId(knownMembers.get(i));
                String b = normalizeId(knownMembers.get(j));
                String key = a.compareTo(b) <= 0 ? (a + "|" + b) : (b + "|" + a);
                if (!detPairs.contains(key)) {
                    List<String> pair = new ArrayList<>(2);
                    pair.add(knownMembers.get(i));
                    pair.add(knownMembers.get(j));
                    return pair;
                }
            }
        }
        List<String> fallback = new ArrayList<>(2);
        fallback.add(knownMembers.get(0));
        fallback.add(knownMembers.get(1));
        return fallback;
    }

    private static void collectChainRecursive(String cropNorm,
                                              Set<String> ownedNorm,
                                              Map<String, CropMutationEdge> producedBy,
                                              Map<String, PoolDiscoveryContext> poolContexts,
                                              PoolPairSelector poolPairSelector,
                                              List<CropMutationEdge> detList,
                                              Set<String> visiting,
                                              Set<String> added,
                                              List<CropMutationEdge> out) {
        if (ownedNorm.contains(cropNorm) || added.contains(cropNorm) || !visiting.add(cropNorm)) return;
        CropMutationEdge edge = producedBy.get(cropNorm);
        if (edge == null) {
            visiting.remove(cropNorm);
            return;
        }
        // Refine optimal pool parent pair ONLY for pool edges actually on the path to targetCrop!
        if (edge.poolMutation && poolPairSelector != null) {
            PoolDiscoveryContext ctx = poolContexts.get(cropNorm);
            if (ctx != null) {
                List<String> refined = poolPairSelector.selectPair(edge.outputCrop, ctx.pool, ctx.knownMembers, detList);
                if (refined != null && refined.size() == 2) {
                    edge = new CropMutationEdge(
                            edge.outputCrop, refined, true, edge.poolName, edge.requiredSubSoils, edge.preferredSoil);
                }
            }
        }
        for (String p : edge.parents) {
            if (p != null) {
                collectChainRecursive(normalizeId(p), ownedNorm, producedBy, poolContexts, poolPairSelector, detList, visiting, added, out);
            }
        }
        visiting.remove(cropNorm);
        added.add(cropNorm);
        out.add(edge);
    }

    /** Namespace-agnostic CropsNH ID matcher (e.g. "cropsnh:wheat" matches both "cropsnh:wheat" and "wheat"). */
    public static boolean cropIdMatches(String actualCropId, String targetCropId) {
        if (actualCropId == null || targetCropId == null || actualCropId.isEmpty() || targetCropId.isEmpty()) {
            return false;
        }
        return normalizeId(actualCropId).equals(normalizeId(targetCropId));
    }

    public static String normalizeId(String id) {
        if (id == null) return "";
        String s = id.trim().toLowerCase(Locale.ROOT);
        int colon = s.lastIndexOf(':');
        return (colon >= 0 && colon + 1 < s.length()) ? s.substring(colon + 1) : s;
    }

    /** Scores a crop's stats for safe stat-leveling (penalizes Gr > maxSafeGrowth heavily to prevent weeds!). */
    public static int statScore(int growth, int gain, int resistance,
                                int targetGrowth, int targetGain, int maxResistance) {
        int gScore = Math.min(growth, targetGrowth) * 4;
        if (growth > targetGrowth) {
            gScore -= (growth - targetGrowth) * 80; // Avoid weed-spawning Growth >= 24!
        }
        int gaScore = Math.min(gain, targetGain) * 5;
        int rPenalty = Math.max(0, resistance - maxResistance) * 6;
        return gScore + gaScore - rPenalty;
    }

    /**
     * Graph-colored parent slot role assignment guaranteeing cross-slot parent coverage:
     * <ul>
     *   <li>1 parent {@code [A]}: every parent slot gets {@code A}.</li>
     *   <li>2 parents {@code [A, B]}: parent slot at {@code (x, z)} gets {@code (x & 1) == 0 ? A : B}.
     *       On ANY checkerboard grid (3x3, 5x5, 9x9, arbitrary rectangle), every cross-slot's horizontal
     *       neighbors have opposite {@code x}-parity from its vertical neighbors, so 100% of cross-slots
     *       see BOTH {@code A} AND {@code B}!</li>
     *   <li>3 or 4 parents {@code [P0, P1, P2(, P3)]}: locates cross-slots with {@code >= N} orthogonal
     *       plot neighbors ({@code +} breeding hubs) and assigns their cardinal neighbors strictly to
     *       cover all {@code N} distinct parents simultaneously!</li>
     * </ul>
     */
    public static Map<BlockPos3, String> assignParentRoles(List<BlockPos3> parentPositions,
                                                           List<BlockPos3> crossPositions,
                                                           List<String> requiredParents) {
        Map<BlockPos3, String> roles = new LinkedHashMap<>();
        if (parentPositions == null || parentPositions.isEmpty() || requiredParents == null || requiredParents.isEmpty()) {
            return roles;
        }
        int n = requiredParents.size();
        if (n == 1) {
            String only = requiredParents.get(0);
            for (BlockPos3 p : parentPositions) roles.put(p, only);
            return roles;
        }
        if (n == 2) {
            String pA = requiredParents.get(0);
            String pB = requiredParents.get(1);
            for (BlockPos3 p : parentPositions) {
                roles.put(p, ((p.x & 1) == 0) ? pA : pB);
            }
            return roles;
        }

        // 3-parent or 4-parent deterministic mutations: build "+" hubs around cross-slots having >= n parent neighbors!
        Set<BlockPos3> parentSet = new HashSet<>(parentPositions);
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}}; // N, S, E, W
        if (crossPositions != null) {
            for (BlockPos3 c : crossPositions) {
                List<BlockPos3> adjParents = new ArrayList<>(4);
                for (int[] d : dirs) {
                    BlockPos3 nb = new BlockPos3(c.x + d[0], c.y, c.z + d[1]);
                    if (parentSet.contains(nb)) adjParents.add(nb);
                }
                if (adjParents.size() < n) continue;

                // Determine which required parents are NOT yet satisfied by already-assigned neighbors of c
                Set<String> alreadyHere = new HashSet<>();
                List<BlockPos3> unassigned = new ArrayList<>();
                for (BlockPos3 nb : adjParents) {
                    String existing = roles.get(nb);
                    if (existing != null) {
                        alreadyHere.add(normalizeId(existing));
                    } else {
                        unassigned.add(nb);
                    }
                }
                List<String> missingHere = new ArrayList<>();
                for (String req : requiredParents) {
                    if (!alreadyHere.contains(normalizeId(req))) {
                        missingHere.add(req);
                    }
                }
                if (missingHere.size() <= unassigned.size()) {
                    for (int i = 0; i < missingHere.size(); i++) {
                        roles.put(unassigned.get(i), missingHere.get(i));
                    }
                }
            }
        }
        // Fill any remaining unassigned parent slots deterministically so the entire farm stays productive
        int idx = 0;
        for (BlockPos3 p : parentPositions) {
            if (!roles.containsKey(p)) {
                roles.put(p, requiredParents.get(idx % n));
                idx++;
            }
        }
        return roles;
    }

    /**
     * Computes the walkable air block Y above a dropped Seed Bag, snapping items resting on
     * {@code 15/16}-tall Farmland ({@code y + 0.9375}) up to {@code y + 1} instead of solid Farmland {@code y}.
     */
    public static int computeSeedDropStandY(double dropPosY) {
        return (int) Math.floor(dropPosY + 0.125D);
    }

    /** Backwards-compatible 7-arg overload. */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int maxResistance) {
        return computeNextAction(mode, plots, targetCropId, requiredParents,
                targetGrowth, targetGain, maxResistance, Integer.MIN_VALUE, false, null, -1, null, null, null);
    }

    /** 8-arg overload with {@code playerFeet} proximity tie-breaking within the winning {@link ActionType} tier. */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int maxResistance,
                                               BlockPos3 playerFeet) {
        return computeNextAction(mode, plots, targetCropId, requiredParents,
                targetGrowth, targetGain, maxResistance, Integer.MIN_VALUE, false, null, -1, null, null, playerFeet);
    }

    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int maxResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv) {
        return computeNextAction(mode, plots, targetCropId, requiredParents,
                targetGrowth, targetGain, maxResistance, bestHeldTargetStatScore, targetAlreadyOwnedInInv, null);
    }

    /**
     * Decides the single highest-priority next action on a CropsNH farm plot grid.
     *
     * @param bestHeldTargetStatScore best {@link #statScore} among matching Seed Bags currently in player inventory
     *                                (or {@code Integer.MIN_VALUE} if none); triggers {@link ActionType#REPLACE_WEAKEST_PARENT}
     * @param targetAlreadyOwnedInInv true when {@code targetCropId} is already present in player inventory in {@code AUTO_MUTATE}
     * @param plantableSeedsAvailable optional set of crop IDs currently available to plant (inventory + storage);
     *                                when non-null, empty parent slots whose seed is temporarily depleted (e.g. only 1
     *                                newly-mutated intermediate seed planted so far!) are skipped so ready cross-slots breed!
     */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int maxResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv,
                                               Set<String> plantableSeedsAvailable) {
        return computeNextAction(mode, plots, targetCropId, requiredParents, targetGrowth, targetGain,
                maxResistance, bestHeldTargetStatScore, targetAlreadyOwnedInInv, plantableSeedsAvailable, -1);
    }

    /**
     * Full planner entrypoint with optional locked {@code fixedParentParity} ({@code 0} or {@code 1} from
     * {@link CropsFarmBuilderPlanner.FarmLayout#parentParity}, or {@code -1} to auto-detect). Locking parity
     * prevents checkerboard flip when multiple cross-slots sprout simultaneously!
     */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int maxResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv,
                                               Set<String> plantableSeedsAvailable,
                                               int fixedParentParity) {
        return computeNextAction(mode, plots, targetCropId, requiredParents, targetGrowth, targetGain,
                maxResistance, bestHeldTargetStatScore, targetAlreadyOwnedInInv, plantableSeedsAvailable,
                fixedParentParity, null, null, null);
    }

    /**
     * Backwards-compatible 13-arg entrypoint delegating with {@code playerFeet = null}.
     */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int maxResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv,
                                               Set<String> plantableSeedsAvailable,
                                               int fixedParentParity,
                                               List<BlockPos3> fixedParentPositions,
                                               List<BlockPos3> fixedCrossPositions) {
        return computeNextAction(mode, plots, targetCropId, requiredParents, targetGrowth, targetGain,
                maxResistance, bestHeldTargetStatScore, targetAlreadyOwnedInInv, plantableSeedsAvailable,
                fixedParentParity, fixedParentPositions, fixedCrossPositions, null);
    }

    /**
     * Full planner entrypoint with locked {@code fixedParentParity}, optional immutable zone layout coordinates,
     * and optional {@code playerFeet} tie-breaking (picking minimum {@code pos.distSq(playerFeet)} within the
     * winning {@link ActionType} priority tier to eliminate cross-farm zig-zag sprints).
     */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int maxResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv,
                                               Set<String> plantableSeedsAvailable,
                                               int fixedParentParity,
                                               List<BlockPos3> fixedParentPositions,
                                               List<BlockPos3> fixedCrossPositions,
                                               BlockPos3 playerFeet) {
        if (mode == Mode.IDLE || plots == null || plots.isEmpty()) {
            return new FarmAction(ActionType.WAIT_GROWTH, null, "", "Idle");
        }

        // Priority 1: ALWAYS eradicate weeds immediately before they destroy neighboring parent crops!
        CropPlotState bestWeed = null;
        double bestWeedDistSq = Double.MAX_VALUE;
        for (CropPlotState p : plots) {
            if (p.weed) {
                if (playerFeet == null) {
                    return new FarmAction(ActionType.REMOVE_WEED, p.pos, "",
                            RtsI18n.zhEn("发现杂草，立即铲除 @", "Weed detected; removing immediately @") + p.pos);
                }
                double dSq = p.pos.distSq(playerFeet);
                if (bestWeed == null || dSq < bestWeedDistSq) {
                    bestWeed = p;
                    bestWeedDistSq = dSq;
                }
            }
        }
        if (bestWeed != null) {
            return new FarmAction(ActionType.REMOVE_WEED, bestWeed.pos, "",
                    RtsI18n.zhEn("发现杂草，立即铲除 @", "Weed detected; removing immediately @") + bestWeed.pos);
        }

        // Index plots by coordinate for O(1) orthogonal neighbor queries
        Map<BlockPos3, CropPlotState> byPos = new HashMap<>(plots.size() * 2);
        for (CropPlotState p : plots) {
            byPos.put(p.pos, p);
        }

        // Use locked layout parity when operating inside a CropsFarmZone so cross-slot sprouts NEVER flip parity!
        int parentParity = (fixedParentParity == 0 || fixedParentParity == 1)
                ? fixedParentParity
                : detectBestParentParity(plots, byPos, requiredParents);

        List<CropPlotState> parentSlots = new ArrayList<>();
        List<CropPlotState> crossSlots = new ArrayList<>();
        List<BlockPos3> parentPositions = new ArrayList<>();
        List<BlockPos3> crossPositions = new ArrayList<>();
        for (CropPlotState p : plots) {
            if (((p.pos.x + p.pos.z) & 1) == parentParity) {
                parentSlots.add(p);
                parentPositions.add(p.pos);
            } else {
                crossSlots.add(p);
                crossPositions.add(p.pos);
            }
        }

        if (mode == Mode.STAT_LEVEL) {
            return computeStatLevelAction(parentSlots, crossSlots, byPos, targetCropId,
                    targetGrowth, targetGain, maxResistance, bestHeldTargetStatScore,
                    plantableSeedsAvailable, playerFeet);
        }

        List<BlockPos3> roleParentPos = (fixedParentPositions != null && !fixedParentPositions.isEmpty())
                ? fixedParentPositions : parentPositions;
        List<BlockPos3> roleCrossPos = (fixedCrossPositions != null && !fixedCrossPositions.isEmpty())
                ? fixedCrossPositions : crossPositions;

        return computeAutoMutateAction(parentSlots, crossSlots, roleParentPos, roleCrossPos, byPos,
                targetCropId, requiredParents, targetAlreadyOwnedInInv, plantableSeedsAvailable, playerFeet);
    }

    /** Public helper exposing the exact detected checkerboard parent parity for a plot list. */
    public static int detectParentParity(List<CropPlotState> plots, List<String> requiredParents) {
        if (plots == null || plots.isEmpty()) return 0;
        Map<BlockPos3, CropPlotState> byPos = new HashMap<>(plots.size() * 2);
        for (CropPlotState p : plots) byPos.put(p.pos, p);
        return detectBestParentParity(plots, byPos, requiredParents);
    }

    private static FarmAction pickNearestAction(List<FarmAction> candidates, BlockPos3 playerFeet) {
        if (candidates == null || candidates.isEmpty()) return null;
        if (playerFeet == null || candidates.size() == 1) {
            return candidates.get(0);
        }
        FarmAction best = candidates.get(0);
        double bestDistSq = best.targetPos != null ? best.targetPos.distSq(playerFeet) : Double.MAX_VALUE;
        for (int i = 1; i < candidates.size(); i++) {
            FarmAction cand = candidates.get(i);
            double dSq = cand.targetPos != null ? cand.targetPos.distSq(playerFeet) : Double.MAX_VALUE;
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = cand;
            }
        }
        return best;
    }

    private static FarmAction computeStatLevelAction(List<CropPlotState> parentSlots,
                                                     List<CropPlotState> crossSlots,
                                                     Map<BlockPos3, CropPlotState> byPos,
                                                     String targetCropId,
                                                     int targetGrowth,
                                                     int targetGain,
                                                     int maxResistance,
                                                     int bestHeldTargetStatScore,
                                                     Set<String> plantableSeedsAvailable,
                                                     BlockPos3 playerFeet) {
        int weakestParentScore = Integer.MAX_VALUE;
        BlockPos3 weakestParentPos = null;
        double weakestParentDistSq = Double.MAX_VALUE;
        int emptyParentCount = 0;
        List<FarmAction> wrongParents = new ArrayList<>();

        for (CropPlotState p : parentSlots) {
            if (p.isEmpty()) {
                emptyParentCount++;
            } else if (!cropIdMatches(p.cropId, targetCropId)) {
                wrongParents.add(new FarmAction(ActionType.CLEAR_WRONG_PARENT, p.pos, p.cropId,
                        RtsI18n.zhEn("清理非目标亲本 ", "Clearing wrong parent ") + p.cropId + " @" + p.pos));
            } else {
                int sc = statScore(p.growth, p.gain, p.resistance, targetGrowth, targetGain, maxResistance);
                double dSq = playerFeet != null ? p.pos.distSq(playerFeet) : 0.0D;
                if (sc < weakestParentScore || (sc == weakestParentScore && playerFeet != null && dSq < weakestParentDistSq)) {
                    weakestParentScore = sc;
                    weakestParentPos = p.pos;
                    weakestParentDistSq = dSq;
                }
            }
        }
        if (!wrongParents.isEmpty()) {
            return pickNearestAction(wrongParents, playerFeet);
        }

        // 1. Inspect cross-breeding offspring slots first (weed-safe & stat selection!)
        List<FarmAction> dangerousClears = new ArrayList<>();
        List<FarmAction> harvestUpgrades = new ArrayList<>();
        List<FarmAction> lowStatClears = new ArrayList<>();
        for (CropPlotState c : crossSlots) {
            if (!c.isEmpty()) {
                if (!cropIdMatches(c.cropId, targetCropId) || c.growth > targetGrowth + 1) {
                    FarmAction act = new FarmAction(ActionType.CLEAR_UNWANTED_CROP, c.pos, c.cropId,
                            RtsI18n.zhEn("清除非目标/高杂草风险子代 ", "Clearing off-target / weed-risk offspring ")
                                    + c.cropId + " (Gr=" + c.growth + ")");
                    if (playerFeet == null) return act;
                    dangerousClears.add(act);
                    continue;
                }
                int offScore = statScore(c.growth, c.gain, c.resistance, targetGrowth, targetGain, maxResistance);
                if (offScore > weakestParentScore) {
                    if (c.mature) {
                        FarmAction act = new FarmAction(ActionType.HARVEST_UPGRADE_PARENT, c.pos, targetCropId,
                                RtsI18n.zhEn(
                                        "收获高属性子代 (" + c.growth + "/" + c.gain + "/" + c.resistance + ") 替换最弱亲本 @" + weakestParentPos,
                                        "Harvesting upgraded offspring (" + c.growth + "/" + c.gain + "/" + c.resistance + ") to replace weakest parent @" + weakestParentPos));
                        if (playerFeet == null) return act;
                        harvestUpgrades.add(act);
                    }
                    continue; // Promising offspring still growing -> protect it!
                } else {
                    FarmAction act = new FarmAction(ActionType.CLEAR_UNWANTED_CROP, c.pos, c.cropId,
                            RtsI18n.zhEn("淘汰低属性子代 (", "Culling lower-stat offspring (")
                                    + c.growth + "/" + c.gain + "/" + c.resistance + ")");
                    if (playerFeet == null) return act;
                    lowStatClears.add(act);
                }
            }
        }
        if (!dangerousClears.isEmpty()) return pickNearestAction(dangerousClears, playerFeet);
        if (!harvestUpgrades.isEmpty()) return pickNearestAction(harvestUpgrades, playerFeet);
        if (!lowStatClears.isEmpty()) return pickNearestAction(lowStatClears, playerFeet);

        // 2. If any parent slot is empty and we have a seed available to plant, plant our best matching seed!
        boolean canPlantTarget = (plantableSeedsAvailable == null) || setContainsNorm(plantableSeedsAvailable, targetCropId);
        List<FarmAction> extraCrossOnParent = new ArrayList<>();
        List<FarmAction> plantParentActs = new ArrayList<>();
        for (CropPlotState p : parentSlots) {
            if (p.isEmpty() && p.crossCrop) {
                FarmAction act = new FarmAction(ActionType.CLEAR_WRONG_PARENT, p.pos, targetCropId,
                        RtsI18n.zhEn("拆除亲本位多余双层架 @", "Removing extra cross-sticks on parent slot @") + p.pos);
                if (playerFeet == null) return act;
                extraCrossOnParent.add(act);
            } else if (p.isEmpty() && !p.crossCrop && canPlantTarget) {
                FarmAction act = new FarmAction(ActionType.PLANT_PARENT_SEED, p.pos, targetCropId,
                        RtsI18n.zhEn("补种亲本 ", "Planting parent ") + targetCropId + " @" + p.pos);
                if (playerFeet == null) return act;
                plantParentActs.add(act);
            }
        }
        if (!extraCrossOnParent.isEmpty()) return pickNearestAction(extraCrossOnParent, playerFeet);
        if (!plantParentActs.isEmpty()) return pickNearestAction(plantParentActs, playerFeet);

        // 3. If player already carries a stronger seed bag in inventory than the weakest planted parent, replace it!
        if (emptyParentCount == 0 && weakestParentPos != null && bestHeldTargetStatScore > weakestParentScore) {
            return new FarmAction(ActionType.REPLACE_WEAKEST_PARENT, weakestParentPos, targetCropId,
                    RtsI18n.zhEn(
                            "铲除最弱亲本 @" + weakestParentPos + " 以换种背包中的高属性种子",
                            "Clearing weakest parent @" + weakestParentPos + " to plant upgraded seed from inventory"));
        }

        // 4. Place double cross-sticks ONLY on cross slots that have >= 2 breedable/mature adjacent target parents!
        List<FarmAction> crossStickActs = new ArrayList<>();
        for (CropPlotState c : crossSlots) {
            if (c.isEmpty() && !c.crossCrop) {
                int breedableAdj = countBreedableNeighborsMatching(byPos, c.pos, targetCropId);
                if (breedableAdj >= 2) {
                    FarmAction act = new FarmAction(ActionType.PLACE_CROSS_STICKS, c.pos, targetCropId,
                            RtsI18n.zhEn("放置双层杂交架 @", "Placing double cross-sticks @") + c.pos);
                    if (playerFeet == null) return act;
                    crossStickActs.add(act);
                }
            }
        }
        if (!crossStickActs.isEmpty()) return pickNearestAction(crossStickActs, playerFeet);

        return new FarmAction(ActionType.WAIT_GROWTH, null, targetCropId,
                RtsI18n.zhEn("等待作物杂交与成熟...", "Waiting for crops to crossbreed & mature..."));
    }

    private static FarmAction computeAutoMutateAction(List<CropPlotState> parentSlots,
                                                      List<CropPlotState> crossSlots,
                                                      List<BlockPos3> parentPositions,
                                                      List<BlockPos3> crossPositions,
                                                      Map<BlockPos3, CropPlotState> byPos,
                                                      String stepTarget,
                                                      List<String> requiredParents,
                                                      boolean targetAlreadyOwnedInInv,
                                                      Set<String> plantableSeedsAvailable,
                                                      BlockPos3 playerFeet) {
        if (targetAlreadyOwnedInInv && (requiredParents == null || requiredParents.isEmpty())) {
            return new FarmAction(ActionType.GOAL_COMPLETED, null, stepTarget,
                    RtsI18n.zhEn("突变培育完成！已持有目标作物: ", "Mutation complete! Obtained target crop: ") + stepTarget);
        }

        // 1a. ALWAYS prioritize harvesting any MATURE target mutation on cross slots first!
        List<FarmAction> matureTargets = new ArrayList<>();
        for (CropPlotState c : crossSlots) {
            if (!c.isEmpty() && cropIdMatches(c.cropId, stepTarget) && c.mature) {
                matureTargets.add(new FarmAction(ActionType.HARVEST_TARGET_MUTATION, c.pos, stepTarget,
                        RtsI18n.zhEn("突变成功！收获目标作物 ", "Mutation succeeded! Harvesting target crop ")
                                + stepTarget + " @" + c.pos));
            }
        }
        if (!matureTargets.isEmpty()) {
            return pickNearestAction(matureTargets, playerFeet);
        }

        // 1b. Clear non-target offspring on cross slots (while protecting growing immature targets!)
        List<FarmAction> unwantedCross = new ArrayList<>();
        for (CropPlotState c : crossSlots) {
            if (!c.isEmpty() && !cropIdMatches(c.cropId, stepTarget)) {
                unwantedCross.add(new FarmAction(ActionType.CLEAR_UNWANTED_CROP, c.pos, c.cropId,
                        RtsI18n.zhEn("清理非目标杂交产物 ", "Clearing non-target crossbreed ") + c.cropId + " @" + c.pos));
            }
        }
        if (!unwantedCross.isEmpty()) {
            return pickNearestAction(unwantedCross, playerFeet);
        }

        // 2. Assign exact graph-colored parent roles (2-parent x&1 striping, 3/4-parent '+' hub layout)
        Map<BlockPos3, String> desiredRoles = assignParentRoles(parentPositions, crossPositions, requiredParents);

        // Verify at least one cross-slot can physically cover all required parents for 3/4-parent mutations
        Set<String> distinctReqNorm = new LinkedHashSet<>();
        if (requiredParents != null) {
            for (String rp : requiredParents) {
                if (rp != null && !rp.trim().isEmpty()) distinctReqNorm.add(normalizeId(rp));
            }
        }
        if (distinctReqNorm.size() >= 3) {
            boolean anyHubPossible = false;
            for (BlockPos3 cp : crossPositions) {
                if (coversAllDesiredRoles(cp, desiredRoles, distinctReqNorm)) {
                    anyHubPossible = true;
                    break;
                }
            }
            if (!anyHubPossible) {
                return new FarmAction(ActionType.WAIT_GROWTH, null, stepTarget,
                        RtsI18n.zhEn(
                                "当前农田尺寸不足以同时相邻 " + distinctReqNorm.size() + " 种亲本（请划定至少 5x5 区域）",
                                "Farm size too small for " + distinctReqNorm.size() + " adjacent parents (designate at least a 5x5 zone)"));
            }
        }

        // 3. Ensure every parent slot matches its assigned parent role (clear old/wrong parents when advancing stages!)
        if (!desiredRoles.isEmpty()) {
            List<FarmAction> clearWrongParents = new ArrayList<>();
            for (CropPlotState p : parentSlots) {
                String wantParent = desiredRoles.get(p.pos);
                if (wantParent == null || wantParent.isEmpty()) continue;
                boolean haveWantSeed = (plantableSeedsAvailable == null) || setContainsNorm(plantableSeedsAvailable, wantParent);
                if (!p.isEmpty() && !cropIdMatches(p.cropId, wantParent)) {
                    // Only clear an old parent if we actually have the replacement seed (or at least keep non-blocking)
                    if (haveWantSeed) {
                        clearWrongParents.add(new FarmAction(ActionType.CLEAR_WRONG_PARENT, p.pos, wantParent,
                                RtsI18n.zhEn(
                                        "清理旧亲本 " + p.cropId + " -> 准备换种 " + wantParent + " @" + p.pos,
                                        "Clearing old parent " + p.cropId + " -> planting " + wantParent + " @" + p.pos)));
                    }
                } else if (p.isEmpty() && p.crossCrop) {
                    clearWrongParents.add(new FarmAction(ActionType.CLEAR_WRONG_PARENT, p.pos, wantParent,
                            RtsI18n.zhEn(
                                    "拆除亲本位双层架以便种植 " + wantParent + " @" + p.pos,
                                    "Removing cross-sticks on parent slot to plant " + wantParent + " @" + p.pos)));
                }
            }
            if (!clearWrongParents.isEmpty()) {
                return pickNearestAction(clearWrongParents, playerFeet);
            }

            List<FarmAction> plantParents = new ArrayList<>();
            for (CropPlotState p : parentSlots) {
                String wantParent = desiredRoles.get(p.pos);
                if (wantParent == null || wantParent.isEmpty()) continue;
                boolean haveWantSeed = (plantableSeedsAvailable == null) || setContainsNorm(plantableSeedsAvailable, wantParent);
                if (p.isEmpty() && !p.crossCrop && haveWantSeed) {
                    plantParents.add(new FarmAction(ActionType.PLANT_PARENT_SEED, p.pos, wantParent,
                            RtsI18n.zhEn("种植突变亲本 ", "Planting mutation parent ") + wantParent + " @" + p.pos));
                }
            }
            if (!plantParents.isEmpty()) {
                return pickNearestAction(plantParents, playerFeet);
            }
        }

        // 4. Anti-weed cross-stick placement: ONLY place double cross-sticks on cross-slots whose adjacent
        //    breedable/mature parents actually cover ALL required distinct parents (or >= 2 for same-species)!
        List<FarmAction> placeCrossSticks = new ArrayList<>();
        for (CropPlotState c : crossSlots) {
            if (c.isEmpty() && !c.crossCrop) {
                if (crossSlotHasReadyParents(byPos, c.pos, requiredParents, distinctReqNorm)) {
                    placeCrossSticks.add(new FarmAction(ActionType.PLACE_CROSS_STICKS, c.pos, stepTarget,
                            RtsI18n.zhEn("亲本就绪，放置双层突变杂交架 @", "Parents ready; placing double cross-sticks @") + c.pos));
                }
            }
        }
        if (!placeCrossSticks.isEmpty()) {
            return pickNearestAction(placeCrossSticks, playerFeet);
        }

        return new FarmAction(ActionType.WAIT_GROWTH, null, stepTarget,
                RtsI18n.zhEn("等待突变亲本成熟与杂交 (", "Waiting for mutation parents to mature & crossbreed (")
                        + String.join(" + ", requiredParents) + " -> " + stepTarget + ")...");
    }

    private static boolean setContainsNorm(Set<String> set, String cropId) {
        if (set == null || cropId == null || cropId.isEmpty()) return false;
        String norm = normalizeId(cropId);
        for (String s : set) {
            if (normalizeId(s).equals(norm)) return true;
        }
        return false;
    }

    private static int detectBestParentParity(List<CropPlotState> plots,
                                              Map<BlockPos3, CropPlotState> byPos,
                                              List<String> requiredParents) {
        int evenPlanted = 0;
        int oddPlanted = 0;
        for (CropPlotState p : plots) {
            if (!p.isEmpty() && !p.weed) {
                if (((p.pos.x + p.pos.z) & 1) == 0) evenPlanted++;
                else oddPlanted++;
            }
        }
        if (evenPlanted != oddPlanted) {
            return (oddPlanted > evenPlanted) ? 1 : 0;
        }
        // Fresh empty farm: for 3/4-parent mutations, pick whichever parity yields MORE cross-slots with >= 3/4 neighbors!
        int reqCount = (requiredParents != null) ? requiredParents.size() : 2;
        int scoreEvenParents = scoreCrossHubsForParentParity(plots, byPos, 0, Math.max(2, reqCount));
        int scoreOddParents = scoreCrossHubsForParentParity(plots, byPos, 1, Math.max(2, reqCount));
        return (scoreOddParents > scoreEvenParents) ? 1 : 0;
    }

    private static int scoreCrossHubsForParentParity(List<CropPlotState> plots,
                                                     Map<BlockPos3, CropPlotState> byPos,
                                                     int parentParity,
                                                     int minNeighbors) {
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
        int hubs = 0;
        for (CropPlotState p : plots) {
            if (((p.pos.x + p.pos.z) & 1) == parentParity) continue; // only score cross-slots
            int adj = 0;
            for (int[] d : dirs) {
                if (byPos.containsKey(new BlockPos3(p.pos.x + d[0], p.pos.y, p.pos.z + d[1]))) adj++;
            }
            if (adj >= minNeighbors) hubs++;
        }
        return hubs;
    }

    private static int countBreedableNeighborsMatching(Map<BlockPos3, CropPlotState> byPos, BlockPos3 pos, String cropId) {
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
        int count = 0;
        for (int[] d : dirs) {
            CropPlotState nb = byPos.get(new BlockPos3(pos.x + d[0], pos.y, pos.z + d[1]));
            if (nb != null && !nb.isEmpty() && !nb.weed && !nb.sick && nb.canBreed && cropIdMatches(nb.cropId, cropId)) {
                count++;
            }
        }
        return count;
    }

    private static boolean coversAllDesiredRoles(BlockPos3 crossPos,
                                                 Map<BlockPos3, String> desiredRoles,
                                                 Set<String> distinctReqNorm) {
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
        Set<String> seen = new HashSet<>();
        for (int[] d : dirs) {
            String role = desiredRoles.get(new BlockPos3(crossPos.x + d[0], crossPos.y, crossPos.z + d[1]));
            if (role != null) seen.add(normalizeId(role));
        }
        return seen.containsAll(distinctReqNorm);
    }

    private static boolean crossSlotHasReadyParents(Map<BlockPos3, CropPlotState> byPos,
                                                    BlockPos3 crossPos,
                                                    List<String> requiredParents,
                                                    Set<String> distinctReqNorm) {
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
        int totalBreedable = 0;
        Map<String, Integer> readyCounts = new HashMap<>();
        for (int[] d : dirs) {
            CropPlotState nb = byPos.get(new BlockPos3(crossPos.x + d[0], crossPos.y, crossPos.z + d[1]));
            if (nb != null && !nb.isEmpty() && !nb.weed && !nb.sick && nb.canBreed) {
                totalBreedable++;
                readyCounts.merge(normalizeId(nb.cropId), 1, Integer::sum);
            }
        }
        if (requiredParents == null || requiredParents.isEmpty()) {
            return totalBreedable >= 2;
        }
        // Count multiplicity needed for each parent (handles both A+B and A+A self-mutations!)
        Map<String, Integer> neededCounts = new HashMap<>();
        for (String rp : requiredParents) {
            if (rp != null && !rp.trim().isEmpty()) {
                neededCounts.merge(normalizeId(rp), 1, Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> req : neededCounts.entrySet()) {
            if (readyCounts.getOrDefault(req.getKey(), 0) < req.getValue()) {
                return false;
            }
        }
        return totalBreedable >= 2;
    }
}
