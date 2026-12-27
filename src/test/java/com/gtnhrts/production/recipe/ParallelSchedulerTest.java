package com.gtnhrts.production.recipe;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ParallelSchedulerTest {
    private static final BlockPos3 ORIGIN = new BlockPos3(0, 64, 0);
    private static final String MILL = "gt.recipe.macerator";
    private final WorldStation first = machine(1, MILL), second = machine(2, MILL);
    private final WorldStation assembler = machine(3, "gt.recipe.assembler");
    private final ItemKey ore = ItemKey.of("test:ore"), part = ItemKey.of("test:part");

    private WorldStation machine(int x, String map) {
        return WorldStation.gtMachine(ORIGIN.offset(x, 0, 0), map, "LV", 1, 1, -1);
    }

    private RecipeStep recipe(WorldStation station, ItemKey output, int ticks, ItemKey... inputs) {
        return new RecipeStep("make-" + output.registryId, RecipeStep.Kind.GT_MACHINE, station.machineId,
                station.tier, -1, ticks, Arrays.stream(inputs).map(k -> IngredientSpec.consumed(k, 1)).toList(),
                List.of(), false, output, 1, List.of());
    }

    private PlannedStage stage(int i, WorldStation station, int ticks, Integer... deps) {
        var recipe = recipe(station, ItemKey.of("test:part_" + i), ticks, ore);
        return new PlannedStage(i, recipe, station, 1, 1, Map.of(ore, 1), List.of(), Set.of(deps));
    }

    private ProductionPlan order(List<WorldStation> stations) {
        var left = ItemKey.of("test:left");
        var right = ItemKey.of("test:right");
        var recipes = List.of(recipe(first, left, 24000, ore), recipe(first, right, 48000, ore),
                recipe(assembler, part, 200, left, right));
        return ProductionPlanner.plan(part, 1, true, Map.of(ore, 2), stations,
                key -> recipes.stream().filter(r -> r.primaryOutput.equals(key)).toList(), Map.of(), null, ORIGIN);
    }

    @Test void previewOverlapsIndependentSingleBatchesWithoutChangingTheOrder() {
        var single = order(List.of(first, assembler));
        var pair = order(List.of(first, second, assembler));
        assertTrue(single.success, single.summary);
        assertTrue(pair.success, pair.summary);
        assertEquals(72200, single.timeline().remainingTicks());
        assertEquals(48200, pair.timeline().remainingTicks());
        assertEquals(0, pair.timeline().startInTicks(0));
        assertEquals(0, pair.timeline().startInTicks(1));
        assertEquals(48000, pair.timeline().startInTicks(2));
        assertNotEquals(pair.stages.get(0).station.pos, pair.stages.get(1).station.pos);
        assertSame(first, pair.stages.get(pair.timeline().bottleneck()).station);
        assertEquals(3, pair.stages.size());
        assertEquals(single.baseResourcesUsed, pair.baseResourcesUsed);
        assertEquals(Map.of(ore, 2), pair.baseResourcesUsed);
        for (int i = 0; i < single.stages.size(); i++) {
            var a = single.stages.get(i);
            var b = pair.stages.get(i);
            assertEquals(a.recipe.recipeId, b.recipe.recipeId);
            assertEquals(a.dependsOn, b.dependsOn);
            assertEquals(a.consumedInputs, b.consumedInputs);
            assertEquals(a.requiredTools, b.requiredTools);
            assertEquals(a.batches, b.batches);
            assertEquals(a.expectedOutputCount, b.expectedOutputCount);
        }
    }

    @Test void aSerialChainAndOneIndivisibleBatchKeepThePlannedStation() {
        var a = stage(0, first, 800);
        var b = stage(1, first, 1200, 0);
        var pool = List.of(first, second, assembler);
        assertEquals(1, ParallelScheduler.split(List.of(a), pool, null).size());
        var result = ParallelScheduler.split(List.of(a, b), pool, null);
        assertSame(first, result.get(0).station);
        assertSame(first, result.get(1).station);
        assertEquals(Set.of(0), result.get(1).dependsOn);
    }

    @Test void aCarriedMoldCanOnlyBeLoadedAtOneMachineUntilPickup() {
        var mold = ItemKey.of("test:mold");
        var peer = machine(4, assembler.machineId);
        var inputs = List.of(IngredientSpec.consumed(ore, 1), IngredientSpec.nonConsumedCatalyst(mold));
        var recipe = new RecipeStep("with-mold", RecipeStep.Kind.GT_MACHINE, assembler.machineId, 1, -1,
                600, inputs, List.of(), false, part, 1, List.of());
        var batch = new PlannedStage(0, recipe, assembler, 4, 4, Map.of(ore, 4), List.of(mold));
        var other = new PlannedStage(1, recipe, assembler, 1, 1, Map.of(ore, 1), List.of(mold));
        var result = ParallelScheduler.split(List.of(batch, other), List.of(assembler, peer), null);
        assertEquals(2, result.size());
        assertEquals(4, result.get(0).batches);
        assertEquals(Map.of(ore, 4), result.get(0).consumedInputs);
        assertEquals(List.of(mold), result.get(0).requiredTools);
        assertSame(assembler, result.get(1).station);
        assertEquals(3000, ProductionPlan.ok(part, 5, result, Map.of(), Map.of(), null).timeline().remainingTicks());
    }

    @Test void independentMoldsCanMoveWholeBatchesToAnIdleMachine() {
        var peer = machine(4, assembler.machineId);
        var mold = ItemKey.of("test:mold", 1);
        var otherMold = ItemKey.of("test:mold", 2);
        var a = stage(0, assembler, 600);
        var b = stage(1, assembler, 600);
        var other = new PlannedStage(1, b.recipe, assembler, 1, 1, b.consumedInputs, List.of(otherMold));
        for (var tools : List.of(List.<ItemKey>of(), List.of(mold))) {
            var batch = new PlannedStage(0, a.recipe, assembler, 1, 1, a.consumedInputs, tools);
            var steps = ParallelScheduler.split(List.of(batch, other), List.of(assembler, peer), null);
            assertSame(assembler, steps.get(0).station);
            assertSame(peer, steps.get(1).station);
            assertEquals(List.of(otherMold), steps.get(1).requiredTools);
            assertEquals(600, ProductionPlan.ok(part, 1, steps, Map.of(), Map.of(), null).timeline().remainingTicks());
        }
    }

    @Test void aQueuedStepCannotReserveTheMachineNeededByANewlyUnlockedCriticalBranch() {
        var steps = ParallelScheduler.split(List.of(stage(0, first, 200), stage(1, first, 600),
                stage(2, first, 500), stage(3, first, 400, 0), stage(4, assembler, 2000, 3),
                stage(5, assembler, 60, 1, 2, 4)), List.of(first, second, assembler), null);
        var timeline = ProductionPlan.ok(part, 1, steps, Map.of(), Map.of(), null).timeline();
        assertSame(first, steps.get(3).station);
        assertEquals(200, timeline.startInTicks(3));
        assertEquals(600, timeline.startInTicks(2));
        assertEquals(2660, timeline.remainingTicks());
    }

    @Test void longestReadyWorkGetsFirstChoiceAndShorterStepsShareTheOtherMachine() {
        var result = ParallelScheduler.split(List.of(stage(0, first, 200), stage(1, first, 600),
                stage(2, first, 900)), List.of(first, second), null);
        assertSame(first, result.get(2).station);
        assertSame(second, result.get(1).station);
        assertSame(second, result.get(0).station);
        assertEquals(900, ProductionPlan.ok(part, 1, result, Map.of(), Map.of(), null).timeline().remainingTicks());
    }

    @Test void simultaneousReleasesKeepBothMachinesBusyAcrossSeveralWaves() {
        var steps = java.util.stream.IntStream.range(0, 10).mapToObj(i -> stage(i, first, 600)).toList();
        var scheduled = ParallelScheduler.split(steps, List.of(first, second), null);
        var timeline = ProductionPlan.ok(part, 1, scheduled, Map.of(), Map.of(), null).timeline();
        for (int i = 0; i < 10; i++) {
            assertSame(i % 2 == 0 ? first : second, scheduled.get(i).station);
            assertEquals(600 * (i / 2), timeline.startInTicks(i));
        }
        assertEquals(3000, timeline.remainingTicks());
    }

    @Test void noDetourForAnUnrelatedMachineWrongSetupOrShortDistantTrip() {
        var a = stage(0, first, 300);
        var b = stage(1, first, 200);
        var unrelated = machine(4, "gt.recipe.compressor");
        var different = machine(5, MILL).withSetup(new ProductionLine.Setup(List.of(), List.of(), 12));
        var unpowered = machine(6, MILL).withExtraTag("gt:underpowered");
        var far = machine(120, MILL);
        var result = ParallelScheduler.split(List.of(a, b), List.of(first, unrelated, different, unpowered, far), null);
        assertSame(first, result.get(0).station);
        assertSame(first, result.get(1).station);
    }

    @Test void doesNotAddBackAMachineOutsideThePermittedSnapshot(@TempDir Path temp) {
        var access = StorageAccessConfig.createIsolatedForTest(temp.resolve("access.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        access.setMachineRule(second.pos, StorageAccessConfig.MachineRule.BLACKLIST);
        var snapshot = List.of(first, second, assembler).stream()
                .filter(s -> access.isPublicStationPermitted(s, ORIGIN)).toList();
        assertEquals(List.of(first, assembler), snapshot);
        assertEquals(72200, order(snapshot).timeline().remainingTicks());
    }

    @Test void duplicateEntriesAndTwoFacesOfOneOvenCannotMultiplyItsCapacity() {
        var controller = ORIGIN.offset(0, 1, 0);
        var front = WorldStation.railcraftCokeOven(first.pos, controller);
        var side = WorldStation.railcraftCokeOven(second.pos, controller);
        var only = List.of(front, side, side);
        var result = ParallelScheduler.split(List.of(stage(0, front, 600), stage(1, front, 600)), only, null);
        assertSame(front, result.get(1).station);
        var batch = new PlannedStage(0, recipe(front, part, 600, ore), front, 4, 4, Map.of(ore, 4), List.of());
        assertEquals(1, ParallelScheduler.split(List.of(batch), only, null).size());
        var other = WorldStation.railcraftCokeOven(ORIGIN.offset(8, 0, 0), ORIGIN.offset(8, 1, 0));
        var split = ParallelScheduler.split(List.of(batch), List.of(front, side, other, other), null);
        assertEquals(2, split.size());
        assertSame(other, split.get(1).station);
        assertEquals(4, split.get(0).batches + split.get(1).batches);
    }

    private WorldStation group(int x, int in, int out) {
        return WorldStation.gtMultiblock(ORIGIN.offset(x, 0, 0), MILL, "Mill", 1, 30401, 0, false,
                List.of(), List.of(ORIGIN.offset(in, 1, 0)), List.of(ORIGIN.offset(out, 1, 0)), List.of(), List.of());
    }

    @Test void chainedSharedBusesAndReversedInputOutputRolesReserveOnePhysicalGroup() {
        var a = group(1, 1, 2);
        var b = group(2, 1, 3);
        var c = group(3, 4, 3);
        var reverse = group(4, 2, 6);
        var separate = group(5, 7, 8);
        var steps = List.of(stage(0, a, 800), stage(1, a, 600));
        var shared = ParallelScheduler.split(steps, List.of(a, c, reverse, b), null);
        assertSame(a, shared.get(1).station);
        var independent = ParallelScheduler.split(steps, List.of(a, c, reverse, b, separate), null);
        assertSame(a, independent.get(0).station);
        assertSame(separate, independent.get(1).station);
    }
}
