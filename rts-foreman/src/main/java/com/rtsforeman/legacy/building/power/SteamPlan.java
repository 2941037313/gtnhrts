package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 蒸汽规划结果（不可变）。
 *
 * <p>all-or-nothing：只要存在阻塞短缺（{@link Shortage#blocking()}），{@code routes} 一定为空；
 * {@link Shortage.Code#STEAM_PIPE_STOCK} 是唯一不阻塞的警示。语义与 {@link PowerPlan} 平行，只是把
 * 「线缆/EU/安培/电压」换成「管道/L/t/吞吐/温度」：{@code cellLoads} 是每根管道格上叠加的 L/t，
 * {@code cellPipeIds} 是每格管道 id，{@code sourceReservations} 是每台锅炉/蒸汽罐本次占用的 L/t。</p>
 */
public final class SteamPlan {
    public final List<SteamRoute> routes;
    /** 管道 id → 本 ticket 需要放置的格数（共享格只算一次）。 */
    public final Map<String, Integer> itemNeeds;
    /** 蒸汽源格 → 本 ticket 占用的 L/t。 */
    public final Map<BlockPos3, Long> sourceReservations;
    public final List<Shortage> shortages;
    /** 所有 sink 的需求峰值之和（L/t）。 */
    public final long demandLt;
    /** 本 ticket 向源预占的 L/t 之和。 */
    public final long reservedLt;
    /** 管道格 → 叠加后的流量（L/t）。 */
    public final Map<BlockPos3, Long> cellLoads;
    /** 管道格 → 管道 id。 */
    public final Map<BlockPos3, String> cellPipeIds;

    public SteamPlan(List<SteamRoute> routes, Map<String, Integer> itemNeeds,
                     Map<BlockPos3, Long> sourceReservations, List<Shortage> shortages,
                     long demandLt, long reservedLt, Map<BlockPos3, Long> cellLoads,
                     Map<BlockPos3, String> cellPipeIds) {
        this.routes = Collections.unmodifiableList(new ArrayList<>(
                routes == null ? Collections.<SteamRoute>emptyList() : routes));
        Map<String, Integer> needs = new TreeMap<>();
        if (itemNeeds != null) needs.putAll(itemNeeds);
        this.itemNeeds = Collections.unmodifiableMap(needs);
        Map<BlockPos3, Long> res = new TreeMap<>(PowerPlan.POS_ORDER);
        if (sourceReservations != null) res.putAll(sourceReservations);
        this.sourceReservations = Collections.unmodifiableMap(res);
        List<Shortage> sh = new ArrayList<>();
        if (shortages != null) for (Shortage s : shortages) if (s != null) sh.add(s);
        this.shortages = Collections.unmodifiableList(sh);
        this.demandLt = demandLt;
        this.reservedLt = reservedLt;
        Map<BlockPos3, Long> loads = new TreeMap<>(PowerPlan.POS_ORDER);
        if (cellLoads != null) loads.putAll(cellLoads);
        this.cellLoads = Collections.unmodifiableMap(loads);
        Map<BlockPos3, String> ids = new TreeMap<>(PowerPlan.POS_ORDER);
        if (cellPipeIds != null) ids.putAll(cellPipeIds);
        this.cellPipeIds = Collections.unmodifiableMap(ids);
    }

    public static SteamPlan failed(List<Shortage> shortages, long demandLt) {
        return new SteamPlan(Collections.<SteamRoute>emptyList(), Collections.<String, Integer>emptyMap(),
                Collections.<BlockPos3, Long>emptyMap(), shortages, demandLt, 0L,
                Collections.<BlockPos3, Long>emptyMap(), Collections.<BlockPos3, String>emptyMap());
    }

    public static SteamPlan empty() {
        return failed(Collections.<Shortage>emptyList(), 0L);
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

    /** 本 ticket 管道格总数（共享格只算一次）。 */
    public int pipeCount() {
        return cellLoads.size();
    }

    /** 某管道格所有路线 faceMask 的并集（共享格的面会叠加）；不是管道格返回 0。 */
    public int faceMaskAt(BlockPos3 pos) {
        int mask = 0;
        for (SteamRoute r : routes) {
            for (int i = 0; i < r.cells.size(); i++) {
                if (r.cells.get(i).equals(pos)) {
                    mask |= r.faceMask[i];
                    break;
                }
            }
        }
        return mask;
    }

    /** 需要放置的管道格（有序，可交给投影链）。 */
    public List<BlockPos3> allPipeCells() {
        return new ArrayList<>(cellLoads.keySet());
    }

    /** 按管道 id 取需要放置的格子；没有返回空列表。 */
    public List<BlockPos3> cellsForPipe(String pipeId) {
        List<BlockPos3> out = new ArrayList<>();
        for (Map.Entry<BlockPos3, String> e : cellPipeIds.entrySet()) {
            if (e.getValue().equals(pipeId)) out.add(e.getKey());
        }
        return out;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("SteamPlan{feasible=").append(feasible())
                .append(" routes=").append(routes.size())
                .append(" pipeCells=").append(cellLoads.size())
                .append(" demand=").append(demandLt).append("L/t reserved=").append(reservedLt).append("L/t");
        Shortage p = primaryShortage();
        if (p != null) sb.append(" primary=").append(p.summary());
        return sb.append('}').toString();
    }
}
