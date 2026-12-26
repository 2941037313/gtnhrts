package com.gtnhrts.features;

import com.gtnhrts.compat.bloodmagic.BloodMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.AlembicSnapshot;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleRecipeInfo;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleSnapshot;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.JarSnapshot;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.PedestalSnapshot;
import com.gtnhrts.features.MagicTaskGuards;
import com.gtnhrts.features.bloodmagic.BloodMagicAutoController.AltarSlotVerdict;
import com.gtnhrts.features.bloodmagic.BloodMagicAutoController.SafetyAction;
import com.gtnhrts.features.bloodmagic.BloodMagicAutoController.SafetyPolicy;
import com.gtnhrts.features.thaumcraft.Tc4CrucibleAutoController.CruciblePlanner;
import com.gtnhrts.features.thaumcraft.Tc4InfusionAutoController;
import com.gtnhrts.features.thaumcraft.Tc4InfusionAutoController.InfusionPlanner;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 回归测试：Issue #36（自动血魔法）、#37（自动注魔）、#38（自动炼金倍矿）的核心规划、安全守卫与可选兼容逻辑。
 */
class MagicAutomationRegressionTest {

    @Test
    void reopeningAnActiveOrPausedOrderDoesNotHighlightAnUnrelatedRecipe() {
        var all = List.of("bucket", "slate");
        String selected = MagicTaskGuards.selectFilteredId("bucket", all, "slate");
        assertEquals("slate", selected);
        selected = MagicTaskGuards.selectFilteredId(selected, List.of("bucket"), "slate");
        assertEquals("", selected);
        assertEquals("slate", MagicTaskGuards.selectFilteredId(selected, all, "slate"));
        assertEquals("bucket", MagicTaskGuards.selectFilteredId("", all, null));
    }

    // -------------------------------------------------------------------------
    // Issue #36: Blood Magic Auto Self-Sacrifice & Altar Crafting
    // -------------------------------------------------------------------------

    @Test
    void bloodAltarDaggerGeometryMatchesFirstAltarScanOrderUsingFeetY() {
        BlockPos3 target = new BlockPos3(10, 64, 10);
        BlockPos3 lowerNeighbor = new BlockPos3(8, 63, 10);
        Set<BlockPos3> altars = Set.of(target, lowerNeighbor);

        // 站在 (10, 64, 11)（脚底 y=64）：dx=-2 处 (8, 63, 10) 会比 target (10, 64, 10) 更早命中！
        BlockPos3 hitFromWestReach = BloodMagicBridge.resolveFirstDaggerAltar(10.5, 64.0, 11.5, altars);
        assertEquals(lowerNeighbor, hitFromWestReach,
                "dx=-2 neighbor altar must be detected as first match so we never accidentally fill the wrong altar");
        assertFalse(BloodMagicBridge.standPosResolvesTargetAltar(new BlockPos3(10, 64, 11), target, altars));

        // 站在东侧 (11, 64, 10)（dx=-2 最西只到 x=9）：唯一且首个命中必为 target！
        BlockPos3 hitFromEast = BloodMagicBridge.resolveFirstDaggerAltar(11.5, 64.0, 10.5, altars);
        assertEquals(target, hitFromEast);
        assertTrue(BloodMagicBridge.standPosResolvesTargetAltar(new BlockPos3(11, 64, 10), target, altars));

        // 范围外（dx=3）空挥：返回 null，绝不允许扣血
        assertNull(BloodMagicBridge.resolveFirstDaggerAltar(13.5, 64.0, 10.5, Set.of(target)));
        assertFalse(BloodMagicBridge.standPosResolvesTargetAltar(new BlockPos3(13, 64, 10), target, Set.of(target)));
    }

