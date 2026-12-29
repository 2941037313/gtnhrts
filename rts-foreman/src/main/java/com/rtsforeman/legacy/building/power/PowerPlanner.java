package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * S4 供电/自动连线的纯逻辑规划器（Java 8，无 MC/GT 类）。
 *
 * <p>流程（单 ticket，all-or-nothing）：需求归一 → 选源（同压、可用安培够、安全系数余量）→ 选绝缘线缆
 * → L 形快速路径 / A*（拐弯代价、邻接禁区、共享干线、节点/长度/线缆格上限）→ 线损复核 → 生成
 * {@link PowerPlan}。任一 sink 无解则返回带 {@link Shortage} 的失败计划、routes 为空。</p>
 *
 * <p>共享干线：同一电源的已规划树允许后续 route 复用（复用格电流叠加须 ≤ 线缆额定 A），
 * 并在需要时把整棵树的线缆规格升级为能同时满足所有 route 的偏好规格；不同源的树互不复用，
 * 新线缆格也不得 6-邻接已有的、不属于本路径的线缆格（避免自动并网）。所有取舍都有确定性 tie-break，
 * 且不会修改传入的 grid/demands/sources/catalog。</p>
 */
public final class PowerPlanner {
    /** 进入一个 OPEN 线缆格的基础代价。 */
    static final double STEP_COST = 1.0;
    /** 复用已有干线格的折后代价（< STEP_COST 使 A* 倾向共享）。 */
    static final double REUSE_STEP_COST = 0.25;
    /** 每拐一次弯的附加代价。 */
    static final double TURN_COST = 0.6;
    static final double FRONT_COST = 0.3;
    static final double WALKWAY_COST = 0.6;
    /** A* 启发式里每格的最小可能代价（与复用折扣一致，保证可采纳）。 */
    static final double MIN_STEP_COST = 0.25;
    /** 路径后验「自贴/贴别树」校验失败时最多重搜次数。 */
    static final int MAX_VALIDATION_RETRIES = 24;

    private PowerPlanner() {}

    /**
     * @param req     需求与上限配置（不会修改）
     * @param grid    有界网格快照（不会修改）
     * @param sources 电源候选（不会修改；按可用性过滤）
     * @param cables  线缆规格表 + 库存（可为空表 → NO_CABLE_SPEC）
     */
    public static PowerPlan plan(PowerPlanRequest req, PowerGrid grid,
                                 List<SourceCandidate> sources, CableCatalog cables) {
        if (req == null) throw new IllegalArgumentException("req must not be null");
        if (grid == null) throw new IllegalArgumentException("grid must not be null");
        CableCatalog cat = cables == null ? CableCatalog.empty() : cables;
        List<SourceCandidate> src = sources == null ? Collections.<SourceCandidate>emptyList() : sources;
        return new Ctx(req, grid, src, cat).run();
    }

    // ------------------------------------------------------------------------------------------
    // 内部状态
    // ------------------------------------------------------------------------------------------

    private static final class Tree {
        final SourceCandidate source;
        CableSpec spec;
        /** cellIdx → 叠加后的电流（A）。 */
        final Map<Integer, Integer> loads = new LinkedHashMap<>();
        final List<TreeRoute> routes = new ArrayList<>();

        Tree(SourceCandidate source, CableSpec spec) {
            this.source = source;
            this.spec = spec;
        }

        int maxLoad() {
            int m = 0;
            for (Integer v : loads.values()) if (v != null && v > m) m = v;
            return m;
        }
    }

    private static final class TreeRoute {
        final PowerDemand demand;
        final int amps;
        final List<BlockPos3> cells;
        final int hops;
        final int seq;

        TreeRoute(PowerDemand demand, int amps, List<BlockPos3> cells, int hops, int seq) {
            this.demand = demand;
            this.amps = amps;
            this.cells = cells;
            this.hops = hops;
            this.seq = seq;
        }
    }

    private static final class SearchOutcome {
        boolean found;
        boolean reused;
        List<BlockPos3> path;
        Shortage.Code failure;
    }

    private static final class Raw {
        List<BlockPos3> path;
        int hops;
        boolean sawUnloaded;
        boolean nodeLimit;
    }

    private static final class Node {
        final int state;
        final int cell;
        final int dir;
        final int hops;
        final int turns;
        final double g;
        final double f;

        Node(int state, int cell, int dir, int hops, int turns, double g, double f) {
            this.state = state;
            this.cell = cell;
            this.dir = dir;
            this.hops = hops;
            this.turns = turns;
            this.g = g;
            this.f = f;
        }
    }

    private static final Comparator<Node> COST_ORDER = new Comparator<Node>() {
        @Override
        public int compare(Node a, Node b) {
            int c = Double.compare(a.f, b.f);
            if (c != 0) return c;
            c = Integer.compare(a.cell, b.cell);
            if (c != 0) return c;
            return Integer.compare(a.dir, b.dir);
        }
    };

    private static final Comparator<Node> HOP_ORDER = new Comparator<Node>() {
        @Override
        public int compare(Node a, Node b) {
            int c = Integer.compare(a.hops, b.hops);
            if (c != 0) return c;
            c = Integer.compare(a.turns, b.turns);
            if (c != 0) return c;
            c = Integer.compare(a.cell, b.cell);
            if (c != 0) return c;
            return Integer.compare(a.dir, b.dir);
        }
    };

