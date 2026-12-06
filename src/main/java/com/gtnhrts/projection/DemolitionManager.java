package com.gtnhrts.projection;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.GtnhToolMatcher;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.world.PassiveBlacklistStore;
import net.minecraft.block.Block;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure client-side RTS Demolition Queue Manager (symmetric to {@link ProjectionManager}).
 *
 * <p>Manages real world blocks queued for legit Survival dismantling from the RTS Builder camera
 * (single-block click, Ultimine connected flood-fill, 3D area-mine box, and shape destroy).
 * Executes top-down (highest Y first, nearest horizontal distance) using {@link GtnhToolMatcher}
 * + {@link com.gtnhrts.execution.actions.MineBlockAction}'s surgical target-locked breaking so
 * ultra-fast tools NEVER break adjacent blocks!</p>
 */
public final class DemolitionManager {
    private static final DemolitionManager INSTANCE = new DemolitionManager();
    public static final int MAX_AUTO_RETRIES = 3;
    private static final int MAX_UNDO_HISTORY = 32;

    public enum Status {
        PENDING,
        FETCHING_TOOL,
        DEMOLISHING,
        DONE,
        FAILED
    }

    public enum UndoKind {
        ADD,
        RESTORE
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

    private static final class UndoAction {
        final UndoKind kind;
        final List<DemolitionTarget> snapshots;
        final long seq;

        UndoAction(UndoKind kind, List<DemolitionTarget> snapshots, long seq) {
            this.kind = kind;
            this.snapshots = snapshots;
            this.seq = seq;
        }
    }

    public static final class DemolitionTarget {
        public final BlockPos3 pos;
        public final String label;
        public final int dimensionId;
        private Status status = Status.PENDING;
        private String statusDetail = "";
        private int failCount;
        private long nextRetryMs;

        public DemolitionTarget(BlockPos3 pos, String label) {
            this(pos, label, 0);
        }

        public DemolitionTarget(BlockPos3 pos, String label, int dimensionId) {
            this.pos = pos;
            this.label = label != null ? label : "";
            this.dimensionId = dimensionId;
        }

        public Status getStatus() {
            return status;
        }

        public String getStatusDetail() {
            return statusDetail;
        }

        public void setStatus(Status st, String detail) {
            this.status = st != null ? st : Status.PENDING;
            this.statusDetail = detail != null ? detail : "";
        }

        public void recordFailure(String detail, long backoffMs) {
            this.failCount++;
            this.status = Status.FAILED;
            this.statusDetail = detail != null ? detail : "";
            this.nextRetryMs = System.currentTimeMillis() + Math.max(1000L, backoffMs);
        }

        public boolean isAutoRetryDue(long nowMs, int maxRetries) {
            return status == Status.FAILED && failCount < maxRetries && nowMs >= nextRetryMs;
        }

        public void resetForRetry() {
            this.failCount = 0;
            this.nextRetryMs = 0L;
            this.status = Status.PENDING;
            this.statusDetail = "";
        }
    }

    /** Pure headless-testable deduplication helper for demolition queues (zero Minecraft runtime dependencies). */
    public static final class DedupPolicy {
        private DedupPolicy() {}

        public static DemolitionTarget putOrReuseTarget(Map<BlockPos3, DemolitionTarget> targets,
                                                        BlockPos3 pos,
                                                        String label,
                                                        boolean[] newlyAddedOut) {
            return putOrReuseTarget(targets, pos, label, 0, newlyAddedOut);
        }

        public static DemolitionTarget putOrReuseTarget(Map<BlockPos3, DemolitionTarget> targets,
                                                        BlockPos3 pos,
                                                        String label,
                                                        int dimensionId,
                                                        boolean[] newlyAddedOut) {
            DemolitionTarget existing = targets.get(pos);
            if (existing != null) {
                if (existing.getStatus() == Status.FAILED) {
                    existing.resetForRetry();
                }
                if (newlyAddedOut != null && newlyAddedOut.length > 0) newlyAddedOut[0] = false;
                return existing;
            }
            DemolitionTarget created = new DemolitionTarget(pos, label, dimensionId);
            targets.put(pos, created);
            if (newlyAddedOut != null && newlyAddedOut.length > 0) newlyAddedOut[0] = true;
            return created;
        }
    }

