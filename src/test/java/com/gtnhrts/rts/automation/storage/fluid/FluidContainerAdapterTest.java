package com.gtnhrts.rts.automation.storage.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Headless-safe adapter/observer coverage. Positive real ItemStack/NBT/bucket compat is
 * BLOCKED_MC_TEST_HARNESS (Item registry initialization under AppClassLoader, same as P030/P034).
 */
final class FluidContainerAdapterTest {
    private static final StorageId STORAGE = new StorageId("fluid:adapter");
    private static final SlotRef SLOT = new SlotRef(STORAGE, 0);

    @Test
    void nullEmptyStackAndUnknownBridgeReadingNeverInventFluidEntity() {
        FluidContainerAdapter adapter = new FluidContainerAdapter();
        assertTrue(adapter.adapt(SLOT, null, 1L).isEmpty());
        FluidContainerBridge bridge = new FluidContainerBridge();
        FluidContainerBridge.ContainerReading missing = bridge.readContainer(null);
        assertFalse(missing.known());
        assertEquals("RTS-RES-003", missing.code());
        assertEquals(FluidContainerKind.UNKNOWN, missing.kind());
        assertFalse(bridge.readTankObject(null).known());
        assertEquals("RTS-RES-003", bridge.readTankObject(null).code());
        assertTrue(adapter.adapt(SLOT, null, 0L).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> adapter.adapt(null, null, 1L));
        assertThrows(IllegalArgumentException.class, () -> adapter.adapt(SLOT, null, -1L));
    }

    @Test
    void observerRejectsDuplicatePhysicalSlotAs010AndReturnsImmutableListForEmptySamples() {
        FluidContainerObserver observer = new FluidContainerObserver(new FluidContainerAdapter());
        assertTrue(observer.observe(STORAGE, List.of(), 1L).isEmpty());
        assertTrue(observer.observe(STORAGE, List.of(
                new FluidContainerObserver.SlotSample(2, null),
                new FluidContainerObserver.SlotSample(0, null)), 1L).isEmpty());
        IllegalArgumentException duplicate = assertThrows(IllegalArgumentException.class,
                () -> observer.observe(STORAGE, List.of(
                        new FluidContainerObserver.SlotSample(1, null),
                        new FluidContainerObserver.SlotSample(1, null)), 1L));
        assertEquals("RTS-RES-010", duplicate.getMessage());
        assertThrows(IllegalArgumentException.class, () -> new FluidContainerObserver.SlotSample(-1, null));
        assertThrows(IllegalArgumentException.class, () -> observer.observe(null, List.of(), 1L));
        assertThrows(IllegalArgumentException.class, () -> observer.observe(STORAGE, null, 1L));
        assertThrows(IllegalArgumentException.class, () -> observer.observe(STORAGE, List.of(), -1L));
    }

    @Test
    void observerNeverAddsCursorOrEmptyContainerAsFluidStock() {
        FluidContainerObserver observer = new FluidContainerObserver(new FluidContainerAdapter());
        var entities = observer.observe(STORAGE, List.of(new FluidContainerObserver.SlotSample(3, null)), 50L);
        assertTrue(entities.isEmpty(), "empty/cursor placeholder is not an occupied fluid entity");
        assertThrows(UnsupportedOperationException.class, () -> entities.clear());
    }
}