    private static final class Ctx {
        final PowerPlanRequest req;
        final PowerGrid grid;
        final List<SourceCandidate> availSources = new ArrayList<>();
        final Map<BlockPos3, SourceCandidate> sourceByPos = new HashMap<>();
        final CableCatalog cables;
        final Map<BlockPos3, Integer> usedAmps = new HashMap<>();
        final List<Tree> trees = new ArrayList<>();
        final Map<Integer, Tree> occupied = new HashMap<>();
        long nodesLeft;
        int totalCells;
        int nextSeq;
        long demandEuT;
        int maxTier;

        Ctx(PowerPlanRequest req, PowerGrid grid, List<SourceCandidate> sources, CableCatalog cables) {
            this.req = req;
            this.grid = grid;
            this.cables = cables;
            this.nodesLeft = req.maxNodes;
            for (SourceCandidate s : sources) {
                if (s == null || !s.available()) continue;
                if (grid.index(s.pos) < 0) continue;
                availSources.add(s);
                if (!sourceByPos.containsKey(s.pos)) sourceByPos.put(s.pos, s);
            }
        }

        PowerPlan run() {
            List<PowerDemand> demands = new ArrayList<>();
            long demandSum = 0L;
            int maxTierV = 0;
            for (PowerDemand d : req.demands) {
                if (d == null || !d.isElectric()) continue;
                demands.add(d);
                demandSum += d.euPerTick;
                maxTierV = Math.max(maxTierV, Math.max(d.tier, PowerMath.tierOfVoltage(d.effectiveVoltage())));
            }
            this.demandEuT = demandSum;
            this.maxTier = maxTierV;
            if (demands.isEmpty()) {
                return new PowerPlan(Collections.<PowerRoute>emptyList(), Collections.<String, Integer>emptyMap(),
                        Collections.<BlockPos3, Integer>emptyMap(), Collections.<Shortage>emptyList(), 0L, 0L, 0,
                        Collections.<BlockPos3, Integer>emptyMap(), Collections.<BlockPos3, String>emptyMap());
            }
            // 多 sink 顺序：离候选源（同压可用）最近者先，其次 EU/t 大者先，再按坐标/标签确定性 tie-break。
            Collections.sort(demands, new Comparator<PowerDemand>() {
                @Override
                public int compare(PowerDemand a, PowerDemand b) {
                    int c = Integer.compare(nearestSourceDistance(a), nearestSourceDistance(b));
                    if (c != 0) return c;
                    c = Long.compare(b.euPerTick, a.euPerTick);
                    if (c != 0) return c;
                    c = PowerPlan.POS_ORDER.compare(a.sinkPos, b.sinkPos);
                    if (c != 0) return c;
                    return a.label.compareTo(b.label);
                }
            });
            for (PowerDemand d : demands) {
                Shortage fail = planDemand(d);
                if (fail != null) {
                    return PowerPlan.failed(Collections.singletonList(fail), demandSum, maxTierV);
                }
            }
            return finish();
        }

        int nearestSourceDistance(PowerDemand d) {
            int v = d.effectiveVoltage();
            int best = Integer.MAX_VALUE;
            for (SourceCandidate s : availSources) {
                if (s.voltage != v) continue;
                int dist = s.pos.manhattan(d.sinkPos);
                if (dist < best) best = dist;
            }
            return best;
        }

        int freeAmps(SourceCandidate s) {
            int usable = PowerMath.usableAmps(s.amps, req.ampSafety);
            int reserved = req.alreadyReservedAmps.containsKey(s.pos) ? req.alreadyReservedAmps.get(s.pos) : 0;
            Integer mine = usedAmps.get(s.pos);
            if (mine != null) reserved += mine;
            return Math.max(0, usable - reserved);
        }

        boolean endpointUnknown(BlockPos3 pos) {
            return grid.index(pos) < 0 || grid.kindAt(pos) == PowerGrid.UNLOADED;
        }

