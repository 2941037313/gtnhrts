package com.rtsforeman.legacy.building.topdown.client.screen.culling;

import com.rtsforeman.legacy.building.topdown.network.culling.C2SRtsRequestCullingStatePayload;
import com.rtsforeman.legacy.building.topdown.network.culling.C2SRtsSaveCullingStatePayload;
import com.rtsforeman.legacy.building.topdown.network.culling.RtsCullingBoxSnapshot;
import com.rtsforeman.legacy.building.topdown.network.culling.S2CRtsCullingStatePayload;
import com.rtsforeman.legacy.building.topdown.network.RtsPayloadRegistrar;
import net.minecraft.client.Minecraft;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 范围剔除的客户端全局状态桥。
 *
 * <p>Mixin 和世界渲染器不能持有 BuilderScreen 实例，因此通过这里查询当前
 * 打开的 RTS 页面。它只转发只读判断，不主动创建或修改剔除区域。
 */
public final class RtsCullingClientState {
    private static final RtsCullingManager PERSISTENT_MANAGER = new RtsCullingManager();
    // Angelica / Celeritas 在后台网格线程读取隐藏状态，必须安全发布当前管理器。
    private static volatile RtsCullingManager activeManager;
    private static int lastWorldIdentity = 0;
    private static int lastDimensionId = Integer.MIN_VALUE;

    private RtsCullingClientState() {
    }

    static {
        PERSISTENT_MANAGER.setStateChangeListener(RtsCullingClientState::saveCurrentWorldState);
    }

    public static RtsCullingManager persistentManager() {
        return PERSISTENT_MANAGER;
    }

    public static void setActiveManager(RtsCullingManager manager) {
        activeManager = manager;
        if (manager != null && manager.hasActiveCulling()) {
            manager.refreshWorldCullRendering();
        }
    }

    public static void clearActiveManager(RtsCullingManager manager) {
        if (activeManager == manager) {
            activeManager = null;
            // 先停止剔除，再按盒子范围重建网格，让普通视角立即恢复真实方块。
            if (manager != null && manager.hasActiveCulling()) {
                manager.refreshWorldCullRendering();
            }
        }
    }

    public static RtsCullingManager activeManager() {
        return activeManager;
    }

    /**
     * 切换服务器、存档或客户端世界时清空世界坐标状态，避免上一世界的剔除盒污染下一世界。
     */
    public static void resetForWorldChange() {
        activeManager = null;
        lastWorldIdentity = 0;
        lastDimensionId = Integer.MIN_VALUE;
        PERSISTENT_MANAGER.clearWorldState();
    }

    /**
     * 纯客户端世界/维度守卫：在同一世界与维度下重新打开 BuilderScreen 时保留所有活跃剔除盒，
     * 仅在进入不同世界或维度时清理失效的旧剔除盒。
     */
    public static void syncForCurrentWorld() {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.theWorld == null) {
            return;
        }
        int worldId = System.identityHashCode(minecraft.theWorld);
        int dimId = minecraft.theWorld.provider != null ? minecraft.theWorld.provider.dimensionId : 0;
        if (lastWorldIdentity != 0 && (worldId != lastWorldIdentity || dimId != lastDimensionId)) {
            PERSISTENT_MANAGER.clearWorldState();
        }
        lastWorldIdentity = worldId;
        lastDimensionId = dimId;
    }

    /** 为兼容性保留的旧版服务端同步入口；纯客户端模式下直接委托给 {@link #syncForCurrentWorld()}。 */
    public static void requestCurrentWorldState() {
        syncForCurrentWorld();
    }

    /** 应用服务端按玩家与维度返回的剔除记录。 */
    public static void applyCurrentWorldState(S2CRtsCullingStatePayload payload) {
        if (payload == null) {
            PERSISTENT_MANAGER.clearWorldState();
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        String currentDimension = minecraft.theWorld == null
                ? ""
                : Integer.toString(minecraft.theWorld.provider.dimensionId);
        if (!currentDimension.equals(payload.dimension())) {
            return;
        }
        List<RtsCullingBox> boxes = new ArrayList<RtsCullingBox>(payload.boxes().size());
        int id = 1;
        for (RtsCullingBoxSnapshot box : payload.boxes()) {
            boxes.add(new RtsCullingBox(id++, box.min(), box.max()));
        }
        PERSISTENT_MANAGER.replaceWorldState(boxes, payload.revealed());
    }

    private static void saveCurrentWorldState() {
        // 纯客户端模式：按世界/维度在本地内存中维护剔除区域（零额外服务端发包）。
    }

    /** 面向 Angelica/Celeritas 异步区块网格构建线程的单次 volatile 快速检查。 */
    public static boolean hasAnyActiveCulling() {
        RtsCullingManager manager = activeManager;
        return manager != null && manager.hasActiveCulling();
    }

    /** 面向 Angelica/Celeritas 与 TESR 渲染线程的零分配方块剔除检查。 */
    public static boolean shouldCull(int x, int y, int z) {
        RtsCullingManager manager = activeManager;
        return manager != null && manager.shouldCullWorldBlock(x, y, z);
    }

    /** 零分配邻格检查，使紧邻剔除盒边界的方块能够正常渲染暴露切面。 */
    public static boolean hasCulledNeighbor(int x, int y, int z) {
        RtsCullingManager manager = activeManager;
        return manager != null && manager.hasCulledNeighbor(x, y, z);
    }

    public static boolean shouldCull(BlockPos pos) {
        RtsCullingManager manager = activeManager;
        return manager != null && manager.shouldCullWorldBlock(pos);
    }

    public static void revealLikelyPlacement(BlockPos clickedPos, EnumFacing face) {
        if (activeManager == null) {
            return;
        }
        activeManager.revealWorldBlock(clickedPos);
        if (clickedPos != null && face != null) {
            activeManager.revealWorldBlock(clickedPos.offset(face));
        }
    }

    public static double distanceAfterCulledBlock(Vec3d origin, Vec3d direction, BlockPos pos, double maxDistance) {
        if (activeManager == null) {
            return -1.0D;
        }
        return activeManager.distanceAfterCulledBlock(origin, direction, pos, maxDistance);
    }
}