    private final Map<DimPosKey, DemolitionTarget> targets = new LinkedHashMap<>();
    private final Deque<UndoAction> undoStack = new ArrayDeque<>();
    private boolean autoDemolishEnabled = true;
    private BlockPos3 activeTargetPos;

    private DemolitionManager() {}

    public static DemolitionManager get() {
        return INSTANCE;
    }

    /** Clears all transient session demolition targets and undo history when unloading/disconnecting from a world. */
    public synchronized void resetForWorldUnload() {
        targets.clear();
        undoStack.clear();
        activeTargetPos = null;
    }

    private DimPosKey findKeyForPosLocked(BlockPos3 pos) {
        if (pos == null) return null;
        Integer liveDim = activeClientWorldDimensionOrNull();
        if (liveDim != null) {
            DimPosKey k = new DimPosKey(liveDim.intValue(), pos);
            return targets.containsKey(k) ? k : null;
        }
        DimPosKey overworld = new DimPosKey(0, pos);
        if (targets.containsKey(overworld)) {
            return overworld;
        }
        for (DimPosKey k : targets.keySet()) {
            if (k.pos.equals(pos)) {
                return k;
            }
        }
        return null;
    }

    private DemolitionTarget putOrReuseInDimensionLocked(int dimensionId,
                                                         BlockPos3 pos,
                                                         String label,
                                                         boolean[] newlyAddedOut) {
        DimPosKey key = new DimPosKey(dimensionId, pos);
        DemolitionTarget existing = targets.get(key);
        if (existing != null) {
            if (existing.getStatus() == Status.FAILED) {
                existing.resetForRetry();
            }
            if (newlyAddedOut != null && newlyAddedOut.length > 0) newlyAddedOut[0] = false;
            return existing;
        }
        DemolitionTarget created = new DemolitionTarget(pos, label, dimensionId);
        targets.put(key, created);
        if (newlyAddedOut != null && newlyAddedOut.length > 0) newlyAddedOut[0] = true;
        return created;
    }

    public boolean isAutoDemolishEnabled() {
        return autoDemolishEnabled;
    }

    public void setAutoDemolishEnabled(boolean enabled) {
        this.autoDemolishEnabled = enabled;
    }

    public boolean toggleAutoDemolish() {
        this.autoDemolishEnabled = !this.autoDemolishEnabled;
        return this.autoDemolishEnabled;
    }

    public BlockPos3 getActiveTargetPos() {
        return activeTargetPos;
    }

    public void setActiveTargetPos(BlockPos3 pos) {
        this.activeTargetPos = pos;
    }

    public synchronized boolean isEmpty() {
        return targets.isEmpty();
    }

    public synchronized boolean isEmpty(int dimensionId) {
        for (DemolitionTarget dt : targets.values()) {
            if (dt.dimensionId == dimensionId) return false;
        }
        return true;
    }

    public synchronized int size() {
        return targets.size();
    }

    public synchronized int size(int dimensionId) {
        int count = 0;
        for (DemolitionTarget dt : targets.values()) {
            if (dt.dimensionId == dimensionId) count++;
        }
        return count;
    }

    public synchronized DemolitionTarget getTarget(int dimensionId, BlockPos3 pos) {
        return pos != null ? targets.get(new DimPosKey(dimensionId, pos)) : null;
    }

    public synchronized DemolitionTarget getTarget(BlockPos3 pos) {
        DimPosKey key = findKeyForPosLocked(pos);
        return key != null ? targets.get(key) : null;
    }

    public synchronized List<DemolitionTarget> getAllTargets() {
        if (targets.isEmpty()) return Collections.emptyList();
        return new ArrayList<>(targets.values());
    }

    public synchronized List<DemolitionTarget> getAllTargets(int dimensionId) {
        if (targets.isEmpty()) return Collections.emptyList();
        List<DemolitionTarget> out = new ArrayList<>();
        for (DemolitionTarget dt : targets.values()) {
            if (dt.dimensionId == dimensionId) {
                out.add(dt);
            }
        }
        return out;
    }

