package com.gtnhrts;

import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.actions.ChiselCraftAction;
import com.gtnhrts.production.execution.actions.FluidDisposeAction;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction;
import com.gtnhrts.production.execution.actions.WaterFillAction;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.execution.gui.GtCircuitHelper;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 2 轮执行引擎与 GUI 可靠性修复的纯 Java 无头 JUnit 5 回归测试套件。
 *
 * <p>严格零 Minecraft、LWJGL 或可选模组编译期类导入依赖。</p>
 */
class Round2ExecutionReliabilityTest {

    @Test
    void productionPrefersAnEmptyOrUnreservedSlotBeforeTemporarilySwapping() {
        boolean[] occupied = new boolean[9];
        Arrays.fill(occupied, true);
        int allNine = 0x1ff;
        assertEquals(8, HeadlessContainerHelper.HotbarSwapPolicy.chooseProductionSlot(8, occupied, allNine));
        assertEquals(2, HeadlessContainerHelper.HotbarSwapPolicy.chooseProductionSlot(8, occupied, allNine ^ (1 << 2)));
        occupied[4] = false;
        assertEquals(4, HeadlessContainerHelper.HotbarSwapPolicy.chooseProductionSlot(8, occupied, allNine));
    }

    @Test
    void cannerWaitsForBothSulfuricFuelCellsBeforeRequestingMore() {
        assertEquals(-1, MachineProcessAction.InputTopUpLogic.confirmedPour(2000, 18000, 17000, 8));
        assertEquals(2000, MachineProcessAction.InputTopUpLogic.confirmedPour(2000, 18000, 16000, 7));
        assertEquals(1000, MachineProcessAction.InputTopUpLogic.confirmedPour(2000, 18000, 17000, 0));
        assertEquals(1000, MachineProcessAction.InputTopUpLogic.confirmedPour(1000, 18000, 16000, 0));
        assertEquals(0, MachineProcessAction.InputTopUpLogic.confirmedPour(0, 18000, 16000, 0));
        assertEquals(0, MachineProcessAction.InputTopUpLogic.confirmedPour(2000, 18000, 18000, 0));
    }

    @Test
    void reopeningMachineOnlyCreditsConfirmedTransfers() {
        assertTrue(MachineProcessAction.InputTopUpLogic.canDiscardWindowClicks(true, false, true));
        assertTrue(MachineProcessAction.InputTopUpLogic.canDiscardWindowClicks(true, true, false));
        assertFalse(MachineProcessAction.InputTopUpLogic.canDiscardWindowClicks(true, false, false));
        assertTrue(MachineProcessAction.InputTopUpLogic.matchesReopenedTransfer(0, 0, 16));
        assertTrue(MachineProcessAction.InputTopUpLogic.matchesReopenedTransfer(4, 4, 16));
        assertFalse(MachineProcessAction.InputTopUpLogic.matchesReopenedTransfer(4, 0, 16));
        assertFalse(MachineProcessAction.InputTopUpLogic.matchesReopenedTransfer(5, 5, 4));
    }

