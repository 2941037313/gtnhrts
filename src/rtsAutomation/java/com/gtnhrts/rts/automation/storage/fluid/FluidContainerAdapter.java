package com.gtnhrts.rts.automation.storage.fluid;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.autocore.fluid.FluidEntity;
import java.util.Optional;
import net.minecraft.item.ItemStack;

/** Main-thread read-only ItemStack to FluidEntity adapter; uncertain containers yield empty Optional. */
public final class FluidContainerAdapter {
    private final FluidContainerBridge bridge;

    public FluidContainerAdapter(FluidContainerBridge bridge) {
        if (bridge == null) throw new IllegalArgumentException("bridge");
        this.bridge = bridge;
    }

    public FluidContainerAdapter() {
        this(new FluidContainerBridge());
    }

    public Optional<FluidEntity> adapt(SlotRef slot, ItemStack stack, long tick) {
        if (slot == null || tick < 0L) throw new IllegalArgumentException("slot/tick");
        if (stack == null || stack.stackSize <= 0) return Optional.empty();
        FluidContainerBridge.ContainerReading read = bridge.readContainer(stack);
        if (!read.known()) return Optional.empty();
        return Optional.of(new FluidEntity(slot, read.kind(), read.containerItem(), stack.stackSize,
                read.fluid(), read.fluidMb(), read.capacityMb(), read.wholeUnitOnly(),
                Confidence.OBSERVED, tick));
    }
}
