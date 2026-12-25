package com.gtnhrts.rts.addons.bees.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.BeeHiveSlot.Role;
import com.gtnhrts.rts.addons.bees.model.BeeMutationRule.Condition;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P125 hive state derivation, unloaded/unknown semantics and C02 stock assembly. */
final class BeeHiveModelTest {

    private static final WorldPos POS = new WorldPos(0, new BlockPos(10, 64, -3));
    private static final BeeSpeciesId A = BeeSpeciesId.of("forestry", "speciesA");
    private static final BeeSpeciesId B = BeeSpeciesId.of("forestry", "speciesB");
    private static final ItemKey PRINCESS_KEY = ItemKey.of("forestry:beePrincess", 0, "");
    private static final ItemKey DRONE_KEY = ItemKey.of("forestry:beeDrone", 0, "");
    private static final ItemKey QUEEN_KEY = ItemKey.of("forestry:beeQueen", 0, "");
    private static final ItemKey PRODUCT_KEY = ItemKey.of("minecraft:honeyDrop", 0, "");
    private static final ItemKey COMB_KEY = ItemKey.of("forestry:beeComb", 0, "");

    private static BeeHiveSlot empty(Role role, int index) {
        return BeeHiveSlot.empty(role, index);
    }

    private static BeeUnit unit(BeeSpeciesId species, BeeUnitKind kind, ItemKey key, Confidence confidence) {
        return new BeeUnit(key, species, kind, BeeGenome.empty(),
                BeeEvidence.observed("test", "v1", 5L, confidence, "slot"));
    }

    private static BeeUnit princess(Confidence confidence) {
        return unit(A, BeeUnitKind.PRINCESS, PRINCESS_KEY, confidence);
    }

    private static BeeUnit drone(Confidence confidence) {
        return unit(B, BeeUnitKind.DRONE, DRONE_KEY, confidence);
    }

    private static BeeUnit queen(Confidence confidence) {
        return unit(A, BeeUnitKind.QUEEN, QUEEN_KEY, confidence);
    }

    private static BeeHiveModel observed(List<BeeHiveSlot> slots, BeeUnit queen, List<BeeUnit> princesses,
            List<BeeUnit> drones, List<ResourceAmount> products, List<Condition> conditions,
            Confidence confidence, SourceStatus status, List<BeeDiagnostic> diagnostics) {
        return BeeHiveModel.observe(POS, BeeHiveKind.APIARY, slots, queen, princesses, drones, products,
                conditions, 5L, confidence, status, diagnostics);
    }

