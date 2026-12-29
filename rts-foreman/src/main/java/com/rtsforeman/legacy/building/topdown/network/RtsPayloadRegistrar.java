package com.rtsforeman.legacy.building.topdown.network;

import com.rtsforeman.legacy.building.topdown.BuildingModule;
import com.rtsforeman.legacy.building.topdown.network.builder.RtsWorkflowControlPackets;
import com.rtsforeman.legacy.building.topdown.network.builder.RtsPlacementControlPackets;
import com.rtsforeman.legacy.building.topdown.network.blueprint.BlueprintPayloadRegistrar;
import com.rtsforeman.legacy.building.topdown.network.camera.RtsCameraPackets;
import com.rtsforeman.legacy.building.topdown.network.storage.RtsStoragePackets;
import com.rtsforeman.legacy.building.topdown.network.builder.RtsActionControlPackets;
import com.rtsforeman.legacy.building.topdown.network.builder.RtsMiningPackets1122;
import com.rtsforeman.legacy.building.topdown.network.builder.RtsPlacementActionPackets1122;
import com.rtsforeman.legacy.building.topdown.network.builder.RtsBlockActionSoundPackets1122;
import com.rtsforeman.legacy.building.topdown.network.builder.RtsBuilderSyncPackets1122;
import com.rtsforeman.legacy.building.topdown.network.pathfinding.RtsPathfindingPackets;
import com.rtsforeman.legacy.building.topdown.network.plugin.RtsPluginPackets;
import com.rtsforeman.legacy.building.topdown.network.craft.RtsCraftPackets;
import com.rtsforeman.legacy.building.topdown.network.culling.RtsCullingPackets;
import com.rtsforeman.legacy.building.topdown.network.feedback.RtsFeedbackPackets;
import com.rtsforeman.legacy.building.topdown.network.progression.RtsProgressionPackets;
import net.minecraft.entity.player.EntityPlayerMP;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;

import java.util.BitSet;

/**
 * 1.12.2 网络协议的唯一入口。
 *
 * <p>本类只负责通道生命周期、稳定 discriminator 和发送；各业务域继续拥有自己的
 * 消息字段与处理语义。显式编号是协议的一部分，后续迁移不得因为调整注册顺序而重排
 * 已发布编号。</p>
 */
public final class RtsPayloadRegistrar {
    public static final String PROTOCOL_VERSION = "1";
    private static final String CHANNEL_NAME = BuildingModule.MODID;
    private static SimpleNetworkWrapper channel;
    private static final BitSet REGISTERED_IDS = new BitSet(256);
    private static volatile boolean initialized;

    private RtsPayloadRegistrar() {
    }

    public static boolean isInitialized() {
        return initialized;
    }

    /** 必须在 Forge pre-init/init 的公共侧入口调用一次。 */
    public static synchronized void register() {
        if (initialized) {
            return;
        }
        if (channel == null) {
            channel = NetworkRegistry.INSTANCE.newSimpleChannel(CHANNEL_NAME);
        }
        RtsCameraPackets.register();
        RtsFeedbackPackets.register();
        RtsProgressionPackets.register();
        RtsBuilderSyncPackets1122.register();
        RtsCullingPackets.register();
        RtsWorkflowControlPackets.register();
        RtsPlacementControlPackets.register();
        BlueprintPayloadRegistrar.register();
        RtsStoragePackets.register();
        RtsActionControlPackets.register();
        RtsPathfindingPackets.register();
        RtsMiningPackets1122.register();
        RtsPlacementActionPackets1122.register();
        RtsBlockActionSoundPackets1122.register();
        RtsPluginPackets.register();
        RtsCraftPackets.register();
        initialized = true;
    }

    public static synchronized <REQ extends IMessage, REPLY extends IMessage> void registerMessage(
            int discriminator,
            Class<? extends IMessageHandler<REQ, REPLY>> handler,
            Class<REQ> message,
            Side receiveSide) {
        if (discriminator < 0 || discriminator > 255) {
            throw new IllegalArgumentException("Packet discriminator out of range: " + discriminator);
        }
        if (REGISTERED_IDS.get(discriminator)) {
            throw new IllegalStateException("Duplicate packet discriminator: " + discriminator);
        }
        if (channel == null) {
            channel = NetworkRegistry.INSTANCE.newSimpleChannel(CHANNEL_NAME);
        }
        channel.registerMessage(handler, message, discriminator, receiveSide);
        REGISTERED_IDS.set(discriminator);
    }

    public static void sendToServer(IMessage message) {
        // 纯客户端模式（BuildingModule 注册零自定义服务端通道）：安全执行空操作。
        if (!initialized || channel == null || message == null) {
            return;
        }
        channel.sendToServer(message);
    }

    public static void sendToPlayer(EntityPlayerMP player, IMessage message) {
        if (!initialized || channel == null || message == null) {
            return;
        }
        if (player == null) {
            throw new IllegalArgumentException("player");
        }
        channel.sendTo(message, player);
    }

    public static SimpleNetworkWrapper channel() {
        requireInitialized();
        return channel;
    }

    private static void requireInitialized() {
        if (!initialized || channel == null) {
            throw new IllegalStateException("RTS network channel has not been registered");
        }
    }
}
