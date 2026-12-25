package com.gtnhrts.rts.automation.storage.vanilla;

import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.automation.item.ForgeItemKeyReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

/** Read-only window/cursor projection; it never sends clicks, opens/closes screens or edits stacks. */
public final class VanillaWindowReader {
    public record WindowRead(List<WindowSlot> slots, Map<Integer, Integer> windowToStorage) {
        public WindowRead {
            if (slots == null || windowToStorage == null) throw new IllegalArgumentException("window read");
            slots = List.copyOf(slots);
            windowToStorage = Collections.unmodifiableMap(new LinkedHashMap<>(windowToStorage));
        }
    }

    public record PlayerSlotsRead(List<WindowSlot> slots, CursorView cursor) {
        public PlayerSlotsRead {
            if (slots == null || cursor == null) throw new IllegalArgumentException("player read");
            slots = List.copyOf(slots);
        }
    }

    private final ForgeItemKeyReader keys;

    public VanillaWindowReader() {
        this(new ForgeItemKeyReader());
    }

    public VanillaWindowReader(ForgeItemKeyReader keys) {
        if (keys == null) throw new IllegalArgumentException("keys");
        this.keys = keys;
    }

    public WindowRead readContainer(Container container, VanillaKind kind, long tick) {
        if (container == null || kind == null) throw new IllegalArgumentException("container/kind");
        if (tick < 0L) throw new IllegalStateException("RTS-RES-015");
        if (kind == VanillaKind.PLAYER) return new WindowRead(List.of(), Map.of());
        VanillaSlotLayouts.VanillaLayout layout = VanillaSlotLayouts.layout(kind);
        try {
            if (container.inventorySlots == null || container.inventorySlots.size() != layout.windowSlotCount()) {
                throw new IllegalStateException("RTS-RES-005");
            }
            List<WindowSlot> slots = new ArrayList<>(layout.windowSlotCount());
            for (int index = 0; index < layout.windowSlotCount(); index++) {
                Slot slot = container.inventorySlots.get(index);
                if (slot == null) throw new IllegalStateException("RTS-RES-015");
                VanillaSlotLayouts.WindowSlotSpec spec = layout.specs().get(index);
                slots.add(windowSlot(index, spec.role(), slot.getStack(), spec.maxStack()));
            }
            LinkedHashMap<Integer, Integer> windowToStorage = new LinkedHashMap<>();
            for (Map.Entry<Integer, Integer> entry : layout.storageToWindow().entrySet()) {
                if (windowToStorage.put(entry.getValue(), entry.getKey()) != null) {
                    throw new IllegalStateException("RTS-RES-005");
                }
            }
            return new WindowRead(slots, windowToStorage);
        } catch (IllegalStateException stable) {
            if (stable.getMessage() != null && stable.getMessage().matches("RTS-RES-[0-9]{3}")) throw stable;
            throw new IllegalStateException("RTS-RES-015");
        } catch (RuntimeException failure) {
            throw new IllegalStateException("RTS-RES-015");
        }
    }

    public CursorView readCursor(ItemStack stack) {
        if (stack == null) return new CursorView("", 0);
        try {
            if (stack.stackSize < 0) throw new IllegalStateException("RTS-RES-015");
            if (stack.stackSize == 0) return new CursorView("", 0);
            if (stack.getItem() == null || stack.stackSize > stack.getMaxStackSize()) {
                throw new IllegalStateException("RTS-RES-015");
            }
            Optional<ItemKey> key = keys.keyOf(stack);
            if (key.isEmpty()) throw new IllegalStateException("RTS-RES-015");
            return new CursorView(key.get().canonical(), stack.stackSize);
        } catch (IllegalStateException stable) {
            if (stable.getMessage() != null && stable.getMessage().matches("RTS-RES-[0-9]{3}")) throw stable;
            throw new IllegalStateException("RTS-RES-015");
        } catch (RuntimeException failure) {
            throw new IllegalStateException("RTS-RES-015");
        }
    }

    /** Reads 36 player slots and cursor independently; cursor is never inserted into the slot list. */
    public PlayerSlotsRead readPlayerSlots(IInventory inventory, ItemStack cursor, long tick) {
        if (tick < 0L) throw new IllegalStateException("RTS-RES-015");
        if (inventory == null) throw new IllegalStateException("RTS-RES-001");
        try {
            if (inventory.getSizeInventory() != 36) throw new IllegalStateException("RTS-RES-015");
            CursorView cursorView = readCursor(cursor);
            List<WindowSlot> slots = new ArrayList<>(36);
            for (int i = 0; i < 36; i++) {
                SlotRole role = i < 9 ? SlotRole.HOTBAR : SlotRole.PLAYER;
                slots.add(windowSlot(i, role, inventory.getStackInSlot(i), VanillaSlotLayouts.ITEM_CAPACITY));
            }
            return new PlayerSlotsRead(slots, cursorView);
        } catch (IllegalStateException stable) {
            if (stable.getMessage() != null && stable.getMessage().matches("RTS-RES-[0-9]{3}")) throw stable;
            throw new IllegalStateException("RTS-RES-015");
        } catch (RuntimeException failure) {
            throw new IllegalStateException("RTS-RES-001");
        }
    }

    private WindowSlot windowSlot(int index, SlotRole role, ItemStack stack, int emptyMax) {
        try {
            if (stack == null || stack.stackSize == 0) {
                return new WindowSlot(index, role, "", 0, emptyMax);
            }
            if (stack.stackSize < 0 || stack.getItem() == null) throw new IllegalStateException("RTS-RES-015");
            int max = stack.getMaxStackSize();
            if (max <= 0 || stack.stackSize > max) throw new IllegalStateException("RTS-RES-015");
            Optional<ItemKey> key = keys.keyOf(stack);
            if (key.isEmpty()) throw new IllegalStateException("RTS-RES-015");
            return new WindowSlot(index, role, key.get().canonical(), stack.stackSize, max);
        } catch (IllegalStateException stable) {
            if (stable.getMessage() != null && stable.getMessage().matches("RTS-RES-[0-9]{3}")) throw stable;
            throw new IllegalStateException("RTS-RES-015");
        } catch (RuntimeException failure) {
            throw new IllegalStateException("RTS-RES-015");
        }
    }
}
