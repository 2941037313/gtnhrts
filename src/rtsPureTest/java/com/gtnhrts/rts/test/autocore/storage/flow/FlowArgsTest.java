package com.gtnhrts.rts.test.autocore.storage.flow;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.storage.flow.FlowArgs;
import com.gtnhrts.rts.autocore.storage.flow.FlowConstraints;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowObservation;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.autocore.storage.flow.StashRecord;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** P043 pure FlowArgs codec and FlowRequest validation tests. */
final class FlowArgsTest {
    static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    private static final ItemKey NBT = ItemKey.of("mod:item", 3, "tag:abc{1}");
    static final FluidKey WATER = FluidKey.of("minecraft:water", "");
    static final StorageId CHEST = new StorageId("v1/s/CHEST/0/1/64/2");
    static final StorageId TANK = new StorageId("v1/s/TANK/0/3/64/4");

    @Test
    void allFiveRequestShapesRoundTripThroughCanonicalArgs() {
        FlowConstraints custom = new FlowConstraints(true, false, true, true, true, 12, 7);
        ReservationId reserve = ReservationId.of(UUID.fromString("12345678-1234-5678-9abc-def012345678"));
        FlowRequest fetch = new FlowRequest("flow-fetch", FlowKind.FETCH,
                List.of(ResourceAmount.items(NBT, 8), ResourceAmount.fluid(WATER, 1500)), List.of(),
                List.of(CHEST, TANK), null, List.of(), List.of(reserve), custom);
        FlowRequest deposit = new FlowRequest("flow-deposit", FlowKind.DEPOSIT,
                List.of(ResourceAmount.items(IRON, 12)), List.of(), List.of(), CHEST, List.of(), List.of(), custom);
        FlowRequest stash = new FlowRequest("flow-stash", FlowKind.STASH,
                List.of(ResourceAmount.items(IRON, 5)), List.of(), List.of(CHEST), null, List.of(), List.of(),
                FlowConstraints.defaults(FlowKind.STASH));
        StashRecord record = new StashRecord("stash-1", CHEST, IRON, 3, 4, 25L);
        FlowRequest ret = new FlowRequest("flow-return", FlowKind.RETURN,
                List.of(ResourceAmount.items(IRON, 3)), List.of(), List.of(), CHEST, List.of(record), List.of(),
                FlowConstraints.defaults(FlowKind.RETURN));
        FlowRequest surplus = new FlowRequest("flow-surplus", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(IRON, 20), ResourceAmount.fluid(WATER, 9000)), List.of(8L, 2000L),
                List.of(CHEST), TANK, List.of(), List.of(), FlowConstraints.defaults(FlowKind.SURPLUS));
        for (FlowRequest request : List.of(fetch, deposit, stash, ret, surplus)) {
            Map<String, String> encoded = FlowArgs.encode(request);
            assertEquals(request, FlowArgs.decode(encoded), request.flowId());
            assertTrue(encoded.containsKey("flow.kind"));
            assertTrue(encoded.containsKey("flow.id"));
            assertTrue(encoded.containsKey("item.count"));
            assertTrue(encoded.containsKey("opt.maxBatches"));
            assertFalse(encoded.keySet().stream().anyMatch(k -> k.contains("token") || k.startsWith("player.")));
        }
        Map<String, String> encoded = FlowArgs.encode(surplus);
        assertEquals("SURPLUS", encoded.get("flow.kind"));
        assertEquals(IRON.canonical(), encoded.get("item.0.key"));
        assertEquals("8", encoded.get("item.0.keep"));
        assertEquals("2000", encoded.get("item.1.keep"));
        assertEquals(TANK.value(), encoded.get("target"));
        assertFalse(encoded.containsKey("stash.0.id"));
        assertEquals(WATER.canonical(), FlowArgs.decode(encoded).items().get(1).key().canonical());
    }

    @Test
    void decodingRejectsMissingUnknownDuplicateAndOutOfRangeArguments() {
        FlowRequest base = new FlowRequest("flow-x", FlowKind.DEPOSIT, List.of(ResourceAmount.items(IRON, 4)),
                List.of(), List.of(), CHEST, List.of(), List.of(), FlowConstraints.defaults(FlowKind.DEPOSIT));
        Map<String, String> good = new LinkedHashMap<>(FlowArgs.encode(base));
        for (String required : List.of("flow.kind", "flow.id", "item.count", "item.0.key", "item.0.amount",
                "source.count", "stash.count", "reserve.count", "opt.maxBatches", "opt.allowPartial")) {
            Map<String, String> missing = new LinkedHashMap<>(good);
            missing.remove(required);
            assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(missing), required);
        }
        Map<String, String> extra = new LinkedHashMap<>(good);
        extra.put("unexpected", "x");
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(extra));
        Map<String, String> nullValue = new LinkedHashMap<>(good);
        nullValue.put("flow.id", null);
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(nullValue));
        Map<String, String> huge = new LinkedHashMap<>(good);
        huge.put("flow.id", "x".repeat(4097));
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(huge));
        for (String bad : List.of("0", "33", "-1", "1x")) {
            Map<String, String> wrong = new LinkedHashMap<>(good);
            wrong.put("item.count", bad);
            assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(wrong), bad);
        }
        Map<String, String> unknownKind = new LinkedHashMap<>(good);
        unknownKind.put("flow.kind", "TELEPORT");
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(unknownKind));
        Map<String, String> badBool = new LinkedHashMap<>(good);
        badBool.put("opt.allowPartial", "yes");
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(badBool));
        Map<String, String> badKey = new LinkedHashMap<>(good);
        badKey.put("item.0.key", "minecraft:iron_ingot");
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(badKey));
        Map<String, String> badAmount = new LinkedHashMap<>(good);
        badAmount.put("item.0.amount", "0");
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(badAmount));
        Map<String, String> badUuid = new LinkedHashMap<>(good);
        badUuid.put("reserve.count", "1");
        badUuid.put("reserve.0", "not-a-uuid");
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(badUuid));
        Map<String, String> staleKeep = new LinkedHashMap<>(good);
        staleKeep.put("item.0.keep", "1");
        assertThrows(IllegalArgumentException.class, () -> FlowArgs.decode(staleKeep));
    }

    @Test
    void canonicalKeysWithNbtAndColonsRoundTripWithoutLosingExactIdentity() {
        FlowRequest request = new FlowRequest("nbt", FlowKind.FETCH,
                List.of(ResourceAmount.items(NBT, 1), ResourceAmount.fluid(WATER, 1000)), List.of(),
                List.of(CHEST), null, List.of(), List.of(), FlowConstraints.defaults(FlowKind.FETCH));
        FlowRequest decoded = FlowArgs.decode(FlowArgs.encode(request));
        assertEquals(NBT, decoded.items().get(0).key());
        assertEquals(WATER, decoded.items().get(1).key());
        assertEquals("tag:abc{1}", ((ItemKey) decoded.items().get(0).key()).normalizedNbt());
        assertEquals(1, decoded.items().get(0).amount());
        assertEquals(1000, decoded.items().get(1).amount());
        assertNotEquals(ItemKey.of("mod:item", 3, "tag:abc{2}"), decoded.items().get(0).key());
    }

    @Test
    void flowRequestRejectsInvalidShapesAndDefaultsMatchTheKindRules() {
        FlowRequest base = new FlowRequest("ok", FlowKind.FETCH, List.of(ResourceAmount.items(IRON, 1)), List.of(),
                List.of(CHEST), null, List.of(), List.of(), FlowConstraints.defaults(FlowKind.FETCH));
        assertEquals(1, base.items().size());
        assertFalse(FlowConstraints.defaults(FlowKind.FETCH).allowPartial());
        for (FlowKind kind : List.of(FlowKind.DEPOSIT, FlowKind.STASH, FlowKind.RETURN, FlowKind.SURPLUS)) {
            assertTrue(FlowConstraints.defaults(kind).allowPartial());
        }
        FlowConstraints d = FlowConstraints.defaults(FlowKind.FETCH);
        assertTrue(d.preserveHotbar());
        assertFalse(d.allowHotbarForFetch());
        assertEquals(8, d.maxBatches());
        assertEquals(10, d.maxClicksPerStep());
        assertThrows(IllegalArgumentException.class, () -> new FlowRequest(" ", FlowKind.FETCH,
                List.of(ResourceAmount.items(IRON, 1)), List.of(), List.of(CHEST), null, List.of(), List.of(), d));
        List<ResourceAmount> tooMany = new ArrayList<>();
        for (int i = 0; i < 33; i++) tooMany.add(ResourceAmount.items(IRON, 1));
        assertThrows(IllegalArgumentException.class, () -> new FlowRequest("many", FlowKind.FETCH, tooMany,
                List.of(), List.of(CHEST), null, List.of(), List.of(), d));
        assertThrows(IllegalArgumentException.class, () -> new FlowRequest("empty", FlowKind.FETCH, List.of(),
                List.of(), List.of(CHEST), null, List.of(), List.of(), d));
        assertThrows(IllegalArgumentException.class, () -> new FlowRequest("zero", FlowKind.FETCH,
                List.of(ResourceAmount.items(IRON, 0)), List.of(), List.of(CHEST), null, List.of(), List.of(), d));
        assertThrows(IllegalArgumentException.class, () -> new FlowRequest("keep", FlowKind.FETCH,
                List.of(ResourceAmount.items(IRON, 1)), List.of(0L), List.of(CHEST), null, List.of(), List.of(), d));
        assertThrows(IllegalArgumentException.class, () -> new FlowRequest("surplus", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(IRON, 1)), List.of(), List.of(CHEST), null, List.of(), List.of(), d));
        assertThrows(IllegalArgumentException.class, () -> new FlowConstraints(true, false, false, true, false, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> new StashRecord("s", CHEST, IRON, 0, 0, 0L));
        assertThrows(IllegalArgumentException.class, () -> new StashRecord("s", CHEST, IRON, 1, -2, 0L));
    }
}

