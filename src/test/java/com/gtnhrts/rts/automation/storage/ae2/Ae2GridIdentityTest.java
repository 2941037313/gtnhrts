package com.gtnhrts.rts.automation.storage.ae2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** P036 identity/binding tests (boundaries 1-2): confirmed window/grid identity and stable id. */
final class Ae2GridIdentityTest {

    static final class Fixtures {
        static final WorldPos POS_A = new WorldPos(0, new BlockPos(10, 64, 20));
        static final WorldPos POS_B = new WorldPos(0, new BlockPos(11, 64, 20));
        static final Ae2TerminalRef ITEM_A = new Ae2TerminalRef(Ae2Codes.ITEM_TERMINAL_TYPE, POS_A);
        static final Ae2TerminalRef ITEM_B = new Ae2TerminalRef(Ae2Codes.ITEM_TERMINAL_TYPE, POS_B);
        static final Ae2TerminalRef FLUID = new Ae2TerminalRef("ae2.terminal.fluid", POS_A);

        private Fixtures() {
        }

        static Ae2GridKey grid(String world, String grid) {
            return new Ae2GridKey(world, grid);
        }

        static WindowIdentity windowFor(Ae2TerminalRef ref) {
            return new WindowIdentity(ref.pos(), ref.terminalType(), 7, 3L, 45, "layout-item-45");
        }

        static Ae2TerminalIdentity bind(Ae2TerminalCatalog catalog, String world, String grid,
                Ae2TerminalRef terminal, long bindingSeq) {
            Ae2TerminalCatalog.BindResult result = catalog.bind(terminal, grid(world, grid), bindingSeq,
                    windowFor(terminal));
            assertTrue(result.success(), result.diagnosticCode());
            return result.identity().orElseThrow();
        }

        static StorageRef storageRef(Ae2TerminalIdentity identity) {
            return new StorageRef(identity.storageId(), Ae2Codes.PROVIDER_ID);
        }

        static ItemKey key(String id) {
            return new ItemKey(id, 0, "");
        }

        static Ae2Entry entry(String id, long count, long tick) {
            return new Ae2Entry(key(id), count, tick);
        }

        static List<Ae2Entry> entries(long tick) {
            return List.of(entry("minecraft:iron_ingot", 64L, tick), entry("minecraft:gold_ingot", 12L, tick));
        }
    }

    static final class FakeGateway implements Ae2TerminalGateway {
        Optional<Ae2TerminalObservation> next = Optional.empty();
        RuntimeException observeFailure;
        RuntimeException matchesFailure;
        boolean matchesResult = true;
        int observeCalls;
        int matchCalls;
        final List<Long> observeTicks = new ArrayList<>();

        @Override
        public Optional<Ae2TerminalObservation> observe(StorageRef ref, long tick) {
            observeCalls++;
            observeTicks.add(tick);
            if (observeFailure != null) {
                throw observeFailure;
            }
            return next;
        }

        @Override
        public boolean matches(StorageRef ref, Ae2TerminalIdentity identity) {
            matchCalls++;
            if (matchesFailure != null) {
                throw matchesFailure;
            }
            return matchesResult && ref != null && ref.id() != null && identity != null
                    && ref.id().equals(identity.storageId());
        }
    }

    @Test
    void gridKeysAreWorldScopedServerConfirmedAndNeverUnknownOrDisplayDerived() {
        Ae2GridKey a = Fixtures.grid("world-A", "grid-1");
        assertEquals(a, new Ae2GridKey(" world-A ", " grid-1 "));
        assertEquals(a.hashCode(), new Ae2GridKey("world-A", "grid-1").hashCode());
        assertNotEquals(a, Fixtures.grid("world-B", "grid-1"));
        assertNotEquals(a, Fixtures.grid("world-A", "grid-2"));
        assertTrue(Ae2GridKey.confirmed("world-A", "grid-1").isPresent());
        for (String[] bad : List.of(new String[] {"", "grid-1"}, new String[] {"world-A", " "},
                new String[] {"world-A", "unknown"}, new String[] {"world-A", "UNCONFIRMED"},
                new String[] {"predicted:window", "grid-1"}, new String[] {"world-A", "unconfirmed:grid"})) {
            assertTrue(Ae2GridKey.confirmed(bad[0], bad[1]).isEmpty(), bad[0] + "/" + bad[1]);
        }
        assertThrows(NullPointerException.class, () -> new Ae2GridKey(null, "g"));
        assertThrows(NullPointerException.class, () -> new Ae2GridKey("w", null));
        assertThrows(IllegalArgumentException.class, () -> new Ae2GridKey("w", "bad grid"));

        assertThrows(IllegalArgumentException.class, () -> new Ae2TerminalRef("", Fixtures.POS_A));
        assertThrows(IllegalArgumentException.class, () -> new Ae2TerminalRef("bad type", Fixtures.POS_A));
        assertThrows(NullPointerException.class, () -> new Ae2TerminalRef("x", null));
        assertTrue(Fixtures.ITEM_A.supported());
        assertFalse(Fixtures.FLUID.supported());
    }

