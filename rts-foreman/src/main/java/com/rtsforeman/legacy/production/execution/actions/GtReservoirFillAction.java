package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.world.StorageAccessConfig;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.utils.fluid.FluidInteractions;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.gui.ContainerSlotAdapter;
import com.rtsforeman.legacy.production.execution.gui.FluidGuiHelper;
import com.rtsforeman.legacy.production.execution.gui.GuiClickDriver;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainerCreative;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

/** 在蓄水仓自己的流体槽内逐桶灌水。满桶先回到背包，再开始下一桶。 */
public final class GtReservoirFillAction implements IExecutionStep {
    private enum Phase { OPEN, PREPARE, COMPACT, PICKED_UP, WAIT_FOR_WATER, STORE, CLEANUP }

    private final WorldStation station;
    private final ItemKey emptyBucket, filledBucket;
    private final int requested;
    private final WalkAndOpenAction opener;
    private final GuiClickDriver clicks = new GuiClickDriver();
    private Phase phase = Phase.OPEN;
    private Container window;
    private Slot source, destination;
    private int collected, waited;
    private int expectedStored;
    private boolean needsStorageSpace;

    public boolean needsStorageSpace() { return needsStorageSpace; }
    private String failure = "";

    public GtReservoirFillAction(WorldStation station, ItemKey emptyBucket, ItemKey filledBucket, int amount) {
        this.station = station;
        this.emptyBucket = emptyBucket;
        this.filledBucket = filledBucket;
        this.requested = amount;
        opener = new WalkAndOpenAction(station.pos, station.displayName);
    }

    private boolean isReservoirWindow(Container open) {
        if (!(open instanceof ModularContainer)) return false;
        ModularContainer mui = (ModularContainer) open;
        if (!(mui.getGuiData() instanceof PosGuiData)) return false;
        PosGuiData pos = (PosGuiData) mui.getGuiData();
        return pos.getX() == station.pos.x && pos.getY() == station.pos.y && pos.getZ() == station.pos.z
                && GtMachineInspector.isWaterReservoir(pos.getTileEntity());
    }