    @Test
    void unloadedOrUnknownHiveIsNeverEmpty() {
        BeeHiveModel unloaded = BeeHiveModel.unloaded(POS, BeeHiveKind.APIARY, 9L, SourceStatus.PARTIAL,
                List.of(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "someField")));
        assertFalse(unloaded.loaded());
        assertEquals(BeeHiveState.UNKNOWN, unloaded.state());
        assertFalse(unloaded.emptyConfirmed());
        assertEquals(Confidence.UNKNOWN, unloaded.confidence());
        assertTrue(unloaded.slots().isEmpty());
        assertNull(unloaded.queen());
        assertTrue(unloaded.units().isEmpty());
        assertTrue(unloaded.products().isEmpty());
        assertTrue(unloaded.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertTrue(unloaded.hasDiagnostic(BeeDiagnostics.REFLECTION_DEGRADED));
        assertEquals(0, unloaded.dim());
        assertEquals(POS, unloaded.pos());
        assertFalse(unloaded.actionable());

        BeeHiveModel unknownKind = BeeHiveModel.observe(POS, BeeHiveKind.UNKNOWN, List.of(), null, List.of(),
                List.of(), List.of(), List.of(), 9L, Confidence.OBSERVED, SourceStatus.READY);
        assertEquals(BeeHiveState.UNKNOWN, unknownKind.state());
        assertTrue(unknownKind.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertFalse(unknownKind.emptyConfirmed());

        BeeHiveModel estimated = observed(List.of(), null, List.of(), List.of(), List.of(), List.of(),
                Confidence.ESTIMATED, SourceStatus.READY, List.of());
        assertEquals(BeeHiveState.UNKNOWN, estimated.state());
        assertTrue(estimated.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertFalse(estimated.actionable());

        BeeHiveModel stale = observed(List.of(), null, List.of(), List.of(), List.of(), List.of(),
                Confidence.OBSERVED, SourceStatus.PARTIAL,
                List.of(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "fieldMissing")));
        assertEquals(BeeHiveState.UNKNOWN, stale.state());
        assertFalse(stale.emptyConfirmed());
        assertTrue(stale.hasDiagnostic(BeeDiagnostics.REFLECTION_DEGRADED));
        assertTrue(stale.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertFalse(stale.actionable());

        BeeHiveModel partial = observed(List.of(), null, List.of(), List.of(), List.of(), List.of(),
                Confidence.OBSERVED, SourceStatus.PARTIAL, List.of());
        assertEquals(BeeHiveState.UNKNOWN, partial.state());
        assertFalse(partial.emptyConfirmed());
        assertFalse(partial.actionable());
        assertTrue(partial.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        // PARTIAL with an actually observed queen can still derive an observable non-empty state.
        BeeHiveModel partialBreeding = observed(List.of(), queen(Confidence.OBSERVED), List.of(), List.of(),
                List.of(), List.of(), Confidence.OBSERVED, SourceStatus.PARTIAL,
                List.of(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "someMember")));
        assertEquals(BeeHiveState.BREEDING, partialBreeding.state());
        assertTrue(partialBreeding.actionable());
    }

    @Test
    void emptyBreedingIdleAndProducingAreDerivedFromObservedFactsOnly() {
        assertEquals(BeeHiveState.EMPTY, observed(List.of(), null, List.of(), List.of(), List.of(), List.of(),
                Confidence.CONFIRMED, SourceStatus.READY, List.of()).state());
        // Frames without any bee or product do not make a confirmed empty hive non-empty.
        BeeHiveSlot frame = BeeHiveSlot.item(Role.FRAME, 0, ItemKey.of("forestry:frameImpregnated", 0, ""), 1L);
        assertEquals(BeeHiveState.EMPTY, observed(List.of(frame), null, List.of(), List.of(), List.of(), List.of(),
                Confidence.OBSERVED, SourceStatus.READY, List.of()).state());
        // Lone princess or lone drones are legal but not breeding.
        assertEquals(BeeHiveState.IDLE, observed(List.of(), null, List.of(princess(Confidence.OBSERVED)),
                List.of(), List.of(), List.of(), Confidence.OBSERVED, SourceStatus.READY, List.of()).state());
        assertEquals(BeeHiveState.IDLE, observed(List.of(), null, List.of(), List.of(drone(Confidence.OBSERVED)),
                List.of(), List.of(), Confidence.OBSERVED, SourceStatus.READY, List.of()).state());
        // Princess + drone, or an observed paired queen, is breeding.
        assertEquals(BeeHiveState.BREEDING, observed(List.of(), null, List.of(princess(Confidence.OBSERVED)),
                List.of(drone(Confidence.OBSERVED)), List.of(), List.of(), Confidence.OBSERVED,
                SourceStatus.READY, List.of()).state());
        assertEquals(BeeHiveState.BREEDING, observed(List.of(), queen(Confidence.OBSERVED), List.of(), List.of(),
                List.of(), List.of(), Confidence.OBSERVED, SourceStatus.READY, List.of()).state());
        // Observed products with bees are producing; empty amount zero is not a product.
        assertEquals(BeeHiveState.BREEDING, observed(List.of(), queen(Confidence.OBSERVED), List.of(), List.of(),
                List.of(ResourceAmount.items(PRODUCT_KEY, 0L)), List.of(), Confidence.OBSERVED,
                SourceStatus.READY, List.of()).state());
        BeeHiveSlot output = BeeHiveSlot.item(Role.OUTPUT, 6, PRODUCT_KEY, 2L);
        BeeHiveSlot emptyOutput = empty(Role.OUTPUT, 7);
        BeeHiveModel producing = observed(List.of(output, emptyOutput), queen(Confidence.OBSERVED), List.of(), List.of(),
                List.of(ResourceAmount.items(PRODUCT_KEY, 2L)), List.of(), Confidence.OBSERVED,
                SourceStatus.READY, List.of());
        assertEquals(BeeHiveState.PRODUCING, producing.state());
        // Products without any observed bee are never claimed as active production.
        assertEquals(BeeHiveState.IDLE, observed(List.of(output, emptyOutput), null, List.of(), List.of(),
                List.of(ResourceAmount.items(PRODUCT_KEY, 2L)), List.of(), Confidence.OBSERVED,
                SourceStatus.READY, List.of()).state());
        assertEquals(List.of(ResourceAmount.items(PRODUCT_KEY, 2L)), producing.products());
    }

    @Test
    void fullProductSlotsOrViolatedConditionsBlockWithoutPredictingProducts() {
        BeeHiveSlot[] outputs = new BeeHiveSlot[9];
        for (int i = 0; i < outputs.length; i++) {
            outputs[i] = BeeHiveSlot.item(Role.OUTPUT, 6 + i, PRODUCT_KEY, 1L);
        }
        BeeHiveModel full = observed(List.of(outputs), queen(Confidence.OBSERVED), List.of(), List.of(),
                List.of(ResourceAmount.items(PRODUCT_KEY, 9L)), List.of(), Confidence.OBSERVED,
                SourceStatus.READY, List.of());
        assertEquals(BeeHiveState.BLOCKED, full.state());
        assertTrue(full.productSlotsFull());
        assertEquals(9, full.productSlots().size());
        assertEquals(List.of(ResourceAmount.items(PRODUCT_KEY, 9L)), full.products());
        // One empty product slot is not full, and the hive is producing with actual outputs only.
        List<BeeHiveSlot> oneFree = new ArrayList<>(List.of(outputs));
        oneFree.set(4, empty(Role.OUTPUT, 10));
        BeeHiveModel notFull = observed(oneFree, queen(Confidence.OBSERVED), List.of(), List.of(),
                List.of(ResourceAmount.items(PRODUCT_KEY, 8L)), List.of(), Confidence.OBSERVED,
                SourceStatus.READY, List.of());
        assertEquals(BeeHiveState.PRODUCING, notFull.state());
        assertFalse(notFull.productSlotsFull());
        // An observed unsatisfied condition blocks breeding even with plenty of bees.
        BeeHiveModel violated = observed(List.of(), queen(Confidence.OBSERVED), List.of(),
                List.of(drone(Confidence.OBSERVED)), List.of(),
                List.of(Condition.violated("weather:rain"), Condition.unknown("flower:red")),
                Confidence.OBSERVED, SourceStatus.READY, List.of());
        assertEquals(BeeHiveState.BLOCKED, violated.state());
        // Unobserved/unknown conditions alone are not observed violations.
        BeeHiveModel uncertain = observed(List.of(), queen(Confidence.OBSERVED), List.of(), List.of(),
                List.of(), List.of(Condition.unobserved("weather:rain"), Condition.unknown("flower:red")),
                Confidence.OBSERVED, SourceStatus.READY, List.of());
        assertEquals(BeeHiveState.BREEDING, uncertain.state());
    }

    @Test
    void observationsAreNormalizedAndInvalidShapesRejected() {
        BeeHiveSlot later = BeeHiveSlot.item(Role.OUTPUT, 7, PRODUCT_KEY, 1L);
        BeeHiveSlot earlier = empty(Role.OUTPUT, 6);
        BeeUnit droneB = drone(Confidence.OBSERVED);
        BeeUnit droneA = unit(A, BeeUnitKind.DRONE, DRONE_KEY, Confidence.OBSERVED);
        BeeHiveModel model = observed(List.of(later, earlier), null, List.of(), List.of(droneB, droneA),
                List.of(), List.of(Condition.unknown("z"), Condition.observed("a")), Confidence.OBSERVED,
                SourceStatus.READY, List.of(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "z"),
                        BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "a")));
        assertEquals(List.of(6, 7), model.slots().stream().map(BeeHiveSlot::index).toList());
        assertEquals(A, model.drones().get(0).species());
        assertEquals(B, model.drones().get(1).species());
        assertEquals(5L, model.drones().get(0).evidence().observedAtTick());
        assertEquals(List.of("a", "z"), model.conditions().stream().map(Condition::key).toList());
        assertEquals(List.of("a", "z"), model.diagnostics().stream().map(BeeDiagnostic::detail).toList());
        assertEquals(2, model.units().size());
        assertEquals(POS, model.pos());

        assertThrows(IllegalArgumentException.class, () -> BeeHiveModel.observe(POS, BeeHiveKind.APIARY,
                List.of(), drone(Confidence.OBSERVED), List.of(), List.of(), List.of(), List.of(), 5L,
                Confidence.OBSERVED, SourceStatus.READY));
        assertThrows(IllegalArgumentException.class, () -> BeeHiveModel.observe(POS, BeeHiveKind.APIARY,
                List.of(), null, List.of(drone(Confidence.OBSERVED)), List.of(), List.of(), List.of(), 5L,
                Confidence.OBSERVED, SourceStatus.READY));
        assertThrows(IllegalArgumentException.class, () -> BeeHiveModel.observe(POS, BeeHiveKind.APIARY,
                List.of(), null, List.of(), List.of(princess(Confidence.OBSERVED)), List.of(), List.of(), 5L,
                Confidence.OBSERVED, SourceStatus.READY));
        assertThrows(IllegalArgumentException.class, () -> BeeHiveModel.observe(POS, BeeHiveKind.APIARY,
                List.of(empty(Role.OUTPUT, 6), empty(Role.OUTPUT, 6)), null, List.of(), List.of(), List.of(),
                List.of(), 5L, Confidence.OBSERVED, SourceStatus.READY));
        assertThrows(IllegalArgumentException.class, () -> BeeHiveModel.observe(POS, BeeHiveKind.APIARY,
                List.of(), null, List.of(), List.of(), List.of(), List.of(), -1L, Confidence.OBSERVED,
                SourceStatus.READY));
        assertThrows(NullPointerException.class, () -> BeeHiveModel.observe(null, BeeHiveKind.APIARY,
                List.of(), null, List.of(), List.of(), List.of(), List.of(), 5L, Confidence.OBSERVED,
                SourceStatus.READY));
        assertThrows(IllegalArgumentException.class, () -> BeeHiveSlot.item(Role.PRODUCT, 0, PRODUCT_KEY, -1L));
        assertThrows(IllegalArgumentException.class, () -> new BeeHiveSlot(Role.PRODUCT, 0, null, 1L));
        assertThrows(IllegalArgumentException.class, () -> empty(Role.FRAME, -1));
        assertThrows(IllegalArgumentException.class, () -> empty(Role.FRAME, 4097));
        assertThrows(NullPointerException.class, () -> BeeHiveModel.unloaded(POS, null, 1L, SourceStatus.READY,
                List.of()));
    }

