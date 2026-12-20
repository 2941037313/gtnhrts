package com.gtnhrts.production.execution.gui;

import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.recipe.ItemKey;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.utils.MouseData;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.value.sync.SyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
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

/**
 * 面向 ModularUI 2 容器（GT5u 单方块机器、流体输入仓、流体输出仓与储罐）的合法客户端流体槽检查器与点击驱动器。
 *
 * <p>严格遵循原版交互：将流体容器（通用流体单元 UFC / GT 单元 / 桶）拿到玩家鼠标光标上，
 * 再通过标准 {@link FluidSlotSyncHandler#SYNC_CLICK} GUI 数据包点击 {@link FluidSlotSyncHandler} 完成流体倾倒与抽取。
 */
public final class FluidGuiHelper {
    private static Field psmSyncHandlersField;

    private FluidGuiHelper() {}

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
        if (containerStack == null || containerStack.getItem() == null || containerStack.stackSize <= 0) return false;
        if (targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return false;
        if (!ItemKeyAdapter.isEmptyFluidContainer(containerStack)) return false;

        ItemStack single = containerStack.copy();
        single.stackSize = 1;
        FluidStack probe = targetFluid.copy();
        probe.amount = Math.min(targetFluid.amount, FluidContainerRegistry.BUCKET_VOLUME);

        if (single.getItem() instanceof IFluidContainerItem) {
            try {
                int accepted = ((IFluidContainerItem) single.getItem()).fill(single, probe, false);
                return accepted > 0;
            } catch (Throwable ignored) {
                return false;
            }
        }
        return simulateFixedFill(single, probe) != null;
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

    public static DrainFit drainFit(ContainerSlotAdapter slots, Slot source, FluidStack fluid) {
        if (slots == null || source == null || fluid == null || fluid.getFluid() == null || fluid.amount <= 0) {
            return DrainFit.NONE;
        }
        ItemStack empty = source.getStack();
        if (empty == null || empty.stackSize <= 0 || !ItemKeyAdapter.isEmptyFluidContainer(empty)) return DrainFit.NONE;

        // 用副本模拟实际装罐。通用单元能装余下的 200 mB，普通单元则按注册表的定量装。
        ItemStack filled = empty.copy();
        filled.stackSize = 1;
        int unitMb;
        try {
            if (filled.getItem() instanceof IFluidContainerItem container) {
                unitMb = container.fill(filled, fluid.copy(), true);
            } else {
                filled = simulateFixedFill(filled, fluid.copy());
                if (filled == null) return DrainFit.NONE;
                unitMb = ItemKeyAdapter.getContainedFluid(filled).amount;
            }
        } catch (RuntimeException | LinkageError ignored) {
            return DrainFit.NONE;
        }
        if (unitMb <= 0 || unitMb > fluid.amount) return DrainFit.NONE;

        // 只有一个空容器时，成品可以放回原格。拿起整组时给剩下的空容器留住这一格。
        int room = empty.stackSize == 1 ? 1 : 0;
        for (Slot slot : slots.playerSlots) {
            if (room >= empty.stackSize) break;
            if (slot == source || !slot.isItemValid(filled)) continue;
            room += filledRoom(slot.getStack(), filled, slot.getSlotStackLimit());
        }
        return new DrainFit(source, filled, unitMb, Math.min(room, empty.stackSize));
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
            GtnhRtsMod.LOG.warn("[FluidGuiHelper] Failed to click fluid slot: {}", e.getMessage());
            return false;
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
            if (ItemKeyAdapter.isDedicatedFluidComponentStack(st)) continue;
            FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                sum += fs.amount * st.stackSize;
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

        public SelectedFluidSlot(Slot slot, int maxPourableCount) {
            this.slot = slot;
            this.maxPourableCount = maxPourableCount;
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

    /**
     * 针对目标需求量 {@code needMb}，在玩家背包中挑选装有 {@code fluidName} 且未被实体配方预留（{@code reservedSolidItems}）锁定的最佳流体容器槽位（FIX-040）：
     * <ol>
     *   <li>严格排除已被当前或后续工序作为实体物品预留（如 {@code IC2:itemCellEmpty@1} 水单元、{@code 30xxx} 化学单元）的全部受保护份额；</li>
     *   <li>精确容量匹配（{@code fs.amount == needMb}）的可变容量通用流体单元（UFC）立即优先胜出；</li>
     *   <li>当 {@code needMb < containerCapacity} 时，优先挑选容量 {@code >= needMb} 中最小的半满 UFC；</li>
     *   <li>当 {@code needMb >= containerCapacity} 时，优先挑选满容量 UFC，最后才回退至未被实体预留的普通固定流体容器。</li>
     * </ol>
     */
    public static SelectedFluidSlot selectPlayerSlotWithFluid(ContainerSlotAdapter slots,
                                                              String fluidName,
                                                              int needMb,
                                                              java.util.Map<ItemKey, Integer> reservedSolidItems) {
        if (slots == null || fluidName == null || fluidName.isEmpty()) return null;
        java.util.Map<ItemKey, Integer> invTotals = new java.util.LinkedHashMap<>();
        if (reservedSolidItems != null && !reservedSolidItems.isEmpty()) {
            for (Slot ps : slots.playerSlots) {
                ItemStack pst = ps.getStack();
                if (pst == null || pst.stackSize <= 0) continue;
                ItemKey pk = ItemKeyAdapter.fromStack(pst);
                if (pk != null) {
                    invTotals.merge(pk, pst.stackSize, Integer::sum);
                }
            }
        }

        SelectedFluidSlot exactMatch = null;
        SelectedFluidSlot bestSmallFit = null;
        int bestSmallFitAmt = Integer.MAX_VALUE;
        SelectedFluidSlot bestFull = null;
        int bestFullAmt = -1;
        boolean bestFullIsUniversalCell = false;
        SelectedFluidSlot bestAnyPartial = null;
        SelectedFluidSlot fallback = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (ItemKeyAdapter.isDedicatedFluidComponentStack(st)) continue;
            FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                int maxPourable = st.stackSize;
                if (!invTotals.isEmpty()) {
                    ItemKey stKey = ItemKeyAdapter.fromStack(st);
                    int totalMatching = countMatchingItemsInMap(invTotals, stKey);
                    int reservedCount = ProductionJob.FluidContainerReservationPolicy
                            .countMatchingSolidReservation(reservedSolidItems, stKey);
                    maxPourable = ProductionJob.FluidContainerReservationPolicy
                            .computeMaxPourableFromSlot(st.stackSize, totalMatching, reservedCount);
                }
                if (maxPourable <= 0) {
                    continue;
                }
                SelectedFluidSlot candidate = new SelectedFluidSlot(s, maxPourable);
                int cap = Math.max(1, ItemKeyAdapter.getContainerCapacity(st));
                if (ItemKeyAdapter.isPartialFluidContainer(st)) {
                    String reg = ItemKeyAdapter.getCachedRegistryId(st.getItem());
                    boolean isUniversalCell = "IC2:itemFluidCell".equalsIgnoreCase(reg);
                    if (fs.amount == needMb && (isUniversalCell || exactMatch == null)) {
                        exactMatch = candidate;
                        if (isUniversalCell) {
                            break;
                        }
                    }
                    if (needMb < cap) {
                        if (fs.amount >= needMb && (fs.amount < bestSmallFitAmt || (fs.amount == bestSmallFitAmt && isUniversalCell))) {
                            bestSmallFitAmt = fs.amount;
                            bestSmallFit = candidate;
                        }
                    } else if (fs.amount > bestFullAmt
                            || (fs.amount == bestFullAmt && isUniversalCell && !bestFullIsUniversalCell)) {
                        bestFullAmt = fs.amount;
                        bestFull = candidate;
                        bestFullIsUniversalCell = isUniversalCell;
                    }
                    if (bestAnyPartial == null || (isUniversalCell && !"IC2:itemFluidCell".equalsIgnoreCase(
                            ItemKeyAdapter.getCachedRegistryId(bestAnyPartial.slot.getStack().getItem())))) {
                        bestAnyPartial = candidate;
                    }
                } else {
                    if (fallback == null) fallback = candidate;
                }
            }
        }
        if (exactMatch != null) return exactMatch;
        if (bestSmallFit != null) return bestSmallFit;
        if (bestFull != null) return bestFull;
        return bestAnyPartial != null ? bestAnyPartial : fallback;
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
        if (slots == null || targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return null;
        java.util.Map<ItemKey, Integer> invTotals = new java.util.LinkedHashMap<>();
        if (reservedSolidItems != null && !reservedSolidItems.isEmpty()) {
            for (Slot ps : slots.playerSlots) {
                ItemStack pst = ps.getStack();
                if (pst == null || pst.stackSize <= 0) continue;
                ItemKey pk = ItemKeyAdapter.fromStack(pst);
                if (pk != null) {
                    invTotals.merge(pk, pst.stackSize, Integer::sum);
                }
            }
        }
        // 整千毫桶流体（>= 1000 mB 且为 1000 的整数倍）优先使用可 64 堆叠的普通空单元，避免挤占非整千熔融金属急需的通用流体单元（UFC）
        boolean exactThousandMultiple = targetFluid.amount >= 1000 && (targetFluid.amount % 1000 == 0);
        DrainFit partial = null;
        DrainFit stackableExact1000 = null;
        DrainFit bucketExact1000 = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (ItemKeyAdapter.isDedicatedFluidComponentStack(st)) continue;
            int maxUsable = st.stackSize;
            if (!invTotals.isEmpty()) {
                ItemKey stKey = ItemKeyAdapter.fromStack(st);
                int totalMatching = countMatchingItemsInMap(invTotals, stKey);
                int reservedCount = ProductionJob.FluidContainerReservationPolicy
                        .countMatchingSolidReservation(reservedSolidItems, stKey);
                maxUsable = ProductionJob.FluidContainerReservationPolicy
                        .computeMaxPourableFromSlot(st.stackSize, totalMatching, reservedCount);
                if (maxUsable <= 0) continue;
            }
            DrainFit fit = drainFit(slots, s, targetFluid);
            if (fit.room() == 0) continue;
            if (maxUsable < fit.room()) fit = new DrainFit(s, fit.filled(), fit.unitMb(), maxUsable);
            if (ItemKeyAdapter.isPartialFluidContainer(st)) {
                if (partial == null) partial = fit;
            } else if (st.getMaxStackSize() >= 64) {
                // 可 64 堆叠的标准整桶容器（如 IC2:itemCellEmpty）
                if (stackableExact1000 == null) stackableExact1000 = fit;
            } else {
                // 灌满后不可堆叠的铁桶/烧制粘土桶，仅作最后兜底选项
                if (bucketExact1000 == null) bucketExact1000 = fit;
            }
        }
        if (exactThousandMultiple && stackableExact1000 != null) {
            return stackableExact1000;
        }
        if (partial != null) return partial;
        return stackableExact1000 != null ? stackableExact1000 : bucketExact1000;
    }

    /** 仅已知 mB 数量时的向后兼容重载方法。 */
    public static Slot findPlayerSlotWithEmptyContainer(ContainerSlotAdapter slots, int availableMb) {
        Slot partial = null;
        Slot exact1000 = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (ItemKeyAdapter.isDedicatedFluidComponentStack(st)) continue;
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
