package com.gtnhrts;

import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.CompartmentProxyHelper;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CompartmentAccessTest {
    @Test
    void binnieAsyncSlotSyncRequiresFullWindowSyncAndDisablesShiftClick() {
        String binnieCls = CompartmentProxyHelper.BINNIE_CONTAINER_CLASS;
        String tconCls = CompartmentProxyHelper.TCON_STATION_CONTAINER_CLASS;
        String vanillaChestCls = "net.minecraft.inventory.ContainerChest";

        // 兼容旧 3 参签名：仅在 slotCount <= 36 时等待
        assertTrue(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(binnieCls, 0, 0));
        assertFalse(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(binnieCls, 436, 0));

        // 新 4 参签名：即使客户端已建好 436 格，未收到完整 S30(436) 前（如服务端 450ms 卡顿）必须持续等待直至上限
        assertTrue(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(binnieCls, 436, false, 0));
        assertTrue(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(binnieCls, 436, false, 15));
        assertTrue(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                binnieCls, 436, false, HeadlessContainerHelper.AsyncSlotSyncPolicy.MAX_BINNIE_FULL_SYNC_WAIT_TICKS - 1));
        assertFalse(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                binnieCls, 436, false, HeadlessContainerHelper.AsyncSlotSyncPolicy.MAX_BINNIE_FULL_SYNC_WAIT_TICKS));
        // 完整 S30(436) 到达后立即放行
        assertFalse(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(binnieCls, 436, true, 9));
        // 非 Binnie 容器不受此策略阻塞
        assertFalse(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(vanillaChestCls, 63, false, 0));

        // BinnieSyncPolicy：必须同时满足 36 玩家格 + 400 存储格 + fullWindowSynced
        assertFalse(CompartmentProxyHelper.BinnieSyncPolicy.isFullSlotRegistrationComplete(36, 400, 400, false),
                "Unconfirmed S30 must not be treated as ready");
        assertFalse(CompartmentProxyHelper.BinnieSyncPolicy.isFullSlotRegistrationComplete(0, 400, 400, true),
                "Packet 1 (400 storage slots without 36 player slots) must not be treated as ready");
        assertFalse(CompartmentProxyHelper.BinnieSyncPolicy.isFullSlotRegistrationComplete(36, 399, 400, true),
                "Incomplete compartment slot count must not be treated as ready");
        assertTrue(CompartmentProxyHelper.BinnieSyncPolicy.isFullSlotRegistrationComplete(36, 400, 400, true));

        // Shift 取物禁用规则：Binnie 组合箱与匠魂合成站代理一律禁用 Shift，原版箱子保持放行
        assertFalse(CompartmentProxyHelper.BinnieSyncPolicy.allowShiftClickWithdraw(binnieCls, false));
        assertFalse(CompartmentProxyHelper.BinnieSyncPolicy.allowShiftClickWithdraw(tconCls, true));
        assertFalse(CompartmentProxyHelper.BinnieSyncPolicy.allowShiftClickWithdraw(tconCls, false));
        assertFalse(CompartmentProxyHelper.BinnieSyncPolicy.allowShiftClickWithdraw(vanillaChestCls, true));
        assertTrue(CompartmentProxyHelper.BinnieSyncPolicy.allowShiftClickWithdraw(vanillaChestCls, false));
    }

    @Test
    void craftingStationProxyBindingPredictionRespectsDirectionOrderBlacklistAndPermissions() {
        BlockPos3 compartmentPos = new BlockPos3(10, 64, 10);
        BlockPos3 disabledOtherChestPos = new BlockPos3(10, 63, 11); // 位于合成站下方（DOWN 优先于 NORTH/EAST）
        BlockPos3 patternChestPos = new BlockPos3(10, 65, 11);
        BlockPos3 furnacePos = new BlockPos3(11, 64, 11);
        BlockPos3 blacklistedChestPos = new BlockPos3(10, 64, 12);

        Set<String> tconBlacklist = Set.of(
                "net.minecraft.tileentity.TileEntityInfinityChest",
                "com.example.BlacklistedChest");

        var compartment = new CompartmentProxyHelper.CraftingStationBindPolicy.NeighborTile(
                compartmentPos, "binnie.core.machines.TileEntityMachine", true, true, 400,
                false, false, false, false);
        var otherVanillaChest = new CompartmentProxyHelper.CraftingStationBindPolicy.NeighborTile(
                disabledOtherChestPos, "net.minecraft.tileentity.TileEntityChest", true, false, -1,
                false, false, false, false);
        var patternChest = new CompartmentProxyHelper.CraftingStationBindPolicy.NeighborTile(
                patternChestPos, CompartmentProxyHelper.TCON_PATTERN_CHEST_CLASS, true, false, -1,
                false, true, false, false);
        var furnace = new CompartmentProxyHelper.CraftingStationBindPolicy.NeighborTile(
                furnacePos, "net.minecraft.tileentity.TileEntityFurnace", true, true, 3,
                false, false, true, false);
        var blacklistedChest = new CompartmentProxyHelper.CraftingStationBindPolicy.NeighborTile(
                blacklistedChestPos, "com.example.BlacklistedChest", true, false, -1,
                false, false, false, false);
        var closedSidedMachine = new CompartmentProxyHelper.CraftingStationBindPolicy.NeighborTile(
                new BlockPos3(9, 64, 11), "gregtech.api.metatileentity.BaseMetaTileEntity", true, true, 0,
                false, false, false, false);

        // 情形 1：合成站下方紧邻另一只箱子（即使在 RTS 中被拉黑，TConstruct 仍按 DOWN 先绑它）-> 绝不作为组合箱代理！
        List<CompartmentProxyHelper.CraftingStationBindPolicy.NeighborTile> shadowedNeighbors = Arrays.asList(
                otherVanillaChest, compartment);
        assertEquals(disabledOtherChestPos,
                CompartmentProxyHelper.CraftingStationBindPolicy.selectPrimaryInventory(shadowedNeighbors, tconBlacklist));
        assertFalse(CompartmentProxyHelper.CraftingStationBindPolicy.doesStationBindTarget(
                compartmentPos, shadowedNeighbors, tconBlacklist),
                "Station that binds an earlier chest in VALID_DIRECTIONS order must NOT proxy the compartment");

        // 情形 2：前面的相邻方块依次为模具箱、熔炉、TConstruct 黑名单箱、零可访问槽 ISidedInventory，随后是组合箱 -> 精确命中组合箱！
        List<CompartmentProxyHelper.CraftingStationBindPolicy.NeighborTile> skippedBeforeCompartment = Arrays.asList(
                patternChest, furnace, blacklistedChest, closedSidedMachine, compartment);
        assertTrue(CompartmentProxyHelper.CraftingStationBindPolicy.doesStationBindTarget(
                compartmentPos, skippedBeforeCompartment, tconBlacklist));

        // 情形 3：若 Binnie TileEntityMachine 本身被加入 TConstruct 黑名单 -> 拒绝代理
        assertFalse(CompartmentProxyHelper.CraftingStationBindPolicy.doesStationBindTarget(
                compartmentPos, List.of(compartment), Set.of("binnie.core.machines.TileEntityMachine")));

        // 情形 4：代理候选优选：过滤无权限和未绑定目标的合成站，选距玩家最近的有效代理站
        BlockPos3 feet = new BlockPos3(10, 64, 8);
        BlockPos3 blockedCloseStation = new BlockPos3(10, 64, 9);
        BlockPos3 wrongBindCloseStation = new BlockPos3(11, 64, 10);
        BlockPos3 validNearStation = new BlockPos3(9, 64, 10);
        BlockPos3 validFarStation = new BlockPos3(10, 64, 11);
        BlockPos3 chosen = CompartmentProxyHelper.CraftingStationBindPolicy.selectBestProxyStation(feet, List.of(
                new CompartmentProxyHelper.CraftingStationBindPolicy.ProxyCandidate(blockedCloseStation, false, true),
                new CompartmentProxyHelper.CraftingStationBindPolicy.ProxyCandidate(wrongBindCloseStation, true, false),
                new CompartmentProxyHelper.CraftingStationBindPolicy.ProxyCandidate(validFarStation, true, true),
                new CompartmentProxyHelper.CraftingStationBindPolicy.ProxyCandidate(validNearStation, true, true)));
        assertEquals(validNearStation, chosen);
    }

    @Test
    void runtimeProxyVerificationRejectsWrongTargetMissingSlotsUnsyncedOrDoubleChest() {
        assertTrue(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, true, true, true, true, true, true, 400, 400));

        // 任一校验条件不满足即拒绝，防止误碰合成格、双箱或其他相邻箱子
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                false, true, true, true, true, true, true, 400, 400), "Non-CraftingStation container");
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, false, true, true, true, true, true, 400, 400), "Window S30 not synced yet");
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, true, false, true, true, true, true, 400, 400), "Logic tile mismatch");
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, true, true, false, true, true, true, 400, 400), "Proxy tile invalidated");
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, true, true, true, false, true, true, 400, 400), "Target tile invalidated");
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, true, true, true, true, false, true, 400, 400), "First inventory is not target compartment");
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, true, true, true, true, true, false, 400, 400), "Second inventory non-null (double chest)");
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, true, true, true, true, true, true, 399, 400), "Missing compartment slots");
        assertFalse(CompartmentProxyHelper.RuntimeProxyVerificationPolicy.isValidProxyWindow(
                true, true, true, true, true, true, true, 0, 400), "Zero verified slots");
    }
}