    @Test
    void storageIdDependsOnWorldGridAndTerminalTypeNotTerminalPosition() {
        Ae2GridKey gridA = Fixtures.grid("world-A", "grid-1");
        StorageId itemA = Ae2TerminalIdentity.storageIdFor(gridA, Ae2Codes.ITEM_TERMINAL_TYPE);
        StorageId itemB = Ae2TerminalIdentity.storageIdFor(gridA, Ae2Codes.ITEM_TERMINAL_TYPE);
        assertEquals(itemA, itemB);
        assertEquals(itemA, Ae2TerminalIdentity.storageIdFor(Fixtures.grid("world-A", "grid-1"),
                Ae2Codes.ITEM_TERMINAL_TYPE));
        assertNotEquals(itemA, Ae2TerminalIdentity.storageIdFor(Fixtures.grid("world-B", "grid-1"),
                Ae2Codes.ITEM_TERMINAL_TYPE));
        assertNotEquals(itemA, Ae2TerminalIdentity.storageIdFor(Fixtures.grid("world-A", "grid-2"),
                Ae2Codes.ITEM_TERMINAL_TYPE));
        assertNotEquals(itemA, Ae2TerminalIdentity.storageIdFor(gridA, "ae2.terminal.fluid"));

        Ae2TerminalIdentity a = new Ae2TerminalIdentity(itemA, gridA, Fixtures.ITEM_A, 1L);
        Ae2TerminalIdentity b = new Ae2TerminalIdentity(itemA, gridA, Fixtures.ITEM_B, 2L);
        assertEquals(a.storageId(), b.storageId());
        assertNotEquals(a.terminal().pos(), b.terminal().pos());
        assertThrows(IllegalArgumentException.class, () -> new Ae2TerminalIdentity(
                Ae2TerminalIdentity.storageIdFor(gridA, "ae2.terminal.fluid"), gridA, Fixtures.ITEM_A, 1L));
        assertThrows(IllegalArgumentException.class, () -> new Ae2TerminalIdentity(itemA, gridA,
                Fixtures.ITEM_A, 0L));
        assertThrows(IllegalArgumentException.class, () -> Ae2TerminalIdentity.storageIdFor(
                Fixtures.grid("world-A", "grid-1"), ""));
    }

    @Test
    void catalogRequiresRealWindowGridAndMonotonicBindingSequence() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        Ae2GridKey grid = Fixtures.grid("world-A", "grid-1");
        Ae2TerminalCatalog.BindResult first = catalog.bind(Fixtures.ITEM_A, grid, 2L,
                Fixtures.windowFor(Fixtures.ITEM_A));
        assertTrue(first.success());
        Ae2TerminalIdentity identityA = first.identity().orElseThrow();
        assertEquals(Ae2Codes.ITEM_TERMINAL_TYPE, identityA.terminal().terminalType());
        assertEquals(grid, identityA.grid());
        assertEquals(2L, identityA.bindingSeq());
        assertEquals(Optional.of(identityA), catalog.find(identityA.storageId()));
        assertEquals(Optional.of(identityA), catalog.identityFor(Fixtures.storageRef(identityA)));
        assertTrue(catalog.identityFor(new StorageRef(identityA.storageId(), "vanilla.chest")).isEmpty());
        assertTrue(catalog.identityFor(null).isEmpty());
        assertEquals(1, catalog.size());

        Ae2TerminalCatalog.BindResult same = catalog.bind(Fixtures.ITEM_A, grid, 2L,
                Fixtures.windowFor(Fixtures.ITEM_A));
        assertTrue(same.success());
        assertEquals(Optional.of(identityA), same.identity());
        Ae2TerminalCatalog.BindResult lower = catalog.bind(Fixtures.ITEM_A, grid, 1L,
                Fixtures.windowFor(Fixtures.ITEM_A));
        assertFalse(lower.success());
        assertEquals("RTS-RES-005", lower.diagnosticCode());
        assertTrue(lower.identity().isEmpty());

