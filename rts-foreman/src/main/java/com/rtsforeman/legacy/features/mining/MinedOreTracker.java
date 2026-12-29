package com.rtsforeman.legacy.features.mining;

import com.rtsforeman.legacy.features.mining.math.GtnhOreSimMath;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 按维度追踪已挖掘或已证伪的预测矿石坐标（等价于 oHfok/oresim 的 MinedBlockTracker），
 * 防止 ESP 透视与 OreMiningController 重复锁定已挖空或证实不存在矿石（如洞穴空气/泥土）的位置。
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
