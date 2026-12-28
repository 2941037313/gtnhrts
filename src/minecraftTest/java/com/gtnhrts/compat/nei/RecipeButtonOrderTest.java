package com.gtnhrts.compat.nei;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;

class RecipeButtonOrderTest {
    @Test void leftClickPreviewsTheCardAndShiftClickOnlyAppendsTheSelectedProduct() {
        try (var service = Mockito.mockStatic(CraftingUiApi.class);
             var overlay = Mockito.mockStatic(StandaloneQuantityPickerOverlay.class);
             var notices = Mockito.mockStatic(MuoniumIslandBridge.class)) {
            var api = Mockito.mock(CraftingUiApi.class);
            service.when(CraftingUiApi::get).thenReturn(api);
            var preview = Mockito.mock(StandaloneQuantityPickerOverlay.class);
            overlay.when(StandaloneQuantityPickerOverlay::get).thenReturn(preview);
            var queue = new ProductionQueue();
            Mockito.when(api.enqueueOnly(Mockito.any(), Mockito.eq(false)))
                    .thenAnswer(call -> queue.enqueueDraft(call.getArgument(0), false) >= 0);
            var item = ItemKey.of("test:wire", 0, "导线");
            var stack = new ItemStack(new Item().setMaxStackSize(16), 4);
            var fluid = ItemKey.fluid("ethylene");

            RecipeButtonOrder.submitCard(item, stack, "wire-a", false, false, false);
            RecipeButtonOrder.submitCard(item, stack, "wire-b", false, false, true);
            Mockito.verify(preview).open(item, stack, "wire-a", 0);
            Mockito.verify(preview).open(item, stack, "wire-b", 16);
            Mockito.verifyNoInteractions(api);
            assertTrue(queue.getEntries().isEmpty());

            RecipeButtonOrder.submitCard(item, stack, "wire-b", false, true, false);
            RecipeButtonOrder.submitCard(item, stack, "wire-a", false, true, false);
            RecipeButtonOrder.submitCard(fluid, null, "distill", false, true, false);
            Mockito.verify(api, Mockito.times(3)).enqueueOnly(Mockito.any(), Mockito.eq(false));
            Mockito.verifyNoMoreInteractions(api, preview);
            var entries = queue.getEntries();
            assertEquals(3, entries.size());
            assertEquals(1, entries.get(0).getCount());
            assertEquals("wire-b", entries.get(0).getPinnedRecipeOverride());
            assertEquals("wire-a", entries.get(1).getPinnedRecipeOverride());
            assertEquals(fluid, entries.get(2).target);
            assertEquals(1000, entries.get(2).getCount());
            assertEquals("distill", entries.get(2).getPinnedRecipeOverride());
        }
    }
}
