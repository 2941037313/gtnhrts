package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.MissingMachineCraft.Model;
import com.gtnhrts.production.recipe.RecipeStep.Kind;
import com.gtnhrts.world.EnderIoMachine;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MissingMachineCraftTest {
    private static final String MAP = "gt.recipe.forgehammer";
    private static final String BLAST = "gt.recipe.blastfurnace";
    private static final ItemKey CONTROLLER = ItemKey.of("test:blast");
    private static final List<Model> MODELS = List.of(
            new Model(MAP, ItemKey.of("test:steam"), 1, true, false, false),
            new Model(MAP, ItemKey.of("test:hammer", 9), 9, false, false, true),
            new Model(MAP, ItemKey.of("test:hammer", 3), 3, false, false, true),
            new Model(MAP, ItemKey.of("test:hammer", 1), 1, false, false, true),
            new Model(MAP, ItemKey.of("test:hammer", 2), 2, false, false, true),
            new Model(BLAST, CONTROLLER, 0, false, true, true));

    private RecipeStep step(Kind kind, String machine, int tier) {
        return new RecipeStep("test", kind, machine, tier, -1, 20, List.of(), null, false,
                ItemKey.of("test:plate"), 1, List.of());
    }

    private ItemKey resolve(RecipeStep step) {
        return MissingMachineCraft.resolve(step, MODELS, key -> true);
    }

    @Test void matchesLowestLegalElectricTierBeforeSteamOrUhv() {
        for (int tier = 1; tier <= 3; tier++)
            assertEquals(ItemKey.of("test:hammer", tier), resolve(step(Kind.GT_MACHINE, MAP, tier)));
        assertEquals(ItemKey.of("test:hammer", 3), MissingMachineCraft.resolve(
                step(Kind.GT_MACHINE, MAP, 2), MODELS, item -> item.meta != 2));
    }

    @Test void ignoresSteamControllersAboveLvAndMachinesWithTooFewInputs() {
        var machine = new Model(MAP, ItemKey.of("test:small"), 2, false, false, true, 1, 1);
        var steam = new Model(MAP, ItemKey.of("test:steam"), 1, true, true, true);
        var recipe = new RecipeStep("two", Kind.GT_MACHINE, MAP, 2, -1, 20,
                List.of(IngredientSpec.consumed(ItemKey.of("test:a"), 1),
                        IngredientSpec.consumed(ItemKey.of("test:b"), 1)), null, false,
                ItemKey.of("test:c"), 1, List.of());
        assertNull(MissingMachineCraft.resolve(recipe, List.of(steam, machine), key -> true));
    }

    @Test void controllerPowerComesFromHatches() {
        assertEquals(CONTROLLER, resolve(step(Kind.GT_MACHINE, BLAST, 5)));
    }

    @Test void vanillaAndOptionalMachines() {
        assertEquals(ItemKey.of("minecraft:furnace"), resolve(step(Kind.SMELTING, "", 0)));
        assertEquals(ItemKey.of("minecraft:crafting_table"), resolve(step(Kind.CRAFTING_3X3, "", 0)));
        assertEquals(ItemKey.of("Railcraft:machine.alpha", 7), resolve(step(Kind.GT_MACHINE, "railcraft:coke_oven", 0)));
        var sag = EnderIoMachine.SAG;
        assertEquals(ItemKey.of(sag.block), resolve(step(Kind.ENDER_IO, sag.id, 0)
                .withEnderIo(new EnderIoRecipe.Layout(sag, 20, List.of(0)))));
    }

    @Test void missingIndexOrRecipeHidesAction() {
        assertNull(resolve(null));
        assertNull(resolve(step(Kind.GT_MACHINE, "unknown", 1)));
        assertNull(resolve(step(Kind.CRAFTING_2X2, "", 0)));
        assertNull(MissingMachineCraft.resolve(step(Kind.GT_MACHINE, MAP, 1), MODELS, item -> false));
        assertNull(MissingMachineCraft.draft(null));
    }

    @Test void newDraftDoesNotSelectOrChangeAnOrder() {
        var queue = new ProductionQueue();
        queue.addManualTreeEntry(ItemKey.of("test:plate"), null, 12, "pinned");
        var row = queue.getSelectedEntry();
        var draft = MissingMachineCraft.draft(CONTROLLER);
        assertEquals(1, draft.getCount());
        assertEquals(CONTROLLER, draft.target);
        draft.setCount(3);
        assertEquals(List.of(row), queue.getEntries());
        assertSame(row, queue.getSelectedEntry());
        assertEquals(12, row.getCount());
        assertEquals("pinned", row.getPinnedRecipeOverride());
    }
}