    @Test
    void bloodSafetyPolicyEnforcesExplicitOptInWaitForFullHpAndDangerAborts() {
        // 默认未显式允许自动献血 -> 绝不扣血
        assertEquals(SafetyAction.SKIP_DISABLED, SafetyPolicy.evaluate(
                false, false, true, 20f, 20f, 20f, false, 6f, 20, false, false, false, true));

        // 安全血量下限强制 >= 4.0 HP（2 心）
        assertEquals(4.0f, SafetyPolicy.clampSafeFloor(1.0f, 20f), 0.001f);

        // waitForFullHealth = true：触底进入回血态后，18/20 仍须继续等待，回满 20/20 才恢复献血
        assertEquals(SafetyAction.WAIT_FOR_HEAL, SafetyPolicy.evaluate(
                true, false, true, 7.0f, 20f, 7.0f, false, 6f, 20, false, false, false, true));
        assertEquals(SafetyAction.WAIT_FOR_HEAL, SafetyPolicy.evaluate(
                true, true, true, 18.0f, 20f, 18.0f, false, 6f, 20, false, false, false, true));
        assertEquals(SafetyAction.ALLOW_CUT, SafetyPolicy.evaluate(
                true, true, true, 20.0f, 20f, 20.0f, false, 6f, 20, false, false, false, true));

        // waitForFullHealth = false：回血超过 floor + 2 即可继续
        assertEquals(SafetyAction.ALLOW_CUT, SafetyPolicy.evaluate(
                true, true, false, 10.0f, 20f, 10.0f, false, 6f, 20, false, false, false, true));

        // 危险中止：敌对生物、非预期掉血、低饱食无再生、Soul Fray、未唯一命中目标祭坛
        assertEquals(SafetyAction.ABORT_HOSTILE_NEARBY, SafetyPolicy.evaluate(
                true, false, true, 20f, 20f, 20f, false, 6f, 20, false, false, true, true));
        assertEquals(SafetyAction.ABORT_UNEXPECTED_DAMAGE, SafetyPolicy.evaluate(
                true, false, true, 16f, 20f, 20f, false, 6f, 20, false, false, false, true));
        assertEquals(SafetyAction.ABORT_UNEXPECTED_DAMAGE, SafetyPolicy.evaluate(
                true, false, true, 15f, 20f, 20f, true, 6f, 20, false, false, false, true));
        assertEquals(SafetyAction.ABORT_LOW_FOOD, SafetyPolicy.evaluate(
                true, true, true, 12f, 20f, 12f, false, 6f, 14, false, false, false, true));
        assertEquals(SafetyAction.WAIT_FOR_HEAL, SafetyPolicy.evaluate(
                true, true, true, 12f, 20f, 12f, false, 6f, 14, true, false, false, true));
        assertEquals(SafetyAction.ABORT_SOUL_FRAY, SafetyPolicy.evaluate(
                true, false, true, 20f, 20f, 20f, false, 6f, 20, false, true, false, true));
        assertEquals(SafetyAction.ABORT_NO_TARGET_ALTAR, SafetyPolicy.evaluate(
                true, false, true, 20f, 20f, 20f, false, 6f, 20, false, false, false, false));

        // 目标 LP 预充阈值不超过祭坛容量
        assertEquals(1000, SafetyPolicy.targetLpBeforeInsert(1000, 10000));
        assertEquals(8500, SafetyPolicy.targetLpBeforeInsert(25000, 10000));
    }

    // -------------------------------------------------------------------------
    // Issue #38: Thaumcraft 4 Crucible Auto Alchemy / Ore Duplication
    // -------------------------------------------------------------------------