/** Shared fixture helpers used by the four pure-flow test classes (one allowed test file). */
final class FlowTestSupport {
    static final ItemKey IRON = FlowArgsTest.IRON;
    static final FluidKey WATER = FlowArgsTest.WATER;
    static final StorageId CHEST = FlowArgsTest.CHEST;
    static final StorageId TANK = FlowArgsTest.TANK;
    static final StorageId PLAYER = new StorageId("v1/s/player/test");

    private FlowTestSupport() {
    }

    static StorageEntry entry(StorageId id, int slot, ResourceKey key, long amount, int capacity) {
        return new StorageEntry(new SlotRef(id, slot), key, amount, key.unit(), capacity, Confidence.CONFIRMED, 10L);
    }

    static StorageSnapshot snapshot(StorageId id, Source source, Confidence confidence, List<StorageEntry> entries) {
        return new StorageSnapshot(id, 10L, 1L, source, confidence, entries, List.of());
    }

    static StorageSnapshot player(ResourceKey key, long amount) {
        return snapshot(PLAYER, Source.PLAYER_INVENTORY, Confidence.CONFIRMED,
                amount <= 0 ? List.of() : List.of(entry(PLAYER, 0, key, amount, 64)));
    }

    static StorageSnapshot chest(ResourceKey key, long amount) {
        return snapshot(CHEST, Source.CONTAINER, Confidence.CONFIRMED,
                amount <= 0 ? List.of() : List.of(entry(CHEST, 0, key, amount, 64)));
    }

    static StorageSnapshot tank(FluidKey key, long mb) {
        return snapshot(TANK, Source.CONTAINER, Confidence.CONFIRMED,
                mb <= 0 ? List.of() : List.of(entry(TANK, 0, key, mb, 16000)));
    }

    static FlowObservation observation(long tick, StorageSnapshot player, StorageSnapshot... storages) {
        return new FlowObservation(tick, List.of(storages), player, java.util.Set.of());
    }

    static FlowRequest request(FlowKind kind, List<ResourceAmount> items, List<Long> keeps, List<StorageId> sources,
            StorageId target, List<StashRecord> stashes) {
        return new FlowRequest("flow-" + kind.name().toLowerCase(java.util.Locale.ROOT), kind, items, keeps, sources,
                target, stashes, List.of(), FlowConstraints.defaults(kind));
    }
}
