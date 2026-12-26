package com.gtnhrts.building.topdown.platform.server;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.network.play.server.S30PacketWindowItems;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;

/** 单人游戏的原版容器同步。只记会话身份和窗口特征，服务端不会读取客户端的玩家或槽位。 */
public final class LocalWindowSync {
    private final Object session;
    private final UUID owner;
    private final int dimension, entityId, windowId, slots;
    private final Class<?> type;

    public LocalWindowSync(Object session, EntityPlayer player, Container window) {
        this.session = session;
        owner = player.getUniqueID();
        dimension = player.dimension;
        entityId = player.getEntityId();
        type = window.getClass();
        windowId = window.windowId;
        slots = window.inventorySlots.size();
    }

    public int windowId() { return windowId; }

    public static boolean isLocal(NetworkManager connection) {
        return connection != null && connection.isChannelOpen() && connection.isLocalChannel();
    }

    public boolean matches(Object session, EntityPlayer player, Container window) {
        return this.session == session && player != null && !player.isDead && owner != null
                && owner.equals(player.getUniqueID()) && player.dimension == dimension && player.getEntityId() == entityId
                && window != null && player.openContainer == window && window != player.inventoryContainer
                && windowId > 0 && window.windowId == windowId && window.getClass() == type
                && window.inventorySlots.size() == slots;
    }

    /** 仅在服务端 tick 调用。先登记本次原版回包的身份，若请求已撤销就不发包。 */
    public boolean send(BiPredicate<S30PacketWindowItems, S2FPacketSetSlot> register) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server != session || server.isDedicatedServer()) return false;
        EntityPlayerMP player = ServerCompat.getPlayerList(server).getPlayerByUUID(owner);
        if (player == null || player.playerNetServerHandler == null
                || !isLocal(player.playerNetServerHandler.func_147362_b())) return false;
        Container open = player.openContainer;
        if (!matches(server, player, open) || !open.canInteractWith(player)) return false;
        List<ItemStack> inventory = open.getInventory();
        if (inventory.size() != slots) return false;
        // 与 EntityPlayerMP.sendContainerToPlayer 相同的两包。LocalChannel 原样传递对象，
        // 收包方由此能区分本次窗口同步和相同窗口号的旧回包。
        S30PacketWindowItems contents = new S30PacketWindowItems(windowId, inventory);
        S2FPacketSetSlot cursor = new S2FPacketSetSlot(-1, -1, player.inventory.getItemStack());
        if (!register.test(contents, cursor)) return false;
        player.playerNetServerHandler.sendPacket(contents);
        player.playerNetServerHandler.sendPacket(cursor);
        return true;
    }
}
