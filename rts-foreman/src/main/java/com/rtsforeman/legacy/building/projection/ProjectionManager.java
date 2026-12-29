package com.rtsforeman.legacy.building.projection;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.execution.actions.BlockPlaceAction;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.ui.screen.Builder3DHud;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import com.rtsforeman.legacy.building.topdown.client.rendering.animation.PlacementAnimationRenderer;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import net.minecraft.init.Blocks;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 合规虚影投影（Ghost Projection）的客户端注册表与建造顺序调度器。
 *
 * <p>来自 RTS 建造模式的所有放置操作（单台机器、快速建造几何体、蓝图以及 GTNH Planner 整条产线）
 * 都会作为持久化半透明虚影保存在此处，而非在服务端凭空生成方块。
 * {@link TaskManager} 会监听本管理器，驱动自动合成（{@code ProductionJob}）与导航系统实体放置（{@code BlockPlaceAction}）。</p>
 */
public final class ProjectionManager {
    private static final ProjectionManager INSTANCE = new ProjectionManager();
    public static final int MAX_AUTO_RETRIES = 3;
    private static final int MAX_UNDO_HISTORY = 32;
    private static final java.util.concurrent.atomic.AtomicLong SHARED_UNDO_SEQ =
            new java.util.concurrent.atomic.AtomicLong(0L);

    /** 返回由 ProjectionManager 与 DemolitionManager 全局共享的下一个单调递增撤销序号。 */
    public static long nextUndoSequence() {
        return SHARED_UNDO_SEQ.incrementAndGet();
    }

    public static int dimensionOf(World world) {
        return (world != null && world.provider != null) ? world.provider.dimensionId : 0;
    }

