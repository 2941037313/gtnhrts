package com.gtnhrts.api.ui;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.projection.DemolitionManager;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Complete UI API for GTNH Surgical 1x1 Demolition Queue (WailaHarvestability tool/level matching,
 * AoE tool safety exclusion, target-locked breaking, and top-down ordering).
 */
public final class DemolitionUiApi {
    private static final DemolitionUiApi INSTANCE = new DemolitionUiApi();

    public static final class DemolitionStatusSnapshot {
        public final boolean autoDemolishEnabled;
        public final boolean avoidAoETools;
        public final int postBreakCooldownTicks;
        public final int queueSize;
        public final int undoCount;
        public final long lastUndoableSeq;
        public final BlockPos3 activeTargetPos;

        public DemolitionStatusSnapshot(boolean autoDemolishEnabled,
                                        boolean avoidAoETools,
                                        int postBreakCooldownTicks,
                                        int queueSize,
                                        BlockPos3 activeTargetPos) {
            this(autoDemolishEnabled, avoidAoETools, postBreakCooldownTicks, queueSize, 0, 0L, activeTargetPos);
        }

        public DemolitionStatusSnapshot(boolean autoDemolishEnabled,
                                        boolean avoidAoETools,
                                        int postBreakCooldownTicks,
                                        int queueSize,
                                        int undoCount,
                                        long lastUndoableSeq,
                                        BlockPos3 activeTargetPos) {
            this.autoDemolishEnabled = autoDemolishEnabled;
            this.avoidAoETools = avoidAoETools;
            this.postBreakCooldownTicks = postBreakCooldownTicks;
            this.queueSize = queueSize;
            this.undoCount = undoCount;
            this.lastUndoableSeq = lastUndoableSeq;
            this.activeTargetPos = activeTargetPos;
        }
    }

    public static final class DemolitionEntrySnapshot {
        public final BlockPos3 pos;
        public final String label;
        public final DemolitionManager.Status status;
        public final String statusDetail;
        public final int dimensionId;
        public final boolean active;

        public DemolitionEntrySnapshot(DemolitionManager.DemolitionTarget dt, boolean active) {
            this.pos = dt.pos;
            this.label = dt.label;
            this.status = dt.getStatus();
            this.statusDetail = dt.getStatusDetail();
            this.dimensionId = dt.dimensionId;
            this.active = active;
        }
    }

    private DemolitionUiApi() {}

    public static DemolitionUiApi get() {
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

    public DemolitionStatusSnapshot getStatus() {
        DemolitionManager dm = DemolitionManager.get();
        Integer dim = activeDimensionOrNull();
        int qSize = dim != null ? dm.size(dim.intValue()) : dm.size();
        return new DemolitionStatusSnapshot(
                dm.isAutoDemolishEnabled(),
                RtsConfig.avoidAoEToolsForDemolition,
                RtsConfig.demolitionPostBreakCooldownTicks,
                qSize,
                dm.getUndoCount(),
                dm.getLastUndoableSeq(),
                dm.getActiveTargetPos());
    }

    public List<DemolitionEntrySnapshot> getAllTargets() {
        DemolitionManager dm = DemolitionManager.get();
        BlockPos3 active = dm.getActiveTargetPos();
        Integer dim = activeDimensionOrNull();
        List<DemolitionManager.DemolitionTarget> raw = dim != null
                ? dm.getAllTargets(dim.intValue())
                : dm.getAllTargets();
        List<DemolitionEntrySnapshot> out = new ArrayList<>(raw.size());
        for (DemolitionManager.DemolitionTarget dt : raw) {
            out.add(new DemolitionEntrySnapshot(dt, dt.pos.equals(active)));
        }
        return Collections.unmodifiableList(out);
    }

    public void setAutoDemolishEnabled(boolean enabled) {
        DemolitionManager.get().setAutoDemolishEnabled(enabled);
    }

    public boolean toggleAutoDemolish() {
        return DemolitionManager.get().toggleAutoDemolish();
    }

    public void setAvoidAoETools(boolean avoid) {
        RtsConfig.avoidAoEToolsForDemolition = avoid;
        RtsConfig.save();
    }

    public void setPostBreakCooldownTicks(int ticks) {
        RtsConfig.demolitionPostBreakCooldownTicks = Math.max(0, Math.min(10, ticks));
        RtsConfig.save();
    }

    public UiActionResult addBlock(BlockPos3 pos) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return UiActionResult.notInWorld();
        if (pos == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("坐标不能为空。", "Coordinates cannot be null."));
        DemolitionManager.DemolitionTarget dt = DemolitionManager.get().addTarget(mc.theWorld, pos, false);
        return dt != null
                ? UiActionResult.ok(RtsI18n.zhEn("已加入拆除队列: ", "Added to demolition queue: ") + dt.label + " @" + pos)
                : UiActionResult.fail("NOT_DEMOLISHABLE", RtsI18n.zhEn("该方块不可拆除或已被被动黑名单保护。", "Block cannot be demolished or is protected by passive blacklist."));
    }

    public UiActionResult addBox(BlockPos3 corner1, BlockPos3 corner2) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return UiActionResult.notInWorld();
        int added = DemolitionManager.get().addBox(mc.theWorld, corner1, corner2, false);
        return added > 0
                ? UiActionResult.ok(RtsI18n.zhEn("已批量加入 " + added + " 个方块至安全拆除队列。",
                        "Added " + added + " blocks to surgical demolition queue."))
                : UiActionResult.fail("EMPTY_BOX", RtsI18n.zhEn("选区内没有可拆除的合法方块。", "No demolishable blocks found in selection."));
    }

    public UiActionResult addConnectedSameBlock(BlockPos3 seed, int maxBlocks) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return UiActionResult.notInWorld();
        int added = DemolitionManager.get().addConnectedSameBlock(mc.theWorld, seed, maxBlocks, false);
        return added > 0
                ? UiActionResult.ok(RtsI18n.zhEn("已连锁加入 " + added + " 个同类方块至拆除队列。",
                        "Chain-added " + added + " matching blocks to demolition queue."))
                : UiActionResult.fail("EMPTY_CHAIN", RtsI18n.zhEn("起点方块不可拆除。", "Seed block cannot be demolished."));
    }

    public UiActionResult removeTarget(BlockPos3 pos) {
        DemolitionManager.DemolitionTarget removed = DemolitionManager.get().removeTarget(pos);
        return removed != null
                ? UiActionResult.ok(RtsI18n.zhEn("已移出拆除队列 @", "Removed from demolition queue @") + pos)
                : UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("坐标 " + pos + " 不在拆除队列中。", "Position " + pos + " is not in demolition queue."));
    }

    public void clearAll() {
        DemolitionManager.get().clearAll();
    }

    public int retryFailed() {
        return DemolitionManager.get().retryFailed();
    }

    public boolean undoLastAction() {
        return DemolitionManager.get().undoLastAction();
    }

    public boolean undoLastAdd() {
        return DemolitionManager.get().undoLastAdd();
    }

    public int getUndoCount() {
        return DemolitionManager.get().getUndoCount();
    }

    public long getLastUndoableSeq() {
        return DemolitionManager.get().getLastUndoableSeq();
    }

    public UiActionResult mineSingleBlockNow(BlockPos3 pos) {
        if (pos == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("坐标不能为空。", "Coordinates cannot be null."));
        boolean ok = TaskManager.get().startMineBlock(pos);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已开始精确拆除单个方块 @", "Started demolishing block @") + pos)
                : UiActionResult.fail("MINE_FAILED", TaskManager.get().getLastNotice());
    }
}
