package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static com.gtnhrts.production.recipe.IngredientSpec.consumedAny;
import static com.gtnhrts.production.recipe.PinnedRecipeSpec.matchesExactRecipe;
import static com.gtnhrts.production.recipe.PinnedRecipeSpec.narrowStepToPinnedInputs;
import static org.junit.jupiter.api.Assertions.*;

class PatternInputsTest {
    private static final String MACHINE = "gt.recipe.circuitassembler";
    private static final ItemKey BOARD = ItemKey.of("test:board");
    private static final ItemKey SMD = ItemKey.of("test:smd");
    private static final ItemKey CAP = ItemKey.of("test:capacitor");
    private static final ItemKey TIN = ItemKey.fluid("molten.tin");
    private static final ItemKey SOLDER = ItemKey.fluid("molten.solderingalloy");
    private static final ItemKey LEAD = ItemKey.fluid("molten.lead");
    private static final IngredientSpec CAPS = consumedAny(List.of(SMD, CAP), 2, "capacitor");
    private static final IngredientSpec METALS = consumedAny(List.of(TIN, SOLDER), 144, "metal");
    private static final RecipeStep ASSEMBLE = method("gt:0", MACHINE, -1, CAPS, METALS);
    private static final RecipeStep ALTERNATE = method("gt:0:flalt1", MACHINE, -1, CAPS, consumed(LEAD, 288));
    private static final List<RecipeStep> METHODS = List.of(ASSEMBLE, ALTERNATE);