    @Test
    void cruciblePlannerProtectsValuablesAndComputesOreEquivalentNetGain() {
        ItemKey tcIronNugget = new ItemKey("Thaumcraft:ItemNugget", 0, "Iron Nugget", Set.of("nuggetIron"));
        ItemKey gtIronNugget = new ItemKey("gregtech:gt.metaitem.01", 9032, "Iron Nugget", Set.of("nuggetIron"));
        ItemKey cobble = ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey toolPickaxe = ItemKey.of("minecraft:iron_pickaxe", 0, "Enchanted Pick").withCraftUses(120);
        ItemKey chestItem = ItemKey.of("minecraft:chest", 0, "Chest");
        ItemKey diamond = ItemKey.of("minecraft:diamond", 0, "Diamond");
        ItemKey wand = ItemKey.of("Thaumcraft:WandCasting", 0, "Wand");

        // GTNH 自动矿辞统一：TC4 铁粒与 GT 铁粒等价
        assertTrue(ThaumcraftMagicBridge.itemsOreEquivalent(tcIronNugget, gtIronNugget));

        // 源质选料：绝不烧毁催化剂/产物、耐久工具/容器、法杖、钻石；优先少废源质的铁锭而非含杂材料
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(tcIronNugget, 32);
        stock.put(toolPickaxe, 1);
        stock.put(chestItem, 4);
        stock.put(wand, 1);
        stock.put(diamond, 8);
        stock.put(cobble, 64);
        stock.put(ironIngot, 16);

        Map<ItemKey, Map<String, Integer>> aspectTable = new HashMap<>();
        aspectTable.put(toolPickaxe, Map.of("metallum", 12));
        aspectTable.put(chestItem, Map.of("metallum", 10));
        aspectTable.put(wand, Map.of("metallum", 10));
        aspectTable.put(diamond, Map.of("metallum", 8));
        aspectTable.put(cobble, Map.of("metallum", 1, "terra", 4, "perditio", 4));
        aspectTable.put(ironIngot, Map.of("metallum", 4));

        List<ItemKey> feed = CruciblePlanner.selectAspectFeedItems(
                Map.of("metallum", 2), stock, k -> aspectTable.getOrDefault(k, Map.of()),
                List.of(tcIronNugget, gtIronNugget));
        assertEquals(List.of(ironIngot), feed, "must pick clean iron ingot and never burn tools, containers, wand, diamond, or catalyst");

        // 同物嬗变（铁粒 1 -> 3）：期望净增 = 2；捡回自己丢出的催化剂（锅未扣水/源质）净增 = 0！
        CrucibleRecipeInfo dupIron = new CrucibleRecipeInfo(
                "tc4:transiron", "TRANSIRON", List.of(tcIronNugget, gtIronNugget),
                tcIronNugget, 3, Map.of("metallum", 2), true);
        assertEquals(2, CruciblePlanner.expectedNetGainPerCraft(dupIron));
        assertEquals(0, CruciblePlanner.confirmedNetGain(10, 10, false), "self-picked catalyst must count as 0");
        assertEquals(0, CruciblePlanner.confirmedNetGain(10, 12, false), "without crucible consumption must not count");
        assertEquals(2, CruciblePlanner.confirmedNetGain(10, 12, true), "1->3 transmutation yields net +2");

        // 严格沸腾判定（heat > 150）与批次边界清锅策略
        CrucibleSnapshot warm = new CrucibleSnapshot(new BlockPos3(0, 64, 0), 150, 1000, 1000, Map.of());
        CrucibleSnapshot boiling = new CrucibleSnapshot(new BlockPos3(0, 64, 0), 151, 40, 1000, Map.of("terra", 4));
        assertFalse(warm.isBoiling(), "heat == 150 is NOT boiling in TC4");
        assertTrue(boiling.isBoiling(), "heat == 151 IS boiling");
        assertFalse(CruciblePlanner.shouldEmptyCrucible(boiling, 1, 5, false, false),
                "must NEVER empty crucible before output is confirmed");
        assertTrue(CruciblePlanner.shouldEmptyCrucible(boiling, 1, 5, true, false),
                "should empty when water < 50 mB after output confirmed");

        // 倍矿保护：TRANSIRON 铁粒倍矿绝不默认烧铁锭/铁块/铁板/铁矿，改选廉价锡粉/铁栏杆等供体
        ItemKey ironIngotTagged = new ItemKey("minecraft:iron_ingot", 0, "Iron Ingot", Set.of("ingotIron"));
        ItemKey ironBlockTagged = new ItemKey("minecraft:iron_block", 0, "Iron Block", Set.of("blockIron"));
        ItemKey tinDust = new ItemKey("gregtech:gt.metaitem.01", 2057, "Tin Dust", Set.of("dustTin"));
        Map<ItemKey, Integer> dupStock = new LinkedHashMap<>();
        dupStock.put(tcIronNugget, 16);
        dupStock.put(ironIngotTagged, 16);
        dupStock.put(ironBlockTagged, 8);
        dupStock.put(tinDust, 32);
        Map<ItemKey, Map<String, Integer>> dupAspects = new HashMap<>();
        dupAspects.put(ironIngotTagged, Map.of("metallum", 4));
        dupAspects.put(ironBlockTagged, Map.of("metallum", 16));
        dupAspects.put(tinDust, Map.of("metallum", 2, "perditio", 1, "vitreus", 1));
        List<ItemKey> dupFeed = CruciblePlanner.selectAspectFeedItems(
                Map.of("metallum", 2), dupStock, k -> dupAspects.getOrDefault(k, Map.of()),
                List.of(tcIronNugget, gtIronNugget), dupIron);
        assertEquals(List.of(tinDust), dupFeed,
                "iron duplication must NEVER default to burning ingotIron/blockIron when cheap non-iron source exists");

        // 8 轮边界清锅（带杂源质或零源质余水）、禁止投料中清锅、不误清开局已有源质、终态空锅与高速自动补水不反复清
        CrucibleSnapshot after8CleanWater = new CrucibleSnapshot(new BlockPos3(0, 64, 0), 200, 600, 1000, Map.of());
        CrucibleSnapshot after8WithFlux = new CrucibleSnapshot(
                new BlockPos3(0, 64, 0), 200, 600, 1000, Map.of("perditio", 8, "vitreus", 8));
        CrucibleSnapshot emptyCrucible = new CrucibleSnapshot(new BlockPos3(0, 64, 0), 200, 0, 1000, Map.of());
        CrucibleSnapshot fastRefilled = new CrucibleSnapshot(new BlockPos3(0, 64, 0), 180, 1000, 1000, Map.of());
        CrucibleSnapshot playerPreExisting = new CrucibleSnapshot(
                new BlockPos3(0, 64, 0), 200, 1000, 1000, Map.of("ignis", 12));

        assertFalse(CruciblePlanner.shouldEmptyCrucible(playerPreExisting, 0, 20, true, false),
                "must NOT wipe pre-existing player aspects before any craft completes");
        assertTrue(CruciblePlanner.shouldEmptyCrucible(after8CleanWater, 8, 4, true, false),
                "at 8-craft boundary with 600mB water and 0 aspects, must empty BEFORE throwing next batch");
        assertTrue(CruciblePlanner.shouldEmptyCrucible(after8WithFlux, 8, 4, true, false),
                "at 8-craft boundary with impure aspects (e.g. tin dust perditio/vitreus), must empty before next batch");
        assertFalse(CruciblePlanner.shouldEmptyCrucible(after8WithFlux, 8, 4, true, true),
                "must NEVER empty once feeding for the next batch has already started");
        assertFalse(CruciblePlanner.shouldEmptyCrucible(emptyCrucible, 8, 0, true, false),
                "already-empty crucible at task end must NOT loop EMPTY_CRUCIBLE");
        assertTrue(CruciblePlanner.isCrucibleCleanComplete(emptyCrucible, 600, 1, 4),
                "empty crucible (0mB, 0 aspects) completes clean and transitions to refill");
        assertTrue(CruciblePlanner.isCrucibleCleanComplete(emptyCrucible, 900, 1, 0),
                "final empty crucible at remaining==0 completes immediately without looping");
        assertTrue(CruciblePlanner.isCrucibleCleanComplete(fastRefilled, 600, 1, 4),
                "fast auto-refill on next tick (1000mB, 0 aspects) completes clean without re-emptying");
        assertTrue(CruciblePlanner.isCrucibleCleanComplete(fastRefilled, 900, 1, 0),
                "fast auto-refill after final clean finishes immediately");
    }

