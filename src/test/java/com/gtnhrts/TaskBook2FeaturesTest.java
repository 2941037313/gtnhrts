package com.gtnhrts;

import com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.GtnhToolMatchLogic;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 任务书 2 全部三项核心需求的纯 Java 无头单元测试：
 * <ol>
 *   <li>IV 阶段后 AE2 无线终端随身直取与 StructureLib 集成守卫</li>
 *   <li>GTNH 内置工具/挖掘等级精准匹配、3x3 范围工具防误拆拦截、秒破防连拆保护以及自顶向下拆除顺序</li>
 *   <li>可调式存储读取范围（水平半径 + 垂直高度）及黑名单 / 白名单 / 混合模式与磁盘持久化</li>
 * </ol>
 */
class TaskBook2FeaturesTest {

    private static Set<String> setOf(String... items) {
        return new HashSet<>(Arrays.asList(items));
    }

    // =========================================================================
    //  需求 2：GTNH 工具与挖掘等级匹配 + 范围工具拦截 / 秒破安全保护
    // =========================================================================

    @Test
    void toolMatcherSelectsExactHarvestLevelAndRejectsTooLowTool() {
        GtnhToolMatchLogic.BlockRequirement obsidianReq = new GtnhToolMatchLogic.BlockRequirement(
                "pickaxe", 3, "Obsidian", false, false, true);

        GtnhToolMatchLogic.ToolCandidate ironPick = new GtnhToolMatchLogic.ToolCandidate(
                0, setOf("pickaxe"), 2, false, true, 6.0F, 0.02F, false, true);
        GtnhToolMatchLogic.ToolCandidate diamondPick = new GtnhToolMatchLogic.ToolCandidate(
                1, setOf("pickaxe"), 3, true, true, 8.0F, 0.05F, false, true);
        GtnhToolMatchLogic.ToolCandidate axe = new GtnhToolMatchLogic.ToolCandidate(
                2, setOf("axe"), 4, false, false, 10.0F, 0.01F, false, true);

        GtnhToolMatchLogic.MatchResult res = GtnhToolMatchLogic.selectBestTool(
                obsidianReq, Arrays.asList(ironPick, diamondPick, axe), true, 0.001F);
        assertTrue(res.matchedExactToolAndLevel);
        assertEquals(1, res.slot, "Must pick level-3 pickaxe and skip level-2 iron pickaxe & axe");
        assertFalse(res.instantBreakRisk);

        // 身上仅带挖掘等级不足的铁镐时，必须报错并给出缺工具诊断（严禁强行空挖打碎方块导致无掉落！）
        GtnhToolMatchLogic.MatchResult missing = GtnhToolMatchLogic.selectBestTool(
                obsidianReq, Collections.singletonList(ironPick), true, 0.001F);
        assertFalse(missing.matchedExactToolAndLevel);
        assertEquals(GtnhToolMatchLogic.SLOT_NONE, missing.slot);
        assertTrue(missing.diagnostic.contains("pickaxe"));
    }

    @Test
    void toolMatcherEnforcesGtWrenchAndWireCutterForMachinesAndCables() {
        GtnhToolMatchLogic.BlockRequirement gtMachine = new GtnhToolMatchLogic.BlockRequirement(
                "wrench", 1, "Copper", false, true, true);

        GtnhToolMatchLogic.ToolCandidate cobaltPick = new GtnhToolMatchLogic.ToolCandidate(
                0, setOf("pickaxe"), 5, true, true, 24.0F, 0.40F, false, true);
        GtnhToolMatchLogic.ToolCandidate gtWrench = new GtnhToolMatchLogic.ToolCandidate(
                4, setOf("wrench"), 2, true, true, 10.0F, 0.08F, false, true);

        // 尽管钴镐面板挖掘速度更快，拆卸 GT 机器时仍必须严格选用 GT 扳手！
        GtnhToolMatchLogic.MatchResult res = GtnhToolMatchLogic.selectBestTool(
                gtMachine, Arrays.asList(cobaltPick, gtWrench), true, 0.01F);
        assertTrue(res.matchedExactToolAndLevel);
        assertEquals(4, res.slot, "GT machine must strictly select wrench over faster pickaxe");

        // 背包中没有扳手时 -> 必须拒绝拿镐子硬敲，防止机器被打碎报废！
        GtnhToolMatchLogic.MatchResult noWrench = GtnhToolMatchLogic.selectBestTool(
                gtMachine, Collections.singletonList(cobaltPick), true, 0.01F);
        assertFalse(noWrench.matchedExactToolAndLevel);
        assertEquals(GtnhToolMatchLogic.SLOT_NONE, noWrench.slot);
    }

