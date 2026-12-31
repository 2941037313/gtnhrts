package com.gtnhrts;

import com.gtnhrts.production.lines.AdaptiveHarvestTracker;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.lines.VirtualMachineShadow;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 区域锁定显式多端口产线（单机代理 + 客户端虚拟机影子模拟器、多端口黑盒产线、仅输出被动产线）
 * 以及 4 级零手动定时器自适应收取机制的纯 Java 单元测试。
 */
class ProductionLineAndShadowTest {

    @Test
    void regionLockAndExplicitMultiPortIsolationEnforceZeroAutoGuessRules() {
        ProductionLineStore store = ProductionLineStore.get();
        store.clearAllInMemory();
        try {
            ItemKey ironOre = ItemKey.of("minecraft:iron_ore", 0, "Iron Ore");
            ItemKey coal = ItemKey.of("minecraft:coal", 0, "Coal");
            ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
            ItemKey stoneDust = ItemKey.of("gregtech:gt.metaitem.01", 2299, "Stone Dust");

            // 黑盒产线区域 [10,4,10 .. 18,8,18]，配有专用煤炭输入口、通用输入口、
            // 专用铁锭输出口以及通用副产物输出口
            PassiveBlacklistStore.Region bbRegion = new PassiveBlacklistStore.Region("OreLine", 10, 4, 10, 18, 8, 18);
            BlockPos3 inGeneric = new BlockPos3(10, 4, 10);
            BlockPos3 inCoal = new BlockPos3(10, 4, 11);
            BlockPos3 internalMachine = new BlockPos3(14, 5, 14);
            BlockPos3 internalBuffer = new BlockPos3(15, 5, 14);
            BlockPos3 outIron = new BlockPos3(18, 4, 10);
            BlockPos3 outGeneric = new BlockPos3(18, 4, 11);

            ProductionLine bb = ProductionLine.blackBox(
                    "bb_ore", "矿处黑箱线", bbRegion,
                    Arrays.asList(
                            ProductionLine.PortBinding.generic(inGeneric, ProductionLine.PortRole.INPUT_PORT),
                            ProductionLine.PortBinding.filtered(inCoal, ProductionLine.PortRole.INPUT_PORT,
                                    new HashSet<>(Collections.singletonList(coal.canonicalKey())), "Coal In")),
                    Arrays.asList(
                            ProductionLine.PortBinding.filtered(outIron, ProductionLine.PortRole.OUTPUT_PORT,
                                    new HashSet<>(Collections.singletonList(ironIngot.canonicalKey())), "Iron Out"),
                            ProductionLine.PortBinding.generic(outGeneric, ProductionLine.PortRole.OUTPUT_PORT)),
                    Collections.singletonList(new ProductionLine.LineRecipe(
                            "smelt_ore",
                            Arrays.asList(new RecipeStep.ItemAmount(ironOre, 1), new RecipeStep.ItemAmount(coal, 1)),
                            Arrays.asList(new RecipeStep.ItemAmount(ironIngot, 2), new RecipeStep.ItemAmount(stoneDust, 1)))));
            store.putLine(bb);

            // 被动乙烯产线 [30,4,10 .. 36,8,16]，输出口位于 (36,4,10)
            ItemKey ethylene = ItemKey.fluid("ethylene", "Ethylene");
            BlockPos3 passInternal = new BlockPos3(33, 5, 13);
            BlockPos3 passOut = new BlockPos3(36, 4, 10);
            ProductionLine passive = ProductionLine.passive(
                    "pass_eth", "乙烯被动线",
                    new PassiveBlacklistStore.Region("Ethylene", 30, 4, 10, 36, 8, 16),
                    Collections.singletonList(ProductionLine.PortBinding.generic(passOut, ProductionLine.PortRole.OUTPUT_PORT)),
                    Collections.singletonList(ethylene));
            store.putLine(passive);

            // 1. 产线内部机器与内部缓冲箱 100% 锁定隔离，禁止外部直接翻找
            assertTrue(store.isBlockedFromPublicMachine(internalMachine));
            assertTrue(store.isBlockedFromPublicStorageFetch(internalBuffer));
            assertTrue(store.isBlockedFromPublicDeposit(internalBuffer));
            assertTrue(store.isBlockedFromPublicMachine(passInternal));
            assertTrue(store.isBlockedFromPublicDeposit(passInternal));

            // 2. 通用进料箱和指定物料的进料箱都允许公共取存。
            assertFalse(store.isBlockedFromPublicStorageFetch(inGeneric));
            assertFalse(store.isBlockedFromPublicDeposit(inGeneric));
            assertFalse(store.isBlockedFromPublicStorageFetch(inCoal, null, ironIngot));
            assertFalse(store.isBlockedFromPublicDeposit(inCoal));

            // 3. 保护区内显式指定的出料箱也可作为普通仓储取存。
            assertFalse(store.isBlockedFromPublicStorageFetch(outIron));
            assertFalse(store.isBlockedFromPublicDeposit(outIron));
            assertFalse(store.isBlockedFromPublicDeposit(passOut));
            assertFalse(store.isBlockedFromPublicStorageFetch(passOut), "Passive OUTPUT_PORT must remain readable!");

            // 4. 路由投料时，带专用物品过滤的端口优先于通用无过滤端口
            assertEquals(inCoal, bb.findBestInputPortFor(coal).pos);
            assertEquals(inGeneric, bb.findBestInputPortFor(ironOre).pos);
            assertEquals(Collections.singletonList(outIron),
                    Collections.singletonList(bb.findOutputPortsFor(ironIngot).get(0).pos));
            assertEquals(outGeneric, bb.findOutputPortsFor(stoneDust).get(0).pos);

            // 5. 产线区域外的无关方块完全不受锁定影响
            BlockPos3 outside = new BlockPos3(100, 4, 100);
            assertFalse(store.isBlockedFromPublicMachine(outside));
            assertFalse(store.isBlockedFromPublicStorageFetch(outside));
            assertFalse(store.isBlockedFromPublicDeposit(outside));
        } finally {
            store.clearAllInMemory();
        }
    }

