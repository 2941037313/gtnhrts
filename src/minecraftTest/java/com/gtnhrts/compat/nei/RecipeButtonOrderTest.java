package com.gtnhrts.compat.nei;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import java.util.List;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay;
import net.minecraft.client.Minecraft;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;

class RecipeButtonOrderTest {
    @Test void industrialCardUsesItsOwnRecipeAndCircuitDespiteExtraDisplaySlot() {
        var gt = Mockito.mock(gregtech.api.util.GTRecipe.class);
        var metal = new Item().setHasSubtypes(true);
        var dust = new ItemStack(metal, 1, 11);
        var steel = new ItemStack(metal, 1, 12);
        var circuit = new ItemStack(new Item().setHasSubtypes(true), 0, 7);
        gt.mEnabled = true;
        gt.mInputs = new ItemStack[]{dust, circuit};
        gt.mOutputs = new ItemStack[]{steel};
        gt.mSpecialItems = new ItemStack(metal, 1, 13);
        var map = "gt.recipe.blastfurnace";
        var output = ItemKeyAdapter.fromStack(steel);
        var ingredients = List.of(IngredientSpec.consumed(ItemKeyAdapter.fromStack(dust), 1));
        var match = new RecipeStep("steel", RecipeStep.Kind.GT_MACHINE, map, 1, 7, 100, ingredients,
                List.of(), false, output, 1, List.of()).withProductsOf(gt);
        var handler = Mockito.mock(codechicken.nei.recipe.IRecipeHandler.class);
        var result = Mockito.mock(codechicken.nei.PositionedStack.class);
        result.item = steel;
        result.items = new ItemStack[]{steel};
        Mockito.when(handler.getResultStack(0)).thenReturn(result);
        var ref = codechicken.nei.recipe.RecipeHandlerRef.of(handler, 0);
        var source = Mockito.mock(InGameRecipeSource.class);
        Mockito.when(source.findRecipesProducing(output)).thenReturn(List.of(match));
        try (var index = Mockito.mockStatic(InGameRecipeSource.class);
             var adapter = Mockito.mockStatic(ItemKeyAdapter.class, Mockito.CALLS_REAL_METHODS)) {
            index.when(InGameRecipeSource::get).thenReturn(source);
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(circuit.getItem())).thenReturn("gt:integrated_circuit");
            var selected = RtsRecipeButton.matchCard(ref, map, output, null, gt);
            assertNotNull(selected);
            assertSame(match, selected.step());
            assertNotNull(selected.focusedPin());
            circuit.setItemDamage(8);
            assertNull(RtsRecipeButton.matchCard(ref, map, output, null, gt));
        }
    }

    @Test void rightClickConsumesOnlyVisibleEnabledPlusInsideTheCard() {
        var handler = Mockito.mock(codechicken.nei.recipe.IRecipeHandler.class);
        var ref = codechicken.nei.recipe.RecipeHandlerRef.of(handler, 0);
        var plus = new RtsRecipeButton(ref, 17, 23, false);
        try (var client = Mockito.mockStatic(Minecraft.class);
             var bridge = Mockito.mockStatic(NeiBridge.class)) {
            var mc = Mockito.mock(Minecraft.class);
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            assertFalse(plus.rightClick(16, 23));
            assertFalse(plus.rightClick(17 + plus.width, 23));
            assertFalse(new RtsRecipeButton(ref, 17, 23, true).rightClick(17, 23));
            plus.visible = false;
            assertFalse(plus.rightClick(17, 23));
            plus.visible = true;
            plus.enabled = false;
            assertFalse(plus.rightClick(17, 23));
            plus.enabled = true;
            assertTrue(plus.rightClick(17, 23));
            var star = RtsRecipeButton.star(ref, 17, 10);
            assertFalse(star.rightClick(17, 23));
            assertTrue(star.rightClick(17, 10));
            bridge.verify(() -> NeiBridge.queriedProduct(null), Mockito.times(2));
        }
    }

    @Test void rightClickReadsTheVisibleRecipeNotTheButtonFromAnEarlierTab() {
        var stale = Mockito.mock(codechicken.nei.recipe.IRecipeHandler.class);
        var current = Mockito.mock(codechicken.nei.recipe.IRecipeHandler.class);
        var star = RtsRecipeButton.star(codechicken.nei.recipe.RecipeHandlerRef.of(stale, 0), 17, 10);
        Mockito.when(current.getHandlerId()).thenReturn("gt.recipe.assembler");
        var visible = codechicken.nei.recipe.RecipeHandlerRef.of(current, 2);
        try (var client = Mockito.mockStatic(Minecraft.class); var bridge = Mockito.mockStatic(NeiBridge.class)) {
            client.when(Minecraft::getMinecraft).thenReturn(Mockito.mock(Minecraft.class));
            assertTrue(star.rightClick(17, 10, visible));
            Mockito.verify(current, Mockito.atLeastOnce()).getResultStack(2);
            Mockito.verify(stale, Mockito.never()).getResultStack(0);
        }
    }

    @Test void starOpensPinnedTreeAndPlusReturnsToOriginalScreenOnlyAfterSuccess() {
        var mc = Mockito.mock(Minecraft.class);
        var screen = Mockito.mock(LiquidCommanderScreen.class);
        var item = ItemKey.of("test:iron");
        try (var client = Mockito.mockStatic(Minecraft.class);
             var buttons = Mockito.mockStatic(RtsRecipeButton.class);
             var service = Mockito.mockStatic(CraftingUiApi.class);
             var notices = Mockito.mockStatic(MuoniumIslandBridge.class)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            var gui = Mockito.mock(codechicken.nei.recipe.GuiRecipe.class);
            Mockito.when(gui.getFirstScreen()).thenReturn(screen);
            mc.currentScreen = gui;
            buttons.when(() -> RtsRecipeButton.openRtsRecipeTreeScreen(mc)).thenReturn(screen);
            var api = Mockito.mock(CraftingUiApi.class);
            service.when(CraftingUiApi::get).thenReturn(api);
            RecipeButtonOrder.showTree(item, null, "furnace");
            Mockito.verify(screen).openPatternTree(Mockito.argThat(row -> row.target.equals(item)
                    && row.getCount() == 1 && "furnace".equals(row.getPinnedRecipeOverride())));
            Mockito.verifyNoInteractions(api);
            Mockito.when(api.enqueueOnly(Mockito.any(), Mockito.eq(false))).thenReturn(false, true);
            RecipeButtonOrder.order(item, null, "a", false);
            Mockito.verify(screen, Mockito.never()).openCraftingSubTab("queue");
            RecipeButtonOrder.order(item, null, "a", false);
            Mockito.verify(mc).displayGuiScreen(screen);
            Mockito.verify(screen).onQueueMutatedFromNei();
        }
    }

    @Test void rightPlusStartsPinnedOrderAndClosesToGame() {
        var mc = Mockito.mock(Minecraft.class);
        var key = ItemKey.fluid("water");
        try (var client = Mockito.mockStatic(Minecraft.class);
             var manager = Mockito.mockStatic(com.gtnhrts.production.execution.TaskManager.class);
             var notices = Mockito.mockStatic(MuoniumIslandBridge.class)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            mc.currentScreen = Mockito.mock(codechicken.nei.recipe.GuiRecipe.class);
            var tasks = Mockito.mock(com.gtnhrts.production.execution.TaskManager.class);
            manager.when(com.gtnhrts.production.execution.TaskManager::get).thenReturn(tasks);
            Mockito.when(tasks.enqueueOrStart(key, null, 1000, "pump")).thenReturn(true);
            RecipeButtonOrder.order(key, null, "pump", true);
            Mockito.verify(tasks).enqueueOrStart(key, null, 1000, "pump");
            Mockito.verify(mc).displayGuiScreen(null);
        }
    }

    @Test void selectionReturnsToOriginalQueueOrDetachedTreeAndRestoresFallbackDraft() {
        var mc = Mockito.mock(Minecraft.class);
        var screen = Mockito.mock(LiquidCommanderScreen.class);
        var key = ItemKey.of("test:iron");
        var order = new ProductionQueue.QueueEntry(key, null, 1, "iron");
        var draft = new ProductionQueue.QueueEntry(key, null, 2, "steel");
        RtsRecipeButton.returnToTree(mc, screen, order, null, key);
        RtsRecipeButton.returnToTree(mc, screen, draft, draft, key);
        RtsRecipeButton.returnToTree(mc, screen, null, null, key);
        Mockito.verify(mc, Mockito.times(3)).displayGuiScreen(screen);
        Mockito.verify(screen).resumeRecipeChoice(order, key);
        Mockito.verify(screen).resumeRecipeChoice(draft, key);
        Mockito.verify(screen).resumeRecipeChoice(null, key);
        try (var buttons = Mockito.mockStatic(RtsRecipeButton.class, Mockito.CALLS_REAL_METHODS)) {
            buttons.when(() -> RtsRecipeButton.openRtsRecipeTreeScreen(null)).thenReturn(screen);
            RtsRecipeButton.returnToTree(null, null, draft, draft, key);
            Mockito.verify(screen).openPatternTree(draft);
        }
    }

    @Test void starAlwaysOpensOrdinaryPreviewAndPlusOnlyAppendsTheSelectedProduct() {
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

            RecipeButtonOrder.preview(item, stack, "wire-a");
            RecipeButtonOrder.preview(item, stack, "wire-b");
            RecipeButtonOrder.preview(fluid, null, "distill");
            Mockito.verify(preview).open(fluid, null, "distill", 0);
            Mockito.verify(preview).open(item, stack, "wire-a", 0);
            Mockito.verify(preview).open(item, stack, "wire-b", 0);
            Mockito.verifyNoInteractions(api);
            assertTrue(queue.getEntries().isEmpty());

            RecipeButtonOrder.order(item, stack, "wire-b", false);
            RecipeButtonOrder.order(item, stack, "wire-a", false);
            RecipeButtonOrder.order(fluid, null, "distill", false);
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