    @Test
    void bloodMagicLpTopUpStrictOutputGainAndPreExistingAltarProtection() {
        // 1000 LP 石板（5 LP/tick）：剩 180 LP 时不应触发补血，也不应硬补到 400 LP
        assertEquals(60, SafetyPolicy.inCraftLowLpTrigger(5, 10000));
        assertFalse(SafetyPolicy.shouldTopUpDuringCraft(180, 5, 10000),
                "180 LP is plenty for 5 LP/t slate; must not over-cut");
        assertTrue(SafetyPolicy.shouldTopUpDuringCraft(50, 5, 10000),
                "50 LP < 60 LP trigger should top up once");
        assertEquals(140, SafetyPolicy.inCraftResumeLp(5, 10000),
                "resume target must be small (140 LP), so 1 cut (+200 LP) suffices instead of double-cutting to 400");

        // 严格背包实增：0 实增绝不能被 Math.max(1, ...) 记作完成
        assertEquals(0, SafetyPolicy.confirmedOutputGain(5, 5));
        assertEquals(0, SafetyPolicy.confirmedOutputGain(5, 4));
        assertEquals(1, SafetyPolicy.confirmedOutputGain(5, 6));

        // 祭坛原有物品保护：未放料前祭坛上无论放什么（包括目标原料或目标成品）都必须视为外来物品拒绝接管/收取
        ItemKey stone = ItemKey.of("minecraft:stone", 0, "Stone");
        ItemKey slate = ItemKey.of("AWWayofTime:blankSlate", 0, "Blank Slate");
        ItemKey diamond = ItemKey.of("minecraft:diamond", 0, "Diamond");
        assertEquals(AltarSlotVerdict.OK_EMPTY, SafetyPolicy.validateAltarSlot(false, null, stone, slate));
        assertEquals(AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM,
                SafetyPolicy.validateAltarSlot(false, slate, stone, slate),
                "pre-existing output on altar must NEVER be auto-collected");
        assertEquals(AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM,
                SafetyPolicy.validateAltarSlot(false, stone, stone, slate),
                "pre-existing input on altar must NEVER be hijacked");
        assertEquals(AltarSlotVerdict.OWN_INPUT_CRAFTING, SafetyPolicy.validateAltarSlot(true, stone, stone, slate));
        assertEquals(AltarSlotVerdict.OWN_OUTPUT_READY, SafetyPolicy.validateAltarSlot(true, slate, stone, slate));
        assertEquals(AltarSlotVerdict.MISSING_OWN_ITEM, SafetyPolicy.validateAltarSlot(true, null, stone, slate));
        assertEquals(AltarSlotVerdict.UNEXPECTED_FOREIGN_ITEM, SafetyPolicy.validateAltarSlot(true, diamond, stone, slate));

        // 血祭坛等级校验：T1 未同步（reported=0, struct=1）允许 T1 配方，但在第一刀前拦截 T2 配方（如学徒气血宝珠）
        assertTrue(SafetyPolicy.isAltarTierSufficient(1, 0, 1, true),
                "T1 recipe must work on unsynced T1 altar (reportedTier=0)");
        assertTrue(SafetyPolicy.isAltarTierSufficient(1, 0, -1, false),
                "T1 recipe must work even if structure probe is unavailable");
        assertFalse(SafetyPolicy.isAltarTierSufficient(2, 0, 1, true),
                "T2 recipe on unsynced T1 altar must be rejected BEFORE first cut/fetch/insert");
        assertFalse(SafetyPolicy.isAltarTierSufficient(2, 1, 1, true),
                "T2 recipe on synced T1 altar must be rejected");
        assertTrue(SafetyPolicy.isAltarTierSufficient(2, 0, 2, true),
                "real upgraded T2 altar must NOT be rejected even when reportedTier=0");
        assertTrue(SafetyPolicy.isAltarTierSufficient(3, 0, 3, true),
                "real upgraded T3 altar must NOT be rejected");
        assertFalse(SafetyPolicy.isAltarTierSufficient(2, 2, 1, true),
                "broken T2 upgrade runes mid-run must be detected immediately even if reportedTier is still stale 2");
        assertTrue(SafetyPolicy.isAltarTierSufficient(6, 6, 2, false),
                "unloaded outer T6 chunks must not falsely reject a synced T6 altar");
        assertEquals(1, SafetyPolicy.effectiveAltarTier(2, 1, true));
        assertEquals(2, SafetyPolicy.effectiveAltarTier(0, 2, true));

        // 已有足够 LP 时无刀也能启动制作；LP 不足且允许献血时才需要献祭匕首；不允许献血时从不需要刀
        assertFalse(SafetyPolicy.requiresKnifeAtStart(false, 0, 1000, 10000));
        assertFalse(SafetyPolicy.requiresKnifeAtStart(true, 1000, 1000, 10000),
                "when altar already has enough LP, crafting must work even without a knife");
        assertTrue(SafetyPolicy.requiresKnifeAtStart(true, 100, 1000, 10000));
    }

