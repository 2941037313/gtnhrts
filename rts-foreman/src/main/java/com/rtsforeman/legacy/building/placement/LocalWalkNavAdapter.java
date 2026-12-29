package com.rtsforeman.legacy.building.placement;

import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 本地版（不依赖 RTS 寻路栈）的 {@link BuildNavPort}：在 {@link World} 上对可行走格做 BFS。
 *
 * <p>「可行走」= 脚/头两格都可穿过（非固体、非液体）、下方是固体。邻居 = 同层四向 + 上一格台阶 + 下一格台阶。
 * 从 {@code from} 一次 BFS 得到所有可达格子的步数；站位候选 = 目标周围够得着（{@link #REACH}）的可行走格。
 * 只做粗粒度估算，不判视线——视线/支撑仍由 BlockPlaceAction 的现有安全判定负责。</p>
 */
public final class LocalWalkNavAdapter implements BuildNavPort {
    /** 玩家伸手够得着的距离（与原版放置给的一直）。 */
    public static final double REACH = 4.5;
    private static final int MAX_NODES = 20000;

    private final World world;
    private final int maxNodes;
    private BlockPos3 cachedFrom;
    private Map<BlockPos3, Integer> cachedDist;

    private static java.lang.ref.WeakReference<World> sharedWorld;
    private static LocalWalkNavAdapter sharedAdapter;

    /** 复用一个适配器（按 World）；distancesFrom 会按 from 缓存，玩家不动时不会反复 BFS。 */
    public static synchronized LocalWalkNavAdapter shared(World world) {
        if (world == null) return null;
        World prev = sharedWorld == null ? null : sharedWorld.get();
        if (sharedAdapter == null || prev != world) {
            sharedAdapter = new LocalWalkNavAdapter(world, 6000);
            sharedWorld = new java.lang.ref.WeakReference<>(world);
        }
        return sharedAdapter;
    }

    public LocalWalkNavAdapter(World world) {
        this(world, MAX_NODES);
    }

    public LocalWalkNavAdapter(World world, int maxNodes) {
        this.world = world;
        this.maxNodes = Math.max(64, maxNodes);
    }

    @Override
    public StandChoice reachableStand(BlockPos3 from, PlacementTarget target) {
        if (target == null) return null;
        return bestStand(distancesFrom(from), target.pos);
    }

    @Override
    public Map<PlacementTarget, StandChoice> reachableStands(BlockPos3 from, Collection<PlacementTarget> targets) {
        Map<PlacementTarget, StandChoice> out = new LinkedHashMap<>();
        if (targets == null || from == null) return out;
        Map<BlockPos3, Integer> dist = distancesFrom(from);
        for (PlacementTarget t : targets) {
            if (t == null) continue;
            StandChoice c = bestStand(dist, t.pos);
            if (c != null) out.put(t, c);
        }
        return out;
    }

    @Override
    public int walkCost(BlockPos3 from, BlockPos3 stand) {
        if (from == null || stand == null) return -1;
        Integer d = distancesFrom(from).get(stand);
        return d == null ? -1 : d;
    }

    private StandChoice bestStand(Map<BlockPos3, Integer> dist, BlockPos3 tp) {
        if (tp == null || dist.isEmpty()) return null;
        StandChoice best = null;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    int sx = tp.x + dx, sy = tp.y + dy, sz = tp.z + dz;
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    if (!withinReach(sx, sy, sz, tp)) continue;
                    if (!walkable(sx, sy, sz)) continue;
                    Integer d = dist.get(new BlockPos3(sx, sy, sz));
                    if (d == null) continue;
                    int reach = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
                    if (best == null || d < best.walkCost
                            || (d == best.walkCost && reach < best.reachCost)) {
                        best = new StandChoice(new BlockPos3(sx, sy, sz), d, reach);
                    }
                }
            }
        }
        return best;
    }

    private static boolean withinReach(int sx, int sy, int sz, BlockPos3 tp) {
        double ex = sx + 0.5, ey = sy + 1.62, ez = sz + 0.5;
        double tx = tp.x + 0.5, ty = tp.y + 0.5, tz = tp.z + 0.5;
        double d2 = (ex - tx) * (ex - tx) + (ey - ty) * (ey - ty) + (ez - tz) * (ez - tz);
        return d2 <= REACH * REACH;
    }

    private boolean walkable(int x, int y, int z) {
        if (world == null || y <= 0 || y >= 255) return false;
        if (!world.blockExists(x, y, z) || !world.blockExists(x, y - 1, z) || !world.blockExists(x, y + 1, z)) {
            return false;
        }
        Block below = world.getBlock(x, y - 1, z);
        Block feet = world.getBlock(x, y, z);
        Block head = world.getBlock(x, y + 1, z);
        if (below == null || feet == null || head == null) return false;
        if (below.getMaterial() == null || !below.getMaterial().isSolid()) return false;
        if (below.getMaterial().isLiquid()) return false;
        if (feet.getMaterial() == null || feet.getMaterial().isSolid()) return false;
        if (head.getMaterial() == null || head.getMaterial().isSolid()) return false;
        return !feet.getMaterial().isLiquid() && !head.getMaterial().isLiquid();
    }

    private Map<BlockPos3, Integer> distancesFrom(BlockPos3 from) {
        if (from == null) return java.util.Collections.emptyMap();
        if (cachedFrom != null && cachedFrom.equals(from) && cachedDist != null) return cachedDist;
        Map<BlockPos3, Integer> dist = new HashMap<>();
        ArrayDeque<BlockPos3> q = new ArrayDeque<>();
        dist.put(from, 0);
        q.add(from);
        final int[] ddx = {1, -1, 0, 0};
        final int[] ddz = {0, 0, 1, -1};
        int visited = 0;
        while (!q.isEmpty() && visited < maxNodes) {
            BlockPos3 c = q.poll();
            visited++;
            int d = dist.get(c);
            for (int i = 0; i < 4; i++) {
                for (int dy = 0; dy >= -1; dy--) {
                    BlockPos3 n = new BlockPos3(c.x + ddx[i], c.y + dy, c.z + ddz[i]);
                    if (dist.containsKey(n)) continue;
                    if (!walkable(n.x, n.y, n.z)) continue;
                    dist.put(n, d + (dy == 0 ? 1 : 2));
                    q.add(n);
                }
                // 上一格台阶（需要头顶有空间，walkable 已检查脚/头）
                BlockPos3 up = new BlockPos3(c.x + ddx[i], c.y + 1, c.z + ddz[i]);
                if (!dist.containsKey(up) && walkable(up.x, up.y, up.z)) {
                    dist.put(up, d + 2);
                    q.add(up);
                }
            }
        }
        cachedFrom = from;
        cachedDist = dist;
        return dist;
    }
}