    @Test
    void slotClassificationExcludesArmorBaublesAndOffhandFromPlayerAndMachineSlots() {
        // 合法的玩家主背包槽位索引严格限定在 0..35 范围内
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(0));
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(35));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(-1));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(36));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventoryIndex(40));

        // 原版玩家容器的护甲槽（InventoryPlayer 索引 36..39）必须从玩家可用槽与机器槽两边同时剔除
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                true, 39, "net.minecraft.inventory.ContainerPlayer$1",
                "net.minecraft.entity.player.InventoryPlayer", ""));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                true, false, 39, "net.minecraft.inventory.ContainerPlayer$1",
                "net.minecraft.entity.player.InventoryPlayer", ""));

        // ModularUI2 的护甲包装槽（slotIndex 0..3 且 isPlayerSlot == true）必须被精准排除，严禁误脱护甲！
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                false, 0, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.PlayerArmorInvWrapper"));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                false, true, 0, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.PlayerArmorInvWrapper"));

        // 饰品栏（Baubles）与副手槽（Backhand）同样被排除在普通存取槽之外
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                false, 1, "baubles.common.container.SlotBauble", "baubles.common.container.InventoryBaubles", ""));
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                false, 0, "xonin.backhand.client.SlotOffhand", "", "PlayerOffhandInvWrapper"));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                true, false, 40, "net.minecraft.inventory.Slot",
                "net.minecraft.entity.player.InventoryPlayer", ""));

        // 真实的玩家主背包与快捷栏槽位（0..35）归类为玩家槽位且不被排除
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                true, 8, "net.minecraft.inventory.Slot",
                "net.minecraft.entity.player.InventoryPlayer", ""));
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                true, false, 8, "net.minecraft.inventory.Slot",
                "net.minecraft.entity.player.InventoryPlayer", ""));
        assertTrue(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                false, true, 22, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.PlayerMainInvWrapper"));

        // 机器与箱子容器自身的槽位既不属于被排除的装备槽，也不属于玩家背包槽
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isExcludedEquipmentSlot(
                false, 0, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.ItemStackHandler"));
        assertFalse(ContainerSlotAdapter.SlotClassificationPolicy.isPlayerMainInventorySlot(
                false, false, 0, "com.cleanroommc.modularui.widgets.slot.ModularSlot", "",
                "com.cleanroommc.modularui.utils.item.ItemStackHandler"));
    }

    @Test
    void inputTopUpLogicAllowsPartialStacksWhenNoEmptySlotsRemain() {
        // 单输入槽压缩机处理 72 个金属锭：已消耗 63 个 -> 0 号槽剩 1 个锭（空槽数 0，剩余可叠加空间 63）
        assertTrue(MachineProcessAction.InputTopUpLogic.hasPartialStackSpace(1, 64));
        assertFalse(MachineProcessAction.InputTopUpLogic.hasPartialStackSpace(64, 64));
        assertFalse(MachineProcessAction.InputTopUpLogic.hasPartialStackSpace(1, 1));

        assertTrue(MachineProcessAction.InputTopUpLogic.canInsertSolidInput(
                8, true, 0, true, 0),
                "Must allow topping up 8 remaining Ingots onto a 1/64 partial stack even with 0 empty input slots");

        // 0 号槽已满 64/64 且空槽数为 0 时，必须等待机器至少消耗完 1 批后再补料
        assertFalse(MachineProcessAction.InputTopUpLogic.canInsertSolidInput(
                8, false, 0, true, 0));

        // 双输入槽合金炉：0 号槽装满 64/64 铜锭、1 号槽为空，且锡锭尚未装入（需预留空槽 reserveEmpty = 1）
        assertFalse(MachineProcessAction.InputTopUpLogic.canUseEmptyInputSlot(1, true, 1),
                "Must NOT steal the last empty input slot for a 2nd stack of Copper while Tin still needs it");
        assertTrue(MachineProcessAction.InputTopUpLogic.canInsertSolidInput(
                24, false, 1, false, 0),
                "Unloaded Tin must be allowed into the reserved empty slot");

        // 剩余待投料需求为 0 时绝不触发多余补料
        assertFalse(MachineProcessAction.InputTopUpLogic.canInsertSolidInput(
                0, true, 2, false, 0));
    }

    @Test
    void gtCircuitHelperNormalizesZeroAndNegativeToUnsetAndClampsMax24() {
        assertEquals(-1, GtCircuitHelper.normalizeRequiredCircuit(0), "Raw 0 must normalize to -1 (unset)");
        assertEquals(-1, GtCircuitHelper.normalizeRequiredCircuit(-1));
        assertEquals(-1, GtCircuitHelper.normalizeRequiredCircuit(-42));
        assertEquals(1, GtCircuitHelper.normalizeRequiredCircuit(1));
        assertEquals(11, GtCircuitHelper.normalizeRequiredCircuit(11));
        assertEquals(24, GtCircuitHelper.normalizeRequiredCircuit(24));
        assertEquals(24, GtCircuitHelper.normalizeRequiredCircuit(99));
    }

    @Test
    void drainRoomPolicyRequiresSameContainerItemAndExactFilledAmountWhenInventoryFull() {
        // 单个空流体单元即使在背包 0 空槽时也可在光标上原地替换为满单元
        assertTrue(FluidGuiHelper.DrainRoomPolicy.hasRoomForDrainResult(1, 0, false));
        // 一组多个空单元在玩家背包至少有 >= 1 个空槽时允许装填
        assertTrue(FluidGuiHelper.DrainRoomPolicy.hasRoomForDrainResult(16, 1, false));
        assertFalse(FluidGuiHelper.DrainRoomPolicy.hasRoomForDrainResult(16, 0, false));

        // 背包 0 空槽：不同容器物品（如空通用流体单元对比 GT 水单元）无法合并，必须拒绝！
        assertFalse(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                false, 4, 64, "water", 1000, "water", 2000, 1000));

        // 背包 0 空槽：虽同为通用流体单元，但储罐仅剩 144L，与背包已有的 1000L 满单元 NBT 不一致无法堆叠！
        assertFalse(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 4, 64, "molten.tin", 1000, "molten.tin", 144, 1000));

        // 背包 0 空槽：虽为同种流体单元，但背包内已有堆叠已达 64/64 上限 -> 必须拒绝！
        assertFalse(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 64, 64, "oxygen", 1000, "oxygen", 4000, 1000));

        // 背包 0 空槽：储罐有 4000L、单元容量 1000L -> 装出 1000L 恰好可与背包未满的 1000L 同类单元堆叠合并！
        assertTrue(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 12, 64, "oxygen", 1000, "oxygen", 4000, 1000));

        // 背包 0 空槽：装出的 144L 非满装单元可与背包内现有的 144L 同量单元合并堆叠
        assertTrue(FluidGuiHelper.DrainRoomPolicy.canMergeWithExistingFilledSlot(
                true, 3, 64, "molten.tin", 144, "molten.tin", 144, 1000));
    }

    @Test
    void hotbarSwapPolicyChecksChosenHotbarFirstAndDistinguishesNbtTags() {
        boolean[] occ = {true, false, true, false, false, false, false, false, false};
        assertEquals(8, HeadlessContainerHelper.HotbarSwapPolicy.chooseTargetHotbarSlot(0, occ),
                "When preferred slot 0 is occupied by Empty UFC, pick highest empty hotbar slot 8");
        assertEquals(1, HeadlessContainerHelper.HotbarSwapPolicy.chooseTargetHotbarSlot(1, occ));

        // 0 号槽放着空通用单元（NBT 不匹配 -> false），8 号槽收到了氢气通用单元（精确匹配 -> true）
        boolean[] tagMatches = {false, false, false, false, false, false, false, false, true};
        assertEquals(8, HeadlessContainerHelper.HotbarSwapPolicy.resolveLandedHotbarSlot(8, tagMatches),
                "Must select slot 8 (Hydrogen UFC) and never match Empty UFC at slot 0");

        // 即使 0 号槽与 8 号槽放着完全相同的流体单元，当前选中的快捷栏槽位 chosenHotbar (8) 也优先命中
        boolean[] bothMatch = {true, false, false, false, false, false, false, false, true};
        assertEquals(8, HeadlessContainerHelper.HotbarSwapPolicy.resolveLandedHotbarSlot(8, bothMatch));
    }

    @Test
    void protectionPolicyTrustsNegativeHazmatCheckRejectsNanoSuitAndGuardsCryogenicFluids() {
        // 1. IC2 纳米护甲绝不能被误判为防高温防化服
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isArmorPieceFallbackHeatProtective(
                "ic2.core.item.armor.ItemArmorNanoSuit", "ic2.armorNanoChestplate"));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isArmorPieceFallbackHeatProtective(
                "gregtech.common.items.armor.ItemArmorHazmat", "gt.hazmat.chest"));

        // 2. 当 HazardProtection.isWearingFullHeatHazmat 明确返回 Boolean.FALSE 时，严禁回退到四件套名称启发式误放行！
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, false, false, false, Boolean.FALSE, false, 4),
                "Boolean.FALSE from HazardProtection.isWearingFullHeatHazmat must not fall through to string heuristic");
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, false, false, false, Boolean.TRUE, false, 0));

        // 3. 抗火药水 / 火焰免疫仅能抵御高温烫伤，绝不能抵御超低温（<= 220K）冻伤！
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicTemperature(77));
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isCryogenicTemperature(300));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("liquid_nitrogen"));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("liquid_oxygen"));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("liquid_helium"));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("cryotheum"));
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isCryogenicFluidName("molten.kanthal"));

        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, false, false, true, Boolean.FALSE, 0),
                "Fire Resistance protects against hot ingots");
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, true, true, true, Boolean.FALSE, 4),
                "Fire Resistance / immuneToFire must NEVER suppress cryogenic frostbite protection!");
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, true, true, true, null, 0));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isProtectedAgainstHazard(
                false, true, false, false, Boolean.TRUE, 0),
                "Full frost hazmat protects against cryogenic fluids");
    }

    @Test
    void fluidDisposeVerifyPolicySeparatesWalkBudgetAndPollsServerSlotSync() {
        // 远距离寻路行走 500 tick（超过旧版 200 tick 上限）只要仍在 1200 tick 预算内就绝不能误判超时
        assertFalse(FluidDisposeAction.VerifyPolicy.hasTimedOut(500, 0, 0));
        assertTrue(FluidDisposeAction.VerifyPolicy.hasTimedOut(1201, 0, 0));
        assertTrue(FluidDisposeAction.VerifyPolicy.hasTimedOut(10, 241, 0));
        assertTrue(FluidDisposeAction.VerifyPolicy.hasTimedOut(10, 20, 8));

        // 跨多 tick（最多等待 5 tick）的服务端 S2F 槽位同步校验
        assertEquals(FluidDisposeAction.VerifyPolicy.Outcome.WAIT_MORE,
                FluidDisposeAction.VerifyPolicy.evaluatePoll(4, 4, 1, 5));
        assertEquals(FluidDisposeAction.VerifyPolicy.Outcome.WAIT_MORE,
                FluidDisposeAction.VerifyPolicy.evaluatePoll(4, 4, 4, 5));
        assertEquals(FluidDisposeAction.VerifyPolicy.Outcome.PROGRESS,
                FluidDisposeAction.VerifyPolicy.evaluatePoll(4, 3, 2, 5));
        assertEquals(1, FluidDisposeAction.VerifyPolicy.computeEmptiedDelta(4, 3));
        assertEquals(FluidDisposeAction.VerifyPolicy.Outcome.NO_PROGRESS,
                FluidDisposeAction.VerifyPolicy.evaluatePoll(4, 4, 5, 5));
    }

    @Test
    void chiselScrollPolicyComputesRowBasedScrollClampedToMaxRow() {
        // <= 60 variations fit in 6x10 grid -> maxRowScroll = 0
        assertEquals(0, ChiselCraftAction.ScrollPolicy.computeMaxRowScroll(16));
        assertEquals(0, ChiselCraftAction.ScrollPolicy.computeMaxRowScroll(60));
        assertEquals(-1, ChiselCraftAction.ScrollPolicy.computeNextRowScroll(0, 0));

        // 61 种凿子变体占 7 行 -> 最大滚动行数 maxRowScroll = 1；步进序列为 0 -> 1 -> -1
        assertEquals(1, ChiselCraftAction.ScrollPolicy.computeMaxRowScroll(61));
        assertEquals(1, ChiselCraftAction.ScrollPolicy.computeNextRowScroll(0, 1));
        assertEquals(-1, ChiselCraftAction.ScrollPolicy.computeNextRowScroll(1, 1));

        // 135 种凿子变体占 14 行 -> 最大滚动行数 maxRowScroll = 8；步进序列为 0 -> 6 -> 8 -> -1
        int maxRows = ChiselCraftAction.ScrollPolicy.computeMaxRowScroll(135);
        assertEquals(8, maxRows);
        int page1 = ChiselCraftAction.ScrollPolicy.computeNextRowScroll(0, maxRows);
        assertEquals(6, page1);
        int page2 = ChiselCraftAction.ScrollPolicy.computeNextRowScroll(page1, maxRows);
        assertEquals(8, page2);
        assertEquals(-1, ChiselCraftAction.ScrollPolicy.computeNextRowScroll(page2, maxRows));
    }

    @Test
    void waterFillPacingPolicyPollsEveryTickAfterOneTickCooldown() {
        // 第 1 tick（至少 1 tick 最小冷却）：除非已提前达到最终目标产量，否则继续等待同步
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.WAIT_SETTLE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(1, 0, 1, 0, 4));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.DONE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(1, 3, 4, 0, 4));

        // 第 2 tick：收到服务端 S2F 更新包（currentCount > countBeforeClick） -> 立即放行装填下一个单元（单格仅需 2~3 tick！）
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.READY_NEXT_CLICK,
                WaterFillAction.PacingPolicy.evaluateSettleTick(2, 1, 2, 0, 4));

        // 第 2..5 tick 背包数量尚未变化 -> 持续等待直至最多 6 tick 同步超时上限
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.WAIT_SETTLE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(2, 1, 1, 0, 4));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.WAIT_SETTLE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(5, 1, 1, 0, 4));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.READY_NEXT_CLICK,
                WaterFillAction.PacingPolicy.evaluateSettleTick(6, 1, 1, 0, 4));
    }

    @Test
    void waterFillWaitsForReservoirRegenerationOrPendingSlotSync() {
        int reservoir = WaterFillAction.PacingPolicy.RESERVOIR_RETRY_TICKS;
        int pendingSlots = WaterFillAction.PacingPolicy.INVENTORY_SYNC_TICKS;
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.WAIT_SETTLE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(20, 2, 2, 0, 4, reservoir));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.READY_NEXT_CLICK,
                WaterFillAction.PacingPolicy.evaluateSettleTick(reservoir, 2, 2, 0, 4, reservoir));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.WAIT_SETTLE,
                WaterFillAction.PacingPolicy.evaluateSettleTick(reservoir, 2, 2, 0, 4, pendingSlots));
        assertEquals(WaterFillAction.PacingPolicy.StepDecision.READY_NEXT_CLICK,
                WaterFillAction.PacingPolicy.evaluateSettleTick(2, 2, 3, 0, 4, pendingSlots));
    }

    @Test
    void toolMatchLogicUsesBareHandInsteadOfWastingWrenchOnFragileBlocks() {
        // 易碎免工具方块（如玻璃 / 火把 / 泥土）：满足 !requiresToolToDrop && !specialGtOrModTool
        GtnhToolMatchLogic.BlockRequirement fragile = new GtnhToolMatchLogic.BlockRequirement(
                "", -1, "", false, false, false);
        GtnhToolMatchLogic.ToolCandidate gtWrench = new GtnhToolMatchLogic.ToolCandidate(
                0, new HashSet<>(Collections.singletonList("wrench")), -1,
                false, false, 1.0F, 0.05F, false, true);

        GtnhToolMatchLogic.MatchResult resFragile = GtnhToolMatchLogic.selectBestTool(
                fragile, Collections.singletonList(gtWrench), true, 0.05F);
        assertEquals(GtnhToolMatchLogic.SLOT_NONE, resFragile.slot,
                "Non-effective 1.0x GT Wrench must be skipped on fragile blocks so bare hand SLOT_NONE wins");
        assertTrue(resFragile.matchedExactToolAndLevel);

        // 挖掘泥土时，对口的 1x1 铲子（挖掘速度 6.0F > 1.05F）依然优先于空手
        GtnhToolMatchLogic.BlockRequirement dirt = new GtnhToolMatchLogic.BlockRequirement(
                "shovel", 0, "", false, false, false);
        GtnhToolMatchLogic.ToolCandidate shovel = new GtnhToolMatchLogic.ToolCandidate(
                2, new HashSet<>(Collections.singletonList("shovel")), 2,
                true, true, 6.0F, 0.2F, false, true);
        GtnhToolMatchLogic.MatchResult resDirt = GtnhToolMatchLogic.selectBestTool(
                dirt, Arrays.asList(gtWrench, shovel), true, 0.03F);
        assertEquals(2, resDirt.slot);

        // 需要扳手拆卸的 GT 机器即使面板挖掘速度 digSpeed == 1.0F，也依然准确选中 GT 扳手
        GtnhToolMatchLogic.BlockRequirement gtMachine = new GtnhToolMatchLogic.BlockRequirement(
                "wrench", 1, "", false, true, true);
        GtnhToolMatchLogic.ToolCandidate gtWrenchLvl2 = new GtnhToolMatchLogic.ToolCandidate(
                0, new HashSet<>(Collections.singletonList("wrench")), 2,
                true, false, 1.0F, 0.05F, false, true);
        GtnhToolMatchLogic.MatchResult resGt = GtnhToolMatchLogic.selectBestTool(
                gtMachine, Collections.singletonList(gtWrenchLvl2), true, 0.0F);
        assertEquals(0, resGt.slot);

        // 匠魂工具 #tic= 顶端材质解析器及取回掉落物时的最近邻路径排序
        assertEquals(10, GtnhToolMatchLogic.parseTicHeadMaterialId("TConstruct:pickaxe#tic=10,0,9"));
        assertEquals(3, GtnhToolMatchLogic.parseTicHeadMaterialId("TConstruct:shovel#tic=3,0"));
        assertEquals(-1, GtnhToolMatchLogic.parseTicHeadMaterialId("gregtech:gt.metatool.01"));

        List<BlockPos3> raw = Arrays.asList(
                new BlockPos3(20, 64, 0),
                new BlockPos3(2, 64, 0),
                new BlockPos3(5, 64, 0));
        List<BlockPos3> sorted = MachineRecoveryHarvestAction.orderTargetsNearestNeighbor(
                raw, new BlockPos3(0, 64, 0));
        assertEquals(Arrays.asList(
                new BlockPos3(2, 64, 0),
                new BlockPos3(5, 64, 0),
                new BlockPos3(20, 64, 0)), sorted);
    }
}