    @Test
    void explicitTargetGuardConcurrencyMutexAndFilteredSearchSelection() {
        BlockPos3 first = new BlockPos3(10, 64, 10);
        BlockPos3 second = new BlockPos3(20, 64, 10);

        // 显式指定目标被禁或失效时必须失败，绝不静默切到第二台可用机器
        MagicTaskGuards.TargetResolution denied = MagicTaskGuards.resolveTarget(first, false, true, List.of(second));
        assertFalse(denied.isOk());
        assertEquals(MagicTaskGuards.TargetError.PREFERRED_DENIED, denied.error);

        MagicTaskGuards.TargetResolution missing = MagicTaskGuards.resolveTarget(first, true, false, List.of(second));
        assertFalse(missing.isOk());
        assertEquals(MagicTaskGuards.TargetError.PREFERRED_MISSING, missing.error);

        // 仅在 preferred == null 时自动选用首台可用机器
        MagicTaskGuards.TargetResolution auto = MagicTaskGuards.resolveTarget(null, false, false, List.of(second));
        assertTrue(auto.isOk());
        assertEquals(second, auto.target);

        // UI 已选目标失效检测
        assertTrue(MagicTaskGuards.isSelectedTargetInvalid(first, List.of(second)));
        assertFalse(MagicTaskGuards.isSelectedTargetInvalid(second, List.of(second)));
        assertFalse(MagicTaskGuards.isSelectedTargetInvalid(null, List.of(second)));

        // start 与 resume 并发互斥（含同类型重复启动），以及空闲/暂停点停不干扰共享导航/容器
        assertEquals(MagicTaskGuards.ConcurrencyDecision.REJECT_SELF_ALREADY_ACTIVE,
                MagicTaskGuards.checkStart(true, true));
        assertEquals(MagicTaskGuards.ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE,
                MagicTaskGuards.checkStart(false, true));
        assertEquals(MagicTaskGuards.ConcurrencyDecision.ALLOW,
                MagicTaskGuards.checkStart(false, false));

        assertEquals(MagicTaskGuards.ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE,
                MagicTaskGuards.checkResume(true, true));
        assertEquals(MagicTaskGuards.ConcurrencyDecision.REJECT_NOT_PAUSED,
                MagicTaskGuards.checkResume(false, false));
        assertEquals(MagicTaskGuards.ConcurrencyDecision.ALLOW,
                MagicTaskGuards.checkResume(true, false));

        assertFalse(MagicTaskGuards.shouldCancelSharedResourcesOnStop(false),
                "stopping an IDLE or PAUSED controller must NEVER cancel another task's navigation/container");
        assertTrue(MagicTaskGuards.shouldCancelSharedResourcesOnStop(true));

        // 三页搜索过滤：仅在已过滤结果中保持或初始化选择，0 匹配时必须清空
        assertEquals("r2", MagicTaskGuards.selectFilteredId("r2", List.of("r1", "r2")));
        assertEquals("r1", MagicTaskGuards.selectFilteredId("hidden_prev", List.of("r1", "r2")));
        assertEquals("", MagicTaskGuards.selectFilteredId("hidden_prev", Collections.emptyList()));
    }