    /** Zero-allocation snapshot helper for {@link ProjectionRenderer} filtered to active dimension. */
    public synchronized void copyTargetsTo(int dimensionId, List<DemolitionTarget> out) {
        out.clear();
        if (!targets.isEmpty()) {
            for (DemolitionTarget dt : targets.values()) {
                if (dt.dimensionId == dimensionId) {
                    out.add(dt);
                }
            }
        }
    }

    /** Zero-allocation snapshot helper for {@link ProjectionRenderer}. */
    public synchronized void copyTargetsTo(List<DemolitionTarget> out) {
        Integer liveDim = activeClientWorldDimensionOrNull();
        if (liveDim != null) {
            copyTargetsTo(liveDim.intValue(), out);
            return;
        }
        out.clear();
        if (!targets.isEmpty()) {
            out.addAll(targets.values());
        }
    }

    /** Adds a single real world block for legit Survival demolition (skipping Air/liquids/unbreakable/blacklisted). */
    public DemolitionTarget addTarget(World world, BlockPos3 pos, boolean notifyChat) {
        if (pos == null) return null;
        if (world != null && !isDemolishableWorldBlock(world, pos)) {
            return null;
        }
        int dimId = dimensionOf(world);
        String lbl = (world != null) ? describeWorldBlock(world, pos) : ("@" + pos);
        return addTargetInDimension(dimId, pos, lbl, notifyChat);
    }

    /** Headless-friendly dimension-explicit single target add with full UndoKind.ADD + monotonic sequence tracking. */
    public DemolitionTarget addTargetInDimension(int dimensionId, BlockPos3 pos, String label, boolean notifyChat) {
        if (pos == null) return null;
        String lbl = label != null ? label : ("@" + pos);
        DemolitionTarget dt;
        boolean[] newlyAddedOut = new boolean[1];
        synchronized (this) {
            dt = putOrReuseInDimensionLocked(dimensionId, pos, lbl, newlyAddedOut);
            if (newlyAddedOut[0]) {
                pushUndo(UndoKind.ADD, Collections.singletonList(dt));
            }
        }
        boolean newlyAdded = newlyAddedOut[0];
        if (notifyChat && newlyAdded) {
            ProjectionManager.postHudToast(
                    RtsI18n.zhEn("已加入拆除队列：", "Queued for demolition: ") + lbl + " @" + pos);
        }
        if (newlyAdded) {
            GtnhRtsMod.LOG.info("[Demolition] Queued {} @{} dim={}", lbl, pos, dimensionId);
        }
        return dt;
    }

    /** Pure headless-friendly direct add for unit tests. */
    public synchronized void addTargetDirect(DemolitionTarget dt) {
        if (dt != null && dt.pos != null) {
            targets.put(new DimPosKey(dt.dimensionId, dt.pos), dt);
        }
    }

    /** Batch-queues all demolishable real world blocks from {@code positions}. */
    public int addTargetsBatch(World world, Collection<BlockPos3> positions, String groupLabel, boolean notifyChat) {
        if (positions == null || positions.isEmpty()) return 0;
        int dimId = dimensionOf(world);
        List<DemolitionTarget> added = new ArrayList<>();
        synchronized (this) {
            for (BlockPos3 p : positions) {
                if (p == null) continue;
                DimPosKey key = new DimPosKey(dimId, p);
                DemolitionTarget existing = targets.get(key);
                if (existing != null) {
                    putOrReuseInDimensionLocked(dimId, p, existing.label, null);
                    continue;
                }
                if (world != null && !isDemolishableWorldBlock(world, p)) continue;
                String lbl = (world != null) ? describeWorldBlock(world, p) : ("@" + p);
                boolean[] addedFlag = new boolean[1];
                DemolitionTarget dt = putOrReuseInDimensionLocked(dimId, p, lbl, addedFlag);
                if (addedFlag[0]) {
                    added.add(dt);
                }
            }
            if (!added.isEmpty()) {
                pushUndo(UndoKind.ADD, added);
            }
        }
        if (notifyChat && !added.isEmpty()) {
            String grp = (groupLabel != null && !groupLabel.isEmpty()) ? (" [" + groupLabel + "]") : "";
            ProjectionManager.postHudToast(RtsI18n.zhEn(
                    "已加入 " + added.size() + " 个真实方块至安全拆除队列" + grp,
                    "Queued " + added.size() + " block(s) for safe demolition" + grp));
        }
        return added.size();
    }

