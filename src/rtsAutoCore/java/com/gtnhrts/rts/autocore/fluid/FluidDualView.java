package com.gtnhrts.rts.autocore.fluid;

import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Pure projection: the caller selects exactly one view per ledger snapshot; slots are never double-counted. */
public final class FluidDualView {
    public static final String DUAL_OCCUPANCY = "RTS-RES-010";
    public static final String OVERFLOW = "RTS-RES-015";

    private FluidDualView() {
    }

    public static List<StorageEntry> project(List<FluidEntity> entities, FluidViewMode mode,
            StorageId storageId, long observedAt) {
        if (entities == null || mode == null || storageId == null) throw new IllegalArgumentException("projection input");
        if (observedAt < 0L) throw new IllegalArgumentException("observedAt");
        Map<Integer, FluidEntity> byPhysicalSlot = new HashMap<>();
        List<FluidEntity> ordered = new ArrayList<>();
        for (FluidEntity entity : entities) {
            if (entity == null) throw new IllegalArgumentException("entity");
            if (byPhysicalSlot.put(entity.slot().index(), entity) != null) {
                throw new IllegalArgumentException(DUAL_OCCUPANCY);
            }
            ordered.add(entity);
        }
        ordered.sort(java.util.Comparator.comparingInt(e -> e.slot().index()));
        List<StorageEntry> result = new ArrayList<>();
        for (FluidEntity entity : ordered) {
            SlotRef slot = new SlotRef(storageId, entity.slot().index());
            if (mode == FluidViewMode.ITEM) {
                if (entity.containerItem() == null) continue;
                result.add(new StorageEntry(slot, entity.containerItem(), (long) entity.containerCount(),
                        Unit.COUNT, entity.containerCount(), entity.confidence(), observedAt));
            } else {
                long totalMb;
                long totalCapacity;
                try {
                    totalMb = entity.totalFluidMb();
                    totalCapacity = entity.totalCapacityMb();
                } catch (ArithmeticException overflow) {
                    throw new IllegalArgumentException(OVERFLOW);
                }
                if (totalMb == 0L || entity.fluid() == null) continue;
                if (totalCapacity > Integer.MAX_VALUE) throw new IllegalArgumentException(OVERFLOW);
                result.add(new StorageEntry(slot, entity.fluid(), totalMb, Unit.MB,
                        (int) totalCapacity, entity.confidence(), observedAt));
            }
        }
        return List.copyOf(result);
    }

    public static SlotRef sourceSlotForFluid(FluidEntity entity) {
        if (entity == null) throw new IllegalArgumentException("entity");
        return entity.slot();
    }
}
