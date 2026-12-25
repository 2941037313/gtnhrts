package com.gtnhrts.compat;

import net.minecraft.client.Minecraft;
import serverutils.client.gui.GuiClaimedChunks;
import serverutils.integration.navigator.ClaimsLayerManager;
import serverutils.lib.gui.GuiWrapper;
import serverutils.net.MessageNavigatorUpdate;

/** 只有两个可选模组均存在时才加载。使用其原生地图与查询节流，不修改认领、强加载或权限。 */
final class ServerUtilitiesClient {
    static void open() {
        GuiClaimedChunks.instance = new GuiClaimedChunks();
        GuiClaimedChunks.instance.openGui();
    }

    static boolean editing(Minecraft mc) {
        return mc.currentScreen instanceof GuiWrapper wrapper && wrapper.getGui() instanceof GuiClaimedChunks;
    }

    static void refresh(ClaimSync.Window view) {
        ClaimsLayerManager.INSTANCE.onUpdatePre(view.x() - view.radius(), view.x() + view.radius(),
                view.z() - view.radius(), view.z() + view.radius());
    }

    static void read(Object message, ClaimSync.Snapshot reply) {
        // 原生 15×15 认领窗口只提供队伍颜色及盟友标记，Navigator 同步才有实际成员身份。
        for (var team : ((MessageNavigatorUpdate) message).teams.values()) {
            if (!team.isMember) continue;
            for (var pos : team.chunkPos.keySet()) reply.include(team.isMember, pos.dim, pos.posX, pos.posZ);
        }
    }
}
