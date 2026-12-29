package com.rtsforeman.legacy.features.mining.automation;

import com.rtsforeman.legacy.world.BlockPos3;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** 在相连的水面上找可登岸的位置；大水面按已搜索到的边界分段前进。 */
final class ShorePath {
    enum Cell { WATER, BANK, BLOCKED }
    interface Terrain { Cell at(BlockPos3 pos); }

    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    static final int RADIUS = 24;

    static ArrayDeque<BlockPos3> find(BlockPos3 start, int goalX, int goalZ, boolean allowPassingBank, Terrain terrain, Set<BlockPos3> avoid) {
        ArrayDeque<BlockPos3> queue = new ArrayDeque<>();
        Map<BlockPos3, BlockPos3> parent = new HashMap<>();
        queue.add(start);
        parent.put(start, start);
        BlockPos3 bank = null, frontier = null;
        double bankCost = Double.POSITIVE_INFINITY, frontierCost = Double.POSITIVE_INFINITY;
        for (int steps = 1; !queue.isEmpty(); steps++) {
            for (int count = queue.size(); count > 0; count--) {
                BlockPos3 from = queue.removeFirst();
                for (int[] dir : DIRECTIONS) {
                    BlockPos3 pos = from.offset(dir[0], 0, dir[1]);
                    if (parent.containsKey(pos) || avoid.contains(pos)) continue;
                    parent.put(pos, from);
                    Cell cell = terrain.at(pos);
                    if (cell == Cell.BLOCKED) continue;
                    double score = steps + 1.5 * Math.hypot(goalX - pos.x, goalZ - pos.z);
                    if (cell == Cell.BANK) {
                        if (score < bankCost) { bank = pos; bankCost = score; }
                    } else if (Math.max(Math.abs(pos.x - start.x), Math.abs(pos.z - start.z)) == RADIUS) {
                        if (score < frontierCost) { frontier = pos; frontierCost = score; }
                    } else {
                        queue.addLast(pos);
                    }
                }
            }
        }
        boolean goalOutsideSearch = Math.max(Math.abs(goalX - start.x), Math.abs(goalZ - start.z)) > RADIUS;
        BlockPos3 end = bank;
        if (bank == null || (allowPassingBank && goalOutsideSearch && frontierCost + 2 < bankCost)) end = frontier;
        ArrayDeque<BlockPos3> route = new ArrayDeque<>();
        for (BlockPos3 pos = end; pos != null && !pos.equals(start); pos = parent.get(pos)) route.addFirst(pos);
        return route;
    }
}
