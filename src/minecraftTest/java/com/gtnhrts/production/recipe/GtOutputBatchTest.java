package com.gtnhrts.production.recipe;

import java.util.List;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GtOutputBatchTest {
    private final Item dust = new Item();

    @Test void mixedQftProductsUseTheUnfocusedRollAndDoNotMerge() {
        var chance = GtOutputBatch.Chances.distributed(2, 1);
        assertEquals(3333, chance.item(0));
        assertEquals(3333, chance.item(1));
        assertEquals(3333, chance.fluid(0));
        var duplicates = new ItemStack[]{new ItemStack(dust, 2, 0), new ItemStack(dust, 3, 0)};
        assertEquals(new GtOutputBatch(0, 2, 1), GtOutputBatch.of(duplicates, chance.items(), 0));
        var explicit = new GtOutputBatch.Chances(new int[]{0, 10000}, new int[]{2500});
        assertEquals(0, explicit.item(0));
        assertEquals(2500, explicit.fluid(0));
        assertEquals(10000, explicit.fluid(1));
    }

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

    private static FluidStack tank(Fluid type, int amount) {
        var stack = mock(FluidStack.class);
        stack.amount = amount;
        when(stack.getFluid()).thenReturn(type);
        when(stack.isFluidEqual(org.mockito.ArgumentMatchers.any(FluidStack.class)))
                .thenAnswer(call -> ((FluidStack) call.getArgument(0)).getFluid() == type);
        return stack;
    }

    @Test void repeatedFluidCountsBothGuaranteedTanksButNotTheRandomRollOrOtherProducts() {
        var type = new Fluid("test.gas");
        var outputs = new FluidStack[]{tank(type, 20), null, tank(type, 50),
                tank(new Fluid("test.other"), 20), tank(type, 10)};
        int[] chances = {10000, 10000, 7000};
        var batch = GtOutputBatch.ofFluid(outputs, chances, 0);
        assertEquals(new GtOutputBatch(0, 30, 2), batch);
        assertEquals(batch, GtOutputBatch.ofFluid(outputs, chances, 4));
        assertEquals(new GtOutputBatch(2, 50, 1), GtOutputBatch.ofFluid(outputs, chances, 2));
        for (int i = 0; i < outputs.length; i++)
            assertEquals(i == 0 || i == 4, batch.includesFluid(outputs, chances, i));
        assertEquals(3, GtRecipeReader.countGuaranteedFluids(outputs, chances));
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
