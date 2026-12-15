package com.gtnhrts.building.topdown.client.input;


import com.gtnhrts.building.topdown.BuildingModule;
import com.gtnhrts.building.topdown.client.bootstrap.ClientKeyMappings;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.network.RtsClientPacketGateway;
import com.gtnhrts.building.topdown.client.pathfinding.RtsClientPathfinding;
import com.gtnhrts.building.topdown.client.rendering.animation.ClientFakeAirBlocks;
import net.minecraft.client.Minecraft;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;

public final class ClientInputHandler {
    private static boolean toggleKeyWasDown = false;
    private static int toggleCooldownTicks = 0;


    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            ClientRtsController.get().preTick();
            RtsClientPathfinding.tickPre();
            return;
        }
        // 蓝图逐批读取世界，关闭界面后也要继续保存，每个逻辑刻只执行一次。
        com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintPanel.onClientTick();
        ClientFakeAirBlocks.tick();
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.thePlayer == null) {
            toggleKeyWasDown = false;
            toggleCooldownTicks = 0;
            ClientRtsController.get().tick();
            return;
        }

        if (toggleCooldownTicks > 0) {
            toggleCooldownTicks--;
        }

        boolean toggleKeyDown = ClientKeyMappings.TOGGLE_RTS.getIsKeyPressed();
        if (!toggleKeyDown && toggleKeyWasDown && toggleCooldownTicks == 0) {
            RtsClientPacketGateway.sendToggleCamera(ClientRtsController.get().isStartCameraAtPlayerHead());
            toggleCooldownTicks = 6;
        }
        toggleKeyWasDown = toggleKeyDown;

        ClientRtsController.get().tick();
    }
}
