package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.gui.ContainerSlotAdapter;
import com.rtsforeman.legacy.production.execution.gui.GuiClickDriver;
import com.rtsforeman.legacy.world.BlockPos3;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

/**
 * 燃煤锅炉清灰（工作流工单 CLEAR_ASH）的真实 GUI 执行步骤：
 * 走到目标锅炉并打开它真实的服务端容器 GUI，找到容器内 {@code slotIndex} 号槽（GT 单方块锅炉 3 号槽 = 灰烬槽），
 * 用真实 shift-click 把槽内灰烬搬进玩家背包，直到该槽清空，最后关闭 GUI。
 *
 * <p>全程只通过 {@link HeadlessContainerHelper} 与 {@link GuiClickDriver} 发出合法 windowClick，
 * 不直接改写任何库存；是否清空以点击后重新读取同一槽位的结果为准。</p>
 */
public final class ClearAshAction implements IExecutionStep {
    private enum Phase {
        /** 走向锅炉并打开真实 GUI。 */
        WALK_AND_OPEN,
        /** 等容器槽位同步完成并定位容器内目标槽位。 */
        OPENING,
        /** 反复 shift-click 灰烬槽，直到槽空。 */
        TAKING,
        /** 等点击队列/光标干净后关闭容器并给出最终结果。 */
        CLOSING
    }

    /** 单次清灰最多尝试的 shift-click 次数。 */
    static final int MAX_ATTEMPTS = 20;
    /** 连续多少次 shift-click 后槽内数量没有变化就认定搬不走（最常见原因是玩家背包已满）。 */
    static final int MAX_NO_CHANGE_ATTEMPTS = 4;
    /** 等待容器打开 / 槽位同步 / 容器意外关闭恢复的最长 tick 数。 */
    static final int OPEN_WAIT_TICKS = 40;
    /** 点击队列清空后再等几 tick，让服务端窗口物品同步回来才核验槽位。 */
    static final int VERIFY_SETTLE_TICKS = 4;
    /** 关窗前等待点击队列归零 / 光标清空的最长 tick 数。 */
    static final int CLOSE_WAIT_TICKS = 80;

    private final BlockPos3 targetPos;
    private final int slotIndex;
    private final WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();

    private Phase phase = Phase.WALK_AND_OPEN;
    private int openWaitTicks;
    private int verifyWaitTicks;
    private int closeWaitTicks;
    private int emptyConfirmTicks;
    private boolean awaitingShiftClick;
    private int attempts;
    private int noChangeAttempts;
    private int lastStackSize;
    private int removedTotal;
    private String targetName = "燃煤锅炉";
    private String failureReason = "";

    public ClearAshAction(BlockPos3 targetPos, int slotIndex) {
        this.targetPos = targetPos;
        this.slotIndex = slotIndex;
        this.walkAction = new WalkAndOpenAction(targetPos, "ClearAsh@" + targetPos);
    }

