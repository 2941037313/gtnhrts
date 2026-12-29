package com.rtsforeman.legacy.building.topdown.server.service.mining;

import com.rtsforeman.legacy.building.topdown.network.builder.S2CRtsBreakAnimationPayload;
import com.rtsforeman.legacy.building.topdown.network.builder.S2CRtsHarvestTierSkippedPayload;
import com.rtsforeman.legacy.building.topdown.network.builder.S2CRtsMineProgressPayload;
import com.rtsforeman.legacy.building.topdown.network.builder.S2CRtsUltimineProgressPayload;
import com.rtsforeman.legacy.building.topdown.server.network.RtsClientboundPackets;
import com.rtsforeman.legacy.building.topdown.server.storage.session.RtsStorageSession;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import net.minecraft.entity.player.EntityPlayerMP;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import net.minecraft.util.ChatComponentTranslation;

import java.util.ArrayList;
import java.util.List;

/** 采掘视觉反馈的版本适配边界。 */
public final class RtsMiningNetworkHelper {
    private RtsMiningNetworkHelper() { }
    public static void sendMineProgress(EntityPlayerMP player, BlockPos pos, int stage) {
        RtsClientboundPackets.sendToPlayer(player, new S2CRtsMineProgressPayload(pos, (byte) stage));
    }
    public static void sendBreakAnimation(EntityPlayerMP player, BlockPos pos, BlockState state, BlockState result) {
        if (player != null && pos != null) RtsClientboundPackets.sendToPlayer(player,
                new S2CRtsBreakAnimationPayload(pos.toImmutable(), state, result));
    }
    public static void sendUltimineProgress(EntityPlayerMP player, int processed, int total) {
        RtsClientboundPackets.sendToPlayer(player, new S2CRtsUltimineProgressPayload(processed, total));
    }
    public static void sendHarvestTierSkipped(EntityPlayerMP player, List<BlockPos> positions) {
        if (player == null || positions == null || positions.isEmpty()) return;
        int chunkSize = S2CRtsHarvestTierSkippedPayload.MAX_POSITIONS;
        for (int from = 0; from < positions.size(); from += chunkSize) {
            int to = Math.min(positions.size(), from + chunkSize);
            RtsClientboundPackets.sendToPlayer(player,
                    new S2CRtsHarvestTierSkippedPayload(
                            new ArrayList<BlockPos>(positions.subList(from, to))));
        }
    }
    public static void notifyHarvestTierLimit(EntityPlayerMP player, List<BlockPos> positions) {
        if (player == null || positions == null || positions.isEmpty()) return;
        com.rtsforeman.legacy.building.topdown.platform.chat.ChatMessages.sendStatus(player, new ChatComponentTranslation("message.rtsbuilding.plugin.harvest_tier_limited"), true);
        sendHarvestTierSkipped(player, positions);
    }
    public static void clearMineProgress(EntityPlayerMP player, BlockPos pos) {
        if (player == null || pos == null) return;
        com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(player.getServerForPlayer(), player.getEntityId(), pos, -1);
        sendMineProgress(player, pos, -1);
    }
    public static void sendUltimineBatchProgress(EntityPlayerMP player, RtsStorageSession session) {
        if (session.mining.ultimineProgressPos == null) return;
        int total = Math.max(1, session.mining.ultimineTotalTargets);
        int stage = Math.min(9, (int) (session.mining.ultimineBrokenTargets / (double) total * 10.0D));
        sendMineProgress(player, session.mining.ultimineProgressPos, stage);
    }
}
