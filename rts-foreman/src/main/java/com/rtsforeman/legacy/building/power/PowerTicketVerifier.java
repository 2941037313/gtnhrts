package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * S4 P2：{@link PowerPlan} 的纯逻辑结构验证（无 MC/GT 类）。
 *
 * <p>输入是「计划 + 世界观察快照」：计划格 → {@link ObservedCable}（由执行层用真实 GT tile 读取）。
 * 验证顺序：</p>
 * <ol>
 *   <li><b>规格/落地</b>：每个计划线缆格都存在线缆，且实际规格（电压/安培/线损/绝缘；能确定 id 时还要 id）
 *       与 {@link CableCatalog} 里计划 id 的规格一致；缺失 → BROKEN_LINK，被别的方块占用或规格不符 →
 *       SPEC_MISMATCH。</li>
 *   <li><b>连接纯净</b>：计划 faceMask 的面必须已连接（缺 → BROKEN_LINK）；任何已连接的面，邻居必须是
 *       计划内线缆格或本计划的源/汇端点，否则 IMPURE_CONNECTION（偷接/并网，不进入 DONE）。</li>
 *   <li><b>连通</b>：每条路线的首格（源邻格）到末格（汇邻格）按实际连接位做 BFS（双向都连才算通）；
 *       不通 → BROKEN_LINK。</li>
 *   <li><b>电气复核</b>：每格实际安培 ≥ 计划叠加电流（cellAmps + route.amps），实际额定电压 ≥ 路线源电压；
 *       用实际线损按 {@link PowerMath#deliveredEuT} 重算末端，低于需求 → LOSS_TOO_HIGH / SPEC_MISMATCH。</li>
 * </ol>
 * <p>全部通过才返回 {@link PowerVerification.Verdict#STRUCTURAL_OK}。源是否在烧燃料/机器是否真吃电不在
 * 本类职责内（{@code sourceActiveAt} 只是执行层附加的 advisory 证据）。</p>
 */
public final class PowerTicketVerifier {
    private PowerTicketVerifier() {}

    /** 世界里某格线缆的实际读数（或「不是线缆」）。 */
    public static final class ObservedCable {
        public final boolean cable;
        /** 实际线缆 id；未知可用空串（此时只比对电压/安培/线损/绝缘）。 */
        public final String cableId;
        public final int voltage;
        public final int maxAmps;
        public final int lossPerMeter;
        public final boolean insulated;
        /** {@code BaseMetaPipeEntity.mConnections & 0x3F}（PowerDirs bit 约定）。 */
        public final int connectionMask;
        private final String what;

        public ObservedCable(String cableId, int voltage, int maxAmps, int lossPerMeter, boolean insulated,
                             int connectionMask) {
            this.cable = true;
            this.cableId = cableId == null ? "" : cableId;
            this.voltage = Math.max(0, voltage);
            this.maxAmps = Math.max(1, maxAmps);
            this.lossPerMeter = Math.max(0, lossPerMeter);
            this.insulated = insulated;
            this.connectionMask = connectionMask & PowerDirs.ALL;
            this.what = "";
        }

        private ObservedCable(String what) {
            this.cable = false;
            this.cableId = "";
            this.voltage = 0;
            this.maxAmps = 0;
            this.lossPerMeter = 0;
            this.insulated = false;
            this.connectionMask = 0;
            this.what = what == null || what.isEmpty() ? "not a cable" : what;
        }

        /** 计划格上不是线缆（别的方块/管道/机器）。 */
        public static ObservedCable nonCable(String what) {
            return new ObservedCable(what);
        }

        public String describe() {
            if (!cable) return "non-cable(" + what + ")";
            return "cable " + voltage + "V/" + maxAmps + "A loss=" + lossPerMeter + (insulated ? " insulated" : " bare")
                    + (cableId.isEmpty() ? "" : " id=" + cableId) + " mask=0x" + Integer.toHexString(connectionMask);
        }
    }

    /**
     * 实际读数是否符合计划线缆 id 的规格。
     * <ul>
     *   <li>catalog 有该 id → 电压/安培/线损/绝缘必须完全相等；observed 有 id 时还必须相等。</li>
     *   <li>catalog 没有该 id（无头/表未加载）→ 只有 observed.cableId 与 id 相等才认（不猜规格）。</li>
     * </ul>
     */
    public static boolean matchesExpected(ObservedCable obs, String expectedId, CableCatalog catalog) {
        if (obs == null || !obs.cable || expectedId == null || expectedId.isEmpty()) return false;
        CableSpec expected = catalog == null ? null : catalog.specById(expectedId);
        if (expected == null) return expectedId.equals(obs.cableId);
        if (!obs.cableId.isEmpty() && !expectedId.equals(obs.cableId)) return false;
        return obs.voltage == expected.voltage && obs.maxAmps == expected.maxAmps
                && obs.lossPerMeter == expected.lossPerMeter && obs.insulated == expected.insulated;
    }

    public static PowerVerification verify(PowerPlan plan, Map<BlockPos3, ObservedCable> observed,
                                           CableCatalog catalog) {
        return verify(plan, observed, catalog, 0L, System.currentTimeMillis());
    }

    public static PowerVerification verify(PowerPlan plan, Map<BlockPos3, ObservedCable> observed,
                                           CableCatalog catalog, long sourceActiveAt, long checkedAt) {
        if (plan == null) {
            return new PowerVerification(PowerVerification.Verdict.UNKNOWN, 0L, 0, sourceActiveAt, checkedAt,
                    "缺少供电计划");
        }
        Map<BlockPos3, ObservedCable> obs = observed == null ? Collections.<BlockPos3, ObservedCable>emptyMap() : observed;
        CableCatalog cat = catalog == null ? CableCatalog.empty() : catalog;

        // 计划格 → 线缆 id（cellCableIds 是权威；旧/残缺数据从 routes 推导）
        Map<BlockPos3, String> cellIds = new TreeMap<>(PowerPlan.POS_ORDER);
        cellIds.putAll(plan.cellCableIds);
        if (cellIds.isEmpty()) {
            for (PowerRoute r : plan.routes) {
                for (BlockPos3 c : r.cells) cellIds.putIfAbsent(c, r.cableId);
            }
        }
        if (cellIds.isEmpty()) {
            return new PowerVerification(PowerVerification.Verdict.UNKNOWN, 0L, 0, sourceActiveAt, checkedAt,
                    "计划中没有可核对的线缆");
        }
        Map<BlockPos3, Integer> ampsAt = new TreeMap<>(PowerPlan.POS_ORDER);
        ampsAt.putAll(plan.cellAmps);
        if (ampsAt.isEmpty()) {
            for (PowerRoute r : plan.routes) {
                for (BlockPos3 c : r.cells) {
                    Integer old = ampsAt.get(c);
                    ampsAt.put(c, old == null ? r.amps : old + r.amps);
                }
            }
        }

        // 1) 落地 + 规格
        for (Map.Entry<BlockPos3, String> e : cellIds.entrySet()) {
            BlockPos3 cell = e.getKey();
            String expectedId = e.getValue();
            ObservedCable c = obs.get(cell);
            if (c == null) {
                return fail(PowerVerification.Verdict.BROKEN_LINK, sourceActiveAt, checkedAt,
                        "计划线缆缺失 @" + cell + "（应为 " + expectedId + "）");
            }
            if (!c.cable) {
                return fail(PowerVerification.Verdict.SPEC_MISMATCH, sourceActiveAt, checkedAt,
                        "计划线缆格 @" + cell + " 不是线缆: " + c.describe());
            }
            if (!matchesExpected(c, expectedId, cat)) {
                CableSpec spec = cat.specById(expectedId);
                return fail(PowerVerification.Verdict.SPEC_MISMATCH, sourceActiveAt, checkedAt,
                        "线缆规格不符 @" + cell + ": 计划 " + expectedId + (spec == null ? "" : " " + spec)
                                + "，实际 " + c.describe());
            }
        }

        // 2) 连接纯净 + 计划面
        Set<BlockPos3> cells = new LinkedHashSet<>(cellIds.keySet());
        Set<BlockPos3> endpoints = new HashSet<>();
        for (PowerRoute r : plan.routes) {
            if (r.sourcePos != null) endpoints.add(r.sourcePos);
            if (r.sinkPos != null) endpoints.add(r.sinkPos);
        }
        for (BlockPos3 cell : cells) {
            ObservedCable c = obs.get(cell);
            int required = plan.faceMaskAt(cell);
            if (required != 0) {
                int missing = required & ~c.connectionMask & PowerDirs.ALL;
                if (missing != 0) {
                    return fail(PowerVerification.Verdict.BROKEN_LINK, sourceActiveAt, checkedAt,
                            "线缆 @" + cell + " 缺少计划连接面 0x" + Integer.toHexString(missing)
                                    + "（实际 0x" + Integer.toHexString(c.connectionMask) + "）");
                }
            }
            for (int dir = 0; dir < PowerDirs.COUNT; dir++) {
                if ((c.connectionMask & PowerDirs.bit(dir)) == 0) continue;
                BlockPos3 nb = PowerDirs.offset(cell, dir);
                if (cells.contains(nb) || endpoints.contains(nb)) continue;
                return fail(PowerVerification.Verdict.IMPURE_CONNECTION, sourceActiveAt, checkedAt,
                        "线缆 @" + cell + " 的 " + dirName(dir) + " 面连到了计划外的方块 @" + nb
                                + "（可能偷接/并网：需剪线钳断开或重新规划）");
            }
        }

        // 3) 连通（每条路线源邻格 → 汇邻格）+ 4) 电气复核
        long deliveredSum = 0L;
        int maxHops = 0;
        for (PowerRoute r : plan.routes) {
            if (r.cells.isEmpty()) {
                return fail(PowerVerification.Verdict.BROKEN_LINK, sourceActiveAt, checkedAt,
                        "计划路线 " + r.sourcePos + " → " + r.sinkPos + " 没有线缆格");
            }
            BlockPos3 first = r.cells.get(0);
            BlockPos3 last = r.cells.get(r.cells.size() - 1);
            if (PowerDirs.valid(r.sourceSide) && !PowerDirs.offset(r.sourcePos, r.sourceSide).equals(first)) {
                return fail(PowerVerification.Verdict.BROKEN_LINK, sourceActiveAt, checkedAt,
                        "计划路线 " + r.sourcePos + " → " + r.sinkPos + " 的首格与源连接面不一致");
            }
            if (PowerDirs.valid(r.sinkSide) && !PowerDirs.offset(r.sinkPos, r.sinkSide).equals(last)) {
                return fail(PowerVerification.Verdict.BROKEN_LINK, sourceActiveAt, checkedAt,
                        "计划路线 " + r.sourcePos + " → " + r.sinkPos + " 的末格与汇连接面不一致");
            }
            if (!reachable(first, last, cells, obs)) {
                int reached = reachableCount(first, cells, obs);
                return fail(PowerVerification.Verdict.BROKEN_LINK, sourceActiveAt, checkedAt,
                        "线缆网络不连通: 从源 @" + r.sourcePos + " 邻格 " + first + " 只能到达 " + reached
                                + " 格，到不了汇 @" + r.sinkPos + " 邻格 " + last);
            }
            int worstLoss = 0;
            for (BlockPos3 c : r.cells) {
                ObservedCable oc = obs.get(c);
                if (oc == null || !oc.cable) {
                    return fail(PowerVerification.Verdict.BROKEN_LINK, sourceActiveAt, checkedAt,
                            "路线经过的线缆缺失 @" + c);
                }
                Integer load = ampsAt.get(c);
                int amps = load == null ? r.amps : Math.max(load, r.amps);
                if (amps > oc.maxAmps) {
                    return fail(PowerVerification.Verdict.SPEC_MISMATCH, sourceActiveAt, checkedAt,
                            "线缆额定安培不足 @" + c + ": 需要 " + amps + "A，实际规格 " + oc.describe());
                }
                if (r.voltage > oc.voltage) {
                    return fail(PowerVerification.Verdict.SPEC_MISMATCH, sourceActiveAt, checkedAt,
                            "线缆额定电压不足 @" + c + ": 源电压 " + r.voltage + "V，实际规格 " + oc.describe());
                }
                worstLoss = Math.max(worstLoss, oc.lossPerMeter);
            }
            if (r.amps > 0) {
                long delivered = PowerMath.deliveredEuT(r.amps, r.voltage, r.cells.size(), worstLoss);
                if (delivered < r.euPerTick) {
                    return fail(PowerVerification.Verdict.LOSS_TOO_HIGH, sourceActiveAt, checkedAt,
                            "线损过高: " + r.sourcePos + " → " + r.sinkPos + " 走 " + r.cells.size() + " 格、线损 "
                                    + worstLoss + "/m 时只能送达 " + delivered + " EU/t < 需求 " + r.euPerTick + " EU/t");
                }
                deliveredSum = saturatingAdd(deliveredSum, delivered);
                maxHops = Math.max(maxHops, r.cells.size());
            }
        }
        return new PowerVerification(PowerVerification.Verdict.STRUCTURAL_OK, deliveredSum, maxHops,
                sourceActiveAt, checkedAt, cells.size() + " 格线缆、" + plan.routes.size()
                + " 条线路：规格一致、连接纯净、全部连通且压降复核通过");
    }

    private static PowerVerification fail(PowerVerification.Verdict verdict, long sourceActiveAt, long checkedAt,
                                          String detail) {
        return new PowerVerification(verdict, 0L, 0, sourceActiveAt, checkedAt, detail);
    }

    /** 从 start 沿实际连接位（双向都连才算）可达的线缆格数。 */
    private static int reachableCount(BlockPos3 start, Set<BlockPos3> cells, Map<BlockPos3, ObservedCable> obs) {
        Set<BlockPos3> seen = reach(start, cells, obs);
        return seen.size();
    }

    private static boolean reachable(BlockPos3 start, BlockPos3 target, Set<BlockPos3> cells,
                                     Map<BlockPos3, ObservedCable> obs) {
        if (start == null || target == null) return false;
        if (!cells.contains(start) || !cells.contains(target)) return false;
        return reach(start, cells, obs).contains(target);
    }

    private static Set<BlockPos3> reach(BlockPos3 start, Set<BlockPos3> cells, Map<BlockPos3, ObservedCable> obs) {
        Set<BlockPos3> seen = new LinkedHashSet<>();
        ObservedCable sc = obs.get(start);
        if (sc == null || !sc.cable) return seen;
        ArrayDeque<BlockPos3> queue = new ArrayDeque<>();
        seen.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            BlockPos3 cur = queue.poll();
            ObservedCable cc = obs.get(cur);
            if (cc == null || !cc.cable) continue;
            for (int dir = 0; dir < PowerDirs.COUNT; dir++) {
                if ((cc.connectionMask & PowerDirs.bit(dir)) == 0) continue;
                BlockPos3 nb = PowerDirs.offset(cur, dir);
                if (!cells.contains(nb) || seen.contains(nb)) continue;
                ObservedCable nc = obs.get(nb);
                if (nc == null || !nc.cable) continue;
                if ((nc.connectionMask & PowerDirs.bit(PowerDirs.OPPOSITE[dir])) == 0) continue;
                seen.add(nb);
                queue.add(nb);
            }
        }
        return seen;
    }

    private static String dirName(int dir) {
        switch (dir) {
            case PowerDirs.DOWN: return "下(DOWN)";
            case PowerDirs.UP: return "上(UP)";
            case PowerDirs.NORTH: return "北(NORTH)";
            case PowerDirs.SOUTH: return "南(SOUTH)";
            case PowerDirs.WEST: return "西(WEST)";
            case PowerDirs.EAST: return "东(EAST)";
            default: return "?" + dir;
        }
    }

    private static long saturatingAdd(long a, long b) {
        if (b > 0L && a > Long.MAX_VALUE - b) return Long.MAX_VALUE;
        return a + b;
    }

}
