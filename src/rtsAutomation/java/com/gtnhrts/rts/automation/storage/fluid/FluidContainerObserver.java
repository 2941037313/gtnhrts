package com.gtnhrts.rts.automation.storage.fluid;

import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.fluid.FluidEntity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.item.ItemStack;

/** Observes explicit P034 raw slot samples and returns immutable entities; no cursor is added to stock. */
public final class FluidContainerObserver {
    public record SlotSample(int index, ItemStack stack) {
        public SlotSample {
            if (index < 0) throw new IllegalArgumentException("index");
        }
    }

    private final FluidContainerAdapter adapter;

    public FluidContainerObserver(FluidContainerAdapter adapter) {
        if (adapter == null) throw new IllegalArgumentException("adapter");
        this.adapter = adapter;
    }

    public List<FluidEntity> observe(StorageId storageId, List<SlotSample> samples, long tick) {
        if (storageId == null || samples == null || tick < 0L) throw new IllegalArgumentException("observe input");
        List<SlotSample> ordered = new ArrayList<>(samples);
        Set<Integer> seen = new HashSet<>();
        for (SlotSample sample : ordered) {
            if (sample == null || !seen.add(sample.index())) {
                throw new IllegalArgumentException("RTS-RES-010");
            }
        }
        ordered.sort(Comparator.comparingInt(SlotSample::index));
        List<FluidEntity> result = new ArrayList<>();
        for (SlotSample sample : ordered) {
            adapter.adapt(new SlotRef(storageId, sample.index()), sample.stack(), tick).ifPresent(result::add);
        }
        return List.copyOf(result);
    }
}
