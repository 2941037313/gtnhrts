package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S4 P2：供电结构验证（落地/规格/连接纯净/BFS 连通/压降复算/共享干线安培复核）。
 */
class PowerTicketVerifierTest {
    private static final BlockPos3 SOURCE = new BlockPos3(0, 0, 0);
    private static final int WE = PowerDirs.bit(PowerDirs.WEST) | PowerDirs.bit(PowerDirs.EAST);
    private static final CableSpec TIN = new CableSpec("tin:cableGt01", 32, 1, 1, true);
    private static final CableSpec COPPER4 = new CableSpec("copper:cableGt04", 32, 4, 1, true);

    private static CableCatalog tinCatalog() {
        return CableCatalog.of(Collections.singletonList(TIN));
    }

    /** 源 (0,0,0) → cells 个线缆格（x=1..cells）→ sink (cells+1,0,0)，每格 WE 面。 */
    private static PowerPlan chainPlan(int cells, int loss, int amps, long euPerTick, boolean requiredFaces) {
        List<BlockPos3> list = new ArrayList<>();
        for (int x = 1; x <= cells; x++) list.add(new BlockPos3(x, 0, 0));
        int[] masks = new int[cells];
        if (requiredFaces) Arrays.fill(masks, WE);
        BlockPos3 sink = new BlockPos3(cells + 1, 0, 0);
        PowerRoute r = new PowerRoute(SOURCE, PowerDirs.EAST, sink, PowerDirs.WEST, list, masks, TIN.id, amps, cells,
                PowerMath.deliveredEuT(amps, 32, cells, loss), false, euPerTick, 32);
        Map<BlockPos3, Integer> cellAmps = new LinkedHashMap<>();
        Map<BlockPos3, String> ids = new LinkedHashMap<>();
        for (BlockPos3 p : list) {
            cellAmps.put(p, amps);
            ids.put(p, TIN.id);
        }
        return new PowerPlan(Collections.singletonList(r), Collections.singletonMap(TIN.id, cells),
                Collections.singletonMap(SOURCE, amps), Collections.<Shortage>emptyList(), euPerTick,
                32L * amps, 1, cellAmps, ids);
    }

    private static Map<BlockPos3, PowerTicketVerifier.ObservedCable> observe(PowerPlan plan, CableSpec spec) {
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> m = new LinkedHashMap<>();
        for (BlockPos3 cell : plan.cellCableIds.keySet()) {
            m.put(cell, new PowerTicketVerifier.ObservedCable(spec.id, spec.voltage, spec.maxAmps,
                    spec.lossPerMeter, spec.insulated, plan.faceMaskAt(cell)));
        }
        return m;
    }

    private static void assertVerdict(PowerVerification.Verdict expected, PowerVerification v) {
        assertEquals(expected, v.verdict, v.detail);
    }

    @Test
    void validChainPassesAllChecks() {
        PowerPlan plan = chainPlan(3, 1, 1, 28L, true);
        PowerVerification v = PowerTicketVerifier.verify(plan, observe(plan, TIN), tinCatalog(), 12345L, 999L);
        assertVerdict(PowerVerification.Verdict.STRUCTURAL_OK, v);
        assertEquals(29L, v.deliveredEuT, "32V - 3m*1V/m = 29 EU/t");
        assertEquals(3, v.maxHops);
        assertEquals(12345L, v.sourceActiveAt);
        assertEquals(999L, v.checkedAt);
        assertTrue(v.detail.contains("3 格线缆"));
        assertTrue(v.verdict.ok());
    }

    @Test
    void exactLossBoundaryPassesAndOneShortFails() {
        PowerVerification ok = PowerTicketVerifier.verify(chainPlan(3, 1, 1, 29L, true),
                observe(chainPlan(3, 1, 1, 29L, true), TIN), tinCatalog());
        assertVerdict(PowerVerification.Verdict.STRUCTURAL_OK, ok);
        PowerPlan tooFar = chainPlan(3, 1, 1, 30L, true);
        PowerVerification loss = PowerTicketVerifier.verify(tooFar, observe(tooFar, TIN), tinCatalog());
        assertVerdict(PowerVerification.Verdict.LOSS_TOO_HIGH, loss);
        assertTrue(loss.detail.contains("29"), "detail 应给出实际可达 EU/t: " + loss.detail);
        assertTrue(loss.detail.contains("30"), "detail 应给出需求 EU/t: " + loss.detail);
    }