        /** 规划一个 sink；成功返回 null，否则返回阻塞短缺（不修改任何已有 tree）。 */
        Shortage planDemand(PowerDemand d) {
            final int v = d.effectiveVoltage();
            final int amps = d.requiredAmps();
            if (v <= 0) return new Shortage(Shortage.Code.NO_SOURCE, d.sinkPos, "无效的电压需求");
            if (availSources.isEmpty()) {
                return new Shortage(Shortage.Code.NO_SOURCE, d.sinkPos, null, amps, 0,
                        "附近没有可用的发电/储能设备（需要 " + v + "V × " + amps + "A）");
            }
            boolean anyEqual = false, anyHigher = false, anyLower = false;
            for (SourceCandidate s : availSources) {
                if (s.voltage == v) anyEqual = true;
                else if (s.voltage > v) anyHigher = true;
                else anyLower = true;
            }
            if (!anyEqual) {
                if (anyHigher) {
                    return new Shortage(Shortage.Code.NEEDS_TRANSFORMER, d.sinkPos, null, v, amps,
                            "源电压高于机器可承受的 " + v + "V（会炸机）：需要降压变压器（本版不自动造）");
                }
                return new Shortage(Shortage.Code.SOURCE_VOLTAGE_LOW, d.sinkPos, null, v, amps,
                        "只有更低电压的源，带不动需要 " + v + "V 的这台设备（需要升压或更高档源）");
            }
            List<SourceCandidate> compat = new ArrayList<>();
            for (SourceCandidate s : availSources) if (s.voltage == v) compat.add(s);
            Collections.sort(compat, new Comparator<SourceCandidate>() {
                @Override
                public int compare(SourceCandidate a, SourceCandidate b) {
                    int c = Integer.compare(a.pos.manhattan(d.sinkPos), b.pos.manhattan(d.sinkPos));
                    if (c != 0) return c;
                    c = Integer.compare(a.kindPriority(), b.kindPriority());
                    if (c != 0) return c;
                    c = Integer.compare(freeAmps(b), freeAmps(a));
                    if (c != 0) return c;
                    return PowerPlan.POS_ORDER.compare(a.pos, b.pos);
                }
            });
            Shortage primary = null;
            Shortage ampShort = null;
            for (SourceCandidate s : compat) {
                int free = freeAmps(s);
                if (free < amps) {
                    if (ampShort == null) {
                        ampShort = new Shortage(Shortage.Code.SOURCE_AMPS, d.sinkPos, s.pos, amps, free,
                                "发电机 @" + s.pos + " 只剩 " + free + "A，本次需要 " + amps + "A：加一台或改用更高档电源");
                    }
                    continue;
                }
                if (endpointUnknown(s.pos) || endpointUnknown(d.sinkPos)) {
                    Shortage f = new Shortage(Shortage.Code.UNLOADED, d.sinkPos, s.pos, amps, 0,
                            "电源或路径所在区块未加载/不在规划范围内");
                    if (primary == null) primary = f;
                    continue;
                }
                Shortage fail = trySource(s, d, amps);
                if (fail == null) return null;
                if (primary == null) primary = fail;
            }
            if (primary != null) return primary;
            if (ampShort != null) return ampShort;
            return new Shortage(Shortage.Code.SOURCE_AMPS, d.sinkPos, null, amps, 0, "电源可用安培不足");
        }

        /** 对一个同压源：先尝试接入该源已有的树（共享干线），失败再试新树。 */
        Shortage trySource(SourceCandidate s, PowerDemand d, int amps) {
            Shortage best = null;
            if (req.allowTrunkShare) {
                for (Tree t : trees) {
                    if (!t.source.pos.equals(s.pos)) continue;
                    Shortage f = tryAttach(t, d, amps);
                    if (f == null) return null;
                    best = better(best, f);
                }
            }
            Shortage f2 = tryFresh(s, d, amps);
            if (f2 == null) return null;
            return better(best, f2);
        }

        Shortage tryAttach(Tree t, PowerDemand d, int amps) {
            final int v = t.source.voltage;
            List<CableSpec> specs = cables.selectable(v, amps);
            if (specs.isEmpty()) {
                return new Shortage(Shortage.Code.NO_CABLE_SPEC, d.sinkPos, t.source.pos, v, amps,
                        "没有 ≥" + v + "V 且 ≥" + amps + "A 的绝缘线缆（需要橡胶/塑料绝缘线）");
            }
            Shortage best = null;
            for (CableSpec spec : specs) {
                if (spec.maxAmps < t.maxLoad()) continue;
                if (!existingRoutesMeetLoss(t, spec)) continue;
                SearchOutcome out = searchRoute(t.source, d, amps, spec, t,
                        req.maxRouteLength, hopLimitByLoss(d, amps, v, spec));
                if (out.found && out.reused) {
                    commit(t, spec, d, amps, out.path);
                    return null;
                }
                if (!out.found) best = better(best, failureFor(out, d, t.source, amps));
            }
            if (best == null) {
                best = new Shortage(Shortage.Code.NO_ROUTE, d.sinkPos, t.source.pos, amps, 0,
                        "找不到可从现有干线分叉/复用且满足线损的路径");
            }
            return best;
        }

        Shortage tryFresh(SourceCandidate s, PowerDemand d, int amps) {
            final int v = s.voltage;
            List<CableSpec> specs = cables.selectable(v, amps);
            if (specs.isEmpty()) {
                return new Shortage(Shortage.Code.NO_CABLE_SPEC, d.sinkPos, s.pos, v, amps,
                        "没有 ≥" + v + "V 且 ≥" + amps + "A 的绝缘线缆（需要橡胶/塑料绝缘线）");
            }
            Shortage best = null;
            for (CableSpec spec : specs) {
                SearchOutcome out = searchRoute(s, d, amps, spec, null,
                        req.maxRouteLength, hopLimitByLoss(d, amps, v, spec));
                if (!out.found) {
                    best = better(best, failureFor(out, d, s, amps));
                    continue;
                }
                int newCells = out.path.size();
                if (totalCells + newCells > req.maxCablePerTicket) {
                    best = better(best, new Shortage(Shortage.Code.CABLE_LIMIT, d.sinkPos, s.pos,
                            req.maxCablePerTicket, totalCells,
                            "本 ticket 线缆格上限 " + req.maxCablePerTicket + "，再走此路需 " + (totalCells + newCells) + " 格"));
                    continue;
                }
                Tree t = new Tree(s, spec);
                trees.add(t);
                commit(t, spec, d, amps, out.path);
                return null;
            }
            return best == null ? new Shortage(Shortage.Code.NO_ROUTE, d.sinkPos, s.pos, amps, 0, "找不到可行路径") : best;
        }

