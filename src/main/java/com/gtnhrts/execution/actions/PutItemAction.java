package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.FluidGuiHelper;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * 100% 合法生存模式的容器投料步骤：走向任意漏斗、锅炉、发电机、熔炉或箱子，
 * 打开其真实 GUI 窗口，并将精确数量的物品从玩家背包点击放入合法目标槽位。
 */
public final class PutItemAction implements IExecutionStep {
    private enum Phase {
        WALK_AND_OPEN,
        INSERTING,
        CLOSING
    }

    private final BlockPos3 targetPos;
    private final ItemKey itemKey;
    private int remainingCount;
    private final WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private Phase phase = Phase.WALK_AND_OPEN;
    private int syncTicks;
    private int movedTotal;
    private int attempts;
    private com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler pendingFluidTank;
    private int pendingFluidReturnSlot = -1;
    private boolean pendingFluidBatch;
    private int pendingFluidStep;
    private String failureReason = "";

    public PutItemAction(BlockPos3 targetPos, ItemKey itemKey, int count) {
        this.targetPos = targetPos;
        this.itemKey = itemKey;
        this.remainingCount = Math.max(1, count);
        this.walkAction = new WalkAndOpenAction(targetPos, "Container@" + targetPos);
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        switch (phase) {
            case WALK_AND_OPEN: {
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    phase = Phase.INSERTING;
                }
                return Status.RUNNING;
            }

            case INSERTING: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    return movedTotal > 0 ? Status.DONE : Status.FAILED;
                }
                // Bug #111：按 tick 节拍推进的 ModularUI 流体槽倾倒状态机（拿起单元 -> 等待光标同步 -> 点击流体槽 -> 放回空容器）
                if (pendingFluidTank != null) {
                    if (!clicker.isIdle()) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (pendingFluidStep == 0) {
                        if (mc.thePlayer.inventory.getItemStack() == null && attempts < 10) {
                            attempts++;
                            return Status.RUNNING;
                        }
                        if (mc.thePlayer.inventory.getItemStack() != null) {
                            FluidGuiHelper.clickFluidSlot(pendingFluidTank, pendingFluidBatch);
                        }
                        pendingFluidStep = 1;
                        return Status.RUNNING;
                    }
                    if (pendingFluidStep == 1) {
                        // 等待 2 tick 让服务端完成流体同步，随后将剩余或已排空的流体容器放回玩家背包
                        pendingFluidStep = 2;
                        return Status.RUNNING;
                    }
                    if (mc.thePlayer.inventory.getItemStack() != null && pendingFluidReturnSlot >= 0) {
                        clicker.enqueueLeftClick(open, pendingFluidReturnSlot);
                    }
                    pendingFluidTank = null;
                    pendingFluidReturnSlot = -1;
                    pendingFluidStep = 0;
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (remainingCount <= 0 || attempts >= 32) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                List<Slot> playerSlots = new ArrayList<>();
                List<Slot> destSlots = new ArrayList<>();
                for (Object obj : open.inventorySlots) {
                    if (!(obj instanceof Slot)) continue;
                    Slot s = (Slot) obj;
                    if (ContainerSlotAdapter.isExcludedEquipmentSlot(s)) continue;
                    if (ContainerSlotAdapter.isPlayerInventorySlot(s)) {
                        playerSlots.add(s);
                    } else {
                        destSlots.add(s);
                    }
                }
                if (syncTicks < 4 && playerSlots.stream().noneMatch(Slot::getHasStack)) {
                    syncTicks++;
                    return Status.RUNNING;
                }
                Slot src = null;
                for (Slot ps : playerSlots) {
                    if (ps.getHasStack() && ItemKeyAdapter.stackMatches(ps.getStack(), itemKey)) {
                        src = ps;
                        break;
                    }
                }
                if (src == null) {
                    if (movedTotal > 0) {
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    failureReason = "Missing item in inventory to insert: " + itemKey.displayName;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                ItemStack sample = src.getStack();
                TileEntity targetTe = mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z);
                // 干烧防爆硬性守卫（#62）：严禁向水量 < 500L 的格雷科技锅炉投入固体燃料！
                if (ItemKeyAdapter.getContainedFluid(sample) == null && isDryGtBoiler(open, targetTe)) {
                    if (syncTicks < 4) {
                        syncTicks++;
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.zhEn(
                            "安全拦截：拒绝向缺水锅炉@" + targetPos + " (water<500L) 添加燃料，防止干烧注水爆炸！",
                            "Safety block: refused to fuel dry boiler @" + targetPos + " (water<500L) to prevent steam explosion!");
                    GtnhRtsMod.LOG.warn("[PutItem] {}", failureReason);
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                Slot dst = pickBestDestSlot(destSlots, sample, targetTe);
                if (dst == null) {
                    // Bug #111：GT5u ModularUI 的发电机 / 储罐 / 流体仓暴露的是 FluidSlotSyncHandler 而非普通物品 Slot！
                    // 若玩家手持流体容器（GT 单元 / 通用流体单元 UFC / 桶），直接倾倒进流体同步槽！
                    net.minecraftforge.fluids.FluidStack contained = ItemKeyAdapter.getContainedFluid(sample);
                    if (contained != null && contained.getFluid() != null) {
                        com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler tank =
                                FluidGuiHelper.findInputTankFor(open, contained.getFluid().getName());
                        if (tank == null) {
                            List<com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler> all = FluidGuiHelper.findFluidHandlers(open);
                            if (all != null && !all.isEmpty()) tank = all.get(0);
                        }
                        if (tank != null) {
                            boolean batchAll = sample.stackSize <= remainingCount;
                            int pourCount = batchAll ? sample.stackSize : 1;
                            GtnhRtsMod.LOG.info("[PutItem] Pouring {}x {} (batch={}) into ModularUI fluid slot of container@{}",
                                    pourCount, itemKey.displayName, batchAll, targetPos);
                            clicker.enqueueLeftClick(open, src.slotNumber);
                            pendingFluidTank = tank;
                            pendingFluidReturnSlot = src.slotNumber;
                            pendingFluidBatch = batchAll;
                            pendingFluidStep = 0;
                            remainingCount -= pourCount;
                            movedTotal += pourCount;
                            attempts++;
                            return Status.RUNNING;
                        }
                    }
                    if (movedTotal == 0) {
                        failureReason = "No valid destination slot in container@" + targetPos + " for " + itemKey.displayName;
                    }
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                int space = dst.getHasStack()
                        ? Math.max(0, dst.getStack().getMaxStackSize() - dst.getStack().stackSize)
                        : sample.getMaxStackSize();
                int move = Math.min(remainingCount, Math.min(sample.stackSize, Math.max(1, space)));
                GtnhRtsMod.LOG.info("[PutItem] Moving {}x {} into container@{} (slot {} -> {})",
                        move, itemKey.displayName, targetPos, src.slotNumber, dst.slotNumber);
                clicker.enqueueMoveExact(open, src, dst, move);
                remainingCount -= move;
                movedTotal += move;
                attempts++;
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    WorldStation ws = StationRegistry.get().getStationAt(targetPos);
                    if (ws != null && ws.type == com.gtnhrts.world.StationType.STORAGE) {
                        StationRegistry.get().recordOpenStorageContainer(targetPos, open);
                    }
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private static boolean isDryGtBoiler(Container open, TileEntity clientTe) {
        try {
            if (!(clientTe instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) {
                return false;
            }
            Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) clientTe).getMetaTileEntity();
            if (mte == null || !mte.getClass().getSimpleName().startsWith("MTEBoiler")) {
                return false;
            }
            List<com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler> handlers = FluidGuiHelper.findFluidHandlers(open);
            if (handlers != null && !handlers.isEmpty()) {
                int syncedWater = 0;
                for (com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler h : handlers) {
                    net.minecraftforge.fluids.FluidStack cur = h.getValue();
                    if (cur != null && cur.getFluid() != null && cur.amount > 0) {
                        String fn = cur.getFluid().getName();
                        if (fn != null && fn.toLowerCase().contains("water")) {
                            syncedWater += cur.amount;
                        }
                    }
                }
                return syncedWater < 500;
            }
            int water = com.gtnhrts.world.GtMachineInspector.readBoilerWaterAmount(mte);
            return water < 500;
        } catch (Throwable ignored) {}
        return false;
    }

    private static Slot pickBestDestSlot(List<Slot> destSlots, ItemStack sample, TileEntity te) {
        // 对于格雷科技锅炉，优先投入 2 号燃料槽！
        boolean isGtBoiler = false;
        if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
            Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
            if (mte != null && mte.getClass().getName().contains("Boiler")) {
                isGtBoiler = true;
            }
        }
        if (isGtBoiler) {
            // 流体容器（水桶 / 装水陶桶 / 水单元）放入 0 号加水槽；燃料则放入 2 号槽！
            boolean isFluidContainer = ItemKeyAdapter.getContainedFluid(sample) != null;
            int preferredSlot = isFluidContainer ? 0 : 2;
            for (Slot s : destSlots) {
                if (s.getSlotIndex() == preferredSlot && canInsertInto(s, sample)) {
                    return s;
                }
            }
        }
        Slot empty = null;
        for (Slot s : destSlots) {
            if (!canInsertInto(s, sample)) continue;
            if (s.getHasStack()) {
                return s; // 优先与目标容器中已有的同种物品合并堆叠
            }
            if (empty == null) empty = s;
        }
        return empty;
    }

    private static boolean canInsertInto(Slot s, ItemStack sample) {
        if (!s.isItemValid(sample)) return false;
        if (!s.getHasStack()) return true;
        ItemStack cur = s.getStack();
        return cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)
                && cur.stackSize < cur.getMaxStackSize();
    }

    @Override
    public String getStatusText() {
        return RtsI18n.zhEn(
                "装填 " + itemKey.displayName + " -> @" + targetPos + " (已放入 " + movedTotal + ")",
                "Loading " + itemKey.displayName + " -> @" + targetPos + " (inserted " + movedTotal + ")");
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        walkAction.cancel(mc);
        clicker.clear();
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
