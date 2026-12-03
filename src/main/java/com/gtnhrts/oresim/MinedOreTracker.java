package com.gtnhrts.oresim;

import com.gtnhrts.oresim.math.GtnhOreSimMath;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Tracks mined or disproven predicted ore positions per dimension (equivalent to oHfok/oresim's MinedBlockTracker).
 * Prevents ESP and BaritoneOreMiner from re-targeting blocks already mined or proven absent (e.g. cave air / dirt).
 */
public final class MinedOreTracker {
    private final Map<Integer, Set<Long>> resolvedByDim = new HashMap<>();

    public synchronized void markResolved(int dimId, int x, int y, int z) {
        resolvedByDim.computeIfAbsent(dimId, k -> new HashSet<>()).add(GtnhOreSimMath.packBlockPos(x, y, z));
    }

    public synchronized boolean isResolved(int dimId, int x, int y, int z) {
        Set<Long> set = resolvedByDim.get(dimId);
        return set != null && set.contains(GtnhOreSimMath.packBlockPos(x, y, z));
    }

    public synchronized boolean isResolved(int dimId, long packedPos) {
        Set<Long> set = resolvedByDim.get(dimId);
        return set != null && set.contains(packedPos);
    }

    public synchronized int size(int dimId) {
        Set<Long> set = resolvedByDim.get(dimId);
        return set != null ? set.size() : 0;
    }

    public synchronized void clearDimension(int dimId) {
        resolvedByDim.remove(dimId);
    }

    public synchronized void clearAll() {
        resolvedByDim.clear();
    }
}
