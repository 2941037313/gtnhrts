package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 供电规划结果（不可变）。
 *
 * <p>all-or-nothing：只要存在阻塞短缺（{@link Shortage#blocking()}），{@code routes} 一定为空；
 * {@link Shortage.Code#CABLE_STOCK} 是唯一不阻塞的警示。{@code cellAmps}/{@code cellCableIds} 给出
 * 每个线缆格（共享干线已叠加）的电流与线缆 id，供验证/调试。</p>
 */
public final class PowerPlan {
    public static final Comparator<BlockPos3> POS_ORDER = new Comparator<BlockPos3>() {
        @Override
        public int compare(BlockPos3 a, BlockPos3 b) {
            int c = Integer.compare(a.x, b.x);
            if (c != 0) return c;
            c = Integer.compare(a.y, b.y);
            if (c != 0) return c;
            return Integer.compare(a.z, b.z);
        }
    };

    public final List<PowerRoute> routes;
    /** 线缆 id → 本 ticket 需要放置的格数（共享格只算一次）。 */
    public final Map<String, Integer> itemNeeds;
    /** 电源格 → 本 ticket 占用的安培数。 */
    public final Map<BlockPos3, Integer> ampReservations;
    public final List<Shortage> shortages;
    /** 所有 sink 的需求峰值之和。 */
    public final long demandEuT;
    /** 本 ticket 预占的额定 EU/t（Σ 源占用 A × 源电压）。 */
    public final long reservedEuT;
    public final int maxTier;
    /** 线缆格 → 叠加后的电流（A）。 */
    public final Map<BlockPos3, Integer> cellAmps;
    /** 线缆格 → 线缆 id。 */
    public final Map<BlockPos3, String> cellCableIds;

    public PowerPlan(List<PowerRoute> routes, Map<String, Integer> itemNeeds,
                     Map<BlockPos3, Integer> ampReservations, List<Shortage> shortages,
                     long demandEuT, long reservedEuT, int maxTier,
                     Map<BlockPos3, Integer> cellAmps, Map<BlockPos3, String> cellCableIds) {
        this.routes = Collections.unmodifiableList(new ArrayList<>(routes == null ? Collections.<PowerRoute>emptyList() : routes));
        Map<String, Integer> needs = new TreeMap<>();
        if (itemNeeds != null) needs.putAll(itemNeeds);
        this.itemNeeds = Collections.unmodifiableMap(needs);
        Map<BlockPos3, Integer> res = new TreeMap<>(POS_ORDER);
        if (ampReservations != null) res.putAll(ampReservations);
        this.ampReservations = Collections.unmodifiableMap(res);
        List<Shortage> sh = new ArrayList<>();
        if (shortages != null) for (Shortage s : shortages) if (s != null) sh.add(s);
        this.shortages = Collections.unmodifiableList(sh);
        this.demandEuT = demandEuT;
        this.reservedEuT = reservedEuT;
        this.maxTier = maxTier;
        Map<BlockPos3, Integer> amps = new TreeMap<>(POS_ORDER);
        if (cellAmps != null) amps.putAll(cellAmps);
        this.cellAmps = Collections.unmodifiableMap(amps);
        Map<BlockPos3, String> ids = new TreeMap<>(POS_ORDER);
        if (cellCableIds != null) ids.putAll(cellCableIds);
        this.cellCableIds = Collections.unmodifiableMap(ids);
    }

    public static PowerPlan failed(List<Shortage> shortages, long demandEuT, int maxTier) {
        return new PowerPlan(Collections.<PowerRoute>emptyList(), Collections.<String, Integer>emptyMap(),
                Collections.<BlockPos3, Integer>emptyMap(), shortages, demandEuT, 0L, maxTier,
                Collections.<BlockPos3, Integer>emptyMap(), Collections.<BlockPos3, String>emptyMap());
    }

    public static PowerPlan empty() {
        return failed(Collections.<Shortage>emptyList(), 0L, 0);
    }

    /** 没有阻塞短缺（空的 demand 列表也算可行）。 */
    public boolean feasible() {
        for (Shortage s : shortages) if (s.blocking()) return false;
        return true;
    }

    public List<Shortage> blockingShortages() {
        List<Shortage> out = new ArrayList<>();
        for (Shortage s : shortages) if (s.blocking()) out.add(s);
        return out;
    }

    public List<Shortage> warnings() {
        List<Shortage> out = new ArrayList<>();
        for (Shortage s : shortages) if (!s.blocking()) out.add(s);
        return out;
    }

    public Shortage primaryShortage() {
        for (Shortage s : shortages) if (s.blocking()) return s;
        return null;
    }

    /** 本 ticket 线缆格总数（共享格只算一次）。 */
    public int cableCount() {
        return cellAmps.size();
    }

    /** 某线缆格所有路线 faceMask 的并集（共享格的面会叠加）；不是线缆格返回 0。 */
    public int faceMaskAt(BlockPos3 pos) {
        int mask = 0;
        for (PowerRoute r : routes) {
            for (int i = 0; i < r.cells.size(); i++) {
                if (r.cells.get(i).equals(pos)) {
                    mask |= r.faceMask[i];
                    break;
                }
            }
        }
        return mask;
    }

    /** 需要放置的线缆格（有序，可交给投影链）。 */
    public List<BlockPos3> allCableCells() {
        return new ArrayList<>(cellAmps.keySet());
    }

    /** 按线缆 id 取需要放置的格子；没有返回空列表。 */
    public List<BlockPos3> cellsForCable(String cableId) {
        List<BlockPos3> out = new ArrayList<>();
        for (Map.Entry<BlockPos3, String> e : cellCableIds.entrySet()) {
            if (e.getValue().equals(cableId)) out.add(e.getKey());
        }
        return out;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("PowerPlan{feasible=").append(feasible())
                .append(" routes=").append(routes.size())
                .append(" cableCells=").append(cellAmps.size())
                .append(" demand=").append(demandEuT).append("EU/t reserved=").append(reservedEuT)
                .append("EU/t maxTier=").append(maxTier);
        Shortage p = primaryShortage();
        if (p != null) sb.append(" primary=").append(p.summary());
        return sb.append('}').toString();
    }
}
