package com.gtnhrts.execution.gui;

import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import com.cleanroommc.modularui.widgets.slot.ModularSlot;
import com.gtnewhorizons.modularui.api.forge.SlotItemHandler;
import com.gtnewhorizons.modularui.common.internal.wrapper.BaseSlot;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.inventory.ContainerPlayer;
import net.minecraft.inventory.ContainerWorkbench;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.inventory.Slot;
import net.minecraft.inventory.SlotCrafting;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Maps an open 1.7.10 {@link Container} (Vanilla Furnace, Workbench, Tinkers' Crafting Station,
 * GregTech ModularUI 1 BaseSlot &amp; ModularUI 2 ModularSlot singleblock machines, Player 2x2, or Chest)
 * into semantic slot groups.
 */
public final class ContainerSlotAdapter {
    public final List<Slot> playerSlots = new ArrayList<>();
    public final List<Slot> machineInputSlots = new ArrayList<>();
    public final List<Slot> machineOutputSlots = new ArrayList<>();
    public final List<Slot> storageSlots = new ArrayList<>();
    public final List<Slot> craftGridSlots = new ArrayList<>();
    public Slot fuelSlot;
    public Slot fluidContainerInSlot;
    public Slot fluidContainerOutSlot;
    public Slot craftResultSlot;
    public Slot circuitSlot;
    public Slot specialSlot;

    /**
     * Pure-Java headless-testable slot classification policy excluding Armor, Baubles, and Offhand
     * equipment slots from both {@code playerSlots} and {@code nonPlayer} machine/storage slots,
     * and restricting player inventory slots strictly to {@code 0 <= slotIndex < 36}.
     */
    public static final class SlotClassificationPolicy {
        private SlotClassificationPolicy() {}

        public static boolean isPlayerMainInventoryIndex(int slotIndex) {
            return slotIndex >= 0 && slotIndex < 36;
        }

        public static boolean isExcludedEquipmentClassName(String className) {
            if (className == null || className.isEmpty()) return false;
            return className.contains("PlayerArmor")
                    || className.contains("SlotArmor")
                    || className.contains("Armor")
                    || className.contains("Bauble")
                    || className.contains("Offhand");
        }

        public static boolean isExcludedEquipmentSlot(boolean isInventoryPlayer,
                                                      int slotIndex,
                                                      String slotClassName,
                                                      String inventoryClassName,
                                                      String handlerClassName) {
            if (isInventoryPlayer && !isPlayerMainInventoryIndex(slotIndex)) {
                return true;
            }
            return isExcludedEquipmentClassName(slotClassName)
                    || isExcludedEquipmentClassName(inventoryClassName)
                    || isExcludedEquipmentClassName(handlerClassName);
        }

        public static boolean isPlayerMainInventorySlot(boolean isInventoryPlayer,
                                                        boolean isModularPlayerSlot,
                                                        int slotIndex,
                                                        String slotClassName,
                                                        String inventoryClassName,
                                                        String handlerClassName) {
            if (isExcludedEquipmentSlot(isInventoryPlayer, slotIndex, slotClassName, inventoryClassName, handlerClassName)) {
                return false;
            }
            if (!isPlayerMainInventoryIndex(slotIndex)) {
                return false;
            }
            if (isInventoryPlayer || isModularPlayerSlot) {
                return true;
            }
            if (handlerClassName != null && !handlerClassName.isEmpty()) {
                return handlerClassName.contains("PlayerMainInv") || handlerClassName.contains("PlayerInv");
            }
            return false;
        }
    }

    private ContainerSlotAdapter() {}

