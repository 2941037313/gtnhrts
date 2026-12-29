package com.rtsforeman.legacy.features.bees;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯确定性 Forestry / ExtraBees / MagicBees / Gendustry 蜜蜂繁育与遗传规划器（第 10 项功能）。
 *
 * <p>按突变概率加权求解最优多步突变路径，并挑选最优公主蜂 + 雄蜂组合，
 * 以触发目标物种突变或将杂交个体提纯为 100% 纯种配对。</p>
 */
public final class BeeBreedingPlanner {
    private static final int[][] DIRS6 = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    public static final class BeeMutationEdge {
        public final String parentA;
        public final String parentB;
        public final String resultSpecies;
        public final float baseChance;
        public final List<String> conditions;

        public BeeMutationEdge(String parentA, String parentB, String resultSpecies,
                               float baseChance, List<String> conditions) {
            this.parentA = parentA;
            this.parentB = parentB;
            this.resultSpecies = resultSpecies;
            this.baseChance = Math.max(0.01F, baseChance);
            this.conditions = conditions == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(conditions));
        }
    }

    public static final class BeeCandidate {
        public final int slotIndex;
        public final boolean princess;
        public final boolean queen;
        public final String primarySpecies;
        public final String secondarySpecies;
        public final boolean analyzed;
        public final int fertility;

        public BeeCandidate(int slotIndex, boolean princess, boolean queen,
                            String primarySpecies, String secondarySpecies,
                            boolean analyzed, int fertility) {
            this.slotIndex = slotIndex;
            this.princess = princess;
            this.queen = queen;
            this.primarySpecies = primarySpecies != null ? primarySpecies : "";
            this.secondarySpecies = secondarySpecies != null ? secondarySpecies : "";
            this.analyzed = analyzed;
            this.fertility = Math.max(1, fertility);
        }

        public boolean isPure(String species) {
            return primarySpecies.equalsIgnoreCase(species) && secondarySpecies.equalsIgnoreCase(species);
        }

        public boolean carries(String species) {
            return primarySpecies.equalsIgnoreCase(species) || secondarySpecies.equalsIgnoreCase(species);
        }
    }

    public static final class PairChoice {
        public final BeeCandidate princess;
        public final BeeCandidate drone;
        public final boolean purifyingTarget;
        public final int score;

        public PairChoice(BeeCandidate princess, BeeCandidate drone, boolean purifyingTarget, int score) {
            this.princess = princess;
            this.drone = drone;
            this.purifyingTarget = purifyingTarget;
            this.score = score;
        }
    }

    private BeeBreedingPlanner() {}

    /**
     * 在所有已注册的 Forestry / ExtraBees / MagicBees / GTNH 突变关系中，
     * 计算从已拥有物种 {@code ownedSpecies} 到目标物种 {@code targetSpecies} 概率最高的最短多步繁育链。
     */
    public static List<BeeMutationEdge> planBreedingPath(Set<String> ownedSpecies,
                                                         String targetSpecies,
                                                         List<BeeMutationEdge> mutations) {
        if (targetSpecies == null || targetSpecies.isEmpty() || mutations == null) return Collections.emptyList();
        Map<String, Double> bestCost = new HashMap<>();
        Map<String, BeeMutationEdge> bestEdge = new HashMap<>();
        Set<String> baseSet = new HashSet<>();
        if (ownedSpecies != null) {
            for (String s : ownedSpecies) {
                if (s != null) {
                    String k = s.toLowerCase();
                    baseSet.add(k);
                    bestCost.put(k, 0.0D);
                }
            }
        }
        String targetKey = targetSpecies.toLowerCase();
        if (baseSet.contains(targetKey)) return Collections.emptyList();

        // 在双亲蜜蜂突变超图上执行 Bellman-Ford 动态松弛寻优
        for (int iter = 0; iter < 40; iter++) {
            boolean improved = false;
            for (BeeMutationEdge m : mutations) {
                if (m == null || m.parentA == null || m.parentB == null || m.resultSpecies == null) continue;
                String a = m.parentA.toLowerCase();
                String b = m.parentB.toLowerCase();
                String r = m.resultSpecies.toLowerCase();
                Double ca = bestCost.get(a);
                Double cb = bestCost.get(b);
                if (ca == null || cb == null) continue;
                int chancePct = Math.max(1, normalizeChancePercent(m.baseChance));
                double stepPenalty = 10.0D + (100.0D / chancePct) + m.conditions.size() * 3.0D;
                double candCost = Math.max(ca, cb) + Math.min(ca, cb) * 0.25D + stepPenalty;
                if (candCost + 1e-6 < bestCost.getOrDefault(r, Double.MAX_VALUE)) {
                    bestCost.put(r, candCost);
                    bestEdge.put(r, m);
                    improved = true;
                }
            }
            if (!improved) break;
        }
        if (!bestCost.containsKey(targetKey)) return Collections.emptyList();

        List<BeeMutationEdge> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        collectPath(targetKey, baseSet, bestEdge, visited, ordered);
        return ordered;
    }

    private static void collectPath(String sp, Set<String> baseSet,
                                    Map<String, BeeMutationEdge> bestEdge,
                                    Set<String> visited, List<BeeMutationEdge> out) {
        if (baseSet.contains(sp) || !visited.add(sp)) return;
        BeeMutationEdge edge = bestEdge.get(sp);
        if (edge == null) return;
        collectPath(edge.parentA.toLowerCase(), baseSet, bestEdge, visited, out);
        collectPath(edge.parentB.toLowerCase(), baseSet, bestEdge, visited, out);
        out.add(edge);
    }

    /**
     * 挑选数学期望最优的公主蜂 + 雄蜂配对：若已携带目标基因则优先将杂交种提纯为纯种系，
     * 否则最大化 {@code parentA + parentB -> targetSpecies} 的跨物种突变概率。
     */
    public static PairChoice chooseBestPair(List<BeeCandidate> available,
                                            String parentA,
                                            String parentB,
                                            String targetSpecies) {
        if (available == null || available.isEmpty()) return null;
        List<BeeCandidate> princesses = new ArrayList<>();
        List<BeeCandidate> drones = new ArrayList<>();
        for (BeeCandidate b : available) {
            if (b.princess && !b.queen) princesses.add(b);
            else if (!b.princess && !b.queen) drones.add(b);
        }
        if (princesses.isEmpty() || drones.isEmpty()) return null;

        PairChoice best = null;
        for (BeeCandidate p : princesses) {
            for (BeeCandidate d : drones) {
                int score = 0;
                boolean purifying = false;

                // 优先级 1：若已有个体携带 targetSpecies 基因 -> 优先提纯为 Target/Target 纯种！
                int targetAlleles = countAlleles(p, targetSpecies) + countAlleles(d, targetSpecies);
                if (targetSpecies != null && !targetSpecies.isEmpty() && targetAlleles > 0) {
                    purifying = true;
                    score = 1000 + targetAlleles * 250;
                    if (p.isPure(targetSpecies) && d.isPure(targetSpecies)) {
                        score += 500; // 维持纯种种群繁衍！
                    }
                } else if (parentA != null && parentB != null) {
                    // 优先级 2：最大化 parentA 与 parentB 之间的跨物种突变概率
                    boolean pA_dB = p.carries(parentA) && d.carries(parentB);
                    boolean pB_dA = p.carries(parentB) && d.carries(parentA);
                    if (pA_dB || pB_dA) {
                        score = 400;
                        if ((p.isPure(parentA) && d.isPure(parentB)) || (p.isPure(parentB) && d.isPure(parentA))) {
                            score += 300; // 4/4 纯合双亲等位基因 = 触发 100% 基础突变检定概率！
                        } else {
                            int matchCount = (pA_dB ? countAlleles(p, parentA) + countAlleles(d, parentB) : 0)
                                    + (pB_dA ? countAlleles(p, parentB) + countAlleles(d, parentA) : 0);
                            score += matchCount * 45;
                        }
                    } else {
                        continue; // 无关蜜蜂
                    }
                } else {
                    continue; // 目标物种不可达且当前未携带相关基因 -> 绝不胡乱杂交无关蜜蜂！
                }
                score += Math.min(4, p.fertility) * 15 + Math.min(4, d.fertility) * 15;
                if (best == null || score > best.score) {
                    best = new PairChoice(p, d, purifying, score);
                }
            }
        }
        return best;
    }

    /**
     * 当 {@code queenSlot} 中已放入公主蜂 {@code loadedPrincess} 时构建候选池：
     * 将容器候选个体严格过滤为仅雄蜂（{@code !b.princess && !b.queen}），防止玩家背包中的其他公主蜂
     * 劫持 {@link #chooseBestPair} 的配对结果。
     */
    public static List<BeeCandidate> buildDroneOnlyPoolForLoadedPrincess(BeeCandidate loadedPrincess,
                                                                         Collection<BeeCandidate> containerCandidates) {
        if (loadedPrincess == null || !loadedPrincess.princess || loadedPrincess.queen) {
            return Collections.emptyList();
        }
        List<BeeCandidate> pool = new ArrayList<>();
        pool.add(loadedPrincess);
        if (containerCandidates != null) {
            for (BeeCandidate b : containerCandidates) {
                if (b != null && !b.princess && !b.queen) {
                    pool.add(b);
                }
            }
        }
        return pool;
    }

    /** 收集候选池 {@code pool} 中所有已拥有的显性（主）与隐性（副）蜜蜂物种。 */
    public static Set<String> collectOwnedSpeciesFromPool(Collection<BeeCandidate> pool) {
        Set<String> owned = new HashSet<>();
        if (pool == null) return owned;
        for (BeeCandidate b : pool) {
            if (b == null) continue;
            if (!b.primarySpecies.isEmpty()) owned.add(b.primarySpecies);
            if (!b.secondarySpecies.isEmpty()) owned.add(b.secondarySpecies);
        }
        return owned;
    }

    /**
     * 对 3x3x3 的 Forestry 大型蜂箱（Alveary）多方块簇去重，使全部 27 个组成方块 {@code TileAlveary*}
     * 折叠为单个可交互的外部表面方块（绝不选中深埋在 {@code +1,+1,+1} 处的内部核心方块）。
     */
    public static List<BlockPos3> deduplicateAlvearyClusters(Collection<BlockPos3> alvearyPositions,
                                                             BlockPos3 referencePos) {
        if (alvearyPositions == null || alvearyPositions.isEmpty()) {
            return Collections.emptyList();
        }
        List<BlockPos3> sorted = new ArrayList<>(new LinkedHashSet<>(alvearyPositions));
        sorted.sort(Comparator.comparingInt((BlockPos3 p) -> p.x)
                .thenComparingInt(p -> p.y)
                .thenComparingInt(p -> p.z));
        Set<BlockPos3> remaining = new LinkedHashSet<>(sorted);
        List<BlockPos3> representatives = new ArrayList<>();

        while (!remaining.isEmpty()) {
            BlockPos3 seed = remaining.iterator().next();
            remaining.remove(seed);
            List<BlockPos3> cluster = new ArrayList<>();
            cluster.add(seed);
            int minX = seed.x, maxX = seed.x;
            int minY = seed.y, maxY = seed.y;
            int minZ = seed.z, maxZ = seed.z;

            ArrayDeque<BlockPos3> queue = new ArrayDeque<>();
            queue.add(seed);
            while (!queue.isEmpty()) {
                BlockPos3 cur = queue.poll();
                for (int[] d : DIRS6) {
                    BlockPos3 nb = new BlockPos3(cur.x + d[0], cur.y + d[1], cur.z + d[2]);
                    if (!remaining.contains(nb)) continue;
                    int nMinX = Math.min(minX, nb.x), nMaxX = Math.max(maxX, nb.x);
                    int nMinY = Math.min(minY, nb.y), nMaxY = Math.max(maxY, nb.y);
                    int nMinZ = Math.min(minZ, nb.z), nMaxZ = Math.max(maxZ, nb.z);
                    if (nMaxX - nMinX >= 3 || nMaxY - nMinY >= 4 || nMaxZ - nMinZ >= 3) {
                        continue;
                    }
                    remaining.remove(nb);
                    minX = nMinX; maxX = nMaxX;
                    minY = nMinY; maxY = nMaxY;
                    minZ = nMinZ; maxZ = nMaxZ;
                    cluster.add(nb);
                    queue.add(nb);
                }
            }

            Set<BlockPos3> clusterSet = new HashSet<>(cluster);
            final int cMinY = minY;
            BlockPos3 best = null;
            double bestScore = Double.MAX_VALUE;
            for (BlockPos3 cand : cluster) {
                int adjInCluster = 0;
                int horizExposedFaces = 0;
                for (int[] d : DIRS6) {
                    BlockPos3 nb = new BlockPos3(cand.x + d[0], cand.y + d[1], cand.z + d[2]);
                    if (clusterSet.contains(nb)) {
                        adjInCluster++;
                    } else if (d[1] == 0) {
                        horizExposedFaces++;
                    }
                }
                if (adjInCluster >= 6 && cluster.size() > 1) {
                    continue; // 严格跳过深埋在 3x3x3 中心的核心方块！
                }
                double distTerm = referencePos != null ? cand.distSq(referencePos) : 0.0D;
                // 优先选择齐腰/平视高度的侧壁方块面（y == minY 或 minY + 1，且水平暴露面数 horizExposedFaces > 0）
                double heightPenalty = (cand.y > cMinY + 1) ? 25.0D : 0.0D;
                double sideBonus = (horizExposedFaces > 0) ? 0.0D : 50.0D;
                double sc = distTerm + heightPenalty + sideBonus;
                if (best == null || sc < bestScore) {
                    bestScore = sc;
                    best = cand;
                }
            }
            representatives.add(best != null ? best : seed);
        }
        return representatives;
    }

    /**
     * 挑选距离玩家脚部 {@code playerFeet} 最近且冷却完毕的蜂箱，消除按 {@code HashMap} 桶顺序来回折返奔跑的问题。
     */
    public static BlockPos3 selectNearestReadyApiary(List<BlockPos3> apiaries,
                                                     Map<BlockPos3, Long> cooldownUntilMs,
                                                     long nowMs,
                                                     BlockPos3 playerFeet) {
        if (apiaries == null || apiaries.isEmpty()) return null;
        BlockPos3 best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (BlockPos3 pos : apiaries) {
            if (pos == null) continue;
            long until = cooldownUntilMs != null ? cooldownUntilMs.getOrDefault(pos, 0L) : 0L;
            if (nowMs < until) continue;
            double dSq = playerFeet != null ? pos.distSq(playerFeet) : 0.0D;
            if (best == null || dSq < bestDistSq) {
                bestDistSq = dSq;
                best = pos;
            }
        }
        return best;
    }

    private static int countAlleles(BeeCandidate b, String species) {
        if (b == null || species == null || species.isEmpty()) return 0;
        int c = 0;
        if (b.primarySpecies.equalsIgnoreCase(species)) c++;
        if (b.secondarySpecies.equalsIgnoreCase(species)) c++;
        return c;
    }

    /** Forestry 的 IMutation.getBaseChance() 返回 0..100（归一化图中为 0..1），此处安全统一归一化为 0..100%。 */
    public static int normalizeChancePercent(float rawChance) {
        if (Float.isNaN(rawChance) || rawChance <= 0.0f) return 0;
        if (rawChance <= 1.0f) return Math.max(1, Math.min(100, Math.round(rawChance * 100.0f)));
        return Math.max(1, Math.min(100, Math.round(rawChance)));
    }
}