    @Test
    void toolMatcherRejectsAoEToolsForSurgicalDemolitionAndFlagsInstantBreakRisk() {
        GtnhToolMatchLogic.BlockRequirement stoneReq = new GtnhToolMatchLogic.BlockRequirement(
                "pickaxe", 0, "Stone", false, false, true);

        GtnhToolMatchLogic.ToolCandidate ticHammer = new GtnhToolMatchLogic.ToolCandidate(
                0, setOf("pickaxe"), 5, true, true, 30.0F, 0.80F, true, true);
        GtnhToolMatchLogic.ToolCandidate vajra = new GtnhToolMatchLogic.ToolCandidate(
                1, setOf("pickaxe", "shovel", "axe"), 6, true, true, 999.0F, 1.00F, false, true);

        // 开启防误拆（avoidAoE=true）且身上只有 3x3 匠魂大锤时 -> 必须强制拦截拒绝开挖！
        GtnhToolMatchLogic.MatchResult onlyHammer = GtnhToolMatchLogic.selectBestTool(
                stoneReq, Collections.singletonList(ticHammer), true, 0.02F);
        assertFalse(onlyHammer.matchedExactToolAndLevel);
        assertTrue(onlyHammer.onlyAoEAvailable);
        assertEquals(GtnhToolMatchLogic.SLOT_REJECTED_ONLY_AOE, onlyHammer.slot);

        // 同时携带 3x3 大锤与 1x1 金刚杵时 -> 精准挑出 1x1 金刚杵，并标记 instantBreakRisk=true 启用单点防连穿保护！
        GtnhToolMatchLogic.MatchResult withVajra = GtnhToolMatchLogic.selectBestTool(
                stoneReq, Arrays.asList(ticHammer, vajra), true, 0.02F);
        assertTrue(withVajra.matchedExactToolAndLevel);
        assertEquals(1, withVajra.slot);
        assertTrue(withVajra.instantBreakRisk, "Vajra (relHardness=1.0 >= 0.35) MUST activate single-tap instant-break protection");
    }

    @Test
    void aoeClassifierDistinguishes3x3From1x1DrillsAndTools() {
        // 3x3 范围破坏类工具 -> 判定为 TRUE
        assertTrue(GtnhToolMatchLogic.isAoEToolDescriptor("TConstruct:hammer", "tconstruct.items.tools.Hammer", "Cobalt Hammer", 0, "", false, 0));
        assertTrue(GtnhToolMatchLogic.isAoEToolDescriptor("TConstruct:excavator", "tconstruct.items.tools.Excavator", "Excavator", 0, "", false, 0));
        assertTrue(GtnhToolMatchLogic.isAoEToolDescriptor("TConstruct:lumberaxe", "tconstruct.items.tools.LumberAxe", "Lumber Axe", 0, "", false, 0));
        assertTrue(GtnhToolMatchLogic.isAoEToolDescriptor("gregtech:gt.metatool.01", "gregtech.common.items.GT_MetaGenerated_Tool_01", "Mining Drill (MV)", 102, "3x3 Mining", true, 0));
        assertTrue(GtnhToolMatchLogic.isAoEToolDescriptor("gregtech:gt.metatool.01", "gregtech.common.items.GT_MetaGenerated_Tool_01", "Mining Drill (HV)", 104, "", false, 0));
        assertTrue(GtnhToolMatchLogic.isAoEToolDescriptor("DraconicEvolution:draconicPickaxe", "com.brandon3055.draconicevolution.common.items.tools.DraconicPickaxe", "Draconic Pickaxe", 0, "", false, 1));

        // 安全的 1x1 单格精准工具 -> 判定为 FALSE
        assertFalse(GtnhToolMatchLogic.isAoEToolDescriptor("TConstruct:pickaxe", "tconstruct.items.tools.Pickaxe", "Cobalt Pickaxe", 0, "", false, 0));
        assertFalse(GtnhToolMatchLogic.isAoEToolDescriptor("gregtech:gt.metatool.01", "gregtech.common.items.GT_MetaGenerated_Tool_01", "Mining Drill (LV)", 100, "1x1 Mining", false, 0));
        assertFalse(GtnhToolMatchLogic.isAoEToolDescriptor("gregtech:gt.metatool.01", "gregtech.common.items.GT_MetaGenerated_Tool_01", "Mining Drill (HV)", 104, "1x1 Mining", false, 0));
        assertFalse(GtnhToolMatchLogic.isAoEToolDescriptor("gregtech:gt.metatool.01", "gregtech.common.items.GT_MetaGenerated_Tool_01", "Electric Wrench (HV)", 124, "", false, 0));
        assertFalse(GtnhToolMatchLogic.isAoEToolDescriptor("GraviSuite:vajra", "gravisuite.ItemVajra", "Vajra", 1, "", false, 0));
    }

    @Test
    void demolitionSchedulerOrdersTopDownThenNearest() {
        BlockPos3 player = new BlockPos3(0, 64, 0);
        List<BlockPos3> list = Arrays.asList(
                new BlockPos3(1, 64, 0),
                new BlockPos3(5, 66, 0),
                new BlockPos3(2, 66, 0),
                new BlockPos3(1, 65, 0)
        );
        int idx = GtnhToolMatchLogic.selectNextDemolitionPositionIndex(list, player);
        assertEquals(2, idx, "Must demolish highest Y (66) first, breaking ties by nearest distance (nearTop before farTop)");
    }

