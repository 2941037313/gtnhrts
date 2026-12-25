package com.gtnhrts.production.recipe;

import com.gtnhrts.production.lines.FacilityDraft;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLine.Setup;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FacilityPlanningTest {
    private final ItemKey plastic = ItemKey.fluid("molten.polyethylene");
    private final ItemKey board = ItemKey.of("test:board"), component = ItemKey.of("test:part"), mold = ItemKey.of("test:mold");
    private final BlockPos3 a = new BlockPos3(1, 2, 3), b = new BlockPos3(1, 2, 4), c = new BlockPos3(1, 2, 5);
    private final WorldStation normal = WorldStation.gtMachine(a, "gt.recipe.assembler", "assembler", 2, 1, 3);
    private final WorldStation supplied = WorldStation.gtMachine(b, normal.machineId, "piped", 2, 1, 3)
            .withSetup(new Setup(List.of(plastic, mold), List.of(component), 3));
    private final RecipeStep assembly = new RecipeStep("test:recipe", RecipeStep.Kind.GT_MACHINE, normal.machineId,
            1, 3, 10, List.of(IngredientSpec.consumed(board, 1), IngredientSpec.consumed(plastic, 18),
            IngredientSpec.nonConsumedCatalyst(mold)), List.of(), false, component, 1, List.of());
    private final IRecipeSource source = target -> target.equals(component) ? List.of(assembly) : List.of();

    @Test void threeDimensionalAreaCannotAbsorbAPausedLineOrItsChestPartner() {
        var old = new FacilityDraft("old", "protected", a, null);
        old.addPort(b, true, false, "input");
        var line = old.build().withEnabled(false);
        var pair = b.up();
        var area = new com.gtnhrts.world.PassiveBlacklistStore.Region("new",
                pair.x, pair.y, pair.z, pair.x, pair.y, pair.z);
        var next = ProductionLine.passive("test", "test", area, List.of(), List.of());
        assertFalse(FacilityDraft.checkPlacement(next, null, List.of(line), p -> p.equals(b) ? pair : null, p -> true).ok);
        assertTrue(FacilityDraft.checkPlacement(next, null, List.of(line), p -> null, p -> true).ok);
    }

    @Test void residentMoldAndPipeOnlyBelongToTheirPhysicalMachine() {
        var plan = ProductionPlanner.plan(component, 2, true, Map.of(board, 2),
                List.of(normal, supplied), source, Map.of(), null, a);
        assertTrue(plan.success);
        var stage = plan.stages.get(0);
        assertEquals(Map.of(board, 2), stage.consumedInputs);
        assertTrue(stage.requiredTools.isEmpty());
        assertSame(supplied, stage.station);
        assertEquals(Map.of(plastic,18, mold,1),stage.recipe.supplied());
        assertFalse(StageMetrics.machineSlots(stage).fits(normal, stage.recipe));
        assertEquals(1,StageMetrics.machineSlots(stage).fluidIn());
        assertEquals(3,assembly.inputs.size());
        assertFalse(ProductionPlanner.plan(component,2,true,Map.of(board,2),List.of(normal),source,Map.of(),null,a).success);
    }

    @Test void stationsWithDifferentSuppliesAreAlternativeRoutesNotSharedStock() {
        var onlyPiped = normal.withSetup(new Setup(List.of(plastic), List.of(), 3));
        var onlyMold = supplied.withSetup(new Setup(List.of(mold), List.of(), 3));
        var machines = List.of(onlyPiped, onlyMold);
        var plan = ProductionPlanner.plan(component, 1, true, Map.of(board, 1, plastic, 18),
                machines, source, Map.of(), null, a);
        assertTrue(plan.success, plan.summary);
        assertSame(onlyMold, plan.stages.get(0).station);
        assertEquals(Map.of(board, 1, plastic, 18), plan.stages.get(0).consumedInputs);
        var reverse = ProductionPlanner.plan(component, 1, true, Map.of(board, 1, mold, 1),
                machines, source, Map.of(), null, b);
        assertTrue(reverse.success, reverse.summary);
        assertSame(onlyPiped, reverse.stages.get(0).station);
        assertFalse(ProductionPlanner.plan(component, 1, true, Map.of(board, 1), machines, source, Map.of(), null, a).success);
    }

    @Test void filtersNarrowOnlyTheBoundChannelAndCanFallBackToAnotherMachine() {
        var alternate = ItemKey.of("test:board2");
        var recipe = new RecipeStep("test:alternatives", RecipeStep.Kind.GT_MACHINE, normal.machineId,
                1, 3, 10, List.of(IngredientSpec.consumedAny(List.of(board, alternate), 1, "board"),
                IngredientSpec.consumed(plastic, 18)), List.of(), false, component, 1, List.of());
        var restricted = new FacilityDraft("id", "filtered", a, null);
        restricted.inputs.add(new ProductionLine.PortBinding(c, ProductionLine.PortRole.INPUT_PORT,
                Set.of(board.canonicalKey()), "boards", false, true));
        var filtered = normal.withSetup(restricted.build().setup);
        var local = recipe.atStation(filtered);
        assertNotNull(local);
        assertEquals(List.of(board), local.inputs.get(0).alternatives);
        assertEquals(List.of(plastic), local.inputs.get(1).alternatives);
        assertEquals(2, recipe.inputs.get(0).alternatives.size());
        var plain = supplied.withSetup(Setup.AUTO);
        var plan = ProductionPlanner.plan(component, 1, true, Map.of(alternate, 1, plastic, 18),
                List.of(filtered, plain), ignored -> List.of(recipe), Map.of(), null, a);
        assertTrue(plan.success, plan.summary);
        assertSame(plain, plan.stages.get(0).station);
        restricted.outputs.add(new ProductionLine.PortBinding(c.up(), ProductionLine.PortRole.OUTPUT_PORT,
                Set.of(board.canonicalKey()), "other", false, true));
        assertFalse(restricted.build().setup.allows(recipe));
    }

    @Test void noFreeRecipeNoOtherCircuitOrProduct() {
        var setup = supplied.setup;
        assertTrue(setup.allows(assembly));
        assertFalse(new Setup(List.of(),List.of(board),3).allows(assembly));
        assertFalse(new Setup(List.of(),List.of(),4).allows(assembly));
        var unbounded = new RecipeStep("p", RecipeStep.Kind.GT_MACHINE, normal.machineId,
                1, 3, 10, List.of(IngredientSpec.consumed(plastic,18)),List.of(),false,component,1,List.of());
        assertNull(unbounded.atStation(supplied));
        assertSame(unbounded, unbounded.atStation(normal));
    }

    @Test void oneDraftInfersPassiveThenBatchAndRejectsOverlappingBoxes() {
        var line = new FacilityDraft("factory","area",null,null);
        line.addPort(a,false,false,"output");
        assertFalse(line.validate(List.of(),p -> null,p -> true).ok);
        line.products.add(component);
        assertTrue(line.validate(List.of(),p -> null,p -> true).ok);
        assertEquals(ProductionLine.Mode.PASSIVE,line.mode());
        line.addPort(b,true,false,"input");
        assertEquals(ProductionLine.Mode.BLACK_BOX,line.mode());
        assertFalse(line.validate(List.of(),p -> null,p -> true).ok);
        line.recipes.add(new ProductionLine.LineRecipe("r",List.of(new RecipeStep.ItemAmount(board,1)),
                List.of(new RecipeStep.ItemAmount(component,2), new RecipeStep.ItemAmount(mold,1))));
        assertFalse(line.validate(List.of(),p -> p.equals(a)?b:a,p -> true).ok);
        assertTrue(line.validate(List.of(),p -> null,p -> true).ok);
        var recipes = ProductionLineRecipeBridge.findRecipesProducing(mold,List.of(line.build()),null);
        assertEquals(1,recipes.size());
        assertEquals(component,recipes.get(0).extraOutputs.get(0).item);
    }

    @Test void persistedTankAndMachineSettingsSurvivePauseAndEditing(@TempDir Path dir) {
        var draft = new FacilityDraft("id","assembly",a,null);
        draft.addPort(b, true, true, "liquid");
        draft.addPort(c, true, false, "items");
        draft.circuit = 3;
        draft.supplies.add(plastic);
        draft.products.add(component);
        var line = draft.build().withEnabled(false);
        var file = dir.resolve("line.properties").toFile();
        ProductionLineStore.saveToFile(file,Map.of(line.id,line), Map.of());
        var stored = new HashMap<String,ProductionLine>();
        ProductionLineStore.loadFromFile(file,stored,null);
        var after = new FacilityDraft(null,"",null,stored.get(line.id)).build();
        assertEquals(line.setup,after.setup);
        assertFalse(after.enabled);
        assertEquals(b,after.findBestInputPortFor(plastic).pos);
        assertEquals(c,after.findBestInputPortFor(board).pos);
    }

    @Test void mixedItemBoxAndNativeFluidKeepDistinctReceipts() {
        var draft = new FacilityDraft("mixed","mixed",a,null);
        draft.addPort(b,true,false,"materials");
        draft.addPort(c,false,false,"results");
        var line = draft.build();
        assertTrue(line.routesInput(board));
        assertFalse(line.routesInput(plastic));
        assertFalse(line.routesOutput(plastic));
        var stage = new ProductionPlan.PlannedStage(0, assembly, normal,2,2,Map.of(board,2,plastic,36),List.of());
        var run = new com.gtnhrts.production.execution.ActiveMachineRun(stage,0);
        run.boundLine=line;
        assertTrue(run.pendingInput(true));
        assertTrue(run.pendingInput(false));
        assertTrue(run.usesExternalOutput());
        run.remainingItemsToLoad.put(board,0);
        assertFalse(run.pendingInput(false));
        assertEquals(0,run.batchesAvailableForHarvest());
        run.remainingFluidsToLoad.put(plastic,18);
        assertEquals(1,run.batchesAvailableForHarvest());
        run.remainingFluidsToLoad.put(plastic,0);
        assertEquals(2,run.batchesAvailableForHarvest());
        assertTrue(ProductionLine.PortBinding.generic(b,ProductionLine.PortRole.INPUT_PORT).accepts(plastic),
                "legacy generic boxes keep their filled-cell behavior");
    }

    @Test void aSingleBatchInTheInputBoxCanStartMixedProduction() {
        var draft = new FacilityDraft("mixed", "mixed", a, null);
        draft.addPort(b, true, false, "solids");
        var other = ItemKey.of("test:screw");
        var stage = new ProductionPlan.PlannedStage(0, assembly, normal, 4, 4,
                Map.of(board, 4, other, 8, plastic, 72), List.of());
        var run = new com.gtnhrts.production.execution.ActiveMachineRun(stage, 0);
        run.boundLine = draft.build();
        assertFalse(run.readyForDirectLoad());
        run.loadedOnce = true;
        run.remainingItemsToLoad.put(board, 3);
        run.remainingItemsToLoad.put(other, 7);
        assertFalse(run.readyForDirectLoad(), "one screw is insufficient");
        run.remainingItemsToLoad.put(other, 6);
        assertTrue(run.readyForDirectLoad(), "do not wait for four batches to fit into the box");
        assertEquals(0, run.batchesAvailableForHarvest());
        run.remainingFluidsToLoad.put(plastic, 54);
        assertEquals(1, run.batchesAvailableForHarvest());
        assertFalse(run.readyForDirectLoad(), "refill the box first");
        run.remainingItemsToLoad.put(board, 2);
        run.remainingItemsToLoad.put(other, 4);
        assertTrue(run.readyForDirectLoad());
    }

    @Test void wasteIsExplicitAndExclusiveAndSurvivesRoundtrip(@TempDir Path dir) {
        var draft = new FacilityDraft("site","site",a,null);
        draft.wastePos=b;
        draft.trash=true;
        assertFalse(draft.validate(List.of(),p -> null,p -> true).ok);
        draft.wasteFluids.add(plastic);
        assertTrue(draft.validate(List.of(),p -> null,p -> true).ok);
        var site = draft.build();
        assertTrue(site.isWastePort(b));
        assertTrue(site.blocksPublicStorageFetchAt(b));
        assertTrue(site.blocksPublicDepositAt(b));
        assertTrue(site.conflictsWithBinding(b,null,false));
        assertTrue(site.setup.waste().accepts(plastic.getFluidName()));
        assertFalse(site.setup.waste().accepts("water"));
        assertFalse(site.setup.waste().accepts("oxygen"));
        var file=dir.resolve("waste.properties").toFile();
        ProductionLineStore.saveToFile(file,Map.of(site.id,site),Map.of());
        var after = new HashMap<String,ProductionLine>();
        ProductionLineStore.loadFromFile(file,after,null);
        assertEquals(site.setup,after.get(site.id).setup);
    }

    @Test void pickingAPausedPeerFindsTheExistingEditorWithoutEnablingOrDuplicatingIt() {
        var store = ProductionLineStore.get();
        store.clearAllInMemory();
        try {
            var draft = new FacilityDraft("furnaces", "group", a, null);
            draft.peers.add(b);
            draft.addPort(c, true, false, "materials");
            var paused = draft.build().withEnabled(false);
            store.putLine(paused);
            assertNull(store.machineLine(b));
            assertSame(paused, store.machineLineForEditing(b));
            assertSame(paused, store.machineLineForEditing(a));
            assertNull(store.machineLineForEditing(c));
            var opened = new FacilityDraft("new", "", b, store.machineLineForEditing(b));
            assertEquals(a, opened.machine);
            assertEquals(paused.id, opened.id);
            assertEquals(paused.inputPorts, opened.inputs);
            assertEquals(1, store.size());
            assertNull(store.machineLine(a));
            var next = paused.withEnabled(true);
            store.defer(next);
            assertTrue(store.pending(store.machineLineForEditing(b).id));
            assertNull(store.machineLine(b));
        } finally { store.clearAllInMemory(); }
    }

    @Test void pendingRebindLeavesOriginalOwnerLiveAndCannotCrossWorld() {
        var store=ProductionLineStore.get();
        store.clearAllInMemory();
        try {
            var draft = new FacilityDraft("pending","pending",a,null);
            draft.addPort(b,true,false,"materials");
            var before=draft.build();
            store.putLine(before);
            var after=before.withEnabled(false);
            store.defer(after);
            assertTrue(store.pending(before.id));
            assertSame(before,store.getLine(before.id));
            assertSame(after,store.forEditing().get(0));
            assertEquals(1,store.applyDeferred());
            assertSame(after,store.getLine(before.id));
            store.defer(before);
            store.clearAllInMemory();
            assertEquals(0,store.applyDeferred());
            assertNull(store.getLine(before.id));
        } finally { store.clearAllInMemory(); }
    }

    @Test void sharedControllersUseOneConfigurationAndRotateOnlyEquivalentInputs(@TempDir Path dir) {
        var line = new FacilityDraft("furnaces","group",a,null);
        line.peers.add(b);
        line.addPort(c,true,false,"first");
        line.addPort(c.up(),true,false,"second");
        var merged = line.build();
        assertTrue(merged.ownsMachine(b));
        assertTrue(merged.withEnabled(false).blocksPublicMachineAt(b));
        assertTrue(merged.conflictsWithBinding(b,null,false));
        var file = dir.resolve("setup.properties").toFile();
        ProductionLineStore.saveToFile(file,Map.of(merged.id,merged),Map.of());
        var stored = new HashMap<String, ProductionLine>();
        ProductionLineStore.loadFromFile(file, stored,null);
        assertEquals(List.of(b),stored.get(merged.id).setup.peers());
        var run = new com.gtnhrts.production.execution.ActiveMachineRun(
                new ProductionPlan.PlannedStage(0,assembly,normal,1,1,Map.of(board,1),List.of()),0);
        run.boundLine=merged;
        assertEquals(c,run.nextInput(board,0).pos);
        run.fullInput(board,c);
        assertEquals(c.up(),run.nextInput(board,0).pos);
        line.inputs.add(ProductionLine.PortBinding.filtered(a.up(),ProductionLine.PortRole.INPUT_PORT,
                Set.of(board.canonicalKey()),"filtered"));
        assertEquals(List.of(a.up()),line.build().inputsFor(board).stream().map(p -> p.pos).toList());
    }

    @Test void continuousOutputDoesNotCreditAFictitiousRemainderOfABucket() {
        var line = ProductionLine.passive("supply","supply",null,List.of(new ProductionLine.PortBinding(
                a,ProductionLine.PortRole.OUTPUT_PORT,Set.of(),"Tank",true)),List.of(plastic));
        var plan = ProductionPlanner.plan(plastic,18,true,Map.of(),List.of(WorldStation.productionLine(line)),
                item -> ProductionLineRecipeBridge.findRecipesProducing(item,List.of(line),null),Map.of(),null,b);
        assertTrue(plan.success);
        assertEquals(18, plan.stages.get(0).expectedOutputCount);
    }
}