        Ae2TerminalCatalog.BindResult conflict = catalog.bind(Fixtures.ITEM_B, grid, 2L,
                Fixtures.windowFor(Fixtures.ITEM_B));
        assertFalse(conflict.success());
        assertEquals("RTS-RES-005", conflict.diagnosticCode());
        Ae2TerminalCatalog.BindResult renewed = catalog.bind(Fixtures.ITEM_B, grid, 5L,
                Fixtures.windowFor(Fixtures.ITEM_B));
        assertTrue(renewed.success());
        Ae2TerminalIdentity identityB = renewed.identity().orElseThrow();
        assertEquals(identityA.storageId(), identityB.storageId());
        assertEquals(Fixtures.POS_B, identityB.terminal().pos());
        assertEquals(5L, identityB.bindingSeq());
        assertEquals("RTS-RES-005", catalog.bind(Fixtures.ITEM_A, grid, 5L,
                Fixtures.windowFor(Fixtures.ITEM_A)).diagnosticCode());
        assertEquals(Optional.of(identityB), catalog.find(identityA.storageId()));

        Ae2TerminalIdentity other = Fixtures.bind(catalog, "world-B", "grid-1", Fixtures.ITEM_A, 1L);
        assertNotEquals(identityA.storageId(), other.storageId());
        assertEquals(2, catalog.size());
        assertTrue(catalog.invalidate(identityA.storageId()));
        assertFalse(catalog.invalidate(identityA.storageId()));
        assertTrue(catalog.find(identityA.storageId()).isEmpty());
        assertTrue(catalog.find(other.storageId()).isPresent());
        catalog.clear();
        assertEquals(0, catalog.size());
        assertTrue(catalog.bindings().isEmpty());
    }

    @Test
    void invalidPredictedOrMismatchedWindowsAndUnsupportedTerminalsNeverBind() {
        Ae2TerminalCatalog catalog = new Ae2TerminalCatalog();
        Ae2GridKey grid = Fixtures.grid("world-A", "grid-1");
        WindowIdentity base = Fixtures.windowFor(Fixtures.ITEM_A);
        List<WindowIdentity> invalid = List.of(
                new WindowIdentity(base.target(), base.containerType(), 0, base.openSeq(), base.slotCount(),
                        base.layoutDigest()),
                new WindowIdentity(base.target(), base.containerType(), base.windowId(), 0, base.slotCount(),
                        base.layoutDigest()),
                new WindowIdentity(base.target(), base.containerType(), base.windowId(), base.openSeq(), 0,
                        base.layoutDigest()),
                new WindowIdentity(base.target(), base.containerType(), base.windowId(), base.openSeq(),
                        base.slotCount(), " "),
                new WindowIdentity(Fixtures.POS_B, base.containerType(), base.windowId(), base.openSeq(),
                        base.slotCount(), base.layoutDigest()),
                new WindowIdentity(base.target(), "ae2.terminal.fluid", base.windowId(), base.openSeq(),
                        base.slotCount(), base.layoutDigest()),
                new WindowIdentity(base.target(), "other.container", base.windowId(), base.openSeq(),
                        base.slotCount(), base.layoutDigest()));
        for (WindowIdentity window : invalid) {
            Ae2TerminalCatalog.BindResult result = catalog.bind(Fixtures.ITEM_A, grid, 3L, window);
            assertFalse(result.success(), window.toString());
            assertEquals("RTS-RES-005", result.diagnosticCode());
            assertTrue(result.identity().isEmpty());
        }
        Ae2TerminalCatalog.BindResult unsupported = catalog.bind(Fixtures.FLUID, grid, 3L,
                Fixtures.windowFor(Fixtures.FLUID));
        assertFalse(unsupported.success());
        assertEquals("RTS-RES-003", unsupported.diagnosticCode());
        Ae2TerminalCatalog.BindResult zeroSeq = catalog.bind(Fixtures.ITEM_A, grid, 0L, base);
        assertFalse(zeroSeq.success());
        assertEquals("RTS-RES-005", zeroSeq.diagnosticCode());
        assertEquals(0, catalog.size());
        assertThrows(IllegalArgumentException.class, () -> new Ae2TerminalCatalog.BindResult(
                Optional.empty(), ""));
        Ae2TerminalIdentity id = new Ae2TerminalIdentity(Ae2TerminalIdentity.storageIdFor(grid,
                Ae2Codes.ITEM_TERMINAL_TYPE), grid, Fixtures.ITEM_A, 1L);
        assertThrows(IllegalArgumentException.class, () -> new Ae2TerminalCatalog.BindResult(
                Optional.of(id), "RTS-RES-005"));
    }
}