    @Test
    void stockCountsOnlyActionableIdentifiedUnitsAndHiveSupplyWhenActionable() {
        BeeUnit usablePrincess = princess(Confidence.OBSERVED);
        BeeUnit confirmedDrone = drone(Confidence.CONFIRMED);
        BeeUnit estimatedPrincess = princess(Confidence.ESTIMATED);
        BeeUnit unknownPrincess = BeeUnit.unknownSpecies(PRINCESS_KEY, BeeUnitKind.PRINCESS, BeeGenome.empty(),
                BeeEvidence.observed("test", "v1", 5L, Confidence.OBSERVED, ""));
        BeeStock stock = BeeStock.of(List.of(usablePrincess, confirmedDrone, estimatedPrincess, unknownPrincess),
                List.of(new BeeStock.ProductObservation(ResourceAmount.items(PRODUCT_KEY, 2L),
                        BeeEvidence.observed("test", "v1", 5L, Confidence.OBSERVED, ""))));
        assertEquals(1L, stock.count(A, BeeUnitKind.PRINCESS));
        assertEquals(1L, stock.count(B, BeeUnitKind.DRONE));
        assertEquals(1L, stock.countSpecies(A));
        assertTrue(stock.hasUsable(A, BeeUnitKind.PRINCESS));
        assertFalse(stock.hasUsable(A, BeeUnitKind.DRONE));
        assertFalse(stock.hasUsable(null, BeeUnitKind.PRINCESS));
        assertFalse(stock.hasUsable(A, null));
        assertEquals(4, stock.units().size());
        assertEquals(1, stock.actionableProducts().size());
        assertEquals(1, stock.actionableUnits().stream().filter(unit -> unit.species() == null).count());
        // Rejected product observation with zero amount never exists.
        assertThrows(IllegalArgumentException.class, () -> new BeeStock.ProductObservation(
                ResourceAmount.items(PRODUCT_KEY, 0L), BeeEvidence.observed("test", "v1", 5L, Confidence.OBSERVED, "")));

        BeeStock withHive = stock.plusHive(observed(List.of(), queen(Confidence.OBSERVED), List.of(),
                List.of(), List.of(), List.of(), Confidence.OBSERVED, SourceStatus.READY, List.of()));
        assertEquals(1L, withHive.count(A, BeeUnitKind.QUEEN));
        assertEquals(2L, withHive.countSpecies(A));
        BeeStock withUnknownHive = stock.plusHive(BeeHiveModel.unloaded(POS, BeeHiveKind.APIARY, 5L,
                SourceStatus.PARTIAL, List.of()));
        assertEquals(1L, withUnknownHive.count(A, BeeUnitKind.PRINCESS));
        assertFalse(withUnknownHive.hasUsable(B, BeeUnitKind.QUEEN));
        assertTrue(withUnknownHive.diagnostics().stream().anyMatch(d -> d.code().equals(BeeDiagnostics.HIVE_UNREADABLE)));
        assertEquals(2, stock.merge(BeeStock.of(List.of(confirmedDrone), List.of())).count(B, BeeUnitKind.DRONE));
        assertEquals(0L, BeeStock.empty().countSpecies(A));
    }

