package com.gtnhrts.projection;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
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

    public static final class DemolitionTarget {
        public final BlockPos3 pos;
        public final String label;
        private Status status = Status.PENDING;
        private String statusDetail = "";
        private int failCount;
        private long nextRetryMs;

        public DemolitionTarget(BlockPos3 pos, String label) {
            this.pos = pos;
            this.label = label != null ? label : "";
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
            DemolitionTarget existing = targets.get(pos);
            if (existing != null) {
                if (existing.getStatus() == Status.FAILED) {
                    existing.resetForRetry();
                }
                if (newlyAddedOut != null && newlyAddedOut.length > 0) newlyAddedOut[0] = false;
                return existing;
            }
            DemolitionTarget created = new DemolitionTarget(pos, label);
            targets.put(pos, created);
            if (newlyAddedOut != null && newlyAddedOut.length > 0) newlyAddedOut[0] = true;
            return created;
        }
    }

    private final Map<BlockPos3, DemolitionTarget> targets = new LinkedHashMap<>();
    private final Deque<List<DemolitionTarget>> undoAddStack = new ArrayDeque<>();
    private boolean autoDemolishEnabled = true;
    private BlockPos3 activeTargetPos;

    private DemolitionManager() {}

    public static DemolitionManager get() {
        return INSTANCE;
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

    public synchronized int size() {
        return targets.size();
    }

    public synchronized DemolitionTarget getTarget(BlockPos3 pos) {
        return pos != null ? targets.get(pos) : null;
    }

    public synchronized List<DemolitionTarget> getAllTargets() {
        return new ArrayList<>(targets.values());
    }

    /** Adds a single real world block for legit Survival demolition (skipping Air/liquids/unbreakable/blacklisted). */
    public DemolitionTarget addTarget(World world, BlockPos3 pos, boolean notifyChat) {
        if (pos == null) return null;
        if (world != null && !isDemolishableWorldBlock(world, pos)) {
            return null;
        }
        String lbl = (world != null) ? describeWorldBlock(world, pos) : ("@" + pos);
        DemolitionTarget dt;
        boolean[] newlyAddedOut = new boolean[1];
        synchronized (this) {
            dt = DedupPolicy.putOrReuseTarget(targets, pos, lbl, newlyAddedOut);
            if (newlyAddedOut[0]) {
                pushUndo(Collections.singletonList(dt));
            }
        }
        boolean newlyAdded = newlyAddedOut[0];
        if (notifyChat && newlyAdded) {
            ProjectionManager.postHudToast("已加入拆除队列：" + lbl + " @" + pos);
        }
        if (newlyAdded) {
            GtnhRtsMod.LOG.info("[Demolition] Queued {} @{}", lbl, pos);
        }
        return dt;
    }

    /** Pure headless-friendly direct add for unit tests. */
    public synchronized void addTargetDirect(DemolitionTarget dt) {
        if (dt != null && dt.pos != null) {
            targets.put(dt.pos, dt);
        }
    }

    /** Batch-queues all demolishable real world blocks from {@code positions}. */
    public int addTargetsBatch(World world, Collection<BlockPos3> positions, String groupLabel, boolean notifyChat) {
        if (positions == null || positions.isEmpty()) return 0;
        List<DemolitionTarget> added = new ArrayList<>();
        synchronized (this) {
            for (BlockPos3 p : positions) {
                if (p == null) continue;
                DemolitionTarget existing = targets.get(p);
                if (existing != null) {
                    DedupPolicy.putOrReuseTarget(targets, p, existing.label, null);
                    continue;
                }
                if (world != null && !isDemolishableWorldBlock(world, p)) continue;
                String lbl = (world != null) ? describeWorldBlock(world, p) : ("@" + p);
                boolean[] addedFlag = new boolean[1];
                DemolitionTarget dt = DedupPolicy.putOrReuseTarget(targets, p, lbl, addedFlag);
                if (addedFlag[0]) {
                    added.add(dt);
                }
            }
            if (!added.isEmpty()) {
                pushUndo(added);
            }
        }
        if (notifyChat && !added.isEmpty()) {
            String grp = (groupLabel != null && !groupLabel.isEmpty()) ? (" [" + groupLabel + "]") : "";
            ProjectionManager.postHudToast("已加入 " + added.size() + " 个真实方块至安全拆除队列" + grp);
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
        return addTargetsBatch(world, list, "区域拆除", notifyChat);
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
        return addTargetsBatch(world, found, "连锁拆除", notifyChat);
    }

    public synchronized DemolitionTarget removeTarget(BlockPos3 pos) {
        if (pos == null) return null;
        DemolitionTarget r = targets.remove(pos);
        if (pos.equals(activeTargetPos)) activeTargetPos = null;
        return r;
    }

    public synchronized void clearAll() {
        targets.clear();
        activeTargetPos = null;
    }

    public synchronized int retryFailed() {
        int n = 0;
        for (DemolitionTarget dt : targets.values()) {
            if (dt.getStatus() == Status.FAILED) {
                dt.resetForRetry();
                n++;
            }
        }
        return n;
    }

    public boolean undoLastAdd() {
        while (true) {
            List<DemolitionTarget> batch;
            int removed = 0;
            synchronized (this) {
                if (undoAddStack.isEmpty()) return false;
                batch = undoAddStack.pop();
                for (DemolitionTarget dt : batch) {
                    if (targets.remove(dt.pos) != null) {
                        if (dt.pos.equals(activeTargetPos)) activeTargetPos = null;
                        removed++;
                    }
                }
            }
            if (removed <= 0) {
                continue;
            }
            ProjectionManager.postHudToast("已撤销 " + removed + " 个拆除标记");
            return true;
        }
    }

    /** Removes positions already turned to Air/replaceable and wakes retryable failed targets. */
    public synchronized int reconcileWithWorld(World world) {
        if (world == null || targets.isEmpty()) return 0;
        long now = System.currentTimeMillis();
        int done = 0;
        Iterator<Map.Entry<BlockPos3, DemolitionTarget>> it = targets.entrySet().iterator();
        while (it.hasNext()) {
            DemolitionTarget dt = it.next().getValue();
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

    /**
     * Picks the best next demolition target using TOP-DOWN ordering (highest Y first, then nearest to player)
     * so upper machines/roofs/gravity blocks come down cleanly before supporting floor blocks!
     */
    public synchronized DemolitionTarget pickNextTarget(BlockPos3 playerFeet) {
        if (targets.isEmpty()) return null;
        List<DemolitionTarget> eligible = new ArrayList<>();
        for (DemolitionTarget dt : targets.values()) {
            if (dt.getStatus() == Status.PENDING || dt.getStatus() == Status.DEMOLISHING
                    || dt.getStatus() == Status.FETCHING_TOOL) {
                eligible.add(dt);
            }
        }
        int idx = selectNextDemolitionIndex(eligible, playerFeet);
        return (idx >= 0 && idx < eligible.size()) ? eligible.get(idx) : null;
    }

    /** Pure headless-testable top-down + nearest demolition scheduler. */
    public static int selectNextDemolitionIndex(List<DemolitionTarget> candidates, BlockPos3 playerFeet) {
        if (candidates == null || candidates.isEmpty()) return -1;
        List<BlockPos3> positions = new ArrayList<>(candidates.size());
        for (DemolitionTarget dt : candidates) {
            positions.add(dt != null ? dt.pos : null);
        }
        return com.gtnhrts.execution.GtnhToolMatchLogic.selectNextDemolitionPositionIndex(positions, playerFeet);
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

    private void pushUndo(List<DemolitionTarget> batch) {
        undoAddStack.push(new ArrayList<>(batch));
        while (undoAddStack.size() > MAX_UNDO_HISTORY) {
            undoAddStack.removeLast();
        }
    }
}
