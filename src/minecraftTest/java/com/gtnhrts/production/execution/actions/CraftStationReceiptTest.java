package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CraftStationReceiptTest {
    private final Item item = new Item() {{ setHasSubtypes(true); }};
    private final ItemStack output = new ItemStack(item, 2, 3);
    private final InventoryBasic inventory = new InventoryBasic("table", false, 16);
    private final Slot first = new Slot(inventory, 9, 0, 0);
    private final Slot second = new Slot(inventory, 10, 0, 0);
    private final ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(null, null, null);
    private final WorldStation table = WorldStation.craftingStation(new BlockPos3(1, 2, 3), "table");
    private final IngredientSpec left = IngredientSpec.consumed(ItemKeyAdapter.fromStack(input(1, 1)), 1);
    private final IngredientSpec right = IngredientSpec.consumed(ItemKeyAdapter.fromStack(input(1, 2)), 1);
    private IngredientSpec[] pattern;

    private ItemStack input(int count, int meta) {
        return new ItemStack(item, count, meta);
    }

    private void fill(int count) {
        slots.craftGridSlots.get(0).putStack(count == 0 ? null : input(count, 1));
        slots.craftGridSlots.get(1).putStack(count == 0 ? null : input(count, 2));
    }

    private CraftStationAction stage(WorldStation station, int batches, int filled) {
        int size = station == null ? 4 : 9;
        for (int i = 0; i < size; i++) slots.craftGridSlots.add(new Slot(inventory, i, 0, 0));
        slots.playerSlots.addAll(List.of(first, second));
        fill(filled);
        RecipeStep recipe = new RecipeStep("table", size == 4 ? RecipeStep.Kind.CRAFTING_2X2 : RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, 0, 1, List.of(left, right), List.of(left, right), true,
                ItemKeyAdapter.fromStack(output), 2, List.of());
        pattern = RecipeStep.GridLayoutPolicy.resolveTargetPattern(recipe.craftingGrid, recipe.inputs, true, size);
        return new CraftStationAction(new ProductionPlan.PlannedStage(0, recipe, station, batches, batches * 2, Map.of(), List.of()));
    }

    private CraftResultPickup begin(CraftStationAction action) {
        return action.beginPickup(slots, CraftGridBatch.inspect(slots.craftGridSlots, pattern, true), output);
    }

    @Test void paperWithOneWaterBucketPerCraftOnlyCreditsFourConfirmedBatches() {
        // 逐格填料可一次分完 32 份木末，中心不可堆叠的水桶每次只够做两张纸。
        Item empty = new Item() {};
        Item water = new Item() {{ setMaxStackSize(1); setHasSubtypes(true); setContainerItem(empty); }};
        var fullBucket = new ItemStack(water, 1, 2);
        var bucket = IngredientSpec.consumed(ItemKeyAdapter.fromStack(fullBucket), 1);
        var layout = List.of(left, left, left, left, bucket, left, left, left, left);
        RecipeStep recipe = new RecipeStep("paper", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, 0, 1, layout, layout, true, ItemKeyAdapter.fromStack(output), 2, List.of());
        var action = new CraftStationAction(new ProductionPlan.PlannedStage(0, recipe, table, 4, 8, Map.of(), List.of()));
        pattern = layout.toArray(IngredientSpec[]::new);
        for (int i = 0; i < 9; i++) {
            Slot slot = new Slot(inventory, i, 0, 0);
            if (i != 4) slot.putStack(input(4, 1));
            slots.craftGridSlots.add(slot);
        }
        slots.playerSlots.addAll(List.of(first, second));
        first.putStack(input(3, 3)); // 原有的三张纸不算本次产出。
        for (int batch = 1; batch <= 4; batch++) {
            assertNull(CraftGridBatch.inspect(slots.craftGridSlots, pattern, true));
            slots.craftGridSlots.get(4).putStack(fullBucket.copy());
            CraftResultPickup pickup = begin(action);
            assertEquals(1, pickup.limit);
            assertFalse(pickup.direct);
            for (Slot slot : slots.craftGridSlots) slot.decrStackSize(1);
            second.putStack(new ItemStack(empty, batch));
            assertEquals(0, pickup.received(null, false));
            first.putStack(input(3 + batch * 2, 3));
            pickup.recordShift();
            action.observePickup(null);
            assertEquals(2 * batch, action.confirmedOutput());
        }
        assertTrue(slots.craftGridSlots.stream().noneMatch(Slot::getHasStack));
    }

    @Test void confirmedInventoryShiftSurvivesPauseResupplyAndDepositWithoutReplayingCompletedBatches() {
        CraftStationAction action = stage(null, 5, 3);
        CraftResultPickup pickup = begin(action);
        assertFalse(pickup.direct);
        assertEquals(3, pickup.limit);
        fill(0);
        first.putStack(input(6, 3));
        pickup.recordShift();
        first.putStack(input(2, 3)); // first slot sync is incomplete
        action.observePickup(null);
        assertNull(action.resumeAfterPause());
        first.putStack(input(6, 3));
        action.observePickup(null);
        CraftStationAction resumed = action.resumeAfterPause().resumeAfterToolFetch().resumeAfterDeposit();
        assertTrue(resumed.diagnosticDetail().contains("batches=3/5"));
        assertEquals(6, resumed.confirmedOutput());
        fill(3); // Shift would overproduce after resuming.
        CraftResultPickup next = begin(resumed);
        assertTrue(next.direct);
        assertEquals(1, next.limit);
        assertThrows(ClickReceipts.Hold.class, () -> begin(resumed));
    }

    @Test void unchangedPreviewAndExternalGainCannotAuthorizeReplayOrProgress() {
        CraftStationAction action = stage(table, 3, 3);
        CraftResultPickup pickup = begin(action);
        pickup.recordShift();
        first.putStack(input(6, 3));
        for (int tick = 0; tick < 19; tick++) action.observePickup(null);
        assertThrows(ClickReceipts.Hold.class, () -> action.observePickup(null));
        assertNull(action.resumeAfterPause());
        assertTrue(action.diagnosticDetail().contains("batches=0/3"));
        assertThrows(ClickReceipts.Hold.class, () -> begin(action));
    }

    @Test void everyIngredientAndPredictedDestinationMustAgreeEvenIfTheTotalsLookRight() {
        CraftStationAction action = stage(table, 4, 4);
        CraftResultPickup pickup = begin(action);
        first.putStack(input(4, 3));
        pickup.recordShift();
        assertEquals(0, pickup.received(null, false)); // zero consumption
        slots.craftGridSlots.get(0).putStack(null);
        assertEquals(0, pickup.received(null, false)); // the total decreased by four in the wrong slot
        fill(2);
        assertEquals(2, pickup.received(null, false));
        first.putStack(null);
        second.putStack(input(4, 3));
        assertEquals(0, pickup.received(null, false));
    }

    @Test void overproducedPartialOrWrongVariantCannotBeCredited() {
        CraftStationAction action = stage(table, 3, 3);
        CraftResultPickup pickup = begin(action);
        fill(0);
        first.putStack(input(8, 3));
        pickup.recordShift();
        assertEquals(0, pickup.received(null, false));
        first.putStack(input(5, 3));
        assertEquals(0, pickup.received(null, false));
        ItemStack other = output.copy();
        other.setTagCompound(new NBTTagCompound());
        other.getTagCompound().setInteger("variant", 2);
        first.putStack(other);
        assertEquals(0, pickup.received(null, false));
    }

    @Test void aeRefillRequiresARealCursorResultAndConfirmedPlacement() {
        WorldStation terminal = WorldStation.aeTerminal(table.pos, "ME", true).craftingView();
        CraftStationAction action = stage(terminal, 4, 4);
        CraftResultPickup pickup = begin(action);
        assertTrue(pickup.direct);
        assertEquals(1, pickup.limit);
        first.putStack(output.copy());
        assertEquals(0, pickup.received(null, false));
        first.putStack(null);
        assertThrows(ClickReceipts.Hold.class, () -> pickup.nextDestination(input(3, 3)));
        assertSame(first, pickup.nextDestination(output.copy()));
        assertEquals(0, pickup.received(null, false));
        first.putStack(output.copy());
        assertEquals(1, pickup.received(null, false)); // ME has already replenished the matrix
        for (int tick = 0; tick < 6; tick++) action.observePickup(null);
        assertTrue(action.resumeAfterPause().diagnosticDetail().contains("batches=1/4"));
    }

    @Test void splitPickupRechecksEachDestinationAndDoesNotTakeNeighbouringChestStock() {
        CraftStationAction action = stage(table, 5, 5);
        Slot chest = new Slot(inventory, 11, 0, 0);
        chest.putStack(input(10, 3));
        slots.storageSlots.add(chest);
        first.putStack(input(63, 3));
        second.putStack(input(63, 3));
        CraftResultPickup pickup = begin(action);
        assertTrue(pickup.direct);
        fill(4);
        assertSame(first, pickup.nextDestination(output.copy()));
        first.putStack(input(64, 3));
        second.putStack(input(64, 2));
        assertThrows(ClickReceipts.Hold.class, () -> pickup.nextDestination(input(1, 3)));
        assertEquals(10, chest.getStack().stackSize);
        assertEquals(0, pickup.received(null, false));
    }

    @Test void wrongQuantityOrPatternCannotUseAnUnrelatedPreview() {
        CraftStationAction action = stage(table, 2, 2);
        var grid = CraftGridBatch.inspect(slots.craftGridSlots, pattern, true);
        assertThrows(ClickReceipts.Hold.class, () -> action.beginPickup(slots, grid, input(1, 3)));
        slots.craftGridSlots.get(0).putStack(input(2, 2));
        slots.craftGridSlots.get(1).putStack(input(2, 1));
        assertNull(CraftGridBatch.inspect(slots.craftGridSlots, pattern, true));
        assertNotNull(CraftGridBatch.inspect(slots.craftGridSlots, pattern, false));
        slots.craftGridSlots.get(4).putStack(input(1, 1));
        assertNull(CraftGridBatch.inspect(slots.craftGridSlots, pattern, false));
    }

    @Test void toolActuallyInTheGridLimitsShiftAndItsReturnNeedsRoom() {
        stage(table, 8, 8);
        ItemStack hammer = input(1, 4);
        hammer.setTagCompound(new NBTTagCompound());
        NBTTagCompound stats = new NBTTagCompound();
        stats.setLong("MaxDamage", 10000);
        stats.setLong("Damage", 9900);
        hammer.getTagCompound().setTag("GT.ToolStats", stats);
        pattern[2] = IngredientSpec.tool(List.of(ItemKeyAdapter.fromStack(hammer)), "hammer");
        slots.craftGridSlots.get(2).putStack(hammer);
        var grid = CraftGridBatch.inspect(slots.craftGridSlots, pattern, true);
        assertEquals(1, grid.toolUses());
        assertEquals(1, grid.pickupLimit(slots.craftGridSlots, slots.playerSlots, output, 8, false));
        assertEquals(0, grid.pickupLimit(slots.craftGridSlots, List.of(first), output, 8, false));
        stats.setLong("Damage", 9999);
        assertEquals(0, CraftGridBatch.inspect(slots.craftGridSlots, pattern, true).toolUses());
    }

    @Test void healthyReusableToolMayMoveBackToBagButCannotDisappear() {
        var action = stage(table, 3, 3);
        ItemStack tool = input(1, 5);
        pattern[2] = IngredientSpec.tool(List.of(ItemKeyAdapter.fromStack(tool)), "tool");
        slots.craftGridSlots.get(2).putStack(tool);
        var pickup = begin(action);
        fill(0);
        first.putStack(input(6, 3));
        pickup.recordShift();
        slots.craftGridSlots.get(2).putStack(null);
        assertEquals(0, pickup.received(null, false));
        second.putStack(tool);
        assertEquals(3, pickup.received(null, false));
    }

    @Test void clearingUsesMainBackpackAndNeedsBothGridRemovalAndAnActualDeposit() {
        Slot hotbar = new Slot(inventory, 0, 0, 0);
        hotbar.putStack(input(32, 3));
        Slot source = new Slot(inventory, 1, 0, 0);
        source.putStack(output.copy());
        var reclaim = CraftResultPickup.reclaim(List.of(hotbar, first), source);
        assertSame(first, reclaim.nextDestination(output.copy()));
        first.putStack(output.copy());
        assertEquals(0, reclaim.received(null, true));
        source.putStack(null);
        assertEquals(1, reclaim.received(null, true));
        assertEquals(32, hotbar.getStack().stackSize);
    }

    @Test void surplusInOneGridSlotCannotRunPastTheLastOrderedBatch() {
        var action = stage(table, 1, 1);
        slots.craftGridSlots.get(0).putStack(input(9, 1));
        assertTrue(begin(action).direct);
    }

    @Test void emptyOrInsufficientDestinationCapacityCannotBeRoundedUp() {
        CraftStationAction action = stage(table, 5, 5);
        first.putStack(input(63, 3));
        second.putStack(input(64, 2));
        assertNull(begin(action));
        assertTrue(action.needsStorageSpace());
        assertEquals(0, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(0, 5, 5, true));
        assertEquals(0, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(5, 0, 5, true));
    }
}