    @Test
    void missingCableCellIsBrokenLink() {
        PowerPlan plan = chainPlan(3, 1, 1, 28L, true);
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> obs = observe(plan, TIN);
        obs.remove(new BlockPos3(2, 0, 0));
        PowerVerification v = PowerTicketVerifier.verify(plan, obs, tinCatalog());
        assertVerdict(PowerVerification.Verdict.BROKEN_LINK, v);
        assertTrue(v.detail.contains("缺失"), v.detail);
    }

    @Test
    void clearedRequiredConnectionFaceIsBrokenLink() {
        PowerPlan plan = chainPlan(3, 1, 1, 28L, true);
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> obs = observe(plan, TIN);
        BlockPos3 first = new BlockPos3(1, 0, 0);
        obs.put(first, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true, PowerDirs.bit(PowerDirs.WEST)));
        PowerVerification v = PowerTicketVerifier.verify(plan, obs, tinCatalog());
        assertVerdict(PowerVerification.Verdict.BROKEN_LINK, v);
        assertTrue(v.detail.contains("连接面") || v.detail.contains("不连通"), v.detail);
    }

    @Test
    void disconnectedGraphIsCaughtByBfsEvenWhenFaceMaskIsAbsent() {
        // requiredFaces=false → 计划 faceMask 全 0（旧/残缺计划）：只能靠 BFS 发现断线
        PowerPlan plan = chainPlan(3, 1, 1, 28L, false);
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> obs = new LinkedHashMap<>();
        BlockPos3 c1 = new BlockPos3(1, 0, 0), c2 = new BlockPos3(2, 0, 0), c3 = new BlockPos3(3, 0, 0);
        obs.put(c1, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true, WE));
        // c2 只连西边（到 c1），不连东边（到 c3）
        obs.put(c2, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true, PowerDirs.bit(PowerDirs.WEST)));
        obs.put(c3, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true, WE));
        PowerVerification v = PowerTicketVerifier.verify(plan, obs, tinCatalog());
        assertVerdict(PowerVerification.Verdict.BROKEN_LINK, v);
        assertTrue(v.detail.contains("不连通"), v.detail);
    }

    @Test
    void asymmetricConnectionIsNotTraversable() {
        PowerPlan plan = chainPlan(3, 1, 1, 28L, false);
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> obs = new LinkedHashMap<>();
        BlockPos3 c1 = new BlockPos3(1, 0, 0), c2 = new BlockPos3(2, 0, 0), c3 = new BlockPos3(3, 0, 0);
        obs.put(c1, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true, WE));
        // c1 声称连东边，但 c2 没有回连西边 → 不构成连通
        obs.put(c2, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true, PowerDirs.bit(PowerDirs.EAST)));
        obs.put(c3, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true, WE));
        PowerVerification v = PowerTicketVerifier.verify(plan, obs, tinCatalog());
        assertVerdict(PowerVerification.Verdict.BROKEN_LINK, v);
    }

    @Test
    void wrongSpecPropertiesOrIdIsSpecMismatch() {
        PowerPlan plan = chainPlan(3, 1, 1, 28L, true);
        BlockPos3 mid = new BlockPos3(2, 0, 0);

        Map<BlockPos3, PowerTicketVerifier.ObservedCable> biggerAmps = observe(plan, TIN);
        biggerAmps.put(mid, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 2, 1, true, plan.faceMaskAt(mid)));
        assertVerdict(PowerVerification.Verdict.SPEC_MISMATCH,
                PowerTicketVerifier.verify(plan, biggerAmps, tinCatalog()));

        Map<BlockPos3, PowerTicketVerifier.ObservedCable> wrongId = observe(plan, TIN);
        wrongId.put(mid, new PowerTicketVerifier.ObservedCable("gold:cableGt01", 128, 1, 1, true, plan.faceMaskAt(mid)));
        assertVerdict(PowerVerification.Verdict.SPEC_MISMATCH,
                PowerTicketVerifier.verify(plan, wrongId, tinCatalog()));

        Map<BlockPos3, PowerTicketVerifier.ObservedCable> wrongLoss = observe(plan, TIN);
        wrongLoss.put(mid, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 2, true, plan.faceMaskAt(mid)));
        assertVerdict(PowerVerification.Verdict.SPEC_MISMATCH,
                PowerTicketVerifier.verify(plan, wrongLoss, tinCatalog()));

        Map<BlockPos3, PowerTicketVerifier.ObservedCable> bare = observe(plan, TIN);
        bare.put(mid, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, false, plan.faceMaskAt(mid)));
        assertVerdict(PowerVerification.Verdict.SPEC_MISMATCH,
                PowerTicketVerifier.verify(plan, bare, tinCatalog()));

        Map<BlockPos3, PowerTicketVerifier.ObservedCable> nonCable = observe(plan, TIN);
        nonCable.put(mid, PowerTicketVerifier.ObservedCable.nonCable("minecraft:stone"));
        PowerVerification nc = PowerTicketVerifier.verify(plan, nonCable, tinCatalog());
        assertVerdict(PowerVerification.Verdict.SPEC_MISMATCH, nc);
        assertTrue(nc.detail.contains("不是线缆"), nc.detail);
    }

    @Test
    void unknownActualSpecIsNotAcceptedWhenCatalogAlsoLacksTheId() {
        PowerPlan plan = chainPlan(3, 1, 1, 28L, true);
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> obs = new LinkedHashMap<>();
        for (BlockPos3 cell : plan.cellCableIds.keySet()) {
            // 电压/安培/线损/绝缘恰好与 tin 相同，但 id 未知且 catalog 为空 → 不能猜成匹配
            obs.put(cell, new PowerTicketVerifier.ObservedCable("", 32, 1, 1, true, plan.faceMaskAt(cell)));
        }
        assertVerdict(PowerVerification.Verdict.SPEC_MISMATCH,
                PowerTicketVerifier.verify(plan, obs, CableCatalog.empty()));
        // catalog 有该 id 时同样的读数可通过（id 未知但规格完全一致）
        assertVerdict(PowerVerification.Verdict.STRUCTURAL_OK,
                PowerTicketVerifier.verify(plan, obs, tinCatalog()));
    }

    @Test
    void extraConnectionToUnownedNeighbourIsImpure() {
        PowerPlan plan = chainPlan(3, 1, 1, 28L, true);
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> obs = observe(plan, TIN);
        BlockPos3 mid = new BlockPos3(2, 0, 0);
        obs.put(mid, new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true,
                plan.faceMaskAt(mid) | PowerDirs.bit(PowerDirs.UP)));
        PowerVerification v = PowerTicketVerifier.verify(plan, obs, tinCatalog());
        assertVerdict(PowerVerification.Verdict.IMPURE_CONNECTION, v);
        assertTrue(v.detail.contains("计划外"), v.detail);
    }

    private static PowerPlan sharedPlan(String cableId, int cableMaxAmps) {
        BlockPos3 a = new BlockPos3(1, 0, 0), b = new BlockPos3(2, 0, 0);
        BlockPos3 sinkA = new BlockPos3(3, 0, 0), sinkB = new BlockPos3(2, 0, 1);
        int wS = PowerDirs.bit(PowerDirs.WEST) | PowerDirs.bit(PowerDirs.SOUTH);
        PowerRoute ra = new PowerRoute(SOURCE, PowerDirs.EAST, sinkA, PowerDirs.WEST,
                Arrays.asList(a, b), new int[]{WE, WE}, cableId, 1, 2,
                PowerMath.deliveredEuT(1, 32, 2, 1), true, 28L, 32);
        PowerRoute rb = new PowerRoute(SOURCE, PowerDirs.EAST, sinkB, PowerDirs.NORTH,
                Arrays.asList(a, b), new int[]{WE, wS}, cableId, 1, 2,
                PowerMath.deliveredEuT(1, 32, 2, 1), true, 28L, 32);
        Map<BlockPos3, Integer> cellAmps = new LinkedHashMap<>();
        cellAmps.put(a, 2);
        cellAmps.put(b, 2);
        Map<BlockPos3, String> ids = new LinkedHashMap<>();
        ids.put(a, cableId);
        ids.put(b, cableId);
        return new PowerPlan(Arrays.asList(ra, rb), Collections.singletonMap(cableId, 2),
                Collections.singletonMap(SOURCE, 2), Collections.<Shortage>emptyList(), 56L, 64L, 1,
                cellAmps, ids);
    }

    private static Map<BlockPos3, PowerTicketVerifier.ObservedCable> observeShared(PowerPlan plan, CableSpec spec) {
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> obs = new LinkedHashMap<>();
        for (BlockPos3 cell : plan.cellCableIds.keySet()) {
            obs.put(cell, new PowerTicketVerifier.ObservedCable(spec.id, spec.voltage, spec.maxAmps,
                    spec.lossPerMeter, spec.insulated, plan.faceMaskAt(cell)));
        }
        return obs;
    }

    @Test
    void sharedTrunkWithTwoSinksPassesAndBreakingTheTrunkFailsBothRoutes() {
        PowerPlan plan = sharedPlan(COPPER4.id, COPPER4.maxAmps);
        CableCatalog cat = CableCatalog.of(Collections.singletonList(COPPER4));
        Map<BlockPos3, PowerTicketVerifier.ObservedCable> obs = observeShared(plan, COPPER4);
        PowerVerification ok = PowerTicketVerifier.verify(plan, obs, cat);
        assertVerdict(PowerVerification.Verdict.STRUCTURAL_OK, ok);
        assertEquals(60L, ok.deliveredEuT, "两条路线各 30 EU/t");
        assertEquals(2, ok.maxHops);
        // 计划面：共享格 b 的并集包含 W|E|S
        BlockPos3 b = new BlockPos3(2, 0, 0);
        assertEquals(WE | PowerDirs.bit(PowerDirs.SOUTH), plan.faceMaskAt(b));

        // 断开主干：a 的东面、b 的西面都没连 → 两条路线都断
        BlockPos3 a = new BlockPos3(1, 0, 0);
        obs.put(a, new PowerTicketVerifier.ObservedCable(COPPER4.id, 32, 4, 1, true, PowerDirs.bit(PowerDirs.WEST)));
        obs.put(b, new PowerTicketVerifier.ObservedCable(COPPER4.id, 32, 4, 1, true, PowerDirs.bit(PowerDirs.SOUTH)));
        PowerVerification broken = PowerTicketVerifier.verify(plan, obs, cat);
        assertVerdict(PowerVerification.Verdict.BROKEN_LINK, broken);
    }

    @Test
    void sharedTrunkOverloadIsCaughtByAmpsRecheck() {
        // 计划把主干电流叠加到 2A，但线缆规格只有 1A（错误选线/实际换细线）→ 必须 SPEC_MISMATCH，不能 DONE
        CableSpec thin = new CableSpec("thin:cableGt04", 32, 1, 1, true);
        PowerPlan plan = sharedPlan(thin.id, thin.maxAmps);
        CableCatalog cat = CableCatalog.of(Collections.singletonList(thin));
        PowerVerification v = PowerTicketVerifier.verify(plan, observeShared(plan, thin), cat);
        assertVerdict(PowerVerification.Verdict.SPEC_MISMATCH, v);
        assertTrue(v.detail.contains("安培"), v.detail);
        assertFalse(v.verdict.ok());
    }

    @Test
    void emptyOrNullPlanIsUnknownNotSuccess() {
        PowerVerification empty = PowerTicketVerifier.verify(PowerPlan.empty(),
                Collections.<BlockPos3, PowerTicketVerifier.ObservedCable>emptyMap(), tinCatalog());
        assertVerdict(PowerVerification.Verdict.UNKNOWN, empty);
        PowerVerification missing = PowerTicketVerifier.verify(null,
                Collections.<BlockPos3, PowerTicketVerifier.ObservedCable>emptyMap(), tinCatalog());
        assertVerdict(PowerVerification.Verdict.UNKNOWN, missing);
    }

    @Test
    void matchesExpectedIsStrictOnPropertiesAndId() {
        CableCatalog cat = tinCatalog();
        assertTrue(PowerTicketVerifier.matchesExpected(
                new PowerTicketVerifier.ObservedCable("", 32, 1, 1, true, 0), TIN.id, cat));
        assertTrue(PowerTicketVerifier.matchesExpected(
                new PowerTicketVerifier.ObservedCable(TIN.id, 32, 1, 1, true, 0), TIN.id, cat));
        assertFalse(PowerTicketVerifier.matchesExpected(
                new PowerTicketVerifier.ObservedCable("other:id", 32, 1, 1, true, 0), TIN.id, cat));
        assertFalse(PowerTicketVerifier.matchesExpected(
                new PowerTicketVerifier.ObservedCable("", 32, 2, 1, true, 0), TIN.id, cat));
        assertFalse(PowerTicketVerifier.matchesExpected(
                PowerTicketVerifier.ObservedCable.nonCable("stone"), TIN.id, cat));
        assertFalse(PowerTicketVerifier.matchesExpected(null, TIN.id, cat));
        assertFalse(PowerTicketVerifier.matchesExpected(
                new PowerTicketVerifier.ObservedCable("", 32, 1, 1, true, 0), TIN.id, CableCatalog.empty()));
        assertTrue(PowerTicketVerifier.matchesExpected(
                new PowerTicketVerifier.ObservedCable("x:y", 32, 1, 1, true, 0), "x:y", CableCatalog.empty()));
    }
}
