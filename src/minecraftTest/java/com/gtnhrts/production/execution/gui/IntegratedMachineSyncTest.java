package com.gtnhrts.production.execution.gui;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.IntegratedMachineSync;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.network.play.server.S30PacketWindowItems;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedPlayerList;
import net.minecraft.server.integrated.IntegratedServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.gtnhrts.interaction.window.IntegratedMachineSync.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IntegratedMachineSyncTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final IntegratedServer server = mock(IntegratedServer.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final NetHandlerPlayServer handler = mock(NetHandlerPlayServer.class);
    private final EntityClientPlayerMP client = mock(EntityClientPlayerMP.class);
    private final EntityPlayerMP player = mock(EntityPlayerMP.class);
    private final NetworkManager local = mock(NetworkManager.class);
    private final MockedStatic<MinecraftServer> current = mockStatic(MinecraftServer.class);
    private final IntegratedMachineSync listener = new IntegratedMachineSync();
    private final ContainerChest window = chest(new InventoryPlayer(client));
    private final ContainerChest source = chest(new InventoryPlayer(player));
    private final List<Packet> sent = new ArrayList<>();
    private IntegratedMachineSync.Request request;

    private static ContainerChest chest(InventoryPlayer inventory) {
        inventory.player.inventory = inventory;
        var result = new ContainerChest(inventory, new InventoryBasic("machine", false, 9));
        result.windowId = 42;
        return result;
    }

    @BeforeEach void connect() {
        ClickReceipts.live().reset();
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = client;
        client.openContainer = window;
        player.openContainer = source;
        player.playerNetServerHandler = handler;
        when(mc.isIntegratedServerRunning()).thenReturn(true);
        when(mc.getIntegratedServer()).thenReturn(server);
        current.when(MinecraftServer::getServer).thenReturn(server);
        when(mc.getNetHandler()).thenReturn(link);
        when(link.getNetworkManager()).thenReturn(local);
        when(local.isLocalChannel()).thenReturn(true);
        when(local.isChannelOpen()).thenReturn(true);
        when(local.getNetHandler()).thenReturn(link);
        when(handler.func_147362_b()).thenReturn(local);
        UUID uuid = UUID.randomUUID();
        when(client.getUniqueID()).thenReturn(uuid);
        when(player.getUniqueID()).thenReturn(uuid);
        var players = new IntegratedPlayerList(server);
        players.playerEntityList.add(player);
        when(server.getConfigurationManager()).thenReturn(players);
        doAnswer(call -> {
            sent.add(call.getArgument(0));
            return null;
        }).when(handler).sendPacket(any(Packet.class));
        request = IntegratedMachineSync.request(mc, window);
        assertNotNull(request);
    }

    @AfterEach void close() {
        current.close();
        if (request != null) request.cancel();
    }

    private void serverTick() {
        listener.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.END));
    }

    @Test void refreshesTheRealThreePlusOneOnlyOnceAndWaitsForBothPackets() {
        Item rod = new Item();
        window.getSlot(0).putStack(new ItemStack(rod, 4));
        source.getSlot(0).putStack(new ItemStack(rod, 3));
        player.inventory.setItemStack(new ItemStack(rod, 1));
        assertEquals(WAITING, request.poll(mc));
        listener.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
        assertTrue(sent.isEmpty());
        serverTick();
        serverTick();
        assertEquals(2, sent.size());
        var full = assertInstanceOf(S30PacketWindowItems.class, sent.get(0));
        var cursor = assertInstanceOf(S2FPacketSetSlot.class, sent.get(1));
        assertEquals(42, full.func_148911_c());
        assertEquals(-1, cursor.func_149175_c());
        assertEquals(-1, cursor.func_149173_d());
        assertEquals(4, window.getSlot(0).getStack().stackSize);
        assertNull(client.inventory.getItemStack(), "sending by itself must not rewrite the client");
        assertEquals(WAITING, request.poll(mc));
        window.putStacksInSlots(full.func_148910_d());
        IntegratedMachineSync.windowApplied(link, window, 42, full);
        assertEquals(WAITING, request.poll(mc));
        client.inventory.setItemStack(cursor.func_149174_e());
        IntegratedMachineSync.cursorApplied(link, window, cursor);
        assertEquals(APPLIED, request.poll(mc));
        assertEquals(INVALID, request.poll(mc));
        assertEquals(3, window.getSlot(0).getStack().stackSize);
        assertEquals(1, client.inventory.getItemStack().stackSize);
        assertEquals(3, source.getSlot(0).getStack().stackSize);
        assertEquals(1, player.inventory.getItemStack().stackSize);
        assertNotSame(client.inventory.getItemStack(), player.inventory.getItemStack());
    }

    @Test void anOldPairFromTheSameWindowCannotConfirmANewRequest() {
        serverTick();
        var previous = request;
        request = IntegratedMachineSync.request(mc, window);
        serverTick();
        assertEquals(INVALID, previous.poll(mc));
        IntegratedMachineSync.windowApplied(link, window, 42, (S30PacketWindowItems) sent.get(0));
        IntegratedMachineSync.cursorApplied(link, window, (S2FPacketSetSlot) sent.get(1));
        assertEquals(WAITING, request.poll(mc));
        IntegratedMachineSync.windowApplied(link, window, 42, (S30PacketWindowItems) sent.get(2));
        IntegratedMachineSync.cursorApplied(link, window, (S2FPacketSetSlot) sent.get(1));
        assertEquals(WAITING, request.poll(mc));
        IntegratedMachineSync.cursorApplied(link, window, (S2FPacketSetSlot) sent.get(3));
        assertEquals(APPLIED, request.poll(mc));
    }

    @ParameterizedTest @ValueSource(strings = {"server", "uuid", "entity", "dimension", "slots", "class",
            "number", "network", "dedicated", "closed", "denied", "cancel", "timeout", "disconnect"})
    void noRefreshAfterTheTargetChanges(String change) {
        switch (change) {
            case "server" -> {
                var replacement = mock(IntegratedServer.class);
                current.when(MinecraftServer::getServer).thenReturn(replacement);
            }
            case "dedicated" -> when(server.isDedicatedServer()).thenReturn(true);
            case "closed" -> when(local.isChannelOpen()).thenReturn(false);
            case "denied" -> {
                player.openContainer = new ContainerChest(player.inventory, new InventoryBasic("machine", false, 9) {
                    @Override public boolean isUseableByPlayer(EntityPlayer player) { return false; }
                });
                player.openContainer.windowId = 42;
            }
            case "uuid" -> when(player.getUniqueID()).thenReturn(UUID.randomUUID());
            case "entity" -> when(player.getEntityId()).thenReturn(123);
            case "dimension" -> player.dimension++;
            case "slots" -> source.inventorySlots.remove(0);
            case "class" -> {
                player.openContainer = new ContainerChest(player.inventory, new InventoryBasic("other", false, 9)) {};
                player.openContainer.windowId = 42;
            }
            case "number" -> source.windowId++;
            case "network" -> when(local.isLocalChannel()).thenReturn(false);
            case "cancel" -> request.cancel();
            case "timeout" -> {
                for (int i = 0; i < ClickReceipts.TIMEOUT; i++) assertEquals(WAITING, request.poll(mc));
                assertEquals(INVALID, request.poll(mc));
            }
            case "disconnect" -> {
                when(local.getNetHandler()).thenReturn(null);
                listener.onDisconnect(new FMLNetworkEvent.ClientDisconnectionFromServerEvent(local));
            }
        }
        serverTick();
        assertTrue(sent.isEmpty());
        assertEquals(INVALID, request.poll(mc));
    }

    @ParameterizedTest @ValueSource(strings = {"window", "order", "reopened", "link", "world"})
    void onlyAnOrderedReplyInTheOriginalWindowCanAuthorizeRecovery(String change) {
        serverTick();
        var full = (S30PacketWindowItems) sent.get(0);
        var cursor = (S2FPacketSetSlot) sent.get(1);
        if ("order".equals(change)) IntegratedMachineSync.cursorApplied(link, window, cursor);
        IntegratedMachineSync.windowApplied(link, window, "window".equals(change) ? 43 : 42, full);
        IntegratedMachineSync.cursorApplied("link".equals(change) ? new Object() : link, window, cursor);
        if ("reopened".equals(change)) client.openContainer = chest(client.inventory);
        if ("world".equals(change)) mc.theWorld = mock(WorldClient.class);
        assertEquals(INVALID, request.poll(mc));
    }

    @Test void aRemoteClientCannotRequestLocalInventory() {
        request.cancel();
        when(mc.isIntegratedServerRunning()).thenReturn(false);
        assertNull(IntegratedMachineSync.request(mc, window));
        serverTick();
        assertTrue(sent.isEmpty());
    }
}
