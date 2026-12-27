package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class SmelteryIngotReceiptsTest {
    private static final ItemKey ORIGINAL = ItemKey.of("IC2:itemIngot", 0);
    private static final ItemKey UNIFIED = ItemKey.of("gregtech:gt.metaitem.01", 11035);
    private static final ItemKey DUST = ItemKey.of("gregtech:gt.metaitem.01", 2035);
    private static final ItemKey COPPER = ItemKey.smelteryFluid("copper.molten");

    private static RecipeStep melt(ItemKey input, ItemKey liquid, int amount) {
        return new RecipeStep("tic_melt:" + input.canonicalKey(), RecipeStep.Kind.TIC_SMELTERY_MELT,
                "tconstruct:smeltery", 0, -1, 80, List.of(IngredientSpec.consumed(input, 1)),
                List.of(), false, liquid, amount, List.of());
    }

    @Test
    void needsTheActualUnifiedIngotRecipeWithTheSameLiquidAndYield() {
        var planned = melt(ORIGINAL, COPPER, 144);
        var registered = List.of(planned, melt(DUST, COPPER, 144),
                melt(UNIFIED, COPPER, 16), melt(UNIFIED, ItemKey.smelteryFluid("iron.molten"), 144));
        assertFalse(SmelteryIngotReceipts.sameMelt(planned, UNIFIED, registered));
        assertFalse(SmelteryIngotReceipts.sameMelt(planned, ORIGINAL, registered));
        assertFalse(SmelteryIngotReceipts.sameMelt(planned, UNIFIED, List.of(melt(UNIFIED, COPPER, 144))));
        assertTrue(SmelteryIngotReceipts.sameMelt(planned, UNIFIED, List.of(planned, melt(UNIFIED, COPPER, 144))));
        assertEquals(List.of(ORIGINAL), planned.inputs.get(0).alternatives);
        assertFalse(planned.inputs.get(0).accepts(UNIFIED));
        assertFalse(ORIGINAL.matches(UNIFIED));
    }

    @Test
    void onlyTheObservedConversionCanReduceThePlannedAmount() {
        var receipt = new SmelteryIngotReceipts.Receipt(1, ORIGINAL, UNIFIED, 2);
        assertEquals(0, receipt.observe(ORIGINAL, 2));
        assertEquals(2, receipt.observe(UNIFIED, 2));
        assertEquals(2, receipt.observe(UNIFIED, 2));
        assertEquals(0, receipt.observe(ORIGINAL, 2));
        assertEquals(0, receipt.observe(UNIFIED, 2));
    }

    @Test
    void aMissingStackDustOrQuantityChangePermanentlyLosesCredit() {
        for (var other : List.of(DUST, ItemKey.of("TConstruct:materials", 9))) {
            var receipt = new SmelteryIngotReceipts.Receipt(2, ORIGINAL, UNIFIED, 2);
            assertEquals(0, receipt.observe(other, 2));
            assertEquals(0, receipt.observe(UNIFIED, 2));
        }
        for (int changed : List.of(0, 1, 3)) {
            var receipt = new SmelteryIngotReceipts.Receipt(2, ORIGINAL, UNIFIED, 2);
            assertEquals(0, receipt.observe(changed == 0 ? null : UNIFIED, changed));
            assertEquals(0, receipt.observe(UNIFIED, 2));
        }
    }

    @Test
    void onlySettledReceiptsNotifyBothObserversOnceAndClearingUnsubscribesBoth() {
        var fetch = new StorageFetchAction(new BlockPos3(3, 64, 5), Map.of(ORIGINAL, 3));
        var returns = new AtomicInteger();
        var melt = new AtomicInteger();
        fetch.onSolidReceipt((key, count) -> returns.addAndGet(count));
        fetch.onMeltReceipt((key, count) -> fail("previous callback must be replaced"));
        fetch.onMeltReceipt((key, count) -> melt.addAndGet(count));
        fetch.beginStorageMove(ORIGINAL, 0, 1, 1);
        assertEquals(RUNNING, fetch.confirmStorageMove(0));
        assertEquals(RUNNING, fetch.confirmStorageMove(1));
        assertEquals(0, melt.get());
        assertEquals(DONE, fetch.confirmStorageMove(1));
        assertEquals(1, melt.get());
        assertEquals(1, returns.get());
        fetch.onSolidReceipt(null);
        fetch.beginStorageMove(ORIGINAL, 1, 1, 1);
        assertEquals(RUNNING, fetch.confirmStorageMove(2));
        assertEquals(RUNNING, fetch.confirmStorageMove(2));
        assertEquals(DONE, fetch.confirmStorageMove(2));
        assertEquals(1, returns.get());
        assertEquals(1, melt.get());
    }
}