    private static Integer activeClientWorldDimensionOrNull() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc != null && mc.theWorld != null && mc.theWorld.provider != null) {
                return Integer.valueOf(mc.theWorld.provider.dimensionId);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static final class DimPosKey {
        final int dimensionId;
        final BlockPos3 pos;

        DimPosKey(int dimensionId, BlockPos3 pos) {
            this.dimensionId = dimensionId;
            this.pos = pos;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof DimPosKey)) return false;
            DimPosKey that = (DimPosKey) o;
            return dimensionId == that.dimensionId && pos.equals(that.pos);
        }

        @Override
        public int hashCode() {
            return 31 * dimensionId + pos.hashCode();
        }
    }

    private final Map<DimPosKey, GhostProjection> projections = new LinkedHashMap<>();
    private final Deque<UndoAction> undoStack = new ArrayDeque<>();
    private boolean projectionModeEnabled = true;
    private boolean autoBuildEnabled = true;
    private ForgeDirection placementFacing = ForgeDirection.NORTH;
    private BlockPos3 activeTargetPos;
    private volatile long lastAddedTimeMs;

    public long getLastAddedTimeMs() {
        return lastAddedTimeMs;
    }

    private enum UndoKind {
        ADD_BATCH,
        REMOVE_BATCH,
        ROTATE
    }

    private static final class UndoAction {
        final UndoKind kind;
        final List<GhostProjection> snapshots;
        final int rotateDim;
        final BlockPos3 rotatePos;
        final ForgeDirection previousFacing;
        final long seq;

        UndoAction(UndoKind kind, List<GhostProjection> snapshots, int rotateDim,
                   BlockPos3 rotatePos, ForgeDirection previousFacing, long seq) {
            this.kind = kind;
            this.snapshots = snapshots;
            this.rotateDim = rotateDim;
            this.rotatePos = rotatePos;
            this.previousFacing = previousFacing;
            this.seq = seq;
        }
    }

    private ProjectionManager() {}

    public static ProjectionManager get() {
        return INSTANCE;
    }

    /** 卸载世界或断开连接时，清空当前会话的所有临时虚影投影与撤销历史。 */
    public synchronized void resetForWorldUnload() {
        projections.clear();
        undoStack.clear();
        activeTargetPos = null;
        lastAddedTimeMs = 0L;
    }

    private DimPosKey findKeyForPosLocked(BlockPos3 pos) {
        if (pos == null) return null;
        Integer liveDim = activeClientWorldDimensionOrNull();
        if (liveDim != null) {
            DimPosKey k = new DimPosKey(liveDim.intValue(), pos);
            return projections.containsKey(k) ? k : null;
        }
        DimPosKey overworld = new DimPosKey(0, pos);
        if (projections.containsKey(overworld)) {
            return overworld;
        }
        for (DimPosKey k : projections.keySet()) {
            if (k.pos.equals(pos)) {
                return k;
            }
        }
        return null;
    }

    public boolean isProjectionModeEnabled() {
        return projectionModeEnabled;
    }

    public void setProjectionModeEnabled(boolean enabled) {
        this.projectionModeEnabled = enabled;
    }

    public boolean toggleProjectionMode() {
        this.projectionModeEnabled = !this.projectionModeEnabled;
        return this.projectionModeEnabled;
    }

    public boolean isAutoBuildEnabled() {
        return autoBuildEnabled;
    }

    public void setAutoBuildEnabled(boolean enabled) {
        this.autoBuildEnabled = enabled;
    }

    public boolean toggleAutoBuild() {
        this.autoBuildEnabled = !this.autoBuildEnabled;
        return this.autoBuildEnabled;
    }

    /** 当设为 true 且玩家携带已绑定的 AE2 无线终端时，直接通过 AE2 PacketPickBlock 从网络拉取投影所需方块！ */
    public boolean isUseAe2DirectPickBlock() {
        return RtsConfig.useAe2DirectPickBlock;
    }

    public void setUseAe2DirectPickBlock(boolean enabled) {
        RtsConfig.useAe2DirectPickBlock = enabled;
        RtsConfig.save();
    }

    /** 当设为 true 时，放置完 GT 多方块控制器后自动触发 GTNH 原生 StructureLib + AE2 自动搭建流程！ */
    public boolean isUseStructureLibAutoBuild() {
        return RtsConfig.useStructureLibAutoBuild;
    }

    public void setUseStructureLibAutoBuild(boolean enabled) {
        RtsConfig.useStructureLibAutoBuild = enabled;
        RtsConfig.save();
    }

    public ForgeDirection getPlacementFacing() {
        return placementFacing;
    }

    public void setPlacementFacing(ForgeDirection facing) {
        if (facing != null && facing != ForgeDirection.UNKNOWN && facing.offsetY == 0) {
            this.placementFacing = facing;
        }
    }

    public ForgeDirection rotatePlacementFacing(int quarterTurns) {
        this.placementFacing = GhostProjection.rotateClockwise(this.placementFacing, quarterTurns);
        return this.placementFacing;
    }

    /**
     * 原地旋转已放置虚影投影的期望水平朝向
     * （+1 = 顺时针 90 度，-1 = 逆时针 90 度）。
     */
    public GhostProjection rotateProjection(BlockPos3 pos, int quarterTurns, boolean notifyChat) {
        if (pos == null) return null;
        GhostProjection proj;
        ForgeDirection prev;
        ForgeDirection next;
        synchronized (this) {
            DimPosKey key = findKeyForPosLocked(pos);
            proj = key != null ? projections.get(key) : null;
            if (proj == null) return null;
            prev = proj.getDesiredFacing();
            next = proj.rotateFacing(quarterTurns);
            pushUndo(new UndoAction(UndoKind.ROTATE, Collections.emptyList(),
                    proj.dimensionId, pos, prev, nextUndoSequence()));
        }
        if (notifyChat) {
            postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.rotated",
                    "[GTNH-RTS] Rotated projection: %s @(%d, %d, %d) -> %s",
                    proj.itemKey.displayName, pos.x, pos.y, pos.z, facingLabel(next)));
        }
        GtnhRtsMod.LOG.info("[Projection] Rotated {} @{} -> {}", proj.itemKey.displayName, pos, next);
        return proj;
    }

    /** 直接设置已放置虚影投影的朝向（供四向罗盘朝向轮盘使用）。 */
    public GhostProjection setProjectionFacing(BlockPos3 pos, ForgeDirection targetFacing, boolean notifyChat) {
        if (pos == null || targetFacing == null || targetFacing == ForgeDirection.UNKNOWN || targetFacing.offsetY != 0) {
            return null;
        }
        GhostProjection proj;
        ForgeDirection prev;
        synchronized (this) {
            DimPosKey key = findKeyForPosLocked(pos);
            proj = key != null ? projections.get(key) : null;
            if (proj == null) return null;
            prev = proj.getDesiredFacing();
            if (prev == targetFacing) return proj;
            proj.setDesiredFacing(targetFacing);
            pushUndo(new UndoAction(UndoKind.ROTATE, Collections.emptyList(),
                    proj.dimensionId, pos, prev, nextUndoSequence()));
        }
        if (notifyChat) {
            postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.rotated",
                    "[GTNH-RTS] Rotated projection: %s @(%d, %d, %d) -> %s",
                    proj.itemKey.displayName, pos.x, pos.y, pos.z, facingLabel(targetFacing)));
        }
        return proj;
    }

    public synchronized int getUndoCount() {
        return undoStack.size();
    }

    public synchronized long getLastUndoableSeq() {
        return undoStack.isEmpty() ? 0L : undoStack.peek().seq;
    }

    private void pushUndo(UndoAction action) {
        if (action == null) return;
        undoStack.push(action);
        while (undoStack.size() > MAX_UNDO_HISTORY) {
            undoStack.removeLast();
        }
    }

    /**
     * 针对虚影添加、批量添加、移除、旋转操作的纯客户端 Ctrl+Z 撤销逻辑。
     * 自动跳过已失效或无实际变更的记录（例如对应方块已建好导致 {@code removed == 0} 的项），
     * 并通过 HUD 轻提示汇报结果，避免刷屏原版聊天栏。
     */
    public boolean undoLastAction() {
        while (true) {
            UndoAction action;
            synchronized (this) {
                if (undoStack.isEmpty()) return false;
                action = undoStack.pop();
            }
            switch (action.kind) {
                case ADD_BATCH: {
                    int removed = 0;
                    synchronized (this) {
                        for (GhostProjection p : action.snapshots) {
                            if (p == null || p.pos == null) continue;
                            GhostProjection cur = projections.remove(new DimPosKey(p.dimensionId, p.pos));
                            if (cur != null) {
                                if (p.pos.equals(activeTargetPos)) activeTargetPos = null;
                                triggerDestroyAnim(cur);
                                removed++;
                            }
                        }
                    }
                    if (removed <= 0) {
                        continue;
                    }
                    postHudToast(RtsI18n.trf(
                            "chat.gtnhrts.projection.undo_add",
                            "[GTNH-RTS] Undid placement of %d projection(s)", removed));
                    return true;
                }
                case REMOVE_BATCH: {
                    int restored = 0;
                    synchronized (this) {
                        for (GhostProjection p : action.snapshots) {
                            if (p == null || p.pos == null) continue;
                            p.resetForRetry();
                            projections.put(new DimPosKey(p.dimensionId, p.pos), p);
                            triggerConfirmAnim(p.pos, p.prototype);
                            restored++;
                        }
                    }
                    if (restored <= 0) {
                        continue;
                    }
                    postHudToast(RtsI18n.trf(
                            "chat.gtnhrts.projection.undo_remove",
                            "[GTNH-RTS] Restored %d removed projection(s)", restored));
                    return true;
                }
                case ROTATE: {
                    GhostProjection proj;
                    synchronized (this) {
                        proj = action.rotatePos != null
                                ? projections.get(new DimPosKey(action.rotateDim, action.rotatePos))
                                : null;
                        if (proj != null && action.previousFacing != null) {
                            proj.setDesiredFacing(action.previousFacing);
                        }
                    }
                    if (proj == null) {
                        continue;
                    }
                    postHudToast(RtsI18n.trf(
                            "chat.gtnhrts.projection.rotated",
                            "[GTNH-RTS] Rotated projection: %s @(%d, %d, %d) -> %s",
                            proj.itemKey.displayName, proj.pos.x, proj.pos.y, proj.pos.z,
                            facingLabel(action.previousFacing)));
                    return true;
                }
                default:
                    return false;
            }
        }
    }

    /** 批量移除匹配 {@code positions} 的所有虚影投影，附带缩小消失动画与撤销记录支持。 */
    public int removeProjectionsIn(Collection<BlockPos3> positions, boolean notifyChat) {
        if (positions == null || positions.isEmpty()) return 0;
        List<GhostProjection> removedList = new ArrayList<>();
        synchronized (this) {
            for (BlockPos3 pos : positions) {
                if (pos == null) continue;
                DimPosKey key = findKeyForPosLocked(pos);
                GhostProjection removed = key != null ? projections.remove(key) : null;
                if (removed != null) {
                    if (pos.equals(activeTargetPos)) activeTargetPos = null;
                    removedList.add(removed);
                }
            }
            if (!removedList.isEmpty()) {
                pushUndo(new UndoAction(UndoKind.REMOVE_BATCH, removedList, 0, null, null, nextUndoSequence()));
            }
        }
        for (GhostProjection g : removedList) {
            triggerDestroyAnim(g);
        }
        if (notifyChat && !removedList.isEmpty()) {
            postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.batch_removed",
                    "[GTNH-RTS] Removed %d ghost projection(s) in area", removedList.size()));
        }
        return removedList.size();
    }

    public static BlockState blockStateForAnimation(ItemStack prototype) {
        if (prototype != null && prototype.getItem() instanceof ItemBlock) {
            Block b = ((ItemBlock) prototype.getItem()).field_150939_a;
            if (b != null && b != Blocks.air) {
                int meta = 0;
                try {
                    meta = prototype.getItem().getMetadata(prototype.getItemDamage());
                } catch (Throwable ignored) {}
                return BlockState.of(b, meta & 15);
            }
        }
        return BlockState.defaultState(Blocks.glass);
    }

    public static void triggerConfirmAnim(BlockPos3 pos, ItemStack prototype) {
        if (pos == null) return;
        try {
            PlacementAnimationRenderer.confirmPlacement(
                    new BlockPos(pos.x, pos.y, pos.z), blockStateForAnimation(prototype));
        } catch (Throwable ignored) {}
    }

    public static void triggerDestroyAnim(GhostProjection proj) {
        if (proj == null || proj.pos == null) return;
        try {
            PlacementAnimationRenderer.addDestroy(
                    new BlockPos(proj.pos.x, proj.pos.y, proj.pos.z), blockStateForAnimation(proj.prototype));
        } catch (Throwable ignored) {}
    }

    public static void triggerPendingAnim(Collection<GhostProjection> batch) {
        if (batch == null || batch.isEmpty()) return;
        try {
            BlockState sample = null;
            List<BlockPos> positions = new ArrayList<>(batch.size());
            for (GhostProjection g : batch) {
                if (g == null || g.pos == null) continue;
                if (sample == null) sample = blockStateForAnimation(g.prototype);
                positions.add(new BlockPos(g.pos.x, g.pos.y, g.pos.z));
            }
            if (!positions.isEmpty()) {
                PlacementAnimationRenderer.addPendingBatch(positions, sample);
            }
        } catch (Throwable ignored) {}
    }

    public static String facingLabel(ForgeDirection dir) {
        if (dir == null) return RtsI18n.tr("gtnhrts.facing.unknown", "Auto");
        switch (dir) {
            case NORTH: return RtsI18n.tr("gtnhrts.facing.north", "North (N)");
            case EAST:  return RtsI18n.tr("gtnhrts.facing.east",  "East (E)");
            case SOUTH: return RtsI18n.tr("gtnhrts.facing.south", "South (S)");
            case WEST:  return RtsI18n.tr("gtnhrts.facing.west",  "West (W)");
            default:    return RtsI18n.tr("gtnhrts.facing.unknown", "Auto");
        }
    }

    public BlockPos3 getActiveTargetPos() {
        return activeTargetPos;
    }

    public void setActiveTargetPos(BlockPos3 pos) {
        this.activeTargetPos = pos;
    }

    public synchronized boolean isEmpty() {
        return projections.isEmpty();
    }

    public synchronized boolean isEmpty(int dimensionId) {
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId == dimensionId) return false;
        }
        return true;
    }

    public synchronized int size() {
        return projections.size();
    }

    public synchronized int size(int dimensionId) {
        int count = 0;
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId == dimensionId) count++;
        }
        return count;
    }

    public synchronized GhostProjection getProjection(int dimensionId, BlockPos3 pos) {
        return pos != null ? projections.get(new DimPosKey(dimensionId, pos)) : null;
    }

    public synchronized GhostProjection getProjection(BlockPos3 pos) {
        DimPosKey key = findKeyForPosLocked(pos);
        return key != null ? projections.get(key) : null;
    }

    public synchronized List<GhostProjection> getAllProjections() {
        if (projections.isEmpty()) return Collections.emptyList();
        return new ArrayList<>(projections.values());
    }

    public synchronized List<GhostProjection> getAllProjections(int dimensionId) {
        if (projections.isEmpty()) return Collections.emptyList();
        List<GhostProjection> out = new ArrayList<>();
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId == dimensionId) {
                out.add(p);
            }
        }
        return out;
    }

    /** 供 {@link ProjectionRenderer} 使用的零分配快照辅助方法（仅筛选当前活动维度）。 */
    public synchronized void copyProjectionsTo(int dimensionId, List<GhostProjection> out) {
        out.clear();
        if (!projections.isEmpty()) {
            for (GhostProjection p : projections.values()) {
                if (p.dimensionId == dimensionId) {
                    out.add(p);
                }
            }
        }
    }

    /** 供 {@link ProjectionRenderer} 使用的零分配快照辅助方法。 */
    public synchronized void copyProjectionsTo(List<GhostProjection> out) {
        Integer liveDim = activeClientWorldDimensionOrNull();
        if (liveDim != null) {
            copyProjectionsTo(liveDim.intValue(), out);
            return;
        }
        out.clear();
        if (!projections.isEmpty()) {
            out.addAll(projections.values());
        }
    }

    public synchronized int countPendingOrActive() {
        int count = 0;
        for (GhostProjection p : projections.values()) {
            if (p.getStatus() != GhostProjection.Status.DONE && p.getStatus() != GhostProjection.Status.FAILED) {
                count++;
            }
        }
        return count;
    }

    public synchronized int countPendingOrActive(int dimensionId) {
        int count = 0;
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId == dimensionId
                    && p.getStatus() != GhostProjection.Status.DONE
                    && p.getStatus() != GhostProjection.Status.FAILED) {
                count++;
            }
        }
        return count;
    }

    public synchronized int countFailed() {
        int count = 0;
        for (GhostProjection p : projections.values()) {
            if (p.getStatus() == GhostProjection.Status.FAILED) {
                count++;
            }
        }
        return count;
    }

    public synchronized int countFailed(int dimensionId) {
        int count = 0;
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId == dimensionId && p.getStatus() == GhostProjection.Status.FAILED) {
                count++;
            }
        }
        return count;
    }

    public synchronized int countQueuedFor(ItemKey key) {
        if (key == null) return 0;
        int count = 0;
        for (GhostProjection p : projections.values()) {
            count += p.requiredCount(key);
        }
        return count;
    }

    public synchronized int countQueuedFor(int dimensionId, ItemKey key) {
        if (key == null) return 0;
        int count = 0;
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId == dimensionId) count += p.requiredCount(key);
        }
        return count;
    }

    /**
     * 在世界中添加或替换单个虚影投影（可选是否弹出提示通知）。
     */
    public GhostProjection addProjection(World world, BlockPos3 pos, ItemStack prototype,
                                         ForgeDirection facing, String groupLabel, boolean notifyChat) {
        if (pos == null || prototype == null || prototype.getItem() == null) return null;
        boolean alreadyPlaced = world != null && matchesWorldBlock(world, pos, prototype);
        if (alreadyPlaced && facingState(world, pos, facing) == FacingState.READY) {
            return null;
        }
        ItemKey key = ItemKeyAdapter.fromStack(prototype);
        if (key == null) return null;
        int dimId = dimensionOf(world);
        GhostProjection proj = new GhostProjection(pos, key, prototype, facing, groupLabel, dimId);
        if (alreadyPlaced) proj.reconcileSetup(true, null);
        DimPosKey mapKey = new DimPosKey(dimId, pos);
        synchronized (this) {
            // Bug #17：绝不覆盖同一坐标处正在合成或正在放置中的活动虚影投影！
            GhostProjection existing = projections.get(mapKey);
            if (existing != null && (existing.getStatus() == GhostProjection.Status.PLACING
                    || existing.getStatus() == GhostProjection.Status.CRAFTING
                    || existing.getStatus() == GhostProjection.Status.FETCHING)) {
                return existing;
            }
            projections.put(mapKey, proj);
            lastAddedTimeMs = System.currentTimeMillis();
            pushUndo(new UndoAction(UndoKind.ADD_BATCH, Collections.singletonList(proj), 0, null, null, nextUndoSequence()));
        }
        triggerPendingAnim(Collections.singletonList(proj));
        if (notifyChat) {
            postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.added",
                    "[GTNH-RTS] Placed projection: %s @(%d, %d, %d)%s",
                    key.displayName, pos.x, pos.y, pos.z,
                    autoBuildEnabled
                            ? RtsI18n.tr("chat.gtnhrts.projection.auto_hint", " (auto-crafting & building)")
                            : RtsI18n.tr("chat.gtnhrts.projection.paused_hint", " (auto-build paused)")));
        }
        GtnhRtsMod.LOG.info("[Projection] Added {} @{} dim={} facing={} group='{}'",
                key.displayName, pos, dimId, facing, groupLabel);
        return proj;
    }

    /** 纯无头友好重载方法（供批量构建器与单元测试使用）。 */
    public synchronized void addProjectionDirect(GhostProjection proj) {
        if (proj == null || proj.pos == null) return;
        projections.put(new DimPosKey(proj.dimensionId, proj.pos), proj);
    }

    /** 无头友好的添加方法，同时记录带单调递增序号的可撤销 ADD_BATCH 条目。 */
    public synchronized GhostProjection addProjectionUndoableHeadless(GhostProjection proj) {
        if (proj == null || proj.pos == null) return null;
        projections.put(new DimPosKey(proj.dimensionId, proj.pos), proj);
        lastAddedTimeMs = System.currentTimeMillis();
        pushUndo(new UndoAction(UndoKind.ADD_BATCH, Collections.singletonList(proj), 0, null, null, nextUndoSequence()));
        return proj;
    }

    /**
     * 批量添加一组虚影投影（来自快速建造几何体、蓝图或 GTNH Planner 整条产线），
     * 自动跳过 {@code world} 中已存在匹配目标方块的坐标。
     */
    public record StructureResult(int matched, int conflicts, int added) {}

    /** 整机先完整检查，任一位置不可用时保留原队列和撤销历史。 */
    public synchronized StructureResult addStructure(World world, List<GhostProjection> batch, String label) {
        int matched = 0, conflicts = 0;
        Set<BlockPos3> seen = new HashSet<>();
        for (var p : batch) {
            var pos = p.pos;
            if (pos.y < 0 || pos.y > 255 || p.dimensionId != dimensionOf(world) || !seen.add(pos)
                    || !world.blockExists(pos.x, pos.y, pos.z) || getProjection(p.dimensionId, pos) != null
                    || DemolitionManager.get().getTarget(p.dimensionId, pos) != null
                    || com.rtsforeman.legacy.world.PassiveBlacklistStore.get().isBlacklisted(pos)) {
                conflicts++;
            } else if (matchesWorldBlock(world, pos, p.prototype)) {
                if (facingState(world, pos, p.getDesiredFacing()) == FacingState.READY) matched++;
            } else {
                Block block = world.getBlock(pos.x, pos.y, pos.z);
                if (!block.isAir(world, pos.x, pos.y, pos.z) && !block.isReplaceable(world, pos.x, pos.y, pos.z))
                    conflicts++;
            }
        }
        return new StructureResult(matched, conflicts, conflicts == 0 ? addProjectionsBatch(world, batch, label) : 0);
    }

    public int addProjectionsBatch(World world, Collection<GhostProjection> batch, String groupLabel) {
        if (batch == null || batch.isEmpty()) return 0;
        int added = 0;
        int worldDim = dimensionOf(world);
        List<GhostProjection> addedList = new ArrayList<>();
        synchronized (this) {
            for (GhostProjection rawProj : batch) {
                if (rawProj == null || rawProj.pos == null) continue;
                GhostProjection proj = (world != null && rawProj.dimensionId != worldDim)
                        ? rawProj.withDimension(worldDim)
                        : rawProj;
                var existing = projections.get(new DimPosKey(proj.dimensionId, proj.pos));
                if (existing != null && (existing.getStatus() == GhostProjection.Status.PLACING
                        || existing.getStatus() == GhostProjection.Status.CRAFTING
                        || existing.getStatus() == GhostProjection.Status.FETCHING)) continue;
                if (world != null && matchesWorldBlock(world, proj.pos, proj.prototype)) {
                    if (proj.setup == null && facingState(world, proj.pos, proj.getDesiredFacing()) == FacingState.READY)
                        continue;
                    proj.reconcileSetup(true, world.getTileEntity(proj.pos.x, proj.pos.y, proj.pos.z));
                }
                projections.put(new DimPosKey(proj.dimensionId, proj.pos), proj);
                addedList.add(proj);
                added++;
            }
            if (!addedList.isEmpty()) {
                lastAddedTimeMs = System.currentTimeMillis();
                pushUndo(new UndoAction(UndoKind.ADD_BATCH, addedList, 0, null, null, nextUndoSequence()));
            }
        }
        if (!addedList.isEmpty()) {
            triggerPendingAnim(addedList);
        }
        if (added > 0) {
            String label = (groupLabel != null && !groupLabel.isEmpty())
                    ? groupLabel
                    : RtsI18n.tr("gtnhrts.projection.batch_default", "Batch Projection");
            postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.batch_added",
                    "[GTNH-RTS] Queued %d projection(s) [%s]%s",
                    added, label,
                    autoBuildEnabled
                            ? RtsI18n.tr("chat.gtnhrts.projection.auto_hint", " (auto-crafting & building)")
                            : RtsI18n.tr("chat.gtnhrts.projection.paused_hint", " (auto-build paused)")));
        }
        return added;
    }

    /** 将 3D 投影操作反馈干净地路由至 TRM-UI HUD 轻提示，避免刷屏原版聊天栏。 */
    public static void postHudToast(String raw) {
        if (raw == null || raw.isEmpty()) return;
        String clean = EnumChatFormatting.getTextWithoutFormattingCodes(raw);
        if (clean == null) clean = raw;
        clean = clean.trim();
        if (clean.startsWith("[GTNH-RTS]")) {
            clean = clean.substring("[GTNH-RTS]".length()).trim();
        }
        if (clean.isEmpty()) return;
        try {
            Builder3DHud.postGlobalToast(clean);
        } catch (Throwable ignored) {}
    }

    public GhostProjection removeProjection(int dimensionId, BlockPos3 pos) {
        if (pos == null) return null;
        GhostProjection removed;
        synchronized (this) {
            removed = projections.remove(new DimPosKey(dimensionId, pos));
            if (pos.equals(activeTargetPos)) {
                activeTargetPos = null;
            }
            if (removed != null) {
                pushUndo(new UndoAction(UndoKind.REMOVE_BATCH, Collections.singletonList(removed),
                        0, null, null, nextUndoSequence()));
            }
        }
        if (removed != null) {
            triggerDestroyAnim(removed);
        }
        return removed;
    }

    public GhostProjection removeProjection(BlockPos3 pos) {
        if (pos == null) return null;
        GhostProjection removed;
        synchronized (this) {
            DimPosKey key = findKeyForPosLocked(pos);
            removed = key != null ? projections.remove(key) : null;
            if (pos.equals(activeTargetPos)) {
                activeTargetPos = null;
            }
            if (removed != null) {
                pushUndo(new UndoAction(UndoKind.REMOVE_BATCH, Collections.singletonList(removed),
                        0, null, null, nextUndoSequence()));
            }
        }
        if (removed != null) {
            triggerDestroyAnim(removed);
        }
        return removed;
    }

    public void clearAll() {
        List<GhostProjection> removed;
        synchronized (this) {
            Integer liveDim = activeClientWorldDimensionOrNull();
            if (liveDim != null) {
                removed = new ArrayList<>();
                Iterator<Map.Entry<DimPosKey, GhostProjection>> it = projections.entrySet().iterator();
                while (it.hasNext()) {
                    GhostProjection p = it.next().getValue();
                    if (p.dimensionId == liveDim.intValue()) {
                        removed.add(p);
                        it.remove();
                    }
                }
            } else {
                removed = new ArrayList<>(projections.values());
                projections.clear();
            }
            activeTargetPos = null;
            if (!removed.isEmpty()) {
                pushUndo(new UndoAction(UndoKind.REMOVE_BATCH, removed, 0, null, null, nextUndoSequence()));
            }
        }
        for (GhostProjection g : removed) {
            triggerDestroyAnim(g);
        }
    }

    public synchronized int clearFailed() {
        Integer liveDim = activeClientWorldDimensionOrNull();
        int removed = 0;
        Iterator<Map.Entry<DimPosKey, GhostProjection>> it = projections.entrySet().iterator();
        while (it.hasNext()) {
            GhostProjection p = it.next().getValue();
            if ((liveDim == null || p.dimensionId == liveDim.intValue())
                    && p.getStatus() == GhostProjection.Status.FAILED) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    public synchronized int retryFailed() {
        Integer liveDim = activeClientWorldDimensionOrNull();
        int reset = 0;
        for (GhostProjection p : projections.values()) {
            if ((liveDim == null || p.dimensionId == liveDim.intValue())
                    && p.getStatus() == GhostProjection.Status.FAILED) {
                p.resetForRetry();
                reset++;
            }
        }
        return reset;
    }

    /**
     * 将 {@code world} 所在维度中的所有活动投影与实时世界方块比对：移除已建成的投影，
     * 并唤醒退避计时器已到期的可自动重试失败投影。
     */
    public synchronized int reconcileWithWorld(World world) {
        if (world == null || projections.isEmpty()) return 0;
        int worldDim = dimensionOf(world);
        long now = System.currentTimeMillis();
        int completedNow = 0;
        Iterator<Map.Entry<DimPosKey, GhostProjection>> it = projections.entrySet().iterator();
        while (it.hasNext()) {
            GhostProjection p = it.next().getValue();
            if (p.dimensionId != worldDim) {
                continue;
            }
            boolean matched = p.prototype != null && matchesWorldBlock(world, p.pos, p.prototype);
            p.reconcileSetup(matched, matched && p.setup != null
                    ? world.getTileEntity(p.pos.x, p.pos.y, p.pos.z) : null);
            if (p.setup == null && matched && p.getStatus() != GhostProjection.Status.PLACING
                    && facingState(world, p.pos, p.getDesiredFacing()) == FacingState.READY) {
                p.setStatus(GhostProjection.Status.DONE, "");
                if (p.pos.equals(activeTargetPos)) {
                    activeTargetPos = null;
                }
                triggerConfirmAnim(p.pos, p.prototype);
                it.remove();
                completedNow++;
            } else if (p.isAutoRetryDue(now, MAX_AUTO_RETRIES)) {
                p.setStatus(GhostProjection.Status.PENDING, "");
            }
        }
        return completedNow;
    }

    /** 当前维度所有待建（非 DONE / 非 FAILED）虚影投影的不可变空间快照（[FIX-006]）。 */
    public static final class PendingClusterSnapshot {
        /** 无任何待建虚影投影时的单例空快照（反向包围盒 min > max 确保范围判定恒为 false）。 */
        public static final PendingClusterSnapshot EMPTY = new PendingClusterSnapshot(
                Collections.emptySet(), 1, 1, 1, -1, -1, -1);

        public final java.util.Set<Long> packedPositions;
        public final int minX, minY, minZ;
        public final int maxX, maxY, maxZ;

        public PendingClusterSnapshot(java.util.Set<Long> packedPositions,
                                      int minX, int minY, int minZ,
                                      int maxX, int maxY, int maxZ) {
            this.packedPositions = packedPositions != null ? packedPositions : Collections.emptySet();
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
        }

        public boolean isEmpty() {
            return packedPositions.isEmpty();
        }

        /** O(1) 查询指定世界坐标是否存在尚未落成的待建虚影投影。 */
        public boolean contains(int x, int y, int z) {
            return !packedPositions.isEmpty()
                    && packedPositions.contains(ProjectionMath.EnclosureSafetyPolicy.packPos(x, y, z));
        }

        /** 判断水平坐标 {@code (x, z)} 是否落入当前待建投影簇的水平轴对齐包围盒内。 */
        public boolean isInsideHorizontalBounds(int x, int z) {
            return !packedPositions.isEmpty()
                    && x >= minX && x <= maxX
                    && z >= minZ && z <= maxZ;
        }
    }

    /** 采集 {@code dimensionId} 维度内所有待建投影的零锁冲突空间快照。 */
    public synchronized PendingClusterSnapshot snapshotPendingCluster(int dimensionId) {
        if (projections.isEmpty()) return PendingClusterSnapshot.EMPTY;
        java.util.Set<Long> set = new java.util.LinkedHashSet<>(projections.size());
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId != dimensionId) continue;
            if (p.getStatus() == GhostProjection.Status.DONE || p.getStatus() == GhostProjection.Status.FAILED) {
                continue;
            }
            BlockPos3 pos = p.pos;
            set.add(ProjectionMath.EnclosureSafetyPolicy.packPos(pos.x, pos.y, pos.z));
            if (pos.x < minX) minX = pos.x;
            if (pos.y < minY) minY = pos.y;
            if (pos.z < minZ) minZ = pos.z;
            if (pos.x > maxX) maxX = pos.x;
            if (pos.y > maxY) maxY = pos.y;
            if (pos.z > maxZ) maxZ = pos.z;
        }
        if (set.isEmpty()) return PendingClusterSnapshot.EMPTY;
        return new PendingClusterSnapshot(Collections.unmodifiableSet(set), minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** 采集指定 {@code world} 所属维度内所有待建虚影投影的空间快照。 */
    public PendingClusterSnapshot snapshotPendingCluster(World world) {
        return snapshotPendingCluster(dimensionOf(world));
    }

    /** 判断当前真实世界坐标是否已存在不可替换、非液体的实心阻挡方块（可作为未来支撑地面或墙壁）。 */
    private static boolean isWorldBlockCurrentlySolid(World world, int x, int y, int z) {
        if (world == null || y < 0 || y > 255) return false;
        Block b = world.getBlock(x, y, z);
        if (b == null || b == Blocks.air || b.isAir(world, x, y, z)) return false;
        net.minecraft.block.material.Material mat = b.getMaterial();
        if (mat == null || mat.isLiquid() || b.isReplaceable(world, x, y, z)) return false;
        return mat.blocksMovement();
    }

    /**
     * 判断当前世界方块在空腔防自封逃生 BFS 中是否构成不可徒步穿越障碍：
     * 岩浆与火焰视为致命阻断；梯子、藤蔓、栅栏门、非铁制木门、ExtraUtilities 虚空玻璃（Ethereal Glass）
     * 以及厚度 <= 2 层的薄地毯/薄雪层允许玩家徒步穿过。
     */
    private static boolean isWorldBlockBlockingEscape(World world, int x, int y, int z) {
        if (world == null || y < 0 || y > 255) return false;
        Block b = world.getBlock(x, y, z);
        if (b == null || b == Blocks.air || b.isAir(world, x, y, z)) return false;
        net.minecraft.block.material.Material mat = b.getMaterial();
        if (mat == net.minecraft.block.material.Material.lava || mat == net.minecraft.block.material.Material.fire) {
            return true;
        }
        if (b == Blocks.ladder || b == Blocks.vine) return false;
        if (b instanceof net.minecraft.block.BlockFenceGate) return false;
        if (b instanceof net.minecraft.block.BlockDoor && b != Blocks.iron_door
                && mat != net.minecraft.block.material.Material.iron) {
            return false;
        }
        String unloc = b.getUnlocalizedName();
        if (unloc != null && unloc.toLowerCase(java.util.Locale.ROOT).contains("etherealglass")) {
            return false;
        }
        if (mat == null || !mat.blocksMovement()) return false;
        if (mat == net.minecraft.block.material.Material.carpet || b == Blocks.snow_layer) {
            return world.getBlockMetadata(x, y, z) > 2;
        }
        return true;
    }

    /** 构造结合实时客户端世界与待建虚影投影簇的未来障碍查询器（[FIX-006]）。 */
    public static ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery createFutureObstacleQuery(
            final World world,
            final PendingClusterSnapshot cluster,
            final BlockPos3 extraFutureSolid) {
        return new ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery() {
            @Override
            public boolean isFutureSolid(int x, int y, int z) {
                if (extraFutureSolid != null
                        && extraFutureSolid.x == x && extraFutureSolid.y == y && extraFutureSolid.z == z) {
                    return true;
                }
                if (cluster != null && cluster.contains(x, y, z)) {
                    return true;
                }
                return isWorldBlockBlockingEscape(world, x, y, z);
            }

            @Override
            public boolean isFutureFloor(int x, int y, int z) {
                if (extraFutureSolid != null
                        && extraFutureSolid.x == x && extraFutureSolid.y == y && extraFutureSolid.z == z) {
                    return true;
                }
                if (cluster != null && cluster.contains(x, y, z)) {
                    return true;
                }
                return isWorldBlockCurrentlySolid(world, x, y, z);
            }
        };
    }

    /**
     * 采用自底向上、由内向外且感知支撑面与空心顶盖观察窗的排序策略，挑选 {@code dimensionId} 维度内下一个最佳就绪投影。
     */
    public synchronized GhostProjection pickNextReadyProjection(int dimensionId, World world,
                                                                BlockPos3 playerFeet,
                                                                Map<ItemKey, Integer> playerInvStock) {
        if (projections.isEmpty()) return null;
        List<GhostProjection> list = new ArrayList<>(projections.size());
        java.util.Set<Long> pendingPacked = new java.util.LinkedHashSet<>(projections.size());
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId != dimensionId) {
                continue;
            }
            if (p.getStatus() == GhostProjection.Status.DONE || p.getStatus() == GhostProjection.Status.FAILED) {
                continue;
            }
            // A built machine still needs GUI setup. Never fetch another copy while waiting for pipe neighbors.
            if (matchesWorldBlock(world, p.pos, p.prototype)) {
                if (p.setup == null || p.setup.ready(world)) return p;
                continue;
            }
            list.add(p);
            pendingPacked.add(ProjectionMath.EnclosureSafetyPolicy.packPos(p.pos.x, p.pos.y, p.pos.z));
            if (p.pos.x < minX) minX = p.pos.x;
            if (p.pos.y < minY) minY = p.pos.y;
            if (p.pos.z < minZ) minZ = p.pos.z;
            if (p.pos.x > maxX) maxX = p.pos.x;
            if (p.pos.y > maxY) maxY = p.pos.y;
            if (p.pos.z > maxZ) maxZ = p.pos.z;
        }
        if (list.isEmpty()) return null;

        final World wRef = world;
        ProjectionMath.EnclosureSafetyPolicy.CurrentSolidQuery curSolid =
                (x, y, z) -> isWorldBlockCurrentlySolid(wRef, x, y, z);
        int fx = playerFeet != null ? playerFeet.x : minX - 2;
        int fz = playerFeet != null ? playerFeet.z : minZ - 2;
        // 识别悬于空心腔体上方的内部顶盖块，并为其暂缓朝向玩家最近一侧的正交外墙立柱作为地面视线观察窗
        java.util.Set<Long> deferredWindowSet =
                ProjectionMath.EnclosureSafetyPolicy.computeDeferredAccessWindowPositions(
                        pendingPacked, curSolid, fx, fz);

        // 校验玩家当前站位在所有待建投影全部落成后是否仍保有徒步逃离出口；若处于空腔陷阱内则禁止触发原地连续放置
        boolean feetSafe = true;
        if (playerFeet != null && world != null) {
            PendingClusterSnapshot cluster = new PendingClusterSnapshot(
                    pendingPacked, minX, minY, minZ, maxX, maxY, maxZ);
            ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery fq =
                    createFutureObstacleQuery(world, cluster, null);
            feetSafe = ProjectionMath.EnclosureSafetyPolicy.hasWalkableEscapeToExterior(
                    playerFeet.x, playerFeet.y, playerFeet.z, minX, minZ, maxX, maxZ, fq);
        }

        List<BuildCandidate> candidates = new ArrayList<>(list.size());
        int idx = 0;
        for (GhostProjection p : list) {
            boolean supported = world == null || hasAdjacentSupport(world, p.pos);
            boolean inInv = hasMatchingKey(playerInvStock, p.itemKey);
            double distSq = playerFeet != null ? p.pos.distSq(playerFeet) : 0.0;
            boolean nonOverlapping = playerFeet != null
                    && !(p.pos.x == playerFeet.x && p.pos.z == playerFeet.z
                    && (p.pos.y == playerFeet.y || p.pos.y == playerFeet.y + 1));
            boolean inPlaceReady = feetSafe && supported && inInv && nonOverlapping && distSq <= 16.0;
            long pk = ProjectionMath.EnclosureSafetyPolicy.packPos(p.pos.x, p.pos.y, p.pos.z);
            // 标记该投影是否属于需要留到内部顶盖完工后再封口的外墙观察窗，以及同层四周包围度（由内向外优先级）
            boolean deferred = deferredWindowSet.contains(pk);
            int interiorPriority = ProjectionMath.EnclosureSafetyPolicy.countOccupiedHorizontalNeighbors(
                    p.pos.x, p.pos.y, p.pos.z, pendingPacked, curSolid);
            candidates.add(new BuildCandidate(
                    idx++, p.pos.y, supported, inInv, distSq, inPlaceReady, deferred, interiorPriority));
        }
        int bestIdx = selectNextCandidateIndex(candidates);
        return bestIdx >= 0 && bestIdx < list.size() ? list.get(bestIdx) : null;
    }

    public synchronized GhostProjection pickNextReadyProjection(int dimensionId, BlockPos3 playerFeet,
                                                                Map<ItemKey, Integer> playerInvStock) {
        return pickNextReadyProjection(dimensionId, null, playerFeet, playerInvStock);
    }

    public synchronized GhostProjection pickNextReadyProjection(World world, BlockPos3 playerFeet,
                                                                Map<ItemKey, Integer> playerInvStock) {
        return pickNextReadyProjection(dimensionOf(world), world, playerFeet, playerInvStock);
    }

    /**
     * 采用自底向上且感知支撑面的排序策略，挑选下一个最佳可建造投影：
     * <ol>
     *   <li>在 {@code world} 中拥有相邻实心支撑方块（防止悬空无法放置）</li>
     *   <li>玩家背包内已有现成物品（无需合成即可零等待原地放置！）</li>
     *   <li>最低 Y 坐标优先（自底向上逐层施工）</li>
     *   <li>距 {@code playerFeet} 三维距离最近优先</li>
     * </ol>
     */
    public synchronized GhostProjection pickNextBuildable(World world, BlockPos3 playerFeet,
                                                          Map<ItemKey, Integer> playerInvStock) {
        return pickNextReadyProjection(world, playerFeet, playerInvStock);
    }

    private static boolean hasMatchingKey(Map<ItemKey, Integer> stock, ItemKey key) {
        if (stock == null || stock.isEmpty() || key == null) return false;
        if (key.meta != ItemKey.WILDCARD_META) {
            Integer exact = stock.get(key);
            if (exact != null && exact > 0) {
                return true;
            }
        }
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() > 0 && e.getKey().matches(key)) {
                return true;
            }
        }
        return false;
    }

    /** 用于确定性建造顺序评选的纯无头可测试候选记录。 */
    public static final class BuildCandidate {
        public final int index;
        public final int y;
        public final boolean hasSupport;
        public final boolean inInventory;
        public final double distSq;
        public final boolean inPlaceReady;
        /** 是否为保障空心多方块内部顶盖视线而暂缓封口的外墙立柱块。 */
        public final boolean deferredForInteriorAccess;
        /** 同层已被实心方块或待建投影占据的正交水平邻居数（0..4，越大越优先由内向外放置）。 */
        public final int interiorPriority;

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory, double distSq) {
            this(index, y, hasSupport, inInventory, distSq, false, false, 0);
        }

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory,
                              double distSq, boolean inPlaceReady) {
            this(index, y, hasSupport, inInventory, distSq, inPlaceReady, false, 0);
        }

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory,
                              double distSq, boolean inPlaceReady,
                              boolean deferredForInteriorAccess, int interiorPriority) {
            this.index = index;
            this.y = y;
            this.hasSupport = hasSupport;
            this.inInventory = inInventory;
            this.distSq = distSq;
            this.inPlaceReady = inPlaceReady;
            this.deferredForInteriorAccess = deferredForInteriorAccess;
            this.interiorPriority = interiorPriority;
        }
    }

    /** 纯建造顺序选择器（委托给无头工具类 {@link ProjectionMath}）。 */
    public static int selectNextCandidateIndex(List<BuildCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return -1;
        List<ProjectionMath.BuildCandidate> pure = new ArrayList<>(candidates.size());
        for (BuildCandidate c : candidates) {
            // 透传内部顶盖观察窗暂缓标志与同层由内向外包围优先级至纯数学选择器
            pure.add(new ProjectionMath.BuildCandidate(
                    c.index, c.y, c.hasSupport, c.inInventory, c.distSq, c.inPlaceReady,
                    c.deferredForInteriorAccess, c.interiorPriority));
        }
        return ProjectionMath.selectNextCandidateIndex(pure);
    }

    /** 标准平板法（Slab Method）射线与 AABB 相交检测；命中时返回距离 t >= 0，未命中返回 -1。 */
    public static double intersectAabb(double ox, double oy, double oz,
                                       double dx, double dy, double dz,
                                       double minX, double minY, double minZ,
                                       double maxX, double maxY, double maxZ) {
        return ProjectionMath.intersectAabb(ox, oy, oz, dx, dy, dz, minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static final int[][] ADJ6_OFFSETS = {
            {0, -1, 0}, {0, 1, 0}, {-1, 0, 0}, {1, 0, 0}, {0, 0, -1}, {0, 0, 1}
    };

    /**
     * 检查 {@code pos} 在 {@code dimensionId} 维度内是否至少有一个相邻的非 DONE / 非 FAILED 虚影投影，
     * 该邻居建成后即可为其提供实心支撑（Bug #17：支持链式悬空投影搭建）。
     */
    public synchronized boolean hasAdjacentPendingProjection(int dimensionId, BlockPos3 pos) {
        if (pos == null || projections.isEmpty()) return false;
        for (int[] off : ADJ6_OFFSETS) {
            GhostProjection adj = projections.get(
                    new DimPosKey(dimensionId, new BlockPos3(pos.x + off[0], pos.y + off[1], pos.z + off[2])));
            if (adj != null && adj.getStatus() != GhostProjection.Status.DONE
                    && adj.getStatus() != GhostProjection.Status.FAILED) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean hasAdjacentPendingProjection(BlockPos3 pos) {
        Integer liveDim = activeClientWorldDimensionOrNull();
        return hasAdjacentPendingProjection(liveDim != null ? liveDim.intValue() : 0, pos);
    }

    /**
     * 检查 {@code pos} 周围是否至少存在一个实心非液体相邻支撑方块，
     * 使玩家能够合规右键点击该支撑面将方块放置到 {@code pos}。
     */
    public static boolean hasAdjacentSupport(World world, BlockPos3 pos) {
        return findSupportFace(world, pos) != null;
    }

    public static final class SupportAnchor {
        public final BlockPos3 supportPos;
        /** 返回支撑方块 {@code supportPos} 上朝向目标位置 {@code pos} 的原版点击面下标（sideHit）。 */
        public final int sideHit;
        public final ForgeDirection fromTargetToSupport;

        public SupportAnchor(BlockPos3 supportPos, int sideHit, ForgeDirection fromTargetToSupport) {
            this.supportPos = supportPos;
            this.sideHit = sideHit;
            this.fromTargetToSupport = fromTargetToSupport;
        }
    }

    private static final ForgeDirection[] SUPPORT_SEARCH_ORDER = {
            ForgeDirection.DOWN,
            ForgeDirection.NORTH,
            ForgeDirection.SOUTH,
            ForgeDirection.EAST,
            ForgeDirection.WEST,
            ForgeDirection.UP
    };

    private static final ForgeDirection[] HORIZ_SEARCH_ORDER = {
            ForgeDirection.NORTH, ForgeDirection.SOUTH, ForgeDirection.EAST, ForgeDirection.WEST
    };

    /**
     * 为向 {@code targetPos} 放置方块寻找最佳相邻实心支撑方块与点击面。
     * 普通方块优先选用 {@code DOWN}（地面支撑），而 GT6 风格管道/线缆则优先依附相邻 GT 管道或机器！
     */
    public static SupportAnchor findSupportFace(World world, BlockPos3 targetPos) {
        return findSupportFace(world, targetPos, null);
    }

    public static SupportAnchor findSupportFace(World world, BlockPos3 targetPos, ItemStack prototype) {
        List<SupportAnchor> all = findAllSupportFaces(world, targetPos, prototype);
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * 按优先级顺序返回 {@code targetPos} 周围所有合法的相邻实心支撑锚点 {@link SupportAnchor}：
     * <ul>
     *   <li>匠魂浇注口优先水平依附冶炼炉排液口或流体储罐侧面；</li>
     *   <li>GT6 管道与线缆优先依附相邻格雷科技方块以触发放置即自动连通；</li>
     *   <li>其余普通方块/机器/外壳/线圈优先依附无 GUI 的纯实体相邻面（FIX-063 / BUG-063），
     *       仅在无纯实体相邻面时才回退依附带 TileEntity/GUI 的机器或仓室面并配合双端潜行右键放置。</li>
     * </ul>
     */
    public static List<SupportAnchor> findAllSupportFaces(World world, BlockPos3 targetPos, ItemStack prototype) {
        if (world == null || targetPos == null) return Collections.emptyList();
        boolean preferGtNeighbor = false;
        boolean isSearedFaucet = false;
        if (prototype != null && prototype.getItem() != null) {
            String reg = ItemKeyAdapter.getCachedRegistryId(prototype.getItem());
            int dmg = prototype.getItemDamage();
            if ("gregtech:gt.blockmachines".equals(reg) && dmg >= 1200 && dmg <= 6999) {
                preferGtNeighbor = true;
            } else if ("TConstruct:SearedBlock".equals(reg) && dmg == 1) {
                // Bug #53：匠魂浇注口必须水平依附在冶炼炉排液口或储罐侧面，绝不能向下依附在浇筑盆/浇筑台上！
                isSearedFaucet = true;
            }
        }
        List<SupportAnchor> out = new ArrayList<>(6);
        if (isSearedFaucet) {
            for (ForgeDirection dir : HORIZ_SEARCH_ORDER) {
                int sx = targetPos.x + dir.offsetX;
                int sy = targetPos.y + dir.offsetY;
                int sz = targetPos.z + dir.offsetZ;
                TileEntity te = world.getTileEntity(sx, sy, sz);
                if (te != null && (te.getClass().getName().endsWith("SmelteryDrainLogic")
                        || te instanceof net.minecraftforge.fluids.IFluidHandler)) {
                    out.add(new SupportAnchor(new BlockPos3(sx, sy, sz), dir.getOpposite().ordinal(), dir));
                }
            }
            if (!out.isEmpty()) return out;
        }

        int count = SUPPORT_SEARCH_ORDER.length;
        int[] indices = new int[count];
        boolean[] isSolid = new boolean[count];
        boolean[] isInteractive = new boolean[count];
        boolean[] isGtNeighbor = new boolean[count];
        SupportAnchor[] anchors = new SupportAnchor[count];
        for (int i = 0; i < count; i++) {
            indices[i] = i;
            ForgeDirection dir = SUPPORT_SEARCH_ORDER[i];
            int sx = targetPos.x + dir.offsetX;
            int sy = targetPos.y + dir.offsetY;
            int sz = targetPos.z + dir.offsetZ;
            if (sy < 0 || sy > 255) continue;
            Block b = world.getBlock(sx, sy, sz);
            if (b != null && !b.isAir(world, sx, sy, sz)
                    && !b.getMaterial().isLiquid()
                    && !b.isReplaceable(world, sx, sy, sz)) {
                BlockPos3 supPos = new BlockPos3(sx, sy, sz);
                isSolid[i] = true;
                anchors[i] = new SupportAnchor(supPos, dir.getOpposite().ordinal(), dir);
                isInteractive[i] = BlockPlaceAction.shouldSneakForSupport(world, supPos);
                if (preferGtNeighbor) {
                    TileEntity te = world.getTileEntity(sx, sy, sz);
                    isGtNeighbor[i] = GtMachineInspector.isGregTechTileEntity(te);
                }
            }
        }
        List<Integer> orderedIndices = BlockPlaceAction.InteractiveSupportPolicy
                .orderCandidateSupports(preferGtNeighbor, indices, isSolid, isInteractive, isGtNeighbor);
        for (Integer idx : orderedIndices) {
            if (idx != null && idx >= 0 && idx < count && anchors[idx] != null) {
                out.add(anchors[idx]);
            }
        }
        return out;
    }

    /**
     * 检查当前 {@code world} 中 {@code pos} 处的真实方块是否已匹配目标物品原型 {@code prototype}。
     * 同时兼容格雷科技 MetaTileEntity（按精确 MetaTileID 比对）与原版/模组普通方块。
     */
    public static boolean matchesWorldBlock(World world, BlockPos3 pos, ItemStack prototype) {
        if (world == null || pos == null || prototype == null || prototype.getItem() == null) {
            return false;
        }
        Block actualBlock = world.getBlock(pos.x, pos.y, pos.z);
        if (actualBlock == null || actualBlock.isAir(world, pos.x, pos.y, pos.z)) {
            return false;
        }

        // 格雷科技机器：ItemBlockMachines 的损伤值（damage）即对应 MetaTileEntity ID
        String regName = ItemKeyAdapter.getCachedRegistryId(prototype.getItem());
        if ("gregtech:gt.blockmachines".equals(regName)) {
            if (!GtMachineInspector.isGregTechLoaded()) return false;
            TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
            int actualMte = readGtMetaTileId(te);
            return actualMte > 0 && actualMte == prototype.getItemDamage();
        }

        Item item = prototype.getItem();
        if (item instanceof ItemBlock) {
            Block expectedBlock = ((ItemBlock) item).field_150939_a;
            if (actualBlock != expectedBlock) {
                return false;
            }
            if (!item.getHasSubtypes()) {
                return true;
            }
            int worldMeta = world.getBlockMetadata(pos.x, pos.y, pos.z);
            int protoDmg = prototype.getItemDamage();
            if (worldMeta == protoDmg) return true;
            try {
                if (actualBlock.damageDropped(worldMeta) == protoDmg) return true;
                if (actualBlock.getDamageValue(world, pos.x, pos.y, pos.z) == protoDmg) return true;
            } catch (Throwable ignored) {}
            return false;
        }
        // 非 ItemBlock 类的可放置物品（如炼药锅、酿造台、门、床、中继器、IC2 强化门等 ItemReed 派生类）
        try {
            if (actualBlock.getItem(world, pos.x, pos.y, pos.z) == item) {
                return true;
            }
            int worldMeta = world.getBlockMetadata(pos.x, pos.y, pos.z);
            if (actualBlock.getItemDropped(worldMeta, world.rand, 0) == item) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public enum FacingState { READY, WAIT, TURN, INVALID }

    /** 只对 GT 仓室和控制器使用扳手。普通单机可能被改变输出面，管道可能断开连接。 */
    public static FacingState facingState(World world, BlockPos3 pos, ForgeDirection desired) {
        if (desired == null || desired == ForgeDirection.UNKNOWN) return FacingState.READY;
        var tile = world.getTileEntity(pos.x, pos.y, pos.z);
        if (!(tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt)) return FacingState.READY;
        var machine = gt.getMetaTileEntity();
        if (machine == null) return FacingState.WAIT;
        if (!(machine instanceof gregtech.api.metatileentity.implementations.MTEHatch)
                && !(machine instanceof gregtech.api.metatileentity.implementations.MTEMultiBlockBase))
            return FacingState.READY;
        ForgeDirection actual = gt.getFrontFacing();
        if (actual == null || actual == ForgeDirection.UNKNOWN) return FacingState.WAIT;
        if (actual == desired) return FacingState.READY;
        return gt.isValidFacing(desired) ? FacingState.TURN : FacingState.INVALID;
    }

    static int readGtMetaTileId(TileEntity te) {
        if (te == null) return -1;
        try {
            if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                return ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileID();
            }
        } catch (LinkageError | RuntimeException ignored) {}
        return -1;
    }

    public static final class ProjectionRayHit {
        public final GhostProjection projection;
        public final ForgeDirection hitFace;
        public final double distance;

        public ProjectionRayHit(GhostProjection projection, ForgeDirection hitFace, double distance) {
            this.projection = projection;
            this.hitFace = hitFace;
            this.distance = distance;
        }
    }

    /** 从镜头起点 {@code origin} 沿 {@code dir} 发射射线检测方块，并同时计算命中的立方体表面。 */
    public synchronized ProjectionRayHit raycastProjectionWithFace(double ox, double oy, double oz,
                                                                   double dx, double dy, double dz,
                                                                   double maxDist) {
        Integer liveDim = activeClientWorldDimensionOrNull();
        return raycastProjectionWithFaceInternal(liveDim, ox, oy, oz, dx, dy, dz, maxDist);
    }

    public synchronized ProjectionRayHit raycastProjectionWithFace(int dimensionId,
                                                                   double ox, double oy, double oz,
                                                                   double dx, double dy, double dz,
                                                                   double maxDist) {
        return raycastProjectionWithFaceInternal(Integer.valueOf(dimensionId), ox, oy, oz, dx, dy, dz, maxDist);
    }

    private ProjectionRayHit raycastProjectionWithFaceInternal(Integer filterDim,
                                                               double ox, double oy, double oz,
                                                               double dx, double dy, double dz,
                                                               double maxDist) {
        double lenSq = dx * dx + dy * dy + dz * dz;
        if (lenSq < 1.0E-12) return null;
        double invLen = 1.0 / Math.sqrt(lenSq);
        double ux = dx * invLen, uy = dy * invLen, uz = dz * invLen;

        GhostProjection bestProj = null;
        ForgeDirection bestFace = ForgeDirection.UP;
        double bestT = maxDist;
        for (GhostProjection p : projections.values()) {
            if (filterDim != null && p.dimensionId != filterDim.intValue()) {
                continue;
            }
            double tmin = 0.0;
            double tmax = bestT;
            ForgeDirection entryFace = ForgeDirection.UP;

            // X 轴平板区间
            double bMinX = p.pos.x, bMaxX = p.pos.x + 1.0;
            if (Math.abs(ux) < 1.0E-9) {
                if (ox < bMinX || ox > bMaxX) continue;
            } else {
                double tx1 = (bMinX - ox) / ux;
                double tx2 = (bMaxX - ox) / ux;
                ForgeDirection f = ux > 0 ? ForgeDirection.WEST : ForgeDirection.EAST;
                if (tx1 > tx2) {
                    double tmp = tx1; tx1 = tx2; tx2 = tmp;
                }
                if (tx1 > tmin) {
                    tmin = tx1;
                    entryFace = f;
                }
                if (tx2 < tmax) tmax = tx2;
                if (tmin > tmax) continue;
            }

            // Y 轴平板区间
            double bMinY = p.pos.y, bMaxY = p.pos.y + 1.0;
            if (Math.abs(uy) < 1.0E-9) {
                if (oy < bMinY || oy > bMaxY) continue;
            } else {
                double ty1 = (bMinY - oy) / uy;
                double ty2 = (bMaxY - oy) / uy;
                ForgeDirection f = uy > 0 ? ForgeDirection.DOWN : ForgeDirection.UP;
                if (ty1 > ty2) {
                    double tmp = ty1; ty1 = ty2; ty2 = tmp;
                }
                if (ty1 > tmin) {
                    tmin = ty1;
                    entryFace = f;
                }
                if (ty2 < tmax) tmax = ty2;
                if (tmin > tmax) continue;
            }

            // Z 轴平板区间
            double bMinZ = p.pos.z, bMaxZ = p.pos.z + 1.0;
            if (Math.abs(uz) < 1.0E-9) {
                if (oz < bMinZ || oz > bMaxZ) continue;
            } else {
                double tz1 = (bMinZ - oz) / uz;
                double tz2 = (bMaxZ - oz) / uz;
                ForgeDirection f = uz > 0 ? ForgeDirection.NORTH : ForgeDirection.SOUTH;
                if (tz1 > tz2) {
                    double tmp = tz1; tz1 = tz2; tz2 = tmp;
                }
                if (tz1 > tmin) {
                    tmin = tz1;
                    entryFace = f;
                }
                if (tz2 < tmax) tmax = tz2;
                if (tmin > tmax) continue;
            }

            if (tmin >= 0.0 && tmin < bestT) {
                bestT = tmin;
                bestProj = p;
                bestFace = entryFace;
            }
        }
        return bestProj != null ? new ProjectionRayHit(bestProj, bestFace, bestT) : null;
    }

    /**
     * 从镜头起点 {@code origin} 沿单位方向向量 {@code dir} 对所有活动虚影投影的 AABB 进行射线检测。
     * 供 RTS 建造模式使用，使左键点击悬空虚影时也能直接将其移除。
     */
    public synchronized GhostProjection raycastProjection(double ox, double oy, double oz,
                                                          double dx, double dy, double dz,
                                                          double maxDist) {
        ProjectionRayHit h = raycastProjectionWithFace(ox, oy, oz, dx, dy, dz, maxDist);
        return h != null ? h.projection : null;
    }

    public synchronized GhostProjection raycastProjection(int dimensionId,
                                                          double ox, double oy, double oz,
                                                          double dx, double dy, double dz,
                                                          double maxDist) {
        ProjectionRayHit h = raycastProjectionWithFace(dimensionId, ox, oy, oz, dx, dy, dz, maxDist);
        return h != null ? h.projection : null;
    }

    public synchronized Map<ItemKey, Integer> summarizeMissingCounts() {
        Integer liveDim = activeClientWorldDimensionOrNull();
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        for (GhostProjection p : projections.values()) {
            if (liveDim != null && p.dimensionId != liveDim.intValue()) {
                continue;
            }
            if (p.getStatus() == GhostProjection.Status.DONE || p.getStatus() == GhostProjection.Status.FAILED) {
                continue;
            }
            p.addMaterials(counts);
        }
        return Collections.unmodifiableMap(counts);
    }
}