    @Test
    void specialToolResolverPrioritizesGtCableWireCutterOverGenericWrench() {
        // Forge 工具类标为 "wrench" 或留空的 GT 线缆，必须优先解析为剪线钳 "cutter"（绝不能被扳手分支提前吞掉！）
        assertEquals("cutter", GtnhToolMatchLogic.resolveSpecialToolClass("wrench", true, true, "gregtech:gt.blockmachines"));
        assertEquals("cutter", GtnhToolMatchLogic.resolveSpecialToolClass("", true, true, "gregtech:gt.blockmachines"));
        assertEquals("cutter", GtnhToolMatchLogic.resolveSpecialToolClass(null, true, true, "gregtech:gt.blockmachines"));

        // 非线缆类的普通 GT 机器正常解析为扳手 "wrench"
        assertEquals("wrench", GtnhToolMatchLogic.resolveSpecialToolClass("", true, false, "gregtech:gt.blockmachines"));
        assertEquals("wrench", GtnhToolMatchLogic.resolveSpecialToolClass("wrench", true, false, "gregtech:gt.blockmachines"));

        // 铁路模组铁轨 -> 撬棍 "crowbar"；IC2 机器 -> 扳手 "wrench"；普通石头 -> ""
        assertEquals("crowbar", GtnhToolMatchLogic.resolveSpecialToolClass("", false, false, "railcraft:track.elevator"));
        assertEquals("wrench", GtnhToolMatchLogic.resolveSpecialToolClass("", false, false, "ic2:blockMachine"));
        assertEquals("", GtnhToolMatchLogic.resolveSpecialToolClass("pickaxe", false, false, "minecraft:stone"));
    }

    @Test
    void demolitionManagerDeduplicatesExistingTargetWithoutClobberingInstance() {
        java.util.Map<BlockPos3, com.gtnhrts.projection.DemolitionManager.DemolitionTarget> targets = new java.util.LinkedHashMap<>();
        boolean[] newlyAdded = new boolean[1];
        BlockPos3 p = new BlockPos3(10, 64, 10);
        com.gtnhrts.projection.DemolitionManager.DemolitionTarget first =
                com.gtnhrts.projection.DemolitionManager.DedupPolicy.putOrReuseTarget(targets, p, "Stone", newlyAdded);
        assertNotNull(first);
        assertTrue(newlyAdded[0]);
        first.setStatus(com.gtnhrts.projection.DemolitionManager.Status.DEMOLISHING, "in-flight");

        // 重复添加同一坐标的活跃拆除任务时，必须保持原任务实例状态不受干扰
        com.gtnhrts.projection.DemolitionManager.DemolitionTarget second =
                com.gtnhrts.projection.DemolitionManager.DedupPolicy.putOrReuseTarget(targets, p, "Stone", newlyAdded);
        assertFalse(newlyAdded[0]);
        assertSame(first, second, "Re-adding an active demolition coordinate must not replace its target reference");
        assertEquals(com.gtnhrts.projection.DemolitionManager.Status.DEMOLISHING, second.getStatus());

        // 重新添加已失败（FAILED）的拆除坐标时，自动将其干净重置回待执行（PENDING）状态
        first.recordFailure("no tool", 5000L);
        assertEquals(com.gtnhrts.projection.DemolitionManager.Status.FAILED, first.getStatus());
        com.gtnhrts.projection.DemolitionManager.DemolitionTarget retried =
                com.gtnhrts.projection.DemolitionManager.DedupPolicy.putOrReuseTarget(targets, p, "Stone", newlyAdded);
        assertFalse(newlyAdded[0]);
        assertSame(first, retried);
        assertEquals(com.gtnhrts.projection.DemolitionManager.Status.PENDING, retried.getStatus());
    }

    // =========================================================================
    //  需求 3：可调节存储扫描范围与黑名单 / 白名单 / 混合访问模式
    // =========================================================================

    @Test
    void storageRangeChecksSphericalAndOptionalVerticalBounds() {
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        BlockPos3 nearChest = new BlockPos3(10, 64, 0);
        BlockPos3 highChest = new BlockPos3(5, 80, 0);   // 水平偏移 dx=5，垂直高差 dy=16
        BlockPos3 farChest = new BlockPos3(30, 64, 0);

        // 球形扫描半径 = 20
        assertTrue(StorageAccessConfig.isWithinStorageRange(nearChest, feet, 20, 0));
        assertTrue(StorageAccessConfig.isWithinStorageRange(highChest, feet, 20, 0)); // 欧氏距离 sqrt(25+256) = 16.7 <= 20，球形模式下包含该高处箱子
        assertFalse(StorageAccessConfig.isWithinStorageRange(farChest, feet, 20, 0));

        // 柱形模式（水平半径=20，垂直高差上限=8） -> dy=16 的跨楼层箱子被精准排除！
        assertTrue(StorageAccessConfig.isWithinStorageRange(nearChest, feet, 20, 8));
        assertFalse(StorageAccessConfig.isWithinStorageRange(highChest, feet, 20, 8));
    }