    @Test
    void virtualMachineShadowFreezesWhenInactivePredictsEarlyAndCalibratesSpeed() {
        ItemKey ironPlate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "Iron Plate");
        VirtualMachineShadow sh = new VirtualMachineShadow("proxy_bender", new BlockPos3(10, 4, 10));

        // HV 机器（等级 3）运行 LV 配方（等级 1，基准 100 tick） -> 超频 2 次 -> 单批仅需 25 tick！
        int ocDur = VirtualMachineShadow.computeOverclockedDuration(100, 1, 3);
        assertEquals(25, ocDur);

        // 投入 10 批原料（每批耗时 25 tick 产出 1 张铁板）
        sh.enqueueFedWork(ironPlate, 1, Collections.emptyList(), ocDur, 10);
        assertEquals(10, sh.getQueuedBatchCount());

        // 1. 机器工作指示灯熄灭（断电停机） -> 经过 200 tick，影子进度严格为 0，不产生虚假进度！
        for (int i = 0; i < 200; i++) {
            sh.tick(false);
        }
        assertEquals(0, sh.getPredictedOutputCount(ironPlate));
        assertEquals(10, sh.getQueuedBatchCount());

        // 2. 机器指示灯亮起运行 50 tick -> 精确预测已产出 2 张铁板，剩余 8 批仍在队列中！
        for (int i = 0; i < 50; i++) {
            sh.tick(true);
        }
        assertEquals(2, sh.getPredictedOutputCount(ironPlate));
        assertEquals(8, sh.getQueuedBatchCount());

        // 3. 实际打开容器发现该机器受世界加速器加成，50 tick 内实际已产出 8 张铁板（4.0 倍速）！
        Map<ItemKey, Integer> realChest = new LinkedHashMap<>();
        realChest.put(ironPlate, 8);
        sh.reconcileWithRealOutput(realChest, ironPlate, 1);
        // 预测缓存被强制校准覆写为真实值（8），同时速率因子 speedFactor 平滑向上自适应修正！
        assertEquals(8, sh.getPredictedOutputCount(ironPlate));
        assertTrue(sh.getSpeedFactor() > 1.8D, "speedFactor should auto-calibrate upward toward 4x, got " + sh.getSpeedFactor());

