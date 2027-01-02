package com.gtnhrts.building.projection;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.production.execution.GtnhToolMatcher;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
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
 * 纯客户端 RTS 拆除队列管理器（与 {@link ProjectionManager} 对称）。
 *
 * <p>管理从 RTS 建造视角加入队列、等待合规生存模式拆除的真实世界方块
 * （支持单格点选、连锁同种方块泛洪、3D 框选挖掘以及几何形状清除）。
 * 按自顶向下顺序（最高 Y 优先、水平距离最近优先）配合 {@link GtnhToolMatcher}
 * 与 {@link com.gtnhrts.production.execution.actions.MineBlockAction} 的精准锁定目标挖掘机制执行，
 * 确保秒破高速工具绝不会误拆相邻方块！</p>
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

    /** 方块注册 ID、世界 meta 和 GT 机型都要相同。不能把同一机器方块的不同机型当成一类。 */
    record BlockIdentity(int id, int meta, int machine) {
        // 仅在执行拆除时接受普通泥土长草。连锁选区、去重仍比较完整的原方块身份。
        boolean grewGrass(BlockIdentity current, int dirtId, int grassId) {
            return current != null && id == dirtId && meta == 0 && machine == -1
                    && current.id == grassId && current.meta == 0 && current.machine == -1;
        }

        static BlockIdentity read(World world, BlockPos3 pos) {
            if (world == null || pos == null || !world.blockExists(pos.x, pos.y, pos.z)) return null;
            Block block = world.getBlock(pos.x, pos.y, pos.z);
            if (block == null || block.isAir(world, pos.x, pos.y, pos.z)) return null;
            int gt = ProjectionManager.readGtMetaTileId(world.getTileEntity(pos.x, pos.y, pos.z));
            if (gt <= 0 && "gregtech:gt.blockmachines".equals(Block.blockRegistry.getNameForObject(block))) return null;
            return new BlockIdentity(Block.getIdFromBlock(block), world.getBlockMetadata(pos.x, pos.y, pos.z), gt);
        }
    }

    public static final class DemolitionTarget {
        private final BlockIdentity original;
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
            this(pos, label, dimensionId, null);
        }

        private DemolitionTarget(BlockPos3 pos, String label, int dimensionId, BlockIdentity original) {
            this.original = original;
            this.pos = pos;
            this.label = label != null ? label : "";
            this.dimensionId = dimensionId;
        }

        public boolean validIn(World world) {
            if (original == null || dimensionId != dimensionOf(world)) return false;
            BlockIdentity current = BlockIdentity.read(world, pos);
            boolean matches = original.equals(current)
                    || original.grewGrass(current, Block.getIdFromBlock(Blocks.dirt), Block.getIdFromBlock(Blocks.grass))
                    && world.getTileEntity(pos.x, pos.y, pos.z) == null;
            return matches && isDemolishableWorldBlock(world, pos);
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

    /** 纯无头可测试的拆除队列去重辅助方法（零 Minecraft 运行时依赖）。 */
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

    /** 卸载世界或断开连接时，清空当前会话的所有临时拆除目标与撤销历史。 */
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

    private DemolitionTarget putOrReuseInDimensionLocked(int dimensionId, BlockIdentity identity,
                                                         BlockPos3 pos,
                                                         String label,
                                                         boolean[] newlyAddedOut) {
        DimPosKey key = new DimPosKey(dimensionId, pos);
        DemolitionTarget existing = targets.get(key);
        if (existing != null && java.util.Objects.equals(identity, existing.original)) {
            if (existing.getStatus() == Status.FAILED) {
                existing.resetForRetry();
            }
            if (newlyAddedOut != null && newlyAddedOut.length > 0) newlyAddedOut[0] = false;
            return existing;
        }
        DemolitionTarget created = new DemolitionTarget(pos, label, dimensionId, identity);
        targets.put(key, created);
        if (newlyAddedOut != null && newlyAddedOut.length > 0) newlyAddedOut[0] = true;
        return created;
    }

    public boolean isAutoDemolishEnabled() {
        return autoDemolishEnabled;
    }

    public void setAutoDemolishEnabled(boolean enabled) {
        this.autoDemolishEnabled = enabled;
        if (!enabled && activeClientWorldDimensionOrNull() != null) TaskManager.get().pauseDemolition();
    }

    public boolean toggleAutoDemolish() {
        setAutoDemolishEnabled(!autoDemolishEnabled);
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

    /** 供 {@link ProjectionRenderer} 使用的零分配快照辅助方法（仅筛选当前活动维度）。 */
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

    /** 供 {@link ProjectionRenderer} 使用的零分配快照辅助方法。 */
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

    /** 添加单个真实世界方块至合规生存拆除队列（自动跳过空气、液体、不可破坏方块及黑名单方块）。 */
    public DemolitionTarget addTarget(World world, BlockPos3 pos, boolean notifyChat) {
        if (pos == null) return null;
        if (world != null && !isDemolishableWorldBlock(world, pos)) {
            return null;
        }
        int dimId = dimensionOf(world);
        String lbl = (world != null) ? describeWorldBlock(world, pos) : ("@" + pos);
        BlockIdentity identity = BlockIdentity.read(world, pos);
        if (world != null && identity == null) return null;
        return enqueue(dimId, pos, lbl, notifyChat, identity);
    }

    public static DemolitionTarget directTarget(World world, BlockPos3 pos) {
        BlockIdentity identity = BlockIdentity.read(world, pos);
        return identity == null || !isDemolishableWorldBlock(world, pos) ? null
                : new DemolitionTarget(pos, describeWorldBlock(world, pos), dimensionOf(world), identity);
    }

    /** 面向无头测试的显式维度单目标添加方法，完整记录 UndoKind.ADD 与单调递增序号。 */
    public DemolitionTarget addTargetInDimension(int dimensionId, BlockPos3 pos, String label, boolean notifyChat) {
        return enqueue(dimensionId, pos, label, notifyChat, null);
    }

    private DemolitionTarget enqueue(int dimensionId, BlockPos3 pos, String label, boolean notifyChat, BlockIdentity identity) {
        if (pos == null) return null;
        String lbl = label != null ? label : ("@" + pos);
        DemolitionTarget dt;
        boolean[] newlyAddedOut = new boolean[1];
        synchronized (this) {
            dt = putOrReuseInDimensionLocked(dimensionId, identity, pos, lbl, newlyAddedOut);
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

    /** 供单元测试直接使用的纯无头添加方法。 */
    public synchronized void addTargetDirect(DemolitionTarget dt) {
        if (dt != null && dt.pos != null) {
            targets.put(new DimPosKey(dt.dimensionId, dt.pos), dt);
        }
    }

    /** 从 {@code positions} 批量将所有可拆除的真实世界方块加入拆除队列。 */
    public int addTargetsBatch(World world, Collection<BlockPos3> positions, String groupLabel, boolean notifyChat) {
        if (positions == null || positions.isEmpty()) return 0;
        int dimId = dimensionOf(world);
        List<DemolitionTarget> added = new ArrayList<>();
        synchronized (this) {
            for (BlockPos3 p : positions) {
                if (p == null) continue;
                if (world != null && !isDemolishableWorldBlock(world, p)) continue;
                BlockIdentity identity = BlockIdentity.read(world, p);
                if (world != null && identity == null) continue;
                String lbl = (world != null) ? describeWorldBlock(world, p) : ("@" + p);
                boolean[] addedFlag = new boolean[1];
                DemolitionTarget dt = putOrReuseInDimensionLocked(dimId, identity, p, lbl, addedFlag);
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

    /** 将三维包围盒内的真实世界方块批量加入拆除队列。 */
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

    /** 纯客户端连锁挖掘 / 连通同种方块泛洪入队（受 {@code maxBlocks} 数量上限约束）。 */
    public int addConnectedSameBlock(World world, BlockPos3 seed, int maxBlocks, boolean notifyChat) {
        if (world == null || seed == null || !isDemolishableWorldBlock(world, seed)) return 0;
        BlockIdentity seedType = BlockIdentity.read(world, seed);
        if (seedType == null) return 0;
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
                if (seedType.equals(BlockIdentity.read(world, nb))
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
     * 撤销最近一次拆除队列变更（{@link UndoKind#ADD} 或来自 {@link #clearAll()} 的 {@link UndoKind#RESTORE}），
     * 自动跳过已失效或无实际变化的记录。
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
                        if (targets.remove(new DimPosKey(dt.dimensionId, dt.pos), dt)) {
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
                        if (dt.original != null) {
                            var mc = net.minecraft.client.Minecraft.getMinecraft();
                            if (mc == null || !dt.validIn(mc.theWorld)) continue;
                        }
                        if (targets.putIfAbsent(new DimPosKey(dt.dimensionId, dt.pos), dt) != null) continue;
                        dt.resetForRetry();
                        restored++;
                    }
                }
                if (restored <= 0) {
                    ProjectionManager.postHudToast(RtsI18n.zhEn("目标已变化或受保护，请重新标记", "Target changed or protected. Select again."));
                    return false;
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

    /** 移除 {@code world} 所在维度中已变为空气/可替换方块的坐标，并唤醒到期的可重试失败目标。 */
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
            if (!world.blockExists(dt.pos.x, dt.pos.y, dt.pos.z)) continue;
            Block b = world.getBlock(dt.pos.x, dt.pos.y, dt.pos.z);
            boolean gone = b == null || b.isAir(world, dt.pos.x, dt.pos.y, dt.pos.z)
                    || b.getMaterial().isLiquid();
            if (gone) {
                dt.setStatus(Status.DONE, "");
                if (dt.pos.equals(activeTargetPos)) activeTargetPos = null;
                it.remove();
                done++;
            } else if (!dt.validIn(world)) {
                dt.setStatus(Status.FAILED, "目标已变化或受保护，请重新标记");
                it.remove();
                if (dt.pos.equals(activeTargetPos)) activeTargetPos = null;
            } else if (dt.isAutoRetryDue(now, MAX_AUTO_RETRIES)) {
                dt.setStatus(Status.PENDING, "");
            }
        }
        return done;
    }

    /** 无需走动即可原地生存模式挖掘的距离平方阈值（约 4.24 格）。 */
    public static final double IMMEDIATE_REACH_DIST_SQ = 18.0;

    /**
     * 纯无头可测试的拆除调度器（零 Minecraft 运行时依赖）：
     * 在跨房间走动之前，优先挑选已在当前原地挖掘触及范围内（{@code distSq <= 18.0}）且符合自顶向下安全条件
     * （同一 {@code (x, z)} 柱体上方没有更高待拆目标，且不在 {@code playerFeet} 正下方）的目标，并按高度从高到低排序！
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
                return GtnhToolMatchLogic.selectNextDemolitionPositionIndex(positions, null);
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
     * 挑选 {@code dimensionId} 维度内下一个最佳拆除目标：优先处理原地触及范围内（{@code distSq <= 18.0}）
     * 的安全自顶向下目标，再去远处走动；同一优先级内按高度从高到低、距离从近到远排序，确保先拆上层再拆支撑！
     */
    public synchronized DemolitionTarget pickNextTarget(int dimensionId, BlockPos3 playerFeet) {
        return ReachPriorityPolicy.pickNextTargetFromCollection(
                targets.values(), Integer.valueOf(dimensionId), playerFeet);
    }

    public synchronized DemolitionTarget pickNextTarget(World world, BlockPos3 playerFeet) {
        return pickNextTarget(world, playerFeet, null);
    }

    public synchronized DemolitionTarget pickNextTarget(World world, BlockPos3 playerFeet,
                                                        java.util.function.Predicate<BlockPos3> reachable) {
        if (world == null || !autoDemolishEnabled) return null;
        int dim = dimensionOf(world);
        var available = new ArrayList<DemolitionTarget>();
        for (var dt : targets.values()) {
            if (dt.dimensionId == dim && dt.validIn(world)) available.add(dt);
        }
        return preferVisible(available, dim, playerFeet, reachable);
    }

    // 先拆同一列最上面能直接点到的方块。距离只用于排序，伸手是否够得着由玩家实际视线判断。
    public static DemolitionTarget preferVisible(List<DemolitionTarget> available, int dim, BlockPos3 feet,
                                                 java.util.function.Predicate<BlockPos3> reachable) {
        var first = ReachPriorityPolicy.pickNextTargetFromCollection(available, dim, feet);
        if (first == null || reachable == null || feet == null || reachable.test(first.pos)) return first;
        var tops = new HashMap<Long, DemolitionTarget>();
        for (var dt : available) {
            if (dt.dimensionId != dim || dt.getStatus() != Status.PENDING) continue;
            var p = dt.pos;
            if (p.x == feet.x && p.z == feet.z && p.y < feet.y) continue;
            tops.merge(ReachPriorityPolicy.packColumnKey(p.x, p.z), dt, (a,b) -> a.pos.y >= b.pos.y ? a : b);
        }
        return tops.values().stream().filter(dt -> dt != first && reachable.test(dt.pos))
                .min(java.util.Comparator.comparingInt((DemolitionTarget dt) -> dt.pos.y).reversed()
                        .thenComparingDouble(dt -> dt.pos.distSq(feet))).orElse(first);
    }

    public synchronized DemolitionTarget pickNextTarget(BlockPos3 playerFeet) {
        Integer liveDim = activeClientWorldDimensionOrNull();
        return pickNextTarget(liveDim != null ? liveDim.intValue() : 0, playerFeet);
    }

    /** 纯无头可测试的原地优先 + 自顶向下拆除调度方法。 */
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
        if (!world.blockExists(pos.x, pos.y, pos.z) || PassiveBlacklistStore.get().isBlacklisted(pos)) return false;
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
