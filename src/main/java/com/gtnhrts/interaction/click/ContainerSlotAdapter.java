package com.gtnhrts.interaction.click;

import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.PortableGrid;
import com.cleanroommc.modularui.widgets.slot.ModularSlot;
import com.gtnewhorizons.modularui.api.forge.SlotItemHandler;
import com.gtnewhorizons.modularui.common.internal.wrapper.BaseSlot;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.inventory.ContainerPlayer;
import net.minecraft.inventory.ContainerWorkbench;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.inventory.Slot;
import net.minecraft.inventory.SlotCrafting;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 将当前打开的 MC 1.7.10 {@link Container}（原版熔炉、工作台、匠魂工作站、
 * 格雷科技 ModularUI 1 BaseSlot 与 ModularUI 2 ModularSlot 单方块机器、玩家背包 2x2 或箱子）
 * 统一映射为语义化的槽位分组。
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
     * 可无头测试的纯 Java 槽位分类策略：将护甲栏、Baubles 饰品栏以及 Backhand 副手装备槽
     * 同时从 {@code playerSlots} 与 {@code nonPlayer} 机器/容器槽位中严格剔除，
     * 并将玩家主背包槽位严格限定在 {@code 0 <= slotIndex < 36} 范围内。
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

    ContainerSlotAdapter() {}

    // AE terminals also expose unrelated slots (magnet, trash, view cells, upgrades).
    // Only publish a complete, unambiguous matrix. Its inventory indices define recipe order.
    void inspectAeSlots(List<Slot> nonPlayer) {
        playerSlots.removeIf(s -> "appeng.container.slot.SlotDisabled".equals(s.getClass().getName()));
        Slot[] matrix = new Slot[9];
        Slot result = null;
        for (Slot s : nonPlayer) {
            String type = s.getClass().getName();
            if ("appeng.container.slot.SlotCraftingMatrix".equals(type)) {
                int index = s.getSlotIndex();
                if (index < 0 || index >= matrix.length || matrix[index] != null) return;
                matrix[index] = s;
            } else if ("appeng.container.slot.SlotCraftingTerm".equals(type)) {
                if (result != null) return;
                result = s;
            }
        }
        if (result == null) return;
        for (Slot s : matrix) if (s == null) return;
        java.util.Collections.addAll(craftGridSlots, matrix);
        craftResultSlot = result;
    }

    // Only the tile's material slots are writable. Never expose a grinding ball, axe, shears or
    // capacitor as a material, output or spare storage slot, even when a GUI reorders the slots.
    public static Slot[] enderIoWindow(Container container, WorldStation station, TileEntity tile) {
        var machine = EnderIoMachine.forTile(tile);
        if (station == null || station.type != StationType.ENDER_IO || machine == null
                || !machine.id.equals(station.machineId) || tile.isInvalid() || container == null
                || !machine.containerClass.equals(container.getClass().getName())
                || !(tile instanceof IInventory inventory)) return null;
        return enderIoSlots(container, inventory, machine);
    }

    public static Slot[] enderIoSlots(Container container, IInventory tile, EnderIoMachine machine) {
        var slots = new Slot[machine.firstOutput + machine.outputs];
        for (Object value : container.inventorySlots) {
            if (!(value instanceof Slot slot) || slot.inventory != tile) continue;
            int i = slot.getSlotIndex();
            if (i < 0 || i >= slots.length) continue;
            if (slots[i] != null || slot.slotNumber < 0 || slot.slotNumber >= container.inventorySlots.size()
                    || container.inventorySlots.get(slot.slotNumber) != slot) return null;
            slots[i] = slot;
        }
        for (var slot : slots) if (slot == null) return null;
        return slots;
    }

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

        // 同种原料或空位都先用主背包，避免自动合成来回搬动快捷栏工具。
        adapter.playerSlots.sort(Comparator.comparingInt(s -> s.getSlotIndex() < 9 ? 1 : 0));

        if (station != null && station.isPortableGrid()) {
            var grid = PortableGrid.at(station.pos);
            if (grid.matchesWindow(container.getClass().getName())) adapter.bindPortable(container, grid);
            return adapter; // Never fall through to generic adjacent chest detection.
        }
        if (PortableGrid.BAG_WINDOW.equals(container.getClass().getName())) {
            for (Slot slot : nonPlayer) if (isCountableStorageSlot(slot)) adapter.storageSlots.add(slot);
            return adapter;
        }

        // 主控上的树苗、烙印等专用槽不能回退成普通箱槽。以实际窗口为准，避免旧扫描位置指向另一台设备。
        if (te != null && GtMachineInspector.usesSeparatePorts(te)
                || container instanceof com.cleanroommc.modularui.screen.ModularContainer mui
                && mui.getGuiData() instanceof com.cleanroommc.modularui.factory.PosGuiData data
                && GtMachineInspector.usesSeparatePorts(data.getTileEntity())) return adapter;

        if ((station != null && station.type == StationType.ENDER_IO) || EnderIoMachine.forTile(te) != null) {
            var slots = enderIoWindow(container, station, te);
            if (slots != null) {
                var machine = EnderIoMachine.forId(station.machineId);
                for (int i = 0; i < machine.inputs; i++) adapter.machineInputSlots.add(slots[i]);
                for (int i = machine.firstOutput; i < slots.length; i++) adapter.machineOutputSlots.add(slots[i]);
            }
            return adapter;
        }

        if (UnifiedStorageBridge.isAe2MonitorableContainer(container)) {
            adapter.inspectAeSlots(nonPlayer);
            return adapter;
        }
        if (station != null && station.isAeCraftingStation()) return adapter;

        // 1. 玩家自身背包 2x2 容器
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

        // 2. 原版工作台或匠魂工作站（包含匠魂工作站在 GUI 侧边直接暴露的相邻箱子槽位！）
        if (container instanceof ContainerWorkbench
                || (station != null && station.type == StationType.CRAFTING_STATION)
                || hasCraftingResultSlot(nonPlayer)) {
            for (Slot s : nonPlayer) {
                if (s instanceof SlotCrafting) {
                    adapter.craftResultSlot = s;
                } else if (s.inventory instanceof InventoryCrafting) {
                    adapter.craftGridSlots.add(s);
                } else if (!isPhantomOrDisabledSlot(s)) {
                    // 匠魂工作站会在同一个 GUI 窗口内直接映射出相邻箱子的物品槽位！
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

        // 3. 原版熔炉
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

        // 3b. 铁路（Railcraft）焦炉（0=输入槽，1=输出槽，2=液体满桶输出，3=空桶输入）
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

        // 储罐的 GUI 顺序不保证和库存索引一致。展示槽不是实物，不能用作提取或寄存。
        if (UnifiedStorageBridge.isGtDigitalTank(te)) {
            for (Slot slot : nonPlayer) {
                if (GtStorageTank.isContainerSlot(slot.getSlotIndex()) && !isPhantomOrDisabledSlot(slot)) {
                    adapter.storageSlots.add(slot);
                }
            }
            adapter.storageSlots.sort(Comparator.comparingInt(Slot::getSlotIndex));
            return adapter;
        }

        // 4. GT5u 单方块机器或多方块输入/输出总线（兼容 ModularUI 1 BaseSlot 与 ModularUI 2 ModularSlot）
        if (te != null) {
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

        // 5. 普通储物箱 / 通用容器
        for (Slot s : nonPlayer) {
            if (!isPhantomOrDisabledSlot(s)) {
                adapter.storageSlots.add(s);
            }
        }
        return adapter;
    }

    /** IronChest 的 ValidatingSlot 只附加存入过滤，拾取和拆堆沿用原版规则。 */
    public static boolean isOrdinaryStorageSlot(Slot slot) {
        return slot.getClass() == Slot.class || "cpw.mods.ironchest.ValidatingSlot".equals(slot.getClass().getName());
    }

    /**
     * 判断 {@code slot} 是否属于护甲、Baubles 饰品或副手装备槽；此类槽位必须同时排除在
     * 玩家主背包操作与非玩家机器/容器槽位之外。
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
     * 跨原版、Forge、ModularUI 1（{@code PlayerMainInvWrapper} / {@code InvWrapper}）
     * 与 ModularUI 2（{@code ModularSlot.isPlayerSlot}）统一识别玩家主背包槽位（{@code 0 <= slotIndex < 36}），
     * 严格排除护甲、饰品及副手装备槽。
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

    private static final String BAG_SLOTS = "com.darkona.adventurebackpack.inventory.";

    private void bindPortable(Container window, PortableGrid grid) {
        if (window.inventorySlots.size() < (grid.backpack() ? 100 : 46) || playerSlots.size() != 36) return;
        Slot result = window.getSlot(grid.resultSlot());
        if (!(result instanceof SlotCrafting) || result.slotNumber != grid.resultSlot()
                || grid.backpack() && !(BAG_SLOTS + "SlotCraftResult").equals(result.getClass().getName())) return;
        List<Slot> cells = new ArrayList<>(9);
        for (int i = 0; i < 9; i++) {
            int index = grid.inputSlot(i);
            Slot slot = window.getSlot(index);
            if (slot == null || slot.slotNumber != index || playerSlots.contains(slot)
                    || i > 0 && slot.inventory != cells.get(0).inventory) return;
            if (grid.backpack()) {
                Slot mirror = window.getSlot(90 + i);
                if (!(BAG_SLOTS + "SlotBackpack").equals(slot.getClass().getName())
                        || slot.getSlotIndex() != PortableGrid.bagIndex(i)
                        || mirror == null || !(BAG_SLOTS + "SlotCraftMatrix").equals(mirror.getClass().getName())
                        || mirror.getSlotIndex() != i || !(mirror.inventory instanceof InventoryCrafting)) return;
            } else if (!(slot.inventory instanceof InventoryCrafting) || slot.getSlotIndex() != i) return;
            cells.add(slot);
        }
        craftGridSlots.addAll(cells);
        craftResultSlot = result;
    }

    /** 只把可实际取走的储物格计入基地库存。 */
    public static boolean isCountableStorageSlot(Slot slot) {
        if (slot != null && slot.getClass().getName().startsWith(BAG_SLOTS))
            return (BAG_SLOTS + "SlotBackpack").equals(slot.getClass().getName())
                    && PortableGrid.storageIndex(slot.getSlotIndex());
        return slot != null && !(slot instanceof SlotCrafting)
                && !(slot.inventory instanceof InventoryCrafting)
                && !(slot.inventory instanceof net.minecraft.inventory.InventoryCraftResult)
                && !isExcludedEquipmentSlot(slot) && !isPlayerInventorySlot(slot)
                && !isGhostCircuitSlot(slot) && !isPhantomOrDisabledSlot(slot);
    }

    private static boolean hasCraftingResultSlot(List<Slot> slots) {
        for (Slot s : slots) {
            if (s instanceof SlotCrafting) return true;
        }
        return false;
    }
}
