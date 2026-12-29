package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.building.power.PowerTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 线缆规格选择：只选绝缘、电压/安培够、电压档→线损→安培余量→库存→id，以及缺规格/缺库存的短缺。 */
class CableSelectionTest {
    private static Map<String, Integer> stock(Object... kv) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], (Integer) kv[i + 1]);
        return m;
    }

    @Test
    void selectionFiltersBareAndInadequateCables() {
        CableSpec tin1 = new CableSpec("tin1", 32, 1, 1, true);
        CableSpec tin4 = new CableSpec("tin4", 32, 4, 2, true);
        CableSpec gold1 = new CableSpec("gold1", 128, 1, 1, true);
        CableCatalog cat = CableCatalog.of(Arrays.asList(TIN_BARE, tin1, tin4, gold1));

        assertEquals("tin1", cat.select(32, 1).id);
        assertEquals("tin4", cat.select(32, 2).id, "1A 不够 → 选 4A");
        assertEquals("tin4", cat.select(32, 4).id);
        assertEquals("gold1", cat.select(128, 1).id, "低压档不够 → 选高电压等级");
        assertNull(cat.select(512, 1), "没有 ≥512V 的线缆");
        assertNull(cat.select(32, 5), "没有 ≥5A 的线缆");
        assertNull(CableCatalog.of(Collections.singletonList(TIN_BARE)).select(32, 1), "裸线永不被选");
        assertNull(CableCatalog.empty().select(32, 1));
    }

    @Test
    void preferenceIsVoltageThenLossThenAmpsThenStockThenId() {
        // 1) 电压档优先于线损：HV 线 loss0 也排在 LV 线之前（低电压额定更便宜）
        CableSpec hv = new CableSpec("a_hv", 128, 1, 0, true);
        CableSpec lv = new CableSpec("z_lv", 32, 1, 5, true);
        assertEquals("z_lv", CableCatalog.of(Arrays.asList(hv, lv)).select(32, 1).id);

        // 2) 同电压 → 线损小者优先
        CableSpec loss2 = new CableSpec("a_loss2", 32, 1, 2, true);
        CableSpec loss1 = new CableSpec("z_loss1", 32, 1, 1, true);
        assertEquals("z_loss1", CableCatalog.of(Arrays.asList(loss2, loss1)).select(32, 1).id);

        // 3) 同电压同线损 → 安培余量最小（够用就好）
        CableSpec amp4 = new CableSpec("a_amp4", 32, 4, 1, true);
        CableSpec amp1 = new CableSpec("z_amp1", 32, 1, 1, true);
        assertEquals("z_amp1", CableCatalog.of(Arrays.asList(amp4, amp1)).select(32, 1).id);
        assertEquals("a_amp4", CableCatalog.of(Arrays.asList(amp4, amp1)).select(32, 2).id);

        // 4) 同规格 → 有库存（或库存未知）优先于缺货
        CableSpec outOfStock = new CableSpec("aaa", 32, 1, 1, true);
        CableSpec inStock = new CableSpec("zzz", 32, 1, 1, true);
        CableCatalog withStock = CableCatalog.of(Arrays.asList(outOfStock, inStock)).withStock(stock("aaa", 0, "zzz", 2));
        assertEquals("zzz", withStock.select(32, 1).id);
        // 库存未知（缺 key）也视作可用，仍按 id 字典序
        CableCatalog unknownStock = CableCatalog.of(Arrays.asList(outOfStock, inStock)).withStock(stock("aaa", 0));
        assertEquals("zzz", unknownStock.select(32, 1).id);

        // 5) 同规格都有库存 → id 字典序
        CableSpec a = new CableSpec("aaa", 32, 1, 1, true);
        CableSpec b = new CableSpec("bbb", 32, 1, 1, true);
        CableCatalog both = CableCatalog.of(Arrays.asList(b, a)).withStock(stock("aaa", 3, "bbb", 3));
        assertEquals("aaa", both.select(32, 1).id);
    }

    @Test
    void selectableDoesNotMutateCatalogAndStockLookup() {
        List<CableSpec> input = new ArrayList<>(Arrays.asList(COPPER4, TIN));
        CableCatalog cat = CableCatalog.of(input, stock("tin:cableGt01", 7));
        List<CableSpec> sel = cat.selectable(32, 1);
        assertEquals(2, sel.size());
        assertEquals("tin:cableGt01", sel.get(0).id);
        assertEquals("copper:cableGt04", sel.get(1).id);
        // 原输入列表顺序不变
        assertEquals(COPPER4, input.get(0));
        // 排序结果独立于内部存储
        Collections.reverse(sel);
        assertEquals("tin:cableGt01", cat.selectable(32, 1).get(0).id);
        assertEquals(7, cat.stockOf("tin:cableGt01"));
        assertEquals(-1, cat.stockOf("unknown"));
        assertEquals(-1, cat.withStock(stock("tin:cableGt01", -1)).stockOf("tin:cableGt01"));
    }

    @Test
    void noInsulatedCableAdequateGivesNoCableSpecShortage() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        // 只有裸线 → NO_CABLE_SPEC
        PowerPlan bareOnly = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(lv(t, 20))), grid,
                Collections.singletonList(source(s, 32, 4)), CableCatalog.of(Collections.singletonList(TIN_BARE)));
        assertFalse(bareOnly.feasible());
        assertEquals(Shortage.Code.NO_CABLE_SPEC, bareOnly.primaryShortage().code);
        assertTrue(bareOnly.routes.isEmpty());

        // 只有 1A 线，但需求 2A → NO_CABLE_SPEC
        PowerDemand twoAmps = PowerDemand.of(t, "big", 1, 2, 60, false, "test");
        PowerPlan tooWeak = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(twoAmps)), grid,
                Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertFalse(tooWeak.feasible());
        assertEquals(Shortage.Code.NO_CABLE_SPEC, tooWeak.primaryShortage().code);
    }

    @Test
    void stockShortageIsWarningOnlyAndDoesNotBlockPlan() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        PowerPlanRequest req = PowerPlanRequest.of(Collections.singletonList(lv(t, 20)));
        CableCatalog shortStock = tinOnly().withStock(stock("tin:cableGt01", 1));

        PowerPlan plan = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), shortStock);
        assertTrue(plan.feasible(), "CABLE_STOCK 不应阻塞规划");
        assertEquals(1, plan.routes.size());
        assertEquals(2, plan.itemNeeds.get("tin:cableGt01").intValue());
        Shortage warn = plan.warnings().get(0);
        assertEquals(Shortage.Code.CABLE_STOCK, warn.code);
        assertFalse(warn.blocking());
        assertEquals(2L, warn.needed);
        assertEquals(1L, warn.have);
        assertTrue(plan.blockingShortages().isEmpty());

        // 库存够 / 未知：都没有警示
        assertTrue(PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)),
                tinOnly().withStock(stock("tin:cableGt01", 5))).warnings().isEmpty());
        assertTrue(PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), tinOnly()).warnings().isEmpty());
    }

    @Test
    void oreDictionaryCatalogNeverThrowsAndIsUsable() {
        CableCatalog cat = CableCatalog.fromOreDictionary();
        assertNotNull(cat);
        assertNotNull(cat.specs());
        // 真实 env 下可能为空（无 GT）或有内容（GT5U 开发依赖）；两者都不允许抛异常
        for (CableSpec cs : cat.specs()) {
            assertNotNull(cs.id);
            assertTrue(cs.maxAmps >= 1);
            assertTrue(cs.voltage >= 0);
            assertTrue(cs.lossPerMeter >= 0);
        }
    }
}
