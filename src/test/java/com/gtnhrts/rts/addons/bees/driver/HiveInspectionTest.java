package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.BeeTestSupport;
import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.FakeBeeWorld;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.bees.driver.BeeHiveInspector.HiveInspection;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeEvidence;
import com.gtnhrts.rts.addons.bees.model.BeeGenome;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeHiveSlot;
import com.gtnhrts.rts.addons.bees.model.BeeHiveState;
import com.gtnhrts.rts.addons.bees.model.BeeMutationRule;
import com.gtnhrts.rts.addons.bees.model.BeeSourcePolicy;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class HiveInspectionTest {
    @Test
    void unloadedUnreadableAndPartialEmptyNeverBecomeEmptyHive() {
        WorldPos pos = BeeTestSupport.POS1;
        BeeHiveModel unloaded = BeeHiveModel.unloaded(pos, BeeHiveKind.APIARY, 5L,
                BeeDiagnostics.SourceStatus.READY, List.of());
        HiveInspection missing = BeeHiveInspector.inspect("h1", unloaded, false);
        assertFalse(missing.loaded());
        assertEquals(BeeHiveState.UNKNOWN, missing.state());
        assertEquals(BeeHiveInspector.Conclusion.UNKNOWN, missing.conclusion());
        assertTrue(missing.has(BeeHiveInspector.Issue.UNLOADED));
        assertFalse(missing.has(BeeHiveInspector.Issue.NO_SOURCE));
        assertEquals(0, missing.unitTotal());
        assertTrue(missing.products().isEmpty());
        assertEquals(5L, missing.observedAtTick());

        BeeHiveModel unknown = BeeHiveModel.observe(pos, BeeHiveKind.UNKNOWN, List.of(), null, List.of(), List.of(),
                List.of(), List.of(), 6L, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
        HiveInspection unreadable = BeeHiveInspector.inspect("h1", unknown, false);
        assertTrue(unreadable.loaded());
        assertEquals(BeeHiveInspector.Conclusion.UNKNOWN, unreadable.conclusion());
        assertTrue(unreadable.has(BeeHiveInspector.Issue.UNREADABLE));

        BeeHiveModel partial = BeeHiveModel.observe(pos, BeeHiveKind.APIARY, List.of(), null, List.of(), List.of(),
                List.of(), List.of(), 7L, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.PARTIAL);
        HiveInspection incomplete = BeeHiveInspector.inspect("h1", partial, false);
        assertEquals(BeeHiveState.UNKNOWN, incomplete.state());
        assertEquals(BeeHiveInspector.Conclusion.UNKNOWN, incomplete.conclusion());
        assertTrue(incomplete.has(BeeHiveInspector.Issue.UNREADABLE));
        assertTrue(incomplete.diagnostics().stream().anyMatch(d -> d.code().equals(BeeDiagnostics.HIVE_UNREADABLE)));
    }

    @Test
    void emptyHiveIsOnlyReadyBreedWithActionableStockAndOccupiedAlwaysBlocks() {
        WorldPos pos = BeeTestSupport.POS1;
        BeeHiveModel empty = BeeTestSupport.emptyHive(pos, 10L);
        HiveInspection bare = BeeHiveInspector.inspect("h1", empty, false);
        assertEquals(BeeHiveState.EMPTY, bare.state());
        assertEquals(BeeHiveInspector.Conclusion.READY_BREED, bare.conclusion());
        assertTrue(bare.issues().isEmpty());
        HiveInspection noStock = BeeHiveInspector.inspect("h1", empty, false, BeeStock.empty(), BeeSourcePolicy.strict());
        assertTrue(noStock.has(BeeHiveInspector.Issue.NO_SOURCE));
        assertEquals(BeeHiveInspector.Conclusion.BLOCKED, noStock.conclusion());
        BeeUnit parent = BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "parent");
        HiveInspection withStock = BeeHiveInspector.inspect("h1", empty, false,
                BeeStock.of(List.of(parent), List.of()), BeeSourcePolicy.strict());
        assertEquals(BeeHiveInspector.Conclusion.READY_BREED, withStock.conclusion());
        assertTrue(withStock.issues().isEmpty());
        HiveInspection occupied = BeeHiveInspector.inspect("h1", empty, true);
        assertTrue(occupied.has(BeeHiveInspector.Issue.OCCUPIED));
        assertEquals(BeeHiveInspector.Conclusion.BLOCKED, occupied.conclusion());
    }

    @Test
    void observedProductsWinExceptForOccupiedAndSlotOrConditionBlocks() {
        WorldPos pos = BeeTestSupport.POS1;
        BeeHiveModel producing = BeeTestSupport.productHive(pos, BeeTestSupport.product(4), 11L);
        HiveInspection collect = BeeHiveInspector.inspect("h1", producing, false);
        assertEquals(BeeHiveInspector.Conclusion.READY_COLLECT, collect.conclusion());
        assertEquals(4, collect.productAmount(BeeTestSupport.productKey()));
        assertEquals(1, collect.products().size());
        assertFalse(collect.products().isEmpty());
        HiveInspection busy = BeeHiveInspector.inspect("h1", producing, true);
        assertEquals(BeeHiveInspector.Conclusion.BLOCKED, busy.conclusion());
        assertTrue(busy.has(BeeHiveInspector.Issue.OCCUPIED));
        HiveInspection occupiedEvenWithProduct = BeeHiveInspector.inspect("h1", producing, true, null, null);
        assertEquals(BeeHiveInspector.Conclusion.BLOCKED, occupiedEvenWithProduct.conclusion());

        ItemKey clutter = ItemKey.of("test:unknown_product", 0, "x");
        List<BeeHiveSlot> full = List.of(BeeHiveSlot.item(BeeHiveSlot.Role.PRODUCT, 0, clutter, 1),
                BeeHiveSlot.item(BeeHiveSlot.Role.PRODUCT, 1, clutter, 1));
        BeeHiveModel fullModel = BeeHiveModel.observe(pos, BeeHiveKind.APIARY, full, null, List.of(), List.of(),
                List.of(), List.of(), 12L, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
        assertEquals(BeeHiveState.BLOCKED, fullModel.state());
        HiveInspection fullInspection = BeeHiveInspector.inspect("h1", fullModel, false);
        assertTrue(fullInspection.has(BeeHiveInspector.Issue.SLOT_FULL));
        assertEquals(BeeHiveInspector.Conclusion.BLOCKED, fullInspection.conclusion());

        BeeHiveModel blocked = BeeHiveModel.observe(pos, BeeHiveKind.APIARY, List.of(), null, List.of(), List.of(),
                List.of(), List.of(BeeMutationRule.Condition.violated("weather")), 13L, Confidence.OBSERVED,
                BeeDiagnostics.SourceStatus.READY);
        assertEquals(BeeHiveState.BLOCKED, blocked.state());
        HiveInspection blockedInspection = BeeHiveInspector.inspect("h1", blocked, false);
        assertTrue(blockedInspection.has(BeeHiveInspector.Issue.CONDITION_BLOCKED));
        assertEquals(BeeHiveInspector.Conclusion.BLOCKED, blockedInspection.conclusion());
    }

    @Test
    void countsOnlyActionableKnownUnitsAndLastSourceIssueFollowsP125Policy() {
        BeeUnit queen = BeeTestSupport.unit(BeeTestSupport.C, BeeUnitKind.QUEEN, "queen");
        List<BeeHiveSlot> slots = List.of(BeeHiveSlot.item(BeeHiveSlot.Role.QUEEN, 0, queen.itemKey(), 1));
        BeeHiveModel model = BeeHiveModel.observe(BeeTestSupport.POS1, BeeHiveKind.APIARY, slots, queen,
                List.of(), List.of(), List.of(), List.of(), 14L, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
        assertEquals(BeeHiveState.BREEDING, model.state());
        HiveInspection waiting = BeeHiveInspector.inspect("h1", model, false);
        assertEquals(BeeHiveInspector.Conclusion.WAIT, waiting.conclusion());
        assertEquals(1, waiting.unitCounts().get(BeeUnitKind.QUEEN));
        assertEquals(0, waiting.unitCounts().get(BeeUnitKind.PRINCESS));
        assertTrue(waiting.issues().isEmpty());

        BeeStock stock = BeeStock.of(List.of(queen), List.of());
        HiveInspection protectedLast = BeeHiveInspector.inspect("h1", model, false, stock, BeeSourcePolicy.strict());
        assertTrue(protectedLast.has(BeeHiveInspector.Issue.LAST_SOURCE));
        assertEquals(BeeHiveInspector.Conclusion.BLOCKED, protectedLast.conclusion());
        HiveInspection unprotected = BeeHiveInspector.inspect("h1", model, false, stock, BeeSourcePolicy.none());
        assertFalse(unprotected.has(BeeHiveInspector.Issue.LAST_SOURCE));
        assertEquals(BeeHiveInspector.Conclusion.WAIT, unprotected.conclusion());
        BeeStock doubled = stock.merge(stock);
        HiveInspection enough = BeeHiveInspector.inspect("h1", model, false, doubled, BeeSourcePolicy.strict());
        assertFalse(enough.has(BeeHiveInspector.Issue.LAST_SOURCE));

        BeeUnit unknown = BeeUnit.unknownSpecies(ItemKey.of("test:bee", 0, "mystery"), BeeUnitKind.PRINCESS,
                BeeGenome.empty(), BeeEvidence.observed("test", "v1", 14L, Confidence.OBSERVED, ""));
        BeeHiveModel mystery = BeeHiveModel.observe(BeeTestSupport.POS1, BeeHiveKind.APIARY, List.of(), null,
                List.of(unknown), List.of(), List.of(), List.of(), 14L, Confidence.OBSERVED,
                BeeDiagnostics.SourceStatus.READY);
        HiveInspection unknownInspection = BeeHiveInspector.inspect("h1", mystery, false);
        assertEquals(0, unknownInspection.unitTotal());
        assertTrue(unknownInspection.has(BeeHiveInspector.Issue.UNREADABLE));
    }

    @Test
    void inspectionsAreImmutableAndStable() {
        HiveInspection a = BeeHiveInspector.inspect("h1", BeeTestSupport.productHive(BeeTestSupport.POS1, BeeTestSupport.product(2), 20L), false);
        HiveInspection b = BeeHiveInspector.inspect("h1", BeeTestSupport.productHive(BeeTestSupport.POS1, BeeTestSupport.product(2), 20L), false);
        assertEquals(a, b);
        assertThrows(UnsupportedOperationException.class, () -> a.unitCounts().clear());
        assertThrows(UnsupportedOperationException.class, () -> a.products().clear());
        assertThrows(UnsupportedOperationException.class, () -> a.issues().clear());
        assertThrows(UnsupportedOperationException.class, () -> a.diagnostics().clear());
        List<BeeHiveInspector.Issue> ordered = new ArrayList<>(a.issues());
        assertEquals(List.of(), ordered);
    }
}