        int hopLimitByLoss(PowerDemand d, int amps, int sourceVoltage, CableSpec spec) {
            if (req.allowBrownout) return Integer.MAX_VALUE;
            return PowerMath.maxHopsForLoss(d.euPerTick, amps, sourceVoltage, spec.lossPerMeter);
        }

        boolean existingRoutesMeetLoss(Tree t, CableSpec spec) {
            if (req.allowBrownout) return true;
            for (TreeRoute r : t.routes) {
                long delivered = PowerMath.deliveredEuT(r.amps, t.source.voltage, r.hops, spec.lossPerMeter);
                if (delivered < r.demand.euPerTick) return false;
            }
            return true;
        }

        void commit(Tree t, CableSpec spec, PowerDemand d, int amps, List<BlockPos3> path) {
            t.spec = spec;
            for (BlockPos3 p : path) {
                int idx = grid.index(p);
                Integer old = t.loads.get(idx);
                if (old == null) {
                    t.loads.put(idx, amps);
                    occupied.put(idx, t);
                    totalCells++;
                } else {
                    t.loads.put(idx, old + amps);
                }
            }
            t.routes.add(new TreeRoute(d, amps, path, path.size(), nextSeq++));
            Integer mine = usedAmps.get(t.source.pos);
            usedAmps.put(t.source.pos, (mine == null ? 0 : mine) + amps);
        }

        // ---- 一次「搜索 + 后验邻接校验」-----------------------------------------------------

        /** 先 L 形（preferLShape 时），再 A*（含后验邻接校验）。 */
        SearchOutcome searchRoute(SourceCandidate s, PowerDemand d, int amps, CableSpec spec, Tree attach,
                                  int maxHopsLen, int maxHopsLoss) {
            SearchOutcome l = findLShapeOutcome(s, d, amps, spec, attach, maxHopsLen, maxHopsLoss);
            if (l != null) return l;
            return searchWithValidation(s, d, amps, spec, attach, maxHopsLen, maxHopsLoss);
        }

        /**
         * L 形快速路径：枚举源/汇各自允许方向上的邻格作为折线两端，用 {@link LShapeRouter} 生成所有
         * 至多 2 个拐弯的单调正交折线，过滤后可进入/邻接规则，取（格数, 拐弯数, 字典序）最优。
         * 无合法候选返回 null（交给 A*）。
         */
        SearchOutcome findLShapeOutcome(SourceCandidate source, PowerDemand demand, int amps, CableSpec spec,
                                        Tree attach, int maxHopsLen, int maxHopsLoss) {
            if (!req.preferLShape) return null;
            int hopLimit = (int) Math.min((long) maxHopsLen, (long) maxHopsLoss);
            if (hopLimit < 1) return null;
            int srcIdx = grid.index(source.pos);
            int sinkIdx = grid.index(demand.sinkPos);
            if (srcIdx < 0 || sinkIdx < 0) return null;
            Set<Integer> extraBlocked = Collections.emptySet();
            List<BlockPos3> best = null;
            int bestTurns = Integer.MAX_VALUE;
            for (int d = 0; d < 6; d++) {
                if (!source.allowsSide(d)) continue;
                int startIdx = grid.neighbor(srcIdx, d);
                if (startIdx < 0 || startIdx == sinkIdx) continue;
                for (int e = 0; e < 6; e++) {
                    if (!PowerDirs.allows(demand.acceptSides, e)) continue;
                    int endIdx = grid.neighbor(sinkIdx, e);
                    if (endIdx < 0 || endIdx == srcIdx) continue;
                    for (List<BlockPos3> cand : LShapeRouter.candidates(grid.posAt(startIdx), grid.posAt(endIdx))) {
                        if (cand.size() > hopLimit) continue;
                        if (best != null && cand.size() > best.size()) continue;
                        if (!validCandidate(cand, srcIdx, sinkIdx, attach, spec, amps, extraBlocked)) continue;
                        int turns = LShapeRouter.turns(cand);
                        boolean better = best == null || cand.size() < best.size()
                                || (cand.size() == best.size()
                                    && (turns < bestTurns || (turns == bestTurns && comparePaths(cand, best) < 0)));
                        if (better) {
                            best = cand;
                            bestTurns = turns;
                        }
                    }
                }
            }
            if (best == null) return null;
            return acceptPath(new SearchOutcome(), best);
        }

