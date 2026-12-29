package com.rtsforeman.legacy.building.topdown.network.builder;

import com.rtsforeman.legacy.building.topdown.network.ClientPayloadDispatcher;
import com.rtsforeman.legacy.building.topdown.network.RtsPayloadRegistrar;
import cpw.mods.fml.relauncher.Side;

/** 注册服务端向操作玩家回放方块音色的客户端消息。 */
public final class RtsBlockActionSoundPackets1122 {
    private RtsBlockActionSoundPackets1122() {
    }

    public static void register() {
        RtsPayloadRegistrar.registerMessage(165, ClientPayloadDispatcher.BlockActionSoundHandler.class,
                S2CRtsBlockActionSoundPayload.class, Side.CLIENT);
    }
}
