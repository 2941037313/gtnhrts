package com.rtsbuilding.rtsbuilding.client.screen.culling;

import com.rtsbuilding.rtsbuilding.network.culling.C2SRtsRequestCullingStatePayload;
import com.rtsbuilding.rtsbuilding.network.culling.C2SRtsSaveCullingStatePayload;
import com.rtsbuilding.rtsbuilding.network.culling.RtsCullingBoxSnapshot;
import com.rtsbuilding.rtsbuilding.network.culling.S2CRtsCullingStatePayload;
import com.rtsbuilding.rtsbuilding.network.RtsPayloadRegistrar;
import net.minecraft.client.Minecraft;
import com.rtsbuilding.rtsbuilding.platform.math.EnumFacing;
import com.rtsbuilding.rtsbuilding.platform.math.BlockPos;
import com.rtsbuilding.rtsbuilding.platform.math.Vec3d;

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
     * Pure-client world/dimension guard: preserves all active culling boxes when reopening BuilderScreen
     * in the same world &amp; dimension, and clears stale boxes only when entering a different world or dimension.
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

    /** Legacy server-sync entry kept for compatibility; pure-client mode delegates to {@link #syncForCurrentWorld()}. */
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
        // Pure-client mode: keep culling volumes locally in memory per world/dimension (zero unsolicited server packets).
    }

    /** Fast single-volatile check for Angelica/Celeritas async chunk meshing threads. */
    public static boolean hasAnyActiveCulling() {
        RtsCullingManager manager = activeManager;
        return manager != null && manager.hasActiveCulling();
    }

    /** Zero-allocation block culling check for Angelica/Celeritas &amp; TESR rendering threads. */
    public static boolean shouldCull(int x, int y, int z) {
        RtsCullingManager manager = activeManager;
        return manager != null && manager.shouldCullWorldBlock(x, y, z);
    }

    /** Zero-allocation neighbor check so blocks bordering a culling box render their exposed cut faces. */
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
