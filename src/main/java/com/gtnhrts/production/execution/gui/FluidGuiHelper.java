package com.gtnhrts.production.execution.gui;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.FluidDelivery;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.MultiblockBatch;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TankContainerFill;
import com.gtnhrts.production.execution.TankContainerFill.PourThenDrain;
import com.gtnhrts.production.recipe.ItemKey;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.utils.MouseData;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.value.sync.SyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import cpw.mods.fml.relauncher.Side;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 面向 ModularUI 2 容器（GT5u 单方块机器、流体输入仓、流体输出仓与储罐）的合法客户端流体槽检查器与点击驱动器。
 *
 * <p>严格遵循原版交互：将流体容器（通用流体单元 UFC / GT 单元 / 桶）拿到玩家鼠标光标上，
 * 再通过标准 {@link FluidSlotSyncHandler#SYNC_CLICK} GUI 数据包点击 {@link FluidSlotSyncHandler} 完成流体倾倒与抽取。
 */
public final class FluidGuiHelper {
    private static Field psmSyncHandlersField;

    private FluidGuiHelper() {}

    public static boolean tankFull(FluidSlotSyncHandler slot) {
        var tank = slot == null ? null : slot.getFluidTank();
        return tank != null && tank.getCapacity() > 0 && tank.getFluidAmount() >= tank.getCapacity();
    }

    @SuppressWarnings("unchecked")
    public static List<FluidSlotSyncHandler> findFluidHandlers(Container open) {
        if (open == null) return Collections.emptyList();
        try {
            if (!(open instanceof ModularContainer)) return Collections.emptyList();
            ModularContainer mc = (ModularContainer) open;
            if (mc.getSyncManager() == null) return Collections.emptyList();
            PanelSyncManager psm = mc.getSyncManager().getMainPSM();
            if (psm == null) return Collections.emptyList();

            if (psmSyncHandlersField == null) {
                psmSyncHandlersField = PanelSyncManager.class.getDeclaredField("syncHandlers");
                psmSyncHandlersField.setAccessible(true);
            }
            Map<String, SyncHandler<?>> map = (Map<String, SyncHandler<?>>) psmSyncHandlersField.get(psm);
            if (map == null || map.isEmpty()) return Collections.emptyList();

            List<FluidSlotSyncHandler> out = new ArrayList<>();
            for (SyncHandler<?> sh : map.values()) {
                if (sh instanceof FluidSlotSyncHandler) {
                    FluidSlotSyncHandler fsh = (FluidSlotSyncHandler) sh;
                    if (!fsh.isPhantom()) {
                        out.add(fsh);
                    }
                }
            }
            return out;
        } catch (Throwable e) {
            GtnhRtsMod.LOG.debug("[FluidGuiHelper] Failed to inspect MUI2 fluid handlers: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 查找适合注入 {@code fluidName} 的输入流体槽（优先匹配已装有同种流体的槽位，其次选择空槽位）。
     */
    public static FluidSlotSyncHandler findInputTankFor(Container open, String fluidName) {
        List<FluidSlotSyncHandler> handlers = findFluidHandlers(open);
        FluidSlotSyncHandler empty = null;
        for (FluidSlotSyncHandler h : handlers) {
            if (!h.canFillSlot()) continue;
            FluidStack cur = h.getValue();
            if (cur == null || cur.amount <= 0) {
                if (empty == null) empty = h;
            } else if (cur.getFluid() != null && cur.getFluid().getName().equalsIgnoreCase(fluidName)) {
                return h;
            }
        }
        return empty;
    }

    /**
     * 查找单方块机器上当前装有流体的专用纯输出流体槽（{@code !canFillSlot() && canDrainSlot()}）。
     * 绝不匹配输入流体槽，确保单方块加工期间绝不会误把刚倒进去的输入原料自己抽出来！
     */
    public static FluidSlotSyncHandler findSingleblockOutputTankWith(Container open, String fluidName) {
        for (FluidSlotSyncHandler h : findFluidHandlers(open)) {
            if (h.canFillSlot() || !h.canDrainSlot()) continue;
            FluidStack cur = h.getValue();
            if (cur == null || cur.getFluid() == null || cur.amount <= 0) continue;
            if (fluidName != null && !cur.getFluid().getName().equalsIgnoreCase(fluidName)) continue;
            return h;
        }
        return null;
    }

    /**
     * 查找当前装有流体的输出流体槽（若 {@code fluidName != null} 则精确匹配流体名，否则匹配任意非空输出槽）。
     * 优先选择纯输出槽（{@code !canFillSlot()}），其次再匹配双向槽（例如多方块输出仓 MTEHatchOutput 上的槽位）。
     */
    public static FluidSlotSyncHandler findOutputTankWith(Container open, String fluidName) {
        List<FluidSlotSyncHandler> handlers = findFluidHandlers(open);
        FluidSlotSyncHandler fallback = null;
        for (FluidSlotSyncHandler h : handlers) {
            if (!h.canDrainSlot()) continue;
            FluidStack cur = h.getValue();
            if (cur == null || cur.getFluid() == null || cur.amount <= 0) continue;
            if (fluidName != null && !cur.getFluid().getName().equalsIgnoreCase(fluidName)) continue;
            if (!h.canFillSlot()) {
                return h; // 单方块机器上的专用输出流体槽
            }
            if (fallback == null) fallback = h;
        }
        return fallback;
    }

    /**
     * 查找当前打开容器中任意非空的可抽取流体槽（用于工序结束后回收单方块机器内的残留流体）。
     */
    public static FluidSlotSyncHandler findAnyNonEmptyDrainableTank(Container open) {
        for (FluidSlotSyncHandler h : findFluidHandlers(open)) {
            if (!h.canDrainSlot()) continue;
            FluidStack cur = h.getValue();
            if (cur != null && cur.getFluid() != null && cur.amount > 0) {
                return h;
            }
        }
        return null;
    }

    /**
     * 查找单方块机器容器中非空的输入流体槽（{@code canFillSlot() && canDrainSlot()}）。
     */
    public static FluidSlotSyncHandler findAnyNonEmptyInputTank(Container open) {
        for (FluidSlotSyncHandler h : findFluidHandlers(open)) {
            if (!h.canFillSlot() || !h.canDrainSlot()) continue;
            FluidStack cur = h.getValue();
            if (cur != null && cur.getFluid() != null && cur.amount > 0) {
                return h;
            }
        }
        return null;
    }

    /**
     * 查找当前打开容器中所有非空的输入流体槽列表（兼容双输入槽或管道常备流体筛选，FIX-059）。
     */
    public static List<FluidSlotSyncHandler> findAllNonEmptyInputTanks(Container open) {
        List<FluidSlotSyncHandler> out = new ArrayList<>();
        for (FluidSlotSyncHandler h : findFluidHandlers(open)) {
            if (!h.canFillSlot() || !h.canDrainSlot()) continue;
            FluidStack cur = h.getValue();
            if (cur != null && cur.getFluid() != null && cur.amount > 0) {
                out.add(h);
            }
        }
        return out;
    }

    /**
     * 判断 {@code containerStack} 是否为确实能够盛装 {@code targetFluid} 的空流体容器。
     * 固定单元和桶的容量由 Forge 按空容器与流体的具体配对决定。
     */
    public static boolean canContainerAcceptFluid(ItemStack containerStack, FluidStack targetFluid) {
        return simulatedFillMb(containerStack, targetFluid) > 0;
    }

    /** 一只空容器此刻实际能取多少。普通单元的定量由流体决定，不能一律按 1000 mB 取整。 */
    public static int simulatedFillMb(ItemStack containerStack, FluidStack targetFluid) {
        if (containerStack == null || containerStack.getItem() == null || containerStack.stackSize <= 0) return 0;
        if (targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return 0;
        if (!ItemKeyAdapter.isEmptyFluidContainer(containerStack)) return 0;

        ItemStack single = containerStack.copy();
        single.stackSize = 1;
        FluidStack probe = targetFluid.copy();
        probe.amount = Math.min(targetFluid.amount, FluidContainerRegistry.BUCKET_VOLUME);
        try {
            if (single.getItem() instanceof IFluidContainerItem container) {
                int accepted = container.fill(single, probe, false);
                return accepted > 0 && accepted <= probe.amount ? accepted : 0;
            }
            ItemStack filled = simulateFixedFill(single, probe);
            FluidStack actual = filled == null ? null : ItemKeyAdapter.getContainedFluid(filled);
            return actual == null ? 0 : actual.amount;
        } catch (RuntimeException | LinkageError ignored) {
            return 0;
        }
    }

    private static ItemStack simulateFixedFill(ItemStack single, FluidStack available) {
        // 同一个 IC2 空单元能装 1000 mB 氧，也能装 144 mB 熔融聚乙烯。普通桶不足一桶时 Forge 仍会拒绝。
        try {
            ItemStack filled = FluidContainerRegistry.fillFluidContainer(available, single);
            FluidStack actual = ItemKeyAdapter.getContainedFluid(filled);
            return actual != null && actual.isFluidEqual(available) && actual.amount > 0
                    && actual.amount <= available.amount ? filled : null;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /** 统计当前打开容器中玩家主背包区域的空槽位数量。 */
    public static int countFreePlayerSlots(ContainerSlotAdapter slots) {
        int free = 0;
        for (Slot s : slots.playerSlots) {
            if (!s.getHasStack()) free++;
        }
        return free;
    }

    /**
     * 可无头测试的纯 Java 抽液空间校验策略：确保在 {@code freePlayerSlots == 0} 时，
     * ModularUI 2 绝不会因装满后的流体单元无法合并入包而直接将其丢弃在地上。
     */
    public static final class DrainRoomPolicy {
        private DrainRoomPolicy() {}

        public static int computeExpectedDrainAmount(int tankFluidAmount, int emptyContainerCapacity) {
            if (tankFluidAmount <= 0 || emptyContainerCapacity <= 0) return 0;
            return Math.min(tankFluidAmount, emptyContainerCapacity);
        }

        public static boolean canMergeWithExistingFilledSlot(boolean sameContainerItem,
                                                             int existingStackSize,
                                                             int existingMaxStackSize,
                                                             String existingFluidName,
                                                             int existingFluidAmount,
                                                             String targetFluidName,
                                                             int tankFluidAmount,
                                                             int emptyContainerCapacity) {
            if (!sameContainerItem) return false;
            if (existingStackSize <= 0 || existingStackSize >= existingMaxStackSize) return false;
            if (existingFluidName == null || targetFluidName == null
                    || !existingFluidName.equalsIgnoreCase(targetFluidName)) {
                return false;
            }
            int expectedAmount = computeExpectedDrainAmount(tankFluidAmount, emptyContainerCapacity);
            return expectedAmount > 0 && existingFluidAmount == expectedAmount;
        }

        public static boolean hasRoomForDrainResult(int emptyCellStackSize,
                                                    int freePlayerSlots,
                                                    boolean hasMergeableFilledStack) {
            if (emptyCellStackSize <= 0) return false;
            if (emptyCellStackSize == 1) return true;
            return freePlayerSlots > 0 || hasMergeableFilledStack;
        }
    }

    /** 单个容器实际装入的量和背包能接收的同款成品数量。 */
    public record DrainFit(Slot source, ItemStack filled, int unitMb, int room) {
        static final DrainFit NONE = new DrainFit(null, null, 0, 0);
    }

    /** 单件可放回原格，拆叠时仍需独立落点。 */
    public static boolean canReturnRefill(ContainerSlotAdapter slots, Slot source, ItemStack result) {
        if (source != null && source.getHasStack() && source.getStack().stackSize == 1
                && source.getSlotIndex() >= 0 && source.getSlotIndex() < 36 && source.isItemValid(result)) return true;
        for (var slot : slots.playerSlots) {
            if (slot.getSlotIndex() < 9 || !slot.isItemValid(result)) continue;
            if (filledRoom(slot.getStack(), result, slot.getSlotStackLimit()) > 0) return true;
        }
        return false;
    }

    private static boolean permitsTopUp(FluidSlotSyncHandler tank) {
        return tank != null && tank.canDrainSlot() && (!tank.canFillSlot()
                || (tank.getFluidTank() != null && tank.getFluidTank().getCapacity() > 0
                && tank.getFluidTank().getFluidAmount() >= tank.getFluidTank().getCapacity()));
    }

    /** MUI 双向槽未满时，手持有液体的容器会向机器投料。发包前再读一次真实槽位。 */
    public static boolean canDrainInto(FluidSlotSyncHandler tank, ItemStack cursor) {
        if (tank == null || !tank.canDrainSlot() || tank.getValue() == null) return false;
        FluidStack held = ItemKeyAdapter.getContainedFluid(cursor);
        return held == null ? ItemKeyAdapter.isEmptyFluidContainer(cursor)
                : permitsTopUp(tank) && held.isFluidEqual(tank.getValue())
                && held.amount < ItemKeyAdapter.getContainerCapacity(cursor);
    }

    /** 预演双向槽先存后抽。canDrainInto 始终只代表单击抽液。 */
    public static PourThenDrain refillPlan(FluidSlotSyncHandler tank, ItemStack stack, int quota) {
        if (tank == null || !tank.canFillSlot() || !tank.canDrainSlot() || tank.isPhantom()
                || tank.getFluidTank() == null || tank.getValue() == null
                || tank.getFluidTank().getFluidAmount() != tank.getValue().amount
                || !tank.getFilter().test(tank.getValue())) return null;
        var plan = PourThenDrain.simulate(stack, tank.getValue(), tank.getValue().amount,
                tank.getFluidTank().getCapacity(), quota);
        if (plan == null) return null;
        // MUI2 先扣光标，随后调用 fill 并忽略返回值。目标槽也必须能完整接收这一拍。
        var offer = tank.getValue().copy();
        offer.amount = plan.poured();
        try {
            return tank.getFluidTank().fill(offer, false) == plan.poured() ? plan : null;
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    public static boolean canPourFrom(FluidSlotSyncHandler tank, ItemStack cursor, String name) {
        FluidStack held = ItemKeyAdapter.getContainedFluid(cursor);
        return tank != null && tank.canFillSlot() && tank.getFluidTank() != null && held != null
                && held.getFluid() != null && held.getFluid().getName().equalsIgnoreCase(name)
                && (tank.getValue() == null || tank.getValue().amount <= 0 || tank.getValue().isFluidEqual(held))
                && tank.getFluidTank().getFluidAmount() < tank.getFluidTank().getCapacity();
    }

    public static DrainFit drainFit(ContainerSlotAdapter slots, Slot source, FluidStack fluid) {
        return drainFit(slots, source, fluid, false);
    }

    public static DrainFit drainFit(ContainerSlotAdapter slots, Slot source, FluidStack fluid, boolean topUp) {
        if (slots == null || source == null || fluid == null || fluid.getFluid() == null || fluid.amount <= 0) {
            return DrainFit.NONE;
        }
        ItemStack empty = source.getStack();
        var result = simulatedDrain(empty, fluid, topUp);
        if (result == null) return DrainFit.NONE;
        ItemStack filled = result.filled();
        int unitMb = result.unitMb();

        // 只有一个空容器时，成品可以放回原格。拿起整组时给剩下的空容器留住这一格。
        int room = empty.stackSize == 1 ? 1 : 0;
        for (Slot slot : slots.playerSlots) {
            if (room >= empty.stackSize) break;
            if (slot == source || !slot.isItemValid(filled)) continue;
            room += filledRoom(slot.getStack(), filled, slot.getSlotStackLimit());
        }
        return new DrainFit(source, filled, unitMb, Math.min(room, empty.stackSize));
    }

    public record DrainResult(ItemStack filled, int unitMb) {}

    public static DrainResult simulatedDrain(ItemStack empty, FluidStack fluid, boolean topUp) {
        if (empty == null || empty.stackSize <= 0) return null;
        if (!ItemKeyAdapter.isEmptyFluidContainer(empty)) {
            FluidStack held = ItemKeyAdapter.getContainedFluid(empty);
            if (!topUp || empty.stackSize != 1 || held == null || !held.isFluidEqual(fluid)
                    || held.amount >= ItemKeyAdapter.getContainerCapacity(empty)) return null;
        }

        // 用副本模拟实际装罐。通用单元能装余下的 200 mB，普通单元则按注册表的定量装。
        ItemStack filled = empty.copy();
        filled.stackSize = 1;
        int unitMb;
        try {
            if (filled.getItem() instanceof IFluidContainerItem container) {
                unitMb = container.fill(filled, fluid.copy(), true);
            } else {
                filled = simulateFixedFill(filled, fluid.copy());
                if (filled == null) return null;
                unitMb = ItemKeyAdapter.getContainedFluid(filled).amount;
            }
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        if (unitMb <= 0 || unitMb > fluid.amount) return null;

        return new DrainResult(filled, unitMb);
    }

    static int filledRoom(ItemStack existing, ItemStack filled, int slotLimit) {
        int limit = Math.min(slotLimit, filled.getMaxStackSize());
        if (existing == null) return Math.max(0, limit);
        if (!filled.isStackable() || !existing.isItemEqual(filled)
                || !ItemStack.areItemStackTagsEqual(existing, filled)) return 0;
        return Math.max(0, limit - existing.stackSize);
    }

    public static boolean hasInventoryRoomForDrainResult(ContainerSlotAdapter slots, Slot source, FluidStack fluid) {
        return drainFit(slots, source, fluid).room() > 0;
    }

    public static int getFluidAmountInTank(FluidSlotSyncHandler sh, String fluidName) {
        if (sh == null) return 0;
        FluidStack cur = sh.getValue();
        if (cur == null || cur.getFluid() == null || cur.amount <= 0) return 0;
        if (fluidName == null || cur.getFluid().getName().equalsIgnoreCase(fluidName)) {
            return cur.amount;
        }
        return 0;
    }

    /**
     * 当玩家在 GUI 鼠标光标上拿着流体容器时，向 MUI2 的 {@link FluidSlotSyncHandler} 发送标准客户端->服务端点击包。
     *
     * @param batchFullStack {@code true} = 左键点击（mouseButton 0：一次性传输光标上的整叠容器）；
     *                       {@code false} = 右键点击（mouseButton 1：精确传输 1 个容器）。
     */
    public static boolean clickFluidSlot(FluidSlotSyncHandler sh, boolean batchFullStack) {
        if (sh == null) return false;
        try {
            int mouseButton = batchFullStack ? 0 : 1;
            MouseData md = new MouseData(Side.CLIENT, mouseButton, false, false, false);
            sh.syncToServer(FluidSlotSyncHandler.SYNC_CLICK, md::writeToPacket);
            return true;
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("[FluidGuiHelper] Fluid slot send status unknown", e);
            throw new ClickReceipts.Hold("流体点击发送状态不明，请核对容器和机器液位");
        }
    }

    /**
     * 统计玩家主背包内所有流体容器中携带的 {@code fluidName} 总毫桶数（mB）。
     */
    public static int countFluidInPlayerInventory(Minecraft mc, String fluidName) {
        if (mc == null || mc.thePlayer == null || fluidName == null) return 0;
        int sum = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st == null || st.stackSize <= 0) continue;
            if (!ItemKeyAdapter.canSupplyMachineFluid(st)) continue;
            FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                sum = (int) Math.min(Integer.MAX_VALUE, sum + (long) fs.amount * st.stackSize);
            }
        }
        return sum;
    }

    /**
     * 统计玩家主背包中的空通用流体容器数量（如 IC2 通用流体单元 UFC），严格排除 GT 大型金属流体单元、容量烧瓶、星系专用罐及普通定容空单元（FIX-049 / FIX-052）。
     */
    public static int countEmptyFluidContainersInInventory(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return 0;
        int sum = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st != null && st.stackSize > 0
                    && !ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                    && FluidCarrierChoice.enabled(st)
                    && ItemKeyAdapter.isEmptyFluidContainer(st)
                    && ItemKeyAdapter.isPartialFluidContainer(st)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    /**
     * 统计玩家主背包中所有可盛装整桶（1000 mB）流体的空通用流体容器总数（含烧制粘土桶、原版铁桶及通用流体单元，排除大型流体单元等专用合成组件，FIX-052）。
     */
    public static int countEmptyBucketOrFluidContainersInInventory(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return 0;
        int sum = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st != null && st.stackSize > 0
                    && !ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                    && FluidCarrierChoice.enabled(st)
                    && ItemKeyAdapter.isEmptyFluidContainer(st)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    /**
     * 经过实体物品预留过滤后的最佳流体容器槽位选择结果（FIX-040）：
     * 同时携带命中的玩家背包槽位 {@link #slot} 以及该槽位在扣除实体预留定额后最多允许倾倒的容器件数 {@link #maxPourableCount}。
     */
    public static final class SelectedFluidSlot {
        /** 选中的玩家背包流体容器槽位。 */
        public final Slot slot;
        /** 该槽位最多允许作为通用流体倾倒排空的容器个数（{@code 1..slot.getStack().stackSize}）。 */
        public final int maxPourableCount;

        public final boolean watchMold;
        public final boolean finishCell, canReturnCell;

        public final boolean keepSharedRemainder;

        public SelectedFluidSlot(Slot slot, int maxPourableCount) {
            this(slot, maxPourableCount, false, false);
        }

        private SelectedFluidSlot(Slot slot, int maxPourableCount, boolean watchMold) {
            this(slot, maxPourableCount, watchMold, false);
        }

        private SelectedFluidSlot(Slot slot, int maxPourableCount, boolean watchMold, boolean keepSharedRemainder) {
            this(slot, maxPourableCount, watchMold, keepSharedRemainder, false, false);
        }

        private SelectedFluidSlot(Slot slot, int maxPourableCount, boolean watchMold, boolean keepSharedRemainder,
                                  boolean finishCell, boolean canReturnCell) {
            this.slot = slot;
            this.maxPourableCount = maxPourableCount;
            this.watchMold = watchMold;
            this.keepSharedRemainder = keepSharedRemainder;
            this.finishCell = finishCell;
            this.canReturnCell = canReturnCell;
        }
    }

    /**
     * 在玩家背包槽位中查找装有 {@code fluidName} 的流体容器槽位。
     */
    public static Slot findPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName) {
        return findPlayerSlotWithFluid(slots, fluidName, Integer.MAX_VALUE);
    }

    /**
     * 针对目标需求量 {@code needMb}，在玩家背包中挑选装有 {@code fluidName} 的最佳流体容器槽位。
     */
    public static Slot findPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName, int needMb) {
        SelectedFluidSlot sel = selectPlayerSlotWithFluid(slots, fluidName, needMb, java.util.Collections.emptyMap());
        return sel != null ? sel.slot : null;
    }

    /** 通用查询保持普通容器语义。仅带机器、批次和槽容量的调用可选择大罐。 */
    public static SelectedFluidSlot selectPlayerSlotWithFluid(ContainerSlotAdapter slots,
                                                              String fluidName,
                                                              int needMb,
                                                              java.util.Map<ItemKey, Integer> reservedSolidItems) {
        return selectPlayerSlotWithFluid(slots, fluidName, needMb, reservedSolidItems, null, null);
    }

    /**
     * 当配方有消耗性固体原料限产（多倒流体绝不会超产）、且非多流体配方时，
     * 只要本次灌满/灌入 {@code transferMb} 后，背包里剩余的同种流体依然足够喂饱
     * 本单其余独立输入仓和后续工序（{@code otherPendingNeedMb}），就允许直接用大水槽/储罐灌仓。
     */
    static boolean canAbsorbSurplusInTank(boolean solidLimited,
                                          boolean multipleFluids,
                                          int transferMb,
                                          int needMb,
                                          long totalAvailableFluidMb,
                                          long otherPendingNeedMb) {
        if (!solidLimited || multipleFluids || transferMb <= needMb) return false;
        return (totalAvailableFluidMb - transferMb) >= Math.max(0L, otherPendingNeedMb);
    }

    /** 以已打开仓室的实际空余量为准。不能用掉其余独立仓室和后续工序预留的液体。 */
    public static boolean fitsHatchReserve(boolean hasExactOrSmallerContainer,
                                                   boolean solidLimited,
                                                   boolean multipleFluids,
                                                   int assignedMb,
                                                   int hatchCapacityMb,
                                                   int carrierFluidMb,
                                                   long totalAvailableFluidMb,
                                                   long otherPendingNeedMb) {
        if (hasExactOrSmallerContainer) return true;
        if (carrierFluidMb <= 0 || hatchCapacityMb <= 0) return false;
        int transferMb = Math.min(carrierFluidMb, hatchCapacityMb);
        if (transferMb <= assignedMb) return true;
        return canAbsorbSurplusInTank(solidLimited, multipleFluids, transferMb, assignedMb,
                totalAvailableFluidMb, otherPendingNeedMb);
    }

    /** 共用固体总线的整批可以改派，暂存在仓内的可退液体不必提前备齐未来订单。 */
    public static boolean fitsHatchDemand(ActiveMachineRun run, String fluidName, int needMb,
                                          int roomMb, int carrierMb, long availableMb) {
        if (run == null || fluidName == null || needMb <= 0 || roomMb <= 0 || carrierMb <= 0) return false;
        int transfer = Math.min(roomMb, carrierMb);
        if (run.parallel != null && run.parallel.canShareFeed(ItemKey.fluid(fluidName)) && run.boundLine == null) {
            int committed = run.committedFluidDemandMb.getOrDefault(fluidName.toLowerCase(java.util.Locale.ROOT), 0);
            return availableMb - transfer >= committed;
        }
        boolean multiple = run.stage.consumedInputs.keySet().stream().filter(ItemKey::isFluid).limit(2).count() > 1;
        return fitsHatchReserve(carrierMb <= needMb, run.hasSolidBatchLimit(), multiple, needMb,
                roomMb, carrierMb, availableMb, remainingOtherHatchesNeedMb(run, fluidName, needMb, transfer)
                        + Math.max(0, run.sharedFluidDemandMb.getOrDefault(fluidName.toLowerCase(java.util.Locale.ROOT), 0)));
    }

    private static boolean finishesSharedFeed(ActiveMachineRun run, String name, int quota, int transfer) {
        if (run.parallel == null || run.boundLine != null) return false;
        var key = ItemKey.fluid(name);
        return run.parallel.finishesSharedFeed(key, quota, transfer, run.remainingFluidsToLoad.getOrDefault(key, 0));
    }

    /** 只扣除本仓能代做的整批需求。其他工序的预留必须始终留在背包中。 */
    private static long remainingOtherHatchesNeedMb(ActiveMachineRun run, String fluidName,
                                                     int currentHatchNeedMb, int transferMb) {
        if (run == null || fluidName == null) return 0L;
        String lower = fluidName.toLowerCase(java.util.Locale.ROOT);
        long stageTotal = 0L;
        int shareable = 0;
        for (Map.Entry<ItemKey, Integer> entry : run.remainingFluidsToLoad.entrySet()) {
            ItemKey key = entry.getKey();
            int val = entry.getValue() == null ? 0 : entry.getValue();
            if (key != null && key.isFluid() && val > 0 && lower.equalsIgnoreCase(key.getFluidName())) {
                stageTotal += val;
                if (run.parallel != null) shareable = run.parallel.shareableExtra(key, currentHatchNeedMb, transferMb);
            }
        }
        return Math.max(0L, stageTotal - Math.max(0, currentHatchNeedMb) - shareable);
    }

    public static SelectedFluidSlot selectPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName,
            int needMb, Map<ItemKey, Integer> reservedSolidItems, ActiveMachineRun run, FluidSlotSyncHandler tank) {
        return selectPlayerSlotWithFluid(slots, fluidName, needMb, reservedSolidItems, run, tank, false);
    }

    /** 统计扣除实体物品预留后，背包中可用于给机器供液的指定流体总量（mB），避免拆堆重复记账。 */
    public static long countUnreservedFluidMb(Iterable<ItemStack> stacks, String fluidName,
                                              Map<ItemKey, Integer> reservedSolidItems) {
        if (stacks == null || fluidName == null || fluidName.isEmpty()) return 0L;
        List<ItemStack> matching = new ArrayList<>();
        for (ItemStack pst : stacks) {
            if (pst == null || pst.stackSize <= 0 || !ItemKeyAdapter.canSupplyMachineFluid(pst)) continue;
            FluidStack pfs = ItemKeyAdapter.getContainedFluid(pst);
            if (pfs == null || pfs.getFluid() == null || pfs.amount <= 0
                    || !pfs.getFluid().getName().equalsIgnoreCase(fluidName)) continue;
            matching.add(pst);
        }
        if (matching.isEmpty()) return 0L;
        if (reservedSolidItems != null && !reservedSolidItems.isEmpty() && matching.size() > 1) {
            matching.sort((a, b) -> {
                FluidStack fa = ItemKeyAdapter.getContainedFluid(a);
                FluidStack fb = ItemKeyAdapter.getContainedFluid(b);
                return Integer.compare(fb == null ? 0 : fb.amount, fa == null ? 0 : fa.amount);
            });
        }
        Map<ItemKey, Integer> pending = reservedSolidItems == null || reservedSolidItems.isEmpty()
                ? null : new java.util.LinkedHashMap<>(reservedSolidItems);
        long total = 0L;
        for (ItemStack pst : matching) {
            int usable = ProductionInventory.availableInStack(pst, pending);
            if (usable <= 0) continue;
            FluidStack pfs = ItemKeyAdapter.getContainedFluid(pst);
            if (pfs != null && pfs.amount > 0) {
                total += (long) pfs.amount * usable;
            }
        }
        return total;
    }

    public static long countUnreservedFluidMb(Minecraft mc, String fluidName,
                                              Map<ItemKey, Integer> reservedSolidItems) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return 0L;
        return countUnreservedFluidMb(ProductionInventory.slots(mc.thePlayer.inventory.mainInventory),
                fluidName, reservedSolidItems);
    }

    public static SelectedFluidSlot selectPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName,
            int needMb, Map<ItemKey, Integer> reservedSolidItems, ActiveMachineRun run, FluidSlotSyncHandler tank,
            boolean privateInput) {
        return selectPlayerSlotWithFluid(slots, fluidName, needMb, reservedSolidItems, run, tank, privateInput, false);
    }

    public static SelectedFluidSlot selectPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName,
            int needMb, Map<ItemKey, Integer> reservedSolidItems, ActiveMachineRun run, FluidSlotSyncHandler tank,
            boolean privateInput, boolean canStop) {
        return selectPlayerSlotWithFluid(slots, fluidName, needMb, reservedSolidItems, run, tank, privateInput, canStop,
                slot -> true);
    }

    /** 在同液候选间评分前检查可用性，实体预留仍按完整背包计算。 */
    public static SelectedFluidSlot selectPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName,
            int needMb, Map<ItemKey, Integer> reservedSolidItems, ActiveMachineRun run, FluidSlotSyncHandler tank,
            boolean privateInput, boolean canStop, Predicate<Slot> eligible) {
        return selectPlayerSlotWithFluid(slots, fluidName, needMb, reservedSolidItems, run, tank, privateInput,
                canStop, eligible, null);
    }

    public static SelectedFluidSlot selectPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName,
            int needMb, Map<ItemKey, Integer> reservedSolidItems, ActiveMachineRun run, FluidSlotSyncHandler tank,
            boolean privateInput, MultiblockBatch.Pour pour) {
        return selectPlayerSlotWithFluid(slots, fluidName, needMb, reservedSolidItems, run, tank, privateInput,
                false, slot -> true, pour);
    }

    private static SelectedFluidSlot selectPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName,
            int needMb, Map<ItemKey, Integer> reservedSolidItems, ActiveMachineRun run, FluidSlotSyncHandler tank,
            boolean privateInput, boolean canStop, Predicate<Slot> eligible, MultiblockBatch.Pour allocation) {
        if (slots == null || fluidName == null || fluidName.isEmpty()) return null;
        java.util.Map<ItemKey, Integer> invTotals = new java.util.LinkedHashMap<>();
        if (reservedSolidItems != null && !reservedSolidItems.isEmpty()) {
            for (Slot ps : slots.playerSlots) {
                ItemStack pst = ps.getStack();
                if (pst == null || pst.stackSize <= 0) continue;
                ItemKey pk = ItemKeyAdapter.fromStack(pst);
                if (pk != null) {
                    invTotals.merge(pk, ProductionInventory.usable(pst), Integer::sum);
                }
            }
        }

        FluidDelivery delivery = run == null ? null : FluidDelivery.forInput(run.stage, fluidName);
        SelectedFluidSlot best = null;
        SelectedFluidSlot metered = null;
        SelectedFluidSlot tail = null;
        int smallestTail = Integer.MAX_VALUE;
        int smallestCell = Integer.MAX_VALUE;
        // Pouring a partial cell first can leave a tail that the next whole cell cannot safely cover.
        boolean preferWhole = privateInput && run != null && run.isDirectSolidifier()
                && run.getPouredInputFluidMb(fluidName) == 0;
        int wholeAmount = Integer.MAX_VALUE;
        boolean wholeIsLargeCell = false;
        SelectedFluidSlot whole = null;
        long bestScore = -1;
        int room = tank == null || tank.getFluidTank() == null ? 0
                : Math.max(0, tank.getFluidTank().getCapacity() - tank.getFluidTank().getFluidAmount());
        long totalPourableFluidMb = -1L;
        boolean splitOxygen = run != null && run.canTopUpSplitOxygen(fluidName);
        if (splitOxygen && (tank == null || tank.isPhantom())) return null;
        boolean sharedFeed = run != null && run.parallel != null && run.parallel.canShareFeed(ItemKey.fluid(fluidName));
        int committed = splitOxygen || sharedFeed
                ? run.committedFluidDemandMb.getOrDefault(fluidName.toLowerCase(java.util.Locale.ROOT), 0) : 0;
        if (committed > 0) totalPourableFluidMb = countUnreservedFluidMb(
                slots.playerSlots.stream().map(Slot::getStack).toList(), fluidName, reservedSolidItems);
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            boolean bulk = ItemKeyAdapter.isBulkFluidCarrier(st);
            if (!FluidCarrierChoice.enabled(st)
                    || (bulk ? run == null || room == 0 : ItemKeyAdapter.isDedicatedFluidComponentStack(st))) continue;
            FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                if (s.inventory instanceof net.minecraft.entity.player.InventoryPlayer bag && !s.canTakeStack(bag.player)) continue;
                if (allocation != null && fs.amount != allocation.unit() || !eligible.test(s)) continue;
                int maxPourable = ProductionInventory.usable(st);
                if (maxPourable <= 0) continue;
                if (!invTotals.isEmpty()) {
                    ItemKey stKey = ItemKeyAdapter.fromStack(st);
                    int totalMatching = countMatchingItemsInMap(invTotals, stKey);
                    int reservedCount = ProductionJob.FluidContainerReservationPolicy
                            .countMatchingSolidReservation(reservedSolidItems, stKey);
                    maxPourable = ProductionJob.FluidContainerReservationPolicy
                            .computeMaxPourableFromSlot(maxPourable, totalMatching, reservedCount);
                }
                if (maxPourable <= 0) {
                    continue;
                }
                boolean keepShared = false;
                if (run != null) {
                    // 先投不超过需求的整只容器，尾数另做一次判断，防止一串连点绕过限产。
                    maxPourable = Math.min(maxPourable, Math.max(1, needMb / fs.amount));
                    if (room <= 0 || !tank.canFillSlot()) continue;
                    int transfer = Math.min(room, fs.amount);
                    if (committed > 0) {
                        long free = totalPourableFluidMb - committed;
                        if (free < transfer) continue;
                        maxPourable = (int) Math.min(maxPourable, free / transfer);
                    }
                    if (transfer > needMb && !finishesSharedFeed(run, fluidName, needMb, transfer)) {
                        boolean split = run.parallel != null && run.parallel.hatches.size() > 1;
                        if (!splitOxygen && totalPourableFluidMb < 0 && (split || privateInput && !run.canKeepInput(fluidName))) {
                            totalPourableFluidMb = countUnreservedFluidMb(
                                    slots.playerSlots.stream().map(Slot::getStack).toList(), fluidName, reservedSolidItems);
                        }
                        boolean shared = splitOxygen || split && fitsHatchDemand(run, fluidName, needMb, room,
                                fs.amount, totalPourableFluidMb);
                        int stageTotalFluidNeed = 0;
                        for (Map.Entry<ItemKey, Integer> reqEntry : run.stage.consumedInputs.entrySet()) {
                            ItemKey rk = reqEntry.getKey();
                            if (rk != null && rk.isFluid() && fluidName.equalsIgnoreCase(rk.getFluidName())
                                    && reqEntry.getValue() != null && reqEntry.getValue() > 0) {
                                stageTotalFluidNeed += reqEntry.getValue();
                            }
                        }
                        int initialStanding = run.getInitialStandingInputFluidMb(fluidName);
                        boolean initialAllowsReclaim = FluidDelivery.canReclaimOverfillWithInitialResidual(
                                run.stage.recipe.piped(fluidName), initialStanding, stageTotalFluidNeed)
                                && (initialStanding == 0 || !split
                                && (delivery.solidLimited() || privateInput && run.boundLine == null
                                    && run.parallel == null && run.getPouredInputFluidMb(fluidName) == 0
                                    && needMb == stageTotalFluidNeed - initialStanding
                                    && tank.getFluidTank().getFluidAmount() == initialStanding
                                    && fs.isFluidEqual(tank.getValue())));
                        boolean keepPrivate = privateInput && run.canKeepInput(fluidName);
                        // 本单两侧已分完粉。允许把当前罐倒空再去续取，另一口的退液不占用这次选槽。
                        boolean recoverable = !keepPrivate && initialAllowsReclaim
                                && canRecover(slots, st, fs, transfer, transfer - needMb, reservedSolidItems, tank,
                                    canStop || splitOxygen || run.isMultiblock() && run.canCycleHatch(fluidName));
                        keepShared = !keepPrivate && !recoverable && privateInput && !split && transfer == fs.amount
                                && run.canKeepInputWithSpareSupply(fluidName, totalPourableFluidMb - transfer,
                                        remainingOtherHatchesNeedMb(run, fluidName, needMb, transfer));
                        // 允许留在原机的尾数不需要回抽。确实要带走的份额才要求槽位可排液。
                        boolean safe = keepPrivate || keepShared || recoverable && tank.canDrainSlot();
                        if (!delivery.accepts(needMb, transfer, safe, !split || shared)) {
                            if (privateInput && run.parallel == null && run.boundLine == null && !bulk
                                    && transfer == fs.amount && delivery.ordinaryTail(needMb, transfer)
                                    && (keepPrivate || run.canKeepInputWithSpareSupply(fluidName, totalPourableFluidMb - transfer))
                                    && FluidDelivery.ordinaryCellRecipe(run.stage, ItemKeyAdapter.fromFluid(fs))) {
                                boolean canReturn = tank.canDrainSlot() && (recoverable || canRecover(slots, st, fs,
                                        transfer, transfer - needMb, reservedSolidItems, tank, canStop));
                                if (tail == null || canReturn && !tail.canReturnCell
                                        || canReturn == tail.canReturnCell && fs.amount < smallestTail) {
                                    tail = new SelectedFluidSlot(s, 1, false, false, true, canReturn);
                                    smallestTail = fs.amount;
                                }
                            }
                            // 可再开一批时必须能控量并能回抽。不能把大罐当成允许耗尽的普通末只单元。
                            if (privateInput && run.parallel == null && run.boundLine == null
                                    && !delivery.withinBatch(needMb, transfer) && initialAllowsReclaim
                                    && transfer < smallestCell && tank.canDrainSlot()
                                    && FluidDelivery.controlledInput(run.stage, ItemKeyAdapter.fromFluid(fs))
                                    && (recoverable || canRecover(slots, st, fs, transfer, transfer - needMb,
                                            reservedSolidItems, tank, canStop))) {
                                boolean mold = run.canWatchMold(fluidName, needMb, transfer)
                                        && tank.getFluidTank().getFluidAmount() == initialStanding;
                                if (mold || canStop) {
                                    metered = new SelectedFluidSlot(s, 1, mold, false, !mold, true);
                                    smallestCell = transfer;
                                }
                            }
                            continue;
                        }
                    }
                }
                if (preferWhole && fs.amount >= needMb && room >= needMb && fs.amount <= wholeAmount) {
                    boolean large = ItemKeyAdapter.isGtLargeFluidCell(st);
                    if (whole == null || fs.amount < wholeAmount || (wholeIsLargeCell && !large)) {
                        wholeAmount = fs.amount;
                        wholeIsLargeCell = large;
                        whole = new SelectedFluidSlot(s, maxPourable, false, keepShared);
                    }
                }
                long score = ItemKeyAdapter.fluidSupplyScore(st, needMb);
                if (score > bestScore) {
                    bestScore = score;
                    best = new SelectedFluidSlot(s, maxPourable, false, keepShared);
                }
            }
        }
        if (whole != null) return whole;
        return metered != null ? metered : best != null ? best : tail;
    }

    private static boolean fitsOriginalCell(ItemStack source, FluidStack held, int surplus) {
        if (!(source.getItem() instanceof IFluidContainerItem container)) return false;
        ItemStack sample = source.copy();
        sample.stackSize = 1;
        FluidStack rest = held.copy();
        rest.amount = surplus;
        try {
            FluidStack drained = container.drain(sample, held.amount, true);
            return drained != null && drained.amount == held.amount && drained.isFluidEqual(held)
                    && ItemKeyAdapter.isEmptyFluidContainer(sample)
                    && container.fill(sample, rest, true) == surplus;
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    /** 当唯一障碍是其他工序要用同种流体时，按能整只倒下的最小容器计算需随身携带的总量。 */
    public static ActiveMachineRun.SharedInputSupply sharedSupplyForWholePour(
            ContainerSlotAdapter slots, ItemKey key, int need, Map<ItemKey, Integer> reserved,
            ActiveMachineRun run, FluidSlotSyncHandler tank) {
        String name = key.getFluidName().toLowerCase(java.util.Locale.ROOT);
        int sibling = run.sharedFluidDemandMb.getOrDefault(name, 0);
        if (sibling <= 0 || need <= 0 || run.isMultiblock() || !run.canOwnInputRemainder(name)
                || tank == null || !tank.canFillSlot() || !tank.canDrainSlot() || tank.getFluidTank() == null) return null;
        int room = tank.getFluidTank().getCapacity() - tank.getFluidTank().getFluidAmount();
        if (room <= need) return null;
        FluidDelivery delivery = FluidDelivery.forInput(run.stage, name);
        Map<ItemKey, Integer> pending = new java.util.LinkedHashMap<>(reserved);
        int smallest = Integer.MAX_VALUE;
        for (Slot slot : slots.playerSlots) {
            ItemStack stack = slot.getStack();
            if (stack == null || stack.stackSize <= 0 || !ItemKeyAdapter.canSupplyMachineFluid(stack)) continue;
            FluidStack held = ItemKeyAdapter.getContainedFluid(stack);
            if (held == null || held.getFluid() == null || !name.equalsIgnoreCase(held.getFluid().getName())
                    || ProductionInventory.availableInStack(stack, pending) <= 0) continue;
            if (held.amount > need && held.amount <= room && delivery.withinBatch(need, held.amount))
                smallest = Math.min(smallest, held.amount);
        }
        if (smallest == Integer.MAX_VALUE) return null;
        var request = new ActiveMachineRun.SharedInputSupply(key, (long) smallest + sibling);
        long onHand = countUnreservedFluidMb(slots.playerSlots.stream().map(Slot::getStack).toList(), name, reserved);
        return request.missing(onHand) > 0 ? request : null;
    }

    /** 按倒出后的真实装量模拟回收，包括双向槽原罐先存后抽。 */
    private static boolean canRecover(ContainerSlotAdapter slots, ItemStack source, FluidStack held,
                                      int transfer, int surplus, Map<ItemKey, Integer> reserved,
                                      FluidSlotSyncHandler tank, boolean canStop) {
        if (tank == null || !tank.canDrainSlot()) return false;
        if (transfer == held.amount && fitsOriginalCell(source, held, surplus)) return true;
        FluidStack rest = held.copy();
        rest.amount = surplus;
        if (transfer < held.amount && source.stackSize == 1 && ItemKeyAdapter.isBulkFluidCarrier(source)
                && tank.getFluidTank() != null && !tank.isPhantom()) {
            var remaining = source.copy();
            var carrier = (IFluidContainerItem) remaining.getItem();
            try {
                var drained = carrier.drain(remaining, transfer, true);
                var left = carrier.getFluid(remaining);
                if (drained != null && drained.amount == transfer && drained.isFluidEqual(held)
                        && left != null && left.amount == held.amount - transfer && left.isFluidEqual(held)) {
                    int capacity = tank.getFluidTank().getCapacity();
                    if (!tank.canFillSlot() || capacity == surplus) {
                        if (TankContainerFill.bulkFillAmount(remaining, rest, surplus, false) == surplus) return true;
                    } else if (canStop && tank.getFilter().test(rest)) {
                        var plan = PourThenDrain.simulate(remaining, rest, surplus, capacity, surplus);
                        if (plan != null && plan.gain() == surplus) return true;
                    }
                }
            } catch (RuntimeException | LinkageError unsupported) {
                // Try an independent empty carrier below.
            }
        }
        return coversReturn(findDrainContainer(slots, rest, reserved, tank, true), surplus);
    }

    private static boolean coversReturn(DrainFit spare, int surplus) {
        return spare != null && ItemKeyAdapter.isEmptyFluidContainer(spare.source().getStack())
                && (long) spare.unitMb() * spare.room() >= surplus
                && (surplus % spare.unitMb() == 0 || ItemKeyAdapter.isPartialFluidContainer(spare.source().getStack()));
    }

    public static String excessMessage(ItemKey key, int need, com.gtnhrts.production.recipe.ProductionPlan.PlannedStage stage,
                                       com.gtnhrts.world.BlockPos3 pos) {
        var policy = FluidDelivery.forInput(stage, key.getFluidName());
        return key.displayName + " 还需 " + need + " L @" + pos + (policy.solidLimited()
                ? "，无法安全收回余液，请检查输入槽和可用空容器"
                : "，当前装量可能连续加工或无法回收，请改用较小容器或能回抽的输入槽");
    }

    /** 当背包有同种液体却无法定量投料时，避免重复调度同一个无法使用的容器。 */
    public static boolean onlyOversized(ContainerSlotAdapter slots, String name, int need, FluidSlotSyncHandler tank) {
        if (tank == null || tank.getFluidTank() == null || need <= 0
                || tank.getFluidTank().getCapacity() - tank.getFluidTank().getFluidAmount() <= need) return false;
        boolean oversized = false;
        for (Slot slot : slots.playerSlots) {
            ItemStack item = slot.getStack();
            if (item == null || !ItemKeyAdapter.canSupplyMachineFluid(item)) continue;
            FluidStack fs = ItemKeyAdapter.getContainedFluid(item);
            if (fs == null || fs.getFluid() == null || !name.equalsIgnoreCase(fs.getFluid().getName())) continue;
            if (fs.amount <= need) return false;
            oversized = true;
        }
        return oversized;
    }

    /** 统计背包物品映射表中与目标键 {@code target} 匹配的实体总件数（FIX-040）。 */
    private static int countMatchingItemsInMap(java.util.Map<ItemKey, Integer> map,
                                               ItemKey target) {
        if (map == null || map.isEmpty() || target == null) return 0;
        int sum = 0;
        for (java.util.Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            ItemKey k = e.getKey();
            int v = e.getValue() != null ? e.getValue() : 0;
            if (k != null && v > 0 && (k.matches(target) || target.matches(k))) {
                sum += v;
            }
        }
        return sum;
    }

    /**
     * 在玩家背包中查找兼容 {@code targetFluid} 的空流体容器槽位：
     * <ul>
     *   <li>当待抽流体为 {@code >= 1000 mB} 的整千毫桶且玩家背包中已持有可堆叠 64 格的普通空单元（{@code IC2:itemCellEmpty}）时，
     *       优先消耗普通空单元，把宝贵的通用流体单元（UFC）留给 {@code 144L / 576L} 等非整千熔融流体工序；</li>
     *   <li>否则优先选用通用流体单元（UFC / {@code IFluidContainerItem}），最后才回退到满桶不可堆叠的铁桶/粘土桶。</li>
     * </ul>
     */
    public static Slot findPlayerSlotWithEmptyContainer(ContainerSlotAdapter slots, FluidStack targetFluid) {
        return findPlayerSlotWithEmptyContainer(slots, targetFluid, java.util.Collections.emptyMap());
    }

    /**
     * 在玩家背包中查找兼容 {@code targetFluid}、非专用合成流体容器组件（排除 GT 大型流体单元 {@code 32405..32420}、容量烧瓶与星系罐）
     * 且未被后续固体工序预留（{@code reservedSolidItems}）锁定的空流体容器槽位（FIX-049 / FIX-052）。
     */
    public static Slot findPlayerSlotWithEmptyContainer(ContainerSlotAdapter slots,
                                                        FluidStack targetFluid,
                                                        java.util.Map<ItemKey, Integer> reservedSolidItems) {
        DrainFit fit = findDrainContainer(slots, targetFluid, reservedSolidItems);
        return fit == null ? null : fit.source();
    }

    /** 选择容器时一并保存能装下的数量，后续抽液不能把预留给别的配方的空单元用掉。 */
    public static DrainFit findDrainContainer(ContainerSlotAdapter slots, FluidStack targetFluid,
                                               Map<ItemKey, Integer> reservedSolidItems) {
        return findDrainContainer(slots, targetFluid, reservedSolidItems, null, false);
    }

    public static DrainFit findDrainContainer(ContainerSlotAdapter slots, FluidStack targetFluid,
            Map<ItemKey, Integer> reservedSolidItems, FluidSlotSyncHandler source, boolean preferBulk) {
        return findDrainContainer(slots, targetFluid, reservedSolidItems, source, preferBulk, Integer.MAX_VALUE);
    }

    public static DrainFit findDrainContainer(ContainerSlotAdapter slots, FluidStack targetFluid,
            Map<ItemKey, Integer> reservedSolidItems, FluidSlotSyncHandler source, boolean preferBulk, int quotaMb) {
        return findDrainContainer(slots, targetFluid, reservedSolidItems, source, preferBulk, false, quotaMb, null, false);
    }

    /** Railcraft can only fill one real container at a time. Save fractional containers for the last draw. */
    public static DrainFit findOvenContainer(ContainerSlotAdapter slots, FluidStack fluid, Map<ItemKey, Integer> reserved) {
        return findDrainContainer(slots, fluid, reserved, null, false, true, Integer.MAX_VALUE, null, false);
    }

    /** 按灌装结果选择。相同流体装入普通单元和通用单元，实际背包伤害可能不同。 */
    public static DrainFit findCarryableContainer(ContainerSlotAdapter slots, FluidStack fluid,
            Map<ItemKey, Integer> reserved, FluidSlotSyncHandler source, Predicate<ItemStack> canCarry) {
        return findDrainContainer(slots, fluid, reserved, source, false, false, Integer.MAX_VALUE, canCarry, false);
    }

    /** 找料优先能按缺口分次取的容器，实槽只能整罐灌装时也可带回余量。 */
    public static DrainFit materialContainer(Minecraft mc, ContainerSlotAdapter slots, FluidStack fluid,
            Map<ItemKey, Integer> reserved, FluidSlotSyncHandler source, int preferred) {
        var fit = preferSafeContainer(mc, slots, fluid, reserved, source, false, preferred);
        if (fit != null && HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled())) return fit;
        return preferSafeContainer(mc, slots, fluid, reserved, source, false, Integer.MAX_VALUE);
    }

    /** 保留原有装量和预留限制。没有安全替代品时，调用方仍需用模拟结果提示防护要求。 */
    public static DrainFit preferSafeContainer(Minecraft mc, ContainerSlotAdapter slots, FluidStack fluid,
            Map<ItemKey, Integer> reserved, FluidSlotSyncHandler source, boolean preferBulk, int quota) {
        return preferSafeContainer(mc, slots, fluid, reserved, source, preferBulk, quota, false);
    }

    public static DrainFit preferSafeContainer(Minecraft mc, ContainerSlotAdapter slots, FluidStack fluid,
            Map<ItemKey, Integer> reserved, FluidSlotSyncHandler source, boolean preferBulk, int quota, boolean allowPour) {
        var best = findDrainContainer(slots, fluid, reserved, source, preferBulk, false, quota, null, allowPour);
        if (best == null || HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, best.filled())) return best;
        var safe = findDrainContainer(slots, fluid, reserved, source, preferBulk, false, quota,
                stack -> HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, stack), allowPour);
        return safe != null ? safe : best;
    }

    private static DrainFit findDrainContainer(ContainerSlotAdapter slots, FluidStack targetFluid,
            Map<ItemKey, Integer> reservedSolidItems, FluidSlotSyncHandler source, boolean preferBulk, boolean oven,
            int quotaMb, Predicate<ItemStack> canCarry, boolean allowPour) {
        return findDrainContainer(slots, targetFluid, reservedSolidItems, source, preferBulk, oven, quotaMb,
                canCarry, allowPour, null, false);
    }

    /** 退回余液时，优先续装原罐，其次续装其他同液罐，再按设置选空罐。 */
    public static DrainFit returnContainer(Minecraft mc, ContainerSlotAdapter slots, FluidSlotSyncHandler tank,
            Map<ItemKey, Integer> reserved, boolean allowPour, ItemStack original) {
        var fluid = tank.getValue();
        var best = findDrainContainer(slots, fluid, reserved, tank, true, false, fluid.amount,
                filled -> HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, filled), allowPour, original, true);
        return best != null ? best : preferSafeContainer(mc, slots, fluid, reserved, tank, true, fluid.amount);
    }

    private static DrainFit findDrainContainer(ContainerSlotAdapter slots, FluidStack targetFluid,
            Map<ItemKey, Integer> reservedSolidItems, FluidSlotSyncHandler source, boolean preferBulk, boolean oven,
            int quotaMb, Predicate<ItemStack> canCarry, boolean allowPour, ItemStack original, boolean returning) {
        if (slots == null || targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return null;
        java.util.Map<ItemKey, Integer> invTotals = new java.util.LinkedHashMap<>();
        if (reservedSolidItems != null && !reservedSolidItems.isEmpty()) {
            for (Slot ps : slots.playerSlots) {
                ItemStack pst = ps.getStack();
                if (pst == null || pst.stackSize <= 0) continue;
                ItemKey pk = ItemKeyAdapter.fromStack(pst);
                if (pk != null) {
                    invTotals.merge(pk, ProductionInventory.usable(pst), Integer::sum);
                }
            }
        }

        boolean topUp = permitsTopUp(source);
        DrainFit refill = null;
        int highestPriority = -1;
        boolean coversBatch = false;
        DrainFit bulkFit = null;
        DrainFit partial = null;
        DrainFit stackableFixed = null;
        DrainFit bucketExact1000 = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (s.inventory instanceof net.minecraft.entity.player.InventoryPlayer bag && !s.canTakeStack(bag.player)) continue;
            if (oven && (slots.fluidContainerInSlot == null || !slots.fluidContainerInSlot.isItemValid(st))) continue;
            boolean bulk = !oven && ItemKeyAdapter.isBulkFluidCarrier(st);
            if (!FluidCarrierChoice.enabled(st) || !bulk && ItemKeyAdapter.isDedicatedFluidComponentStack(st)) continue;
            int maxUsable = ProductionInventory.usable(st);
            if (maxUsable <= 0) continue;
            if (!invTotals.isEmpty()) {
                ItemKey stKey = ItemKeyAdapter.fromStack(st);
                int totalMatching = countMatchingItemsInMap(invTotals, stKey);
                int reservedCount = ProductionJob.FluidContainerReservationPolicy
                        .countMatchingSolidReservation(reservedSolidItems, stKey);
                maxUsable = ProductionJob.FluidContainerReservationPolicy
                        .computeMaxPourableFromSlot(maxUsable, totalMatching, reservedCount);
                if (maxUsable <= 0) continue;
            }
            boolean twoClicks = allowPour && !topUp && bulk && !ItemKeyAdapter.isEmptyFluidContainer(st);
            DrainFit fit = drainFit(slots, s, targetFluid, topUp || twoClicks);
            if (twoClicks) {
                var plan = refillPlan(source, st, quotaMb);
                if (plan == null || plan.gain() != fit.unitMb()
                        || !canReturnRefill(slots, s, plan.result())) continue;
                fit = new DrainFit(s, plan.result(), plan.gain(), 1);
            }
            // Simulate the actual tank. A 1 B cell cannot extract just 200 mB from a full hatch.
            if (fit.room() == 0 || fit.unitMb() > quotaMb) continue;
            if (canCarry != null && !canCarry.test(fit.filled())) continue;
            if (maxUsable < fit.room()) fit = new DrainFit(s, fit.filled(), fit.unitMb(), maxUsable);
            // 退液时，优先从能收完这一仓的候选中选。都装不下时仍可分次取。
            boolean covers = preferBulk && (long) fit.unitMb() * fit.room() >= Math.min(targetFluid.amount, quotaMb);
            if (coversBatch && !covers) continue;
            int priority = FluidCarrierChoice.priority(st);
            if (returning) {
                if (original != null && ItemStack.areItemStacksEqual(original, st)) priority = Integer.MAX_VALUE;
                else if (!ItemKeyAdapter.isEmptyFluidContainer(st)) priority += 2_000_000;
            }
            if (covers == coversBatch && priority < highestPriority) continue;
            if (covers != coversBatch || priority > highestPriority) {
                coversBatch = covers;
                highestPriority = priority;
                refill = bulkFit = partial = stackableFixed = bucketExact1000 = null;
            }
            if (bulk) {
                if (bulkFit == null || FluidCarrierChoice.score(st, fit.unitMb(), targetFluid.amount)
                        > FluidCarrierChoice.score(bulkFit.source().getStack(), bulkFit.unitMb(), targetFluid.amount))
                    bulkFit = fit;
            } else if (!ItemKeyAdapter.isEmptyFluidContainer(st)) {
                if (refill == null || fit.unitMb() < refill.unitMb()) refill = fit;
            } else if (ItemKeyAdapter.isPartialFluidContainer(st)) {
                if (partial == null) partial = fit;
            } else if (st.getMaxStackSize() >= 64) {
                // 可 64 堆叠的标准整桶容器（如 IC2:itemCellEmpty）
                if (stackableFixed == null) stackableFixed = fit;
            } else {
                // 灌满后不可堆叠的铁桶/烧制粘土桶，仅作最后兜底选项
                if (bucketExact1000 == null) bucketExact1000 = fit;
            }
        }
        if (bulkFit != null && (bulkFit.unitMb() >= targetFluid.amount
                && !ItemKeyAdapter.isEmptyFluidContainer(bulkFit.source().getStack())
                || targetFluid.amount > 1000 && bulkFit.unitMb() > 1000)) return bulkFit;
        return selectDrainFit(targetFluid.amount, oven, preferBulk, refill, bulkFit, partial,
                stackableFixed, bucketExact1000);
    }

    static DrainFit selectDrainFit(int amount, boolean oven, boolean preferBulk, DrainFit refill, DrainFit bulkFit,
                                   DrainFit partial, DrainFit stackableFixed, DrainFit bucketExact1000) {
        if (refill != null) return refill;
        if (bulkFit != null && (preferBulk || amount > 1000)) return bulkFit;
        // 即使有 1200 mB，也先用定量单元装走 1000 mB，把能分装的容器留给最后 200 mB。
        if (stackableFixed != null && stackableFixed.unitMb() > 0
                && (stackableFixed.unitMb() == 1000 && amount >= 1000
                    || amount > 0 && amount % stackableFixed.unitMb() == 0)) return stackableFixed;
        if (amount >= 1000) {
            if ((oven || amount % 1000 != 0) && bucketExact1000 != null && bucketExact1000.unitMb() == 1000)
                return bucketExact1000;
        }
        if (partial != null) return partial;
        return stackableFixed != null ? stackableFixed : bucketExact1000 != null ? bucketExact1000 : bulkFit;
    }

    /** 仅已知 mB 数量时的向后兼容重载方法。 */
    public static Slot findPlayerSlotWithEmptyContainer(ContainerSlotAdapter slots, int availableMb) {
        Slot partial = null;
        Slot exact1000 = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (ItemKeyAdapter.isDedicatedFluidComponentStack(st) || !FluidCarrierChoice.enabled(st)) continue;
            if (!ItemKeyAdapter.isEmptyFluidContainer(st)) continue;
            if (ItemKeyAdapter.isPartialFluidContainer(st)) {
                if (partial == null) partial = s;
            } else if (availableMb >= 1000) {
                if (exact1000 == null) exact1000 = s;
            }
        }
        return partial != null ? partial : exact1000;
    }
}
