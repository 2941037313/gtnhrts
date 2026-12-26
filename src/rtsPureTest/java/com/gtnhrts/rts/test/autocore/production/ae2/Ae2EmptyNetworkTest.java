package com.gtnhrts.rts.test.autocore.production.ae2;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestKind;
import com.gtnhrts.rts.api.plan.Ae2RequestState;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.production.ae2.Ae2CraftGate;
import com.gtnhrts.rts.autocore.production.ae2.Ae2NetworkGate;
import java.util.List;
import org.junit.jupiter.api.Test;

final class Ae2EmptyNetworkTest {
    static final ItemKey IRON = ItemKey.of("test:ingot", 0, "");
    static final ItemKey GOLD = ItemKey.of("test:gold", 0, "");
    static final StorageId STORAGE = new StorageId("ae2.terminal:test-network");

    static StorageEntry entry(ItemKey key, long amount, Confidence confidence) {
        return new StorageEntry(new SlotRef(STORAGE, -1), key, amount, key.unit(), 0, confidence, 100L);
    }

    static StorageSnapshot snapshot(Source source, Confidence confidence, List<StorageEntry> entries,
            List<String> diagnostics) {
        return new StorageSnapshot(STORAGE, 100L, 1L, source, confidence, entries, diagnostics);
    }

    static StorageSnapshot emptyConfirmed() {
        return snapshot(Source.AE2_TERMINAL, Confidence.CONFIRMED, List.of(), List.of());
    }

    static TerminalFixture view(StorageSnapshot snapshot) { return new TerminalFixture(snapshot); }

    /** Mutable-to-immutable fixture builder for readable variation tests. */
    static final class TerminalFixture {
        boolean terminalPresent = true, fullySynced = true, observationCurrent = true, ambiguous = false;
        String gridIdentity = "grid-1";
        boolean permissionAllowed = true, inRange = true, powerAvailable = true, accessPointReady = true;
        long stableSyncTicks = 16L, sinceSyncTicks = 25L;
        StorageSnapshot snapshot;
        TerminalFixture(StorageSnapshot snapshot) { this.snapshot = snapshot; }
        TerminalFixture terminal(boolean value) { terminalPresent = value; return this; }
        TerminalFixture synced(boolean value) { fullySynced = value; return this; }
        TerminalFixture current(boolean value) { observationCurrent = value; return this; }
        TerminalFixture grid(String value) { gridIdentity = value; return this; }
        TerminalFixture ambiguous(boolean value) { ambiguous = value; return this; }
        TerminalFixture permission(boolean value) { permissionAllowed = value; return this; }
        TerminalFixture inRange(boolean value) { inRange = value; return this; }
        TerminalFixture power(boolean value) { powerAvailable = value; return this; }
        TerminalFixture accessPoint(boolean value) { accessPointReady = value; return this; }
        TerminalFixture stable(long value) { stableSyncTicks = value; return this; }
        TerminalFixture since(long value) { sinceSyncTicks = value; return this; }
        TerminalFixture snapshot(StorageSnapshot value) { snapshot = value; return this; }
        Ae2NetworkGate.TerminalView build() {
            return new Ae2NetworkGate.TerminalView(terminalPresent, fullySynced, observationCurrent, gridIdentity,
                    ambiguous, permissionAllowed, inRange, powerAvailable, accessPointReady, stableSyncTicks,
                    sinceSyncTicks, snapshot);
        }
    }

    static Ae2NetworkGate.TerminalView view(StorageSnapshot snapshot, long stable, long since) {
        return new TerminalFixture(snapshot).stable(stable).since(since).build();
    }

    static Ae2Request draft(String id, Ae2RequestKind kind, int requested) {
        return draft(id, kind, requested, null);
    }

    static Ae2Request draft(String id, Ae2RequestKind kind, int requested, String continuationOf) {
        return new Ae2Request(id, "order-1", "stage-1", continuationOf, kind, "grid-1", "terminal-1",
                IRON.canonical(), requested, 0, Ae2RequestState.DRAFT, 0L, "draft");
    }

    static Ae2Request request(String id, Ae2RequestKind kind, Ae2RequestState state, int requested,
            int confirmed, long submittedTick) {
        return new Ae2Request(id, "order-1", "stage-1", null, kind, "grid-1", "terminal-1",
                IRON.canonical(), requested, confirmed, state, submittedTick, "seed");
    }

    static Ae2CraftGate.CraftObservation craft(boolean confirmed, int craftable) {
        return new Ae2CraftGate.CraftObservation(confirmed, craftable, "craft.test", "", "observed");
    }