    public static ContainerSlotAdapter inspect(Container container, WorldStation station, TileEntity te) {
        ContainerSlotAdapter adapter = new ContainerSlotAdapter();
        if (container == null || container.inventorySlots == null) return adapter;

        List<Slot> nonPlayer = new ArrayList<>();
        for (Object obj : container.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot slot = (Slot) obj;
            if (isExcludedEquipmentSlot(slot)) {
                continue;
            }
            if (isPlayerInventorySlot(slot)) {
                adapter.playerSlots.add(slot);
            } else {
                nonPlayer.add(slot);
            }
        }

        // 1. Player 2x2 inventory container
        if (container instanceof ContainerPlayer) {
            for (Slot s : nonPlayer) {
                if (s instanceof SlotCrafting) {
                    adapter.craftResultSlot = s;
                } else if (s.inventory instanceof InventoryCrafting) {
                    adapter.craftGridSlots.add(s);
                }
            }
            adapter.craftGridSlots.sort(Comparator.comparingInt(Slot::getSlotIndex));
            return adapter;
        }

        // 2. Vanilla Workbench or Tinkers' Construct Crafting Station (including adjacent chest side-inventory slots!)
        if (container instanceof ContainerWorkbench
                || (station != null && station.type == StationType.CRAFTING_STATION)
                || hasCraftingResultSlot(nonPlayer)) {
            for (Slot s : nonPlayer) {
                if (s instanceof SlotCrafting) {
                    adapter.craftResultSlot = s;
                } else if (s.inventory instanceof InventoryCrafting) {
                    adapter.craftGridSlots.add(s);
                } else if (!isPhantomOrDisabledSlot(s)) {
                    // Tinkers' Construct Crafting Station exposes adjacent chest slots right inside the GUI!
                    adapter.storageSlots.add(s);
                }
            }
            if (adapter.craftGridSlots.isEmpty() && adapter.craftResultSlot != null) {
                for (Slot s : nonPlayer) {
                    if (s != adapter.craftResultSlot && adapter.craftGridSlots.size() < 9) {
                        adapter.craftGridSlots.add(s);
                        adapter.storageSlots.remove(s);
                    }
                }
            }
            adapter.craftGridSlots.sort(Comparator.comparingInt(s -> s.slotNumber));
            return adapter;
        }

        // 3. Vanilla Furnace
        if (container instanceof ContainerFurnace
                || (station != null && station.type == StationType.VANILLA_FURNACE)) {
            for (Slot s : nonPlayer) {
                int idx = s.getSlotIndex();
                if (idx == 0) {
                    adapter.machineInputSlots.add(s);
                } else if (idx == 1) {
                    adapter.fuelSlot = s;
                } else if (idx == 2) {
                    adapter.machineOutputSlots.add(s);
                }
            }
            return adapter;
        }

        // 3b. Railcraft Coke Oven (0=input, 1=output, 2=liquid out, 3=liquid in)
        if (container.getClass().getName().endsWith("ContainerCokeOven")
                || (station != null && station.type == StationType.RAILCRAFT_COKE_OVEN)) {
            for (Slot s : nonPlayer) {
                int idx = s.getSlotIndex();
                if (idx == 0) {
                    adapter.machineInputSlots.add(s);
                } else if (idx == 1) {
                    adapter.machineOutputSlots.add(s);
                } else if (idx == 2) {
                    adapter.fluidContainerOutSlot = s;
                } else if (idx == 3) {
                    adapter.fluidContainerInSlot = s;
                }
            }
            return adapter;
        }

        // 4. GregTech 5u Singleblock Machine OR Multiblock Input/Output Bus (ModularUI 1 BaseSlot & ModularUI 2 ModularSlot)
        if ((station != null && (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.GT_MULTIBLOCK))
                || GtMachineInspector.inspectSlotLayout(te) != null) {
            GtMachineInspector.SlotLayout layout = GtMachineInspector.inspectSlotLayout(te);
            if (layout != null) {
                for (Slot s : nonPlayer) {
                    if (isGhostCircuitSlot(s)) {
                        adapter.circuitSlot = s;
                        continue;
                    }
                    int invIdx = s.getSlotIndex();
                    if (layout.circuitSlot >= 0 && invIdx == layout.circuitSlot) {
                        adapter.circuitSlot = s;
                        continue;
                    }
                    if (isPhantomOrDisabledSlot(s)) {
                        continue;
                    }
                    if (layout.specialSlot >= 0 && invIdx == layout.specialSlot) {
                        adapter.specialSlot = s;
                        continue;
                    }
                    if (layout.isInputSlot(invIdx)) {
                        adapter.machineInputSlots.add(s);
                    } else if (layout.isOutputSlot(invIdx)) {
                        adapter.machineOutputSlots.add(s);
                    }
                }
                adapter.machineInputSlots.sort(Comparator.comparingInt(Slot::getSlotIndex));
                adapter.machineOutputSlots.sort(Comparator.comparingInt(Slot::getSlotIndex));
                return adapter;
            }
        }

        // 5. Storage / generic container
        for (Slot s : nonPlayer) {
            if (!isPhantomOrDisabledSlot(s)) {
                adapter.storageSlots.add(s);
            }
        }
        return adapter;
    }

    /**
     * Returns true if {@code slot} is an Armor, Bauble, or Offhand equipment slot that must be excluded
     * from both player main-inventory operations and non-player container slots.
     */
    public static boolean isExcludedEquipmentSlot(Slot slot) {
        if (slot == null) return false;
        boolean isInvPlayer = isUnderlyingInventoryPlayer(slot);
        int slotIdx = slot.getSlotIndex();
        String slotCls = resolveSlotClassNames(slot);
        String invCls = slot.inventory != null ? slot.inventory.getClass().getName() : "";
        String handlerCls = resolveHandlerClassName(slot);
        return SlotClassificationPolicy.isExcludedEquipmentSlot(
                isInvPlayer, slotIdx, slotCls, invCls, handlerCls);
    }