    /** 已确认从该槽 shift-click 搬走的灰烬件数（首次看到槽已空、无灰可清时为 0）。 */
    public int getRemovedCount() {
        return removedTotal;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = RtsI18n.zhEn("不在世界中，无法清灰", "Not in world; cannot clear ash");
            return Status.FAILED;
        }
        if (targetPos == null || slotIndex < 0) {
            failureReason = "清灰目标无效: pos=" + targetPos + " slot=" + slotIndex;
            return Status.FAILED;
        }
        try {
            switch (phase) {
                case WALK_AND_OPEN: {
                    refreshTargetName(mc);
                    Status st = walkAction.tick(mc);
                    if (st == Status.FAILED) {
                        failureReason = walkAction.getFailureReason();
                        return Status.FAILED;
                    }
                    if (st == Status.DONE) {
                        refreshTargetName(mc);
                        phase = Phase.OPENING;
                        openWaitTicks = 0;
                    }
                    return Status.RUNNING;
                }
                case OPENING:
                    return tickOpening(mc);
                case TAKING:
                    return tickTaking(mc);
                case CLOSING:
                    return tickClosing(mc);
                default:
                    return Status.RUNNING;
            }
        } catch (Throwable t) {
            failureReason = RtsI18n.zhEn("清灰异常: ", "Ash clear error: ") + t;
            GtnhRtsMod.LOG.warn("[ClearAsh] 清灰动作异常 @{}: {}", targetPos, t.toString());
            try {
                cancel(mc);
            } catch (Throwable ignored) {
            }
            return Status.FAILED;
        }
    }

    /** 等 WalkAndOpenAction 返回后容器槽位同步，再定位非玩家背包、slotIndex 匹配的容器槽。 */
    private Status tickOpening(Minecraft mc) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null) {
            if (++openWaitTicks > OPEN_WAIT_TICKS) {
                failureReason = RtsI18n.zhEn(
                        "清灰时容器界面未打开（或已关闭）@",
                        "Container GUI not open while clearing ash @") + targetPos;
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        Slot slot = findTargetSlot(open);
        if (slot == null) {
            // 刚收到开窗包时槽位可能还没同步完（S30 / SLOT_REG），稍等再找。
            if (++openWaitTicks > OPEN_WAIT_TICKS) {
                failureReason = RtsI18n.zhEn(
                        "容器中未找到 " + slotIndex + " 号槽位（" + open.getClass().getSimpleName()
                                + "，" + slotCount(open) + " 格）@",
                        "Slot " + slotIndex + " not found in " + open.getClass().getSimpleName()
                                + " (" + slotCount(open) + " slots) @") + targetPos;
                GtnhRtsMod.LOG.warn("[ClearAsh] {}", failureReason);
                phase = Phase.CLOSING;
                closeWaitTicks = 0;
                return Status.RUNNING;
            }
            return Status.RUNNING;
        }
        GtnhRtsMod.LOG.info("[ClearAsh] 已打开 {}@{} 容器 {}（{} 格），灰烬槽 slotNumber={} 当前 {} 个",
                targetName, targetPos, open.getClass().getSimpleName(), slotCount(open),
                slot.slotNumber, stackSize(slot));
        openWaitTicks = 0;
        verifyWaitTicks = 0;
        closeWaitTicks = 0;
        emptyConfirmTicks = 0;
        attempts = 0;
        noChangeAttempts = 0;
        lastStackSize = 0;
        awaitingShiftClick = false;
        phase = Phase.TAKING;
        return tickTaking(mc);
    }

    /** shift-click 灰烬槽直到槽空；无灰可清直接进入关窗。 */
    private Status tickTaking(Minecraft mc) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null) {
            if (++openWaitTicks > OPEN_WAIT_TICKS) {
                failureReason = RtsI18n.zhEn(
                        "清灰过程中容器界面意外关闭 @",
                        "Container GUI closed unexpectedly while clearing ash @") + targetPos;
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        openWaitTicks = 0;
        if (!clicker.isIdle()) {
            clicker.tick(mc);
            return Status.RUNNING;
        }
        if (!clicker.ensureCursorEmpty(mc, open)) {
            clicker.tick(mc);
            return Status.RUNNING;
        }
        Slot slot = findTargetSlot(open);
        if (slot == null) {
            // 槽位在同步/重开过程中暂时取不到：等几次再判定，避免误报。
            if (++openWaitTicks > OPEN_WAIT_TICKS) {
                failureReason = RtsI18n.zhEn(
                        "容器中未找到 " + slotIndex + " 号槽位 @" + targetPos,
                        "Slot " + slotIndex + " not found in container @" + targetPos);
                GtnhRtsMod.LOG.warn("[ClearAsh] {}", failureReason);
                phase = Phase.CLOSING;
                closeWaitTicks = 0;
                return Status.RUNNING;
            }
            return Status.RUNNING;
        }
        int sizeNow = stackSize(slot);

        if (awaitingShiftClick) {
            // 点击队列已执行完：再等几 tick 让服务端槽位同步回来，然后以重新读取的槽位为准。
            if (verifyWaitTicks < VERIFY_SETTLE_TICKS) {
                verifyWaitTicks++;
                return Status.RUNNING;
            }
            awaitingShiftClick = false;
            verifyWaitTicks = 0;
            if (sizeNow <= 0) {
                removedTotal += Math.max(0, lastStackSize);
                GtnhRtsMod.LOG.info("[ClearAsh] 灰烬槽已清空 @{} slot={} attempts={} removed={}",
                        targetPos, slotIndex, attempts, removedTotal);
                phase = Phase.CLOSING;
                closeWaitTicks = 0;
                return Status.RUNNING;
            }
            if (sizeNow < lastStackSize) {
                removedTotal += lastStackSize - sizeNow;
                noChangeAttempts = 0;
            } else {
                noChangeAttempts++;
            }
            lastStackSize = sizeNow;
            if (noChangeAttempts >= MAX_NO_CHANGE_ATTEMPTS) {
                failureReason = RtsI18n.zhEn(
                        "灰烬槽未能清空：连续 " + noChangeAttempts + " 次 shift-click 后槽内仍有 " + sizeNow
                                + " 个（数量没有变化），玩家背包可能已满 @",
                        "Ash slot not cleared: count unchanged after " + noChangeAttempts
                                + " shift-clicks (" + sizeNow + " left); player inventory may be full @") + targetPos;
                GtnhRtsMod.LOG.warn("[ClearAsh] {}", failureReason);
                phase = Phase.CLOSING;
                closeWaitTicks = 0;
                return Status.RUNNING;
            }
            if (attempts >= MAX_ATTEMPTS) {
                failureReason = RtsI18n.zhEn(
                        "灰烬槽未能清空：尝试 " + attempts + " 次 shift-click 后仍有 " + sizeNow + " 个 @",
                        "Ash slot not cleared after " + attempts + " shift-click attempts (" + sizeNow
                                + " left) @") + targetPos;
                GtnhRtsMod.LOG.warn("[ClearAsh] {}", failureReason);
                phase = Phase.CLOSING;
                closeWaitTicks = 0;
                return Status.RUNNING;
            }
        }

        if (sizeNow <= 0) {
            // 无灰可清：连续确认几 tick（防刚开窗槽位内容还没同步完）后直接关窗，按 DONE 结束。
            if (++emptyConfirmTicks < 3) return Status.RUNNING;
            GtnhRtsMod.LOG.info("[ClearAsh] 灰烬槽 @{} slot={} 已是空的，无需清理", targetPos, slotIndex);
            phase = Phase.CLOSING;
            closeWaitTicks = 0;
            return Status.RUNNING;
        }
        emptyConfirmTicks = 0;
        if (attempts >= MAX_ATTEMPTS) {
            failureReason = RtsI18n.zhEn(
                    "灰烬槽未能清空：已尝试 " + attempts + " 次 shift-click，槽内仍有 " + sizeNow + " 个 @",
                    "Ash slot not cleared: " + attempts + " shift-click attempts made, " + sizeNow + " left @")
                    + targetPos;
            GtnhRtsMod.LOG.warn("[ClearAsh] {}", failureReason);
            phase = Phase.CLOSING;
            closeWaitTicks = 0;
            return Status.RUNNING;
        }
        ItemStack stack = slot.getStack();
        if (!hasPlayerRoom(open, stack)) {
            failureReason = RtsI18n.zhEn(
                    "灰烬槽未能清空：玩家背包已满，无法收纳 " + sizeNow + " 个灰烬 @",
                    "Ash slot not cleared: player inventory is full; cannot hold " + sizeNow + " ash @")
                    + targetPos;
            GtnhRtsMod.LOG.warn("[ClearAsh] {}", failureReason);
            phase = Phase.CLOSING;
            closeWaitTicks = 0;
            return Status.RUNNING;
        }
        lastStackSize = sizeNow;
        if (attempts == 0) {
            GtnhRtsMod.LOG.info("[ClearAsh] 开始清灰 @{} slot={}（本轮 {} 个）", targetPos, slotIndex, sizeNow);
        }
        try {
            clicker.enqueueShiftClick(open, slot.slotNumber);
        } catch (Throwable t) {
            failureReason = RtsI18n.zhEn("清灰点击入队失败: ", "Failed to queue shift-click: ") + t;
            phase = Phase.CLOSING;
            closeWaitTicks = 0;
            return Status.RUNNING;
        }
        attempts++;
        awaitingShiftClick = true;
        verifyWaitTicks = 0;
        return Status.RUNNING;
    }

    /** 等点击队列与光标干净后安全关闭服务端容器。 */
    private Status tickClosing(Minecraft mc) {
        closeWaitTicks++;
        if (closeWaitTicks > CLOSE_WAIT_TICKS) {
            // 兜底：不再等光标整理，直接关窗，避免永久卡死。
            GtnhRtsMod.LOG.warn("[ClearAsh] 关窗等待 {} tick 超时，强制关窗 @{}", closeWaitTicks, targetPos);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
        }
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open != null) {
            if (!clicker.isIdle()) {
                clicker.tick(mc);
                return Status.RUNNING;
            }
            if (!clicker.ensureCursorEmpty(mc, open)) {
                clicker.tick(mc);
                return Status.RUNNING;
            }
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
    }

    /** 找到「不是玩家背包、不是装备槽、容器内索引 == slotIndex」的那个 Slot。 */
    private Slot findTargetSlot(Container open) {
        if (open == null || open.inventorySlots == null) return null;
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (ContainerSlotAdapter.isExcludedEquipmentSlot(s)) continue;
            if (s.getSlotIndex() == slotIndex) return s;
        }
        return null;
    }

    private static int stackSize(Slot slot) {
        if (slot == null) return 0;
        ItemStack st = slot.getStack();
        return st == null ? 0 : Math.max(0, st.stackSize);
    }

    private static int slotCount(Container open) {
        return open == null || open.inventorySlots == null ? 0 : open.inventorySlots.size();
    }

    /**
     * 玩家主背包里是否还有能接收这叠灰烬的位置（空槽，或同种物品且未满的可合并槽）。
     * 没有就说明 shift-click 一定搬不走，早点给出「背包已满」的明确失败原因。
     */
    private static boolean hasPlayerRoom(Container open, ItemStack sample) {
        if (open == null || open.inventorySlots == null || sample == null) return false;
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (ContainerSlotAdapter.isExcludedEquipmentSlot(s)) continue;
            ItemStack cur = s.getStack();
            if (cur == null || cur.stackSize <= 0) return true;
            if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)) {
                int cap = Math.min(s.getSlotStackLimit(), cur.getMaxStackSize());
                if (cur.stackSize < cap) return true;
            }
        }
        return false;
    }

    /** 从目标方块读取一个更好看的中文名（小型燃煤锅炉 / 高压燃煤锅炉），读不到就退回「燃煤锅炉」。 */
    private void refreshTargetName(Minecraft mc) {
        try {
            TileEntity te = mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (mte != null) {
                    String name = mte.getLocalName();
                    if (name != null && !name.isEmpty()) targetName = name;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public String diagnosticDetail() {
        return getStatusText() + " slot=" + slotIndex + " phase=" + phase + " attempts=" + attempts;
    }

    @Override
    public String getStatusText() {
        return RtsI18n.zhEn(
                "清灰 " + targetName + "@" + targetPos + "（已清 " + removedTotal + "）",
                "Clearing ash from " + targetName + "@" + targetPos + " (removed " + removedTotal + ")");
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        try {
            walkAction.cancel(mc);
        } catch (Throwable ignored) {
        }
        try {
            clicker.clear();
        } catch (Throwable ignored) {
        }
        try {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        } catch (Throwable ignored) {
        }
    }
}