        boolean validCandidate(List<BlockPos3> path, int srcIdx, int sinkIdx, Tree attach, CableSpec spec, int amps,
                               Set<Integer> extraBlocked) {
            int prevIdx = srcIdx;
            for (BlockPos3 p : path) {
                int idx = grid.index(p);
                if (idx < 0 || idx == srcIdx || idx == sinkIdx) return false;
                if (!enterable(idx, prevIdx, attach, spec, amps, extraBlocked)) return false;
                prevIdx = idx;
            }
            return findAdjacencyViolation(path) < 0;
        }

        int comparePaths(List<BlockPos3> a, List<BlockPos3> b) {
            int n = Math.min(a.size(), b.size());
            for (int i = 0; i < n; i++) {
                int c = PowerPlan.POS_ORDER.compare(a.get(i), b.get(i));
                if (c != 0) return c;
            }
            return Integer.compare(a.size(), b.size());
        }

        SearchOutcome searchWithValidation(SourceCandidate s, PowerDemand d, int amps, CableSpec spec, Tree attach,
                                           int maxHopsLen, int maxHopsLoss) {
            Set<Integer> extraBlocked = new HashSet<>();
            SearchOutcome out = null;
            for (int attempt = 0; attempt <= MAX_VALIDATION_RETRIES; attempt++) {
                out = search(s, d, amps, spec, attach, maxHopsLen, maxHopsLoss, extraBlocked);
                if (!out.found) return out;
                int bad = findAdjacencyViolation(out.path);
                if (bad < 0) return out;
                if (occupied.containsKey(bad) || !extraBlocked.add(bad)) break;
            }
            SearchOutcome failed = new SearchOutcome();
            failed.failure = Shortage.Code.NO_ROUTE;
            return failed;
        }

        /**
         * 后验校验：新线缆格不得 6-邻接「不属于本路径的已有规划线缆」；路径自身不得出现非相邻格贴在一起
         * （会额外并网/成环）。返回需要封掉的「新格」下标；没有违规返回 -1。
         */
        int findAdjacencyViolation(List<BlockPos3> path) {
            final int n = path.size();
            Map<Integer, Integer> posInPath = new HashMap<>();
            for (int i = 0; i < n; i++) posInPath.put(grid.index(path.get(i)), i);
            for (int i = 0; i < n; i++) {
                int idx = grid.index(path.get(i));
                boolean existing = occupied.containsKey(idx);
                for (int dir = 0; dir < 6; dir++) {
                    int nb = grid.neighbor(idx, dir);
                    if (nb < 0) continue;
                    Integer j = posInPath.get(nb);
                    if (j != null) {
                        if (j == i - 1 || j == i + 1) continue;
                        int later = Math.max(i, j);
                        int laterIdx = grid.index(path.get(later));
                        if (!occupied.containsKey(laterIdx)) return laterIdx;
                        continue;
                    }
                    if (!existing && occupied.containsKey(nb)) {
                        if (i > 0 && grid.index(path.get(i - 1)) == nb) continue;
                        return idx;
                    }
                }
            }
            return -1;
        }

        SearchOutcome search(SourceCandidate source, PowerDemand demand, int amps, CableSpec spec, Tree attach,
                             int maxHopsLen, int maxHopsLoss, Set<Integer> extraBlocked) {
            SearchOutcome out = new SearchOutcome();
            int sinkIdx = grid.index(demand.sinkPos);
            int srcIdx = grid.index(source.pos);
            if (srcIdx < 0 || sinkIdx < 0) {
                out.failure = Shortage.Code.UNLOADED;
                return out;
            }
            int hopLimit = (int) Math.min((long) maxHopsLen, (long) maxHopsLoss);
            if (hopLimit < 1) {
                out.failure = maxHopsLoss < maxHopsLen ? Shortage.Code.TOO_LONG_LOSS : Shortage.Code.ROUTE_TOO_LONG;
                return out;
            }
            Raw a = searchInternal(source, demand, amps, spec, attach, srcIdx, sinkIdx, false, extraBlocked);
            if (a.path != null) {
                if (a.path.size() <= hopLimit) {
                    return accept(out, a);
                }
                Raw b = searchInternal(source, demand, amps, spec, attach, srcIdx, sinkIdx, true, extraBlocked);
                if (b.path != null && b.path.size() <= hopLimit) return accept(out, b);
                if (b.nodeLimit) {
                    out.failure = Shortage.Code.NODE_LIMIT;
                } else if (b.path == null) {
                    out.failure = b.sawUnloaded ? Shortage.Code.UNLOADED : Shortage.Code.NO_ROUTE;
                } else {
                    out.failure = b.path.size() > maxHopsLen ? Shortage.Code.ROUTE_TOO_LONG : Shortage.Code.TOO_LONG_LOSS;
                }
                return out;
            }
            if (a.nodeLimit) {
                out.failure = Shortage.Code.NODE_LIMIT;
                return out;
            }
            // cost 模式无解：可能是被 hop 约束剪掉？本实现不做 hop 剪枝，所以直接取失败原因；
            // 仍用 min-hop 搜索确认是否存在「更短 hop 的路径」，以便准确区分 TOO_LONG_LOSS / ROUTE_TOO_LONG。
            Raw b = searchInternal(source, demand, amps, spec, attach, srcIdx, sinkIdx, true, extraBlocked);
            if (b.nodeLimit) out.failure = Shortage.Code.NODE_LIMIT;
            else if (b.path != null) out.failure = b.path.size() > maxHopsLen ? Shortage.Code.ROUTE_TOO_LONG : Shortage.Code.TOO_LONG_LOSS;
            else out.failure = b.sawUnloaded ? Shortage.Code.UNLOADED : Shortage.Code.NO_ROUTE;
            return out;
        }

