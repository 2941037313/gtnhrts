package com.rtsforeman.legacy.features.thaumcraft;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 纯确定性的神秘时代 4（Thaumcraft 4）研究台六边形网格自动解谜求解器（第 11 项功能）。
 *
 * <p>在 TC4 精确的轴向六边形坐标系与要素合成图上运行要素增强型斯坦纳树（Steiner-tree）最短路算法。
 * 严格遵守玩家当前拥有的要素储量（优先消耗充裕的基础/常见要素），并在过渡要素库存为 0 时
 * 自动规划由基础/低阶要素逐步合成所需的复合要素步骤。</p>
 */
public final class Tc4ResearchPuzzleSolver {
    /** 与 Thaumcraft 4 的 HexUtils.Hex.getNeighbour(0..5) 完全一致的轴向六边形邻格偏移量 (q, r)。 */
    public static final int[][] HEX_DIRS = {
            {0, -1}, {1, -1}, {1, 0}, {0, 1}, {-1, 1}, {-1, 0}
    };

    public static final class HexCoord {
        public final int q;
        public final int r;

        public HexCoord(int q, int r) {
            this.q = q;
            this.r = r;
        }

        public HexCoord neighbor(int dir) {
            return new HexCoord(q + HEX_DIRS[dir][0], r + HEX_DIRS[dir][1]);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof HexCoord)) return false;
            HexCoord that = (HexCoord) o;
            return q == that.q && r == that.r;
        }

        @Override
        public int hashCode() {
            return 31 * q + r;
        }

        @Override
        public String toString() {
            return q + ":" + r;
        }
    }

    public static final class AspectDef {
        public final String tag;
        public final String compA;
        public final String compB;
        public final boolean primal;

        public AspectDef(String tag, String compA, String compB) {
            this.tag = Objects.requireNonNull(tag, "tag");
            this.compA = compA;
            this.compB = compB;
            this.primal = (compA == null || compB == null);
        }
    }

    public static final class AspectGraph {
        public final Map<String, AspectDef> defs = new LinkedHashMap<>();
        private final Map<String, Set<String>> neighbors = new HashMap<>();

        public void addAspect(String tag, String compA, String compB) {
            if (tag == null || tag.isEmpty()) return;
            AspectDef def = new AspectDef(tag, compA, compB);
            defs.put(tag, def);
            neighbors.computeIfAbsent(tag, k -> new HashSet<>());
            if (!def.primal) {
                neighbors.computeIfAbsent(compA, k -> new HashSet<>()).add(tag);
                neighbors.computeIfAbsent(compB, k -> new HashSet<>()).add(tag);
                neighbors.get(tag).add(compA);
                neighbors.get(tag).add(compB);
            }
        }

        public boolean areLinked(String a, String b) {
            if (a == null || b == null) return false;
            Set<String> set = neighbors.get(a);
            return set != null && set.contains(b);
        }

        public Set<String> getLinkedAspects(String tag) {
            Set<String> s = neighbors.get(tag);
            return s != null ? s : Collections.emptySet();
        }

        public Set<String> allTags() {
            return Collections.unmodifiableSet(defs.keySet());
        }
    }

    public static final class CombineStep {
        public final String aspect1;
        public final String aspect2;
        public final String result;

        public CombineStep(String aspect1, String aspect2, String result) {
            this.aspect1 = aspect1;
            this.aspect2 = aspect2;
            this.result = result;
        }
    }

    public static final class PlaceStep {
        public final HexCoord coord;
        public final String aspectTag;

        public PlaceStep(HexCoord coord, String aspectTag) {
            this.coord = coord;
            this.aspectTag = aspectTag;
        }

        @Override
        public String toString() {
            return aspectTag + "@(" + coord.q + "," + coord.r + ")";
        }
    }

    public static final class SolveResult {
        public final boolean solved;
        public final List<CombineStep> combines;
        public final List<PlaceStep> placements;
        public final String message;

        public SolveResult(boolean solved, List<CombineStep> combines,
                           List<PlaceStep> placements, String message) {
            this.solved = solved;
            this.combines = Collections.unmodifiableList(combines);
            this.placements = Collections.unmodifiableList(placements);
            this.message = message;
        }
    }

    public static final class CombinePacketPlan {
        public final CombineStep step;
        public final boolean bonusAspect1;
        public final boolean bonusAspect2;

        public CombinePacketPlan(CombineStep step, boolean bonusAspect1, boolean bonusAspect2) {
            this.step = step;
            this.bonusAspect1 = bonusAspect1;
            this.bonusAspect2 = bonusAspect2;
        }
    }

    private static final class SearchState {
        final HexCoord coord;
        final int aspectId;
        final String aspect;
        final double cost;
        final int[] remainingPool;
        final SearchState prev;

        SearchState(HexCoord coord, int aspectId, String aspect, double cost, int[] remainingPool, SearchState prev) {
            this.coord = coord;
            this.aspectId = aspectId;
            this.aspect = aspect;
            this.cost = cost;
            this.remainingPool = remainingPool;
            this.prev = prev;
        }
    }

    private Tc4ResearchPuzzleSolver() {}

    /** 将轴向六边形坐标 {@code (q, r)} 与稠密整数 {@code aspectId} 打包为无碰撞的 64 位原始类型搜索键。 */
    public static long packStateKey(int q, int r, int aspectId) {
        return (((long) (q & 0xFFFF)) << 48)
                | (((long) (r & 0xFFFF)) << 32)
                | (aspectId & 0xFFFFFFFFL);
    }

    /** 在不修改输入映射的前提下，将玩家自身要素池 {@code playerPool} 与研究台额外要素池 {@code bonusPool} 合并为求解器总池。 */
    public static Map<String, Integer> mergeAspectPools(Map<String, Integer> playerPool,
                                                        Map<String, Integer> bonusPool) {
        Map<String, Integer> merged = new HashMap<>();
        if (playerPool != null) {
            for (Map.Entry<String, Integer> e : playerPool.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    merged.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        if (bonusPool != null) {
            for (Map.Entry<String, Integer> e : bonusPool.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    merged.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        return merged;
    }

    /**
     * 针对一系列 {@link CombineStep} 要素合成步骤，精确计算 {@code PacketAspectCombinationToServer} 所需的
     * {@code (ab1, ab2)} 研究台奖励池标志位：优先消耗玩家自身知识库 {@code playerKnowledge}，仅当某输入要素不足、
     * 必须取自 {@code TileResearchTable.bonusAspects} 时才将 {@code ab} 置为 {@code true}（严格镜像 TC4 服务端包处理逻辑）。
     */
    public static List<CombinePacketPlan> planCombinePacketFlags(List<CombineStep> combines,
                                                                 Map<String, Integer> playerPool,
                                                                 Map<String, Integer> bonusPool) {
        if (combines == null || combines.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, Integer> livePlayer = new HashMap<>();
        if (playerPool != null) livePlayer.putAll(playerPool);
        Map<String, Integer> liveBonus = new HashMap<>();
        if (bonusPool != null) liveBonus.putAll(bonusPool);

        List<CombinePacketPlan> plans = new ArrayList<>(combines.size());
        for (CombineStep cs : combines) {
            if (cs == null) continue;
            boolean ab1 = consumePlayerOrBonus(cs.aspect1, livePlayer, liveBonus);
            boolean ab2 = consumePlayerOrBonus(cs.aspect2, livePlayer, liveBonus);
            // TC4 服务端始终会将新合成出来的复合要素记入玩家自身的 playerKnowledge 池中
            livePlayer.put(cs.result, livePlayer.getOrDefault(cs.result, 0) + 1);
            plans.add(new CombinePacketPlan(cs, ab1, ab2));
        }
        return plans;
    }

    private static boolean consumePlayerOrBonus(String tag,
                                                Map<String, Integer> livePlayer,
                                                Map<String, Integer> liveBonus) {
        int p = livePlayer.getOrDefault(tag, 0);
        if (p > 0) {
            livePlayer.put(tag, p - 1);
            return false;
        }
        int b = liveBonus.getOrDefault(tag, 0);
        if (b > 0) {
            liveBonus.put(tag, b - 1);
            return true;
        }
        return false;
    }

    /**
     * 求解 Thaumcraft 4 研究笔记六边形连线谜题，将所有固定起始根要素连通为一张合法连通图。
     *
     * @param board     研究笔记上每个可放置六边形格 -> 当前已有要素标签（空格为 null）的映射
     * @param rootHexes 必须全部相互连通的固定根要素六边形坐标集合
     * @param graph     TC4 要素复合关系图
     * @param poolIn    每种要素标签的可用总数量（玩家自身要素 + 研究台奖励要素）
     */
    public static SolveResult solve(Map<HexCoord, String> board,
                                    Set<HexCoord> rootHexes,
                                    AspectGraph graph,
                                    Map<String, Integer> poolIn) {
        if (board == null || board.isEmpty() || rootHexes == null || rootHexes.size() < 2) {
            return new SolveResult(true, Collections.emptyList(), Collections.emptyList(), "Research already connected");
        }

        Map<HexCoord, String> liveBoard = new LinkedHashMap<>(board);
        Map<String, Integer> livePool = new HashMap<>();
        if (poolIn != null) livePool.putAll(poolIn);

        List<CombineStep> allCombines = new ArrayList<>();
        List<PlaceStep> allPlacements = new ArrayList<>();

        int guard = 0;
        while (guard++ < 32) {
            List<Set<HexCoord>> rootClusters = findRootClusters(liveBoard, rootHexes, graph);
            if (rootClusters.size() <= 1) {
                return new SolveResult(true, allCombines, allPlacements,
                        "Solved TC4 research in " + allPlacements.size() + " placement(s), " + allCombines.size() + " combine(s)");
            }

            // 在 (Hex, Aspect) 状态空间上运行多源 Dijkstra，以最低代价将主连通分量（cluster 0）桥接至最近的另一连通分量
            Set<HexCoord> sourceCluster = expandConnectedComponent(liveBoard, rootClusters.get(0), graph);
            Set<HexCoord> targetHexes = new HashSet<>();
            for (int i = 1; i < rootClusters.size(); i++) {
                targetHexes.addAll(expandConnectedComponent(liveBoard, rootClusters.get(i), graph));
            }

            List<PlaceStep> bridge = findCheapestAspectBridge(liveBoard, sourceCluster, targetHexes, graph, livePool);
            if (bridge == null) {
                return new SolveResult(false, allCombines, allPlacements,
                        "No valid aspect bridge found between disconnected TC4 research roots");
            }

            for (PlaceStep step : bridge) {
                if (!ensureAspectAvailable(step.aspectTag, graph, livePool, allCombines, new HashSet<>())) {
                    return new SolveResult(false, allCombines, allPlacements,
                            "Insufficient aspects to synthesize " + step.aspectTag);
                }
                livePool.put(step.aspectTag, Math.max(0, livePool.getOrDefault(step.aspectTag, 0) - 1));
                liveBoard.put(step.coord, step.aspectTag);
                allPlacements.add(step);
            }
        }

        return new SolveResult(false, allCombines, allPlacements, "Exceeded max cluster merge iterations");
    }

    private static List<PlaceStep> findCheapestAspectBridge(Map<HexCoord, String> board,
                                                            Set<HexCoord> sources,
                                                            Set<HexCoord> targets,
                                                            AspectGraph graph,
                                                            Map<String, Integer> pool) {
        // 构建稠密整数要素映射表，使搜索全程使用原始类型 long 键与轻量 int[] 库存克隆
        List<String> tags = new ArrayList<>(graph.defs.keySet());
        for (HexCoord c : board.keySet()) {
            String t = board.get(c);
            if (t != null && !graph.defs.containsKey(t) && !tags.contains(t)) {
                tags.add(t);
            }
        }
        int numAspects = tags.size();
        if (numAspects == 0) return null;

        String[] idToTag = tags.toArray(new String[0]);
        Map<String, Integer> tagToId = new HashMap<>(numAspects * 2);
        for (int i = 0; i < numAspects; i++) {
            tagToId.put(idToTag[i], i);
        }

        int[] compAId = new int[numAspects];
        int[] compBId = new int[numAspects];
        int[][] adjIds = new int[numAspects][];
        int[] initialPool = new int[numAspects];
        for (int i = 0; i < numAspects; i++) {
            String tag = idToTag[i];
            initialPool[i] = Math.max(0, pool.getOrDefault(tag, 0));
            AspectDef def = graph.defs.get(tag);
            if (def != null && !def.primal) {
                Integer a = tagToId.get(def.compA);
                Integer b = tagToId.get(def.compB);
                compAId[i] = a != null ? a : -1;
                compBId[i] = b != null ? b : -1;
            } else {
                compAId[i] = -1;
                compBId[i] = -1;
            }
            Set<String> linked = graph.getLinkedAspects(tag);
            List<Integer> linkList = new ArrayList<>(linked.size());
            for (String nb : linked) {
                Integer nid = tagToId.get(nb);
                if (nid != null) linkList.add(nid);
            }
            int[] arr = new int[linkList.size()];
            for (int k = 0; k < linkList.size(); k++) arr[k] = linkList.get(k);
            adjIds[i] = arr;
        }

        PriorityQueue<SearchState> pq = new PriorityQueue<>(Comparator.comparingDouble(s -> s.cost));
        Map<Long, Double> bestCost = new HashMap<>();
        Map<Long, Integer> expandCounts = new HashMap<>();

        for (HexCoord src : sources) {
            String srcAspect = board.get(src);
            if (srcAspect == null) continue;
            Integer aid = tagToId.get(srcAspect);
            if (aid == null) continue;
            SearchState st = new SearchState(src, aid, srcAspect, 0.0D, initialPool, null);
            pq.add(st);
            bestCost.put(packStateKey(src.q, src.r, aid), 0.0D);
        }

        boolean[] visiting = new boolean[numAspects];
        int expanded = 0;
        while (!pq.isEmpty() && expanded++ < 40000) {
            SearchState cur = pq.poll();
            long curKey = packStateKey(cur.coord.q, cur.coord.r, cur.aspectId);
            double bestKnown = bestCost.getOrDefault(curKey, Double.MAX_VALUE);
            int seen = expandCounts.getOrDefault(curKey, 0);
            if (cur.cost > bestKnown + 1e-6 && seen >= 3) continue;
            expandCounts.put(curKey, seen + 1);

            for (int d = 0; d < 6; d++) {
                HexCoord nextCoord = cur.coord.neighbor(d);
                if (!board.containsKey(nextCoord)) continue; // 超出笔记可放置六边形网格边界

                String existing = board.get(nextCoord);
                if (existing != null) {
                    // 检查是否刚刚通过合法要素连接成功桥接到了任意目标连通分量的格子上！
                    if (targets.contains(nextCoord) && graph.areLinked(cur.aspect, existing)) {
                        return reconstructBridge(cur);
                    }
                    continue;
                }

                // 空六边形格：绝不重复踏入当前路径上已经放置过要素的格子！
                if (pathContainsCoord(cur, nextCoord)) continue;

                // 尝试每一个与 cur.aspect 存在合成/分解关系的要素，并从 cur.remainingPool 实时扣减库存，严防稀缺基础要素被重复透支！
                int[] linkedIds = adjIds[cur.aspectId];
                for (int i = 0; i < linkedIds.length; i++) {
                    int nextId = linkedIds[i];
                    int[] nextPool = cur.remainingPool.clone();
                    double stepCost = simulateIndexedStepCost(nextId, compAId, compBId, nextPool, visiting);
                    if (stepCost < 0.0D) continue;
                    double nextTotal = cur.cost + stepCost;
                    long nk = packStateKey(nextCoord.q, nextCoord.r, nextId);
                    double prevBest = bestCost.getOrDefault(nk, Double.MAX_VALUE);
                    if (nextTotal < prevBest - 1e-6 || expandCounts.getOrDefault(nk, 0) < 2) {
                        if (nextTotal < prevBest) {
                            bestCost.put(nk, nextTotal);
                        }
                        pq.add(new SearchState(nextCoord, nextId, idToTag[nextId], nextTotal, nextPool, cur));
                    }
                }
            }
        }
        return null;
    }

    private static boolean pathContainsCoord(SearchState cur, HexCoord target) {
        SearchState p = cur;
        while (p != null) {
            if (p.coord.equals(target)) return true;
            p = p.prev;
        }
        return false;
    }

    private static double simulateIndexedStepCost(int aspectId,
                                                  int[] compAId,
                                                  int[] compBId,
                                                  int[] poolCounts,
                                                  boolean[] visiting) {
        int have = poolCounts[aspectId];
        if (have > 0) {
            poolCounts[aspectId] = have - 1;
            if (have >= 5) return 1.0D;
            if (have >= 2) return 1.35D;
            return 2.2D;
        }
        int combines = deductIndexedSynthesis(aspectId, compAId, compBId, poolCounts, visiting);
        if (combines < 0) return -1.0D;
        return 4.5D + 2.0D * combines;
    }

    private static int deductIndexedSynthesis(int aspectId,
                                              int[] compAId,
                                              int[] compBId,
                                              int[] poolCounts,
                                              boolean[] visiting) {
        int avail = poolCounts[aspectId];
        if (avail > 0) {
            poolCounts[aspectId] = avail - 1;
            return 0;
        }
        if (visiting[aspectId]) return -1;
        int cA = compAId[aspectId];
        int cB = compBId[aspectId];
        if (cA < 0 || cB < 0) return -1;
        visiting[aspectId] = true;
        int stepsA = deductIndexedSynthesis(cA, compAId, compBId, poolCounts, visiting);
        if (stepsA < 0) {
            visiting[aspectId] = false;
            return -1;
        }
        int stepsB = deductIndexedSynthesis(cB, compAId, compBId, poolCounts, visiting);
        visiting[aspectId] = false;
        if (stepsB < 0) {
            return -1;
        }
        return 1 + stepsA + stepsB;
    }

    /**
     * 模拟从临时要素池 {@code tempPool} 中获取一个 {@code tag} 要素（直接扣减现货或通过递归复合合成），
     * 在左右两棵合成子树之间共享扣减计数，彻底杜绝库存仅剩 {@code count == 1} 的共享基础要素被左右子树重复使用。
     * 成功时原子化提交扣减至 {@code tempPool} 并返回正数放置代价；若库存不足以获取则保持 {@code tempPool} 原封不动并返回 {@code -1.0D}。
     */
    public static double simulateSynthesisCost(String tag,
                                               AspectGraph graph,
                                               Map<String, Integer> tempPool) {
        if (tag == null || graph == null || tempPool == null) return -1.0D;
        int have = tempPool.getOrDefault(tag, 0);
        if (have > 0) {
            tempPool.put(tag, have - 1);
            if (have >= 5) return 1.0D;
            if (have >= 2) return 1.35D;
            return 2.2D;
        }
        Map<String, Integer> scratch = new HashMap<>(tempPool);
        int combines = deductRecursiveSynthesis(tag, graph, scratch, new HashSet<>());
        if (combines < 0) {
            return -1.0D;
        }
        tempPool.clear();
        tempPool.putAll(scratch);
        return 4.5D + 2.0D * combines;
    }

    private static int deductRecursiveSynthesis(String tag,
                                                AspectGraph graph,
                                                Map<String, Integer> scratchPool,
                                                Set<String> visiting) {
        int avail = scratchPool.getOrDefault(tag, 0);
        if (avail > 0) {
            scratchPool.put(tag, avail - 1);
            return 0;
        }
        if (!visiting.add(tag)) return -1;
        AspectDef def = graph.defs.get(tag);
        if (def == null || def.primal) {
            visiting.remove(tag);
            return -1;
        }
        int stepsA = deductRecursiveSynthesis(def.compA, graph, scratchPool, visiting);
        if (stepsA < 0) {
            visiting.remove(tag);
            return -1;
        }
        int stepsB = deductRecursiveSynthesis(def.compB, graph, scratchPool, visiting);
        visiting.remove(tag);
        if (stepsB < 0) {
            return -1;
        }
        return 1 + stepsA + stepsB;
    }

    private static boolean ensureAspectAvailable(String tag, AspectGraph graph,
                                                 Map<String, Integer> pool,
                                                 List<CombineStep> outCombines,
                                                 Set<String> visiting) {
        if (pool.getOrDefault(tag, 0) > 0) return true;
        if (!visiting.add(tag)) return false;
        AspectDef def = graph.defs.get(tag);
        if (def == null || def.primal) {
            visiting.remove(tag);
            return false;
        }
        if (!ensureAspectAvailable(def.compA, graph, pool, outCombines, visiting)) {
            visiting.remove(tag);
            return false;
        }
        pool.put(def.compA, pool.getOrDefault(def.compA, 0) - 1);
        if (!ensureAspectAvailable(def.compB, graph, pool, outCombines, visiting)) {
            pool.put(def.compA, pool.getOrDefault(def.compA, 0) + 1);
            visiting.remove(tag);
            return false;
        }
        pool.put(def.compB, pool.getOrDefault(def.compB, 0) - 1);
        outCombines.add(new CombineStep(def.compA, def.compB, tag));
        pool.put(tag, pool.getOrDefault(tag, 0) + 1);
        visiting.remove(tag);
        return true;
    }

    private static List<PlaceStep> reconstructBridge(SearchState end) {
        List<PlaceStep> steps = new ArrayList<>();
        SearchState cur = end;
        while (cur != null && cur.prev != null) {
            steps.add(new PlaceStep(cur.coord, cur.aspect));
            cur = cur.prev;
        }
        Collections.reverse(steps);
        return steps;
    }

    private static List<Set<HexCoord>> findRootClusters(Map<HexCoord, String> board,
                                                        Set<HexCoord> roots,
                                                        AspectGraph graph) {
        List<Set<HexCoord>> clusters = new ArrayList<>();
        Set<HexCoord> assigned = new HashSet<>();
        for (HexCoord root : roots) {
            if (assigned.contains(root)) continue;
            Set<HexCoord> comp = expandConnectedComponent(board, Collections.singleton(root), graph);
            Set<HexCoord> rootSubset = new HashSet<>();
            for (HexCoord r : roots) {
                if (comp.contains(r)) {
                    rootSubset.add(r);
                    assigned.add(r);
                }
            }
            clusters.add(rootSubset);
        }
        return clusters;
    }

    private static Set<HexCoord> expandConnectedComponent(Map<HexCoord, String> board,
                                                          Set<HexCoord> seeds,
                                                          AspectGraph graph) {
        Set<HexCoord> visited = new HashSet<>();
        ArrayDeque<HexCoord> q = new ArrayDeque<>();
        for (HexCoord s : seeds) {
            if (board.get(s) != null && visited.add(s)) {
                q.add(s);
            }
        }
        while (!q.isEmpty()) {
            HexCoord cur = q.poll();
            String curAspect = board.get(cur);
            if (curAspect == null) continue;
            for (int d = 0; d < 6; d++) {
                HexCoord nb = cur.neighbor(d);
                if (visited.contains(nb)) continue;
                String nbAspect = board.get(nb);
                if (nbAspect != null && graph.areLinked(curAspect, nbAspect)) {
                    visited.add(nb);
                    q.add(nb);
                }
            }
        }
        return visited;
    }
}
