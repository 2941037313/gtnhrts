package com.gtnhrts.production.recipe;

import java.util.List;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GtOutputBatchTest {
    private final Item dust = new Item();

    @Test void mixerYieldIncludesEveryGuaranteedStackExactlyOnce() {
        var stacks = new ItemStack[]{new ItemStack(dust, 64, 102), null, new ItemStack(dust, 27, 102)};
        var batch = GtOutputBatch.of(stacks, null, 0);
        assertEquals(new GtOutputBatch(0, 91, 2), batch);
        assertEquals(batch, GtOutputBatch.of(stacks, new int[]{10000}, 2));
        assertTrue(batch.includes(stacks, null, 2));
        assertFalse(batch.includes(stacks, null, 1));
        assertEquals(0, GtOutputBatch.of(stacks, null, 1).amount());
    }

    @Test void distinctChanceDamageAndTaggedOutputsStayIndependent() {
        var tagged = new ItemStack(dust, 3, 102);
        tagged.setTagCompound(new NBTTagCompound());
        tagged.getTagCompound().setString("variant", "other");
        var stacks = new ItemStack[]{new ItemStack(dust, 5, 102), new ItemStack(dust, 64, 102),
                new ItemStack(dust, 4, 103), tagged, new ItemStack(new Item(), 3, 102), new ItemStack(dust, 27, 102)};
        int[] chances = {5000, 10000};
        assertEquals(new GtOutputBatch(0, 5, 1), GtOutputBatch.of(stacks, chances, 0));
        var batch = GtOutputBatch.of(stacks, chances, 1);
        assertEquals(new GtOutputBatch(1, 91, 2), batch);
        for (int i : new int[]{0, 2, 3, 4}) assertFalse(batch.includes(stacks, chances, i));
        assertTrue(batch.includes(stacks, chances, 5));
    }

    @Test void splitYieldDoesNotFitASingleOutputMachineAfterPinning() {
        var recipe = mixer().withPrimarySlots(2);
        assertEquals(2, StageMetrics.machineSlots(recipe).itemOut());
        assertEquals(2, StageMetrics.machineSlots(recipe.withPinnedInputs(List.of(), List.of())).itemOut());
        assertEquals(2, StageMetrics.machineSlots(recipe.withPinnedOutput(ItemKey.of("test:other"))).itemOut());
        assertEquals(1, StageMetrics.machineSlots(mixer()).itemOut());
        assertNotEquals(mixer().successfulRouteSignature(), recipe.successfulRouteSignature());
    }

    @Test void overflowCannotBeOrderedAsAnUnrelatedSmallBatch() {
        var stacks = new ItemStack[]{new ItemStack(dust, Integer.MAX_VALUE), new ItemStack(dust, 1)};
        assertEquals(0, GtOutputBatch.of(stacks, null, 0).amount());
    }

    private static RecipeStep mixer() {
        return new RecipeStep("gt:gt.recipe.mixer:0", RecipeStep.Kind.GT_MACHINE, "gt.recipe.mixer", 1, 4,
                200, List.of(), List.of(), false, ItemKey.of("test:dust", 102), 91, List.of());
    }
}
