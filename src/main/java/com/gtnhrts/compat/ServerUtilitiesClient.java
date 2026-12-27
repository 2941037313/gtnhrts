package com.gtnhrts.compat;

import net.minecraft.client.Minecraft;
import serverutils.client.gui.GuiClaimedChunks;
import serverutils.lib.gui.GuiWrapper;
import serverutils.net.MessageClaimedChunksRequest;
import serverutils.net.MessageClaimedChunksUpdate;
import serverutils.net.MessageNavigatorRequest;
import serverutils.net.MessageNavigatorUpdate;

/** 只在安装 ServerUtilities 后加载。查询和答复都属于它自己的领地通道。 */
final class ServerUtilitiesClient {
    static boolean editing(Minecraft mc) {
        return mc.currentScreen instanceof GuiWrapper wrapper && wrapper.getGui() instanceof GuiClaimedChunks;
    }

    static void refresh(ClaimSync.Window view) {
        // 没有接收钩子时不能发起查询。原版收包会无条件调用可选的地图类。
        if (!ServerUtilitiesClaims.Hooked.class.isAssignableFrom(MessageNavigatorRequest.class)
                || !ServerUtilitiesClaims.Hooked.class.isAssignableFrom(MessageNavigatorUpdate.class)) {
            throw new IllegalStateException("ServerUtilities claim hooks are unavailable");
        }
        new MessageNavigatorRequest(view.x() - view.radius(), view.x() + view.radius(),
                view.z() - view.radius(), view.z() + view.radius()).sendToServer();
    }

    static void requestMarker(int id) {
        if (!ServerUtilitiesClaims.Hooked.class.isAssignableFrom(MessageClaimedChunksUpdate.class))
            throw new IllegalStateException("ServerUtilities claim synchronization hook is unavailable");
        new MessageClaimedChunksRequest(ClaimSync.MARKER_X, id).sendToServer();
    }

    static void read(Object message, ClaimSync.Snapshot reply) {
        // 普通认领窗口没有填写 isMember。盟友也不能当成本队授权。
        for (var team : ((MessageNavigatorUpdate) message).teams.values()) {
            if (!team.isMember) continue;
            for (var pos : team.chunkPos.keySet()) reply.include(team.isMember, pos.dim, pos.posX, pos.posZ);
        }
    }
}
