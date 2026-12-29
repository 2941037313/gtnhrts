package com.rtsforeman.legacy.building.topdown.client.input;


import com.rtsforeman.legacy.building.topdown.BuildingModule;
import com.rtsforeman.legacy.LegacyShell;
import com.rtsforeman.legacy.building.topdown.client.bootstrap.ClientKeyMappings;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.network.RtsClientPacketGateway;
import com.rtsforeman.legacy.building.topdown.client.pathfinding.RtsClientPathfinding;
import com.rtsforeman.legacy.building.topdown.client.rendering.animation.ClientFakeAirBlocks;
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
        if (!LegacyShell.OLD_TOPDOWN_CAMERA) {
            // S1 屏蔽: G 键不再进入旧俯视 RTS 模式；旧相机 preTick/tick 与旧寻路 tickPre 一并停用。
            // 只保留蓝图批处理 / 假空气方块这些与本开关无关的收尾。
            if (event.phase == TickEvent.Phase.END) {
                com.rtsforeman.legacy.building.topdown.client.screen.blueprint.BlueprintPanel.onClientTick();
                ClientFakeAirBlocks.tick();
            }
            toggleKeyWasDown = false;
            toggleCooldownTicks = 0;
            return;
        }
        if (event.phase == TickEvent.Phase.START) {
            ClientRtsController.get().preTick();
            RtsClientPathfinding.tickPre();
            return;
        }
        // 蓝图逐批读取世界，关闭界面后也要继续保存，每个逻辑刻只执行一次。
        com.rtsforeman.legacy.building.topdown.client.screen.blueprint.BlueprintPanel.onClientTick();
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
