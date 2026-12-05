package com.gtnhrts.projection;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.world.GtMachineInspector;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import com.rtsbuilding.rtsbuilding.client.rendering.animation.PlacementAnimationRenderer;
import com.rtsbuilding.rtsbuilding.platform.block.BlockState;
import com.rtsbuilding.rtsbuilding.platform.math.BlockPos;
import net.minecraft.init.Blocks;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-side registry and build-order scheduler for legit Ghost Projections.
 *
 * <p>All placements from RTS Builder (single machines, quick-build shapes, blueprints,
 * and GTNH Planner production lines) land here as persistent translucent ghosts instead
 * of conjuring blocks server-side. {@link TaskManager} watches this manager and drives
 * auto-crafting ({@code ProductionJob}) + Baritone physical placement ({@code BlockPlaceAction}).</p>
 */
public final class ProjectionManager {
    private static final ProjectionManager INSTANCE = new ProjectionManager();
    public static final int MAX_AUTO_RETRIES = 3;
    private static final int MAX_UNDO_HISTORY = 32;
    private static final java.util.concurrent.atomic.AtomicLong SHARED_UNDO_SEQ =
            new java.util.concurrent.atomic.AtomicLong(0L);

    /** Returns the next process-wide monotonic undo sequence shared across ProjectionManager and DemolitionManager. */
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

    /** Clears all transient session projections and undo history when unloading/disconnecting from a world. */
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

    /** When true and player carries a linked AE2 Wireless Terminal, pull RTS projection items directly via AE2 PacketPickBlock! */
    public boolean isUseAe2DirectPickBlock() {
        return com.gtnhrts.RtsConfig.useAe2DirectPickBlock;
    }

    public void setUseAe2DirectPickBlock(boolean enabled) {
        com.gtnhrts.RtsConfig.useAe2DirectPickBlock = enabled;
        com.gtnhrts.RtsConfig.save();
    }

    /** When true, after placing a GT multiblock controller, auto-trigger GTNH's native StructureLib + AE2 auto-builder! */
    public boolean isUseStructureLibAutoBuild() {
        return com.gtnhrts.RtsConfig.useStructureLibAutoBuild;
    }