        SearchOutcome accept(SearchOutcome out, Raw raw) {
            return acceptPath(out, raw.path);
        }

        SearchOutcome acceptPath(SearchOutcome out, List<BlockPos3> path) {
            out.found = true;
            out.path = path;
            boolean reused = false;
            for (BlockPos3 p : path) {
                if (occupied.containsKey(grid.index(p))) {
                    reused = true;
                    break;
                }
            }
            out.reused = reused;
            return out;
        }

        Shortage failureFor(SearchOutcome out, PowerDemand d, SourceCandidate s, int amps) {
            Shortage.Code c = out.failure == null ? Shortage.Code.NO_ROUTE : out.failure;
            String detail;
            switch (c) {
                case TOO_LONG_LOSS:
                    detail = "线缆损耗过高/太远，末端达不到该配方需求 " + d.euPerTick + " EU/t：换更低损耗线或靠近电源";
                    break;
                case ROUTE_TOO_LONG:
                    detail = "最短可行路径超过 maxRouteLength=" + req.maxRouteLength;
                    break;
                case NODE_LIMIT:
                    detail = "A* 展开节点数超过 maxNodes=" + req.maxNodes;
                    break;
                case UNLOADED:
                    detail = "电源或路径所在区块未加载/不在规划范围内";
                    break;
                case NO_CABLE_SPEC:
                    detail = "没有满足要求的绝缘线缆";
                    break;
                default:
                    detail = "从源 @" + s.pos + " 到 " + d.sinkPos + " 找不到只经过空气格的线缆路径（被阻挡/超出范围）";
            }
            return new Shortage(c, d.sinkPos, s.pos, d.euPerTick, 0, detail);
        }

        // ---- A* / 最小 hop 搜索 ------------------------------------------------------------

