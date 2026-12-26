package com.gtnhrts.rts.addons.exploration.mining;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Walks only existing loaded standable positions; never digs, bridges, pillars or flies. */
public final class RetreatPlanner {
    public record Route(List<BlockPos> steps, int ticks, boolean safe, BlockPos goal, String blockerCode) {
        public Route {
            steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
            Objects.requireNonNull(blockerCode, "blockerCode");
            if (ticks < 0) throw new IllegalArgumentException("ticks must be >= 0");
            if (safe && (steps.isEmpty() || goal == null || !blockerCode.isEmpty())) {
                throw new IllegalArgumentException("safe route needs steps/goal and no blocker");
            }
            if (!safe && blockerCode.isEmpty()) throw new IllegalArgumentException("unsafe route needs blocker");
        }
    }

    private RetreatPlanner() {
    }

    public static Route plan(WorldSnapshot snapshot, BlockPos from, List<BlockPos> preferredSafePositions,
            MiningPolicy policy) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(preferredSafePositions, "preferredSafePositions");
        Objects.requireNonNull(policy, "policy");
        Map<BlockPos, BlockView> blocks = byPos(snapshot);
        if (!safeStand(blocks, from)) return unsafe();
        LinkedHashMap<BlockPos, BlockPos> parent = new LinkedHashMap<>();
        LinkedHashMap<BlockPos, Integer> dist = new LinkedHashMap<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        dist.put(from, 0);
        queue.add(from);
        while (!queue.isEmpty()) {
            BlockPos current = queue.removeFirst();
            int currentDist = dist.get(current);
            if (currentDist >= policy.retreatTimeoutTicks()) continue;
            for (BlockPos next : neighbours(current)) {
                if (dist.containsKey(next) || !safeStand(blocks, next)) continue;
                dist.put(next, currentDist + 1);
                parent.put(next, current);
                queue.addLast(next);
            }
        }
        BlockPos best = null;
        int bestDist = Integer.MAX_VALUE;
        for (BlockPos candidate : preferredSafePositions) {
            if (candidate == null) continue;
            Integer d = dist.get(candidate);
            if (d != null && d < bestDist) {
                best = candidate;
                bestDist = d;
            }
        }
        if (best == null || bestDist > policy.retreatTimeoutTicks()) return unsafe();
        ArrayList<BlockPos> steps = new ArrayList<>();
        BlockPos cursor = best;
        steps.add(cursor);
        while (!cursor.equals(from)) {
            cursor = parent.get(cursor);
            if (cursor == null) return unsafe();
            steps.add(cursor);
        }
        Collections.reverse(steps);
        return new Route(steps, bestDist, true, best, "");
    }

    public static boolean safeStand(Map<BlockPos, BlockView> blocks, BlockPos pos) {
        BlockView feet = blocks.get(pos);
        BlockView head = blocks.get(new BlockPos(pos.x(), pos.y() + 1, pos.z()));
        BlockView below = blocks.get(MiningSafetyGuard.below(pos));
        if (feet == null || head == null || below == null) return false;
        if (!feet.loaded() || !feet.passable() || MiningSafetyGuard.isHazardBlock(feet)) return false;
        if (!head.loaded() || !head.passable() || MiningSafetyGuard.isHazardBlock(head)) return false;
        return below.loaded() && below.standable() && !MiningSafetyGuard.isHazardBlock(below);
    }

    private static List<BlockPos> neighbours(BlockPos p) {
        return List.of(new BlockPos(p.x(), p.y(), p.z() - 1), new BlockPos(p.x(), p.y(), p.z() + 1),
                new BlockPos(p.x() - 1, p.y(), p.z()), new BlockPos(p.x() + 1, p.y(), p.z()),
                new BlockPos(p.x(), p.y() + 1, p.z()), new BlockPos(p.x(), p.y() - 1, p.z()));
    }

    private static Route unsafe() {
        return new Route(List.of(), 0, false, null, "NO_SAFE_ROUTE");
    }

    private static Map<BlockPos, BlockView> byPos(WorldSnapshot snapshot) {
        LinkedHashMap<BlockPos, BlockView> map = new LinkedHashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) map.putIfAbsent(block.pos(), block);
        }
        return map;
    }
}