    // -------------------------------------------------------------------------
    // Issue #37: Thaumcraft 4 Auto Infusion
    // -------------------------------------------------------------------------

    @Test
    void distillationWaitsForNewEssentiaAndChecksActualAlembicStack() {
        BlockPos3 pos = new BlockPos3(2, 65, 3);
        AlembicSnapshot first = new AlembicSnapshot(new BlockPos3(2, 66, 3), "ignis", 5, 32, true);
        AlembicSnapshot second = new AlembicSnapshot(new BlockPos3(2, 67, 3), "potentia", 2, 32, true);
        AlembicSnapshot empty = new AlembicSnapshot(new BlockPos3(2, 66, 3), "", 0, 32, true);
        AlembicSnapshot full = new AlembicSnapshot(new BlockPos3(2, 66, 3), "potentia", 32, 32, true);
        assertTrue(InfusionPlanner.canDistillAt(pos, List.of(empty), "potentia"));
        assertTrue(InfusionPlanner.canDistillAt(pos, List.of(second, first), "potentia"));
        assertFalse(InfusionPlanner.canDistillAt(pos, List.of(second), "potentia"), "a gap blocks transfer");
        assertFalse(InfusionPlanner.canDistillAt(pos, List.of(full), "potentia"));
        assertFalse(InfusionPlanner.canDistillAt(new BlockPos3(3, 65, 3), List.of(first, second), "potentia"));
        assertEquals(2, InfusionPlanner.amountInAlembics(List.of(first, second), "potentia"));
        assertFalse(InfusionPlanner.readyForNextDose(0, 2, 2), "no verified progress");
        assertFalse(InfusionPlanner.readyForNextDose(1, 2, 3), "last batch is still arriving");
        assertFalse(InfusionPlanner.readyForNextDose(0, 2, 1), "external withdrawal is not production");
        assertTrue(InfusionPlanner.readyForNextDose(0, 2, 4), "closed windows retain stale client input slots");
    }

