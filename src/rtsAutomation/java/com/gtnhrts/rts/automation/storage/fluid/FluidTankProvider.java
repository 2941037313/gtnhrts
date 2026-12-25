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
import java.util.List;

/** Read-only provider for one already-loaded tank object; providerId is frozen fluid.tank. */
public final class FluidTankProvider implements StorageProvider {
    public static final String PROVIDER_ID = "fluid.tank";
    private final StorageId storageId;
    private final SlotRef slot;
    private final Object tank;
    private final FluidContainerBridge bridge;
    private long revision;

    public FluidTankProvider(StorageId storageId, SlotRef slot, Object tank, FluidContainerBridge bridge) {
        if (storageId == null || slot == null || !slot.storageId().equals(storageId) || bridge == null) {
            throw new IllegalArgumentException("provider binding");
        }
        this.storageId = storageId;
        this.slot = slot;
        this.tank = tank;
        this.bridge = bridge;
    }

    public FluidTankProvider(StorageId storageId, SlotRef slot, Object tank) {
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

    @Override
    public synchronized StorageSnapshot read(StorageRef ref, long tick) {
        long next = revision == Long.MAX_VALUE ? revision : revision + 1L;
        revision = next;
        if (!supports(ref) || tick < 0L) {
            return unknown(tick, next, tick < 0L ? "RTS-RES-015" : "RTS-RES-003");
        }
        FluidContainerBridge.TankReading reading;
        try {
            reading = bridge.readTankObject(tank);
        } catch (RuntimeException failure) {
            reading = new FluidContainerBridge.TankReading(null, 0L, 0L, "RTS-RES-003");
        }
        if (reading == null || !reading.known()) {
            return unknown(tick, next, "RTS-RES-015".equals(reading == null ? null : reading.code())
                    ? "RTS-RES-015" : "RTS-RES-003");
        }
        if (reading.capacityMb() <= 0L || reading.capacityMb() > Integer.MAX_VALUE
                || reading.amountMb() < 0L || reading.amountMb() > reading.capacityMb()) {
            return unknown(tick, next, "RTS-RES-015");
        }
        List<StorageEntry> entries = reading.amountMb() == 0L || reading.fluid() == null ? List.of()
                : List.of(new StorageEntry(slot, reading.fluid(), reading.amountMb(), Unit.MB,
                        (int) reading.capacityMb(), Confidence.OBSERVED, tick));
        return new StorageSnapshot(storageId, tick, next, Source.MACHINE, Confidence.OBSERVED, entries, List.of());
    }

    private StorageSnapshot unknown(long tick, long rev, String code) {
        return new StorageSnapshot(storageId, Math.max(0L, tick), rev, Source.MACHINE, Confidence.UNKNOWN,
                List.of(), List.of(code));
    }
}