    @Test
    void emptyRequiresFreshFullStableConfirmedAe2Snapshot() {
        Ae2NetworkGate.Result empty = Ae2NetworkGate.evaluate(view(emptyConfirmed()).build());
        assertEquals(Ae2NetworkGate.Status.EMPTY_CONFIRMED, empty.status());
        assertTrue(empty.usable());
        assertTrue(empty.emptyConfirmed());
        assertEquals("", empty.code());
        assertEquals("grid-1", empty.gridIdentity());

        List<TerminalFixture> unknown = List.of(
                view(emptyConfirmed()).terminal(false),
                view(emptyConfirmed()).synced(false),
                view(emptyConfirmed()).current(false),
                view(emptyConfirmed()).grid(""),
                view(emptyConfirmed()).grid("unknown"),
                view(emptyConfirmed()).grid("unconfirmed:grid-1"),
                view(emptyConfirmed()).grid("predicted:grid-1"),
                view(emptyConfirmed()).ambiguous(true),
                view(emptyConfirmed()).stable(15L),
                view(emptyConfirmed()).since(24L),
                view(emptyConfirmed()).stable(0L),
                view(emptyConfirmed()).snapshot(null),
                view(emptyConfirmed()).snapshot(snapshot(Source.AE2_TERMINAL, Confidence.OBSERVED, List.of(), List.of())),
                view(emptyConfirmed()).snapshot(snapshot(Source.AE2_TERMINAL, Confidence.UNKNOWN, List.of(), List.of())),
                view(emptyConfirmed()).snapshot(snapshot(Source.AE2_TERMINAL, Confidence.ESTIMATED, List.of(), List.of())),
                view(emptyConfirmed()).snapshot(snapshot(Source.DIRECT, Confidence.CONFIRMED, List.of(), List.of())),
                view(emptyConfirmed()).snapshot(snapshot(Source.CACHE, Confidence.CONFIRMED, List.of(), List.of())),
                view(emptyConfirmed()).snapshot(snapshot(Source.INFERRED, Confidence.CONFIRMED, List.of(), List.of())),
                view(emptyConfirmed()).snapshot(snapshot(Source.AE2_TERMINAL, Confidence.CONFIRMED, List.of(), List.of("RTS-EXEC-019"))),
                view(emptyConfirmed()).snapshot(snapshot(Source.AE2_TERMINAL, Confidence.CONFIRMED,
                        List.of(entry(IRON, 0L, Confidence.UNKNOWN)), List.of())));
        for (TerminalFixture fixture : unknown) {
            Ae2NetworkGate.Result result = Ae2NetworkGate.evaluate(fixture.build());
            assertEquals(Ae2NetworkGate.Status.UNKNOWN, result.status());
            assertEquals("RTS-EXEC-017", result.code());
            assertFalse(result.usable());
            assertFalse(result.emptyConfirmed());
        }
        assertEquals(Ae2NetworkGate.Status.UNKNOWN, Ae2NetworkGate.evaluate(null).status());
        assertEquals("RTS-EXEC-017", Ae2NetworkGate.evaluate(null).code());
    }

    @Test
    void onlyZeroObservedEntriesConfirmEmptyAndPositiveStockStaysConfirmedStock() {
        StorageSnapshot zeroEntry = snapshot(Source.AE2_TERMINAL, Confidence.CONFIRMED,
                List.of(entry(IRON, 0L, Confidence.CONFIRMED), entry(GOLD, 0L, Confidence.OBSERVED)), List.of());
        assertEquals(Ae2NetworkGate.Status.EMPTY_CONFIRMED, Ae2NetworkGate.evaluate(view(zeroEntry).build()).status());
        StorageSnapshot stocked = snapshot(Source.AE2_TERMINAL, Confidence.CONFIRMED,
                List.of(entry(IRON, 3L, Confidence.CONFIRMED), entry(IRON, 4L, Confidence.OBSERVED),
                        entry(GOLD, 2L, Confidence.CONFIRMED)), List.of());
        Ae2NetworkGate.Result result = Ae2NetworkGate.evaluate(view(stocked).build());
        assertEquals(Ae2NetworkGate.Status.CONFIRMED_STOCK, result.status());
        assertTrue(result.usable());
        assertEquals(7L, Ae2NetworkGate.confirmedAmount(stocked, IRON.canonical()));
        assertEquals(2L, Ae2NetworkGate.confirmedAmount(stocked, GOLD.canonical()));
        assertEquals(0L, Ae2NetworkGate.confirmedAmount(stocked, "i:1:x:0:0:"));
        assertEquals(0L, Ae2NetworkGate.confirmedAmount(snapshot(Source.CACHE, Confidence.CONFIRMED,
                List.of(entry(IRON, 3L, Confidence.CONFIRMED)), List.of()), IRON.canonical()));
        assertEquals(0L, Ae2NetworkGate.confirmedAmount(snapshot(Source.AE2_TERMINAL, Confidence.OBSERVED,
                List.of(entry(IRON, 3L, Confidence.CONFIRMED)), List.of()), IRON.canonical()));
        assertEquals(0L, Ae2NetworkGate.confirmedAmount(snapshot(Source.AE2_TERMINAL, Confidence.CONFIRMED,
                List.of(entry(IRON, Long.MAX_VALUE, Confidence.CONFIRMED), entry(IRON, 1L, Confidence.CONFIRMED)), List.of()),
                IRON.canonical()), "overflow never invents a confirmed total");
        assertThrows(UnsupportedOperationException.class, () -> stocked.entries().clear());
        assertTrue(result.usable());
    }