        /**
         * 状态 = (线缆格 cell, incomingDir 0..5)。起点 = 源格的合法输出面邻格；终点 = 与 sink 格 6-邻接、
         * 且 sink 该面允许连接的线缆格。minimizeHops=false 时按 g = 步数 + 0.6×拐弯 + 软风险 − 复用折扣 的 A*；
         * true 时按 (hops, turns) 字典序的 Dijkstra（用于 hop/线损约束下找最短路）。
         */
        Raw searchInternal(SourceCandidate source, PowerDemand demand, int amps, CableSpec spec, Tree attach,
                           int srcIdx, int sinkIdx, boolean minimizeHops, Set<Integer> extraBlocked) {
            Raw raw = new Raw();
            final int volume = grid.volume();
            final int states = volume * 7;
            int[] parent = new int[states];
            Arrays.fill(parent, -1);
            double[] bestG = null;
            int[] bestHops = null;
            int[] bestTurns = null;
            if (minimizeHops) {
                bestHops = new int[states];
                bestTurns = new int[states];
                Arrays.fill(bestHops, Integer.MAX_VALUE);
                Arrays.fill(bestTurns, Integer.MAX_VALUE);
            } else {
                bestG = new double[states];
                Arrays.fill(bestG, Double.POSITIVE_INFINITY);
            }
            PriorityQueue<Node> pq = new PriorityQueue<>(minimizeHops ? HOP_ORDER : COST_ORDER);
            final BlockPos3 sinkPos = demand.sinkPos;

            // 起点：源格所有允许输出面方向的邻格
            for (int dir = 0; dir < 6; dir++) {
                if (!source.allowsSide(dir)) continue;
                int n = grid.neighbor(srcIdx, dir);
                if (n < 0 || n == sinkIdx) continue;
                if (extraBlocked.contains(n)) continue;
                if (!enterable(n, srcIdx, attach, spec, amps, extraBlocked)) {
                    if (grid.kindAt(n) == PowerGrid.UNLOADED) raw.sawUnloaded = true;
                    continue;
                }
                int state = n * 7 + dir;
                if (minimizeHops) {
                    bestHops[state] = 1;
                    bestTurns[state] = 0;
                    parent[state] = -2;
                    pq.add(new Node(state, n, dir, 1, 0, 0.0, 0.0));
                } else {
                    double g = enterCost(n);
                    bestG[state] = g;
                    parent[state] = -2;
                    pq.add(new Node(state, n, dir, 1, 0, g, g + heuristic(n, sinkIdx)));
                }
            }

            int bestGoalState = -1;
            double bestGoalG = Double.POSITIVE_INFINITY;
            int bestGoalHops = -1;
            while (!pq.isEmpty()) {
                if (nodesLeft <= 0) {
                    raw.nodeLimit = true;
                    break;
                }
                Node cur = pq.poll();
                if (minimizeHops) {
                    if (cur.hops != bestHops[cur.state] || cur.turns != bestTurns[cur.state]) continue;
                } else {
                    if (cur.g > bestG[cur.state] + 1e-9) continue;
                    if (bestGoalState >= 0 && cur.f >= bestGoalG - 1e-9) break;
                }
                nodesLeft--;
                int sinkDir = -1;
                for (int dir = 0; dir < 6; dir++) {
                    if (grid.neighbor(cur.cell, dir) == sinkIdx) {
                        // acceptSides 的位约定与 SourceCandidate.outputMask 一致：方向从 block 指向相邻线缆格。
                        // 这里 dir 是线缆格 → sink 的方向，需要翻转后才是在 sink 上可接线的面。
                        if (PowerDirs.allows(demand.acceptSides, PowerDirs.OPPOSITE[dir])) {
                            sinkDir = dir;
                        }
                        break;
                    }
                }
                if (sinkDir >= 0) {
                    if (minimizeHops) {
                        bestGoalState = cur.state;
                        bestGoalHops = cur.hops;
                        break;
                    }
                    if (cur.g < bestGoalG - 1e-9) {
                        bestGoalG = cur.g;
                        bestGoalState = cur.state;
                        bestGoalHops = cur.hops;
                    }
                    continue;
                }
                for (int nd = 0; nd < 6; nd++) {
                    int n = grid.neighbor(cur.cell, nd);
                    if (n < 0 || n == sinkIdx || n == srcIdx) continue;
                    if (extraBlocked.contains(n)) continue;
                    Integer ownerLoad = ownedLoad(n, attach);
                    boolean reuse = ownerLoad != null;
                    if (reuse) {
                        if (ownerLoad + amps > spec.maxAmps) continue;
                    } else if (occupied.containsKey(n)) {
                        continue; // 别的树/别的源的已有线缆格不复用
                    } else {
                        byte kind = grid.kindAt(n);
                        if (kind != PowerGrid.OPEN) {
                            if (kind == PowerGrid.UNLOADED) raw.sawUnloaded = true;
                            continue;
                        }
                        if ((grid.hazardAt(n) & PowerGrid.HARD_HAZARDS) != 0) continue;
                        if (adjacentToOtherOccupied(n, cur.cell)) continue;
                    }
                    int ns = n * 7 + nd;
                    if (minimizeHops) {
                        int nh = cur.hops + 1;
                        int nt = cur.turns + (cur.dir != nd ? 1 : 0);
                        if (nh < bestHops[ns] || (nh == bestHops[ns] && nt < bestTurns[ns])) {
                            bestHops[ns] = nh;
                            bestTurns[ns] = nt;
                            parent[ns] = cur.state;
                            pq.add(new Node(ns, n, nd, nh, nt, 0.0, 0.0));
                        }
                    } else {
                        double ng = cur.g + (reuse ? REUSE_STEP_COST : enterCost(n)) + (cur.dir != nd ? TURN_COST : 0.0);
                        if (ng < bestG[ns] - 1e-9) {
                            bestG[ns] = ng;
                            parent[ns] = cur.state;
                            pq.add(new Node(ns, n, nd, cur.hops + 1, 0, ng, ng + heuristic(n, sinkIdx)));
                        }
                    }
                }
            }
            if (bestGoalState >= 0) {
                List<BlockPos3> rev = new ArrayList<>();
                int s = bestGoalState;
                int guard = 0;
                while (s >= 0 && guard++ < states + 4) {
                    rev.add(grid.posAt(s / 7));
                    int p = parent[s];
                    if (p == -2) break;
                    if (p < 0) {
                        rev.clear();
                        break;
                    }
                    s = p;
                }
                if (!rev.isEmpty()) {
                    Collections.reverse(rev);
                    raw.path = rev;
                    raw.hops = bestGoalHops > 0 ? bestGoalHops : rev.size();
                }
            }
            return raw;
        }

        /** n 属于 attach 树时返回其当前负载，否则 null。 */
        Integer ownedLoad(int n, Tree attach) {
            Tree owner = occupied.get(n);
            if (owner == null || attach == null || owner != attach) return null;
            Integer load = owner.loads.get(n);
            return load == null ? 0 : load;
        }

        boolean enterable(int n, int previousCell, Tree attach, CableSpec spec, int amps, Set<Integer> extraBlocked) {
            if (extraBlocked.contains(n)) return false;
            Integer load = ownedLoad(n, attach);
            if (load != null) return load + amps <= spec.maxAmps;
            if (occupied.containsKey(n)) return false;
            if (grid.kindAt(n) != PowerGrid.OPEN) return false;
            if ((grid.hazardAt(n) & PowerGrid.HARD_HAZARDS) != 0) return false;
            return !adjacentToOtherOccupied(n, previousCell);
        }

        boolean adjacentToOtherOccupied(int cell, int previousCell) {
            for (int d = 0; d < 6; d++) {
                int q = grid.neighbor(cell, d);
                if (q < 0 || q == previousCell) continue;
                if (occupied.containsKey(q)) return true;
            }
            return false;
        }

        double enterCost(int cell) {
            if (occupied.containsKey(cell)) return REUSE_STEP_COST;
            int hz = grid.hazardAt(cell);
            double c = STEP_COST;
            if ((hz & PowerGrid.COST_FRONT) != 0) c += FRONT_COST;
            if ((hz & PowerGrid.COST_WALKWAY) != 0) c += WALKWAY_COST;
            return c;
        }

