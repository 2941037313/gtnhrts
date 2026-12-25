package com.gtnhrts.rts.automation.storage.modded;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.resource.ResourceKind;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class ModdedOptionalDependencyTest {
    private static final class Lazy {
        static { if (Boolean.getBoolean("p035.force.lazy.init")) throw new AssertionError("must not initialize"); System.setProperty("p035.lazy.initialized", "true"); }
    }
    private static final class StubLoader extends ClassLoader {
        final String mode; final AtomicInteger loads = new AtomicInteger();
        StubLoader(String mode) { super(null); this.mode = mode; }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            loads.incrementAndGet();
            if (mode.equals("ok")) return Lazy.class;
            if (mode.equals("link")) throw new LinkageError("broken-api");
            if (mode.equals("security")) throw new SecurityException("denied");
            throw new ClassNotFoundException(name);
        }
    }
    @Test void missingModIsCachedAndDoesNotProbeClassesOrProviderWork() {
        StubLoader loader = new StubLoader("ok"); AtomicInteger modChecks = new AtomicInteger(); AtomicInteger reads = new AtomicInteger();
        ModdedProbe probe = new ModdedProbe(loader, mod -> { modChecks.incrementAndGet(); return false; });
        ModdedCapability first = probe.probe(ModdedKind.DRAWER);
        assertEquals(ModdedCapability.Availability.MISSING_MOD, first.availability()); assertEquals("missingMod:StorageDrawers", first.reasonCode());
        assertEquals(first, probe.probe(ModdedKind.DRAWER)); assertEquals(1, modChecks.get()); assertEquals(0, loader.loads.get()); assertFalse(first.toString().contains("jaquadro"));
        ModdedReaders readers = new ModdedReaders() { @Override public RawSnapshot read(ModdedRef r, ModdedKind k, long t) { reads.incrementAndGet(); return new RawSnapshot(List.of(), List.of(), List.of()); } };
        ModdedStorageProvider provider = new ModdedStorageProvider(ModdedKind.DRAWER, ref -> { reads.incrementAndGet(); return Optional.of(ModdedRef.block("drawer", 0, 1, 2, 3)); }, probe, readers);
        StorageRef ref = new StorageRef(new StorageId("drawer-1"), "drawer");
        StorageSnapshot snap = provider.read(ref, 7);
        assertEquals(Confidence.UNKNOWN, snap.confidence()); assertEquals(List.of("RTS-RES-003"), snap.diagnosticCodes()); assertTrue(snap.entries().isEmpty()); assertEquals(7, snap.observedAt()); assertEquals(1, snap.revision()); assertEquals(0, reads.get());
        assertTrue(provider.specs(ModdedRef.block("drawer", 0, 1, 2, 3)).isEmpty());
    }
    @Test void loadedButLinkageSecurityOrClassAbsentDegradesWithoutInitialization() {
        System.clearProperty("p035.lazy.initialized");
        AtomicInteger checks = new AtomicInteger();
        ModdedProbe available = new ModdedProbe(ModdedOptionalDependencyTest.class.getClassLoader(), mod -> { checks.incrementAndGet(); return true; }, Map.of(ModdedKind.DRAWER, Lazy.class.getName()));
        ModdedCapability cap = available.probe(ModdedKind.DRAWER);
        assertEquals(ModdedCapability.Availability.AVAILABLE, cap.availability()); assertEquals("available", cap.reasonCode());
        assertEquals(cap, available.probe(ModdedKind.DRAWER)); assertEquals(1, checks.get(), "cached after first probe");
        assertNull(System.getProperty("p035.lazy.initialized"), "Class.forName must initialize=false");
        assertTrue(available.classPresent(Lazy.class.getName())); assertFalse(available.classPresent("no.such.ClassP035")); assertFalse(available.classPresent("bad name;drop")); assertFalse(available.classPresent(null));
        ModdedCapability incompatible = new ModdedProbe(new StubLoader("link"), mod -> true).probe(ModdedKind.GT_TANK);
        assertEquals(ModdedCapability.Availability.INCOMPATIBLE, incompatible.availability()); assertEquals("incompatible:gt.tank", incompatible.reasonCode());
        ModdedCapability denied = new ModdedProbe(new StubLoader("security"), mod -> true).probe(ModdedKind.BACKPACK);
        assertEquals(ModdedCapability.Availability.INCOMPATIBLE, denied.availability()); assertEquals("incompatible:backpack", denied.reasonCode());
        ModdedCapability absentClass = new ModdedProbe(new StubLoader("absent"), mod -> true).probe(ModdedKind.GT_MACHINE);
        assertEquals(ModdedCapability.Availability.MISSING_MOD, absentClass.availability()); assertEquals("missingMod:gregtech", absentClass.reasonCode());
        AtomicInteger calls = new AtomicInteger(); ModdedCapability modError = new ModdedProbe(new StubLoader("ok"), mod -> { calls.incrementAndGet(); throw new SecurityException("private-stack"); }).probe(ModdedKind.DRAWER);
        assertEquals(ModdedCapability.Availability.INCOMPATIBLE, modError.availability()); assertEquals("incompatible:drawer", modError.reasonCode()); assertFalse(modError.toString().contains("private-stack")); assertEquals(1, calls.get());
    }
    @Test void genericKindsNeedNoOptionalModAndRejectMalformedCapabilityOrRef() throws Exception {
        AtomicInteger modChecks = new AtomicInteger(); StubLoader loader = new StubLoader("absent"); ModdedProbe probe = new ModdedProbe(loader, mod -> { modChecks.incrementAndGet(); return false; });
        assertEquals(ModdedCapability.Availability.AVAILABLE, probe.probe(ModdedKind.GENERIC_INVENTORY).availability()); assertEquals(ModdedCapability.Availability.AVAILABLE, probe.probe(ModdedKind.GENERIC_FLUID).availability()); assertEquals(0, modChecks.get()); assertEquals(0, loader.loads.get());
        assertThrows(IllegalArgumentException.class, () -> new ModdedCapability(ModdedKind.DRAWER, ModdedCapability.Availability.AVAILABLE, "incompatible:drawer"));
        assertThrows(IllegalArgumentException.class, () -> new ModdedCapability(ModdedKind.DRAWER, ModdedCapability.Availability.MISSING_MOD, "missingMod:StorageDrawers\nstack"));
        assertTrue(ModdedKind.values().length == 6 && Arrays.stream(ModdedKind.values()).allMatch(ModdedKind::readOnly));
        assertEquals("drawer", ModdedKind.DRAWER.providerId()); assertEquals("gregtech", ModdedKind.GT_TANK.modId()); assertNull(ModdedKind.GENERIC_FLUID.modId());
        assertThrows(IllegalArgumentException.class, () -> new ModdedRef("drawer", 0, 1, 2, 3, "player", -1));
        assertThrows(IllegalArgumentException.class, () -> new ModdedRef("backpack", 0, 0, 0, 0, "player", -1));
        assertEquals(3, ModdedRef.bag("backpack", "player", 3).itemSlot()); assertTrue(ModdedRef.block("drawer", -1, 0, 4, 0).dimension() == -1);
    }
}
