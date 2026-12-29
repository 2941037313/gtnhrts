package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;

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
 * 纯确定性的 CropsNH 自动杂交育种、三维属性升级与多步自动突变规划器。
 *
 * <p>核心能力：
 * <ul>
 *   <li>同时覆盖 2/3/4 亲本确定性突变与 {@code IMutationPool} 突变池的多步最短跳数 BFS 搜索；</li>
 *   <li>图着色亲本排布（双亲 {@code x & 1} 条纹保证任意网格上 100% 的杂交位覆盖；
 *       三亲/四亲 {@code +} 十字枢纽分配保证每个活跃杂交位同时邻接全部 3 或 4 种不同亲本）；</li>
 *   <li>防杂草繁育就绪门控（仅当相邻亲本达到可杂交阶段后才插上双层杂交架）；</li>
 *   <li>突变阶段推进时自动清理旧亲本，三维属性升级期间自动替换场上最弱亲本。</li>
 * </ul>
 * 与 Minecraft 运行时 100% 解耦，支持严格的无头 JUnit 单元测试。</p>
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
        RESTORE_PARENT_STICK,
        PLACE_CROSS_STICKS,
        HARVEST_UPGRADE_PARENT,
        HARVEST_TARGET_MUTATION,
        PLANT_PARENT_SEED,
        GOAL_COMPLETED,
        WAIT_GROWTH
    }

    /** 单步确定性（2、3 或 4 亲本）或基于突变池的 CropsNH 突变步骤定义。 */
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
            if (poolMutation && parents.size() == 2 && parents.get(0).equals(parents.get(1))) {
                return "概率突变 · " + parents.get(0) + " × 2 株 -> " + outputCrop;
            }
            return String.join(" + ", parents) + " -> " + outputCrop
                    + (poolMutation ? (" [概率突变·" + poolName + "]") : "");
        }
    }

    /** CropsNH {@code IMutationPool} 突变池：池内两株亲本杂交（可以同种），均有机会突变为池内任意其他成员。 */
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
        public final String cropId; // 若为空作物架则为 null
        public final int growth;
        public final int gain;
        public final int resistance;
        public final boolean mature;
        public final boolean crossCrop;
        public final boolean weed;
        /** 当已种植作物达到 CropsNH 杂交繁育生长阈值（或已成熟）时为 true。 */
        public final boolean canBreed;
        /** 该作物架 TileEntity 上同步到客户端的 CropsNH 肥力储量（0..100）。 */
        public final int fertilizerStorage;
        public final int waterStorage;
        /** 当该植株感染 CropsNH 病害（生长速率归零）且需要喷洒植物治疗剂或拔除重置时为 true。 */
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
            this(pos,cropId,growth,gain,resistance,mature,crossCrop,weed,canBreed,fertilizerStorage,sick,0);
        }

        public CropPlotState(BlockPos3 pos, String cropId, int growth, int gain, int resistance,
                             boolean mature, boolean crossCrop, boolean weed, boolean canBreed,
                             int fertilizerStorage, boolean sick, int waterStorage) {
            this.waterStorage = Math.max(0,waterStorage);
            this.pos = pos;
            this.cropId = cropId;
            this.growth = growth;
            this.gain = gain;
            this.resistance = resistance;
            this.mature = mature;
            this.crossCrop = crossCrop;
            this.weed = weed;
            this.canBreed = canBreed;
            this.fertilizerStorage = Math.max(0, fertilizerStorage);
            this.sick = sick;
        }

        /** 病株有时仍达到 CropsNH 的繁育阈值。只由 canBreed 决定这一刻能否参与杂交。 */
        boolean readyParent() {
            return !weed && !isEmpty() && canBreed;
        }

        boolean usablePlant() {
            return !weed && !isEmpty() && (!sick || canBreed);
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

    /** 向后兼容的仅确定性突变规划入口。 */
    public static List<CropMutationEdge> planMutationChain(Set<String> ownedCrops,
                                                           String targetCrop,
                                                           List<CropMutationEdge> allMutations) {
        return planMutationChain(ownedCrops, targetCrop, allMutations, Collections.emptyList());
    }

    /**
     * 在 CropsNH 确定性突变（2、3、4 亲本）与 {@link MutationPoolDef} 突变池上执行多步分层 BFS，
     * 求解从已拥有作物 {@code ownedCrops} 到目标作物 {@code targetCrop} 的最短繁育序列。
     *
     * <p>忽略命名空间前缀差异：{@code "bonsaioak"} 可匹配 {@code "cropsnh:bonsaioak"}。
     * 同等深度下优先选用确定性突变而非突变池随机抽取，因为确定性配方的成功概率远高于随机池。</p>
     */
    /** 用于在 {@link MutationPoolDef} 突变池内挑选最优双亲组合的可选回调（规避确定性配方冲突并最大化土壤/底块狙击效果）。 */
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
     * 横跨确定性突变与突变池的多步分层 BFS 搜索。
     *
     * <p>在 BFS 扩展期间，{@code cropGrowableFilter}（若提供）以 O(1) 记忆化开销过滤掉缺少生长条件的池成员；
     * 而开销较高的 {@code poolPairSelector} 环境狙击评分严格推迟到最终提取出的祖先链上执行
     * （仅评估 1..6 步真实路径，而非 150+ 个无关突变池成员）。</p>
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

        // 分层 BFS：每一波扩展解锁多繁殖 1 代即可到达的新作物
        Set<String> known = new LinkedHashSet<>(ownedNorm);
        Map<String, CropMutationEdge> producedBy = new HashMap<>();
        Map<String, PoolDiscoveryContext> poolContexts = new HashMap<>();
        Map<String, Boolean> growableMemo = cropGrowableFilter != null ? new HashMap<>() : null;

        List<CropMutationEdge> detList = deterministicMutations != null ? deterministicMutations : Collections.emptyList();
        List<MutationPoolDef> poolList = mutationPools != null ? new ArrayList<>(mutationPools) : new ArrayList<>();
        poolList.removeIf(java.util.Objects::isNull);
        // 同一目标跨多个池时，优先展示候选较少的池，实际结果仍由服务端抽取。
        poolList.sort(java.util.Comparator.comparingInt(p -> p.members.size()));

        // 构建双亲确定性配方冲突查找表，防止突变池配对意外触发某个确定性突变配方！
        Set<String> detPairs = fixedPairs(detList);

        boolean progressed = true;
        int maxDepth = detList.size() + poolList.size() + 1;
        for (int depth = 0; depth < maxDepth && progressed && !known.contains(targetNorm); depth++) {
            progressed = false;
            Map<String, CropMutationEdge> waveDiscovered = new LinkedHashMap<>();
            Map<String, PoolDiscoveryContext> wavePoolContexts = new HashMap<>();

            // 当前深度波次第 1 轮：确定性突变（严格优先于随机突变池抽取！）
            for (CropMutationEdge edge : detList) {
                if (edge == null || edge.outputCrop.isEmpty() || edge.parents.size() < 2
                        || edge.parents.size() > 4 || edge.parents.stream().map(CropsNhPlanner::normalizeId).distinct().count() != edge.parents.size()) continue;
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

            // 当前深度波次第 2 轮：突变池（按亲本株数计算，允许同种两株）
            for (MutationPoolDef pool : poolList) {
                if (pool.members.size() < 2) continue;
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
                if (knownMembers.isEmpty()) continue;

                // 默认无冲突配对（优先选择不会撞上任何双亲确定性配方的组合！）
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

    static Set<String> fixedPairs(List<CropMutationEdge> recipes) {
        Set<String> pairs = new HashSet<>();
        if (recipes != null) for (CropMutationEdge edge : recipes) {
            if (edge != null && edge.parents.size() == 2 && !edge.poolMutation
                    && !cropIdMatches(edge.parents.get(0),edge.parents.get(1))) {
                pairs.add(pairKey(edge.parents.get(0),edge.parents.get(1)));
            }
        }
        return pairs;
    }

    static String pairKey(String first, String second) {
        String a = normalizeId(first);
        String b = normalizeId(second);
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    static List<String> pickCollisionFreePair(List<String> knownMembers, Set<String> detPairs) {
        for (int i = 0; i < knownMembers.size(); i++) {
            for (int j = i + 1; j < knownMembers.size(); j++) {
                if (!detPairs.contains(pairKey(knownMembers.get(i),knownMembers.get(j)))) {
                    return List.of(knownMembers.get(i),knownMembers.get(j));
                }
            }
        }
        return List.of(knownMembers.get(0),knownMembers.get(0));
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
        // 仅对最终通往 targetCrop 真实路径上的突变池边精化挑选最优双亲组合！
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

    /** 忽略命名空间的 CropsNH 作物 ID 匹配器（例如 "cropsnh:wheat" 可同时匹配 "cropsnh:wheat" 与 "wheat"）。 */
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

    /** 每项只计到设定的下限，超出的属性不会扣分，也不能抵消另一项的缺口。 */
    public static int statScore(int growth, int gain, int resistance,
                                int targetGrowth, int targetGain, int targetResistance) {
        return Math.min(growth, Math.max(1, targetGrowth)) * 4
                + Math.min(gain, Math.max(1, targetGain)) * 5
                + Math.min(resistance, Math.max(1, targetResistance)) * 6;
    }

    /**
     * 图着色亲本位角色分配，保证杂交位拥有完整的邻接亲本覆盖：
     * <ul>
     *   <li>单亲 {@code [A]}：所有亲本位均分配 {@code A}。</li>
     *   <li>双亲 {@code [A, B]}：位于 {@code (x, z)} 的亲本位按 {@code (x & 1) == 0 ? A : B} 分配。
     *       在任意棋盘格网格（3x3、5x5、9x9 或任意矩形）上，每个杂交位的左右水平邻居与上下垂直邻居
     *       必然具有相反的 {@code x} 奇偶性，从而保证 100% 的杂交位同时邻接 {@code A} 与 {@code B}！</li>
     *   <li>三亲或四亲 {@code [P0, P1, P2(, P3)]}：定位拥有 {@code >= N} 个正交亲本邻居的杂交位（{@code +} 十字育种枢纽），
     *       并将其正交四邻格严格分配为同时覆盖全部 {@code N} 种不同亲本！</li>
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
        // 单个杂交位的亲本按位置逐一指定，支持同一轴上的两株以及三、四亲本。
        if (crossPositions != null && crossPositions.size() == 1 && parentPositions.size() == n) {
            for (int i = 0; i < n; i++) roles.put(parentPositions.get(i), requiredParents.get(i));
            return roles;
        }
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

        // 三亲或四亲确定性突变：围绕拥有 >= n 个亲本邻居的杂交位构建「+」十字育种枢纽！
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

                // 找出当前杂交位 c 周围已分配邻居中尚未覆盖到的必需亲本种类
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
        // 将剩余未分配的亲本位按确定性顺序填满，使整片农田保持高效运转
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
     * 计算掉落种子袋上方的可行走空气格高度 Y：将落在 {@code 15/16} 格高耕地表面
     * （{@code y + 0.9375}）上的掉落物向上对齐至 {@code y + 1}，而非陷进实心耕地 {@code y}。
     */
    public static int computeSeedDropStandY(double dropPosY) {
        return (int) Math.floor(dropPosY + 0.125D);
    }

    /** 向后兼容的 7 参数重载。 */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int targetResistance) {
        return computeNextAction(mode, plots, targetCropId, requiredParents,
                targetGrowth, targetGain, targetResistance, Integer.MIN_VALUE, false, null, -1, null, null, null);
    }

    /** 支持在最高优先级 {@link ActionType} 层级内按玩家脚部距离 {@code playerFeet} 就近择优的 8 参数重载。 */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int targetResistance,
                                               BlockPos3 playerFeet) {
        return computeNextAction(mode, plots, targetCropId, requiredParents,
                targetGrowth, targetGain, targetResistance, Integer.MIN_VALUE, false, null, -1, null, null, playerFeet);
    }

    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int targetResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv) {
        return computeNextAction(mode, plots, targetCropId, requiredParents,
                targetGrowth, targetGain, targetResistance, bestHeldTargetStatScore, targetAlreadyOwnedInInv, null);
    }

    /**
     * 在 CropsNH 农田地块网格上决策当前最高优先级的下一步单步动作。
     *
     * @param bestHeldTargetStatScore 玩家背包中当前持有的匹配种子袋最高 {@link #statScore}（若无则为 {@code Integer.MIN_VALUE}），用于触发 {@link ActionType#REPLACE_WEAKEST_PARENT}
     * @param targetAlreadyOwnedInInv 在 {@code AUTO_MUTATE} 模式下，当玩家背包中已拥有 {@code targetCropId} 时为 true
     * @param plantableSeedsAvailable 当前可种植（背包 + 仓储）的作物 ID 可选集合；非 null 时若某空亲本位所需种子暂时耗尽
     *                                （例如刚突变出的中间产物目前仅种下了 1 株！），则跳过该空位以便已就绪的杂交位继续杂交扩繁！
     */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int targetResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv,
                                               Set<String> plantableSeedsAvailable) {
        return computeNextAction(mode, plots, targetCropId, requiredParents, targetGrowth, targetGain,
                targetResistance, bestHeldTargetStatScore, targetAlreadyOwnedInInv, plantableSeedsAvailable, -1);
    }

    /**
     * 支持可选锁定棋盘格奇偶性 {@code fixedParentParity}（取自 {@link CropsFarmBuilderPlanner.FarmLayout#parentParity}
     * 的 {@code 0} 或 {@code 1}，传 {@code -1} 则自动检测）的完整规划入口。锁定奇偶性可防止多个杂交位同时发芽时发生棋盘格翻转！
     */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int targetResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv,
                                               Set<String> plantableSeedsAvailable,
                                               int fixedParentParity) {
        return computeNextAction(mode, plots, targetCropId, requiredParents, targetGrowth, targetGain,
                targetResistance, bestHeldTargetStatScore, targetAlreadyOwnedInInv, plantableSeedsAvailable,
                fixedParentParity, null, null, null);
    }

    /**
     * 向后兼容的 13 参数入口（默认以 {@code playerFeet = null} 委托调用）。
     */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int targetResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv,
                                               Set<String> plantableSeedsAvailable,
                                               int fixedParentParity,
                                               List<BlockPos3> fixedParentPositions,
                                               List<BlockPos3> fixedCrossPositions) {
        return computeNextAction(mode, plots, targetCropId, requiredParents, targetGrowth, targetGain,
                targetResistance, bestHeldTargetStatScore, targetAlreadyOwnedInInv, plantableSeedsAvailable,
                fixedParentParity, fixedParentPositions, fixedCrossPositions, null);
    }

    /**
     * 支持锁定 {@code fixedParentParity}、可选不可变区域布局坐标以及 {@code playerFeet} 就近距离决胜
     * （在同一胜出 {@link ActionType} 优先级内挑选 {@code pos.distSq(playerFeet)} 最小的目标，消除跨农田折返跑）的完整规划入口。
     */
    public static FarmAction computeNextAction(Mode mode,
                                               List<CropPlotState> plots,
                                               String targetCropId,
                                               List<String> requiredParents,
                                               int targetGrowth,
                                               int targetGain,
                                               int targetResistance,
                                               int bestHeldTargetStatScore,
                                               boolean targetAlreadyOwnedInInv,
                                               Set<String> plantableSeedsAvailable,
                                               int fixedParentParity,
                                               List<BlockPos3> fixedParentPositions,
                                               List<BlockPos3> fixedCrossPositions,
                                               BlockPos3 playerFeet) {
        if (mode == Mode.IDLE || plots == null || (plots.isEmpty() && fixedParentPositions == null)) {
            return new FarmAction(ActionType.WAIT_GROWTH, null, "", "Idle");
        }

        // 优先级 1：一旦发现杂草立即最优先铲除，防止其吞噬摧毁相邻的亲本作物！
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

        // 按坐标建立地块索引，支持 O(1) 查询正交四邻格
        Map<BlockPos3, CropPlotState> byPos = new HashMap<>(plots.size() * 2);
        for (CropPlotState p : plots) {
            byPos.put(p.pos, p);
        }

        // 扫描只返回存在的架子。亲本位缺架时先恢复单层架，不能把仅存的一株当作完整布局来换代。
        if (fixedParentPositions != null && fixedCrossPositions != null && !fixedCrossPositions.isEmpty()) {
            List<String> roles = mode == Mode.STAT_LEVEL ? List.of(targetCropId) : requiredParents;
            for (var entry : assignParentRoles(fixedParentPositions, fixedCrossPositions, roles).entrySet()) {
                if (!byPos.containsKey(entry.getKey())) {
                    return new FarmAction(ActionType.RESTORE_PARENT_STICK, entry.getKey(), entry.getValue(),
                            "补放亲本作物架 @" + entry.getKey());
                }
            }
        }

        // 在 CropsFarmZone 内作业时使用锁定的布局奇偶性，确保杂交位发芽绝不会翻转亲本棋盘格！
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
                    targetGrowth, targetGain, targetResistance, bestHeldTargetStatScore,
                    plantableSeedsAvailable, playerFeet);
        }

        List<BlockPos3> roleParentPos = (fixedParentPositions != null && !fixedParentPositions.isEmpty())
                ? fixedParentPositions : parentPositions;
        List<BlockPos3> roleCrossPos = (fixedCrossPositions != null && !fixedCrossPositions.isEmpty())
                ? fixedCrossPositions : crossPositions;

        return computeAutoMutateAction(parentSlots, crossSlots, roleParentPos, roleCrossPos, byPos,
                targetCropId, requiredParents, targetAlreadyOwnedInInv, plantableSeedsAvailable, playerFeet);
    }

    /** 暴露给定地块列表所检测出的精确棋盘格亲本奇偶性的公共辅助方法。 */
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
                                                     int targetResistance,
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
                int sc = statScore(p.growth, p.gain, p.resistance, targetGrowth, targetGain, targetResistance);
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

        // 1. 按本次任务指定的品种与属性筛选子代。
        List<FarmAction> dangerousClears = new ArrayList<>();
        List<FarmAction> harvestUpgrades = new ArrayList<>();
        List<FarmAction> lowStatClears = new ArrayList<>();
        for (CropPlotState c : crossSlots) {
            if (!c.isEmpty()) {
                if (!cropIdMatches(c.cropId, targetCropId)) {
                    FarmAction act = new FarmAction(ActionType.CLEAR_UNWANTED_CROP, c.pos, c.cropId,
                            RtsI18n.zhEn("清除品种不符的子代 ", "Clearing offspring of the wrong crop ") + c.cropId);
                    if (playerFeet == null) return act;
                    dangerousClears.add(act);
                    continue;
                }
                // 即使亲本得分同样高，达标子代也要保留到成熟取种。
                if (CropBreeding.meets(c.growth, c.gain, c.resistance, targetGrowth, targetGain, targetResistance)) {
                    if (c.mature) {
                        return new FarmAction(ActionType.HARVEST_TARGET_MUTATION, c.pos, targetCropId,
                                RtsI18n.zhEn("采集达标子代种子 ", "Harvesting offspring that meets all targets ") + c.cropId);
                    }
                    continue;
                }
                int offScore = statScore(c.growth, c.gain, c.resistance, targetGrowth, targetGain, targetResistance);
                if (offScore > weakestParentScore && offScore > bestHeldTargetStatScore) {
                    if (c.mature) {
                        FarmAction act = new FarmAction(ActionType.HARVEST_UPGRADE_PARENT, c.pos, targetCropId,
                                RtsI18n.zhEn(
                                        "收获高属性子代 (" + c.growth + "/" + c.gain + "/" + c.resistance + ") 替换最弱亲本 @" + weakestParentPos,
                                        "Harvesting upgraded offspring (" + c.growth + "/" + c.gain + "/" + c.resistance + ") to replace weakest parent @" + weakestParentPos));
                        if (playerFeet == null) return act;
                        harvestUpgrades.add(act);
                    }
                    continue; // 有潜力的优质子代仍在生长中 -> 予以保护直至成熟！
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

        // 2. 若存在空亲本位且手头/库存有可播种的对应种子，则种下当前最优的匹配种子！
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

        // 3. 若玩家背包中已持有比场上最弱亲本属性分更高的种子袋，则拔除最弱亲本并换种升级！
        if (emptyParentCount == 0 && weakestParentPos != null && bestHeldTargetStatScore > weakestParentScore) {
            return new FarmAction(ActionType.REPLACE_WEAKEST_PARENT, weakestParentPos, targetCropId,
                    RtsI18n.zhEn(
                            "铲除最弱亲本 @" + weakestParentPos + " 以换种背包中的高属性种子",
                            "Clearing weakest parent @" + weakestParentPos + " to plant upgraded seed from inventory"));
        }

        // 4. 仅在至少拥有 >= 2 株可繁育/已成熟相邻目标亲本的杂交位上放置双层杂交架！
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

        // 1a. 始终最优先收获杂交位上已经【成熟】的目标突变植株！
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

        // 1b. 拔除杂交位上的非目标杂种（同时严格保护正在生长中的未成熟目标突变幼苗！）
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

        // 2. 分配精确的图着色亲本角色（双亲 x&1 条纹，三亲/四亲 '+' 十字枢纽布局）
        Map<BlockPos3, String> desiredRoles = assignParentRoles(parentPositions, crossPositions, requiredParents);

        // 校验对于三亲/四亲突变，至少存在一个杂交位在物理上能够同时邻接覆盖全部所需亲本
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

        // 3. 确保每个亲本位与所分配的亲本角色一致（推进突变阶段时自动清理旧阶段或错误的亲本！）
        if (!desiredRoles.isEmpty()) {
            List<FarmAction> clearWrongParents = new ArrayList<>();
            for (CropPlotState p : parentSlots) {
                String wantParent = desiredRoles.get(p.pos);
                if (wantParent == null || wantParent.isEmpty()) continue;
                boolean haveWantSeed = (plantableSeedsAvailable == null) || setContainsNorm(plantableSeedsAvailable, wantParent);
                if (!p.isEmpty() && !cropIdMatches(p.cropId, wantParent)) {
                    // 仅在确实拥有替换种子时才拔除旧亲本（或保持非阻塞继续推进其他就绪位）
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

        // 4. 防杂草双层杂交架放置：仅在相邻可繁育/成熟亲本已完整覆盖全部所需不同亲本
        //    （同物种自交时要求 >= 2 株）的杂交位上放置双层作物架！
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
        // 全新空农田：对于三亲/四亲突变，挑选能产生更多拥有 >= 3/4 个邻居杂交位的那种奇偶性！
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
            if (((p.pos.x + p.pos.z) & 1) == parentParity) continue; // 仅统计杂交位的覆盖得分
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
            if (nb != null && nb.readyParent() && cropIdMatches(nb.cropId, cropId)) {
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
            if (nb != null && nb.readyParent()) {
                totalBreedable++;
                readyCounts.merge(normalizeId(nb.cropId), 1, Integer::sum);
            }
        }
        if (requiredParents == null || requiredParents.isEmpty()) {
            return totalBreedable >= 2;
        }
        // 统计每种亲本所需的重复株数（同时兼容 A+B 异种杂交与 A+A 同种自交突变！）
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
