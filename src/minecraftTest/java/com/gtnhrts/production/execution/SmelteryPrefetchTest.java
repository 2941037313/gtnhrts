package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.TinkersSmelteryAction;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

class SmelteryPrefetchTest {
    private static final ItemKey ALUMINIUM = ItemKey.of("TConstruct:materials", 11);
    private static final ItemKey COPPER = ItemKey.of("IC2:itemIngot", 0);
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot");
    private static final ItemKey PLANK = ItemKey.of("minecraft:planks", 0);
    private static final ItemKey STICK = ItemKey.of("minecraft:stick");
    private static final Map<ItemKey, Integer> CHEST = Map.of(
            ALUMINIUM, 16, COPPER, 16, IRON, 16, PLANK, 16, STICK, 16);
    private static final WorldStation SMELTERY = WorldStation.ticSmeltery(new BlockPos3(1, 64, 1));
    private static final WorldStation TABLE = WorldStation.craftingStation(new BlockPos3(2, 64, 1), "table");

    @Test void returningForWoodDoesNotPickUpTheThreeIngotsAlreadyInTheFurnace() throws Exception {
        var wood = craft(3, Map.of(PLANK, 1, STICK, 2), Set.of());
        var job = job(melt(0, ALUMINIUM, "aluminum"), melt(1, COPPER, "copper"), melt(2, IRON, "iron"), wood);
        var primary = Map.of(PLANK, 1);
        assertEquals(CHEST.keySet(), missing(job));
        assertEquals(Map.of(PLANK, 1, STICK, 2, ALUMINIUM, 1, COPPER, 1, IRON, 1), fetch(job, wood, primary));

        load(job, 3);
        assertEquals(Set.of(PLANK, STICK), missing(job));
        assertEquals(Map.of(PLANK, 1, STICK, 2), fetch(job, wood, primary));
    }

    @Test void aLaterUseOfTheSameIngotStillCountsBothOnAndOffTheInitialShoppingList() throws Exception {
        var first = craft(2, Map.of(IRON, 1), Set.of());
        var later = craft(3, Map.of(IRON, 3, COPPER, 2), Set.of(2));
        var job = job(melt(0, IRON, "iron"), melt(1, COPPER, "copper"), first, later);
        load(job, 2);

        assertEquals(Set.of(IRON, COPPER), missing(job));
        // Iron is merged into an existing request. Copper is picked up only for the later, blocked step.
        assertEquals(Map.of(IRON, 4, COPPER, 2), fetch(job, first, Map.of(IRON, 1)));
    }

    @Test void completedCraftsAndRunningMachinesDoNotReappearInTheSweep() throws Exception {
        var done = craft(0, Map.of(PLANK, 2, STICK, 1), Set.of());
        var lathe = WorldStation.gtMachine(new BlockPos3(3, 64, 1), "gt.recipe.lathe", "Lathe", 1, 0, -1);
        var running = stage(1, RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe", lathe,
                Map.of(IRON, 1), ItemKey.of("test:rod"), 1, Set.of());
        var next = craft(2, Map.of(STICK, 2), Set.of());
        var job = job(done, running, next);
        ((boolean[]) field("completedStages").get(job))[0] = true;
        var run = new ActiveMachineRun(running, 0);
        run.remainingItemsToLoad.clear();
        @SuppressWarnings("unchecked")
        var machines = (Map<Integer, ActiveMachineRun>) field("runningStages").get(job);
        machines.put(1, run);

        assertTrue(job.isStageCompleted(0));
        assertTrue(job.isStageRunning(1));
        assertEquals(Set.of(STICK), missing(job));
        assertEquals(Map.of(STICK, 2), fetch(job, next, Map.of(STICK, 2)));
    }

    private static ProductionJob job(PlannedStage... steps) {
        return new ProductionJob(ProductionPlan.ok(steps[steps.length - 1].recipe.primaryOutput, 1,
                List.of(steps), Map.of(), CHEST, null));
    }

    private static PlannedStage melt(int index, ItemKey ingot, String metal) {
        return stage(index, RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", SMELTERY,
                Map.of(ingot, 1), ItemKey.smelteryFluid(metal), 144, Set.of());
    }

    private static PlannedStage craft(int index, Map<ItemKey, Integer> inputs, Set<Integer> dependencies) {
        return stage(index, RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", TABLE,
                inputs, ItemKey.of("test:part_" + index), 1, dependencies);
    }

    private static PlannedStage stage(int index, RecipeStep.Kind kind, String machine, WorldStation station,
                                      Map<ItemKey, Integer> inputs, ItemKey output, int count, Set<Integer> dependencies) {
        var ingredients = inputs.entrySet().stream().map(e -> IngredientSpec.consumed(e.getKey(), e.getValue())).toList();
        var recipe = new RecipeStep("test:step_" + index, kind, machine, 0, -1, 20,
                ingredients, null, false, output, count, List.of());
        return new PlannedStage(index, recipe, station, 1, count, inputs, List.of(), dependencies);
    }

    // Hand real loader receipts to the job so production code registers each asynchronous melt.
    private static void load(ProductionJob job, int count) throws Exception {
        var specs = job.getPlan().stages.subList(0, count).stream().map(stage -> {
            var spec = new TinkersSmelteryAction.MeltLoadSpec(stage, 0);
            spec.loadedThisVisit = 1;
            return spec;
        }).toList();
        field("activeStep").set(job, TinkersSmelteryAction.createParallelMeltLoader(specs.get(0).stage, specs));
        field("activeStepStageIdx").setInt(job, 0);
        var finish = ProductionJob.class.getDeclaredMethod("onActiveStepDone", Minecraft.class);
        finish.setAccessible(true);
        finish.invoke(job, (Object) null);
        for (int index = 0; index < count; index++) assertTrue(job.isStageRunning(index));
    }

    private static Field field(String name) throws NoSuchFieldException {
        var field = ProductionJob.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Object missing(ProductionJob job) throws Exception {
        var collect = ProductionJob.class.getDeclaredMethod("collectAllUpcomingMissingKeys", Minecraft.class, Map.class);
        collect.setAccessible(true);
        return collect.invoke(job, null, Map.of());
    }

    private static Map<ItemKey, Integer> fetch(ProductionJob job, PlannedStage stage,
                                               Map<ItemKey, Integer> primary) throws Exception {
        var batch = new LinkedHashMap<>(primary);
        var prefetch = ProductionJob.class.getDeclaredMethod("populatePiggybackPreFetch", Minecraft.class,
                BlockPos3.class, Map.class, Map.class, int.class, Map.class, int.class);
        prefetch.setAccessible(true);
        try (var loader = mockStatic(Loader.class)) {
            prefetch.invoke(job, null, new BlockPos3(5, 64, 1), Map.of(), CHEST, stage.stageIndex, batch, 8);
        }
        return batch;
    }
}
