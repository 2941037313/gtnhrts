package com.rtsforeman.legacy.building.topdown.client.service;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.building.topdown.client.network.RtsClientPacketGateway;
import com.rtsforeman.legacy.building.topdown.client.plugin.RtsClientPluginCatalog;
import com.rtsforeman.legacy.building.topdown.client.record.AreaMineBounds;
import com.rtsforeman.legacy.building.topdown.client.screen.ultimine.AreaMineShape;
import com.rtsforeman.legacy.building.topdown.Config;
import com.rtsforeman.legacy.building.topdown.common.shape.model.AreaShape;
import com.rtsforeman.legacy.building.topdown.common.shape.model.ShapeFillMode;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import net.minecraft.util.ResourceLocation;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries;

import java.util.List;

public final class MiningOperationService {

    // =========================================================================
    //  常量
    // =========================================================================

    private static final int RTS_MINE_RENDER_ID = 0x525453;

    /** 区域挖掘阶段：未激活 */
    public static final int AREA_MINE_PHASE_NONE = 0;
    /** 区域挖掘阶段：等待第二次点击以确定底面矩形 */
    public static final int AREA_MINE_PHASE_NEED_SECOND = 1;
    /** 区域挖掘阶段：等待滚轮调整高度并确认执行 */
    public static final int AREA_MINE_PHASE_NEED_HEIGHT = 2;
    /** 兼容旧配置的默认单轴上限。实际范围会优先读取服务端配置同步值。 */
    public static final int AREA_MINE_MAX_SIZE = 36;

    // =========================================================================
    //  挖掘状态字段
    // =========================================================================

    /** 当前正在挖掘的方块坐标 */
    private BlockPos activeMinePos;
    /** 当前正在挖掘的方块朝向面 */
    private int activeMineFace = -1;
    /** 当前挖掘操作使用的快捷栏工具槽位 */
    private int activeMineToolSlot;

    /** 方块破坏裂纹渲染进度所在坐标 */
    private BlockPos mineRenderPos;
    /** 方块破坏裂纹渲染进度阶段（0-9） */
    private int mineRenderStage = -1;

    /** 最近一次完成挖掘进度的坐标（用于完成动画） */
    private BlockPos mineProgressCompletedPos;
    /** 最近一次完成挖掘进度的系统时间戳 */
    private long mineProgressCompletedAtMs;

    /** 连锁挖掘进度：已处理的目标方块数 */
    private int ultimineProgressProcessed = -1;
    /** 连锁挖掘进度：目标方块总数 */
    private int ultimineProgressTotal;

    // =========================================================================
    //  区域挖掘状态
    // =========================================================================

    /** 当前区域挖掘阶段 */
    private int areaMinePhase = AREA_MINE_PHASE_NONE;
    /** 锚点 A：第一次点击坐标（同时作为 Y 轴基准平面） */
    private BlockPos areaMinePointA;
    /** 锚点 B：第二次点击坐标，与点 A 共同定义底面矩形 */
    private BlockPos areaMinePointB;
    /** 高度偏移量：从点 A 的 Y 坐标向上/向下延伸（滚轮调节，正数向上，负数向下） */
    private int areaMineHeightOffset;

    /** 当前区域挖掘形状 */
    private AreaMineShape areaMineShape = AreaMineShape.CHAIN;

    // =========================================================================
    //  网络回调
    // =========================================================================

