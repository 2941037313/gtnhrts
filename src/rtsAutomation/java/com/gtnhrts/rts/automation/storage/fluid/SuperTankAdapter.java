package com.gtnhrts.rts.automation.storage.fluid;

import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.fluid.SuperTankState;
import java.util.List;
import java.util.Optional;

/** Read-only super-tank adapter; single-fluid state or UNKNOWN with no entries. providerId fluid.super_tank. */
public final class SuperTankAdapter implements StorageProvider {
    public static final String PROVIDER_ID = "fluid.super_tank";
    private final StorageId storageId;
    private final SlotRef slot;
    private final Object tank;
    private final FluidContainerBridge bridge;
    private long revision;

    public SuperTankAdapter(StorageId storageId, SlotRef slot, Object tank, FluidContainerBridge bridge) {
        if (storageId == null || slot == null || !slot.storageId().equals(storageId) || bridge == null) {
            throw new IllegalArgumentException("tank binding");
        }
        this.storageId = storageId;
        this.slot = slot;
        this.tank = tank;
        this.bridge = bridge;
    }

    public SuperTankAdapter(StorageId storageId, SlotRef slot, Object tank) {
        this(storageId, slot, tank, new FluidContainerBridge());
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public boolean supports(StorageRef ref) {
        return ref != null && storageId.equals(ref.id()) && PROVIDER_ID.equals(ref.providerId());
    }

    public synchronized Optional<SuperTankState> state(long tick) {
        if (tick < 0L) return Optional.empty();
        FluidContainerBridge.TankReading read = readTank();
        if (read == null || !read.known() || read.capacityMb() <= 0L
                || read.amountMb() < 0L || read.amountMb() > read.capacityMb()) return Optional.empty();
        try {
            return Optional.of(new SuperTankState(storageId, slot, read.fluid(), read.amountMb(),
                    read.capacityMb(), tick, Confidence.OBSERVED));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    @Override
    public synchronized StorageSnapshot read(StorageRef ref, long tick) {
        long next = revision == Long.MAX_VALUE ? revision : revision + 1L;
        revision = next;
        if (!supports(ref) || tick < 0L) {
            return unknown(tick, next, tick < 0L ? "RTS-RES-015" : "RTS-RES-003");
        }
        FluidContainerBridge.TankReading reading = readTank();
        if (reading == null || !reading.known()) {
            return unknown(tick, next, "RTS-RES-015".equals(reading == null ? null : reading.code())
                    ? "RTS-RES-015" : "RTS-RES-003");
        }
        Optional<SuperTankState> state;
        try {
            state = Optional.of(new SuperTankState(storageId, slot, reading.fluid(), reading.amountMb(),
                    reading.capacityMb(), tick, Confidence.OBSERVED));
        } catch (IllegalArgumentException invalid) {
            state = Optional.empty();
        }
        if (state.isEmpty()) return unknown(tick, next, "RTS-RES-003");
        SuperTankState value = state.get();
        if (value.capacityMb() > Integer.MAX_VALUE || value.amountMb() > Integer.MAX_VALUE) {
            return unknown(tick, next, "RTS-RES-015");
        }
        List<StorageEntry> entries = value.amountMb() == 0L ? List.of()
                : List.of(new StorageEntry(slot, value.fluid(), value.amountMb(), Unit.MB,
                        (int) value.capacityMb(), Confidence.OBSERVED, tick));
        return new StorageSnapshot(storageId, tick, next, Source.MACHINE, Confidence.OBSERVED, entries, List.of());
    }

    private StorageSnapshot unknown(long tick, long rev, String code) {
        return new StorageSnapshot(storageId, Math.max(0L, tick), rev, Source.MACHINE, Confidence.UNKNOWN,
                List.of(), List.of(code));
    }

    private FluidContainerBridge.TankReading readTank() {
        try {
            return bridge.readTankObject(tank);
        } catch (RuntimeException unavailable) {
            return new FluidContainerBridge.TankReading(null, 0L, 0L, "RTS-RES-003");
        }
    }
}