    @Override
    public Status tick(Minecraft mc) {
        if (station != null && !StorageAccessConfig.get().isPublicStationPermitted(station, null)) {
            failure = "工作站受保护，已停止交互 @" + station.pos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failure = "已离开蓄水仓所在的世界";
            return Status.FAILED;
        }
        if (HeadlessContainerHelper.isPlayerOwnedWindow(mc) || mc.currentScreen instanceof GuiInventory
                || mc.currentScreen instanceof GuiContainerCreative) return Status.RUNNING;

        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (phase == Phase.OPEN) {
            if (held != null) return Status.RUNNING;
            Status opened = opener.tick(mc);
            if (opened == Status.FAILED) failure = opener.getFailureReason();
            if (opened != Status.DONE) return opened;
            open = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (!isReservoirWindow(open)) {
                failure = "未打开指定坐标的 GT 蓄水仓";
                return Status.FAILED;
            }
            window = open;
            phase = Phase.PREPARE;
        }
        if (open != window) {
            clicks.clear();
            failure = "蓄水仓窗口已切换，正在核对背包中已取出的水";
            return Status.FAILED;
        }
        if (!clicks.isIdle()) {
            clicks.tick(mc);
            return Status.RUNNING;
        }

        switch (phase) {
            case PREPARE:
                if (held != null) return Status.RUNNING;
                if (collected >= requested) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.DONE;
                }
                FluidSlotSyncHandler tank = FluidGuiHelper.findOutputTankWith(open, "water");
                if (FluidGuiHelper.getFluidAmountInTank(tank, "water") < 1000) {
                    // 空仓每 100 个服务端 tick 尝试补水，也给首次窗口同步留时间。
                    if (++waited <= 110) return Status.RUNNING;
                    return abort("蓄水仓的可取水槽不足一桶水");
                }
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, null);
                source = null;
                destination = null;
                for (Slot slot : slots.playerSlots) {
                    ItemStack stack = slot.getStack();
                    if (stack == null) {
                        if (slot.getSlotIndex() >= 9 && destination == null) destination = slot;
                    } else if (ItemKeyAdapter.stackMatches(stack, emptyBucket)
                            && canProduceRequestedBucket(stack, tank.getValue())
                            && (source == null || stack.stackSize == 1)) {
                        source = slot;
                        if (stack.stackSize == 1) break;
                    }
                }
                if (source == null) return abort("背包里没有可在蓄水仓灌水的空桶");
                if (source.getStack().stackSize == 1) {
                    destination = source;
                } else {
                    // 拆出一只到主背包空格。这样灌完的桶会回到光标，避免 MUI 把它塞进快捷栏或丢到地上。
                    if (destination == null) {
                        // 旧订单可能已留下许多散放的水单元。合并一整格就能借出拆分位。
                        if (beginCompaction(slots)) return Status.RUNNING;
                        needsStorageSpace = true;
                        return abort("主背包没有空格拆分取水容器");
                    }
                    clicks.enqueueMoveExact(open, source, destination, 1);
                }
                clicks.enqueueLeftClick(open, destination.slotNumber);
                phase = Phase.PICKED_UP;
                waited = 0;
                return Status.RUNNING;
            case COMPACT:
                if (held == null && !source.getHasStack() && isFilled(destination.getStack())
                        && destination.getStack().stackSize >= expectedStored) {
                    source = destination = null;
                    phase = Phase.PREPARE;
                    waited = 0;
                    return Status.RUNNING;
                }
                if (++waited < 30) return Status.RUNNING;
                needsStorageSpace = true;
                return abort("整理水单元后没有腾出空格");
            case PICKED_UP:
                if (held == null || held.stackSize != 1 || !ItemKeyAdapter.stackMatches(held, emptyBucket)
                        || !ItemKeyAdapter.isEmptyFluidContainer(held)) {
                    if (++waited < 30) return Status.RUNNING;
                    return abort("蓄水仓未收到选定的一只空桶");
                }
                FluidSlotSyncHandler water = FluidGuiHelper.findOutputTankWith(open, "water");
                if (!FluidGuiHelper.clickFluidSlot(water, false)) return abort("蓄水仓取水槽不可用");
                phase = Phase.WAIT_FOR_WATER;
                waited = 0;
                return Status.RUNNING;
            case WAIT_FOR_WATER:
                if (!isFilled(held)) {
                    if (++waited < 60) return Status.RUNNING;
                    return abort("已向蓄水仓取水，未收到服务端返回的满桶");
                }
                // 装水后用服务端返回的真实物品匹配。优先叠进已有水单元，留出拆分用的临时空格。
                Slot merge = findWaterStack(ContainerSlotAdapter.inspect(window, station, null), held, null);
                if (merge != null) destination = merge;
                else if (destination.getHasStack()) return abort("预留的满桶背包格已被占用");
                expectedStored = (destination.getHasStack() ? destination.getStack().stackSize : 0) + held.stackSize;
                clicks.enqueueLeftClick(open, destination.slotNumber);
                phase = Phase.STORE;
                waited = 0;
                return Status.RUNNING;
            case STORE:
                if (held != null || !isFilled(destination.getStack()) || destination.getStack().stackSize < expectedStored) {
                    if (++waited < 40) return Status.RUNNING;
                    return abort("未确认水桶已收入背包");
                }
                collected++;
                source = destination = null;
                phase = Phase.PREPARE;
                waited = 0;
                return Status.RUNNING;
            case CLEANUP:
                if (held != null) {
                    returnHeldBucket(mc);
                    return Status.RUNNING;
                }
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                return Status.FAILED;
            default:
                return Status.RUNNING;
        }
    }

    private boolean beginCompaction(ContainerSlotAdapter slots) {
        for (Slot from : slots.playerSlots) {
            int index = from.getSlotIndex();
            ItemStack stack = from.getStack();
            if (index < 9 || index >= 36 || !isFilled(stack) || !stack.isStackable()) continue;
            Slot to = findWaterStack(slots, stack, from);
            if (to == null) continue;
            source = from;
            destination = to;
            expectedStored = to.getStack().stackSize + stack.stackSize;
            clicks.enqueueMoveExact(window, from, to, stack.stackSize);
            phase = Phase.COMPACT;
            waited = 0;
            return true;
        }
        return false;
    }

    private static Slot findWaterStack(ContainerSlotAdapter slots, ItemStack full, Slot exclude) {
        if (!full.isStackable()) return null;
        for (Slot slot : slots.playerSlots) {
            int index = slot.getSlotIndex();
            if (slot == exclude || index < 9 || index >= 36 || !slot.isItemValid(full)) continue;
            if (WaterFillAction.canMergeFilled(slot.getStack(), full, slot.getSlotStackLimit())) return slot;
        }
        return null;
    }

    private boolean canProduceRequestedBucket(ItemStack stack, FluidStack water) {
        if (!ItemKeyAdapter.isEmptyFluidContainer(stack)) return false;
        ItemStack single = stack.copy();
        single.stackSize = 1;
        return isFilled(FluidInteractions.getFullFluidContainer(single, new FluidStack(water.getFluid(), 1000)));
    }

    private boolean isFilled(ItemStack stack) {
        if (!ItemKeyAdapter.stackMatches(stack, filledBucket)) return false;
        FluidStack fluid = ItemKeyAdapter.getContainedFluid(stack);
        return fluid != null && fluid.amount >= 1000 && "water".equals(fluid.getFluid().getName());
    }

    private Status abort(String message) {
        failure = message;
        phase = Phase.CLEANUP;
        return Status.RUNNING;
    }

    private void returnHeldBucket(Minecraft mc) {
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (!ItemKeyAdapter.stackMatches(held, emptyBucket) && !isFilled(held)) return;
        ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(window, station, null);
        for (Slot slot : slots.playerSlots) {
            if (slot != source && slot != destination && slot.getSlotIndex() < 9) continue;
            ItemStack existing = slot.getStack();
            if (!slot.isItemValid(held)) continue;
            if (existing != null && (!existing.isItemEqual(held) || !ItemStack.areItemStackTagsEqual(existing, held)
                    || existing.stackSize + held.stackSize > Math.min(slot.getSlotStackLimit(), held.getMaxStackSize()))) continue;
            clicks.enqueueLeftClick(window, slot.slotNumber);
            clicks.tick(mc);
            return;
        }
    }

    @Override
    public void cancel(Minecraft mc) {
        clicks.clear();
        NavigationEngine.get().cancel();
        if (phase == Phase.OPEN) HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        if (mc == null || mc.thePlayer == null || window == null || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || HeadlessContainerHelper.getOpenServerContainer(mc) != window) return;
        if (mc.thePlayer.inventory.getItemStack() != null) returnHeldBucket(mc);
        if (mc.thePlayer.inventory.getItemStack() == null) HeadlessContainerHelper.closeServerContainerSafely(mc);
    }

    @Override public String getStatusText() { return failure.isEmpty() ? "蓄水仓取水 " + collected + "/" + requested : failure; }
    @Override public String getFailureReason() { return failure; }
}
