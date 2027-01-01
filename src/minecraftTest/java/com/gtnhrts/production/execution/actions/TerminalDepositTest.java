package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TerminalDepositTest {
    private static class Cell extends DirectFluidInputTest.Cell {
        @Override public FluidStack getFluid(ItemStack stack) {
            if (!stack.hasTagCompound()) return null;
            var tag = stack.getTagCompound().getCompoundTag("Fluid");
            var held = mock(FluidStack.class);
            held.amount = tag.getInteger("Amount");
            when(held.getFluid()).thenReturn(new Fluid(tag.getString("FluidName")));
            return held;
        }

        ItemStack filled(String name, int amount) {
            var stack = new ItemStack(this);
            var tag = new NBTTagCompound();
            tag.setString("FluidName", name);
            tag.setInteger("Amount", amount);
            stack.setTagCompound(new NBTTagCompound());
            stack.getTagCompound().setTag("Fluid", tag);
            return stack;
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"closeBeforePoll", "closeAfterPoll", "closePartial", "closeRejectedPrefix",
            "closeUnconfirmed", "closeExtraLoss", "closeChangedSlot", "closeNewWindow", "closeOtherLink"})
    void terminalDepositRequiresTheExactAcceptedMoveAfterClose(String scenario) throws Exception {
        runDeposit(scenario);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "stale", "merge", "full", "access", "changed", "empty", "other", "afterClick",
            "unsynced", "cursor", "cursorWalking", "buffer", "changedOnClose", "window", "bothFull",
            "lost", "lostFull", "syncRetry", "handoff", "hopper", "rejectedPrefix", "extraLoss", "queue"})
    void onlyTheSelectedCellCanMoveAndOnlyBeforeAClickCanWeChangeChests(String scenario) throws Exception {
        runDeposit(scenario);
    }

    private void runDeposit(String scenario) throws Exception {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        var player = mc.thePlayer = mock(EntityClientPlayerMP.class);
        var bag = player.inventory = new InventoryPlayer(player);
        mc.playerController = mock(PlayerControllerMP.class);
        var tasks = mock(TaskManager.class, CALLS_REAL_METHODS);
        doReturn(false).when(tasks).terminalBusy();
        var registry = mock(StationRegistry.class);
        var rules = mock(StorageAccessConfig.class);
        var near = new BlockPos3(1, 0, 0);
        var far = new BlockPos3(1, 1, 0);
        var stores = List.of(WorldStation.storage(near, "A"), WorldStation.storage(far, "B"));
        when(registry.getStationsOfType(StationType.STORAGE)).thenReturn(stores);
        for (var store : stores) {
            var pos = store.pos;
            var tile = mock(TileEntity.class);
            when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
            when(registry.getStationAt(pos)).thenReturn(store);
            when(rules.canPutDirectly(pos)).thenReturn(true);
            when(registry.acceptsTerminalDeposit(eq(pos), any())).thenReturn(true);
        }
        var first = new ContainerChest(bag, new InventoryBasic("darksteel", false, 135));
        var second = new ContainerChest(bag, new InventoryBasic("darksteel", false, 135));
        first.windowId = 3;
        second.windowId = 4;
        var cell = new Cell();
        var alloy = cell.filled("molten.redalloy", 720);
        boolean partial = scenario.equals("closePartial");
        if (partial) alloy.stackSize = 2;
        var oxygen = cell.filled("oxygen", 866);
        bag.setInventorySlotContents(12, alloy);
        bag.setInventorySlotContents(13, oxygen);
        int slot = List.of("stale", "lost", "hopper").contains(scenario) ? 13 : 12;
        var selected = bag.mainInventory[slot].copy();
        String liquid = slot == 12 ? "molten.redalloy" : "oxygen";
        bag.setInventorySlotContents(14, cell.filled(liquid, 1000));
        bag.setInventorySlotContents(15, new ItemStack(cell));
        var filler = new Item();
        for (int i = 0; i < 135; i++) {
            first.getSlot(i).putStack(new ItemStack(filler, 64));
            if (scenario.equals("bothFull")) second.getSlot(i).putStack(new ItemStack(filler, 64));
        }
        first.getSlot(5).putStack(cell.filled(liquid, 1000));
        boolean close = scenario.startsWith("close");
        boolean sorted = close || List.of("hopper", "rejectedPrefix", "extraLoss").contains(scenario);
        if (scenario.equals("afterClick") || sorted) first.getSlot(6).putStack(null);
        if (partial) {
            var prior = selected.copy();
            prior.stackSize = 63;
            first.getSlot(6).putStack(prior);
        }
        if (scenario.equals("extraLoss") || scenario.equals("closeExtraLoss")) bag.setInventorySlotContents(16, selected.copy());
        when(registry.getKnownFreeSlots(near)).thenReturn(switch (scenario) {
            case "unknown" -> -1;
            case "merge" -> 0;
            default -> 1;
        });
        when(registry.getKnownFreeSlots(far)).thenReturn(135);
        if (scenario.equals("full") || scenario.equals("unsynced"))
            when(registry.acceptsTerminalDeposit(eq(far), any())).thenReturn(false);
        var link = mock(NetHandlerPlayClient.class);
        when(mc.getNetHandler()).thenReturn(link);
        short[] tx = {0};
        var receipts = ClickReceipts.live();
        when(mc.playerController.windowClick(anyInt(), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            if (scenario.equals("afterClick")) return null;
            int index = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
            var moved = player.openContainer.slotClick(index, button, mode, player);
            if (sorted) receipts.sent(link, 3, index, button, mode, ++tx[0]);
            return moved;
        });
        try (var game = mockStatic(Minecraft.class);
             var access = mockStatic(StorageAccessConfig.class);
             var stations = mockStatic(StationRegistry.class, CALLS_REAL_METHODS);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var adapter = mockStatic(ItemKeyAdapter.class, CALLS_REAL_METHODS);
             var walks = mockConstruction(WalkAndOpenAction.class, (walk, context) -> {
                 var chest = near.equals(context.arguments().get(0)) ? first : second;
                 when(walk.tick(mc)).thenAnswer(invocation -> {
                     player.openContainer = chest;
                     if (!scenario.equals("unsynced") && (!scenario.equals("syncRetry") || chest == second))
                         ChestWindowSync.applied(chest, chest.windowId, 171);
                     return DONE;
                 });
             })) {
            game.when(Minecraft::getMinecraft).thenReturn(mc);
            access.when(StorageAccessConfig::get).thenReturn(rules);
            stations.when(StationRegistry::get).thenReturn(registry);
            windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenAnswer(i -> player.openContainer);
            windows.when(() -> HeadlessContainerHelper.closeServerContainerSafely(mc)).thenAnswer(i -> {
                if (scenario.equals("changedOnClose")) bag.setInventorySlotContents(slot, cell.filled(liquid, 719));
                return player.openContainer = null;
            });
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(cell)).thenReturn("IC2:itemFluidCell");
            var key = ItemKeyAdapter.fromStack(selected);
            assertEquals("IC2:itemFluidCell#fluid=" + liquid, key.registryId);
            assertTrue(ItemKeyAdapter.stackMatches(first.getSlot(5).getStack(), key));
            assertFalse(ItemStack.areItemStackTagsEqual(first.getSlot(5).getStack(), selected));
            when(registry.getStorageContentsSnapshot()).thenReturn(Map.of(near, Map.of(key, 1)));
            assertTrue(tasks.depositTerminalSlot(slot, selected));
            var field = TaskManager.class.getDeclaredField("activeDirectPut");
            field.setAccessible(true);
            var action = (PutItemAction) field.get(tasks);
            if (scenario.equals("cursorWalking")) {
                var walk = walks.constructed().get(0);
                doReturn(RUNNING).when(walk).tick(mc);
                doCallRealMethod().when(walk).cancel(mc);
                assertEquals(RUNNING, action.tick(mc));
                assertNull(player.openContainer);
                var cursor = new ItemStack(filler);
                bag.setItemStack(cursor);
                var engine = mock(NavigationEngine.class);
                try (var nav = mockStatic(NavigationEngine.class)) {
                    nav.when(NavigationEngine::get).thenReturn(engine);
                    assertEquals(FAILED, action.tick(mc));
                }
                verify(walk).tick(mc);
                verify(engine).cancel();
                windows.verify(() -> HeadlessContainerHelper.retireStorageOpen(notNull()));
                assertEquals(1, walks.constructed().size());
                assertSame(cursor, bag.getItemStack());
                assertTrue(ItemStack.areItemStacksEqual(selected, bag.mainInventory[slot]));
                verifyNoInteractions(mc.playerController);
                return;
            }
            assertEquals(RUNNING, action.tick(mc));
            assertSame(first, player.openContainer);
            if (scenario.equals("queue")) {
                doReturn(true).when(tasks).terminalBusy();
                bag.setItemStack(new ItemStack(filler));
                assertTrue(tasks.depositTerminalSlot(14, bag.mainInventory[14]));
                assertTrue(tasks.depositTerminalSlot(14, bag.mainInventory[14]));
                assertTrue(tasks.depositTerminalSlot(15, bag.mainInventory[15]));
                assertTrue(tasks.depositTerminalSlot(13, oxygen));
                assertEquals(4, tasks.terminalDepositCount());
                assertSame(action, field.get(tasks));
                assertEquals(1, walks.constructed().size());
                assertSame(filler, bag.getItemStack().getItem());
                bag.setItemStack(null);
                bag.setInventorySlotContents(15, cell.filled("oxygen", 123));
                var finish = TaskManager.class.getDeclaredMethod("finishDirectPut", Minecraft.class, boolean.class);
                finish.setAccessible(true);
                for (int index : List.of(12, 14, 13)) {
                    var expected = bag.mainInventory[index].copy();
                    var next = (PutItemAction) field.get(tasks);
                    var status = RUNNING;
                    for (int tick = 0; tick < 100 && status == RUNNING; tick++) status = next.tick(mc);
                    assertEquals(DONE, status, next.getFailureReason());
                    assertNull(bag.mainInventory[index]);
                    assertTrue(ItemStack.areItemStacksEqual(expected,
                            second.getSlot(index == 12 ? 0 : index == 14 ? 1 : 2).getStack()));
                    if (index == 12) when(registry.acceptsTerminalDeposit(eq(near), any())).thenReturn(false);
                    finish.invoke(tasks, mc, true);
                }
                assertNull(field.get(tasks));
                assertEquals(0, tasks.terminalDepositCount());
                assertEquals(123, cell.getFluid(bag.mainInventory[15]).amount);
                return;
            }
            switch (scenario) {
                case "changed" -> bag.setInventorySlotContents(slot, cell.filled(liquid, 721));
                case "empty" -> bag.setInventorySlotContents(slot, new ItemStack(cell));
                case "other" -> bag.setInventorySlotContents(slot, oxygen.copy());
                case "access" -> when(registry.acceptsTerminalDeposit(eq(far), any())).thenReturn(false);
                case "buffer" -> when(registry.isAutomationBufferStorage(mc.theWorld, far)).thenReturn(true);
                case "cursor" -> bag.setItemStack(new ItemStack(filler));
                case "window" -> first.windowId++;
                case "lost", "lostFull", "handoff" -> {
                    if (scenario.equals("lostFull")) assertEquals(RUNNING, action.tick(mc));
                    player.openContainer = player.inventoryContainer = mock(net.minecraft.inventory.Container.class);
                    windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenCallRealMethod();
                    windows.when(() -> HeadlessContainerHelper.isServerContainerOpen(mc)).thenCallRealMethod();
                    windows.when(() -> HeadlessContainerHelper.shouldYieldContainerActions(mc)).thenReturn(scenario.equals("handoff"));
                }
            }
            var result = RUNNING;
            if (sorted) ClickReceipts.enterDispatch();
            try {
                for (int i = 0; i < 100 && result == RUNNING; i++) {
                    result = action.tick(mc);
                    if (!sorted || !receipts.unsettled()) continue;
                    boolean reject = (scenario.equals("rejectedPrefix") || scenario.equals("closeRejectedPrefix")) && tx[0] == 1;
                    boolean last = close && bag.getItemStack() == null && first.getSlot(6).getHasStack();
                    boolean missing = last && scenario.equals("closeUnconfirmed");
                    if (!missing) receipts.confirmed(link, 3, tx[0], !reject);
                    if (last) {
                        assertEquals(partial ? 64 : 1, first.getSlot(6).getStack().stackSize);
                        boolean beforePoll = scenario.equals("closeBeforePoll") || missing;
                        if (!beforePoll) {
                            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, player.openContainer, 3));
                            receipts.reset();
                        }
                        // 模拟分拣器已取走该笔。关窗后原箱槽不能再作为收货依据。
                        first.getSlot(6).putStack(null);
                        player.inventoryContainer = mock(net.minecraft.inventory.Container.class);
                        player.openContainer = scenario.equals("closeNewWindow") ? second : player.inventoryContainer;
                        windows.when(() -> HeadlessContainerHelper.getOpenServerContainer(mc)).thenCallRealMethod();
                        windows.when(() -> HeadlessContainerHelper.isServerContainerOpen(mc)).thenCallRealMethod();
                        if (scenario.equals("closeChangedSlot")) bag.setInventorySlotContents(slot, cell.filled(liquid, 719));
                        if (scenario.equals("closeExtraLoss")) bag.setInventorySlotContents(16, null);
                        if (scenario.equals("closeOtherLink")) when(mc.getNetHandler()).thenReturn(mock(NetHandlerPlayClient.class));
                        if (beforePoll) {
                            assertEquals(ClickReceipts.Outcome.UNKNOWN, receipts.poll(link, player.openContainer, 0));
                            var recover = TaskManager.class.getDeclaredMethod("recoverAcceptedWindowLoss",
                                    Minecraft.class, ClickReceipts.class, String.class);
                            recover.setAccessible(true);
                            var engine = mock(NavigationEngine.class, RETURNS_DEEP_STUBS);
                            try (var nav = mockStatic(NavigationEngine.class)) {
                                nav.when(NavigationEngine::get).thenReturn(engine);
                                assertEquals(!missing, recover.invoke(tasks, mc, receipts, "closed"));
                            }
                            if (!missing) {
                                assertFalse(receipts.unsettled());
                                player.openContainer = second; // 下一刻玩家已经打开了别的箱子。
                            }
                        }
                        int sent = tx[0];
                        result = action.tick(mc);
                        assertFalse(action.tryReconcileWindowLoss(mc));
                        assertEquals(sent, tx[0]);
                        break;
                    }
                    if (reject) {
                        receipts.windowApplied(link, first, 3);
                        receipts.cursorApplied(link, first);
                    }
                    assertEquals(reject ? ClickReceipts.Outcome.RESYNCED : ClickReceipts.Outcome.CONFIRMED,
                            receipts.poll(link, first, 3));
                    receipts.reset();
                    if (!close && first.getSlot(6).getHasStack()) {
                        assertTrue(ItemStack.areItemStacksEqual(selected, first.getSlot(6).getStack()));
                        first.getSlot(6).putStack(null);
                        if (scenario.equals("extraLoss")) bag.setInventorySlotContents(16, null);
                    }
                }
            } finally {
                ClickReceipts.leaveDispatch();
                receipts.reset();
            }
            if (scenario.equals("cursor")) {
                assertSame(filler, bag.getItemStack().getItem());
                assertSame(first, player.openContainer);
                windows.verify(() -> HeadlessContainerHelper.requestPlayerHandoff(mc));
                verify(walks.constructed().get(0), never()).cancel(mc);
            } else assertNull(bag.getItemStack());
            assertEquals(1000, cell.getFluid(first.getSlot(5).getStack()).amount);
            assertEquals(1000, cell.getFluid(bag.mainInventory[14]).amount);
            assertNotNull(bag.mainInventory[15]);
            assertSame(slot == 12 ? oxygen : alloy, bag.mainInventory[slot == 12 ? 13 : 12]);
            if (close) {
                boolean complete = scenario.equals("closeBeforePoll") || scenario.equals("closeAfterPoll");
                assertEquals(complete ? DONE : partial ? RUNNING : FAILED, result, action.getFailureReason());
                var moved = PutItemAction.class.getDeclaredField("movedTotal");
                moved.setAccessible(true);
                assertEquals(complete || partial ? 1 : 0, moved.getInt(action));
                if (partial) {
                    assertEquals(1, bag.mainInventory[slot].stackSize);
                    assertEquals(RUNNING, action.tick(mc));
                    assertEquals(1, moved.getInt(action));
                }
                if (scenario.equals("closeNewWindow") || scenario.equals("closeBeforePoll")) assertSame(second, player.openContainer);
                assertEquals(partial ? 2 : 1, walks.constructed().size());
                verify(mc.playerController, never()).windowClick(eq(4), anyInt(), anyInt(), anyInt(), any());
                windows.verify(() -> HeadlessContainerHelper.closeServerContainerSafely(mc), never());
            } else if (sorted) {
                assertEquals(scenario.equals("hopper") ? DONE : FAILED, result, action.getFailureReason());
                assertEquals(2, tx[0]);
                assertNull(bag.mainInventory[slot]);
                assertNull(first.getSlot(6).getStack());
                assertEquals(1, walks.constructed().size());
            } else if (scenario.equals("unsynced")) {
                assertEquals(FAILED, result);
                assertEquals(2, walks.constructed().size());
                assertTrue(action.getFailureReason().contains("720 L"));
                verify(registry, never()).recordOpenStorageContainer(any(), any());
                verifyNoInteractions(mc.playerController);
            } else if (List.of("unknown", "merge", "stale", "lost", "lostFull", "syncRetry").contains(scenario)) {
                assertEquals(DONE, result, action.getFailureReason());
                verify(mc.playerController, never()).windowClick(eq(3), anyInt(), anyInt(), anyInt(), any());
                assertNull(bag.mainInventory[slot]);
                assertTrue(ItemStack.areItemStacksEqual(selected, second.getSlot(0).getStack()));
            } else if (scenario.equals("bothFull")) {
                assertEquals(FAILED, result);
                assertEquals(2, walks.constructed().size());
                assertTrue(ItemStack.areItemStacksEqual(selected, bag.mainInventory[slot]));
                assertTrue(action.getFailureReason().contains(far.toString()));
                verifyNoInteractions(mc.playerController);
            } else {
                assertEquals(FAILED, result, action.getFailureReason());
                assertNotNull(bag.mainInventory[slot]);
                assertNull(second.getSlot(0).getStack());
                assertEquals(1, walks.constructed().size());
                if (scenario.equals("afterClick"))
                    verify(mc.playerController, atLeastOnce()).windowClick(eq(3), anyInt(), anyInt(), anyInt(), any());
                else verifyNoInteractions(mc.playerController);
                if (scenario.equals("full")) {
                    assertTrue(action.getFailureReason().contains("bag[12]"));
                    assertTrue(action.getFailureReason().contains("molten.redalloy"));
                    assertTrue(action.getFailureReason().contains("720 L"));
                }
                assertTrue(action.getFailureReason().contains(near.toString()), action.getFailureReason());
            }
        }
    }
}