    @Test
    void storageAssemblyRequiresActionableSnapshotAndExplicitIdentifiedUnits() {
        StorageId storageId = new StorageId("player:0");
        ItemKey princessKey = PRINCESS_KEY;
        ItemKey unknownKey = ItemKey.of("minecraft:dirt", 0, "");
        ItemKey unknownIdentityKey = ItemKey.of("forestry:beePrincess", 3, "");
        Map<ItemKey, BeeUnit> identified = new LinkedHashMap<>();
        identified.put(princessKey, unit(A, BeeUnitKind.PRINCESS, princessKey, Confidence.ESTIMATED));
        identified.put(unknownIdentityKey, BeeUnit.unknownSpecies(unknownIdentityKey, BeeUnitKind.PRINCESS,
                BeeGenome.empty(), BeeEvidence.observed("template", "v1", 1L, Confidence.OBSERVED, "")));

        StorageSnapshot snapshot = new StorageSnapshot(storageId, 77L, 3L, Source.PLAYER_INVENTORY,
                com.gtnhrts.rts.api.storage.Confidence.CONFIRMED,
                List.of(new StorageEntry(new SlotRef(storageId, 1), unknownKey, 5L, Unit.COUNT, 64,
                                com.gtnhrts.rts.api.storage.Confidence.CONFIRMED, 77L),
                        new StorageEntry(new SlotRef(storageId, 2), princessKey, 2L, Unit.COUNT, 64,
                                com.gtnhrts.rts.api.storage.Confidence.CONFIRMED, 77L),
                        new StorageEntry(new SlotRef(storageId, 3), unknownIdentityKey, 1L, Unit.COUNT, 64,
                                com.gtnhrts.rts.api.storage.Confidence.CONFIRMED, 77L),
                        new StorageEntry(new SlotRef(storageId, 4), princessKey, 3L, Unit.COUNT, 64,
                                com.gtnhrts.rts.api.storage.Confidence.ESTIMATED, 77L)),
                List.of());
        BeeStock stock = BeeStock.fromStorage(snapshot, identified);
        assertEquals(2L, stock.count(A, BeeUnitKind.PRINCESS));
        assertEquals(2, stock.units().size());
        BeeUnit first = stock.units().get(0);
        assertEquals("storage", first.evidence().source());
        assertEquals(77L, first.evidence().observedAtTick());
        assertEquals(Confidence.CONFIRMED, first.evidence().confidence());
        assertEquals("rev:3", first.evidence().dataVersion());
        assertTrue(stock.actionableUnits().stream().allMatch(BeeUnit::actionable));
        assertTrue(stock.diagnosticCodes().contains(BeeDiagnostics.IDENTITY_UNKNOWN));

        StorageSnapshot estimatedSnapshot = new StorageSnapshot(storageId, 77L, 3L, Source.CACHE,
                com.gtnhrts.rts.api.storage.Confidence.ESTIMATED,
                snapshot.entries(), List.of());
        BeeStock stale = BeeStock.fromStorage(estimatedSnapshot, identified);
        assertEquals(0, stale.units().size());
        assertTrue(stale.diagnosticCodes().contains(BeeDiagnostics.SNAPSHOT_STALE));
        BeeStock empty = BeeStock.fromStorage(snapshot, Map.of());
        assertEquals(0, empty.units().size());
        assertTrue(empty.diagnostics().stream().noneMatch(d -> d.code().equals(BeeDiagnostics.IDENTITY_UNKNOWN)));
        assertThrows(NullPointerException.class, () -> BeeStock.fromStorage(null, identified));
        assertThrows(NullPointerException.class, () -> BeeStock.fromStorage(snapshot, null));
    }
}
