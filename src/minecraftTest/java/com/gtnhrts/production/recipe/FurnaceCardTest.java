package com.gtnhrts.production.recipe;

import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.IRecipeHandler;
import codechicken.nei.recipe.RecipeHandlerRef;
import com.gtnhrts.compat.nei.RtsRecipeButton;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FurnaceCardTest {
    private static PositionedStack slot(ItemStack item) {
        var slot = mock(PositionedStack.class);
        slot.item = item;
        slot.items = new ItemStack[]{item};
        return slot;
    }

    private static String pin(String machine, List<RecipeStep> steps, ItemStack output, ItemStack... inputs) {
        var handler = mock(IRecipeHandler.class);
        when(handler.getOverlayIdentifier()).thenReturn(machine.equals("vanilla:furnace") ? "smelting" : machine);
        var result = slot(output);
        var slots = java.util.Arrays.stream(inputs).map(FurnaceCardTest::slot).toList();
        when(handler.getResultStack(0)).thenReturn(result);
        when(handler.getIngredientStacks(0)).thenReturn(slots);
        var key = ItemKeyAdapter.fromStack(output);
        var source = mock(InGameRecipeSource.class);
        when(source.findRecipesProducing(key)).thenReturn(steps);
        try (var index = mockStatic(InGameRecipeSource.class)) {
            index.when(InGameRecipeSource::get).thenReturn(source);
            assertEquals(machine, RtsRecipeButton.resolveMachineId(handler));
            return RtsRecipeButton.resolvePinSpec(RecipeHandlerRef.of(handler, 0), machine, key, null);
        }
    }

    @Test void smeltingBeyond256AndEqualOreAlternativesPreferTheRegisteredInput() {
        var dust = new Item().setHasSubtypes(true);
        var iron = new ItemStack(dust, 1, 600);
        var entries = new ArrayList<InGameRecipeSource.IndexedFurnace>();
        for (int i = 0; i < 320; i++)
            entries.add(new InGameRecipeSource.IndexedFurnace(new ItemStack(dust, 1, i), iron, List.of()));
        var steps = new ArrayList<RecipeStep>();
        FurnaceRecipeReader.collect(entries, steps);
        assertEquals(320, steps.size());
        var limonite = entries.get(319).input;
        var input = ItemKeyAdapter.fromStack(limonite);
        var other = ItemKeyAdapter.fromStack(entries.get(0).input);
        assertEquals(steps.get(319).recipeId, PinnedRecipeSpec.recipeIdOf(pin("vanilla:furnace", steps, iron, limonite)));
        var shared = IngredientSpec.consumedAny(List.of(other, input), 1, "dustIron");
        var a = steps.get(0).withPinnedInputs(List.of(shared), List.of());
        var b = steps.get(319).withPinnedInputs(List.of(shared), List.of());
        assertEquals(b.recipeId, PinnedRecipeSpec.recipeIdOf(pin("vanilla:furnace", List.of(a, b), iron, limonite)));
    }

    @Test void industrialAndBrickedFurnaceCardsKeepTheirMapFuelAndYield() {
        var item = new Item().setHasSubtypes(true);
        var steel = new ItemStack(item, 1, 10);
        var iron = new ItemStack(item, 1, 11);
        var output = ItemKeyAdapter.fromStack(steel);
        for (String map : List.of("gt.recipe.blastfurnace", "gt.recipe.primitiveblastfurnace")) {
            var routes = new ArrayList<RecipeStep>();
            for (int meta = 1; meta <= 5; meta++) {
                var fuel = ItemKeyAdapter.fromStack(new ItemStack(item, 1, meta));
                routes.add(new RecipeStep("fuel" + meta, RecipeStep.Kind.GT_MACHINE, map, 1, -1, 100,
                        List.of(IngredientSpec.consumed(ItemKeyAdapter.fromStack(iron), 1),
                                IngredientSpec.consumed(fuel, 2)), List.of(), false, output, 1, List.of()));
            }
            for (int meta = 1; meta <= 5; meta++)
                assertEquals("fuel" + meta, PinnedRecipeSpec.recipeIdOf(pin(map, routes, steel, iron, new ItemStack(item, 2, meta))));
            assertNull(pin(map, routes, steel, iron, new ItemStack(item, 1, 1)));
        }
    }

    @Test void unsupportedFurnacesNeverAliasVanillaOrGregtech() {
        assertEquals("unsupported:infernal_furnace", PinnedRecipeSpec.resolveMachineIdFromNames(
                "witchinggadgets.client.nei.NEIInfernalBlastfurnaceHandler", "wgInfernalBlastfurnace", null));
        assertEquals("unsupported:railcraft_blast", PinnedRecipeSpec.resolveMachineIdFromNames(
                "tonius.neiintegration.mods.railcraft.RecipeHandlerBlastFurnace", null, null));
    }
}
