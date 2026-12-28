package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.PutItemAction.PutSlotPolicy;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry.StorageSelector;
import com.gtnhrts.world.StorageAccessConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StorageReturnPolicyTest {
    @Test
    void barrelBesideExtruderAcceptsItsOwnBorrowedDieButNotUnrelatedLeftovers() {
        assertTrue(StorageReturnPolicy.allowedDestination(true, true, true));
        assertFalse(StorageReturnPolicy.allowedDestination(false, true, true));
        assertFalse(StorageReturnPolicy.allowedDestination(true, false, true));
        assertTrue(StorageReturnPolicy.allowedDestination(false, true, false));
    }

    @Test
    void fullChestMustHaveRoomForTheWholeReceiptBeforeAClick(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("return.properties").toFile());
        var full = new BlockPos3(10, 64, 0);
        var fallback = new BlockPos3(2, 64, 0);
        cfg.setDepositPriority(full, 20);
        var open = OrderStorageReturns.byproductCandidate(fallback, 1, 0, 64, 4);
        var tooLittle = OrderStorageReturns.byproductCandidate(full, 0, 63, 64, 4);
        var enough = OrderStorageReturns.byproductCandidate(full, 0, 60, 64, 4);
        assertEquals(fallback, StorageSelector.selectByproductDeposit(List.of(tooLittle, open), fallback, cfg));
        assertEquals(full, StorageSelector.selectByproductDeposit(List.of(open, enough), fallback, cfg));
        assertNull(StorageSelector.selectByproductDeposit(List.of(tooLittle), fallback, cfg));
        assertEquals(0, OrderStorageReturns.byproductCandidate(full, 0, 64, 64, 1).freeSlots);
    }

    @Test
    void defaultGroupUsesReusableInputsAndExplicitRulesNeverMatchTranslatedNames() {
        var die = new ItemKey("gregtech:shape", 12, "模具", Set.of("myCustomDie"));
        assertTrue(StorageReturnPolicy.applies("tools", die, true));
        assertTrue(StorageReturnPolicy.applies("tools", GtCraftTools.Role.HARD_HAMMER.key(), false));
        assertFalse(StorageReturnPolicy.applies("", die, true));
        assertFalse(StorageReturnPolicy.applies("tools", die, false));
        assertTrue(StorageReturnPolicy.applies("ore:myCustomDie", die, false));
        assertTrue(StorageReturnPolicy.applies("gregtech:shape@12", die, false));
        assertTrue(StorageReturnPolicy.applies("gregtech:shape", die, false));
        assertFalse(StorageReturnPolicy.applies("gregtech:shape@13", die, true));
        assertFalse(StorageReturnPolicy.applies("模具", die, false));
        assertFalse(StorageReturnPolicy.applies("tools", ItemKey.fluid("water"), true));
        assertEquals("tools, ore:myCustomDie, gregtech:shape@12", StorageReturnPolicy.normalize(
                "tools， ore:myCustomDie; tools gregtech:shape@12"));
        assertNull(StorageReturnPolicy.normalize("gregtech:shape@oops"));
        assertNull(StorageReturnPolicy.normalize("gregtech:shape@77777"));
    }

    @Test
    void surplusCircuitsAreReturnedButTheHatchAndNewMachineToolsStayWithThePlayer() {
        var target = ItemKey.of("test:energy_hatch");
        var circuit = ItemKey.of("gregtech:gt.metaitem.03", 32065);
        var lens = ItemKey.of("gregtech:gt.metaitem.01", 24528);
        var die = ItemKey.of("test:pipe_die");
        var recipe = new RecipeStep("sample", RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder", 2, -1, 20,
                List.of(IngredientSpec.consumed(circuit, 2), IngredientSpec.nonConsumedCatalyst(die)),
                null, false, target, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1, Map.of(circuit, 2), List.of(die));
        var plan = ProductionPlan.ok(target, 1, List.of(stage), Map.of(), Map.of(), null);
        var order = new OrderStorageReturns();
        assertFalse(order.trackOutput(plan, target));
        assertFalse(order.trackOutput(plan, lens));
        assertFalse(order.trackOutput(plan, die));
        assertTrue(order.trackOutput(plan, circuit));
        var keep = new java.util.HashSet<ItemKey>();
        order.protectLoans(keep);
        assertEquals(Set.of(lens, die), keep);
        assertEquals(2, StorageReturnPolicy.available(4, 5, 3, 5, 3));
    }

    @Test
    void originalStockAndOriginalSlotsBothRemainProtected() {
        assertEquals(0, StorageReturnPolicy.available(1, 1, 1, 1, 0), "borrowed tool broke");
        assertEquals(0, StorageReturnPolicy.available(1, 2, 1, 1, 1), "personal tool in its original slot");
        assertEquals(1, StorageReturnPolicy.available(1, 2, 1, 1, 0), "tool came back in a new slot");
        assertEquals(3, StorageReturnPolicy.available(8, 13, 10, 13, 10), "five byproducts were consumed");
        assertEquals(2, StorageReturnPolicy.available(2, 20, 10, 20, 10), "unrelated inventory increase");
        assertEquals(0, StorageReturnPolicy.available(0, 12, 10, 12, 10), "no receipt");
    }

    @Test
    void aReturnRequiresExactCreditToTheDestinationAndMatchingDecreaseInTheChosenSlot() {
        assertTrue(PutSlotPolicy.confirmedReturn(2, 2, 2, 2));
        assertTrue(PutSlotPolicy.confirmedReturn(2, 1, 1, 1), "first stack accepted only one");
        assertFalse(PutSlotPolicy.confirmedReturn(2, 0, 0, 0));
        assertFalse(PutSlotPolicy.confirmedReturn(2, 2, 2, 0), "missing chest acknowledgement");
        assertFalse(PutSlotPolicy.confirmedReturn(2, 2, 0, 2), "personal item left another slot");
        assertFalse(PutSlotPolicy.confirmedReturn(2, 2, 2, 3), "concurrent deposit");
        assertFalse(PutSlotPolicy.confirmedReturn(2, 3, 3, 3), "over-delivery");
        assertFalse(PutSlotPolicy.confirmedReturn(1, 1, 1, -1), "stale ME snapshot");
    }

    @Test
    void replanKeepsOnlyThisOrdersLiveContainerReceipts() {
        var key = ItemKey.of("test:target");
        var first = new JobRecoveryManager.RecoverySnapshot(key, 8, 0, true, List.of(), 0L).bind("first");
        var resumed = first.forEntry(8, Map.of()).checkpoint(true, List.of(), 1L)
                .withFluidBalances(List.of()).afterHarvest(1).receivedTarget(1);
        assertSame(first.returns, resumed.returns);
        var another = new JobRecoveryManager.RecoverySnapshot(key, 8, 0, true, List.of(), 0L).bind("second");
        assertNotSame(first.returns, another.returns);
    }
}
