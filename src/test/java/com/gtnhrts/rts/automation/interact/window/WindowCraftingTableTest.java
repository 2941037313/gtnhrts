package com.gtnhrts.rts.automation.interact.window;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.automation.storage.modded.ModdedWindowGuard;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaContainerLookup;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaSlotLayouts;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageProvider;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaWindowReader;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * W1a crafting-table window coverage. Real {@code ContainerWorkbench}/ItemStack construction is
 * BLOCKED_MC_TEST_HARNESS (Item class initialization casts the JUnit AppClassLoader to Forge
 * LaunchClassLoader), so the 46-slot {@code ContainerWorkbench} shape is reproduced with a plain
 * {@link net.minecraft.inventory.Container} subclass over a proxy inventory: enough to prove the
 * reader sees 0=result, 1..9=grid, 10..36=main, 37..45=hotbar and rejects any other size.
 */
final class WindowCraftingTableTest {
    private static final WorldPos POS = new WorldPos(0, new BlockPos(4, 65, -2));
    private static final String TABLE_DIGEST = "723e737e3b457b99";

    private static InteractionTarget craftingTarget() {
        return new InteractionTarget(POS, BlockFace.UP, "vanilla.crafting_table", Set.of(), 4500);
    }

    @Test
    void bridgeAdvertisesCraftingTableLayoutAndFailsClosedWithoutAClient() {
        McWindowGameBridge bridge = new McWindowGameBridge(null);
        InteractionTarget target = craftingTarget();
        assertEquals(VanillaKind.CRAFTING_TABLE.containerType(), target.expectedType());
        assertEquals("vanilla.crafting_table", VanillaKind.CRAFTING_TABLE.containerType());
        assertEquals(VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.CRAFTING_TABLE), bridge.layoutDigestFor(target));
        assertEquals(TABLE_DIGEST, bridge.layoutDigestFor(target));
        assertTrue(bridge.inspectTarget(target).isEmpty(), "no Minecraft handle must never inspect a world");
        assertThrows(IllegalStateException.class, () -> bridge.activate(target, 1L));
        WindowSnapshot snapshot = bridge.readSnapshot(target, 1L);
        assertEquals(0, snapshot.identity().windowId());
        assertEquals(0, snapshot.identity().slotCount());
        assertTrue(snapshot.slots().isEmpty());
        assertEquals(Confidence.UNKNOWN, snapshot.observation().confidence());
        assertFalse(bridge.windowOwnedBy(snapshot.identity()));
        ClickOp op = new ClickOp("craft-no-client", snapshot.identity(), 0, ClickKind.PICKUP, 0, "minecraft:furnace", 1);
        assertTrue(bridge.clickOutcome(op).isEmpty(), "prediction/empty client is never a receipt");
        assertThrows(IllegalStateException.class, () -> bridge.sendClick(op));
        assertThrows(IllegalStateException.class, () -> bridge.closeOwnedWindow(snapshot.identity()));
        // clickOutcome without a client connection invalidates any pending observation, never confirms.
        assertEquals(com.gtnhrts.rts.autocore.window.ClickReceiptObserver.State.INVALID, bridge.receiptObserver().state());
        assertFalse(bridge.receiptObserver().inFlight());
    }

    @Test
    void craftingTableWindowIsWhitelistedAndNotTreatedAsStorage() {
        WindowIdentity table = new WindowIdentity(POS, "vanilla.crafting_table", 7, 11, 46, TABLE_DIGEST);
        ModdedWindowGuard.GuardDecision decision = ModdedWindowGuard.classify(table);
        assertTrue(decision.clickable());
        assertEquals(null, decision.code());
        assertEquals("digest", new WindowIdentity(POS, "vanilla.crafting_table", 7, 11, 46, "digest").layoutDigest());
        for (String spoof : List.of("vanilla.crafting_table.evil", "vanilla.workbench", "modded.crafting_table", "gt.crafting_table")) {
            assertFalse(ModdedWindowGuard.classify(new WindowIdentity(POS, spoof, 7, 11, 46, TABLE_DIGEST)).clickable(), spoof);
        }
        // VanillaContainerLookup block-only result is structurally distinct from a storage result.
        VanillaContainerLookup.LookupResult blockOnly = VanillaContainerLookup.LookupResult.blockOnly(VanillaKind.CRAFTING_TABLE);
        assertEquals(VanillaContainerLookup.Status.BLOCK_ONLY, blockOnly.status());
        assertTrue(blockOnly.first() == null && blockOnly.second() == null);
        assertThrows(IllegalArgumentException.class, () -> new VanillaContainerLookup.LookupResult(
                VanillaContainerLookup.Status.BLOCK_ONLY, null, null, VanillaKind.CRAFTING_TABLE, "RTS-RES-005"));
        // Provider is fail-closed: crafting table is a window target, never a storage snapshot source.
        VanillaStorageProvider provider = new VanillaStorageProvider((key, tick) -> {
            throw new AssertionError("crafting table must not reach the block lookup");
        }, (id, tick) -> VanillaStorageProvider.PlayerRead.unavailable("RTS-RES-001"), VanillaKind.CRAFTING_TABLE);
        assertFalse(provider.supports(new com.gtnhrts.rts.api.storage.StorageRef(
                com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds.encodeBlock("world.p034",
                        VanillaKind.CRAFTING_TABLE, 0, 4, 65, -2), "vanilla.crafting_table")));
    }

    @Test
    void readerProjects46SlotCraftingTableLayoutAndRejectsOtherShapes() {
        VanillaWindowReader reader = new VanillaWindowReader();
        VanillaWindowReader.WindowRead read = reader.readContainer(new FakeLayoutContainer(46), VanillaKind.CRAFTING_TABLE, 10L);
        assertEquals(46, read.slots().size());
        assertEquals(SlotRole.OUTPUT, read.slots().get(0).role());
        for (int i = 1; i <= 9; i++) assertEquals(SlotRole.CRAFT_IN, read.slots().get(i).role(), "grid slot " + i);
        for (int i = 10; i <= 36; i++) assertEquals(SlotRole.PLAYER, read.slots().get(i).role(), "main slot " + i);
        for (int i = 37; i <= 45; i++) assertEquals(SlotRole.HOTBAR, read.slots().get(i).role(), "hotbar slot " + i);
        for (WindowSlot slot : read.slots()) {
            assertEquals(0, slot.count());
            assertEquals("", slot.itemToken());
            assertEquals(64, slot.maxStack());
        }
        assertEquals(46, read.windowToStorage().size());
        for (int i = 0; i < 46; i++) assertEquals(i, read.windowToStorage().get(i));

        // Wrong container shapes fail closed with the stable resource code rather than a partial read.
        IllegalStateException tooSmall = assertThrows(IllegalStateException.class,
                () -> reader.readContainer(new FakeLayoutContainer(45), VanillaKind.CRAFTING_TABLE, 10L));
        assertEquals("RTS-RES-005", tooSmall.getMessage());
        IllegalStateException chestShape = assertThrows(IllegalStateException.class,
                () -> reader.readContainer(new FakeLayoutContainer(63), VanillaKind.CRAFTING_TABLE, 10L));
        assertEquals("RTS-RES-005", chestShape.getMessage());
        IllegalStateException tableForChest = assertThrows(IllegalStateException.class,
                () -> reader.readContainer(new FakeLayoutContainer(46), VanillaKind.CHEST, 10L));
        assertEquals("RTS-RES-005", tableForChest.getMessage());
    }

    private static final class FakeLayoutContainer extends net.minecraft.inventory.Container {
        FakeLayoutContainer(int slotCount) {
            net.minecraft.inventory.IInventory inventory = (net.minecraft.inventory.IInventory) Proxy.newProxyInstance(
                    WindowCraftingTableTest.class.getClassLoader(),
                    new Class<?>[] {net.minecraft.inventory.IInventory.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getSizeInventory": return slotCount;
                            case "getStackInSlot":
                            case "getStackInSlotOnClosing": return null;
                            case "hashCode": return System.identityHashCode(proxy);
                            case "equals": return proxy == args[0];
                            case "toString": return "stub-crafting-inventory";
                            default:
                                Class<?> type = method.getReturnType();
                                if (type == boolean.class) return false;
                                if (type == int.class) return 0;
                                if (type == long.class) return 0L;
                                return null;
                        }
                    });
            for (int i = 0; i < slotCount; i++) {
                addSlotToContainer(new net.minecraft.inventory.Slot(inventory, i, 0, 0));
            }
        }

        @Override
        public boolean canInteractWith(net.minecraft.entity.player.EntityPlayer player) {
            return false;
        }
    }
}
