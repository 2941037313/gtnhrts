package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.InteractionHost;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.event.GuiOpenEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BackgroundContainerTest {
    // Forge normally injects isCancelable at class load, outside the plain test JVM.
    private static GuiOpenEvent opening(GuiContainer gui) {
        return new GuiOpenEvent(gui) {
            @Override public boolean isCancelable() { return true; }
        };
    }

    @Test void leavingRtsAndRequestingInventoryDoesNotTearDownAnActiveTransfer() {
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer = mock(Container.class);
        var jobs = mock(TaskManager.class);
        when(jobs.isAutoControlActive()).thenReturn(true);
        when(jobs.isContainerAutomationActive()).thenReturn(true);
        InteractionHost.bind(CommanderInteractionHost.INSTANCE);
        try (var games = mockStatic(Minecraft.class); var tasks = mockStatic(TaskManager.class)) {
            games.when(Minecraft::getMinecraft).thenReturn(mc);
            tasks.when(TaskManager::get).thenReturn(jobs);
            var hidden = mock(GuiContainer.class);
            var real = hidden.inventorySlots = mock(Container.class);
            real.windowId = 6;
            HeadlessContainerHelper.markAutoContainerOpenRequested();
            var open = opening(hidden);
            HeadlessContainerHelper.get().onGuiOpen(open);
            assertTrue(open.isCanceled());
            var held = new ItemStack(new Item());
            mc.thePlayer.inventory.setItemStack(held);
            assertTrue(HeadlessContainerHelper.transferringOnClose(mc));
            when(jobs.isContainerAutomationActive()).thenReturn(false);
            assertFalse(HeadlessContainerHelper.transferringOnClose(mc));
            when(jobs.isContainerAutomationActive()).thenReturn(true);
            HeadlessContainerHelper.onBuilderScreenClosed(mc);
            assertSame(real, mc.thePlayer.openContainer);
            assertSame(held, mc.thePlayer.inventory.getItemStack());
            assertFalse(HeadlessContainerHelper.isPlayerOwnedWindow(mc));
            var dummy = mc.thePlayer.openContainer = mock(Container.class);
            HeadlessContainerHelper.restoreAfterRtsInit(mc, real, dummy);
            assertSame(real, mc.thePlayer.openContainer);
            var inventory = mock(GuiInventory.class);
            var request = opening(inventory);
            HeadlessContainerHelper.get().onGuiOpen(request);
            assertTrue(request.isCanceled());
            mc.thePlayer.inventory.setItemStack(null);
            assertFalse(HeadlessContainerHelper.transferringOnClose(mc));
            HeadlessContainerHelper.onBuilderScreenClosed(mc);
            HeadlessContainerHelper.tickInventoryRequest(mc);
            verify(mc, never()).displayGuiScreen(inventory);
            verify(hidden, never()).onGuiClosed();
            assertFalse(HeadlessContainerHelper.readyForResupply(mc));
            assertTrue(HeadlessContainerHelper.readyForResupply(mc));
            HeadlessContainerHelper.tickInventoryRequest(mc);
            HeadlessContainerHelper.tickInventoryRequest(mc);
            verify(mc).displayGuiScreen(inventory);
            assertSame(mc.thePlayer.inventoryContainer, mc.thePlayer.openContainer);
        } finally {
            HeadlessContainerHelper.tickInventoryRequest(null);
            HeadlessContainerHelper.closeServerContainerSafely(null);
            InteractionHost.reset();
        }
    }

    @Test void resupplyWaitsForThePlayerToFinishWithoutTouchingTheCursor() {
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer = mock(Container.class);
        mc.currentScreen = mock(GuiInventory.class);
        var held = new ItemStack(new Item());
        mc.thePlayer.inventory.setItemStack(held);
        assertFalse(HeadlessContainerHelper.readyForResupply(mc));
        assertSame(held, mc.thePlayer.inventory.getItemStack());
        mc.thePlayer.inventory.setItemStack(null);
        assertFalse(HeadlessContainerHelper.readyForResupply(mc));
        mc.currentScreen = null;
        assertTrue(HeadlessContainerHelper.readyForResupply(mc));
        verify(mc.thePlayer, never()).closeScreen();
    }
}