    /**
     * Detects player main-inventory slots ({@code 0 <= slotIndex < 36}) across Vanilla, Forge,
     * ModularUI 1 ({@code PlayerMainInvWrapper} / {@code InvWrapper}), and ModularUI 2 ({@code ModularSlot.isPlayerSlot}),
     * strictly excluding Armor, Baubles, and Offhand equipment slots.
     */
    public static boolean isPlayerInventorySlot(Slot slot) {
        if (slot == null) return false;
        boolean isInvPlayer = isUnderlyingInventoryPlayer(slot);
        boolean isModularPlayer = false;
        try {
            if (ModularSlot.isPlayerSlot(slot)) {
                isModularPlayer = true;
            }
        } catch (LinkageError | RuntimeException ignored) {}
        int slotIdx = slot.getSlotIndex();
        String slotCls = resolveSlotClassNames(slot);
        String invCls = slot.inventory != null ? slot.inventory.getClass().getName() : "";
        String handlerCls = resolveHandlerClassName(slot);
        return SlotClassificationPolicy.isPlayerMainInventorySlot(
                isInvPlayer, isModularPlayer, slotIdx, slotCls, invCls, handlerCls);
    }

    private static boolean isUnderlyingInventoryPlayer(Slot slot) {
        if (slot.inventory instanceof InventoryPlayer) {
            return true;
        }
        try {
            if (slot instanceof SlotItemHandler) {
                Object handler = ((SlotItemHandler) slot).getItemHandler();
                if (handler instanceof com.gtnewhorizons.modularui.api.forge.InvWrapper) {
                    if (((com.gtnewhorizons.modularui.api.forge.InvWrapper) handler).getInv() instanceof InventoryPlayer) {
                        return true;
                    }
                }
            }
        } catch (LinkageError | RuntimeException ignored) {}
        return false;
    }

    private static String resolveSlotClassNames(Slot slot) {
        Class<?> c = slot.getClass();
        String first = c.getName();
        Class<?> sup = c.getSuperclass();
        if (sup == null || sup == Slot.class || sup == Object.class) {
            return first;
        }
        StringBuilder sb = new StringBuilder(first);
        while (sup != null && sup != Slot.class && sup != Object.class) {
            sb.append('|').append(sup.getName());
            sup = sup.getSuperclass();
        }
        return sb.toString();
    }

    private static String resolveHandlerClassName(Slot slot) {
        try {
            if (slot instanceof ModularSlot) {
                ModularSlot ms = (ModularSlot) slot;
                Object handler = ms.getItemHandler();
                Object sh = ms.getSyncHandler();
                if (handler != null && sh != null) {
                    return handler.getClass().getName() + "|" + sh.getClass().getName();
                }
                if (handler != null) return handler.getClass().getName();
                if (sh != null) return sh.getClass().getName();
            }
            if (slot instanceof com.cleanroommc.modularui.utils.item.SlotItemHandler) {
                Object handler = ((com.cleanroommc.modularui.utils.item.SlotItemHandler) slot).getItemHandler();
                if (handler != null) return handler.getClass().getName();
            }
        } catch (LinkageError | RuntimeException ignored) {}

        try {
            if (slot instanceof SlotItemHandler) {
                Object handler = ((SlotItemHandler) slot).getItemHandler();
                if (handler != null) return handler.getClass().getName();
            }
        } catch (LinkageError | RuntimeException ignored) {}

        return "";
    }

    private static boolean isGhostCircuitSlot(Slot slot) {
        try {
            if (slot instanceof ModularSlot) {
                ModularSlot ms = (ModularSlot) slot;
                Object sh = ms.getSyncHandler();
                if (sh != null && sh.getClass().getSimpleName().contains("GhostCircuit")) {
                    return true;
                }
                Object handler = ms.getItemHandler();
                if (handler != null && handler.getClass().getSimpleName().contains("GhostCircuit")) {
                    return true;
                }
            }
            if (slot instanceof com.cleanroommc.modularui.utils.item.SlotItemHandler) {
                Object handler = ((com.cleanroommc.modularui.utils.item.SlotItemHandler) slot).getItemHandler();
                if (handler != null && handler.getClass().getSimpleName().contains("GhostCircuit")) {
                    return true;
                }
            }
        } catch (LinkageError | RuntimeException ignored) {}
        return false;
    }

    private static boolean isPhantomOrDisabledSlot(Slot slot) {
        try {
            if (slot instanceof ModularSlot) {
                ModularSlot ms = (ModularSlot) slot;
                return ms.isPhantom() || !ms.func_111238_b();
            }
        } catch (LinkageError | RuntimeException ignored) {}

        try {
            if (slot instanceof BaseSlot) {
                BaseSlot bs = (BaseSlot) slot;
                return bs.isPhantom() || !bs.isEnabled();
            }
        } catch (LinkageError | RuntimeException ignored) {}

        return false;
    }

    private static boolean hasCraftingResultSlot(List<Slot> slots) {
        for (Slot s : slots) {
            if (s instanceof SlotCrafting) return true;
        }
        return false;
    }
}
