package com.gtnhrts.production.recipe;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.WorldStation;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.world.EnderIoMachine.*;
import static org.junit.jupiter.api.Assertions.*;

class EnderIoRecipeTest {
    private final Item item = new Item() {{ setHasSubtypes(true); }};
    private ItemStack stack(int meta) { return new ItemStack(item, 1, meta); }
    private ItemKey key(int meta) { return ItemKey.of("test:material", meta); }

    // Method signatures follow the optional 1.7.10 managers, including the spelling of getEquivelentInputs.
    record Input(int getSlotNumber, ItemStack getInput, ItemStack[] getEquivelentInputs) {
        public boolean isFluid() { return false; }
        public boolean isInput(ItemStack stack) {
            return getEquivelentInputs != null || stack.getItemDamage() == getInput.getItemDamage();
        }
    }

    record Output(ItemStack getOutput, float getChance) {
        public boolean isFluid() { return false; }
    }

    record Recipe(Input[] getInputs, Output[] getOutputs) {
        public boolean isValid() { return true; }
        public int getEnergyRequired() { return 10001; }
    }

    private List<RecipeStep> read(EnderIoMachine machine, Input[] in, Output... out) throws Exception {
        return EnderIoRecipe.read(machine, new Recipe(in, out), stack -> key(stack.getItemDamage()));
    }

    private WorldStation station(EnderIoMachine machine, int power) {
        return machine.station(new BlockPos3(3, 65, 2), power, true);
    }

    @Test void slicePreservesPositionsRepeatedIngredientsAndOreDictionaryChoices() throws Exception {
        var chip = new Input(4, stack(4), null);
        var silicon = new Input(5, stack(1), new ItemStack[] {stack(1), stack(2), stack(1)});
        var plate = new Input(0, stack(3), null);
        var in = new Input[] {chip, silicon, plate, new Input(2, stack(3), null)};
        var step = read(SLICE, in, new Output(stack(5), 1)).get(0);
        assertEquals(List.of(0, 2, 4, 5), step.enderIo().slots());
        assertEquals(4, step.inputs.size());
        assertTrue(step.inputs.get(0).accepts(key(3)));
        assertTrue(step.inputs.get(1).accepts(key(3)));
        assertFalse(step.inputs.get(1).accepts(key(4)));
        assertEquals(List.of(key(1), key(2)), step.inputs.get(3).alternatives);
        assertSame(step.enderIo(), step.withPinnedInputs(step.inputs, List.of()).enderIo());
        assertTrue(step.isMachineRecipe());
        assertFalse(step.isCraftingRecipe());
        assertTrue(read(SLICE, new Input[]{chip, chip}, new Output(stack(5), 1)).isEmpty());
        assertTrue(read(SLICE, new Input[]{new Input(6, stack(4), null)}, new Output(stack(5), 1)).isEmpty());
        assertTrue(read(SLICE, new Input[]{new Input(7, stack(4), null)}, new Output(stack(5), 1)).isEmpty());
    }

    @Test void sagBonusRollsDoNotCreatePhantomResourcesOrRestrictActualReceipts() throws Exception {
        var steps = read(SAG, new Input[] {new Input(-1, stack(1), null)},
                new Output(stack(2), 1), new Output(stack(2), .2f), new Output(stack(3), .15f));
        assertEquals(2, steps.size());
        var guaranteed = steps.get(0);
        assertTrue(guaranteed.extraOutputs.isEmpty());
        assertEquals(10000, guaranteed.outputChance);
        assertEquals(1500, steps.get(1).outputChance);
        assertEquals(List.of(key(3)), guaranteed.otherProducts());
        assertEquals(List.of(key(2)), steps.get(1).otherProducts());
        assertTrue(guaranteed.sharesProductsWith(steps.get(1)));
        assertTrue(guaranteed.withPinnedInputs(guaranteed.inputs, List.of()).sharesProductsWith(steps.get(1)));
        assertEquals(key(2), steps.get(1).extraOutputs.get(0).item);
        var stage = new ProductionPlan.PlannedStage(0, guaranteed, station(SAG, 20), 1, 1, Map.of(key(1), 1), List.of());
        var run = new ActiveMachineRun(stage, 0);
        assertFalse(run.exceedsPhysicalYield(2));
        assertFalse(run.isComplete());
        run.collectedOutput = 2;
        assertTrue(run.isComplete());
        assertFalse(run.canReleaseStation());
        run.sagSettled = true;
        assertTrue(run.canReleaseStation());
        assertTrue(read(SAG, new Input[] {new Input(1, stack(1), null)}, new Output(stack(2), 1)).isEmpty());
    }

    @Test void stationOnlyAcceptsItsOwnRoutesAndEstimatesUseInstalledCapacitorPower() throws Exception {
        var in = new Input[] {new Input(-1, stack(1), null), new Input(-1, stack(2), null)};
        var step = read(ALLOY, in, new Output(stack(5), 1)).get(0);
        assertEquals(List.of(0, 1), step.enderIo().slots());
        var alloy = station(ALLOY, 80);
        var sag = station(SAG, 80);
        assertEquals(501, step.durationTicks);
        assertEquals(252, WorldStation.estimateDurationTicksOn(alloy, step, 2));
        assertTrue(alloy.supportsMachine(ALLOY.id, 0));
        assertFalse(ALLOY.station(alloy.pos, 80, false).supportsMachine(ALLOY.id, 0));
        assertFalse(alloy.supportsMachine("vanilla:furnace", 0));
        assertFalse(sag.supportsMachine(ALLOY.id, 0));
        assertFalse(alloy.supportsMachine("gt.recipe.alloysmelter", 0));
        assertFalse(alloy.supportsCircuit(3));
        assertFalse(alloy.supportsPhysicalCapacity(0, 0, 4, 1, -1, false, 0));
        assertFalse(sag.supportsPhysicalCapacity(0, 0, 2, 1, -1, false, 0));
        assertFalse(sag.supportsPhysicalCapacity(1, 0, 1, 1, -1, false, 0));
        assertTrue(InGameRecipeSource.anyStationCanRun(List.of(alloy), ALLOY.id, 0, 0, false, -1, 0, 0, 2, 1));
        assertFalse(InGameRecipeSource.anyStationCanRun(List.of(sag), ALLOY.id, 0, 0, false, -1, 0, 0, 2, 1));
    }

    @Test void neiPinsAreSpecificToEnderIoEvenWhenOtherModsAlsoProvideAnAlloySmelter() {
        assertEquals(ALLOY.id, PinnedRecipeSpec.resolveMachineIdFromNames(
                "crazypants.enderio.nei.AlloySmelterRecipeHandler", "", null));
        assertEquals(SAG.id, PinnedRecipeSpec.resolveMachineIdFromNames("", "EnderIOSagMill", null));
        assertEquals(SLICE.id, PinnedRecipeSpec.resolveMachineIdFromNames("", "EnderIOSliceAndSplice", null));
        assertFalse(PinnedRecipeSpec.hasExplicitRecipeConstraint(ALLOY.id));
        assertNotEquals(ALLOY.id, PinnedRecipeSpec.resolveMachineIdFromNames(
                "other.mod.AlloySmelterRecipeHandler", "", "other:smelter"));
    }
}