    /**
     * 应用来自服务端的方块挖掘进度更新。
     * 更新方块破坏裂纹渲染进度；负数阶段表示清除渲染效果。
     */
    public void applyMineProgress(BlockPos pos, int stage) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.theWorld == null) {
            return;
        }

        if (stage < 0) {
            clearActiveMineTargetIfMatches(pos);
            clearMineProgressRender(pos);
            return;
        }

        if (this.mineRenderPos != null && !this.mineRenderPos.equals(pos)) {
            com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(minecraft.theWorld, RTS_MINE_RENDER_ID, this.mineRenderPos, -1);
        }
        com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(minecraft.theWorld, RTS_MINE_RENDER_ID, pos, Math.min(9, stage));
        this.mineRenderPos = pos.toImmutable();
        this.mineRenderStage = Math.min(9, stage);
    }

    private void rememberMineProgressCompleted(BlockPos pos) {
        this.mineProgressCompletedPos = pos == null ? null : pos.toImmutable();
        this.mineProgressCompletedAtMs = System.currentTimeMillis();
    }

    // =========================================================================
    //  挖掘操作方法
    // =========================================================================

    /**
     * 开始挖掘单个方块。
     * 纯客户端合规拆除模式：优先移除该处的 GhostProjection；否则将真实世界方块加入
     * {@link com.rtsforeman.legacy.building.projection.DemolitionManager}，使用匹配的 GTNH 工具精准拆除。
     */
    public void startMining(BlockPos pos, int face, int toolSlot,
                            String selectedItemId, ItemStack selectedItemPreview,
                            boolean allowPlacedBlockRecovery, boolean toolProtectionEnabled) {
        if (pos == null) {
            return;
        }
        this.activeMinePos = pos.toImmutable();
        this.activeMineFace = face;
        this.activeMineToolSlot = MathHelper.clamp(toolSlot, 0, 8);
        com.rtsforeman.legacy.world.BlockPos3 pos3 = new com.rtsforeman.legacy.world.BlockPos3(pos.getX(), pos.getY(), pos.getZ());
        if (com.rtsforeman.legacy.building.projection.ProjectionManager.get().removeProjection(pos3) != null) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null) {
            com.rtsforeman.legacy.building.projection.DemolitionManager.get().addTarget(mc.theWorld, pos3, true);
        }
    }

    /**
     * 启动连锁（Ultimine）挖掘操作。
     * 纯客户端合规拆除模式：洪水填充搜索相连的同类方块坐标，并按从上到下顺序加入
     * {@link com.rtsforeman.legacy.building.projection.DemolitionManager} 队列。
     */
    public void startUltimine(BlockPos pos, int face, int toolSlot, int limit, byte mode,
                              String selectedItemId, ItemStack selectedItemPreview,
                              boolean toolProtectionEnabled) {
        if (pos == null) {
            return;
        }
        this.activeMinePos = pos.toImmutable();
        this.activeMineFace = face;
        this.activeMineToolSlot = MathHelper.clamp(toolSlot, 0, 8);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null) {
            com.rtsforeman.legacy.world.BlockPos3 pos3 = new com.rtsforeman.legacy.world.BlockPos3(pos.getX(), pos.getY(), pos.getZ());
            com.rtsforeman.legacy.building.projection.DemolitionManager.get().addConnectedSameBlock(mc.theWorld, pos3, limit, true);
        }
    }

    /** 挖掘进度由服务端维护；客户端无需每 tick 发送进度数据包。 */
    public void continueMining(int toolSlot) {
        // 空操作
    }

    /**
     * 中止当前正在进行的挖掘操作。
     */
    public void abortMining(int toolSlot) {
        BlockPos abortPos = this.activeMinePos;
        if (abortPos != null) {
            com.rtsforeman.legacy.building.projection.DemolitionManager.get().removeTarget(
                    new com.rtsforeman.legacy.world.BlockPos3(abortPos.getX(), abortPos.getY(), abortPos.getZ()));
        }
        this.activeMinePos = null;
        this.activeMineFace = -1;
        clearMineProgressRender(abortPos);
    }

    // =========================================================================
    //  区域挖掘操作方法
    // =========================================================================

    // ---------- 状态查询 ----------

    public int getAreaMinePhase() {
        return this.areaMinePhase;
    }

    public BlockPos getAreaMinePointA() {
        return this.areaMinePointA;
    }

    public BlockPos getAreaMinePointB() {
        return this.areaMinePointB;
    }

    public int getAreaMineHeightOffset() {
        return this.areaMineHeightOffset;
    }

    // ---------- 包围盒计算 ----------

    /**
     * 根据两个对角点与高度偏移量计算区域挖掘的完整三维包围盒。
     * <p>以 pointA 作为基准锚点：
     * <ul>
     *   <li>X/Z 方向：由 pointB 决定，跨度限制在 [0, AREA_MINE_MAX_SIZE-1] 内</li>
     *   <li>Y 方向：baseY + heightOffset，并限制在 [baseY-(MAX-1), baseY+(MAX-1)] 内</li>
     * </ul>
     *
     * @param pointA       基准锚点 A
     * @param pointB       对角点 B
     * @param heightOffset 高度偏移量（正数=向上延伸，负数=向下延伸，0=仅单层底面）
     * @return 钳制后的三维边界结果
     */
    public static AreaMineBounds computeAreaMineBounds(BlockPos pointA, BlockPos pointB, int heightOffset) {
        int maxWidth = configInt(Config::areaMineMaxWidth, AREA_MINE_MAX_SIZE);
        int maxHeight = configInt(Config::areaMineMaxHeight, AREA_MINE_MAX_SIZE);
        int maxDepth = configInt(Config::areaMineMaxDepth, AREA_MINE_MAX_SIZE);
        int maxVolume = configInt(Config::areaMineMaxVolume, AREA_MINE_MAX_SIZE * AREA_MINE_MAX_SIZE * AREA_MINE_MAX_SIZE);

        int dx = Math.min(Math.abs(pointB.getX() - pointA.getX()), maxWidth - 1);
        int minX = pointB.getX() >= pointA.getX() ? pointA.getX() : pointA.getX() - dx;
        int maxX = pointB.getX() >= pointA.getX() ? pointA.getX() + dx : pointA.getX();

        int dz = Math.min(Math.abs(pointB.getZ() - pointA.getZ()), maxDepth - 1);
        int minZ = pointB.getZ() >= pointA.getZ() ? pointA.getZ() : pointA.getZ() - dz;
        int maxZ = pointB.getZ() >= pointA.getZ() ? pointA.getZ() + dz : pointA.getZ();

        int baseY = pointA.getY();
        int minY = Math.max(baseY - (maxHeight - 1), baseY + Math.min(0, heightOffset));
        int maxY = Math.min(baseY + (maxHeight - 1), baseY + Math.max(0, heightOffset));

        return clampAreaMineBounds(new AreaMineBounds(minX, maxX, minY, maxY, minZ, maxZ), maxVolume);
    }

    // ---------- 高度设置 ----------

    public void setAreaMineHeightOffset(int offset) {
        int maxHeight = configInt(Config::areaMineMaxHeight, AREA_MINE_MAX_SIZE);
        this.areaMineHeightOffset = Math.max(-(maxHeight - 1), Math.min(maxHeight - 1, offset));
    }

    public void adjustAreaMineHeightOffset(int delta) {
        setAreaMineHeightOffset(this.areaMineHeightOffset + delta);
    }

    // ---------- 选区管理 ----------

    public void setAreaMinePointA(BlockPos pos, double anchorX, double anchorZ, double maxRadius, boolean hasBounds) {
        this.areaMinePointA = pos == null ? null : clampToBounds(pos.toImmutable(), anchorX, anchorZ, maxRadius, hasBounds);
        this.areaMinePointB = null;
        this.areaMineHeightOffset = 0;
        this.areaMinePhase = pos == null ? AREA_MINE_PHASE_NONE : AREA_MINE_PHASE_NEED_SECOND;
        this.mineRenderPos = this.areaMinePointA;
        this.mineRenderStage = 0;
    }

    public void setAreaMinePointB(BlockPos pos, double anchorX, double anchorZ, double maxRadius, boolean hasBounds) {
        this.areaMinePointB = pos == null ? null : clampToBounds(pos.toImmutable(), anchorX, anchorZ, maxRadius, hasBounds);
        this.areaMineHeightOffset = 0;
        this.areaMinePhase = pos == null ? AREA_MINE_PHASE_NONE : AREA_MINE_PHASE_NEED_HEIGHT;
        this.mineRenderPos = this.areaMinePointB;
        this.mineRenderStage = 0;
    }

    private BlockPos clampToBounds(BlockPos pos, double anchorX, double anchorZ, double maxRadius, boolean hasBounds) {
        if (pos == null || !hasBounds) {
            return pos;
        }
        int minBlockX = MathHelper.floor(anchorX - maxRadius);
        int maxBlockX = MathHelper.ceil(anchorX + maxRadius) - 1;
        int minBlockZ = MathHelper.floor(anchorZ - maxRadius);
        int maxBlockZ = MathHelper.ceil(anchorZ + maxRadius) - 1;
        return new BlockPos(
                MathHelper.clamp(pos.getX(), minBlockX, maxBlockX),
                pos.getY(),
                MathHelper.clamp(pos.getZ(), minBlockZ, maxBlockZ));
    }

    public void clearAreaMineSession() {
        this.areaMinePhase = AREA_MINE_PHASE_NONE;
        this.areaMinePointA = null;
        this.areaMinePointB = null;
        this.areaMineHeightOffset = 0;
        this.mineRenderStage = -1;
    }

    public void confirmAreaMine(int toolSlot, ShapeFillMode fillMode,
                                String selectedItemId, ItemStack selectedItemPreview,
                                boolean toolProtectionEnabled) {
        if (this.areaMinePointA == null || this.areaMinePointB == null) {
            return;
        }
        AreaMineBounds bounds = computeAreaMineBounds(
                this.areaMinePointA, this.areaMinePointB, this.areaMineHeightOffset);
        // 纯客户端合规模式：优先移除选区内的所有 GhostProjection，再将包围盒内的真实世界方块
        // 加入 DemolitionManager，按从上到下顺序使用匹配的 GTNH 工具精准拆除！
        java.util.List<com.rtsforeman.legacy.world.BlockPos3> targets = new java.util.ArrayList<>();
        java.util.List<com.rtsforeman.legacy.world.BlockPos3> realBlocks = new java.util.ArrayList<>();
        com.rtsforeman.legacy.building.projection.ProjectionManager pm = com.rtsforeman.legacy.building.projection.ProjectionManager.get();
        for (int y = bounds.maxY(); y >= bounds.minY(); y--) {
            for (int x = bounds.minX(); x <= bounds.maxX(); x++) {
                for (int z = bounds.minZ(); z <= bounds.maxZ(); z++) {
                    com.rtsforeman.legacy.world.BlockPos3 p = new com.rtsforeman.legacy.world.BlockPos3(x, y, z);
                    targets.add(p);
                    if (pm.getProjection(p) == null) {
                        realBlocks.add(p);
                    }
                }
            }
        }
        pm.removeProjectionsIn(targets, true);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null && !realBlocks.isEmpty()) {
            com.rtsforeman.legacy.building.projection.DemolitionManager.get().addTargetsBatch(
                    mc.theWorld, realBlocks, RtsI18n.zhEn("区域拆除", "Area Demolish"), true);
        }
        clearAreaMineSession();
    }

    public void confirmShapeAreaDestroy(List<BlockPos> targets, int toolSlot,
                                        String selectedItemId, ItemStack selectedItemPreview,
                                        boolean toolProtectionEnabled) {
        if (targets == null || targets.isEmpty()) {
            return;
        }
        java.util.List<com.rtsforeman.legacy.world.BlockPos3> projPositions = new java.util.ArrayList<>(targets.size());
        java.util.List<com.rtsforeman.legacy.world.BlockPos3> realBlocks = new java.util.ArrayList<>(targets.size());
        com.rtsforeman.legacy.building.projection.ProjectionManager pm = com.rtsforeman.legacy.building.projection.ProjectionManager.get();
        for (BlockPos bp : targets) {
            if (bp != null) {
                com.rtsforeman.legacy.world.BlockPos3 p = new com.rtsforeman.legacy.world.BlockPos3(bp.getX(), bp.getY(), bp.getZ());
                projPositions.add(p);
                if (pm.getProjection(p) == null) {
                    realBlocks.add(p);
                }
            }
        }
        pm.removeProjectionsIn(projPositions, true);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null && !realBlocks.isEmpty()) {
            com.rtsforeman.legacy.building.projection.DemolitionManager.get().addTargetsBatch(
                    mc.theWorld, realBlocks, RtsI18n.zhEn("形状拆除", "Shape Demolish"), true);
        }
        clearAreaMineSession();
    }

    // =========================================================================
    //  工具方法
    // =========================================================================

    private String selectedMiningToolItemId(String selectedItemId, ItemStack selectedItemPreview) {
        ItemStack prototype = selectedMiningToolPrototype(selectedItemId, selectedItemPreview);
        if (com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(prototype)) {
            return "";
        }
        ResourceLocation id = RtsRegistries.ITEMS.getKey(prototype.getItem());
        return id == null ? "" : id.toString();
    }

    private ItemStack selectedMiningToolPrototype(String selectedItemId, ItemStack selectedItemPreview) {
        if (isBlank(selectedItemId) || selectedItemPreview == null || com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(selectedItemPreview)) {
            return null;
        }
        if (selectedItemPreview.getItem() instanceof ItemBlock
                || RtsClientPluginCatalog.isPluginItem(selectedItemPreview)) {
            return null;
        }
        ItemStack prototype = selectedItemPreview.copy();
        prototype.stackSize = 1;
        return prototype;
    }

    private static byte areaShapeOrdinal(AreaMineShape shape) {
        AreaMineShape resolved = shape == null ? AreaMineShape.BLOCK : shape;
        AreaShape areaShape;
        switch (resolved) {
            case LINE: areaShape = AreaShape.LINE; break;
            case SQUARE: areaShape = AreaShape.SQUARE; break;
            case WALL: areaShape = AreaShape.WALL; break;
            case CIRCLE: areaShape = AreaShape.CIRCLE; break;
            case BOX: areaShape = AreaShape.BOX; break;
            case CYLINDER: areaShape = AreaShape.CYLINDER; break;
            case BALL: areaShape = AreaShape.BALL; break;
            case BLOCK:
            case CHAIN:
            default: areaShape = AreaShape.BLOCK; break;
        }
        return (byte) areaShape.ordinal();
    }

    private static AreaMineBounds clampAreaMineBounds(AreaMineBounds bounds, int maxVolume) {
        int minX = Math.min(bounds.minX(), bounds.maxX());
        int maxX = Math.max(bounds.minX(), bounds.maxX());
        int minY = Math.min(bounds.minY(), bounds.maxY());
        int maxY = Math.max(bounds.minY(), bounds.maxY());
        int minZ = Math.min(bounds.minZ(), bounds.maxZ());
        int maxZ = Math.max(bounds.minZ(), bounds.maxZ());
        int width = (maxX - minX) + 1;
        int height = (maxY - minY) + 1;
        int depth = (maxZ - minZ) + 1;
        while ((long) width * height * depth > Math.max(1, maxVolume)) {
            if (height >= width && height >= depth && height > 1) {
                height--;
            } else if (width >= depth && width > 1) {
                width--;
            } else if (depth > 1) {
                depth--;
            } else {
                break;
            }
        }
        return new AreaMineBounds(minX, minX + width - 1, minY, minY + height - 1, minZ, minZ + depth - 1);
    }

    private static int configInt(java.util.function.IntSupplier supplier, int fallback) {
        try {
            return Math.max(1, supplier.getAsInt());
        } catch (IllegalStateException ignored) {
            return fallback;
        }
    }

    // =========================================================================
    //  进度查询
    // =========================================================================

    public int getMineProgressStage() {
        return this.mineRenderStage;
    }

    public BlockPos getMineProgressPos() {
        return this.mineRenderPos;
    }

    public BlockPos getMineProgressCompletedPos() {
        return this.mineProgressCompletedPos;
    }

    public long getMineProgressCompletedAtMs() {
        return this.mineProgressCompletedAtMs;
    }

    public int getUltimineProgressProcessed() {
        return this.ultimineProgressProcessed;
    }

    public int getUltimineProgressTotal() {
        return this.ultimineProgressTotal;
    }

    /**
     * 应用来自服务端的连锁挖掘进度更新。
     * 参见 {@link com.rtsforeman.legacy.building.topdown.network.builder.S2CRtsUltimineProgressPayload}。
     */
    public void applyUltimineProgress(int processed, int total) {
        this.ultimineProgressProcessed = processed;
        this.ultimineProgressTotal = total;
    }

    // =========================================================================
    //  形状访问
    // =========================================================================

    public AreaMineShape getAreaMineShape() {
        return this.areaMineShape;
    }

    public void setAreaMineShape(AreaMineShape shape) {
        this.areaMineShape = shape == null ? AreaMineShape.CHAIN : shape;
    }

    // =========================================================================
    //  状态重置（由控制器在启用/停用/死亡时调用）
    // =========================================================================

    /** 清除所有挖掘状态字段（不处理渲染效果清理）。 */
    public void clearMiningState() {
        this.activeMinePos = null;
        this.activeMineFace = -1;
        this.mineRenderPos = null;
        this.mineRenderStage = -1;
        this.ultimineProgressProcessed = -1;
        this.ultimineProgressTotal = 0;
    }

    /** 清除挖掘破坏渲染效果（包括 destroyBlockProgress）并重置所有挖掘状态。 */
    public void clearMiningRenderState() {
        clearMineProgressRender(this.mineRenderPos);
        clearMiningState();
    }

    private void clearMineProgressRender(BlockPos fallbackPos) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.theWorld != null
                && this.mineRenderPos != null
                && (fallbackPos == null || this.mineRenderPos.equals(fallbackPos))) {
            com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(minecraft.theWorld, RTS_MINE_RENDER_ID, this.mineRenderPos, -1);
            this.mineRenderPos = null;
            this.mineRenderStage = -1;
        } else if (minecraft.theWorld != null && fallbackPos != null) {
            com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.sendBlockBreakProgress(minecraft.theWorld, RTS_MINE_RENDER_ID, fallbackPos, -1);
            if (fallbackPos.equals(this.mineRenderPos)) {
                this.mineRenderPos = null;
                this.mineRenderStage = -1;
            }
        } else if (fallbackPos == null) {
            this.mineRenderPos = null;
            this.mineRenderStage = -1;
        }
    }

    private void clearActiveMineTargetIfMatches(BlockPos pos) {
        if (pos == null || !pos.equals(this.activeMinePos)) {
            return;
        }
        this.activeMinePos = null;
        this.activeMineFace = -1;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
