package com.gtnhrts.rts.automation.storage.fluid;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.item.FluidKeyFactory;
import com.gtnhrts.rts.automation.item.ForgeItemKeyReader;
import com.gtnhrts.rts.automation.item.ForgeNbtReader;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.IFluidContainerItem;
import net.minecraftforge.fluids.IFluidTank;

/**
 * The only P038 class that touches Forge fluid APIs or optional mod tank probes. Read-only probes;
 * no fill/drain call is ever invoked with doFill=true. Missing/unknown data fails closed with a
 * stable RTS-RES code and no guessed fluid key.
 */
public final class FluidContainerBridge {
    public static final String UNKNOWN = "RTS-RES-003";
    public static final String INVALID = "RTS-RES-015";

    public record ContainerReading(FluidContainerKind kind, ItemKey containerItem, FluidKey fluid,
            int fluidMb, int capacityMb, boolean wholeUnitOnly, String code) {
        public boolean known() {
            return code.isEmpty();
        }
    }

    public record TankReading(FluidKey fluid, long amountMb, long capacityMb, String code) {
        public boolean known() {
            return code.isEmpty();
        }
    }

    private final ForgeItemKeyReader items = new ForgeItemKeyReader();
    private final ForgeNbtReader nbt = new ForgeNbtReader();

    public ContainerReading readContainer(ItemStack stack) {
        if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return unknownContainer();
        try {
            java.util.Optional<ItemKey> key = items.keyOf(stack);
            if (key.isEmpty()) return invalidContainer();
            FluidStack fluidStack = null;
            int capacity = 0;
            FluidContainerKind kind;
            boolean whole = false;
            if (stack.getItem() instanceof IFluidContainerItem holder) {
                fluidStack = holder.getFluid(stack);
                capacity = holder.getCapacity(stack);
                String name = key.get().itemId().toLowerCase(java.util.Locale.ROOT);
                if (name.contains("bucket")) {
                    kind = FluidContainerKind.BUCKET;
                    whole = true;
                } else if (name.contains("cell")) {
                    kind = FluidContainerKind.CELL;
                    whole = true;
                } else {
                    kind = FluidContainerKind.ITEM_CONTAINER;
                }
            } else if (FluidContainerRegistry.isFilledContainer(stack)) {
                fluidStack = FluidContainerRegistry.getFluidForFilledItem(stack);
                capacity = fluidStack == null ? 0 : fluidStack.amount;
                String name = key.get().itemId().toLowerCase(java.util.Locale.ROOT);
                kind = name.contains("cell") ? FluidContainerKind.CELL : FluidContainerKind.BUCKET;
                whole = true;
            } else if (FluidContainerRegistry.isEmptyContainer(stack)) {
                capacity = FluidContainerRegistry.getContainerCapacity(stack);
                String name = key.get().itemId().toLowerCase(java.util.Locale.ROOT);
                if (capacity <= 0) return unknownContainer();
                kind = name.contains("cell") ? FluidContainerKind.CELL : FluidContainerKind.BUCKET;
                whole = true;
            } else {
                return unknownContainer();
            }
            if (capacity <= 0) return unknownContainer();
            FluidKey fluidKey = null;
            int amount = 0;
            if (fluidStack != null) {
                java.util.Optional<FluidKey> converted = fluidKey(fluidStack);
                if (converted.isEmpty()) return unknownContainer();
                fluidKey = converted.get();
                amount = fluidStack.amount;
            }
            if (amount < 0 || amount > capacity) return invalidContainer();
            if (whole && amount > 0 && amount != capacity) return invalidContainer();
            return new ContainerReading(kind, key.get(), fluidKey, amount, capacity, whole, "");
        } catch (RuntimeException unavailable) {
            return unknownContainer();
        }
    }

    public TankReading readTankObject(Object tank) {
        if (!(tank instanceof IFluidTank fluidTank)) return unknownTank();
        try {
            FluidStack stack = fluidTank.getFluid();
            int amount = fluidTank.getFluidAmount();
            int capacity = fluidTank.getCapacity();
            if (capacity <= 0 || amount < 0 || amount > capacity) return invalidTank();
            if (stack == null || amount == 0) {
                if (amount != 0) return invalidTank();
                return new TankReading(null, 0L, capacity, "");
            }
            java.util.Optional<FluidKey> key = fluidKey(stack);
            if (key.isEmpty() || stack.amount != amount) return unknownTank();
            return new TankReading(key.get(), amount, capacity, "");
        } catch (RuntimeException unavailable) {
            return unknownTank();
        }
    }

    private java.util.Optional<FluidKey> fluidKey(FluidStack stack) {
        try {
            if (stack == null || stack.getFluid() == null) return java.util.Optional.empty();
            String name = FluidRegistry.getFluidName(stack.getFluid());
            if (name == null || name.isEmpty()) return java.util.Optional.empty();
            return java.util.Optional.of(stack.tag == null
                    ? FluidKeyFactory.fluid(name, (com.gtnhrts.rts.autocore.item.NbtNode) null)
                    : FluidKeyFactory.fluid(name, nbt.read(stack.tag)));
        } catch (RuntimeException unavailable) {
            return java.util.Optional.empty();
        }
    }

    private static ContainerReading invalidContainer() {
        return new ContainerReading(FluidContainerKind.UNKNOWN, null, null, 0, 0, false, INVALID);
    }

    private static ContainerReading unknownContainer() {
        return new ContainerReading(FluidContainerKind.UNKNOWN, null, null, 0, 0, false, UNKNOWN);
    }

    private static TankReading unknownTank() {
        return new TankReading(null, 0L, 0L, UNKNOWN);
    }

    private static TankReading invalidTank() {
        return new TankReading(null, 0L, 0L, INVALID);
    }
}
