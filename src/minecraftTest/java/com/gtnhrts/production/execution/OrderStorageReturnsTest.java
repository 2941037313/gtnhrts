package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntityChest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderStorageReturnsTest {
    @Test void keepStartingAmountEvenWhenStacksMoveOrMerge() {
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var bag = mc.thePlayer.inventory.mainInventory;
        bag[9] = new ItemStack(new Item(), 10);
        var returns = new OrderStorageReturns();
        returns.start(mc);
        bag[9].stackSize = 64;
        assertTrue(returns.protects(bag[9]));
        bag[12] = bag[9].copy();
        bag[12].stackSize = 10;
        var preview = returns.previewProtection();
        assertFalse(preview.test(bag[9]));
        assertTrue(preview.test(bag[12]));
        var key = ItemKeyAdapter.fromStack(bag[9]);
        var need = java.util.Map.of(key, 10);
        assertEquals(-1, returns.offloadRank(bag[9], need, java.util.Set.of(key)));
        assertFalse(returns.protects(bag[9]));
        bag[9] = null;
        assertTrue(returns.protects(bag[12]));
        assertEquals(1, returns.offloadRank(bag[12], need, java.util.Set.of()));
        assertEquals(2, returns.offloadRank(bag[12], need, java.util.Set.of(key)));
    }

    @Test void saltFromTwoOrdersCanBeStowedOnceAndManualRefillDoesNotCreateCredit() {
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var bag = mc.thePlayer.inventory.mainInventory;
        mc.theWorld = mock(WorldClient.class);
        var salt = new ItemStack(new Item(), 64);
        var key = ItemKeyAdapter.fromStack(salt);
        var target = ItemKey.of("test:titanium");
        var recipe = new RecipeStep("magnesium", RecipeStep.Kind.GT_MACHINE, "reactor", 1, -1, 20,
                java.util.List.of(), null, false, ItemKey.of("test:magnesium"), 2,
                java.util.List.of(new RecipeStep.ItemAmount(key, 8)));
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 64, 128, java.util.Map.of(), java.util.List.of());
        var plan = ProductionPlan.ok(target, 192, java.util.List.of(stage), java.util.Map.of(), java.util.Map.of(), null);
        try (var client = mockStatic(Minecraft.class)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            for (int start : new int[]{9, 17}) {
                var order = new OrderStorageReturns();
                var machine = mock(MachineProcessAction.class);
                var run = new ActiveMachineRun(stage, 0);
                when(machine.getRun()).thenReturn(run);
                order.begin(machine, plan, 0);
                for (int slot = start; slot < start + 8; ++slot) bag[slot] = salt.copy();
                run.recordSolidByproduct(key, 512);
                order.finish(mc, machine, target);
                assertTrue(OrderStorageReturns.isSurplus(bag[start]));
                assertEquals(-2, order.offloadRank(bag[start], java.util.Map.of(), java.util.Set.of()));
                assertFalse(order.protects(bag[9]));
            }
            var next = new OrderStorageReturns();
            next.start(mc);
            for (int slot = 9; slot < 25; ++slot) {
                assertFalse(next.protects(bag[slot]));
                bag[slot] = null;
                OrderStorageReturns.observeInventory(mc);
            }
            bag[9] = salt.copy();
            assertFalse(OrderStorageReturns.isSurplus(bag[9]));
            assertTrue(next.protects(bag[9]));
        }
    }

    @Test
    void startingStockCanBeStowedInACarriedBagWithoutReleasingItToPublicStorage() {
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var stock = new ItemStack(new Item(), 18);
        mc.thePlayer.inventory.mainInventory[9] = stock;
        var returns = new OrderStorageReturns();
        returns.start(mc);
        assertTrue(returns.protects(stock));
        assertTrue(returns.canStowInCraftBag(stock));
        assertFalse(returns.canStowInCraftBag(new ItemStack(new Item().setMaxStackSize(1))));
        assertTrue(returns.protects(stock));
    }

    @Test @SuppressWarnings("unchecked")
    void theBorrowedSteelCellReturnsToItsSourceAfterPourAndRefill() {
        var pos = new BlockPos3(83, 65, -173);
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        mc.theWorld = mock(WorldClient.class);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(new TileEntityChest());
        var stations = mock(StationRegistry.class);
        when(stations.acceptsTerminalDeposit(eq(pos), any())).thenReturn(true);
        var fetch = mock(StorageFetchAction.class);
        when(fetch.getChestPos()).thenReturn(pos);
        when(fetch.hasFluidRequest()).thenReturn(true);
        var machine = mock(MachineProcessAction.class);
        try (var client = mockStatic(Minecraft.class);
             var registry = mockStatic(StationRegistry.class);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            registry.when(StationRegistry::get).thenReturn(stations);
            var full = new ItemStack(new Item(), 1, 32405);
            full.setTagCompound(new NBTTagCompound());
            full.getTagCompound().setInteger("amount", 3072);
            adapter.when(() -> ItemKeyAdapter.isPartialFluidContainer(full)).thenReturn(true);
            var returns = new OrderStorageReturns();
            returns.begin(fetch, null, -1);
            ArgumentCaptor<Consumer<ItemStack>> receipt = ArgumentCaptor.forClass(Consumer.class);
            verify(fetch).onCarrierReceipt(receipt.capture());
            var bag = mc.thePlayer.inventory.mainInventory;
            bag[9] = full;
            receipt.getValue().accept(full);
            returns.finish(mc, fetch, null);
            assertTrue(returns.hasReceipts());
            returns.begin(machine, null, -1);
            ArgumentCaptor<BiConsumer<ItemStack, ItemStack>> converted = ArgumentCaptor.forClass(BiConsumer.class);
            verify(machine).onCarrierChange(converted.capture());
            var empty = full.copy();
            empty.setTagCompound(null);
            bag[9] = empty;
            converted.getValue().accept(full, empty);
            var rest = full.copy();
            rest.getTagCompound().setInteger("amount", 1920);
            bag[9] = rest;
            converted.getValue().accept(empty, rest);
            assertNotNull(returns.next(mc, null, java.util.Map.of()));
            verify(stations).acceptsTerminalDeposit(eq(pos), any());
        }
    }

    @Test
    void borrowedCarrierIsNeitherDepositStockNorAnIngredientEvenAfterMerging() {
        var order = new OrderStorageReturns();
        var stack = new ItemStack(new Item(), 3);
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setString("owner", "machine");
        var personal = stack.copy();
        personal.getTagCompound().setString("owner", "player");
        var bag = new ItemStack[]{stack, personal, stack.copy()};
        var key = com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(stack);
        order.inputs.borrow(stack, ignored -> fail("no conversion yet"));
        assertTrue(order.protects(stack));
        assertFalse(order.protects(personal));
        var keep = new java.util.HashSet<ItemKey>();
        order.protectLoans(keep);
        assertTrue(keep.contains(key));
        var stock = new java.util.LinkedHashMap<>(java.util.Map.of(key, 9));
        order.inputs.subtract(stock);
        assertEquals(8, stock.get(key));
        ProductionInventory.protect(order.inputs, bag);
        try {
            assertEquals(2, ProductionInventory.usable(bag[0]));
            assertEquals(3, ProductionInventory.usable(bag[1]));
            assertEquals(3, ProductionInventory.usable(bag[2]));
            assertEquals(1, ProductionInventory.availableInStack(bag[0],
                    new java.util.LinkedHashMap<>(java.util.Map.of(key, 1))));
            bag[0].stackSize = 1;
            assertEquals(0, ProductionInventory.usable(bag[0]));
        } finally {
            ProductionInventory.protect(null, null);
        }
        assertEquals(1, ProductionInventory.usable(stack));
    }

    @Test
    void swappingAnOwnedToolWithTheBorrowedOneWhilePausedStopsTheReturn() {
        var original = new OrderStorageReturns.Counts();
        var inPlace = new OrderStorageReturns.Counts();
        var swapped = new OrderStorageReturns.Counts();
        var tag = new NBTTagCompound();
        var stack = new ItemStack(new Item());
        stack.setTagCompound(tag);
        var stats = new NBTTagCompound();
        tag.setTag("GT.ToolStats", stats);
        stats.setLong("Damage", 55L);
        original.observe(10, stack);
        inPlace.observe(10, stack);
        swapped.observe(11, stack);
        stats.setLong("Damage", 5L);
        inPlace.observe(11, stack);
        swapped.observe(10, stack);
        assertTrue(original.originalToolsIntact(inPlace, 1));
        assertFalse(original.originalToolsIntact(swapped, 1));
        assertFalse(original.originalToolsIntact(new OrderStorageReturns.Counts(), 1));
    }

    @Test
    void aLaterPickupWithTheSameMaterialButDifferentWearCannotBeMistakenForTheLoan() {
        var before = new OrderStorageReturns.Counts();
        var bag = new OrderStorageReturns.Counts();
        var tag = new NBTTagCompound();
        var stack = new ItemStack(new Item());
        stack.setTagCompound(tag);
        var stats = new NBTTagCompound();
        tag.setTag("GT.ToolStats", stats);
        stats.setString("PrimaryMaterial", "Steel");
        stats.setLong("Damage", 105L);
        bag.observe(15, stack);
        assertTrue(before.originalToolsIntact(bag, 1));
        // The later pickup is in an earlier slot. A first-match policy would send it to the wrong box.
        stats.setLong("Damage", 250L);
        bag.observe(10, stack);
        assertFalse(before.originalToolsIntact(bag, 1));
    }

    @Test
    void rawDurabilityProtectsThePersonalToolEvenWhenItemKeysIgnoreWear() {
        var tool = new Item() {{ setMaxStackSize(1); setMaxDamage(238); }};
        var key = ItemKey.of("minecraft:shears", ItemKey.WILDCARD_META);
        assertTrue(StorageReturnPolicy.applies("minecraft:shears", key, false));
        assertTrue(StorageReturnPolicy.applies("tools", key, true));
        var personal = new ItemStack(tool, 1, 120);
        var borrowed = new ItemStack(tool, 1, 7);
        assertNull(personal.getTagCompound());
        var before = new OrderStorageReturns.Counts();
        before.observe(12, personal);

        borrowed.setItemDamage(8);
        var normal = new OrderStorageReturns.Counts();
        normal.observe(12, personal);
        normal.observe(18, borrowed);
        assertTrue(before.originalToolsIntact(normal, 1), "The borrowed tool can wear during use");

        var swapped = new OrderStorageReturns.Counts();
        swapped.observe(12, borrowed);
        swapped.observe(18, personal);
        assertFalse(before.originalToolsIntact(swapped, 1), "Never return the personal tool from its new slot");

        personal.setItemDamage(121);
        var changed = new OrderStorageReturns.Counts();
        changed.observe(12, personal);
        changed.observe(18, borrowed);
        assertFalse(before.originalToolsIntact(changed, 1), "The original stack may be mutated in place");
        assertFalse(new OrderStorageReturns.Counts().originalToolsIntact(normal, 1),
                "A second untagged tool picked up after withdrawal makes the loan ambiguous");
    }

    @Test
    void gregTechWearIsIgnoredWithoutMutatingThePlayersStackOrErasingItsIdentity() {
        var mortar = GtCraftTools.Role.MORTAR.key();
        var tag = new NBTTagCompound();
        var stats = new NBTTagCompound();
        tag.setTag("GT.ToolStats", stats);
        stats.setString("PrimaryMaterial", "Steel");
        stats.setLong("Damage", 15L);
        var loan = OrderStorageReturns.identityTags(mortar, tag);
        assertNotSame(tag, loan);
        assertEquals(15L, stats.getLong("Damage"));
        stats.setLong("Damage", 16L);
        assertEquals(loan, OrderStorageReturns.identityTags(mortar, tag));
        stats.setString("PrimaryMaterial", "Titanium");
        assertNotEquals(loan, OrderStorageReturns.identityTags(mortar, tag));
        stats.setString("PrimaryMaterial", "Steel");
        tag.setString("CustomName", "My personal mortar");
        assertNotEquals(loan, OrderStorageReturns.identityTags(mortar, tag));
    }

    @Test
    void wearInOtherModTagsRemainsSignificant() {
        var tag = new NBTTagCompound();
        var tool = new NBTTagCompound();
        tool.setInteger("Damage", 7);
        tag.setTag("InfiTool", tool);
        var chisel = ItemKey.of("TConstruct:chisel#tic=1,2");
        var other = ItemKey.of("other:chisel");
        var loan = OrderStorageReturns.identityTags(chisel, tag);
        var regular = OrderStorageReturns.identityTags(other, tag);
        tool.setInteger("Damage", 8);
        assertEquals(loan, OrderStorageReturns.identityTags(chisel, tag));
        assertNotEquals(regular, OrderStorageReturns.identityTags(other, tag));
        assertNull(OrderStorageReturns.identityTags(other, null));
    }
}