    public void setUseStructureLibAutoBuild(boolean enabled) {
        com.gtnhrts.RtsConfig.useStructureLibAutoBuild = enabled;
        com.gtnhrts.RtsConfig.save();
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
     * Rotates an already-placed ghost projection's desired horizontal facing in-place
     * (+1 = 90 deg clockwise, -1 = 90 deg counter-clockwise).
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

    /** Directly sets a placed projection's facing (used by the 4-way Compass Facing Wheel). */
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
     * Pure client-side Ctrl+Z undo for projection add / batch-add / remove / rotate operations.
     * Skips stale/no-op entries (e.g. already-built positions where {@code removed == 0}) and
     * reports via HUD Toast instead of spamming vanilla chat.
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

    /** Batch-removes all projections matching {@code positions} with shrink-out animations and undo support. */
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

    /** Zero-allocation snapshot helper for {@link ProjectionRenderer} filtered to active dimension. */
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

    /** Zero-allocation snapshot helper for {@link ProjectionRenderer}. */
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
            if (p.getStatus() != GhostProjection.Status.DONE && p.itemKey.matches(key)) {
                count++;
            }
        }
        return count;
    }

    public synchronized int countQueuedFor(int dimensionId, ItemKey key) {
        if (key == null) return 0;
        int count = 0;
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId == dimensionId
                    && p.getStatus() != GhostProjection.Status.DONE
                    && p.itemKey.matches(key)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Adds or replaces a single ghost projection in the world (with optional chat notification).
     */
    public GhostProjection addProjection(World world, BlockPos3 pos, ItemStack prototype,
                                         ForgeDirection facing, String groupLabel, boolean notifyChat) {
        if (pos == null || prototype == null || prototype.getItem() == null) return null;
        if (world != null && matchesWorldBlock(world, pos, prototype)) {
            return null;
        }
        ItemKey key = ItemKeyAdapter.fromStack(prototype);
        if (key == null) return null;
        int dimId = dimensionOf(world);
        GhostProjection proj = new GhostProjection(pos, key, prototype, facing, groupLabel, dimId);
        DimPosKey mapKey = new DimPosKey(dimId, pos);
        synchronized (this) {
            // Bug #17: Do not overwrite an actively placing/crafting projection at the exact same coordinate!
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

    /** Pure headless-friendly overload (for batch builders and unit tests). */
    public synchronized void addProjectionDirect(GhostProjection proj) {
        if (proj == null || proj.pos == null) return;
        projections.put(new DimPosKey(proj.dimensionId, proj.pos), proj);
    }

    /** Headless-friendly add that also records an undoable ADD_BATCH entry with a monotonic sequence number. */
    public synchronized GhostProjection addProjectionUndoableHeadless(GhostProjection proj) {
        if (proj == null || proj.pos == null) return null;
        projections.put(new DimPosKey(proj.dimensionId, proj.pos), proj);
        lastAddedTimeMs = System.currentTimeMillis();
        pushUndo(new UndoAction(UndoKind.ADD_BATCH, Collections.singletonList(proj), 0, null, null, nextUndoSequence()));
        return proj;
    }

    /**
     * Adds a batch of projections (from Quick-Build shape, Blueprint, or GTNH Planner whole-line)
     * skipping positions that already match the desired block in {@code world}.
     */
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
                if (world != null && proj.prototype != null && matchesWorldBlock(world, proj.pos, proj.prototype)) {
                    continue;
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

    /** Routes 3D projection feedback cleanly to TRM-UI HUD Toast instead of spamming vanilla chat. */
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
            com.gtnhrts.ui.screen.Builder3DHud.postGlobalToast(clean);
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
     * Checks every active projection in {@code world}'s dimension against the live world; removes projections
     * that are now built and wakes auto-retryable failed projections whose backoff timer has elapsed.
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
            if (p.prototype != null && matchesWorldBlock(world, p.pos, p.prototype)) {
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

    /**
     * Picks the best next ready projection in {@code dimensionId} using bottom-up support-aware ordering.
     */
    public synchronized GhostProjection pickNextReadyProjection(int dimensionId, World world,
                                                                BlockPos3 playerFeet,
                                                                Map<ItemKey, Integer> playerInvStock) {
        if (projections.isEmpty()) return null;
        List<GhostProjection> list = new ArrayList<>(projections.size());
        List<BuildCandidate> candidates = new ArrayList<>(projections.size());
        int idx = 0;
        for (GhostProjection p : projections.values()) {
            if (p.dimensionId != dimensionId) {
                continue;
            }
            if (p.getStatus() == GhostProjection.Status.DONE || p.getStatus() == GhostProjection.Status.FAILED) {
                continue;
            }
            boolean supported = world == null || hasAdjacentSupport(world, p.pos);
            boolean inInv = hasMatchingKey(playerInvStock, p.itemKey);
            double distSq = playerFeet != null ? p.pos.distSq(playerFeet) : 0.0;
            boolean nonOverlapping = playerFeet != null
                    && !(p.pos.x == playerFeet.x && p.pos.z == playerFeet.z
                    && (p.pos.y == playerFeet.y || p.pos.y == playerFeet.y + 1));
            boolean inPlaceReady = supported && inInv && nonOverlapping && distSq <= 16.0;
            list.add(p);
            candidates.add(new BuildCandidate(idx++, p.pos.y, supported, inInv, distSq, inPlaceReady));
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
     * Picks the best next buildable projection using bottom-up support-aware ordering:
     * <ol>
     *   <li>Has an adjacent solid support block in {@code world} (prevents floating blocks)</li>
     *   <li>Item is already present in player inventory (instant zero-craft placement!)</li>
     *   <li>Lowest Y coordinate (bottom-up construction)</li>
     *   <li>Nearest 3D distance to {@code playerFeet}</li>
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

    /** Pure headless-testable candidate record for deterministic build-order selection. */
    public static final class BuildCandidate {
        public final int index;
        public final int y;
        public final boolean hasSupport;
        public final boolean inInventory;
        public final double distSq;
        public final boolean inPlaceReady;

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory, double distSq) {
            this(index, y, hasSupport, inInventory, distSq, false);
        }

        public BuildCandidate(int index, int y, boolean hasSupport, boolean inInventory,
                              double distSq, boolean inPlaceReady) {
            this.index = index;
            this.y = y;
            this.hasSupport = hasSupport;
            this.inInventory = inInventory;
            this.distSq = distSq;
            this.inPlaceReady = inPlaceReady;
        }
    }

    /** Pure build-order selector (delegates to headless {@link ProjectionMath}). */
    public static int selectNextCandidateIndex(List<BuildCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return -1;
        List<ProjectionMath.BuildCandidate> pure = new ArrayList<>(candidates.size());
        for (BuildCandidate c : candidates) {
            pure.add(new ProjectionMath.BuildCandidate(
                    c.index, c.y, c.hasSupport, c.inInventory, c.distSq, c.inPlaceReady));
        }
        return ProjectionMath.selectNextCandidateIndex(pure);
    }

    /** Standard slab-method ray-AABB intersection; returns distance t >= 0 or -1 if no hit. */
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
     * Checks whether {@code pos} has at least one adjacent non-DONE/non-FAILED ghost projection
     * in {@code dimensionId} that will provide solid support once built (Bug #17: chained mid-air projections).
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
     * Checks whether {@code pos} has at least one solid non-liquid adjacent support block
     * that a player can legitimately right-click to place a block into {@code pos}.
     */
    public static boolean hasAdjacentSupport(World world, BlockPos3 pos) {
        return findSupportFace(world, pos) != null;
    }

    public static final class SupportAnchor {
        public final BlockPos3 supportPos;
        /** Vanilla sideHit index on {@code supportPos} facing toward target {@code pos}. */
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
     * Finds the best adjacent solid support block + click face to place a block into {@code targetPos}.
     * Prefers {@code DOWN} (floor support) for normal blocks, or an adjacent GT Pipe/Machine for GT6 pipes/cables!
     */
    public static SupportAnchor findSupportFace(World world, BlockPos3 targetPos) {
        return findSupportFace(world, targetPos, null);
    }

    public static SupportAnchor findSupportFace(World world, BlockPos3 targetPos, ItemStack prototype) {
        if (world == null || targetPos == null) return null;
        boolean preferGtNeighbor = false;
        boolean preferHorizontalFluidNeighbor = false;
        if (prototype != null && prototype.getItem() != null) {
            String reg = ItemKeyAdapter.getCachedRegistryId(prototype.getItem());
            int dmg = prototype.getItemDamage();
            if ("gregtech:gt.blockmachines".equals(reg) && dmg >= 1200 && dmg <= 6999) {
                preferGtNeighbor = true;
            } else if ("TConstruct:SearedBlock".equals(reg) && dmg == 1) {
                // Bug #53: Seared Faucets must attach horizontally to a Smeltery Drain / Tank, never DOWN onto a Casting Basin/Table!
                preferHorizontalFluidNeighbor = true;
            }
        }
        if (preferHorizontalFluidNeighbor) {
            for (ForgeDirection dir : HORIZ_SEARCH_ORDER) {
                int sx = targetPos.x + dir.offsetX;
                int sy = targetPos.y + dir.offsetY;
                int sz = targetPos.z + dir.offsetZ;
                TileEntity te = world.getTileEntity(sx, sy, sz);
                if (te != null && (te.getClass().getName().endsWith("SmelteryDrainLogic")
                        || te instanceof net.minecraftforge.fluids.IFluidHandler)) {
                    int sideHit = dir.getOpposite().ordinal();
                    return new SupportAnchor(new BlockPos3(sx, sy, sz), sideHit, dir);
                }
            }
        }
        if (preferGtNeighbor) {
            for (ForgeDirection dir : SUPPORT_SEARCH_ORDER) {
                int sx = targetPos.x + dir.offsetX;
                int sy = targetPos.y + dir.offsetY;
                int sz = targetPos.z + dir.offsetZ;
                if (sy < 0 || sy > 255) continue;
                TileEntity te = world.getTileEntity(sx, sy, sz);
                if (GtMachineInspector.isGregTechTileEntity(te)) {
                    int sideHit = dir.getOpposite().ordinal();
                    return new SupportAnchor(new BlockPos3(sx, sy, sz), sideHit, dir);
                }
            }
        }
        for (ForgeDirection dir : SUPPORT_SEARCH_ORDER) {
            int sx = targetPos.x + dir.offsetX;
            int sy = targetPos.y + dir.offsetY;
            int sz = targetPos.z + dir.offsetZ;
            if (sy < 0 || sy > 255) continue;
            Block b = world.getBlock(sx, sy, sz);
            if (b != null && !b.isAir(world, sx, sy, sz)
                    && !b.getMaterial().isLiquid()
                    && !b.isReplaceable(world, sx, sy, sz)) {
                int sideHit = dir.getOpposite().ordinal();
                return new SupportAnchor(new BlockPos3(sx, sy, sz), sideHit, dir);
            }
        }
        return null;
    }

    /**
     * Returns all valid adjacent solid {@link SupportAnchor}s around {@code targetPos} in priority order,
     * allowing {@link com.gtnhrts.execution.actions.BlockPlaceAction} to pick an alternative visible support
     * face immediately in-place when the primary face's line-of-sight is occluded.
     */
    public static List<SupportAnchor> findAllSupportFaces(World world, BlockPos3 targetPos, ItemStack prototype) {
        if (world == null || targetPos == null) return Collections.emptyList();
        boolean isSearedFaucet = false;
        if (prototype != null && prototype.getItem() != null) {
            String reg = ItemKeyAdapter.getCachedRegistryId(prototype.getItem());
            if ("TConstruct:SearedBlock".equals(reg) && prototype.getItemDamage() == 1) {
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
        for (ForgeDirection dir : SUPPORT_SEARCH_ORDER) {
            int sx = targetPos.x + dir.offsetX;
            int sy = targetPos.y + dir.offsetY;
            int sz = targetPos.z + dir.offsetZ;
            if (sy < 0 || sy > 255) continue;
            Block b = world.getBlock(sx, sy, sz);
            if (b != null && !b.isAir(world, sx, sy, sz)
                    && !b.getMaterial().isLiquid()
                    && !b.isReplaceable(world, sx, sy, sz)) {
                out.add(new SupportAnchor(new BlockPos3(sx, sy, sz), dir.getOpposite().ordinal(), dir));
            }
        }
        return out;
    }

    /**
     * Checks whether the block currently in {@code world} at {@code pos} matches {@code prototype}.
     * Handles both GregTech MetaTileEntities (by exact MetaTileID) and vanilla/modded blocks.
     */
    public static boolean matchesWorldBlock(World world, BlockPos3 pos, ItemStack prototype) {
        if (world == null || pos == null || prototype == null || prototype.getItem() == null) {
            return false;
        }
        Block actualBlock = world.getBlock(pos.x, pos.y, pos.z);
        if (actualBlock == null || actualBlock.isAir(world, pos.x, pos.y, pos.z)) {
            return false;
        }

        // GregTech machines: ItemBlockMachines damage == MetaTileEntity ID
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
        // Non-ItemBlock placeable items (ItemReed such as Cauldron, Brewing Stand, Doors, Beds, Repeaters, IC2 Reinforced Door)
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

    private static int readGtMetaTileId(TileEntity te) {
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

    /** Raycasts from camera {@code origin} along {@code dir}, also computing the struck cube face. */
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

            // X slab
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

            // Y slab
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

            // Z slab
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
     * Raycasts from camera {@code origin} along unit {@code dir} against all active ghost projection AABBs.
     * Used in RTS Builder so left-clicking a ghost removes it even if it is floating in mid-air.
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
            counts.merge(p.itemKey, 1, Integer::sum);
        }
        return Collections.unmodifiableMap(counts);
    }
}