        double heuristic(int cell, int sinkIdx) {
            int man = Math.abs(grid.xAt(cell) - grid.xAt(sinkIdx))
                    + Math.abs(grid.yAt(cell) - grid.yAt(sinkIdx))
                    + Math.abs(grid.zAt(cell) - grid.zAt(sinkIdx));
            if (man <= 1) return 0.0;
            return (man - 1) * MIN_STEP_COST;
        }

        // ---- 收尾 ---------------------------------------------------------------------------

        PowerPlan finish() {
            List<PowerRoute> routes = new ArrayList<>();
            Map<BlockPos3, Integer> cellAmps = new LinkedHashMap<>();
            Map<BlockPos3, String> cellCableIds = new LinkedHashMap<>();
            Map<String, Integer> itemNeeds = new LinkedHashMap<>();
            for (Tree t : trees) {
                for (Map.Entry<Integer, Integer> e : t.loads.entrySet()) {
                    BlockPos3 p = grid.posAt(e.getKey());
                    cellAmps.put(p, e.getValue());
                    cellCableIds.put(p, t.spec.id);
                }
                for (TreeRoute tr : t.routes) {
                    int n = tr.cells.size();
                    int[] masks = new int[n];
                    for (int i = 0; i < n; i++) {
                        BlockPos3 c = tr.cells.get(i);
                        BlockPos3 prev = i == 0 ? t.source.pos : tr.cells.get(i - 1);
                        BlockPos3 next = i == n - 1 ? tr.demand.sinkPos : tr.cells.get(i + 1);
                        int prevDir = PowerDirs.directionFromTo(c, prev);
                        int nextDir = PowerDirs.directionFromTo(c, next);
                        if (prevDir < 0 || nextDir < 0) {
                            throw new IllegalStateException("non-adjacent route cell at index " + i + ": " + c);
                        }
                        masks[i] = PowerDirs.bit(prevDir) | PowerDirs.bit(nextDir);
                    }
                    boolean shared = false;
                    for (BlockPos3 c : tr.cells) {
                        Integer load = t.loads.get(grid.index(c));
                        if (load != null && load > tr.amps) {
                            shared = true;
                            break;
                        }
                    }
                    int sourceSide = PowerDirs.directionFromTo(t.source.pos, tr.cells.get(0));
                    int sinkSide = PowerDirs.directionFromTo(tr.demand.sinkPos, tr.cells.get(n - 1));
                    long delivered = PowerMath.deliveredEuT(tr.amps, t.source.voltage, tr.hops, t.spec.lossPerMeter);
                    routes.add(new PowerRoute(t.source.pos, sourceSide, tr.demand.sinkPos, sinkSide, tr.cells, masks,
                            t.spec.id, tr.amps, tr.hops, delivered, shared, tr.demand.euPerTick, t.source.voltage));
                }
            }
            Collections.sort(routes, new Comparator<PowerRoute>() {
                @Override
                public int compare(PowerRoute a, PowerRoute b) {
                    return PowerPlan.POS_ORDER.compare(a.sinkPos, b.sinkPos);
                }
            });
            // 线缆需求 + 库存警示（不阻塞）
            for (Map.Entry<BlockPos3, String> e : cellCableIds.entrySet()) {
                Integer old = itemNeeds.get(e.getValue());
                itemNeeds.put(e.getValue(), old == null ? 1 : old + 1);
            }
            List<Shortage> shortages = new ArrayList<>();
            for (Map.Entry<String, Integer> e : itemNeeds.entrySet()) {
                int have = cables.stockOf(e.getKey());
                if (have >= 0 && have < e.getValue()) {
                    shortages.add(new Shortage(Shortage.Code.CABLE_STOCK, null, null, e.getValue(), have,
                            "需要 " + e.getKey() + " ×" + e.getValue() + "，当前库存 " + have
                                    + "（订单会等待自动合成/取料）"));
                }
            }
            long reserved = 0L;
            for (Map.Entry<BlockPos3, Integer> e : usedAmps.entrySet()) {
                SourceCandidate s = sourceByPos.get(e.getKey());
                if (s != null) reserved += (long) e.getValue() * (long) s.voltage;
            }
            return new PowerPlan(routes, itemNeeds, usedAmps, shortages, demandEuT, reserved, maxTier,
                    cellAmps, cellCableIds);
        }

        /** 失败优先级：越靠前越有诊断价值。 */
        static int severity(Shortage.Code c) {
            switch (c) {
                case TOO_LONG_LOSS:
                    return 0;
                case NO_CABLE_SPEC:
                    return 1;
                case ROUTE_TOO_LONG:
                    return 2;
                case CABLE_LIMIT:
                    return 3;
                case NODE_LIMIT:
                    return 4;
                case UNLOADED:
                    return 5;
                case NO_ROUTE:
                    return 6;
                default:
                    return 7;
            }
        }

        static Shortage better(Shortage a, Shortage b) {
            if (a == null) return b;
            if (b == null) return a;
            return severity(a.code) <= severity(b.code) ? a : b;
        }
    }
}
