package com.gtnhrts.production.execution;

import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeStep.ItemAmount;
import com.gtnhrts.production.scheduling.SchedulingSnapshot.BagSpace;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TripCapacityTest {
    @Test void refillUsesOnlyTheRemainingPartOfOneRecipe() {
        var powder = ItemKey.of("test:powder");
        var oxygen = ItemKey.fluid("oxygen");
        var recipe = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, "gt.recipe.mixer", 1, -1, 20,
                List.of(IngredientSpec.consumed(powder, 10), IngredientSpec.consumed(oxygen, 1000)),
                null, false, ItemKey.of("test:product"), 1, List.of());
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, null, 10, 10,
                Map.of(powder, 100, oxygen, 10000), List.of()), 0);
        run.remainingItemsToLoad.put(powder, 73);
        run.remainingFluidsToLoad.put(oxygen, 5000);
        var gaps = TripCapacity.refillGaps(run, Map.of(powder, 73, oxygen, 5000));
        assertEquals(Map.of(powder, 3, oxygen, 1000), gaps);
        var capacity = new TripCapacity(key -> new BagSpace(64, 0));
        assertEquals(2, capacity.directLoadSlots(run.stage, gaps,
                Map.of(oxygen, TripCapacity.LoadSpace.of(1000, 1000, 1, 0, 0, true))));
    }

    @Test void combiningLogsUsesActualBackpackSlotsAndLeavesNoCursorItem() {
        var mc = mock(Minecraft.class);
        var player = mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        var bag = player.inventory = new net.minecraft.entity.player.InventoryPlayer(player);
        var log = new Item();
        for (int i = 0; i < 36; i++) bag.mainInventory[i] = new ItemStack(log, 64, 0);
        bag.mainInventory[17].stackSize = 24;
        bag.mainInventory[25].stackSize = 14;
        var open = new net.minecraft.inventory.Container() {
            { for (int i = 35; i >= 0; i--) addSlotToContainer(new net.minecraft.inventory.Slot(bag, i, 0, 0)); }
            @Override public boolean canInteractWith(net.minecraft.entity.player.EntityPlayer p) { return true; }
        };
        player.openContainer = player.inventoryContainer = open;
        mc.playerController = mock(net.minecraft.client.multiplayer.PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(0), anyInt(), eq(0), eq(0), same(player)))
                .thenAnswer(call -> open.slotClick(call.getArgument(1), 0, 0, player));
        assertTrue(ProductionJob.mergeForSpace(mc, java.util.Set.of()));
        assertEquals(38, bag.mainInventory[17].stackSize);
        assertNull(bag.mainInventory[25]);
        assertNull(bag.getItemStack());
        assertEquals(1, ProductionInventory.freeSlots(mc));
    }

    @Test void fullBagCanCombineSplitLogsWithoutMovingHotbarOtherWoodOrReservedStacks() {
        var bag = new ItemStack[36];
        var log = new Item();
        java.util.Arrays.setAll(bag, i -> new ItemStack(log, 64, 0));
        bag[0].stackSize = 1;
        bag[17].stackSize = 24;
        bag[19] = new ItemStack(log, 9, 1);
        bag[25].stackSize = 14;
        assertEquals(new ProductionJob.StackMerge(25, 17), ProductionJob.mergeForSpace(bag, java.util.Set.of()));
        assertNull(ProductionJob.mergeForSpace(bag, java.util.Set.of(25)));
        bag[25].setTagCompound(new net.minecraft.nbt.NBTTagCompound());
        assertNull(ProductionJob.mergeForSpace(bag, java.util.Set.of()));
        bag[25].setTagCompound(null);
        bag[25].stackSize = 41;
        assertNull(ProductionJob.mergeForSpace(bag, java.util.Set.of()));
    }

    @Test void bronzePlatesFitWithOneFreeSlotAndRoomOnExistingStack() {
        var ingot = ItemKey.of("test:bronzeIngot");
        var plate = ItemKey.of("test:bronzePlate");
        var recipe = new RecipeStep("plates", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(ingot, 2)), List.of(), false, plate, 1, List.of());
        var stage = new PlannedStage(0, recipe, null, 32, 32, Map.of(ingot, 64), List.of());
        var capacity = new TripCapacity(key -> new BagSpace(64, key.equals(plate) ? 38 : 0));
        assertEquals(1, capacity.craftSlots(stage, Map.of(ingot, 64)));
    }

    @Test void philosophersStoneCanUseThreeFreeSlotsAndReturnIntoAnEmptiedIngredientSlot() {
        var ingredients = Map.of(ItemKey.of("minecraft:diamond"), 1,
                ItemKey.of("minecraft:redstone"), 4, ItemKey.of("minecraft:glowstone_dust"), 4);
        var stone = ItemKey.of("ProjectE:item.pe_philosophers_stone");
        var recipe = new RecipeStep("stone", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                ingredients.entrySet().stream().map(e -> IngredientSpec.consumed(e.getKey(), e.getValue())).toList(),
                List.of(), false, stone, 1, List.of());
        var stage = new PlannedStage(0, recipe, null, 1, 1, ingredients, List.of());
        var capacity = new TripCapacity(key -> new BagSpace(key.equals(stone) ? 1 : 64, 0));
        assertEquals(3, capacity.craftSlots(stage, ingredients));
        assertEquals(-1, capacity.craftSlots(stage, Map.of(ItemKey.of("test:tool"), 1)));
        assertEquals(1, capacity.craftSlots(stage, Map.of(ItemKey.of("minecraft:redstone"), 4)));
        assertEquals(2, capacity.craftSlots(stage, Map.of(ItemKey.of("minecraft:redstone"), 2)));
    }

    @Test void compassUsesTwoStacksAndOneGlueCellWithoutTwoPhantomSlots() {
        var log = TripCapacity.LoadSpace.of(4, 1, 64, 0, 0, false);
        var sapling = TripCapacity.LoadSpace.of(4, 1, 64, 0, 0, false);
        var glue = TripCapacity.LoadSpace.of(144, 1000, 64, 0, 0, true);
        assertEquals(3, log.slots() + sapling.slots() + glue.slots());
        assertFalse(glue.split());
        assertEquals(0, TripCapacity.LoadSpace.of(4, 1, 64, 4, 0, false).slots());
        assertEquals(0, TripCapacity.LoadSpace.of(144, 1000, 1, 0, 144, true).slots());
        assertEquals(1, TripCapacity.LoadSpace.of(17000, 1000, 1, 0, 16000, true).slots());
        assertTrue(TripCapacity.LoadSpace.of(2000, 1000, 64, 0, 0, true).split());
        assertEquals(3, TripCapacity.LoadSpace.of(3, 1, 1, 0, 0, false).slots());
        assertEquals(2, TripCapacity.LoadSpace.of(65, 1, 64, 0, 0, false).slots());
    }

    @Test void mixerCanFetchRedstoneAndWaterWithThreeSlotsAndStillReturnAnEmptyCell() {
        int redstone = TripCapacity.firstBatchTopUp(0, 4, 3 - 1, 64, 0, 0, 1, false);
        assertEquals(1, redstone);
        assertEquals(1000, TripCapacity.firstFluidTopUp(2000, 2, 1000, 1, 0, 500));
        assertEquals(1000, TripCapacity.firstFluidTopUp(2000, 1, 1000, 1, 0, 500));
        assertEquals(0, TripCapacity.firstFluidTopUp(2000, 0, 1000, 1, 0, 500));
        assertEquals(304, TripCapacity.firstFluidTopUp(304, 1, 1000, 64, 128, 144));
        assertEquals(1000, TripCapacity.firstFluidTopUp(3000, 1, 1000, 64, 0, 3000));
        assertEquals(1, TripCapacity.emptyCarriers(37, 1, 0));
        assertEquals(4, TripCapacity.emptyCarriers(37, 1, 4));
        assertEquals(0, TripCapacity.emptyCarriers(37, 0, 4));
        assertEquals(37, TripCapacity.emptyCarriers(37, 2, 0));
        assertEquals(0, TripCapacity.firstFluidTopUp(2000, 2, 1000, 1, 500, 500));
    }

    @Test void titaniumOrderReusesTheLastOreWithoutIncreasingTheFeedQuota() {
        // #369，首批已投 1，剩余三段分别要 127、80、64。
        int bag = 0, fetched = 0;
        for (int need : new int[]{127, 80, 64}) {
            int take = TripCapacity.roundTrip(need - bag, 400 - fetched, 64, bag == 0 ? 0 : 64 - bag,
                    need == 127 ? 80 : need == 80 ? 64 : 0);
            if (need == 127) assertEquals(128, take);
            if (need == 80) assertEquals(79, take);
            bag += take - need;
            fetched += take;
        }
        assertEquals(271, fetched);
        assertEquals(0, bag);
        assertEquals(127, TripCapacity.roundTrip(127, 256, 64, 0, 0));
        assertEquals(127, TripCapacity.roundTrip(127, 127, 64, 0, 80));
        assertEquals(127, TripCapacity.roundTrip(127, 256, 64, 63, 80));
        assertEquals(5, TripCapacity.roundTrip(5, 256, 64, 0, 80));
    }

    @Test void onlyDrawerTripsForARepeatedRecipeCarryTheLastOreForward() {
        var first = crush(128);
        var next = new PlannedStage(1, first.recipe, first.station, 80, 320, Map.of(ROCK, 80), List.of());
        var job = new ProductionJob(ProductionPlan.ok(SALT, 832, List.of(first, next), Map.of(), Map.of(), null));
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var pos = new BlockPos3(40, 66, 27);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        var stock = Map.of(ROCK, 271);
        var need = Map.of(ROCK, 127);
        var take = new LinkedHashMap<>(need);
        try (var drawers = mockStatic(StorageDrawerBridge.class); var items = mockStatic(ItemKeyAdapter.class)) {
            items.when(() -> ItemKeyAdapter.toStack(ROCK)).thenReturn(new ItemStack(new Item(), 1, 0));
            job.completeDrawerStacks(mc, pos, first, stock, need, take);
            assertEquals(need, take);
            drawers.when(() -> StorageDrawerBridge.isDrawerGroup(tile)).thenReturn(true);
            job.completeDrawerStacks(mc, pos, first, stock, need, take);
            assertEquals(128, take.get(ROCK));
            assertEquals(127, need.get(ROCK));
            take.put(ROCK, 63);
            job.completeDrawerStacks(mc, pos, first, stock, need, take);
            assertEquals(63, take.get(ROCK), "保留背包容量限制");
            job.completeDrawerStacks(mc, pos, next, stock, Map.of(ROCK, 63), take);
            assertEquals(63, take.get(ROCK), "末批没有额外需求");
        }
    }

    @Test void chromiteBalanceFor640TitaniumIncludesBothByproducts() {
        var ore = ItemKey.of("test:chromite_ore");
        var mg = ItemKey.of("test:magnesium");
        var dust = ItemKey.of("test:chromite");
        var iron = ItemKey.of("test:iron");
        var recipe = new RecipeStep("chromite", RecipeStep.Kind.GT_MACHINE, "recipe.gtneverreset.ore_processing",
                2, -1, 10, List.of(IngredientSpec.consumed(ore, 1)), List.of(), false, mg, 2,
                List.of(new ItemAmount(dust, 4), new ItemAmount(iron, 2)));
        int stock = 480;
        for (int batches : new int[]{128, 128, 80, 64}) {
            var stage = new PlannedStage(0, recipe, crush(1).station, batches, batches * 2, Map.of(ore, batches), List.of());
            var capacity = new TripCapacity(k -> new BagSpace(64, 0));
            assertEquals(batches, capacity.firstLoad(stage, Map.of(), stage.consumedInputs, 32).get(ore));
            if (batches == 128) {
                assertTrue(capacity.firstLoad(stage, Map.of(), stage.consumedInputs, 12).get(ore) < batches);
                capacity.expect(stage, batches, null);
                assertEquals(16, capacity.slots(null));
            }
            stock += stage.expectedOutputCount;
        }
        assertEquals(640 * 2, stock);
    }

    @Test void borrowOneSlotOnlyToCompleteTheFirstMachineBatch() {
        assertEquals(4, TripCapacity.firstBatchTopUp(0, 128, 2, 64, 0, 2, 6, false));
        assertEquals(4, TripCapacity.firstBatchTopUp(1, 128, 2, 64, 1, 2, 6, false));
        assertEquals(0, TripCapacity.firstBatchTopUp(0, 128, 1, 64, 0, 2, 6, false));
        assertEquals(0, TripCapacity.firstBatchTopUp(0, 128, 2, 1, 0, 0, 1, true));
        assertEquals(0, TripCapacity.firstBatchTopUp(0, 128, 2, 64, 0, 0, 65, true));
    }

    @Test void fiveSlotsFitTheCircuitAssemblerWhenWireAndSolderAreAlreadyCarried() throws Exception {
        var parts = new LinkedHashMap<ItemKey, Integer>();
        for (int i = 0; i < 5; i++) parts.put(ItemKey.of("test:part", i), i < 2 ? 2 : 4);
        var solder = ItemKey.fluid("molten.solderingalloy");
        var inputs = new LinkedHashMap<>(parts);
        inputs.put(solder, 144);
        inputs.put(ROCK, 4);
        var recipe = new RecipeStep("processor", RecipeStep.Kind.GT_MACHINE, "gt.recipe.circuitassembler",
                2, -1, 200, inputs.entrySet().stream().map(e -> IngredientSpec.consumed(e.getKey(), e.getValue() / 2))
                .toList(), List.of(), false, SALT, 2, List.of());
        var stage = new PlannedStage(0, recipe, null, 2, 4, inputs, List.of());
        var job = new ProductionJob(ProductionPlan.ok(SALT, 4, List.of(stage), Map.of(), Map.of(), null));
        var first = job.requirements(stage, ProductionJob.Scope.FIRST_BATCH);
        var missing = StageSupplies.deficits(Map.of(solder, 144, ROCK, 4), first, stage);
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        assertEquals(5, capacity.directLoadSlots(stage, missing));
        for (var part : missing.entrySet()) {
            assertEquals(part.getValue().intValue(), TripCapacity.firstBatchTopUp(0, parts.get(part.getKey()),
                    1, 64, 0, 0, part.getValue(), true));
        }
        assertEquals(0, TripCapacity.firstBatchTopUp(0, 2, 0, 64, 0, 0, 1, true));
        capacity.add(ItemKey.of("test:prior"), 1);
        assertEquals(6, capacity.directLoadSlots(stage, missing));
        assertEquals(-1, capacity.directLoadSlots(stage, Map.of(solder, 72)));
        assertEquals(-1, capacity.directLoadSlots(stage, Map.of(ItemKey.of("test:tool"), 1)));

        var mc = mock(Minecraft.class);
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        mc.thePlayer = mock(net.minecraft.client.entity.EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new net.minecraft.entity.player.InventoryPlayer(mc.thePlayer);
        var bag = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 31; i++) bag[i] = new ItemStack(new Item(), 64, 0);
        var pos = new BlockPos3(5, 65, 5);
        var select = ProductionJob.class.getDeclaredMethod("buildBatchFetchFromDeficits",
                Minecraft.class, Map.class, Map.class, int.class);
        select.setAccessible(true);
        try (var registry = mockStatic(com.gtnhrts.world.StationRegistry.class);
             var items = mockStatic(ItemKeyAdapter.class);
             var game = mockStatic(Minecraft.class)) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            var stores = mock(com.gtnhrts.world.StationRegistry.class);
            registry.when(com.gtnhrts.world.StationRegistry::get).thenReturn(stores);
            when(stores.getFetchSnapshot(any())).thenReturn(Map.of(pos, parts));
            items.when(ItemKeyAdapter::getUniversalFluidCellKey).thenReturn(ItemKey.of("IC2:itemFluidCell"));
            for (var k : parts.keySet()) items.when(() -> ItemKeyAdapter.toStack(k)).thenReturn(new ItemStack(new Item()));
            assertEquals(5, ProductionInventory.freeSlots(mc));
            var fetch = select.invoke(job, mc, Map.of(solder, 144, ROCK, 4), parts, 0);
            assertNotNull(fetch);
            var list = fetch.getClass().getDeclaredField("remainingToTake");
            list.setAccessible(true);
            assertEquals(missing, list.get(fetch));
            bag[31] = new ItemStack(new Item(), 64, 0);
            assertNull(select.invoke(job, mc, Map.of(solder, 144, ROCK, 4), parts, 0));
        }
    }

    @Test void onlyTheNewLiquidAndUncollectedPortionCount() {
        var tank = new ActiveMachineRun.OutputTank(null, null, 576);
        assertEquals(0, tank.available(576, 1296));
        assertEquals(0, tank.available(144, 1296));
        assertEquals(1296, tank.available(1872, 1296));
        assertEquals(432, tank.available(1872, 432));
    }

    private static final ItemKey ROCK = ItemKey.of("test:rock_salt");
    private static final ItemKey SALT = ItemKey.of("test:salt");
    private static final ItemKey POWDER = ItemKey.of("test:powder");

    private static PlannedStage crush(int batches) {
        var recipe = new RecipeStep("crush", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator", 1, -1, 100,
                List.of(IngredientSpec.consumed(ROCK, 1)), List.of(), false, SALT, 4, List.of(
                        new ItemAmount(POWDER, 2), new ItemAmount(ItemKey.of("test:b"), 2),
                        new ItemAmount(ItemKey.of("test:c"), 1), new ItemAmount(ItemKey.of("test:d"), 2),
                        new ItemAmount(ItemKey.of("test:e"), 1)));
        var station = WorldStation.gtMachine(new BlockPos3(0, 60, 0), recipe.machineId, "Crusher", 1, 0, -1);
        return new PlannedStage(0, recipe, station, batches, 4 * batches, Map.of(ROCK, batches), List.of());
    }

    @Test void rockSaltReservesAllSixOutputsBeforeAnyOptionalPickups() {
        var stage = crush(128);
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        assertEquals(Map.of(ROCK, 128), capacity.firstLoad(stage, Map.of(), stage.consumedInputs, 31));
        capacity.expect(stage, 128, null);
        assertEquals(24, capacity.slots(null));
        assertEquals(3, capacity.spare(31, 2, null));
        assertEquals(0, capacity.spare(28, 2, null));
        assertEquals(0, capacity.spare(9, 0, null));
    }

    @Test void smallBagTakesCompleteRecipesWithoutShrinkingTheOrderOrCountingUnsentInputsAsEmptySlots() {
        var stage = crush(128);
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        assertEquals(Map.of(ROCK, 32), capacity.firstLoad(stage, Map.of(), stage.consumedInputs, 12));
        assertEquals(Map.of(ROCK, 32), capacity.firstLoad(stage, Map.of(ROCK, 32), stage.consumedInputs, 11));
        assertEquals(128, stage.consumedInputs.get(ROCK));
        assertEquals(512, stage.expectedOutputCount);
    }

    @Test void previousOutputsReduceTheTripWithoutCreditingStockOrReceipts() {
        var mc = mock(Minecraft.class);
        var prior = new ItemStack(new Item(), 64, 0);
        var stage = crush(128);
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        try (var tiles = mockStatic(GtMachineInspector.class); var adapter = mockStatic(ItemKeyAdapter.class)) {
            tiles.when(() -> GtMachineInspector.visibleSingleblockOutputs(mc.theWorld, stage.station.getTelemetryPos()))
                    .thenReturn(List.of(prior));
            adapter.when(() -> ItemKeyAdapter.fromStack(prior)).thenReturn(ItemKey.of("test:previous"));
            capacity.includePrevious(mc, stage);
            assertEquals(1, capacity.slots(null));
        }
        var run = new ActiveMachineRun(stage, 0);
        assertTrue(capacity.firstLoad(stage, Map.of(), stage.consumedInputs, 28).get(ROCK) < 128);
        assertEquals(0, run.collectedOutput);
        assertEquals(128, run.remainingItemsToLoad.get(ROCK));
    }

    @Test void topUpIncludesDeliveredButUncollectedBatchesAndHonorsBusCap() {
        var stage = crush(128);
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.put(ROCK, 96);
        run.loadedOnce = true;
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        assertEquals(32, TripCapacity.fed(run));
        assertTrue(capacity.refill(run, Map.of(), Map.of(ROCK, 96), 12).isEmpty());
        assertFalse(run.requestBusSupply(false, false), "装不下下一波时，先收已投的 32 批");
        assertEquals(0, run.collectedOutput);
        run.collectedOutput = 128;
        for (var extra : stage.recipe.extraOutputs) run.receivedByproducts.put(extra.item, 32 * extra.count);
        assertTrue(run.requestBusSupply(false, false));
        assertEquals(Map.of(ROCK, 32), capacity.refill(run, Map.of(), Map.of(ROCK, 96), 12));
        assertEquals(Map.of(ROCK, 16), capacity.refill(run, Map.of(), Map.of(ROCK, 16), 12));
        assertEquals(Map.of(ROCK, 24), capacity.refill(run, Map.of(ROCK, 8), Map.of(ROCK, 88), 12));
        assertEquals(96, run.remainingItemsToLoad.get(ROCK));
        assertEquals(512, run.stage.expectedOutputCount);
    }

    @Test void furnaceByproductsConsumeFortyEightSlotsAcrossEightWaves() {
        var hot = ItemKey.of("test:hot");
        var salt = ItemKey.of("test:magnesium_chloride");
        var recipe = new RecipeStep("heat", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace", 2, -1, 100,
                List.of(IngredientSpec.consumed(ROCK, 1)), List.of(), false, hot, 1, List.of(
                new ItemAmount(salt, 2), new ItemAmount(salt, 4)));
        var stage = new PlannedStage(0, recipe, crush(1).station, 64, 64, Map.of(ROCK, 64), List.of());
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        for (int i = 1; i <= 8; i++) {
            capacity.expect(stage, 64, null);
            assertEquals(7 * i, capacity.slots(null));
        }
        assertEquals(0, capacity.spare(36, 0, null));
        var run = new ActiveMachineRun(stage, 0);
        run.receivedByproducts.put(salt, 128);
        var partial = new TripCapacity(k -> new BagSpace(64, 0));
        partial.expect(stage, 64, run);
        assertEquals(5, partial.slots(null), "same byproduct in two slots has only one receipt counter");
    }

    @Test void simultaneousReceiptsShareMergeSpaceOnceAndExcludeConfirmedQuantities() {
        var stage = crush(16);
        var capacity = new TripCapacity(k -> new BagSpace(k.equals(POWDER) ? 16 : 64, k.equals(SALT) ? 48 : 0));
        var run = new ActiveMachineRun(stage, 0);
        run.collectedOutput = 32;
        run.receivedByproducts.put(POWDER, 16);
        capacity.expect(stage, 16, run);
        assertEquals(5, capacity.slots(null));
        capacity.expect(stage, 16, run);
        assertEquals(7, capacity.slots(null));
        run.catalystsLoaded.add(ItemKey.of("test:mold"));
        var next = new TripCapacity(k -> new BagSpace(64, 0));
        next.expect(stage, 16, run);
        assertEquals(7, next.slots(null));
    }
}
