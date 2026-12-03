package com.gtnhrts.thaumcraft;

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
 * Pure deterministic Thaumcraft 4 Research Table Hex-Grid Puzzle Solver (Item 11).
 *
 * <p>Uses an aspect-augmented Steiner-tree shortest-path solver over TC4's exact axial hex coordinate
 * system and aspect compound graph. Respects player's available aspect counts (favoring abundant/primal
 * aspects) and plans primal/compound combinations whenever a bridging aspect has 0 count in the pool.</p>
 */
public final class Tc4ResearchPuzzleSolver {
    /** Exact Thaumcraft 4 HexUtils.Hex.getNeighbour(0..5) axial deltas (q, r). */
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

    private static final class SearchState {
        final HexCoord coord;
        final String aspect;
        final double cost;
        final SearchState prev;

        SearchState(HexCoord coord, String aspect, double cost, SearchState prev) {
            this.coord = coord;
            this.aspect = aspect;
            this.cost = cost;
            this.prev = prev;
        }
    }

    private Tc4ResearchPuzzleSolver() {}

    /**
     * Solves a Thaumcraft 4 research note hex puzzle connecting ALL fixed root aspects into one valid graph.
     *
     * @param board     map of EVERY playable hex on the note -> current Aspect tag (null if empty)
     * @param rootHexes set of fixed root hexes that must all become connected
     * @param graph     TC4 Aspect compound graph
     * @param poolIn    available count per aspect tag (player knowledge + table bonus)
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

            // Connect the main cluster (cluster 0) to the cheapest other cluster via multi-source Dijkstra in (Hex, Aspect) space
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
        PriorityQueue<SearchState> pq = new PriorityQueue<>(Comparator.comparingDouble(s -> s.cost));
        Map<String, Double> bestCost = new HashMap<>();

        for (HexCoord src : sources) {
            String srcAspect = board.get(src);
            if (srcAspect == null) continue;
            SearchState st = new SearchState(src, srcAspect, 0.0D, null);
            pq.add(st);
            bestCost.put(src + "|" + srcAspect, 0.0D);
        }

        int expanded = 0;
        while (!pq.isEmpty() && expanded++ < 40000) {
            SearchState cur = pq.poll();
            String curKey = cur.coord + "|" + cur.aspect;
            if (cur.cost > bestCost.getOrDefault(curKey, Double.MAX_VALUE) + 1e-6) continue;

            for (int d = 0; d < 6; d++) {
                HexCoord nextCoord = cur.coord.neighbor(d);
                if (!board.containsKey(nextCoord)) continue; // Outside playable hex grid

                String existing = board.get(nextCoord);
                if (existing != null) {
                    // Check if we just bridged into ANY target cluster hex with a valid aspect link!
                    if (targets.contains(nextCoord) && graph.areLinked(cur.aspect, existing)) {
                        return reconstructBridge(cur);
                    }
                    continue;
                }

                // Empty hex: never revisit a hex already placed along this path!
                if (pathContainsCoord(cur, nextCoord)) continue;

                // Try every aspect linked to cur.aspect
                for (String nextAspect : graph.getLinkedAspects(cur.aspect)) {
                    double stepCost = aspectPlacementCost(nextAspect, graph, pool);
                    if (stepCost >= 1e8) continue;
                    double nextTotal = cur.cost + stepCost;
                    String nk = nextCoord + "|" + nextAspect;
                    if (nextTotal < bestCost.getOrDefault(nk, Double.MAX_VALUE) - 1e-6) {
                        bestCost.put(nk, nextTotal);
                        pq.add(new SearchState(nextCoord, nextAspect, nextTotal, cur));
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

    private static double aspectPlacementCost(String tag, AspectGraph graph, Map<String, Integer> pool) {
        int have = pool.getOrDefault(tag, 0);
        if (have >= 5) return 1.0D;
        if (have >= 2) return 1.35D;
        if (have >= 1) return 2.2D;
        // Not currently in pool -> check if synthesizable from available components
        if (canSynthesize(tag, graph, pool, new HashSet<>())) {
            return 6.5D;
        }
        return 1e9;
    }

    private static boolean canSynthesize(String tag, AspectGraph graph, Map<String, Integer> pool, Set<String> visiting) {
        if (pool.getOrDefault(tag, 0) > 0) return true;
        if (!visiting.add(tag)) return false;
        AspectDef def = graph.defs.get(tag);
        if (def == null || def.primal) {
            visiting.remove(tag);
            return false;
        }
        boolean ok = canSynthesize(def.compA, graph, pool, visiting)
                && canSynthesize(def.compB, graph, pool, visiting);
        visiting.remove(tag);
        return ok;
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
