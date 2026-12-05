package com.gtnhrts.execution.gui;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.utils.MouseData;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.value.sync.SyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.recipe.ItemKeyAdapter;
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
 * Legitimate client-side fluid tank inspector and click driver for ModularUI 2 containers
 * (GT5u singleblock machines, Input Hatches, Output Hatches, and Tanks).
 *
 * <p>Transfers fluids strictly by picking up a fluid container (Universal Fluid Cell / GT Cell / Bucket)
 * onto the player's mouse cursor and clicking the {@link FluidSlotSyncHandler} via the standard
 * {@link FluidSlotSyncHandler#SYNC_CLICK} GUI packet.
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
     * Finds a fillable input tank suitable for {@code fluidName} (prefers tank already holding that fluid, then empty tank).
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
     * Finds a dedicated output-only fluid tank on a singleblock machine ({@code !canFillSlot() && canDrainSlot()})
     * currently holding fluid. Never matches input fluid tanks so singleblock processing never drains its own input!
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
     * Finds an output tank currently holding fluid (if {@code fluidName != null}, matches that fluid; otherwise any non-empty output tank).
     * Prefers output-only tanks ({@code !canFillSlot()}) before bidirectional tanks (such as on MTEHatchOutput).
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
                return h; // Dedicated output fluid slot on singleblock machine
            }
            if (fallback == null) fallback = h;
        }
        return fallback;
    }

    /**
     * Finds any non-empty drainable tank on an open container (used to reclaim residual fluid from singleblocks after a stage).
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
     * Finds a non-empty INPUT tank ({@code canFillSlot() && canDrainSlot()}) on a singleblock container.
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
     * Returns true if {@code containerStack} is an empty fluid container that can actually accept {@code targetFluid}.
     * Prevents infinite drain loops when e.g. GT Empty Cells cannot hold Steam or partial fluids.
     */
    public static boolean canContainerAcceptFluid(ItemStack containerStack, FluidStack targetFluid) {
        if (containerStack == null || containerStack.getItem() == null || containerStack.stackSize <= 0) return false;
        if (targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return false;
        if (!ItemKeyAdapter.isEmptyFluidContainer(containerStack)) return false;

        ItemStack single = containerStack.copy();
        single.stackSize = 1;
        FluidStack probe = new FluidStack(targetFluid.getFluid(), Math.min(targetFluid.amount, 1000));

        if (single.getItem() instanceof IFluidContainerItem) {
            try {
                int accepted = ((IFluidContainerItem) single.getItem()).fill(single, probe, false);
                return accepted > 0;
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (targetFluid.amount < FluidContainerRegistry.BUCKET_VOLUME) {
            return false;
        }
        try {
            ItemStack filled = FluidContainerRegistry.fillFluidContainer(probe, single);
            return filled != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Counts empty slots in the player's inventory section of the open container. */
    public static int countFreePlayerSlots(ContainerSlotAdapter slots) {
        int free = 0;
        for (Slot s : slots.playerSlots) {
            if (!s.getHasStack()) free++;
        }
        return free;
    }

    /**
     * Pure-Java headless-testable drain room policy ensuring ModularUI2 never drops unmergeable
     * filled fluid cells on the floor when {@code freePlayerSlots == 0}.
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

    /**
     * Returns true if draining {@code targetFluid} into {@code emptyCellSlot} has room in the player's inventory
     * for the resulting filled container (either stackSize == 1 so it replaces cursor in-place, at least 1 free
     * player slot, or an existing partial stack with the exact same container {@code Item} and filled fluid mB amount).
     */
    public static boolean hasInventoryRoomForDrainResult(ContainerSlotAdapter slots, Slot emptyCellSlot, FluidStack targetFluid) {
        if (slots == null || emptyCellSlot == null) return false;
        ItemStack emptyCell = emptyCellSlot.getStack();
        if (emptyCell == null || emptyCell.getItem() == null || emptyCell.stackSize <= 0) return false;
        if (emptyCell.stackSize == 1) return true;
        int freeSlots = countFreePlayerSlots(slots);
        if (freeSlots > 0) return true;

        if (targetFluid != null && targetFluid.getFluid() != null && targetFluid.amount > 0) {
            String fName = targetFluid.getFluid().getName();
            int emptyCap = Math.max(1, ItemKeyAdapter.getContainerCapacity(emptyCell));
            net.minecraft.item.Item expectedItem = emptyCell.getItem();
            int expectedMeta = emptyCell.getItemDamage();
            boolean checkSubtypeMeta = emptyCell.getHasSubtypes();
            if (!(expectedItem instanceof IFluidContainerItem)) {
                try {
                    ItemStack single = emptyCell.copy();
                    single.stackSize = 1;
                    FluidStack probe = new FluidStack(targetFluid.getFluid(), Math.min(targetFluid.amount, emptyCap));
                    ItemStack simFilled = FluidContainerRegistry.fillFluidContainer(probe, single);
                    if (simFilled != null && simFilled.getItem() != null) {
                        expectedItem = simFilled.getItem();
                        expectedMeta = simFilled.getItemDamage();
                        checkSubtypeMeta = simFilled.getHasSubtypes();
                    }
                } catch (Throwable ignored) {}
            }
            for (Slot s : slots.playerSlots) {
                ItemStack st = s.getStack();
                if (st == null || st.getItem() == null) continue;
                boolean sameItem = st.getItem() == expectedItem
                        && (!checkSubtypeMeta || st.getItemDamage() == expectedMeta);
                FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                String exName = (fs != null && fs.getFluid() != null) ? fs.getFluid().getName() : null;
                int exAmt = fs != null ? fs.amount : 0;
                if (DrainRoomPolicy.canMergeWithExistingFilledSlot(
                        sameItem, st.stackSize, st.getMaxStackSize(),
                        exName, exAmt, fName, targetFluid.amount, emptyCap)) {
                    return true;
                }
            }
        }
        return DrainRoomPolicy.hasRoomForDrainResult(emptyCell.stackSize, freeSlots, false);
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
     * Sends a standard client-to-server click packet on a MUI2 {@link FluidSlotSyncHandler} while the player
     * holds a fluid container on the GUI cursor.
     *
     * @param batchFullStack {@code true} = Left-Click (mouseButton 0: transfer entire cursor stack);
     *                       {@code false} = Right-Click (mouseButton 1: transfer exactly 1 container).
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
     * Counts total millibuckets of {@code fluidName} carried inside fluid containers in the player's main inventory.
     */
    public static int countFluidInPlayerInventory(Minecraft mc, String fluidName) {
        if (mc == null || mc.thePlayer == null || fluidName == null) return 0;
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                sum += fs.amount * st.stackSize;
            }
        }
        return sum;
    }

    /**
     * Counts empty universal/partial fluid containers (IC2 Universal Fluid Cells, GT Large Fluid Cells)
     * in the player's main inventory. Excludes single-purpose GT Empty Cells that cannot hold gases/steam/partial mB.
     */
    public static int countEmptyFluidContainersInInventory(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return 0;
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0
                    && ItemKeyAdapter.isEmptyFluidContainer(st)
                    && ItemKeyAdapter.isPartialFluidContainer(st)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    /**
     * Finds a player slot containing a fluid container filled with {@code fluidName}.
     */
    public static Slot findPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName) {
        return findPlayerSlotWithFluid(slots, fluidName, Integer.MAX_VALUE);
    }

    /**
     * Finds the best player slot containing {@code fluidName} for a target {@code needMb} amount:
     * <ol>
     *   <li>Exact match ({@code fs.amount == needMb}, e.g., a 144L molten cell for 144L or 1000L cell for 1000L) wins immediately.</li>
     *   <li>When {@code needMb < containerCapacity}, prefers the smallest filled container {@code >= needMb}
     *       (so 144L/288L/432L partial cells are used before touching a full 1000L cell).</li>
     *   <li>When {@code needMb >= containerCapacity}, prefers full containers first for fast multi-cell burst pouring.</li>
     * </ol>
     */
    public static Slot findPlayerSlotWithFluid(ContainerSlotAdapter slots, String fluidName, int needMb) {
        Slot exactMatch = null;
        Slot bestSmallFit = null;
        int bestSmallFitAmt = Integer.MAX_VALUE;
        Slot bestFull = null;
        int bestFullAmt = -1;
        Slot bestAnyPartial = null;
        Slot fallback = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                int cap = Math.max(1, ItemKeyAdapter.getContainerCapacity(st));
                if (ItemKeyAdapter.isPartialFluidContainer(st)) {
                    if (fs.amount == needMb) {
                        exactMatch = s;
                        break;
                    }
                    if (needMb < cap) {
                        if (fs.amount >= needMb && fs.amount < bestSmallFitAmt) {
                            bestSmallFitAmt = fs.amount;
                            bestSmallFit = s;
                        }
                    } else if (fs.amount >= bestFullAmt) {
                        bestFullAmt = fs.amount;
                        bestFull = s;
                    }
                    if (bestAnyPartial == null) bestAnyPartial = s;
                } else {
                    if (fallback == null) fallback = s;
                }
            }
        }
        if (exactMatch != null) return exactMatch;
        if (bestSmallFit != null) return bestSmallFit;
        if (bestFull != null) return bestFull;
        return bestAnyPartial != null ? bestAnyPartial : fallback;
    }

    /**
     * Finds an empty fluid container slot in player inventory compatible with {@code targetFluid}
     * (strongly preferring IC2 Universal Fluid Cells / IFluidContainerItem so partial mB amounts work cleanly).
     */
    public static Slot findPlayerSlotWithEmptyContainer(ContainerSlotAdapter slots, FluidStack targetFluid) {
        if (targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return null;
        Slot partial = null;
        Slot exact1000 = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (!canContainerAcceptFluid(st, targetFluid)) continue;
            if (!hasInventoryRoomForDrainResult(slots, s, targetFluid)) continue;
            if (ItemKeyAdapter.isPartialFluidContainer(st)) {
                if (partial == null) partial = s;
            } else {
                if (exact1000 == null) exact1000 = s;
            }
        }
        return partial != null ? partial : exact1000;
    }

    /** Backwards-compatible overload when only mB amount is known. */
    public static Slot findPlayerSlotWithEmptyContainer(ContainerSlotAdapter slots, int availableMb) {
        Slot partial = null;
        Slot exact1000 = null;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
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