    @Test
    void infusionPlannerProtectsOccupiedPedestalsPairsSymmetricallyAndValidatesDistillationAndOutput() {
        BlockPos3 matrix = new BlockPos3(0, 66, 0);
        assertEquals(new BlockPos3(0, 64, 0), InfusionPlanner.centralPedestalOf(matrix));

        ItemKey preExisting = ItemKey.of("minecraft:diamond_sword", 0, "Player Sword");
        BlockPos3 pN = new BlockPos3(0, 64, -3);
        BlockPos3 pS = new BlockPos3(0, 64, 3);
        BlockPos3 pE = new BlockPos3(3, 64, 0);
        BlockPos3 pW = new BlockPos3(-3, 64, 0);
        BlockPos3 pNE = new BlockPos3(2, 64, -2); // 非对称孤立基座

        List<PedestalSnapshot> outer = List.of(
                new PedestalSnapshot(pN, preExisting), // 已有物品，必须保护
                new PedestalSnapshot(pS, null),
                new PedestalSnapshot(pE, null),
                new PedestalSnapshot(pW, null),
                new PedestalSnapshot(pNE, null));

        // 需放 2 件组件 -> 必选对称一对 (pE, pW)，绝不碰 pN，不优先选不对称的 (pS, pNE)
        List<BlockPos3> chosen = InfusionPlanner.selectSymmetricEmptyPedestals(matrix, outer, 2);
        assertEquals(2, chosen.size());
        assertFalse(chosen.contains(pN), "must protect pre-existing item on pedestal");
        assertTrue(chosen.contains(pE) && chosen.contains(pW), "must prefer symmetric opposite pair");

        // 源质罐缺口汇总与蒸馏器取罐门槛（避免只出 1 点就浪费整只空罐）
        List<JarSnapshot> jars = List.of(
                new JarSnapshot(new BlockPos3(4, 64, 0), "potentia", 6, 64, false, ""),
                new JarSnapshot(new BlockPos3(4, 64, 1), "auram", 4, 64, false, ""));
        Map<String, Integer> deficit = InfusionPlanner.computeEssentiaDeficit(
                Map.of("potentia", 8, "auram", 4), jars);
        assertEquals(Map.of("potentia", 2), deficit);

        AlembicSnapshot alPartial = new AlembicSnapshot(new BlockPos3(6, 65, 0), "potentia", 1, 32, true);
        AlembicSnapshot alReady = new AlembicSnapshot(new BlockPos3(6, 65, 0), "potentia", 2, 32, true);
        assertFalse(InfusionPlanner.isAlembicReadyToDraw(alPartial, 2, true),
                "must wait while furnace is still working instead of wasting a jar on 1/2 aspect");
        assertTrue(InfusionPlanner.isAlembicReadyToDraw(alReady, 2, true));
        assertTrue(InfusionPlanner.isAlembicReadyToDraw(alPartial, 2, false),
                "may draw remaining 1 aspect once furnace is completely idle");

        // 严格成品匹配（含 meta 与 NBT 指纹）
        ItemKey capSilver = ItemKey.of("Thaumcraft:WandCap", 4, "Silver Cap");
        ItemKey capWrongMeta = ItemKey.of("Thaumcraft:WandCap", 5, "Inert Silver Cap");
        assertTrue(InfusionPlanner.matchesInfusionOutput(capSilver, "{charged:1b}", capSilver, "{charged:1b}"));
        assertFalse(InfusionPlanner.matchesInfusionOutput(capWrongMeta, "{charged:1b}", capSilver, "{charged:1b}"));
        assertFalse(InfusionPlanner.matchesInfusionOutput(capSilver, "{charged:0b}", capSilver, "{charged:1b}"));
        assertFalse(InfusionPlanner.matchesInfusionOutput(capSilver, "", capSilver, "{charged:1b}"));
        assertTrue(InfusionPlanner.matchesInfusionOutput(capSilver, "", capSilver, ""));

        // 满罐 NBT 解析与特化键互转（terra=7 与 potentia=2 绝不合并，按需精准取罐不碰错罐）
        NBTTagCompound terraTag = new NBTTagCompound();
        NBTTagList terraList = new NBTTagList();
        NBTTagCompound terraEntry = new NBTTagCompound();
        terraEntry.setString("key", "terra");
        terraEntry.setInteger("amount", 7);
        terraList.appendTag(terraEntry);
        terraTag.setTag("Aspects", terraList);

        NBTTagCompound potTag = new NBTTagCompound();
        NBTTagList potList = new NBTTagList();
        NBTTagCompound potEntry = new NBTTagCompound();
        potEntry.setString("key", "potentia");
        potEntry.setInteger("amount", 2);
        potList.appendTag(potEntry);
        potTag.setTag("Aspects", potList);

        String terraSuffix = ThaumcraftMagicBridge.filledJarKeySuffix(terraTag);
        String potSuffix = ThaumcraftMagicBridge.filledJarKeySuffix(potTag);
        assertEquals("#jar=terra=7", terraSuffix);
        assertEquals("#jar=potentia=2", potSuffix);
        assertNotEquals(terraSuffix, potSuffix);
        assertEquals(Map.of("potentia", 2), ThaumcraftMagicBridge.readFilledJarAspectsFromNbt(
                ThaumcraftMagicBridge.buildFilledJarNbtFromSuffix(potSuffix)));

        ItemKey terraJarKey = ItemKey.of(ThaumcraftMagicBridge.FILLED_JAR_ID + terraSuffix, 0, "Jar (terra×7)");
        ItemKey potJarKey = ItemKey.of(ThaumcraftMagicBridge.FILLED_JAR_ID + potSuffix, 0, "Jar (potentia×2)");
        assertNotEquals(terraJarKey, potJarKey, "terra=7 and potentia=2 filled jars must never collapse to one ItemKey");
        Map<ItemKey, Integer> chestStock = new LinkedHashMap<>();
        chestStock.put(terraJarKey, 1);
        chestStock.put(potJarKey, 1);
        assertEquals(potJarKey, Tc4InfusionAutoController.findBestFilledJarKeyInStock(chestStock, "potentia", 2));
        assertNull(Tc4InfusionAutoController.findBestFilledJarKeyInStock(chestStock, "potentia", 2, Set.of(potJarKey)),
                "already-failed jar key must be excluded so PREPARE_ESSENTIA never retries the same failed chest forever");
        assertNull(Tc4InfusionAutoController.findBestFilledJarKeyInStock(chestStock, "auram", 2));

        // 可选兼容：无 BloodMagic / TC4 模组环境下安全返回 false 不抛异常
        assertFalse(BloodMagicBridge.isAvailable());
        assertFalse(ThaumcraftMagicBridge.isAvailable());
    }
}