    @Test
    void storageFilterModesEvaluateBlacklistWhitelistAndBothHybridStrategies() {
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        BlockPos3 inRange = new BlockPos3(8, 64, 0);
        BlockPos3 outRange = new BlockPos3(40, 64, 0);

        // 1. 黑名单模式（BLACKLIST）
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.BLACKLIST, false, false, false, true, false, true));
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.BLACKLIST, true, true, true, true, false, true));
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                outRange, feet, 16, 0, StorageFilterMode.BLACKLIST, true, false, true, true, false, true));

        // 2. 白名单模式（WHITELIST，对比开启距离限制与不限距离两种情形）
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.WHITELIST, false, false, true, true, false, true));
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.WHITELIST, true, false, true, true, false, true));
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                outRange, feet, 16, 0, StorageFilterMode.WHITELIST, true, false, true, true, false, true),
                "WHITELIST with whitelistRespectsRange=true must exclude out-of-range whitelisted chest");
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                outRange, feet, 16, 0, StorageFilterMode.WHITELIST, true, false, true, false, false, true),
                "WHITELIST with whitelistRespectsRange=false allows distant whitelisted warehouse chest");

        // 3. 混合模式 A（hybridIncludeInRange=false：仅允许白名单区域内且不在黑名单中的容器）
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.HYBRID, true, false, true, true, false, true));
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.HYBRID, true, true, true, true, false, true),
                "HYBRID mode must let blacklist carve out holes inside a whitelisted region!");
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.HYBRID, false, false, true, true, false, true));
        // 白名单尚未配置为空时的平滑兜底：退化为常规范围内黑名单行为
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.HYBRID, false, false, false, true, false, true));

        // 4. 混合模式 B（hybridIncludeInRange=true：范围内非黑名单容器 + 范围外白名单特批容器）
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                inRange, feet, 16, 0, StorageFilterMode.HYBRID, false, false, true, true, true, true));
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                outRange, feet, 16, 0, StorageFilterMode.HYBRID, true, false, true, true, true, true));
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                outRange, feet, 16, 0, StorageFilterMode.HYBRID, true, true, true, true, true, true));
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                outRange, feet, 16, 0, StorageFilterMode.HYBRID, false, false, true, true, true, true));

        // 5. AE2 无线终端虚拟坐标始终放行校验
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                WorldStation.AE2_WIRELESS_POS, feet, 16, 0, StorageFilterMode.WHITELIST, false, false, true, true, false, true));
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                WorldStation.AE2_WIRELESS_POS, feet, 16, 0, StorageFilterMode.WHITELIST, false, false, true, true, false, false));
        assertFalse(StorageAccessConfig.evaluateStorageAccess(
                WorldStation.AE2_WIRELESS_POS, feet, 16, 0, StorageFilterMode.BLACKLIST, false, true, false, true, false, true));
    }

    @Test
    void storageAccessConfigPersistsAllModesRegionsAndRadiusAcrossRestart(@TempDir Path tempDir) {
        File cfgFile = tempDir.resolve("test_world_d0.properties").toFile();
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(cfgFile);
        cfg.setStorageScanRadius(32);
        cfg.setStorageScanVerticalRadius(10);
        cfg.setFilterMode(StorageFilterMode.HYBRID);
        cfg.setWhitelistRespectsRange(false);
        cfg.setHybridIncludeInRange(false);
        cfg.setAllowAe2WirelessInWhitelistMode(false);
        cfg.addWhitelistRegion(new PassiveBlacklistStore.Region("中央仓库", 0, 60, 0, 20, 70, 20));
        cfg.addWhitelistBlock(new BlockPos3(50, 64, 50));
        cfg.addBlacklistBlock(new BlockPos3(5, 64, 5));

        // 从磁盘重新加载全新配置实例验证持久化完整性
        StorageAccessConfig reloaded = StorageAccessConfig.createIsolatedForTest(cfgFile);
        assertEquals(32, reloaded.getStorageScanRadius());
        assertEquals(10, reloaded.getStorageScanVerticalRadius());
        assertEquals(StorageFilterMode.HYBRID, reloaded.getFilterMode());
        assertFalse(reloaded.isWhitelistRespectsRange());
        assertFalse(reloaded.isHybridIncludeInRange());
        assertFalse(reloaded.isAllowAe2WirelessInWhitelistMode());

        BlockPos3 feet = new BlockPos3(0, 64, 0);
        assertTrue(reloaded.isStorageReadable(new BlockPos3(6, 64, 5), feet), "Inside whitelist region -> readable");
        assertFalse(reloaded.isStorageReadable(new BlockPos3(5, 64, 5), feet), "Blacklisted cutout inside whitelist region -> blocked!");
        assertTrue(reloaded.isStorageReadable(new BlockPos3(50, 64, 50), feet), "Explicit distant whitelisted block with wlRespectRange=false -> readable");
        assertFalse(reloaded.isStorageReadable(new BlockPos3(25, 64, 5), feet), "Outside whitelist -> blocked");
    }

    @Test
    void latePopupPolicyOnlySuppressesBelatedAutomatedContainers() {
        long t0 = 1_000_000L;
        assertFalse(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy.shouldArmSuppression(0L, t0));
        assertTrue(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy.shouldArmSuppression(t0, t0 + 150L));
        assertTrue(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy.shouldArmSuppression(t0, t0 + 2500L));
        assertFalse(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy.shouldArmSuppression(t0, t0 + 2501L));

        long suppressUntil = t0 + 1500L;
        assertTrue(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy.isSuppressionActive(suppressUntil, t0 + 200L));
        assertTrue(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy.isSuppressionActive(suppressUntil, suppressUntil));
        assertFalse(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy.isSuppressionActive(suppressUntil, suppressUntil + 1L));
    }

    @Test
    void playerWindowWinsOverPendingRequestsAndUnrelatedJobCleanup() {
        // 玩家手动开箱，或只是生产期间出现一个任务没有请求的窗口。
        assertTrue(LatePopupPolicy.isPlayerOpen(true, true, true, true, false));
        assertTrue(LatePopupPolicy.isPlayerOpen(false, true, true, false, false));
        // 已经打开的手动窗口，也要在随后启动自动化时保留。
        assertTrue(LatePopupPolicy.isPlayerOpen(false, false, false, false, false));
        // 任务自己请求的正常回复和停止后在途的回复仍可由自动化清理。
        assertFalse(LatePopupPolicy.isPlayerOpen(false, true, true, true, false));
        assertFalse(LatePopupPolicy.isPlayerOpen(false, false, false, true, true));
        assertTrue(LatePopupPolicy.isPlayerOpen(true, false, false, true, true));
    }

    @Test
    void productionLineUiApiFormatsModeLabelsInChinese() {
        assertEquals("被动保护", com.gtnhrts.api.ui.ProductionLineUiApi.formatModeLabel(com.gtnhrts.lines.ProductionLine.Mode.PASSIVE));
        assertEquals("黑箱外包", com.gtnhrts.api.ui.ProductionLineUiApi.formatModeLabel(com.gtnhrts.lines.ProductionLine.Mode.BLACK_BOX));
        assertEquals("单机代理", com.gtnhrts.api.ui.ProductionLineUiApi.formatModeLabel(com.gtnhrts.lines.ProductionLine.Mode.SINGLE_MACHINE_PROXY));
        assertEquals("未知模式", com.gtnhrts.api.ui.ProductionLineUiApi.formatModeLabel(null));
    }

    @Test
    void stationRegistryDetectsRawUnlocalizedInventoryKeys() {
        assertTrue(com.gtnhrts.world.StationRegistry.NamePolicy.looksLikeUnlocalizedKey("toolstation.patternholder"));
        assertTrue(com.gtnhrts.world.StationRegistry.NamePolicy.looksLikeUnlocalizedKey("tile.chest.name"));
        assertFalse(com.gtnhrts.world.StationRegistry.NamePolicy.looksLikeUnlocalizedKey("模具箱"));
        assertFalse(com.gtnhrts.world.StationRegistry.NamePolicy.looksLikeUnlocalizedKey("Iron Chest"));
        assertFalse(com.gtnhrts.world.StationRegistry.NamePolicy.looksLikeUnlocalizedKey(""));
        assertFalse(com.gtnhrts.world.StationRegistry.NamePolicy.looksLikeUnlocalizedKey(null));
    }

    // =========================================================================
    //  第 6 轮优化：动态贪心最近邻开箱取料路由（#9）
    // =========================================================================

    @Test
    void chestIndexRoutingUsesDynamicNearestNeighborWithoutPingPong() {
        BlockPos3 origin = new BlockPos3(0, 64, 0);
        BlockPos3 east5 = new BlockPos3(5, 64, 0);
        BlockPos3 west6 = new BlockPos3(-6, 64, 0);
        BlockPos3 east7 = new BlockPos3(7, 64, 0);
        BlockPos3 west8 = new BlockPos3(-8, 64, 0);
        BlockPos3 east9 = new BlockPos3(9, 64, 0);
        BlockPos3 west10 = new BlockPos3(-10, 64, 0);

        List<BlockPos3> raw = Arrays.asList(east5, west6, east7, west8, east9, west10);
        List<BlockPos3> ordered = com.gtnhrts.execution.actions.ChestIndexAction.Routing
                .sortNearestNeighbor(raw, origin);

        // 必须先顺路扫完整个东侧走廊（+5 -> +7 -> +9），再折返前往西侧走廊（-6 -> -8 -> -10）！
        assertEquals(Arrays.asList(east5, east7, east9, west6, west8, west10), ordered,
                "Dynamic nearest-neighbor must sweep near cluster without ping-ponging across origin");

        // 实时位置动态重算校验：走到 east5 后，下一个最近剩余目标必须是 east7（距离 2），而非 west6（距离 11）
        List<BlockPos3> afterEast5 = Arrays.asList(west6, east7, west8);
        assertEquals(1, com.gtnhrts.execution.actions.ChestIndexAction.Routing.pickNearestIndex(afterEast5, east5));

        // 同楼层优先策略：叠放高一格的箱子（dy=+1）优先于跨楼层箱子（dy=+6），同层近箱优先于楼上箱子
        BlockPos3 stackedAbove = new BlockPos3(5, 65, 0);
        BlockPos3 sameFloor = new BlockPos3(10, 64, 0);
        BlockPos3 upperFloor = new BlockPos3(5, 70, 0);
        List<BlockPos3> verticalOrder = com.gtnhrts.execution.actions.ChestIndexAction.Routing
                .sortNearestNeighbor(Arrays.asList(upperFloor, sameFloor, stackedAbove), east5);
        assertEquals(Arrays.asList(stackedAbove, sameFloor, upperFloor), verticalOrder);

        // 分层路由顺序：AE2 无线终端最先（不改变玩家脚下基准坐标！） -> FindIt 高亮优先组（最近邻！） -> 其余箱子（最近邻！）
        BlockPos3 findItWestA = new BlockPos3(-12, 64, 0);
        BlockPos3 findItWestB = new BlockPos3(-14, 64, 0);
        BlockPos3 findItEastFar = new BlockPos3(20, 64, 0);
        Set<BlockPos3> findItHits = new HashSet<>(Arrays.asList(findItEastFar, findItWestB, findItWestA));
        List<BlockPos3> tieredInput = Arrays.asList(
                east5, west6, findItEastFar, findItWestB, WorldStation.AE2_WIRELESS_POS, findItWestA);
        List<BlockPos3> tieredOrder = com.gtnhrts.execution.actions.ChestIndexAction.Routing
                .sortNearestNeighbor(tieredInput, origin, findItHits);
        assertEquals(
                Arrays.asList(WorldStation.AE2_WIRELESS_POS, findItWestA, findItWestB, findItEastFar, east5, west6),
                tieredOrder,
                "AE2 wireless must go first without shifting player pos, then FindIt group by nearest-neighbor, then remaining by nearest-neighbor");
    }

    @Test
    void storageSelectorPrefersNearestContainerAndLocalRackBatching() {
        BlockPos3 feet = new BlockPos3(0, 64, 0);

        // 近箱（3m，含 1 项所需）对比远箱（35m，含 3 项所需 + 5 项预取） -> 绝不舍近求远跳过身旁近箱！
        BlockPos3 nearChest = new BlockPos3(3, 64, 0);
        BlockPos3 farChest = new BlockPos3(35, 64, 0);
        BlockPos3 chosen = com.gtnhrts.world.StationRegistry.StorageSelector.selectBestFetch(
                Arrays.asList(
                        new com.gtnhrts.world.StationRegistry.StorageSelector.FetchCandidate(farChest, 3, 5, true, 640),
                        new com.gtnhrts.world.StationRegistry.StorageSelector.FetchCandidate(nearChest, 1, 0, true, 64)),
                feet);
        assertEquals(nearChest, chosen, "Must strictly prefer near chest over distant chest");

        // 同一排货架紧邻的箱子（距最近箱 <= 3 格以内）：优先挑能一次开箱拿齐多项急需材料的箱子！
        BlockPos3 rackA = new BlockPos3(3, 64, 0);
        BlockPos3 rackB = new BlockPos3(4, 64, 0);
        BlockPos3 rackChoice = com.gtnhrts.world.StationRegistry.StorageSelector.selectBestFetch(
                Arrays.asList(
                        new com.gtnhrts.world.StationRegistry.StorageSelector.FetchCandidate(rackA, 1, 0, true, 64),
                        new com.gtnhrts.world.StationRegistry.StorageSelector.FetchCandidate(rackB, 2, 1, true, 128)),
                feet);
        assertEquals(rackB, rackChoice, "Within the same local rack (<= 3m), prefer container covering more needed items in one trip");

        // AE2 无线终端（距离为 0）永远第一时间胜出
        BlockPos3 ae2Choice = com.gtnhrts.world.StationRegistry.StorageSelector.selectBestFetch(
                Arrays.asList(
                        new com.gtnhrts.world.StationRegistry.StorageSelector.FetchCandidate(nearChest, 2, 2, true, 128),
                        new com.gtnhrts.world.StationRegistry.StorageSelector.FetchCandidate(WorldStation.AE2_WIRELESS_POS, 1, 0, true, 64)),
                feet);
        assertEquals(WorldStation.AE2_WIRELESS_POS, ae2Choice);

        // 存物归仓选箱：身旁宽敞的单箱（4m，18 个空槽）必须优先于远在 40m 外的大箱子（54 个空槽）！
        BlockPos3 nearDeposit = new BlockPos3(4, 64, 0);
        BlockPos3 farDoubleDeposit = new BlockPos3(40, 64, 0);
        BlockPos3 depChoice = com.gtnhrts.world.StationRegistry.StorageSelector.selectBestDeposit(
                Arrays.asList(
                        new com.gtnhrts.world.StationRegistry.StorageSelector.DepositCandidate(farDoubleDeposit, 54),
                        new com.gtnhrts.world.StationRegistry.StorageSelector.DepositCandidate(nearDeposit, 18)),
                feet, 8);
        assertEquals(nearDeposit, depChoice, "Deposit must pick nearest spacious chest instead of walking 40m to a larger chest");
    }

    // =========================================================================
    //  第 6 轮优化：区域框选草稿 RegionDrawDraft 生命周期与包围盒归一化（#10a / #11a）
    // =========================================================================

    @Test
    void regionDrawDraftLifecycleAndBoxNormalizationWorkHeadlessly() {
        com.gtnhrts.api.ui.RegionDrawDraft.clear();
        assertNull(com.gtnhrts.api.ui.RegionDrawDraft.getActive());

        com.gtnhrts.api.ui.UiActionResult noDraft = com.gtnhrts.api.ui.RegionDrawDraft.commitActive(
                new BlockPos3(0, 64, 0), new BlockPos3(5, 68, 5));
        assertFalse(noDraft.ok);
        assertEquals("NO_DRAFT", noDraft.code);

        // 路由 5 存储白名单区域框选草稿
        com.gtnhrts.api.ui.RegionDrawDraft wl = com.gtnhrts.api.ui.RegionDrawDraft.beginStorageRegion(
                com.gtnhrts.api.ui.RegionDrawDraft.TargetKind.STORAGE_WHITELIST, "中央仓库");
        assertSame(wl, com.gtnhrts.api.ui.RegionDrawDraft.getActive());
        assertEquals(com.gtnhrts.api.ui.RegionDrawDraft.TargetKind.STORAGE_WHITELIST, wl.kind);
        assertEquals("中央仓库", wl.label);
        assertEquals("STORAGE", wl.returnRouteName);
        assertEquals("whitelist", wl.previewColorKind());
        assertFalse(wl.isRedraw());

        // 路由 6 新建产线区域框选草稿
        com.gtnhrts.api.ui.RegionDrawDraft lineNew = com.gtnhrts.api.ui.RegionDrawDraft.beginProductionLine(
                "乙烯被动线", com.gtnhrts.lines.ProductionLine.Mode.PASSIVE);
        assertSame(lineNew, com.gtnhrts.api.ui.RegionDrawDraft.getActive());
        assertEquals(com.gtnhrts.api.ui.RegionDrawDraft.TargetKind.PRODUCTION_LINE, lineNew.kind);
        assertEquals(com.gtnhrts.lines.ProductionLine.Mode.PASSIVE, lineNew.lineMode);
        assertEquals("LINES", lineNew.returnRouteName);
        assertEquals("line", lineNew.previewColorKind());
        assertFalse(lineNew.isRedraw());
        assertNull(lineNew.existingLineId);

        // 路由 6 重绘已有产线区域框选草稿
        com.gtnhrts.api.ui.RegionDrawDraft lineRedraw = com.gtnhrts.api.ui.RegionDrawDraft.beginProductionLine(
                "passive_1", "乙烯被动线", com.gtnhrts.lines.ProductionLine.Mode.PASSIVE);
        assertTrue(lineRedraw.isRedraw());
        assertEquals("passive_1", lineRedraw.existingLineId);

        // 反向对角坐标自动归一化为 min..max 标准包围盒
        BlockPos3[] norm = com.gtnhrts.api.ui.RegionDrawDraft.normalizeBox(
                new BlockPos3(12, 70, -4), new BlockPos3(-3, 62, 9));
        assertEquals(new BlockPos3(-3, 62, -4), norm[0]);
        assertEquals(new BlockPos3(12, 70, 9), norm[1]);

        com.gtnhrts.api.ui.RegionDrawDraft.clear();
        assertNull(com.gtnhrts.api.ui.RegionDrawDraft.getActive());
    }

    // =========================================================================
    //  第 6 轮优化：NEI 配方精准匹配与过期解析缓存清理（#13）
    // =========================================================================

    @Test
    void neiRecipeMatchingHandlesFluidsWildcardsOreDictAndStaleResolutionCleanup() {
        // 1. 跨规范化流体键、流体单元（#fluid=）、大小写差异与匠魂冶炼炉流体的统一流体匹配
        com.gtnhrts.recipe.ItemKey moltenSteel = com.gtnhrts.recipe.ItemKey.fluid("molten.steel", "Molten Steel");
        com.gtnhrts.recipe.ItemKey moltenSteelUpper = com.gtnhrts.recipe.ItemKey.fluid("Molten.Steel", "Molten Steel");
        com.gtnhrts.recipe.ItemKey steelCell = com.gtnhrts.recipe.ItemKey.of("IC2:itemFluidCell#fluid=molten.steel", 0, "Cell");
        com.gtnhrts.recipe.ItemKey waterCell = com.gtnhrts.recipe.ItemKey.of("IC2:itemFluidCell#fluid=water", 0, "Water Cell");
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesKey(moltenSteelUpper, moltenSteel));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesKey(steelCell, moltenSteel));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesKey(waterCell, moltenSteel));

        // 2. 通配附加值匹配（兼容 32767 与负数 -1）
        com.gtnhrts.recipe.ItemKey anyLog = com.gtnhrts.recipe.ItemKey.of("minecraft:log", com.gtnhrts.recipe.ItemKey.WILDCARD_META, "Log");
        com.gtnhrts.recipe.ItemKey birchLog = com.gtnhrts.recipe.ItemKey.of("minecraft:log", 2, "Birch Log");
        com.gtnhrts.recipe.ItemKey negMetaLog = com.gtnhrts.recipe.ItemKey.of("minecraft:log", -1, "Log");
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesKey(birchLog, anyLog));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesKey(negMetaLog, birchLog));
        assertEquals(com.gtnhrts.recipe.ItemKey.WILDCARD_META,
                com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.normalizeMeta(-1, false));
        assertEquals(com.gtnhrts.recipe.ItemKey.WILDCARD_META,
                com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.normalizeMeta(32767, false));

        // 3. 配方产物的特定矿辞材料等价匹配（同时严防不同工具标签互相串匹配）
        com.gtnhrts.recipe.ItemKey gtCopper = new com.gtnhrts.recipe.ItemKey(
                "gregtech:gt.metaitem.01", 11035, "Copper Ingot", setOf("ingotCopper"));
        com.gtnhrts.recipe.ItemKey ic2Copper = new com.gtnhrts.recipe.ItemKey(
                "IC2:itemIngot", 0, "Copper Ingot", setOf("ingotCopper"));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesRecipeOutput(gtCopper, ic2Copper));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesRecipeOutput(
                new com.gtnhrts.recipe.ItemKey("minecraft:iron_ingot", 0, "Iron", setOf("ingotIron", "ingotAnyIron")),
                new com.gtnhrts.recipe.ItemKey("gregtech:gt.metaitem.01", 11304, "Cast Iron",
                        setOf("ingotCastIron", "ingotAnyIron"))));

        com.gtnhrts.recipe.ItemKey hammerA = new com.gtnhrts.recipe.ItemKey(
                "gregtech:gt.metatool.01", 12, "Iron Hammer", setOf("craftingToolHardHammer"));
        com.gtnhrts.recipe.ItemKey hammerB = new com.gtnhrts.recipe.ItemKey(
                "gregtech:gt.metatool.01", 13, "Steel Hammer", setOf("craftingToolHardHammer"));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesRecipeOutput(hammerA, hammerB));

        // 4. 过期的 NEI 待解析请求自动清理策略
        assertFalse(com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.shouldClearOnGuiChange(
                true, true, false, 1000L, 1010L), "Opening GuiRecipe must preserve pending resolution");
        assertTrue(com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.shouldClearOnGuiChange(
                true, false, true, 1000L, 1200L), "Leaving GuiRecipe (Esc / world / other screen) must clear stale resolution");
        assertFalse(com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.shouldClearOnGuiChange(
                false, false, false, 0L, 1200L));

        assertEquals(com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.ButtonDecision.KEEP_RESOLVE_ENABLED,
                com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.decideButtonMode(true, false, true, true, true));
        assertEquals(com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.ButtonDecision.KEEP_RESOLVE_DISABLED,
                com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.decideButtonMode(true, false, false, true, true));
        assertEquals(com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.ButtonDecision.FALLBACK_TO_ADD_KEEP_PENDING,
                com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.decideButtonMode(true, true, false, false, false),
                "Inspecting usages (U) must show active [R] without spamming disabled red [S]");
        assertEquals(com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.ButtonDecision.CLEAR_AND_FALLBACK_TO_ADD,
                com.gtnhrts.recipe.ProductionQueue.ResolutionPolicy.decideButtonMode(true, false, false, false, false),
                "Viewing a different item's Crafting GUI where 0 handlers produce target must auto-clear stale resolution and show active [R]");
    }

    @Test
    void surgicalDemolitionExcludesBackhandSlot36AndBreaksDirectlyIn3DBuilder() {
        // GTNH 2.9.0 的 Backhand 副手模组将 mainInventory 扩容至 37（索引 36 为副手槽，不可用于主背包至快捷栏交换）
        assertEquals(36, com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(37));
        assertEquals(36, com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(36));
        assertEquals(9, com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(9));
        assertEquals(0, com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(-1));

        // 当打开 3D 建造器/GUI、启用 RTS 自由相机或窗口失焦时，必须启用 playerController 直接发包挖掘
        assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.shouldUseDirectControllerBreaking(true, true, true));
        assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.shouldUseDirectControllerBreaking(true, false, true));
        assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.shouldUseDirectControllerBreaking(false, true, true));
        assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.shouldUseDirectControllerBreaking(false, false, false));
        assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.shouldUseDirectControllerBreaking(false, false, true));
    }

    @Test
    void blockPlaceVantageExcludesSelfOverlappingFeetTile() {
        // 玩家直接站在目标方块自身位置（脚部或头部重合）永远判定为非法站位
        assertTrue(com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.candidateOverlapsTarget(-92, 4, 972, -92, 4, 972));
        assertTrue(com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.candidateOverlapsTarget(-92, 3, 972, -92, 4, 972));
        assertFalse(com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.candidateOverlapsTarget(-92, 4, 973, -92, 4, 972));

        // 当玩家 0.6 宽碰撞箱从相邻格子边缘探入目标方块时，当前脚下格子必须被排除，
        // 确保 Baritone 必须先往外退开让出目标方块空间，绝不原地误报 ARRIVED！
        assertTrue(com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.shouldExcludeFeetTile(true, -92, 4, 973, -92, 4, 973));
        assertFalse(com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.shouldExcludeFeetTile(true, -92, 4, 974, -92, 4, 973));
        assertFalse(com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.shouldExcludeFeetTile(false, -92, 4, 973, -92, 4, 973));
    }
}
