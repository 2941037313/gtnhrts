package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.HashSet;
import java.util.Set;

/**
 * 基于 GTNH 2.9.0 官方 {@code PacketPickBlock} 的纯客户端 AE2 无线终端瞬时取物动作。
 *
 * <p>兼容放在主背包或 Baubles 饰品栏中的已绑定 AE2 无线终端，全程零 GUI 弹窗、零走位！
 * 单次最多可将一整组 {@code targetKey} 直接拉入玩家快捷栏。若玩家背包已全满（且没有可合并的同种未满组），
 * 会先自动将非必需物品存回 AE2；若 AE2 意外弹出了 {@code GuiCraftAmount}（说明上次缓存刷新后 ME 库存已耗尽归零），
 * 则立即将其关闭并优雅返回失败，以便上层调用无缝回退至实体箱子或自动合成。</p>
 */
public final class Ae2PickBlockFetchAction implements IExecutionStep {
    private enum Phase {
        INIT,
        OFFLOADING,
        WAITING_PICK
    }

    private final ItemKey targetKey;
    private final ItemStack prototype;
    private Phase phase = Phase.INIT;
    private StorageDepositAction subDeposit;
    private int initialCount;
    private int received;
    private boolean awaitingPick, pickReserved;

    int receivedCount() { return received; }

    boolean pendingTransfer() {
        return awaitingPick || (subDeposit != null && subDeposit.hasPendingTransfer());
    }
    private int waitTicks;
    private String statusText;
    private String failureReason = "";

    public Ae2PickBlockFetchAction(ItemKey targetKey, ItemStack prototype) {
        this.targetKey = targetKey;
        this.prototype = prototype != null ? prototype.copy() : ItemKeyAdapter.toStack(targetKey);
        if (this.prototype != null) this.prototype.stackSize = 1;
        this.statusText = RtsI18n.zhEn("AE2 无线直拉: ", "AE2 Wireless Direct Pull: ")
                + (targetKey != null ? targetKey.displayName : "?");
    }

    public ItemKey getTarget() {
        return targetKey;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Player not in world";
            return Status.FAILED;
        }
        if (targetKey == null || prototype == null || prototype.getItem() == null) {
            failureReason = "Invalid target prototype for AE2 pick-block";
            return Status.FAILED;
        }

        // 若上次同步后 ME 库存已归零，拦截并关闭意外弹出的 AE2 GuiCraftAmount / ContainerCraftAmount（无论前台或无头模式）
        if (isAe2CraftAmountOpen(mc)) {
            awaitingPick = false;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            failureReason = RtsI18n.zhEn(
                    "AE2 库存不足 (" + targetKey.displayName + ")",
                    "Insufficient AE2 stock (" + targetKey.displayName + ")");
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (!UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                        || !UnifiedStorageBridge.isAe2PickBlockSupported()) {
                    failureReason = "No linked AE2 Wireless Terminal for direct pick-block";
                    return Status.FAILED;
                }
                initialCount = countInPlayerInv(mc, targetKey);
                if (initialCount > 0) {
                    return Status.DONE;
                }

                // 当背包中没有未满的同种物品组时，PacketPickBlock 要求背包至少留有 1 个空槽位
                if (!hasFreeSlotOrPartialSpace(mc, prototype)) {
                    Set<ItemKey> keep = new HashSet<>();
                    keep.add(targetKey);
                    subDeposit = new StorageDepositAction(WorldStation.AE2_WIRELESS_POS, keep, 4);
                    phase = Phase.OFFLOADING;
                    statusText = RtsI18n.zhEn(
                            "AE2 无线整理背包空位以直拉 " + targetKey.displayName,
                            "Offloading to AE2 to free inventory space for " + targetKey.displayName);
                    return Status.RUNNING;
                }

                return sendPickPacketAndWait();
            }

            case OFFLOADING: {
                if (subDeposit == null) {
                    phase = Phase.INIT;
                    return Status.RUNNING;
                }
                Status ds = subDeposit.tick(mc);
                statusText = subDeposit.getStatusText();
                if (ds == Status.DONE) {
                    subDeposit = null;
                    if (!hasFreeSlotOrPartialSpace(mc, prototype)) {
                        failureReason = "Inventory still full after AE2 offload";
                        return Status.FAILED;
                    }
                    return sendPickPacketAndWait();
                } else if (ds == Status.FAILED) {
                    failureReason = "AE2 offload failed: " + subDeposit.getFailureReason();
                    subDeposit = null;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case WAITING_PICK: {
                int nowCount = countInPlayerInv(mc, targetKey);
                if (nowCount > initialCount) {
                    received = nowCount - initialCount;
                    StationRegistry.get().reserveAe2Withdrawal(WorldStation.AE2_WIRELESS_POS, prototype, received);
                    awaitingPick = false;
                    GtnhRtsMod.LOG.info("[AE2PickBlock] Pulled {}x {} directly from AE2 in {} ticks",
                            (nowCount - initialCount), targetKey.displayName, waitTicks);
                    return Status.DONE;
                }
                if (++waitTicks >= 12) {
                    reservePendingPick();
                    HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    failureReason = "AE2 direct pull timed out for " + targetKey.displayName;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private void reservePendingPick() {
        if (!awaitingPick || pickReserved) return;
        StationRegistry.get().reserveAe2Withdrawal(WorldStation.AE2_WIRELESS_POS, prototype, prototype.getMaxStackSize());
        pickReserved = true;
    }

    private Status sendPickPacketAndWait() {
        HeadlessContainerHelper.markAutoContainerOpenRequested();
        if (!UnifiedStorageBridge.sendAe2PickBlock(prototype)) {
            failureReason = "Failed to send AE2 PacketPickBlock for " + targetKey.displayName;
            return Status.FAILED;
        }
        waitTicks = 0;
        awaitingPick = true;
        phase = Phase.WAITING_PICK;
        statusText = RtsI18n.zhEn("AE2 无线直拉: ", "AE2 Wireless Direct Pull: ") + targetKey.displayName;
        return Status.RUNNING;
    }

    private static boolean isAe2CraftAmountOpen(Minecraft mc) {
        if (mc == null) return false;
        if (UnifiedStorageBridge.isAe2CraftAmountScreen(mc.currentScreen)) {
            return true;
        }
        if (UnifiedStorageBridge.isAe2CraftAmountScreen(HeadlessContainerHelper.getActiveHeadlessGui())) {
            return true;
        }
        if (mc.thePlayer != null && mc.thePlayer.openContainer != null) {
            String cn = mc.thePlayer.openContainer.getClass().getName();
            if (cn.contains("ContainerCraftAmount") || cn.endsWith(".CraftAmount")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasFreeSlotOrPartialSpace(Minecraft mc, ItemStack proto) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(inv.length);
        int maxStack = proto != null ? Math.max(1, proto.getMaxStackSize()) : 64;
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = inv[i];
            if (st == null || st.stackSize <= 0) return true;
            if (proto != null
                    && st.stackSize < Math.min(maxStack, st.getMaxStackSize())
                    && st.isItemEqual(proto)
                    && ItemStack.areItemStackTagsEqual(st, proto)) {
                return true;
            }
        }
        return false;
    }

    private static int countInPlayerInv(Minecraft mc, ItemKey key) {
        int sum = 0;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    @Override
    public String getStatusText() {
        return statusText;
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (subDeposit != null) {
            subDeposit.cancel(mc);
            subDeposit = null;
        }
        if (phase == Phase.WAITING_PICK) {
            reservePendingPick();
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        }
        if (mc != null && mc.thePlayer != null && isAe2CraftAmountOpen(mc)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }
}
