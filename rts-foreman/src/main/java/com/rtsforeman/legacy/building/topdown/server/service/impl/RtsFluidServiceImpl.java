package com.rtsforeman.legacy.building.topdown.server.service.impl;

import com.rtsforeman.legacy.building.topdown.server.camera.RtsCameraManager;
import com.rtsforeman.legacy.building.topdown.server.progression.RtsFeature;
import com.rtsforeman.legacy.building.topdown.server.progression.RtsProgressionManager;
import com.rtsforeman.legacy.building.topdown.server.service.ServiceRegistry;
import com.rtsforeman.legacy.building.topdown.server.service.api.FluidService;
import com.rtsforeman.legacy.building.topdown.server.service.transfer.RtsFluidTransferGateImpl;
import com.rtsforeman.legacy.building.topdown.server.storage.FluidTransferGate;
import com.rtsforeman.legacy.building.topdown.server.storage.RtsStorageFluids;
import com.rtsforeman.legacy.building.topdown.server.storage.model.LinkedFluidHandler;
import com.rtsforeman.legacy.building.topdown.server.storage.model.LinkedHandler;
import com.rtsforeman.legacy.building.topdown.server.storage.resolver.RtsLinkedStorageResolver;
import com.rtsforeman.legacy.building.topdown.server.storage.session.RtsStorageSession;
import net.minecraft.entity.player.EntityPlayerMP;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import net.minecraft.world.WorldServer;
import com.rtsforeman.legacy.building.topdown.platform.storage.IItemHandler;

import java.util.List;

/**
 * {@link FluidService} 的默认实现——处理远程流体抽取和放置操作。
 *
 * <p>该实现类协调多个系统组件：
 * <ul>
 *   <li>由 {@link RtsStorageFluids} 执行容器模拟/执行、真实余物回收和世界放置；</li>
 *   <li>由 {@link RtsLinkedStorageResolver} 解析具有正确提取/插入权限的物品与流体处理器；</li>
 *   <li>在进入底层前统一检查进度、相机、区块、世界修改权限和操作距离。</li>
 * </ul>
 *
 * <p>本类不自行重做 Forge 流体能力操作，避免服务层丢失容器 metadata/NBT 或模拟结果；
 * 成功修改后统一交给服务操作模板刷新缓存与储存页面。
 */
public final class RtsFluidServiceImpl implements FluidService {

    private final ServiceRegistry registry = ServiceRegistry.getInstance();
    private final FluidTransferGate fluidTransferGate = new RtsFluidTransferGateImpl();

    @Override
    public void storeFluidFromContainer(EntityPlayerMP player, byte sourceType, byte toolSlot, String itemId) {
        if (!RtsProgressionManager.canUse(player, RtsFeature.FLUID_HANDLING)) {
            return;
        }
        RtsStorageSession session = registry.session().getOrCreate(player);
        if (!RtsCameraManager.isActive(player)) {
            return;
        }
        RtsLinkedStorageResolver.sanitizeSessionDimension(player, session);

        List<LinkedHandler> activeItemHandlers = RtsLinkedStorageResolver.resolveLinkedHandlers(player, session);
        List<LinkedFluidHandler> activeFluidHandlers = RtsLinkedStorageResolver.resolveLinkedFluidHandlers(player, session);
        List<IItemHandler> extractItemHandlers = RtsLinkedStorageResolver.itemHandlersForExtract(activeItemHandlers);
        List<IItemHandler> insertItemHandlers = RtsLinkedStorageResolver.itemHandlersForInsert(activeItemHandlers);

        boolean changed = RtsStorageFluids.storeFluidFromContainer(
                fluidTransferGate,
                player,
                session,
                extractItemHandlers,
                insertItemHandlers,
                activeFluidHandlers,
                sourceType,
                toolSlot,
                itemId);
        if (changed) {
            registry.serviceOp().afterModification(player, session);
        }
    }

    @Override
    public void placeFluid(EntityPlayerMP player, BlockPos clickedPos, EnumFacing face,
                           double hitX, double hitY, double hitZ, boolean forcePlace, String fluidId,
                           double rayOriginX, double rayOriginY, double rayOriginZ,
                           double rayDirX, double rayDirY, double rayDirZ) {
        if (!RtsProgressionManager.canUse(player, RtsFeature.FLUID_HANDLING)) {
            return;
        }
        RtsStorageSession session = registry.session().getIfPresent(player);
        if (session == null || !canAccessFluidPlacementTarget(player, clickedPos)) {
            return;
        }
        RtsLinkedStorageResolver.sanitizeSessionDimension(player, session);
        List<LinkedFluidHandler> activeFluidHandlers = RtsLinkedStorageResolver.resolveLinkedFluidHandlers(player, session);
        if (RtsStorageFluids.placeFluid(player, session, activeFluidHandlers, clickedPos, face, hitX, hitY, hitZ, fluidId)) {
            registry.serviceOp().afterModification(player, session);
        }
    }

    // ────────────────────────────────────────────────────────────────
    //  内部辅助方法
    // ────────────────────────────────────────────────────────────────

    private boolean canAccessFluidPlacementTarget(EntityPlayerMP player, BlockPos pos) {
        if (!RtsCameraManager.isActive(player) || pos == null) {
            return false;
        }
        WorldServer level = player.getServerForPlayer();
        if (!com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.isBlockLoaded(level, pos)) {
            return false;
        }
        if (com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.isBlockModifiable(level, player, pos)
                && RtsCameraManager.isWithinActionRange(player, pos)) {
            return true;
        }
        if (!com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.isAirBlock(level, pos)) {
            return false;
        }
        BlockPos below = pos.down();
        if (!com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.isBlockLoaded(level, below)) {
            return false;
        }
        return com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.isBlockModifiable(level, player, below)
                && RtsCameraManager.isWithinActionRange(player, pos);
    }
}