        // 4. 取走 5 张铁板后，影子缓存干净地扣减更新为剩余 3 张
        sh.recordHarvested(ironPlate, 5);
        assertEquals(3, sh.getPredictedOutputCount(ironPlate));
    }

    @Test
    void twoHundredConcurrentVirtualMachineShadowsTickUnderOneMillisecondPerTick() {
        ItemKey gear = ItemKey.of("gregtech:gt.metaitem.01", 31032, "Iron Gear");
        List<VirtualMachineShadow> fleet = new ArrayList<>(200);
        for (int i = 0; i < 200; i++) {
            VirtualMachineShadow sh = new VirtualMachineShadow("fleet_" + i, new BlockPos3(i, 4, 0));
            sh.enqueueFedWork(gear, 1, Collections.emptyList(), 40, 100);
            fleet.add(sh);
        }
        long startNs = System.nanoTime();
        for (int tick = 0; tick < 1000; tick++) {
            boolean active = (tick % 10) != 0; // 90% 的机器处于开机活跃状态
            for (int i = 0; i < fleet.size(); i++) {
                fleet.get(i).tick(active);
            }
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        // 200 台机器 * 1000 tick = 200,000 次影子模拟步进耗时必须远低于 250ms（即使在慢速 CI 上单 tick 也低于 0.25ms！）
        assertTrue(elapsedMs < 250L, "200 virtual machines x 1000 ticks took too long: " + elapsedMs + "ms");
        assertEquals(22, fleet.get(0).getPredictedOutputCount(gear)); // 900 个活跃 tick / 40 = 22 批产物
    }

    @Test
    void adaptiveHarvestTrackerSelectsAllFourZeroManualTimerTiersCorrectly() {
        // 第 1 级：客户端实时同步的抽屉 / 木桶 / GT 超级箱 -> 零开箱直接读取同步数据
        assertEquals(AdaptiveHarvestTracker.Tier.CLIENT_SYNCED_DIRECT,
                AdaptiveHarvestTracker.selectTier(false, true, 50, 400.0D, true));
        // 第 2 级：普通箱子、基准库存为 0、距离 <=16 且安装了 FindIt -> 走静默 FindIt 探测
        assertEquals(AdaptiveHarvestTracker.Tier.FINDIT_PROBE,
                AdaptiveHarvestTracker.selectTier(false, false, 0, 100.0D, true));
        // 第 3 级：普通箱子、基准库存 >0 或距离 >16 -> 采用指数移动平均 EMA + 带上限的指数退避轮询
        assertEquals(AdaptiveHarvestTracker.Tier.BACKOFF_EMA,
                AdaptiveHarvestTracker.selectTier(false, false, 12, 100.0D, true));
        assertEquals(AdaptiveHarvestTracker.Tier.BACKOFF_EMA,
                AdaptiveHarvestTracker.selectTier(false, false, 0, 400.0D, true));
        // 第 4 级：AE2 网络输出口 -> 原地打开随身/终端自适应查询 AE2 库存
        assertEquals(AdaptiveHarvestTracker.Tier.AE2_ADAPTIVE,
                AdaptiveHarvestTracker.selectTier(true, false, 0, 0.0D, true));

        // 验证指数退避间隔平滑递增并严格封顶于 MAX_BACKOFF_TICKS
        AdaptiveHarvestTracker t3 = new AdaptiveHarvestTracker(AdaptiveHarvestTracker.Tier.BACKOFF_EMA, 80.0D);
        int prev = t3.getTicksUntilNextProbe();
        for (int i = 0; i < 6; i++) {
            t3.recordEmptyProbe();
        }
        assertTrue(t3.getTicksUntilNextProbe() >= prev);
        assertTrue(t3.getTicksUntilNextProbe() <= AdaptiveHarvestTracker.MAX_BACKOFF_TICKS);
    }

    @Test
    void plannerPlansThroughBlackBoxAndPassiveLinesAndPersistsRoundTrip(@TempDir Path tmpDir) {
        ItemKey rawOre = ItemKey.of("gregtech:gt.blockores", 32, "Iron Ore");
        ItemKey steelIngot = ItemKey.of("gregtech:gt.metaitem.01", 11305, "Steel Ingot");
        ItemKey byproduct = ItemKey.of("gregtech:gt.metaitem.01", 2032, "Tiny Iron Dust");
        ItemKey oxygen = ItemKey.fluid("oxygen", "Oxygen");

        ProductionLine bb = ProductionLine.blackBox(
                "bb_steel", "钢材黑箱线",
                new PassiveBlacklistStore.Region("SteelBox", 0, 4, 0, 8, 8, 8),
                Collections.singletonList(ProductionLine.PortBinding.generic(new BlockPos3(0, 4, 0), ProductionLine.PortRole.INPUT_PORT)),
                Collections.singletonList(ProductionLine.PortBinding.generic(new BlockPos3(8, 4, 0), ProductionLine.PortRole.OUTPUT_PORT)),
                Collections.singletonList(new ProductionLine.LineRecipe(
                        "ore_to_steel",
                        Collections.singletonList(new RecipeStep.ItemAmount(rawOre, 2)),
                        Arrays.asList(new RecipeStep.ItemAmount(steelIngot, 3), new RecipeStep.ItemAmount(byproduct, 1)))));

        ProductionLine passive = ProductionLine.passive(
                "pass_o2", "氧气被动线",
                new PassiveBlacklistStore.Region("O2Box", 20, 4, 0, 26, 8, 6),
                Collections.singletonList(ProductionLine.PortBinding.ae2Output()),
                Collections.singletonList(oxygen));

        ProductionLine proxy = ProductionLine.singleMachineProxy(
                "proxy_1", "外挂折弯机", new BlockPos3(40, 4, 0),
                Collections.singletonList(ProductionLine.PortBinding.generic(new BlockPos3(40, 5, 0), ProductionLine.PortRole.INPUT_PORT)),
                Collections.singletonList(ProductionLine.PortBinding.generic(new BlockPos3(40, 3, 0), ProductionLine.PortRole.OUTPUT_PORT)),
                null);

        // 1. 磁盘原子写入保存与重新加载往返一致性校验
        File saveFile = tmpDir.resolve("lines_test.properties").toFile();
        Map<String, ProductionLine> toSave = new LinkedHashMap<>();
        toSave.put(bb.id, bb);
        toSave.put(passive.id, passive);
        toSave.put(proxy.id, proxy);
        Map<String, Double> cycles = new LinkedHashMap<>();
        cycles.put("bb_steel:ore_to_steel", 145.5D);
        ProductionLineStore.saveToFile(saveFile, toSave, cycles);

        Map<String, ProductionLine> loaded = new LinkedHashMap<>();
        Map<String, Double> loadedCycles = new LinkedHashMap<>();
        ProductionLineStore.loadFromFile(saveFile, loaded, loadedCycles);
        assertEquals(3, loaded.size());
        assertEquals(ProductionLine.Mode.BLACK_BOX, loaded.get("bb_steel").mode);
        assertEquals(ProductionLine.Mode.PASSIVE, loaded.get("pass_o2").mode);
        assertTrue(loaded.get("pass_o2").outputPorts.get(0).isAe2());
        assertEquals(ProductionLine.Mode.SINGLE_MACHINE_PROXY, loaded.get("proxy_1").mode);
        assertEquals(new BlockPos3(40, 4, 0), loaded.get("proxy_1").machinePos);
        assertEquals(145.5D, loadedCycles.get("bb_steel:ore_to_steel"), 0.05D);

        // 2. ProductionPlanner 支持跨黑盒产线（甚至以次要副产物作为合成目标！）及被动产线进行联合规划！
        List<ProductionLine> allLines = new ArrayList<>(loaded.values());
        List<WorldStation> stations = ProductionLineRecipeBridge.buildVirtualLineStations(allLines);
        IRecipeSource src = target -> ProductionLineRecipeBridge.findRecipesProducing(target, allLines, null);

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(rawOre, 10);
        ProductionPlan bbPlan = ProductionPlanner.plan(steelIngot, 6, true, stock, stations, src);
        assertTrue(bbPlan.success, "Black-box plan should succeed: " + bbPlan.summary);
        assertEquals(1, bbPlan.stages.size());
        assertEquals(RecipeStep.Kind.BLACKBOX_LINE, bbPlan.stages.get(0).recipe.kind);
        assertEquals(2, bbPlan.stages.get(0).batches); // 2 批 * 每批 3 个 = 6 个钢锭

        ProductionPlan passivePlan = ProductionPlanner.plan(oxygen, 4000, true, Collections.emptyMap(), stations, src);
        assertTrue(passivePlan.success, "Passive line plan should succeed with 0 raw stock: " + passivePlan.summary);
        assertEquals(1, passivePlan.stages.size());
        assertEquals(RecipeStep.Kind.PASSIVE_LINE, passivePlan.stages.get(0).recipe.kind);
    }
}