    /** Queues a 3D bounding box of real world blocks for demolition. */
    public int addBox(World world, BlockPos3 a, BlockPos3 b, boolean notifyChat) {
        if (a == null || b == null) return 0;
        int minX = Math.min(a.x, b.x), maxX = Math.max(a.x, b.x);
        int minY = Math.min(a.y, b.y), maxY = Math.max(a.y, b.y);
        int minZ = Math.min(a.z, b.z), maxZ = Math.max(a.z, b.z);
        List<BlockPos3> list = new ArrayList<>();
        for (int y = maxY; y >= minY; y--) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    list.add(new BlockPos3(x, y, z));
                }
            }
        }
        return addTargetsBatch(world, list, RtsI18n.zhEn("区域拆除", "Area Demolition"), notifyChat);
    }

    /** Pure-client Ultimine / connected same-block flood-fill queue (respecting {@code maxBlocks} limit). */
    public int addConnectedSameBlock(World world, BlockPos3 seed, int maxBlocks, boolean notifyChat) {
        if (world == null || seed == null || !isDemolishableWorldBlock(world, seed)) return 0;
        Block seedBlk = world.getBlock(seed.x, seed.y, seed.z);
        int seedMeta = world.getBlockMetadata(seed.x, seed.y, seed.z);
        int cap = Math.max(1, Math.min(512, maxBlocks));

        List<BlockPos3> found = new ArrayList<>();
        Set<BlockPos3> visited = new HashSet<>();
        Deque<BlockPos3> q = new ArrayDeque<>();
        visited.add(seed);
        q.add(seed);

        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!q.isEmpty() && found.size() < cap) {
            BlockPos3 cur = q.poll();
            found.add(cur);
            for (int[] d : dirs) {
                BlockPos3 nb = new BlockPos3(cur.x + d[0], cur.y + d[1], cur.z + d[2]);
                if (!visited.add(nb)) continue;
                if (nb.y < 1 || nb.y > 255) continue;
                if (world.getBlock(nb.x, nb.y, nb.z) == seedBlk
                        && world.getBlockMetadata(nb.x, nb.y, nb.z) == seedMeta
                        && isDemolishableWorldBlock(world, nb)) {
                    q.add(nb);
                }
            }
        }
        return addTargetsBatch(world, found, RtsI18n.zhEn("连锁拆除", "Connected Demolition"), notifyChat);
    }

    public synchronized DemolitionTarget removeTarget(int dimensionId, BlockPos3 pos) {
        if (pos == null) return null;
        DemolitionTarget r = targets.remove(new DimPosKey(dimensionId, pos));
        if (pos.equals(activeTargetPos)) activeTargetPos = null;
        return r;
    }

    public synchronized DemolitionTarget removeTarget(BlockPos3 pos) {
        if (pos == null) return null;
        DimPosKey key = findKeyForPosLocked(pos);
        DemolitionTarget r = key != null ? targets.remove(key) : null;
        if (pos.equals(activeTargetPos)) activeTargetPos = null;
        return r;
    }

    public synchronized void clearAll() {
        Integer liveDim = activeClientWorldDimensionOrNull();
        List<DemolitionTarget> removed;
        if (liveDim != null) {
            removed = new ArrayList<>();
            Iterator<Map.Entry<DimPosKey, DemolitionTarget>> it = targets.entrySet().iterator();
            while (it.hasNext()) {
                DemolitionTarget dt = it.next().getValue();
                if (dt.dimensionId == liveDim.intValue()) {
                    removed.add(dt);
                    it.remove();
                }
            }
        } else {
            removed = new ArrayList<>(targets.values());
            targets.clear();
        }
        activeTargetPos = null;
        if (!removed.isEmpty()) {
            pushUndo(UndoKind.RESTORE, removed);
        }
    }

    public synchronized int retryFailed() {
        Integer liveDim = activeClientWorldDimensionOrNull();
        int n = 0;
        for (DemolitionTarget dt : targets.values()) {
            if ((liveDim == null || dt.dimensionId == liveDim.intValue()) && dt.getStatus() == Status.FAILED) {
                dt.resetForRetry();
                n++;
            }
        }
        return n;
    }

    public synchronized int getUndoCount() {
        return undoStack.size();
    }

    public synchronized long getLastUndoableSeq() {
        return undoStack.isEmpty() ? 0L : undoStack.peek().seq;
    }

    /**
     * Undoes the most recent demolition queue mutation ({@link UndoKind#ADD} or {@link UndoKind#RESTORE}
     * from {@link #clearAll()}), skipping stale/no-op entries.
     */
    public boolean undoLastAction() {
        while (true) {
            UndoAction action;
            synchronized (this) {
                if (undoStack.isEmpty()) return false;
                action = undoStack.pop();
            }
            if (action.kind == UndoKind.ADD) {
                int removed = 0;
                synchronized (this) {
                    for (DemolitionTarget dt : action.snapshots) {
                        if (dt == null || dt.pos == null) continue;
                        if (targets.remove(new DimPosKey(dt.dimensionId, dt.pos)) != null) {
                            if (dt.pos.equals(activeTargetPos)) activeTargetPos = null;
                            removed++;
                        }
                    }
                }
                if (removed <= 0) {
                    continue;
                }
                ProjectionManager.postHudToast(RtsI18n.zhEn(
                        "已撤销 " + removed + " 个拆除标记",
                        "Undid " + removed + " demolition mark(s)"));
                return true;
            } else if (action.kind == UndoKind.RESTORE) {
                int restored = 0;
                synchronized (this) {
                    for (DemolitionTarget dt : action.snapshots) {
                        if (dt == null || dt.pos == null) continue;
                        dt.resetForRetry();
                        targets.put(new DimPosKey(dt.dimensionId, dt.pos), dt);
                        restored++;
                    }
                }
                if (restored <= 0) {
                    continue;
                }
                ProjectionManager.postHudToast(RtsI18n.zhEn(
                        "已恢复 " + restored + " 个拆除标记",
                        "Restored " + restored + " demolition mark(s)"));
                return true;
            }
            return false;
        }
    }

    public boolean undoLastAdd() {
        return undoLastAction();
    }

    /** Removes positions in {@code world}'s dimension already turned to Air/replaceable and wakes retryable failed targets. */
    public synchronized int reconcileWithWorld(World world) {
        if (world == null || targets.isEmpty()) return 0;
        int worldDim = dimensionOf(world);
        long now = System.currentTimeMillis();
        int done = 0;
        Iterator<Map.Entry<DimPosKey, DemolitionTarget>> it = targets.entrySet().iterator();
        while (it.hasNext()) {
            DemolitionTarget dt = it.next().getValue();
            if (dt.dimensionId != worldDim) {
                continue;
            }
            Block b = world.getBlock(dt.pos.x, dt.pos.y, dt.pos.z);
            boolean gone = b == null || b.isAir(world, dt.pos.x, dt.pos.y, dt.pos.z)
                    || b.getMaterial().isLiquid();
            if (gone) {
                dt.setStatus(Status.DONE, "");
                if (dt.pos.equals(activeTargetPos)) activeTargetPos = null;
                it.remove();
                done++;
            } else if (dt.isAutoRetryDue(now, MAX_AUTO_RETRIES)) {
                dt.setStatus(Status.PENDING, "");
            }
        }
        return done;
    }

    /** Squared distance threshold (~4.24 blocks) for zero-walk in-place Survival mining reach. */
    public static final double IMMEDIATE_REACH_DIST_SQ = 18.0;

    /**
     * Pure headless-testable demolition scheduler (zero Minecraft runtime dependencies):
     * prefers safe top-down targets (no queued target higher in the same {@code (x, z)} column, not directly
     * underneath {@code playerFeet}) already within immediate mining reach ({@code distSq <= 18.0}) ordered
     * top-down before walking across the room!
     */
    public static final class ReachPriorityPolicy {
        private ReachPriorityPolicy() {}

        public static boolean isImmediateSafeTopDownTarget(BlockPos3 pos,
                                                           BlockPos3 playerFeet,
                                                           boolean hasQueuedAbove) {
            if (pos == null || playerFeet == null || hasQueuedAbove) return false;
            if (pos.x == playerFeet.x && pos.z == playerFeet.z && pos.y < playerFeet.y) {
                return false;
            }
            int dy = pos.y - playerFeet.y;
            if (dy < -3 || dy > 4) {
                return false;
            }
            return pos.distSq(playerFeet) <= IMMEDIATE_REACH_DIST_SQ;
        }

        public static int selectNextPositionIndex(List<BlockPos3> positions, BlockPos3 playerFeet) {
            if (positions == null || positions.isEmpty()) return -1;
            if (playerFeet == null) {
                return com.gtnhrts.execution.GtnhToolMatchLogic.selectNextDemolitionPositionIndex(positions, null);
            }
            int n = positions.size();
            Map<Long, Integer> maxYByColumn = null;
            if (n > 16) {
                maxYByColumn = new HashMap<>((int) (n / 0.75f) + 1);
                for (int i = 0; i < n; i++) {
                    BlockPos3 p = positions.get(i);
                    if (p != null) {
                        long colKey = packColumnKey(p.x, p.z);
                        Integer prevMax = maxYByColumn.get(colKey);
                        if (prevMax == null || p.y > prevMax) {
                            maxYByColumn.put(colKey, p.y);
                        }
                    }
                }
            }

            int bestIdx = -1;
            boolean bestInReach = false;
            boolean bestUnderfoot = true;
            int bestY = Integer.MIN_VALUE;
            double bestDistSq = Double.MAX_VALUE;

            for (int i = 0; i < n; i++) {
                BlockPos3 p = positions.get(i);
                if (p == null) continue;
                boolean hasAbove = hasHigherPositionInColumn(positions, maxYByColumn, p.x, p.y, p.z);
                boolean inReach = isImmediateSafeTopDownTarget(p, playerFeet, hasAbove);
                boolean underfoot = (p.x == playerFeet.x && p.z == playerFeet.z && p.y < playerFeet.y);
                double dSq = p.distSq(playerFeet);

                if (bestIdx < 0 || isBetterCandidate(
                        inReach, underfoot, p.y, dSq,
                        bestInReach, bestUnderfoot, bestY, bestDistSq)) {
                    bestIdx = i;
                    bestInReach = inReach;
                    bestUnderfoot = underfoot;
                    bestY = p.y;
                    bestDistSq = dSq;
                }
            }
            return bestIdx;
        }

        public static DemolitionTarget pickNextTargetFromMap(Map<BlockPos3, DemolitionTarget> targets,
                                                             BlockPos3 playerFeet) {
            if (targets == null || targets.isEmpty()) return null;
            return pickNextTargetFromCollection(targets.values(), null, playerFeet);
        }

        public static DemolitionTarget pickNextTargetFromCollection(Collection<DemolitionTarget> targets,
                                                                    Integer filterDimensionId,
                                                                    BlockPos3 playerFeet) {
            if (targets == null || targets.isEmpty()) return null;
            List<DemolitionTarget> eligible = new ArrayList<>(targets.size());
            List<BlockPos3> positions = new ArrayList<>(targets.size());
            for (DemolitionTarget dt : targets) {
                if (dt == null) continue;
                if (filterDimensionId != null && dt.dimensionId != filterDimensionId.intValue()) {
                    continue;
                }
                Status st = dt.getStatus();
                if (st == Status.PENDING || st == Status.DEMOLISHING || st == Status.FETCHING_TOOL) {
                    eligible.add(dt);
                    positions.add(dt.pos);
                }
            }
            int idx = selectNextPositionIndex(positions, playerFeet);
            return (idx >= 0 && idx < eligible.size()) ? eligible.get(idx) : null;
        }

        private static long packColumnKey(int x, int z) {
            return (((long) x) << 32) | (z & 0xFFFFFFFFL);
        }

        private static boolean hasHigherPositionInColumn(List<BlockPos3> list,
                                                         Map<Long, Integer> maxYByColumn,
                                                         int x,
                                                         int y,
                                                         int z) {
            if (maxYByColumn != null) {
                Integer maxY = maxYByColumn.get(packColumnKey(x, z));
                return maxY != null && maxY > y;
            }
            for (int i = 0, n = list.size(); i < n; i++) {
                BlockPos3 q = list.get(i);
                if (q != null && q.x == x && q.z == z && q.y > y) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isBetterCandidate(boolean aInReach, boolean aUnderfoot, int aY, double aDistSq,
                                                 boolean bInReach, boolean bUnderfoot, int bY, double bDistSq) {
            if (aInReach != bInReach) return aInReach;
            if (aY != bY) return aY > bY;
            if (aUnderfoot != bUnderfoot) return !aUnderfoot;
            return aDistSq < bDistSq;
        }
    }

    /**
     * Picks the best next demolition target in {@code dimensionId}: prefers safe top-down targets already within
     * immediate mining reach ({@code distSq <= 18.0}) before walking across the room, ordering top-down (highest Y
     * first, nearest distance) within each tier so upper blocks come down cleanly before supports!
     */
    public synchronized DemolitionTarget pickNextTarget(int dimensionId, BlockPos3 playerFeet) {
        return ReachPriorityPolicy.pickNextTargetFromCollection(
                targets.values(), Integer.valueOf(dimensionId), playerFeet);
    }

    public synchronized DemolitionTarget pickNextTarget(World world, BlockPos3 playerFeet) {
        return pickNextTarget(dimensionOf(world), playerFeet);
    }

    public synchronized DemolitionTarget pickNextTarget(BlockPos3 playerFeet) {
        Integer liveDim = activeClientWorldDimensionOrNull();
        return pickNextTarget(liveDim != null ? liveDim.intValue() : 0, playerFeet);
    }

    /** Pure headless-testable immediate-reach + top-down demolition scheduler. */
    public static int selectNextDemolitionIndex(List<DemolitionTarget> candidates, BlockPos3 playerFeet) {
        if (candidates == null || candidates.isEmpty()) return -1;
        List<BlockPos3> positions = new ArrayList<>(candidates.size());
        for (DemolitionTarget dt : candidates) {
            positions.add(dt != null ? dt.pos : null);
        }
        return ReachPriorityPolicy.selectNextPositionIndex(positions, playerFeet);
    }

    public static boolean isDemolishableWorldBlock(World world, BlockPos3 pos) {
        if (world == null || pos == null || pos.y < 1 || pos.y > 255) return false;
        if (PassiveBlacklistStore.get().isBlacklisted(pos)) return false;
        Block b = world.getBlock(pos.x, pos.y, pos.z);
        if (b == null || b.isAir(world, pos.x, pos.y, pos.z) || b.getMaterial().isLiquid()) return false;
        GtnhToolMatcher.BlockRequirement req = GtnhToolMatcher.inspectBlockRequirement(world, pos);
        return !req.unbreakable;
    }

    private static String describeWorldBlock(World world, BlockPos3 pos) {
        try {
            Block b = world.getBlock(pos.x, pos.y, pos.z);
            if (b != null) return b.getLocalizedName();
        } catch (Throwable ignored) {}
        return "@" + pos;
    }

    private void pushUndo(UndoKind kind, List<DemolitionTarget> batch) {
        if (batch == null || batch.isEmpty()) return;
        undoStack.push(new UndoAction(kind, new ArrayList<>(batch), ProjectionManager.nextUndoSequence()));
        while (undoStack.size() > MAX_UNDO_HISTORY) {
            undoStack.removeLast();
        }
    }
}
