package com.gtnhrts.world;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.production.execution.ProductionInventory;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class BackpackSpaceTest {
    @Test void resortingTwoPacksChangesMiningAndCraftingSelectionTogether() {
        var old = RtsConfig.backpacks;
        var first = new BackpackStorageBridge.CarriedBackpack(
                BackpackStorageBridge.virtualPos(2, 0), "First", 2, 0, false, null, null);
        var second = new BackpackStorageBridge.CarriedBackpack(
                BackpackStorageBridge.virtualPos(3, 0), "Second", 3, 0, false, null, null);
        var packs = List.of(first, second);
        var sources = packs.stream().map(p -> new StationRegistry.StorageSelector.FetchCandidate(
                p.virtualPos, 1, 0, true, 64)).toList();
        try {
            BackpackStorageBridge.index(packs);
            var rules = new BackpackRules(first.model + "|6", second.model + "|6");
            RtsConfig.backpacks = rules.withOrder(rules.order.move(second.model, first.model));
            assertEquals(second, BackpackStorageBridge.available(packs, BackpackRules.MINE).get(0));
            assertEquals(second.virtualPos, StationRegistry.StorageSelector.selectBestFetch(sources, new BlockPos3(0,64,0)));
            RtsConfig.backpacks = RtsConfig.backpacks.toggle(second.model, BackpackRules.PRIVATE);
            assertEquals(List.of(first), BackpackStorageBridge.available(packs, BackpackRules.MINE));
            assertEquals(List.of(first), BackpackStorageBridge.available(packs, 0));
        } finally {
            RtsConfig.backpacks = old;
            BackpackStorageBridge.index(List.of());
        }
    }

    @Test void carriedPackTakesOneSlotAndContributesOnlyItsRemainingUsableSpace() {
        var registry = StationRegistry.get();
        var old = RtsConfig.backpacks;
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        var pos = BackpackStorageBridge.virtualPos(BackpackStorageBridge.KIND_MAIN_INV, 12);
        var pack = new BackpackStorageBridge.CarriedBackpack(pos, "Bag", pos.z, pos.x, false, null, null);
        try {
            RtsConfig.backpacks = new BackpackRules();
            mc.thePlayer.inventory.mainInventory[12] = new ItemStack(new Item() {});
            BackpackStorageBridge.index(List.of(pack));
            registry.cacheStorageSnapshot(pos, null, Map.of(), 27, System.currentTimeMillis());
            assertEquals(35, ProductionInventory.freeSlots(mc));
            assertEquals(62, ProductionInventory.carrySlots(mc));
            registry.cacheStorageSnapshot(pos, null, Map.of(), 20, System.currentTimeMillis());
            assertEquals(55, ProductionInventory.carrySlots(mc));
            RtsConfig.backpacks = new BackpackRules().toggle(pack.model, BackpackRules.CRAFT);
            assertEquals(35, ProductionInventory.carrySlots(mc));
            assertFalse(StorageAccessConfig.get().isStorageReadable(pos, null));
            RtsConfig.backpacks = new BackpackRules().toggle(pack.model, BackpackRules.PRIVATE);
            assertEquals(35, ProductionInventory.carrySlots(mc));
            assertFalse(StorageAccessConfig.get().isStorageWritable(pos, null));
            RtsConfig.backpacks = new BackpackRules("!" + pack.model + "|6");
            assertEquals(35, ProductionInventory.carrySlots(mc));
            RtsConfig.backpacks = new BackpackRules();
            BackpackStorageBridge.index(List.of());
            assertEquals(35, ProductionInventory.carrySlots(mc));
        } finally {
            RtsConfig.backpacks = old;
            registry.invalidateBackpack(pos);
            BackpackStorageBridge.index(List.of());
        }
    }
}
