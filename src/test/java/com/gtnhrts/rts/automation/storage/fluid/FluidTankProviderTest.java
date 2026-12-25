package com.gtnhrts.rts.automation.storage.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.fluid.SuperTankState;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraftforge.fluids.IFluidTank;
import org.junit.jupiter.api.Test;

/**
 * Uses a dynamic proxy of the real Forge IFluidTank interface only (no FluidStack construction or
 * Item initialization). Positive occupied-fluid reads remain blocked with real NBT/fluid registry.
 */
final class FluidTankProviderTest {
    private static final StorageId TANK_ID = new StorageId("fluid:tank:test");
    private static final SlotRef SLOT = new SlotRef(TANK_ID, -1);
    private static final StorageRef TANK_REF = new StorageRef(TANK_ID, "fluid.tank");
    private static final StorageRef SUPER_REF = new StorageRef(TANK_ID, "fluid.super_tank");

    private static IFluidTank emptyTank(int capacity, AtomicInteger capacityCalls, AtomicInteger failureAfter) {
        return (IFluidTank) Proxy.newProxyInstance(FluidTankProviderTest.class.getClassLoader(),
                new Class<?>[] {IFluidTank.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getFluid": return null;
                        case "getFluidAmount": return 0;
                        case "getCapacity":
                            if (failureAfter != null && capacityCalls.incrementAndGet() > failureAfter.get()) {
                                throw new IllegalStateException("injected raw tank failure");
                            }
                            return capacity;
                        default:
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                    }
                });
    }

    @Test
    void emptyLoadedTankIsObservedEmptyNotInventedFluidEntry() {
        FluidTankProvider provider = new FluidTankProvider(TANK_ID, SLOT, emptyTank(2500, new AtomicInteger(), null));
        assertEquals("fluid.tank", provider.providerId());
        assertTrue(provider.supports(TANK_REF));
        assertFalse(provider.supports(SUPER_REF));
        StorageSnapshot snapshot = provider.read(TANK_REF, 70L);
        assertEquals(1L, snapshot.revision());
        assertEquals(StorageId.class.cast(TANK_ID), snapshot.id());
        assertEquals(70L, snapshot.observedAt());
        assertEquals(Source.MACHINE, snapshot.source());
        assertEquals(Confidence.OBSERVED, snapshot.confidence());
        assertTrue(snapshot.entries().isEmpty());
        assertEquals(java.util.List.of(), snapshot.diagnosticCodes());
        assertEquals(2L, provider.read(TANK_REF, 71L).revision());
        assertTrue(snapshot.entries().isEmpty());
        assertEquals(Unit.MB, Unit.valueOf("MB"));
    }

    @Test
    void invalidTankCapacityYields015AndMissingTankYields003WithRevisionsStillAdvancing() {
        FluidTankProvider invalid = new FluidTankProvider(TANK_ID, SLOT,
                emptyTank(-5, new AtomicInteger(), null));
        StorageSnapshot bad = invalid.read(TANK_REF, 1L);
        assertEquals(Confidence.UNKNOWN, bad.confidence());
        assertEquals(java.util.List.of("RTS-RES-015"), bad.diagnosticCodes());
        assertTrue(bad.entries().isEmpty());
        FluidTankProvider missing = new FluidTankProvider(TANK_ID, SLOT, null);
        StorageSnapshot absent = missing.read(TANK_REF, 1L);
        assertEquals(Source.MACHINE, absent.source());
        assertEquals(Confidence.UNKNOWN, absent.confidence());
        assertEquals(java.util.List.of("RTS-RES-003"), absent.diagnosticCodes());
        assertEquals(1L, absent.revision());
        StorageSnapshot wrongRef = missing.read(towerRef("fluid.tank", "fluid:other"), 1L);
        assertEquals(java.util.List.of("RTS-RES-003"), wrongRef.diagnosticCodes());
        assertEquals(2L, wrongRef.revision());
        StorageSnapshot negativeTick = invalid.read(TANK_REF, -1L);
        assertEquals(java.util.List.of("RTS-RES-015"), negativeTick.diagnosticCodes());
        assertEquals(2L, negativeTick.revision());
    }

    @Test
    void runtimeTankFailureIsCaughtAndReturnsUnknown003WithoutLeakingExceptionText() {
        AtomicInteger calls = new AtomicInteger();
        IFluidTank tank = emptyTank(1000, calls, new AtomicInteger(1));
        FluidTankProvider provider = new FluidTankProvider(TANK_ID, SLOT, tank);
        assertEquals(Confidence.OBSERVED, provider.read(TANK_REF, 1L).confidence());
        StorageSnapshot failed = provider.read(TANK_REF, 2L);
        assertEquals(Confidence.UNKNOWN, failed.confidence());
        assertEquals(java.util.List.of("RTS-RES-003"), failed.diagnosticCodes());
        assertTrue(failed.entries().isEmpty());
        assertEquals(2L, failed.revision());
        assertFalse(failed.toString().contains("raw tank failure"));
    }

    @Test
    void superTankAdapterEmptyStateIsObservedZeroAndUnknownNeverBecomesObservedEmpty() {
        SuperTankAdapter adapter = new SuperTankAdapter(TANK_ID, SLOT,
                emptyTank(2500, new AtomicInteger(), null));
        assertEquals("fluid.super_tank", adapter.providerId());
        assertTrue(adapter.supports(SUPER_REF));
        assertFalse(adapter.supports(TANK_REF));
        Optional<SuperTankState> state = adapter.state(90L);
        assertTrue(state.isPresent());
        assertEquals(0L, state.get().amountMb());
        assertEquals(2500L, state.get().capacityMb());
        assertEquals(2500L, state.get().freeMb());
        assertEquals(Confidence.OBSERVED, state.get().confidence());
        assertTrue(state.get().fluid() == null);
        StorageSnapshot snapshot = adapter.read(SUPER_REF, 90L);
        assertEquals(1L, snapshot.revision());
        assertEquals(Confidence.OBSERVED, snapshot.confidence());
        assertTrue(snapshot.entries().isEmpty());
        assertEquals(Source.MACHINE, snapshot.source());
        assertEquals(2L, adapter.read(SUPER_REF, 91L).revision());
    }

    @Test
    void superTankUnknownMixedOrInvalidContentYieldsUnknownWithStableCode() {
        SuperTankAdapter missing = new SuperTankAdapter(TANK_ID, SLOT, null);
        assertTrue(missing.state(1L).isEmpty());
        StorageSnapshot unknown = missing.read(SUPER_REF, 1L);
        assertEquals(Confidence.UNKNOWN, unknown.confidence());
        assertEquals(java.util.List.of("RTS-RES-003"), unknown.diagnosticCodes());
        assertTrue(unknown.entries().isEmpty());
        assertEquals(1L, unknown.revision());
        SuperTankAdapter invalid = new SuperTankAdapter(TANK_ID, SLOT,
                emptyTank(-5, new AtomicInteger(), null));
        assertTrue(invalid.state(1L).isEmpty());
        StorageSnapshot bad = invalid.read(SUPER_REF, 1L);
        assertEquals(java.util.List.of("RTS-RES-015"), bad.diagnosticCodes());
        StorageSnapshot wrongProvider = missing.read(TANK_REF, 1L);
        assertEquals(java.util.List.of("RTS-RES-003"), wrongProvider.diagnosticCodes());
        assertEquals(2L, wrongProvider.revision());
        assertEquals(Confidence.UNKNOWN, missing.read(SUPER_REF, -2L).confidence());
    }

    private static StorageRef towerRef(String provider, String id) {
        return new StorageRef(new StorageId(id), provider);
    }
}
