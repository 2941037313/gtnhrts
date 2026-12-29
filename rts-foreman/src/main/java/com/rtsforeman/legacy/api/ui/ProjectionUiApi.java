package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 涵盖 RTS 虚影投影、AE2 零 GUI 直接选取方块（PickBlock）
 * 以及 StructureLib 全息投影仪 + AE2 多方块自动建造的完整 UI API。
 */
public final class ProjectionUiApi {
    private static final ProjectionUiApi INSTANCE = new ProjectionUiApi();

    public static final class ProjectionStatusSnapshot {
        public final boolean projectionModeEnabled;
        public final boolean autoBuildEnabled;
        public final boolean useAe2DirectPickBlock;
        public final boolean useStructureLibAutoBuild;
        public final ForgeDirection placementFacing;
        public final int totalCount;
        public final int pendingOrActiveCount;
        public final int failedCount;
        public final int undoCount;
        public final long lastUndoableSeq;
        public final BlockPos3 activeTargetPos;

        public ProjectionStatusSnapshot(boolean projectionModeEnabled,
                                        boolean autoBuildEnabled,
                                        boolean useAe2DirectPickBlock,
                                        boolean useStructureLibAutoBuild,
                                        ForgeDirection placementFacing,
                                        int totalCount,
                                        int pendingOrActiveCount,
                                        int failedCount,
                                        int undoCount,
                                        BlockPos3 activeTargetPos) {
            this(projectionModeEnabled, autoBuildEnabled, useAe2DirectPickBlock, useStructureLibAutoBuild,
                    placementFacing, totalCount, pendingOrActiveCount, failedCount, undoCount, 0L, activeTargetPos);
        }

        public ProjectionStatusSnapshot(boolean projectionModeEnabled,
                                        boolean autoBuildEnabled,
                                        boolean useAe2DirectPickBlock,
                                        boolean useStructureLibAutoBuild,
                                        ForgeDirection placementFacing,
                                        int totalCount,
                                        int pendingOrActiveCount,
                                        int failedCount,
                                        int undoCount,
                                        long lastUndoableSeq,
                                        BlockPos3 activeTargetPos) {
            this.projectionModeEnabled = projectionModeEnabled;
            this.autoBuildEnabled = autoBuildEnabled;
            this.useAe2DirectPickBlock = useAe2DirectPickBlock;
            this.useStructureLibAutoBuild = useStructureLibAutoBuild;
            this.placementFacing = placementFacing;
            this.totalCount = totalCount;
            this.pendingOrActiveCount = pendingOrActiveCount;
            this.failedCount = failedCount;
            this.undoCount = undoCount;
            this.lastUndoableSeq = lastUndoableSeq;
            this.activeTargetPos = activeTargetPos;
        }
    }

    public static final class ProjectionEntrySnapshot {
        public final BlockPos3 pos;
        public final ItemKey itemKey;
        public final String displayName;
        public final ForgeDirection desiredFacing;
        public final String groupLabel;
        public final GhostProjection.Status status;
        public final String statusDetail;
        public final int dimensionId;
        public final boolean active;

        public ProjectionEntrySnapshot(GhostProjection gp, boolean active) {
            this.pos = gp.pos;
            this.itemKey = gp.itemKey;
            this.displayName = gp.itemKey != null ? gp.itemKey.displayName : "";
            this.desiredFacing = gp.getDesiredFacing();
            this.groupLabel = gp.groupLabel;
            this.status = gp.getStatus();
            this.statusDetail = gp.getStatusDetail();
            this.dimensionId = gp.dimensionId;
            this.active = active;
        }
    }

    private ProjectionUiApi() {}

    public static ProjectionUiApi get() {
        return INSTANCE;
    }

