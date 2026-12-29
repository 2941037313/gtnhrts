package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * S4 蒸汽：把「锅炉/蒸汽罐 → 蒸汽管 → 用汽机器」的规划适配到已验证的 {@link PowerPlanner} 上
 * （不复制 A* / 共享干线 / L 形 / 邻接禁区逻辑）。
 *
 * <p>适配规则（只在 {@link #plan} 内部存在，结果已翻回蒸汽语义）：<br>
 * - 管道 {@link SteamPipeSpec} → {@link CableSpec}：只保留可用于该蒸汽温度的单通道气密管道；
 *   {@code voltage = PSEUDO_VOLTAGE}，{@code maxAmps = throughputLt}，{@code lossPerMeter = 0}，
 *   {@code insulated = true}（「可用」已由温度/气密/通道过滤表达）；<br>
 * - 蒸汽源 {@link SteamSourceCandidate} → {@link SourceCandidate}：{@code voltage = PSEUDO_VOLTAGE}，
 *   {@code amps = ratedLt}，{@code producing = true}（已过滤不可用源；persistent/sustained 原样带上）；<br>
 * - {@link SteamDemand} → {@link PowerDemand}：{@code voltage = PSEUDO_VOLTAGE}，{@code amps = euPerTick = L/t}。<br>
 * 于是 {@code PowerPlanner} 的「amp 叠加 ≤ 管道额定 amp」正好就是「共享管道上的 L/t 之和 ≤ 吞吐量」；
 * 伪电压同一常量、零损耗，所以电气上的电压不符/线损分支在蒸汽里不会触发。</p>
 *
 * <p>返回的短缺码会翻成蒸汽专用码（{@code NO_STEAM_SOURCE/STEAM_SOURCE_LT/NO_STEAM_PIPE/STEAM_PIPE_STOCK/
 * STEAM_PIPE_LIMIT}），{@code NO_ROUTE/ROUTE_TOO_LONG/NODE_LIMIT/UNLOADED} 沿用。</p>
 */
public final class SteamPlanner {
    private SteamPlanner() {}

    /**
     * @param req     蒸汽需求与上限（不会修改）
     * @param grid    有界网格快照（与供电共用 {@link PowerGrid}：只走 OPEN=空气格；SINK/SOURCE/BLOCKED/UNLOADED 等）
     * @param sources 锅炉/蒸汽罐候选（不会修改；不可用源被忽略）
     * @param pipes   管道规格表 + 库存（可为空 → NO_STEAM_PIPE）
     */
    public static SteamPlan plan(SteamPlanRequest req, PowerGrid grid,
                                 List<SteamSourceCandidate> sources, SteamPipeCatalog pipes) {
        if (req == null) throw new IllegalArgumentException("req must not be null");
        if (grid == null) throw new IllegalArgumentException("grid must not be null");
        SteamPipeCatalog cat = pipes == null ? SteamPipeCatalog.empty() : pipes;
        List<SteamSourceCandidate> src = sources == null
                ? Collections.<SteamSourceCandidate>emptyList() : sources;

        List<PowerDemand> powerDemands = new ArrayList<>();
        for (SteamDemand d : req.demands) {
            if (d == null || d.litersPerTick <= 0L) continue;
            int amps = d.litersPerTick >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) d.litersPerTick;
            powerDemands.add(new PowerDemand(d.sinkPos, d.label, 0, SteamMath.PSEUDO_VOLTAGE, amps,
                    d.litersPerTick, d.estimated, d.demandSource, d.acceptSides));
        }

        List<SourceCandidate> powerSources = new ArrayList<>();
        for (SteamSourceCandidate s : src) {
            if (s == null || !s.available()) continue;
            int amps = s.ratedLt >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) s.ratedLt;
            long ratedEu = (long) SteamMath.PSEUDO_VOLTAGE * (long) amps;
            powerSources.add(new SourceCandidate(s.pos, SourceCandidate.Kind.GENERATOR,
                    SteamMath.PSEUDO_VOLTAGE, amps, s.storedLt, ratedEu, true, s.outputMask, s.sustained));
        }

        List<CableSpec> cableSpecs = new ArrayList<>();
        for (SteamPipeSpec p : cat.specs()) {
            if (p == null || p.throughputLt <= 0 || !p.adequateFor(0L, req.steamTemperature)) continue;
            cableSpecs.add(new CableSpec(p.id, SteamMath.PSEUDO_VOLTAGE, p.throughputLt, 0, true, p.source));
        }
        CableCatalog cables = CableCatalog.of(cableSpecs, cat.stock());

        Map<BlockPos3, Integer> reserved = new LinkedHashMap<>();
        for (Map.Entry<BlockPos3, Long> e : req.alreadyReservedLt.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0L) continue;
            reserved.put(e.getKey(), e.getValue() >= Integer.MAX_VALUE
                    ? Integer.MAX_VALUE : (int) (long) e.getValue());
        }

        PowerPlanRequest powerReq = PowerPlanRequest.builder()
                .demands(powerDemands)
                .horizontalMargin(req.horizontalMargin)
                .verticalMargin(req.verticalMargin)
                .maxRouteLength(req.maxRouteLength)
                .maxCablePerTicket(req.maxPipePerTicket)
                .maxNodes(req.maxNodes)
                .ampSafety(req.capacitySafety)
                .allowTrunkShare(req.allowTrunkShare)
                .allowBrownout(false)
                .preferLShape(req.preferLShape)
                .alreadyReservedAmps(reserved)
                .build();

        PowerPlan plan = PowerPlanner.plan(powerReq, grid, powerSources, cables);
        return adapt(plan, req.steamTemperature);
    }

    private static SteamPlan adapt(PowerPlan plan, int steamTemperature) {
        List<SteamRoute> routes = new ArrayList<>();
        for (PowerRoute r : plan.routes) {
            routes.add(new SteamRoute(r.sourcePos, r.sourceSide, r.sinkPos, r.sinkSide, r.cells, r.faceMask,
                    r.cableId, r.amps, r.hops, r.sharesTrunk));
        }
        Map<BlockPos3, Long> reservations = new TreeMap<>(PowerPlan.POS_ORDER);
        long reservedLt = 0L;
        for (Map.Entry<BlockPos3, Integer> e : plan.ampReservations.entrySet()) {
            long v = e.getValue() == null ? 0L : e.getValue().longValue();
            reservations.put(e.getKey(), v);
            reservedLt = SteamMath.saturatingAdd(reservedLt, v);
        }
        Map<BlockPos3, Long> loads = new TreeMap<>(PowerPlan.POS_ORDER);
        for (Map.Entry<BlockPos3, Integer> e : plan.cellAmps.entrySet()) {
            loads.put(e.getKey(), e.getValue() == null ? 0L : e.getValue().longValue());
        }
        return new SteamPlan(routes, plan.itemNeeds, reservations, mapShortages(plan.shortages, steamTemperature),
                plan.demandEuT, reservedLt, loads, plan.cellCableIds);
    }

    /** 把供电语义的短缺翻成蒸汽码/蒸汽文案（数值仍是 L/t）。 */
    static List<Shortage> mapShortages(List<Shortage> in, int steamTemperature) {
        List<Shortage> out = new ArrayList<>();
        if (in == null) return out;
        for (Shortage s : in) {
            if (s == null) continue;
            Shortage.Code c = s.code;
            String detail = s.detail == null ? "" : s.detail;
            switch (c) {
                case NO_SOURCE:
                    c = Shortage.Code.NO_STEAM_SOURCE;
                    detail = "附近没有可用的锅炉/蒸汽罐（需要 " + s.needed + " L/t）";
                    break;
                case SOURCE_AMPS:
                    c = Shortage.Code.STEAM_SOURCE_LT;
                    detail = "锅炉/蒸汽罐 @" + s.sourcePos + " 可用 " + s.have + " L/t，本次需要 " + s.needed
                            + " L/t：加一台锅炉/蒸汽罐，或分流到多个蒸汽源";
                    break;
                case NO_CABLE_SPEC:
                    c = Shortage.Code.NO_STEAM_PIPE;
                    detail = "没有 ≥" + s.needed + " L/t、耐热 ≥" + steamTemperature
                            + "K 且气密的单通道蒸汽管道（至少需要青铜流体管）";
                    break;
                case CABLE_STOCK:
                    c = Shortage.Code.STEAM_PIPE_STOCK;
                    detail = detail.replace("线缆", "管道");
                    break;
                case CABLE_LIMIT:
                    c = Shortage.Code.STEAM_PIPE_LIMIT;
                    detail = detail.replace("线缆", "管道");
                    break;
                default:
                    detail = detail.replace("线缆", "管道").replace("电源", "蒸汽源");
                    break;
            }
            out.add(new Shortage(c, s.sinkPos, s.sourcePos, s.needed, s.have, detail));
        }
        return out;
    }
}
