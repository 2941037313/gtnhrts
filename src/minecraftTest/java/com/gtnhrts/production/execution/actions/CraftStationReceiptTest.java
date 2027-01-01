package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.recipe.GtCraftToolsTest;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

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

    @Test void onlyOrdinaryBackupGridsMustAlreadyBeEmpty() {
        var ae = WorldStation.aeTerminal(WorldStation.AE2_WIRELESS_POS, "ME", true).craftingView();
        var action = stage(ae, 1, 1);
        assertFalse(action.occupiedBackup(slots.craftGridSlots));
        assertFalse(action.canTryAnotherGrid());
        assertTrue(action.mayTryGrid(table));
        var step = new ProductionPlan.PlannedStage(0, new RecipeStep("table", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, 0, 1, List.of(left, right), List.of(left, right), true,
                ItemKeyAdapter.fromStack(output), 2, List.of()), table, 1, 2, Map.of(), List.of());
        var retry = action.retryAt(step);
        assertTrue(retry.occupiedBackup(slots.craftGridSlots));
        assertFalse(retry.mayTryGrid(table));
        assertTrue(retry.mayTryGrid(com.gtnhrts.world.PortableGrid.HALO.station(5, "halo")));
        assertTrue(retry.mayTryGrid(com.gtnhrts.world.PortableGrid.WORN.station(0, "bag")));
        assertTrue(slots.craftGridSlots.get(0).getHasStack());
        fill(0);
        assertFalse(retry.occupiedBackup(slots.craftGridSlots));
    }

    private CraftResultPickup begin(CraftStationAction action) {
        return action.beginPickup(slots, CraftGridBatch.inspect(slots.craftGridSlots, pattern, true), output);
    }

    @Test void afterWindowLossOnlySynchronizedGridAndActualBagGainCanSettleTheShift() {
        var action = stage(table, 1, 1);
        var move = begin(action);
        assertFalse(move.direct);
        fill(0);
        first.putStack(output.copy());
        move.recordShift();
        var fresh = new InventoryBasic("reopened", false, 9);
        var cells = java.util.stream.IntStream.range(0, 9).mapToObj(i -> new Slot(fresh, i, 0, 0)).toList();
        assertTrue(move.rebindShift(cells, new java.util.IdentityHashMap<>()));
        assertEquals(1, move.received(null, false));
        assertFalse(move.shiftRolledBack());
        first.putStack(null);
        move.rebindShift(cells, new java.util.IdentityHashMap<>());
        assertEquals(0, move.received(null, false));
        assertFalse(move.shiftRolledBack());
        cells.get(0).putStack(input(1, 1));
        cells.get(1).putStack(input(1, 2));
        assertTrue(move.shiftRolledBack());
    }

    @Test void newlyCraftedEquipmentCanInitializeItsOwnTagWhenPickedUp() {
        stage(null, 1, 1);
        var preview = new ItemStack(new Item() {{ setMaxStackSize(1); }});
        var made = preview.copy();
        made.setTagCompound(new NBTTagCompound());
        made.getTagCompound().setInteger("energy", 0);
        var batch = CraftGridBatch.inspect(slots.craftGridSlots, pattern, true);
        var move = new CraftResultPickup(List.of(first, second), preview, slots.craftGridSlots, batch, 1, true, false);
        assertSame(first, move.nextDestination(made));
        first.putStack(made.copy());
        assertEquals(0, move.received(null, false));
        fill(0);
        assertEquals(1, move.received(null, false));
        assertFalse(preview.hasTagCompound());
    }

    @Test void equipmentInitializedOnHotbarTickCountsOnlyAtTheExpectedDestinationAfterConsumption() {
        stage(null, 1, 1);
        var result = new ItemStack(new Item() {{ setMaxStackSize(1); }});
        var batch = CraftGridBatch.inspect(slots.craftGridSlots, pattern, true);
        var move = new CraftResultPickup(List.of(first, second), result, slots.craftGridSlots, batch, 1, true, false);
        assertSame(first, move.nextDestination(result));
        var equipment = result.copy();
        equipment.setTagCompound(new NBTTagCompound());
        equipment.getTagCompound().setInteger("energy", 0);
        first.putStack(equipment);
        assertEquals(0, move.received(null, false));
        fill(0);
        assertEquals(1, move.received(null, false));
        first.putStack(null);
        second.putStack(equipment);
        assertEquals(0, move.received(null, false));
    }

    @Test void onlyUnreceivedPartOfAResultIsOnTheCursorAndInputsMustHaveBeenConsumed() {
        stage(null, 1, 1);
        first.putStack(input(63, 3));
        var batch = CraftGridBatch.inspect(slots.craftGridSlots, pattern, true);
        var move = new CraftResultPickup(List.of(first, second), output, slots.craftGridSlots, batch, 1, true, false);
        assertSame(first, move.nextDestination(output));
        first.putStack(input(64, 3));
        assertEquals(0, move.heldResult(input(1, 2)));
        assertEquals(0, move.heldResult(output));
        int expected = move.heldResult(input(1, 3));
        assertEquals(2, expected);
        second.putStack(input(1, 3));
        move.returnedResult(expected);
        assertEquals(0, move.received(null, false));
        fill(0);
        assertEquals(1, move.received(null, false));
        assertNull(move.nextDestination(null));
    }

    @Test void correctedCursorAndBagAreReconciledBeforePlacingTheLastItem() {
        stage(null, 1, 1);
        first.putStack(input(63, 3));
        var batch = CraftGridBatch.inspect(slots.craftGridSlots, pattern, true);
        var move = new CraftResultPickup(List.of(first, second), output, slots.craftGridSlots, batch, 1, true, false);
        assertNull(move.nextDestination(input(1, 3)));
        first.putStack(input(64, 3));
        assertSame(second, move.nextDestination(input(1, 3)));
        second.putStack(input(1, 3));
        assertTrue(move.returnedBalance(2));
        assertEquals(0, move.received(null, false));
        fill(0);
        assertEquals(1, move.received(null, false));
    }

    @Test void aChangedResultAfterReturnCannotAuthorizeAnotherCraft() {
        var action = stage(table, 4, 4);
        var move = begin(action);
        assertFalse(move.direct);
        move.recordShift();
        first.putStack(input(3, 3));
        int expected = move.heldResult(input(1, 3));
        assertEquals(4, expected);
        second.putStack(input(3, 3));
        assertThrows(ClickReceipts.Hold.class, () -> move.returnedResult(expected));
    }

    @Test void eachReturnedBucketMustArriveEvenIfOneIsAlreadyInTheBag() {
        var empty = new Item();
        var water = new Item() {{ setMaxStackSize(1); setContainerItem(empty); }};
        var bucket = IngredientSpec.consumed(ItemKeyAdapter.fromStack(new ItemStack(water)), 1);
        var grid = List.of(new Slot(inventory, 0, 0, 0), new Slot(inventory, 1, 0, 0));
        for (Slot slot : grid) slot.putStack(new ItemStack(water));
        second.putStack(new ItemStack(empty));
        var batch = CraftGridBatch.inspect(grid, new IngredientSpec[]{bucket, bucket}, true);
        assertNotNull(batch);
        var pickup = new CraftResultPickup(List.of(first, second), output, grid, batch, 1, false, false);
        for (Slot slot : grid) slot.decrStackSize(1);
        first.putStack(output.copy());
        pickup.recordShift();
        assertEquals(0, pickup.received(null, false));
        grid.get(0).putStack(new ItemStack(empty));
        assertEquals(0, pickup.received(null, false));
        second.putStack(new ItemStack(empty, 2));
        assertEquals(1, pickup.received(null, false));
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
        assertEquals(4, pickup.limit);
        first.putStack(output.copy());
        assertEquals(0, pickup.received(null, false));
        first.putStack(null);
        assertThrows(ClickReceipts.Hold.class, () -> pickup.nextDestination(input(3, 3)));
        assertNull(pickup.nextDestination(output.copy()), "Wait for the remaining ME hand updates");
        ItemStack batch = output.copy();
        batch.stackSize *= pickup.limit;
        assertSame(first, pickup.nextDestination(batch));
        assertEquals(0, pickup.received(null, false));
        first.putStack(batch);
        assertEquals(4, pickup.received(null, false)); // ME has already replenished the matrix
        action.observePickup(null);
        assertTrue(action.resumeAfterPause().diagnosticDetail().contains("batches=4/4"));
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

    public static class HammerItem extends Item {
        public HammerItem() { setMaxStackSize(1); }
        public HammerItem getToolStats(ItemStack stack) { return this; }
        public int getToolDamagePerContainerCraft() { return 400; }
    }

    private static ItemStack worn(Item item, int uses) {
        var stack = new ItemStack(item, 1, 12);
        var stats = new NBTTagCompound();
        stats.setLong("MaxDamage", 64000);
        stats.setLong("Damage", 64000L - 400L * uses);
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setTag("GT.ToolStats", stats);
        return stack;
    }

    @Test void eachGtPickupReadsRealWearAndLastUseCanBreak() {
        var action = stage(table, 64, 32);
        var hammer = new HammerItem();
        var cell = slots.craftGridSlots.get(2);
        pattern[2] = IngredientSpec.tool(List.of(ItemKeyAdapter.fromStack(worn(hammer, 32))), "hammer");
        for (int remaining = 32; remaining >= 1; remaining--) {
            cell.putStack(worn(hammer, remaining));
            var grid = CraftGridBatch.inspect(slots.craftGridSlots, pattern, true);
            assertEquals(remaining, grid.toolUses());
            var pickup = begin(action);
            assertTrue(pickup.direct);
            assertEquals(1, pickup.limit);
            assertSame(first, pickup.nextDestination(output.copy()));
            first.putStack(input((33 - remaining) * 2, 3));
            fill(remaining - 1);
            cell.putStack(null);
            if (remaining > 1) {
                assertEquals(0, pickup.received(null, false));
                cell.putStack(worn(hammer, remaining - 1));
            }
            assertEquals(1, pickup.received(null, false));
            for (int tick = 0; tick < 6; tick++) action.observePickup(null);
        }
        assertEquals(64, action.confirmedOutput());
        fill(32);
        cell.putStack(worn(hammer, 0));
        assertThrows(ClickReceipts.Hold.class, () -> begin(action));
    }

    @Test void useWarehouseToolThenAttachedChestBeforeThePlayersToolAndReturnToOrigin() {
        var action = stage(table, 1, 0);
        action.withPersonalTools(slot -> slot == first);
        var hammer = new HammerItem();
        first.putStack(worn(hammer, 1));
        var spec = IngredientSpec.tool(List.of(ItemKeyAdapter.fromStack(first.getStack())), "hammer");
        assertSame(first, action.findPlayerSlotForSpec(slots, spec));
        var chest = new Slot(inventory, 11, 0, 0);
        chest.putStack(worn(hammer, 3));
        slots.storageSlots.add(chest);
        assertSame(chest, action.findPlayerSlotForSpec(slots, spec));
        second.putStack(worn(hammer, 100));
        assertSame(second, action.findPlayerSlotForSpec(slots, spec));
        var used = worn(hammer, 99);
        second.putStack(null);
        assertEquals(List.of(second), CraftStationAction.returnSlots(slots, second, used));
        first.putStack(null);
        assertEquals(List.of(first), CraftStationAction.returnSlots(slots, first, used));
        first.putStack(output);
        assertEquals(slots.playerSlots, CraftStationAction.returnSlots(slots, first, used));
        chest.putStack(null);
        assertEquals(List.of(chest), CraftStationAction.returnSlots(slots, chest, used));
        chest.putStack(output);
        slots.storageSlots.add(new Slot(new InventoryBasic("other", false, 1), 0, 0, 0));
        assertEquals(slots.playerSlots, CraftStationAction.returnSlots(slots, chest, used));
        var spare = new Slot(inventory, 12, 0, 0);
        slots.storageSlots.add(spare);
        assertEquals(List.of(spare), CraftStationAction.returnSlots(slots, chest, used));
    }

    @Test void toolWearDescriptionUsesRealWearInsteadOfGregTechMetadata() {
        var tool = worn(new HammerItem(), 54);
        assertEquals(64000L - 400L * 54, CraftResultPickup.damage(tool));
        var ordinary = new ItemStack(new Item() {{ setMaxDamage(100); }}, 1, 54);
        assertEquals(54, CraftResultPickup.damage(ordinary));
        var tags = new net.minecraft.nbt.NBTTagCompound();
        var stats = new net.minecraft.nbt.NBTTagCompound();
        stats.setLong("Damage", 3030099999L);
        tags.setTag("GT.ToolStats", stats);
        tool.setTagCompound(tags);
        assertEquals(3030099999L, CraftResultPickup.damage(tool));
    }

    @Test void storageReturnUsesInventoryIndexAndLeavesOccupiedOrRejectedSlotsAlone() {
        var hammer = worn(new HammerItem(), 54);
        var spare = new Slot(inventory, 8, 0, 0);
        var origin = new Slot(inventory, 11, 0, 0);
        spare.slotNumber = 11;
        origin.slotNumber = 3;
        var dest = List.of(spare, origin);
        assertSame(origin, PutItemAction.pickBestDestSlot(dest, hammer, null, java.util.Set.of(), 11));
        assertSame(spare, PutItemAction.pickBestDestSlot(dest, hammer, null, java.util.Set.of(3), 11));
        assertSame(spare, PutItemAction.pickBestDestSlot(dest, hammer, null, java.util.Set.of(), -1));
        origin.putStack(output);
        assertSame(spare, PutItemAction.pickBestDestSlot(dest, hammer, null, java.util.Set.of(), 11));
        spare.putStack(output);
        assertNull(PutItemAction.pickBestDestSlot(dest, hammer, null, java.util.Set.of(), 11));
    }

    @Test void finishWornToolBeforeFreshOneAndRejectInsufficientCharge() {
        var hammer = new HammerItem();
        first.putStack(worn(hammer, 100));
        second.putStack(worn(hammer, 1));
        var spec = IngredientSpec.tool(List.of(ItemKeyAdapter.fromStack(first.getStack())), "hammer");
        var candidates = List.of(first, second);
        assertSame(second, CraftStationAction.findBestToolSlotInList(candidates, spec));
        var tag = second.getStack().getTagCompound();
        tag.getCompoundTag("GT.ToolStats").setBoolean("Electric", true);
        tag.setLong("GT.ItemCharge", 399L);
        assertSame(first, CraftStationAction.findBestToolSlotInList(candidates, spec));
        tag.setLong("GT.ItemCharge", 400L);
        assertEquals(1, CraftGridBatch.toolUses(second.getStack()));
    }

    @Test void inventoryAggregatesOnlyUsableToolsAndOutputMustHaveTheChosenMaterial() {
        var hammer = new HammerItem();
        var stock = new java.util.LinkedHashMap<ItemKey, Integer>();
        // 无头环境没有 Forge 的流体注册表。锤子不携带流体，物品键和库存合并仍走正式代码。
        try (var adapter = Mockito.mockStatic(ItemKeyAdapter.class, Mockito.CALLS_REAL_METHODS)) {
            adapter.when(() -> ItemKeyAdapter.canSupplyMachineFluid(Mockito.any())).thenReturn(false);
            for (int uses : List.of(31, 1, 0)) StationRegistry.addStackAndContainedFluid(stock, worn(hammer, uses), 1);
        }
        assertEquals(1, stock.size());
        var key = stock.keySet().iterator().next();
        assertEquals(2, stock.get(key));
        assertEquals(32, key.remainingCraftUses);
        var result = worn(hammer, 160);
        var stats = result.getTagCompound().getCompoundTag("GT.ToolStats");
        stats.setString("PrimaryMaterial", "Bronze");
        var selected = GtCraftToolsTest.BRONZE_TOOL;
        assertTrue(selected.matchesToolMaterial(result));
        stats.setString("PrimaryMaterial", "Iron");
        assertFalse(selected.matchesToolMaterial(result));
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

    @Test void syncedToolOnCursorReturnsToItsOriginalSlotWithoutRepeatingTheCraft() {
        var hammer = new HammerItem();
        var source = new Slot(inventory, 1, 0, 0);
        source.putStack(worn(hammer, 32));
        var pickup = CraftResultPickup.reclaim(List.of(first), source);
        var actual = worn(hammer, 31);
        assertFalse(pickup.resumeReclaim(actual)); // still on the grid
        source.putStack(null);
        var other = actual.copy();
        other.setStackDisplayName("other");
        assertFalse(pickup.resumeReclaim(other));
        assertTrue(pickup.resumeReclaim(actual));
        assertSame(first, pickup.nextDestination(actual));
        first.putStack(actual.copy());
        assertEquals(1, pickup.received(null, true));
        assertNull(pickup.nextDestination(actual));
        assertFalse(pickup.resumeReclaim(actual));
    }

    @Test void acceptedPersonalToolEchoNeedsTheExactToolInItsDestination() {
        var tool = worn(new HammerItem(), 32);
        Slot source = new Slot(inventory, 1, 0, 0);
        source.putStack(tool.copy());
        var pickup = CraftResultPickup.reclaim(List.of(first), source);
        assertSame(first, pickup.nextDestination(tool.copy()));
        assertNull(pickup.returnedToolEcho(null));
        first.putStack(tool.copy());
        assertNull(pickup.returnedToolEcho(tool));
        assertSame(source, pickup.returnedToolEcho(null));
        source.putStack(output.copy());
        assertNull(pickup.returnedToolEcho(null));
    }

    @Test void cleanupAndClosingShareTheSameToolReceiptUntilTheDestinationChanges() throws Exception {
        var action = stage(table, 1, 0);
        var returns = new CraftStationAction.ToolReturns();
        action.useToolReturns(returns);
        var tool = worn(new HammerItem(), 32);
        var source = slots.craftGridSlots.get(0);
        source.putStack(tool.copy());
        var pickup = CraftResultPickup.reclaim(List.of(first), source);
        assertSame(first, pickup.nextDestination(tool.copy()));
        first.putStack(tool.copy());
        var ack = org.mockito.Mockito.mock(ClickReceipts.Confirmation.class);
        org.mockito.Mockito.when(ack.accepted()).thenReturn(true);
        for (var part : Map.of("phase", "CLEANUP_GRID", "pickup", pickup, "toolTaken", ack, "toolPlaced", ack).entrySet()) {
            var field = CraftStationAction.class.getDeclaredField(part.getKey());
            field.setAccessible(true);
            field.set(action, field.getType().isEnum() ? java.util.Arrays.stream(field.getType().getEnumConstants())
                    .filter(v -> v.toString().equals(part.getValue())).findFirst().orElseThrow() : part.getValue());
        }
        assertTrue(action.needsCleanup(source));
        for (int i = 0; i < 6; i++) action.observePickup(null);
        assertFalse(action.needsCleanup(source));
        assertFalse(action.needsCleanup(source));
        var next = new CraftStationReceiptTest().stage(table, 1, 0);
        next.useToolReturns(returns);
        assertTrue(next.awaitingReturn(source));
        assertFalse(new CraftStationReceiptTest().stage(table, 1, 0).awaitingReturn(source));
        first.putStack(null);
        assertFalse(next.awaitingReturn(source));
        assertTrue(action.needsCleanup(source));
    }

    @Test void refilledCellsAreReclaimedTogetherOnlyAfterBothSidesMatch() {
        stage(table, 1, 1);
        var a = slots.craftGridSlots.get(0);
        var b = slots.craftGridSlots.get(1);
        assertNull(CraftResultPickup.group(slots.playerSlots, slots.craftGridSlots, a));
        b.putStack(input(2, 1));
        var group = CraftResultPickup.group(slots.playerSlots, slots.craftGridSlots, a);
        assertNotNull(group);
        assertEquals(List.of(a, b), group.sources());
        assertSame(first, group.destination());
        first.putStack(input(3, 1));
        a.putStack(null);
        assertEquals(0, group.receipt().received(null, true));
        b.putStack(null);
        first.putStack(input(2, 1));
        assertEquals(0, group.receipt().received(null, true));
        first.putStack(input(3, 1));
        assertEquals(1, group.receipt().received(null, true));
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