    @Test
    void permissionRangePowerAndAccessPointFailExplicitlyAndTakePriorityOverSync() {
        TerminalFixture base = view(emptyConfirmed()).synced(false);
        Ae2NetworkGate.Result permission = Ae2NetworkGate.evaluate(base.permission(false).build());
        assertEquals(Ae2NetworkGate.Status.PERMISSION_DENIED, permission.status());
        assertEquals("RTS-EXEC-018", permission.code());
        assertFalse(permission.usable());
        assertEquals("RTS-EXEC-018", Ae2NetworkGate.evaluate(view(emptyConfirmed()).inRange(false).build()).code());
        Ae2NetworkGate.Result power = Ae2NetworkGate.evaluate(view(emptyConfirmed()).synced(false)
                .power(false).build());
        assertEquals(Ae2NetworkGate.Status.STORAGE_UNAVAILABLE, power.status());
        assertEquals("RTS-EXEC-019", power.code());
        Ae2NetworkGate.Result accessPoint = Ae2NetworkGate.evaluate(view(emptyConfirmed()).accessPoint(false).build());
        assertEquals("RTS-EXEC-019", accessPoint.code());
        assertEquals("RTS-EXEC-018", Ae2NetworkGate.evaluate(view(emptyConfirmed())
                .power(false).permission(false).build()).code(), "denial wins over unavailable");
        assertEquals("RTS-EXEC-017", Ae2NetworkGate.evaluate(view(emptyConfirmed())
                .terminal(false).permission(false).build()).code(), "missing terminal stays unknown");
        assertEquals("RTS-EXEC-017", Ae2NetworkGate.evaluate(view(emptyConfirmed())
                .ambiguous(true).power(false).build()).code());
        assertThrows(IllegalArgumentException.class, () -> new Ae2NetworkGate.TerminalView(true, true, true,
                "grid-1", false, true, true, true, true, -1L, 0L, emptyConfirmed()));
    }

    @Test
    void craftGateOnlyAllowsConfirmedCraftableOnUsableNetwork() {
        Ae2Request craft = draft("craft-1", Ae2RequestKind.CRAFT_REQUEST, 3);
        Ae2NetworkGate.Result stock = Ae2NetworkGate.evaluate(view(snapshot(Source.AE2_TERMINAL,
                Confidence.CONFIRMED, List.of(entry(IRON, 9L, Confidence.CONFIRMED)), List.of()), 16, 25));
        Ae2CraftGate.Decision ok = Ae2CraftGate.check(craft, stock, craft(true, 3));
        assertTrue(ok.allowed());
        assertEquals("craftableConfirmed", ok.detail());
        assertEquals("", ok.code());
        assertTrue(Ae2CraftGate.check(craft, stock, craft(true, 5)).allowed());
        assertEquals("craftableInsufficient", Ae2CraftGate.check(craft, stock, craft(true, 2)).detail());
        assertEquals("RTS-EXEC-017", Ae2CraftGate.check(craft, stock, craft(true, 2)).code());
        assertEquals("craftableUnconfirmed", Ae2CraftGate.check(craft, stock, craft(false, 99)).detail());
        assertEquals("craftableUnconfirmed", Ae2CraftGate.check(craft, stock, null).detail());
        Ae2NetworkGate.Result empty = Ae2NetworkGate.evaluate(view(emptyConfirmed()).build());
        assertTrue(Ae2CraftGate.check(craft, empty, craft(true, 3)).allowed(), "empty network may still be craftable");
        assertFalse(Ae2CraftGate.check(craft, Ae2NetworkGate.evaluate(view(emptyConfirmed()).permission(false).build()),
                craft(true, 99)).allowed());
        assertEquals("RTS-EXEC-018", Ae2CraftGate.check(craft,
                Ae2NetworkGate.evaluate(view(emptyConfirmed()).permission(false).build()), craft(true, 99)).code());
        assertEquals("RTS-EXEC-019", Ae2CraftGate.check(craft,
                Ae2NetworkGate.evaluate(view(emptyConfirmed()).power(false).build()), craft(true, 99)).code());
        assertEquals("RTS-EXEC-017", Ae2CraftGate.check(craft, null, craft(true, 3)).code());
        Ae2CraftGate.Decision wrongKind = Ae2CraftGate.check(draft("withdraw", Ae2RequestKind.WITHDRAW_EXISTING, 3),
                stock, craft(true, 99));
        assertFalse(wrongKind.allowed());
        assertEquals("notCraftRequest", wrongKind.detail());
        assertThrows(IllegalArgumentException.class, () -> craft(true, -1));
        assertEquals("", craft(false, 99).code());
    }
}