    private static Integer activeDimensionOrNull() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.theWorld != null && mc.theWorld.provider != null) {
                return Integer.valueOf(mc.theWorld.provider.dimensionId);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public ProjectionStatusSnapshot getStatus() {
        ProjectionManager pm = ProjectionManager.get();
        Integer dim = activeDimensionOrNull();
        int total = dim != null ? pm.size(dim.intValue()) : pm.size();
        int pending = dim != null ? pm.countPendingOrActive(dim.intValue()) : pm.countPendingOrActive();
        int failed = dim != null ? pm.countFailed(dim.intValue()) : pm.countFailed();
        return new ProjectionStatusSnapshot(
                pm.isProjectionModeEnabled(),
                pm.isAutoBuildEnabled(),
                pm.isUseAe2DirectPickBlock(),
                pm.isUseStructureLibAutoBuild(),
                pm.getPlacementFacing(),
                total,
                pending,
                failed,
                pm.getUndoCount(),
                pm.getLastUndoableSeq(),
                pm.getActiveTargetPos());
    }

    public List<ProjectionEntrySnapshot> getAllProjections() {
        ProjectionManager pm = ProjectionManager.get();
        BlockPos3 activePos = pm.getActiveTargetPos();
        Integer dim = activeDimensionOrNull();
        List<GhostProjection> raw = dim != null ? pm.getAllProjections(dim.intValue()) : pm.getAllProjections();
        List<ProjectionEntrySnapshot> out = new ArrayList<>(raw.size());
        for (GhostProjection gp : raw) {
            out.add(new ProjectionEntrySnapshot(gp, gp.pos.equals(activePos)));
        }
        return Collections.unmodifiableList(out);
    }

    public void setProjectionModeEnabled(boolean enabled) {
        ProjectionManager.get().setProjectionModeEnabled(enabled);
    }

    public boolean toggleProjectionMode() {
        return ProjectionManager.get().toggleProjectionMode();
    }

    public void setAutoBuildEnabled(boolean enabled) {
        ProjectionManager.get().setAutoBuildEnabled(enabled);
    }

    public boolean toggleAutoBuild() {
        return ProjectionManager.get().toggleAutoBuild();
    }

    public void setUseAe2DirectPickBlock(boolean enabled) {
        ProjectionManager.get().setUseAe2DirectPickBlock(enabled);
    }

    public void setUseStructureLibAutoBuild(boolean enabled) {
        ProjectionManager.get().setUseStructureLibAutoBuild(enabled);
    }

    public void setPlacementFacing(ForgeDirection facing) {
        ProjectionManager.get().setPlacementFacing(facing);
    }

    public ForgeDirection rotatePlacementFacing(int quarterTurns) {
        return ProjectionManager.get().rotatePlacementFacing(quarterTurns);
    }

    public UiActionResult addProjection(BlockPos3 pos, ItemKey itemKey, ForgeDirection facing, String groupLabel) {
        if (itemKey == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("方块 ItemKey 不能为空。", "Block ItemKey cannot be null."));
        ItemStack stack = ItemKeyAdapter.toStack(itemKey);
        return addProjection(pos, stack, facing, groupLabel);
    }

    public UiActionResult addProjection(BlockPos3 pos, ItemStack prototype, ForgeDirection facing, String groupLabel) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return UiActionResult.notInWorld();
        if (pos == null || prototype == null || !(prototype.getItem() instanceof ItemBlock)) {
            return UiActionResult.fail("INVALID_BLOCK", RtsI18n.zhEn("提供的物品不是可放置方块。", "Provided item is not a placeable block."));
        }
        ForgeDirection dir = facing != null ? facing : ProjectionManager.get().getPlacementFacing();
        GhostProjection gp = ProjectionManager.get().addProjection(
                mc.theWorld, pos, prototype, dir, groupLabel != null ? groupLabel : "", false);
        return gp != null
                ? UiActionResult.ok(RtsI18n.zhEn("已添加幽灵投影: ", "Added ghost projection: ") + gp.itemKey.displayName + " @" + pos)
                : UiActionResult.fail("SKIPPED", RtsI18n.zhEn("该位置已存在目标方块或无法创建投影。", "Target block already exists at this position or cannot create projection."));
    }

    public UiActionResult rotateProjection(BlockPos3 pos, int quarterTurns) {
        GhostProjection gp = ProjectionManager.get().rotateProjection(pos, quarterTurns, false);
        return gp != null
                ? UiActionResult.ok(RtsI18n.zhEn("已旋转投影朝向为: ", "Rotated projection facing to: ") + gp.getDesiredFacing())
                : UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("坐标 " + pos + " 处没有投影。", "No projection found at " + pos + "."));
    }

    public UiActionResult removeProjection(BlockPos3 pos) {
        GhostProjection gp = ProjectionManager.get().removeProjection(pos);
        return gp != null
                ? UiActionResult.ok(RtsI18n.zhEn("已移除投影 @", "Removed projection @") + pos)
                : UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("坐标 " + pos + " 处没有投影。", "No projection found at " + pos + "."));
    }

    public int removeProjectionsIn(Collection<BlockPos3> positions) {
        return ProjectionManager.get().removeProjectionsIn(positions, false);
    }

    public void clearAll() {
        ProjectionManager.get().clearAll();
    }

    public int clearFailed() {
        return ProjectionManager.get().clearFailed();
    }

    public int retryFailed() {
        return ProjectionManager.get().retryFailed();
    }

    public boolean undoLastAction() {
        return ProjectionManager.get().undoLastAction();
    }

    public int getUndoCount() {
        return ProjectionManager.get().getUndoCount();
    }

    public long getLastUndoableSeq() {
        return ProjectionManager.get().getLastUndoableSeq();
    }

    public UiActionResult startStructureLibAutoBuild(BlockPos3 controllerPos, int maxClicks) {
        if (controllerPos == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("控制器坐标不能为空。", "Controller coordinates cannot be null."));
        int clicks = Math.max(1, Math.min(200, maxClicks));
        boolean ok = TaskManager.get().startStructureLibAutoBuild(controllerPos, clicks);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动全息投影仪多方块自动建造 @", "Started StructureLib hologram multiblock auto-build @") + controllerPos)
                : UiActionResult.fail("AUTOBUILD_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult startStructureLibAutoBuildLookedBlock(int maxClicks) {
        BlockPos3 pos = WorldNavUiApi.get().getLookedBlockPos();
        if (pos == null) return UiActionResult.fail("NO_TARGET", RtsI18n.zhEn("准星未指向任何多方块控制器。", "Crosshair is not pointing at any multiblock controller."));
        return startStructureLibAutoBuild(pos, maxClicks);
    }
}