    private static RecipeStep method(String id, String machine, int circuit, IngredientSpec... inputs) {
        return new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, machine, 2, circuit, 40,
                List.of(inputs), List.of(), false, BOARD, 1, List.of());
    }

    @Test
    void oreCheckboxOnlyReleasesSolidSlotsAndExactChoicesSurviveReopening() {
        var original = new PatternInputs(ASSEMBLE, METHODS, null);
        assertTrue(original.hasOreChoices);
        assertFalse(original.allowOres);
        assertTrue(original.editable(0));
        assertTrue(original.editable(1));
        var capacitors = original.choose(0, original.choices(0).get(1), METHODS);
        var selected = capacitors.choose(1, capacitors.choices(1).get(1), METHODS);
        assertFalse(selected.allowOres);
        assertEquals(CAP, selected.get(0));
        assertEquals(SOLDER, selected.get(1));
        assertEquals(TIN, original.get(1));
        var reopened = new PatternInputs(ASSEMBLE, METHODS, selected.pin());
        assertFalse(reopened.allowOres);
        assertEquals(CAP, reopened.get(0));
        assertEquals(SOLDER, reopened.get(1));
        assertEquals(selected.pin(), reopened.pin());

        var allowed = reopened.toggleOres();
        assertTrue(allowed.allowOres);
        String pin = allowed.pin();
        assertTrue(matchesExactRecipe(ASSEMBLE, pin));
        var locked = narrowStepToPinnedInputs(ASSEMBLE, pin);
        assertEquals(CAPS.alternatives, locked.inputs.get(0).alternatives);
        assertEquals(List.of(SOLDER), locked.inputs.get(1).alternatives);
        assertEquals(144, locked.inputs.get(1).count);
        assertTrue(matchesExactRecipe(locked, pin));
        assertSame(locked, narrowStepToPinnedInputs(locked, pin));
        assertFalse(matchesExactRecipe(locked, original.pin()));
        var restored = new PatternInputs(ASSEMBLE, METHODS, pin);
        assertTrue(restored.allowOres);
        assertEquals(CAP, restored.get(0));
        assertEquals(selected.pin(), restored.toggleOres().pin());
        assertEquals(List.of(TIN, SOLDER), ASSEMBLE.inputs.get(1).alternatives);
    }

    @Test
    void oreOnlyDisplaySelectionDoesNotTurnIntoAPlanningConstraint() {
        var step = method("gt:6", MACHINE, -1, CAPS);
        var steps = List.of(step);
        var input = new PatternInputs(step, steps, null);
        var allowed = input.choose(0, input.choices(0).get(1), steps).toggleOres();
        assertTrue(matchesExactRecipe(step, allowed.pin()));
        assertSame(step, narrowStepToPinnedInputs(step, allowed.pin()));
        var restored = new PatternInputs(step, steps, allowed.pin());
        assertEquals(CAP, restored.get(0));
        assertTrue(restored.allowOres);
        assertEquals(List.of(CAP), narrowStepToPinnedInputs(step, restored.toggleOres().pin()).inputs.get(0).alternatives);
    }

    @Test
    void changingFluidAmountSwitchesToAnActualMethodAndKeepsCompatibleSelections() {
        var steps = List.of(ASSEMBLE, ALTERNATE, ALTERNATE,
                method("gt:1", "gt.recipe.mixer", -1, CAPS, consumed(LEAD, 1)),
                method("gt:2", MACHINE, 4, CAPS, consumed(LEAD, 2)),
                method("gt:3", MACHINE, -1, consumed(CAP, 2), consumed(LEAD, 3)),
                method("gt:4", MACHINE, -1, CAPS, consumed(TIN, 432)),
                method("gt:8", MACHINE, -1, consumedAny(List.of(SMD, CAP), 4, "capacitor"), consumed(LEAD, 576)));
        var initial = new PatternInputs(ASSEMBLE, steps, null);
        assertEquals(List.of(144, 144, 288, 432), initial.choices(1).stream().map(PatternInputs.Choice::count).toList());
        var caps = initial.choose(0, initial.choices(0).get(1), steps);
        var newMethod = caps.choose(1, caps.choices(1).get(2), steps);
        assertSame(ALTERNATE, newMethod.step);
        assertEquals(CAP, newMethod.get(0));
        assertFalse(newMethod.allowOres);
        assertFalse(matchesExactRecipe(ASSEMBLE, newMethod.pin()));
        assertTrue(matchesExactRecipe(ALTERNATE, newMethod.pin()));
        var reopened = new PatternInputs(ALTERNATE, steps, newMethod.pin());
        assertEquals(LEAD, reopened.get(1));
        assertEquals(CAP, reopened.get(0));
        assertTrue(reopened.selected(1, reopened.choices(1).get(0)));
        assertEquals(288, reopened.choices(1).get(0).count());
        assertTrue(matchesExactRecipe(ALTERNATE, reopened.toggleOres().pin()));
    }

    @Test
    void aConcreteFluidIsPreservedAcrossBranchSaveDiskReloadAndPlanning(@TempDir Path dir) {
        var opened = new PatternInputs(ASSEMBLE, METHODS, null);
        String chosen = opened.toggleOres().choose(1, opened.choices(1).get(1), METHODS).pin();
        var file = dir.resolve("world.json").toFile();
        var stations = List.of(WorldStation.gtMachine(new BlockPos3(1, 64, 0), MACHINE, "MV", 2, 1, -1));
        var queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(file);
        queue.setRequirePatterns(true);
        queue.addManualTreeEntry(BOARD, null, 1, chosen);
        var order = queue.getSelectedEntry();
        queue.replanAll(Map.of(SMD, 2, SOLDER, 144, TIN, 144), stations, key -> BOARD.equals(key) ? METHODS : List.of());
        var plan = order.getLastPlan();
        assertTrue(plan.success, plan.summary);
        assertTrue(queue.patterns().isEmpty());
        assertEquals(1, queue.saveTreePatterns(order, plan.rootTree, BOARD, null));

        var restored = new ProductionQueue();
        restored.useSuccessfulRecipeWorld(file);
        restored.setRequirePatterns(true);
        assertEquals(chosen, restored.patternFor(BOARD));
        assertEquals(SOLDER, new PatternInputs(ASSEMBLE, METHODS, restored.patternFor(BOARD)).get(1));
        restored.addManualTreeEntry(BOARD, null, 1, null);
        var next = restored.getSelectedEntry();
        restored.replanAll(Map.of(CAP, 2, SOLDER, 144, TIN, 144), stations, key -> BOARD.equals(key) ? METHODS : List.of());
        assertTrue(next.getLastPlan().success, next.getLastPlan().summary);
        assertEquals(Map.of(CAP, 2, SOLDER, 144), next.getLastPlan().stages.get(0).consumedInputs);
        restored.replanAll(Map.of(CAP, 2, TIN, 144, LEAD, 288), stations, key -> BOARD.equals(key) ? METHODS : List.of());
        assertFalse(next.getLastPlan().success);
    }

    @Test
    void twoFluidChoicesForTheSameProductCanBeOrderedIndividually(@TempDir Path dir) {
        var initial = new PatternInputs(ASSEMBLE, METHODS, null);
        String tin = initial.pin();
        String solder = initial.choose(1, initial.choices(1).get(1), METHODS).pin();
        var queue = new ProductionQueue();
        var file = dir.resolve("world.json").toFile();
        queue.useSuccessfulRecipeWorld(file);
        assertTrue(queue.saveEditedPattern(BOARD, tin, null));
        assertTrue(queue.saveEditedPattern(BOARD, solder, null));
        assertTrue(queue.saveEditedPattern(BOARD, solder, null));
        var restored = new ProductionQueue();
        restored.useSuccessfulRecipeWorld(file);
        assertEquals(List.of(solder, tin), restored.patternChoices().stream().map(ProductionQueue.Pattern::pin).toList());
        assertEquals(Map.of(BOARD.canonicalKey(), solder), restored.patterns());
        String clicked = restored.patternChoices().get(1).pin();
        restored.addManualTreeEntry(BOARD, null, 1, clicked);
        var entry = restored.getSelectedEntry();
        assertEquals(tin, restored.getEffectivePinnedRecipes(entry).get(BOARD.canonicalKey()));
        assertEquals(solder, restored.patternFor(BOARD));
        assertEquals(TIN, new PatternInputs(ASSEMBLE, METHODS, clicked).get(1));
        assertTrue(restored.removePattern(BOARD.canonicalKey(), tin));
        assertEquals(solder, restored.patternFor(BOARD));
    }

    @Test
    void repeatedFluidSlotsRetainTheirOrderAndFixedInputsNeverOfferASwitch() {
        var dual = method("gt:5", MACHINE, -1, METALS, METALS, consumed(SMD, 1));
        var methods = List.of(dual);
        var input = new PatternInputs(dual, methods, null);
        assertFalse(input.hasOreChoices);
        assertFalse(input.editable(2));
        var selected = input.choose(1, input.choices(1).get(1), methods);
        var restored = new PatternInputs(dual, methods, selected.pin());
        assertEquals(TIN, restored.get(0));
        assertEquals(SOLDER, restored.get(1));
        var mixed = method("gt:7", MACHINE, -1, METALS, METALS, CAPS);
        String strict = PinnedRecipeSpec.encodePatternChoice(mixed, Map.of(0, TIN, 1, SOLDER, 2, CAP), false);
        assertTrue(matchesExactRecipe(mixed, strict));
        var locked = narrowStepToPinnedInputs(mixed, strict);
        assertEquals(List.of(TIN), locked.inputs.get(0).alternatives);
        assertEquals(List.of(SOLDER), locked.inputs.get(1).alternatives);
        assertEquals(List.of(CAP), locked.inputs.get(2).alternatives);
        assertNull(PinnedRecipeSpec.encodePatternChoice(dual, Map.of(0, LEAD), true));
        var imported = PinnedRecipeSpec.encodeIndexedChoice(dual);
        assertEquals(imported, new PatternInputs(dual, methods, imported).pin());
    }

    @Test
    void directInputAndOutputOverrideRoundTripThroughPinAndNarrowing() {
        ItemKey ic2Plate = new ItemKey("IC2:itemPlates", 4, "IC2 Iron Plate", Set.of("plateIron"));
        ItemKey gtPlate = new ItemKey("gregtech:gt.metaitem.01", 17032, "GT Iron Plate", Set.of("plateIron"));
        var bender = new RecipeStep("gt:bender:iron", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender", 1, 1, 40,
                List.of(CAPS), List.of(), false, ic2Plate, 1, List.of());
        var methods = List.of(bender);
        var draft = new PatternInputs(bender, methods, null);
        assertEquals(ic2Plate, draft.output());

        // 身上物品直接指定输入槽：自动锁定为绝对匹配
        var stampedInput = draft.chooseItemDirect(0, CAP, methods);
        assertNotNull(stampedInput);
        assertFalse(stampedInput.allowOres);
        assertEquals(CAP, stampedInput.get(0));
        assertNull(draft.chooseItemDirect(0, gtPlate, methods));

        // 覆盖实际输出物品（IC2 铁板 -> GT 铁板）
        var stampedOutput = stampedInput.chooseOutput(gtPlate);
        assertNotNull(stampedOutput);
        assertEquals(gtPlate, stampedOutput.output());
        String pin = stampedOutput.pin();
        assertNotNull(pin);
        assertTrue(matchesExactRecipe(bender, pin));
        assertEquals(gtPlate, PinnedRecipeSpec.pinnedOutputOverride(pin));
        assertFalse(matchesExactRecipe(bender, pin.replace("outOre=plateIron", "outOre=plateCopper")));
        assertFalse(matchesExactRecipe(bender, pin.replace("outOre=plateIron", "outOre=plankWood")));
        String onlyOutput = draft.toggleOres().chooseOutput(gtPlate).pin();
        assertTrue(matchesExactRecipe(bender, onlyOutput));
        assertEquals(gtPlate, narrowStepToPinnedInputs(bender, onlyOutput).primaryOutput);
        assertEquals(CAPS.alternatives, narrowStepToPinnedInputs(bender, onlyOutput).inputs.get(0).alternatives);

        var narrowed = narrowStepToPinnedInputs(bender, pin);
        assertEquals(gtPlate, narrowed.primaryOutput);
        assertEquals(List.of(CAP), narrowed.inputs.get(0).alternatives);

        var reopened = new PatternInputs(bender, methods, pin);
        assertEquals(gtPlate, reopened.output());
        assertEquals(CAP, reopened.get(0));
        assertFalse(reopened.allowOres);
        assertEquals(pin, reopened.pin());
        var reedited = reopened.chooseItemDirect(0, SMD, methods);
        assertEquals(gtPlate, narrowStepToPinnedInputs(bender, reedited.pin()).primaryOutput);
        assertEquals(ic2Plate, narrowStepToPinnedInputs(bender, reopened.chooseOutput(ic2Plate).pin()).primaryOutput);
        assertNull(reopened.chooseOutput(BOARD));
        assertNull(reopened.chooseOutput(SOLDER));
        assertNull(reopened.chooseOutput(new ItemKey("test:plate", 1, "Copper plate", Set.of("plateCopper"))));
        assertNull(PinnedRecipeSpec.encodePatternChoice(bender, Map.of(0, CAP), false, BOARD));
        assertFalse(PinnedRecipeSpec.canSpecifyOutput(new ItemKey("test:wood1", 0, "Wood", Set.of("plankWood")),
                new ItemKey("test:wood2", 0, "Other wood", Set.of("plankWood"))));

        // 队列移动和修改数量
        var queue = new ProductionQueue();
        int first = queue.addNewEntryWithPinnedRecipe(BOARD, null, 2, null);
        int second = queue.addNewEntryWithPinnedRecipe(ic2Plate, null, 5, pin);
        assertEquals(0, first);
        assertEquals(1, second);
        String secondId = queue.getEntries().get(1).entryId;
        assertTrue(queue.setCountByEntryId(secondId, 12));
        assertEquals(12, queue.findByEntryId(secondId).getCount());
        assertTrue(queue.moveEntry(1, 0));
        assertEquals(secondId, queue.getEntries().get(0).entryId);
    }

    @Test
    void outputCorrectionKeepsLookupKeyAndSurvivesLibraryReloadAndReplanning(@TempDir Path dir) {
        var indexed = new ItemKey("IC2:itemPlates", 4, "Iron plate", Set.of("plateIron"));
        var actual = new ItemKey("gregtech:gt.metaitem.01", 17032, "GT iron plate", Set.of("plateIron"));
        var step = new RecipeStep("gt:bender:iron", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender", 1, -1, 40,
                List.of(CAPS), List.of(), false, indexed, 1, List.of());
        var methods = List.of(step);
        var original = new PatternInputs(step, methods, null).chooseItemDirect(0, CAP, methods);
        String pin = original.chooseOutput(actual).pin();
        var queue = new ProductionQueue();
        var file = dir.resolve("world.json").toFile();
        queue.useSuccessfulRecipeWorld(file);
        assertTrue(queue.saveEditedPattern(indexed, original.pin(), null));
        assertTrue(queue.saveEditedPattern(indexed, pin, null));
        assertTrue(queue.saveEditedPattern(indexed, pin, null));
        var restored = new ProductionQueue();
        restored.useSuccessfulRecipeWorld(file);
        restored.setRequirePatterns(true);
        assertEquals(2, restored.patternChoices().size());
        assertEquals(List.of(actual, indexed), restored.patternChoices().stream().map(SavedPattern::displayedOutput).toList());
        assertEquals(indexed.canonicalKey(), restored.patternChoices().get(0).key());
        assertEquals(pin, restored.patternFor(indexed));
        restored.addManualTreeEntry(indexed, null, 1, pin);
        var order = restored.getSelectedEntry();
        var stations = List.of(WorldStation.gtMachine(new BlockPos3(1, 64, 0), step.machineId, "MV", 2, 1, -1));
        restored.replanAll(Map.of(CAP, 2), stations, key -> indexed.equals(key) ? methods : List.of());
        var plan = order.getLastPlan();
        assertTrue(plan.success, plan.summary);
        assertEquals(indexed, plan.target);
        assertEquals(actual, plan.rootTree.item);
        assertEquals(actual, plan.stages.get(0).recipe.primaryOutput);
        assertEquals(Map.of(CAP, 2), plan.stages.get(0).consumedInputs);
        assertEquals(indexed, step.primaryOutput);
        assertEquals(1, restored.saveTreePatterns(order, plan.rootTree, indexed, null));
        assertEquals(pin, restored.patternFor(indexed));
        assertEquals(2, restored.patternChoices().size());
    }

    @Test
    void chestLocksWildcardLogsAndPlanksSeparatelyInTreeGridAndStock(@TempDir Path dir) {
        var chest = ItemKey.of("minecraft:chest");
        var flint = ItemKey.of("minecraft:flint");
        var log = ItemKey.of("test:log", 7, "Sacred oak log");
        var otherLog = ItemKey.of("test:log", 2, "Another log");
        var planks = ItemKey.of("test:planks", 7, "Sacred oak planks");
        var oak = ItemKey.of("minecraft:planks");
        var logs = ItemKey.of("test:log", ItemKey.WILDCARD_META);
        var logCell = consumed(logs, 1);
        var plankCell = consumedAny(List.of(oak, planks), 1, "plankWood");
        var center = consumed(flint, 1);
        var step = new RecipeStep("craft:chest", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 40,
                List.of(consumed(logs, 4), consumedAny(List.of(oak, planks), 4, "plankWood"), center),
                List.of(logCell, plankCell, logCell, plankCell, center, plankCell, logCell, plankCell, logCell),
                true, chest, 1, List.of());
        var methods = List.of(step);
        var initial = new PatternInputs(step, methods, PinnedRecipeSpec.encodeIndexedChoice(step));
        assertFalse(initial.allowOres);
        assertTrue(initial.hasEditableInput(List.of(log, otherLog)));
        assertEquals(-1, initial.resolve(List.of(log, otherLog)).onlyEditableInput(),
                "Two editable inputs must not preselect the wrong slot");
        assertFalse(initial.editable(2));
        assertNull(initial.chooseItemDirect(0, planks, methods));
        assertNull(initial.chooseItemDirect(0, logs, methods));
        var available = initial.choices(0, List.of(log, log, logs, otherLog, oak, flint));
        assertEquals(ItemKey.of("test:log", 0), initial.get(0));
        assertEquals(List.of(initial.get(0), log, otherLog), available.stream().map(PatternInputs.Choice::item).toList());
        assertEquals(List.of(initial.get(0)), narrowStepToPinnedInputs(step, initial.pin()).inputs.get(0).alternatives);
        var selected = initial.choose(0, available.get(1), methods).chooseItemDirect(1, planks, methods);
        assertFalse(selected.allowOres);
        assertEquals(log, selected.get(0));
        assertEquals(planks, selected.get(1));
        var allowed = new PatternInputs(step, methods, selected.toggleOres().pin());
        assertTrue(allowed.allowOres);
        assertEquals(log, allowed.get(0));
        assertEquals(planks, allowed.get(1));
        assertSame(step, narrowStepToPinnedInputs(step, allowed.pin()));
        var pin = allowed.toggleOres().pin();
        assertTrue(PinnedRecipeSpec.sameSavedChoice(selected.pin(), pin));
        assertEquals(PinnedRecipeSpec.inputSignatureOf(selected.pin()), PinnedRecipeSpec.inputSignatureOf(pin));
        assertTrue(matchesExactRecipe(step, pin));
        var narrowed = narrowStepToPinnedInputs(step, pin);
        assertEquals(List.of(log, planks, log, planks, flint, planks, log, planks, log),
                narrowed.craftingGrid.stream().map(IngredientSpec::displayAlternative).toList());
        var queue = new ProductionQueue();
        var file = dir.resolve("world.json").toFile();
        queue.useSuccessfulRecipeWorld(file);
        assertTrue(queue.saveEditedPattern(chest, pin, null));
        var restored = new ProductionQueue();
        restored.useSuccessfulRecipeWorld(file);
        restored.setRequirePatterns(true);
        var reopened = new PatternInputs(step, methods, restored.patternFor(chest));
        assertFalse(reopened.allowOres);
        assertEquals(log, reopened.get(0));
        assertEquals(planks, reopened.get(1));
        var replaced = reopened.chooseItemDirect(0, otherLog, methods);
        assertEquals(otherLog, replaced.get(0));
        assertEquals(planks, replaced.get(1));
        restored.addManualTreeEntry(chest, null, 1, null);
        var order = restored.getSelectedEntry();
        var stations = List.of(WorldStation.craftingStation(new BlockPos3(1, 64, 1), "Crafting table"));
        restored.replanAll(Map.of(log, 4, otherLog, 8, planks, 4, oak, 8, flint, 1), stations,
                key -> chest.equals(key) ? methods : List.of());
        assertTrue(order.getLastPlan().success, order.getLastPlan().summary);
        assertEquals(Map.of(log, 4, planks, 4, flint, 1), order.getLastPlan().stages.get(0).consumedInputs);
        restored.replanAll(Map.of(otherLog, 8, planks, 4, oak, 8, flint, 1), stations,
                key -> chest.equals(key) ? methods : List.of());
        assertFalse(order.getLastPlan().success);
    }

    @Test
    void firstItemIsStrictUntilExplicitlyEnabledAndTogglingOffSurvivesDiskReload(@TempDir Path dir) {
        var step = method("gt:first", MACHINE, -1, CAPS);
        var methods = List.of(step);
        var draft = new PatternInputs(step, methods, null);
        String indexed = PinnedRecipeSpec.encodeIndexedChoice(step);
        assertFalse(draft.allowOres);
        assertEquals(SMD, draft.get(0));
        assertEquals(List.of(SMD), narrowStepToPinnedInputs(step, draft.pin()).inputs.get(0).alternatives);
        assertEquals(draft.pin(), new PatternInputs(step, methods, indexed).pin());
        assertSame(step, narrowStepToPinnedInputs(step, indexed), "A temporary method selection stays flexible");

        var file = dir.resolve("world.json").toFile();
        var stations = List.of(WorldStation.gtMachine(new BlockPos3(1, 64, 0), MACHINE, "MV", 2, 1, -1));
        var queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(file);
        for (boolean allow : List.of(false, true, false)) {
            if (draft.allowOres != allow) draft = draft.toggleOres();
            var before = queue.patternChoices().isEmpty() ? null : queue.patternChoices().get(0);
            assertTrue(queue.saveEditedPattern(BOARD, draft.pin(), before));
            queue = new ProductionQueue();
            queue.useSuccessfulRecipeWorld(file);
            assertEquals(1, queue.patternChoices().size());
            draft = new PatternInputs(step, methods, queue.patternFor(BOARD));
            assertEquals(allow, draft.allowOres);
            assertEquals(SMD, draft.get(0));
            assertTrue(matchesExactRecipe(step, draft.pin()));
            assertEquals(PinnedRecipeSpec.recipeIdentityOf(indexed), PinnedRecipeSpec.recipeIdentityOf(draft.pin()));
            queue.addManualTreeEntry(BOARD, null, 1, null);
            var order = queue.getSelectedEntry();
            queue.replanAll(Map.of(CAP, 2), stations, k -> BOARD.equals(k) ? methods : List.of());
            assertEquals(allow, order.getLastPlan().success);
            queue.replanAll(Map.of(SMD, 2), stations, k -> BOARD.equals(k) ? methods : List.of());
            assertTrue(order.getLastPlan().success);
        }
    }

    @Test
    void mixerDisplaysOnlyRealChoicesAndShowsTheWholeCircuitRequirement() {
        var glass = ItemKey.of("minecraft:glass");
        var wildcard = ItemKey.of("minecraft:glass", ItemKey.WILDCARD_META);
        var mixer = method("mix", MACHINE, 3, consumed(wildcard, 4), CAPS, IngredientSpec.circuit(3));
        var draft = new PatternInputs(mixer, List.of(mixer), null);
        var choices = draft.resolve(List.of(glass, glass, wildcard, SMD, BOARD));
        assertFalse(choices.editable(0));
        assertTrue(choices.editable(1));
        assertFalse(choices.editable(2));
        assertEquals(1, choices.onlyEditableInput());
        assertTrue(choices.oreAlternatives());
        assertFalse(choices.editableOutput());
        assertEquals(2, choices.inputs().get(1).size());
        var processor = choices.inputs().get(1).get(0);
        assertEquals("43/2", processor.supply(1, 0, 43).quantity());
        assertEquals("0/2", processor.supply(1, 0, 0).quantity());
        assertFalse(processor.supply(1, 1, 0).enough());
        assertTrue(processor.supply(1, 1, 1).enough());
        var plain = method("plain", MACHINE, -1, consumed(wildcard, 4));
        var onlyGlass = new PatternInputs(plain, List.of(plain), null);
        assertFalse(onlyGlass.hasEditableInput(List.of(glass)));
        assertFalse(onlyGlass.resolve(List.of(glass)).oreAlternatives());
        assertTrue(onlyGlass.resolve(List.of(glass, ItemKey.of("minecraft:glass", 1))).editable(0));
    }

    @Test
    void wildcardOnlyPatternDoesNotTurnOnSubstitutionWhenReopened() {
        var log = ItemKey.of("test:tree", ItemKey.WILDCARD_META);
        var step = method("gt:log", MACHINE, -1, consumed(log, 1));
        var methods = List.of(step);
        var open = new PatternInputs(step, methods, null);
        var strict = new PatternInputs(step, methods, open.toggleOres().pin()).toggleOres();
        var after = new PatternInputs(step, methods, strict.pin());
        assertFalse(after.allowOres);
        assertEquals(ItemKey.of("test:tree"), after.get(0));
        assertFalse(narrowStepToPinnedInputs(step, strict.pin()).inputs.get(0).accepts(ItemKey.of("test:tree", 2)));
        assertTrue(narrowStepToPinnedInputs(step, after.toggleOres().pin()).inputs.get(0).accepts(ItemKey.of("test:tree", 2)));
    }

    @Test
    void onlySingleSlotMachineVariantsAreListedEvenWithoutStockAndTheySwitchTheWholeRecipe() {
        ItemKey helium = ItemKey.of("test:helium");
        ItemKey nak = ItemKey.of("test:nak");
        IngredientSpec pump = consumed(ItemKey.of("test:pump"), 1);
        var a = method("gt:0", MACHINE, -1, CAPS, consumed(helium, 1), pump);
        var b = method("gt:1", MACHINE, -1, CAPS, consumed(nak, 1), pump);
        IngredientSpec invalid = consumed(ItemKey.of("test:other"), 1);
        var variants = List.of(a, b, b,
                method("gt:2", "gt.recipe.mixer", -1, CAPS, invalid, pump),
                method("gt:3", MACHINE, 6, CAPS, invalid, pump),
                method("gt:4", MACHINE, -1, consumed(SMD, 2), invalid, pump),
                method("gt:5", MACHINE, -1, CAPS, consumed(TIN, 1), pump),
                method("gt:6", MACHINE, -1, CAPS, consumed(ItemKey.of("test:two"), 2), pump),
                method("gt:7", MACHINE, -1, CAPS, invalid.withConsumptionChance(8000), pump),
                new RecipeStep("gt:8", RecipeStep.Kind.GT_MACHINE, MACHINE, 2, -1, 40,
                        List.of(CAPS, invalid, pump), List.of(), false, BOARD, 1,
                        List.of(new RecipeStep.ItemAmount(nak, 1))));
        var first = new PatternInputs(a, variants, null).chooseItemDirect(0, CAP, variants);
        assertFalse(first.canReplace(helium), "Do not offer a drag that changes nothing");
        assertFalse(first.canReplace(ItemKey.of("test:other")), "No compatible slot");
        assertFalse(first.canReplace(BOARD), "The displayed output is not a replacement");
        assertTrue(first.canReplace(nak));
        assertFalse(first.changesInput(0, nak));
        assertTrue(first.changesInput(1, nak));
        var choices = first.choices(1, List.of());
        assertEquals(List.of(helium, nak), choices.stream().map(PatternInputs.Choice::item).toList());
        var switched = first.choose(1, choices.get(1), variants);
        assertSame(b, switched.step);
        assertEquals(CAP, switched.get(0));
        assertFalse(matchesExactRecipe(a, switched.pin()));
        assertTrue(matchesExactRecipe(b, switched.pin()));
        assertFalse(switched.allowOres);
        assertNull(switched.chooseItemDirect(1, ItemKey.of("test:other"), variants));
        var restored = new PatternInputs(b, variants, switched.pin());
        assertEquals(nak, restored.get(1));
        assertSame(a, restored.chooseItemDirect(1, helium, variants).step);
        assertEquals(CAP, restored.get(0));
    }

    @Test
    void treeSaveLocksTheChosenStockNotTheFirstOption(@TempDir Path dir) {
        var step = method("gt:stock", MACHINE, -1, CAPS, consumed(TIN, 144));
        var stations = List.of(WorldStation.gtMachine(new BlockPos3(1, 64, 0), MACHINE, "MV", 2, 1, -1));
        var queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(dir.resolve("world.json").toFile());
        queue.addManualTreeEntry(BOARD, null, 1, PinnedRecipeSpec.encodeIndexedChoice(step));
        var order = queue.getSelectedEntry();
        queue.replanAll(Map.of(CAP, 2, TIN, 144), stations, k -> BOARD.equals(k) ? List.of(step) : List.of());
        assertTrue(order.getLastPlan().success);
        assertEquals(1, queue.saveTreePatterns(order, order.getLastPlan().rootTree, BOARD, null));
        String pin = queue.patternFor(BOARD);
        assertEquals(List.of(CAP), narrowStepToPinnedInputs(step, pin).inputs.get(0).alternatives);
        assertFalse(new PatternInputs(step, List.of(step), pin).allowOres);
        queue.replanAll(Map.of(SMD, 2, TIN, 144), stations, k -> BOARD.equals(k) ? List.of(step) : List.of());
        assertFalse(order.getLastPlan().success);
    }
}
