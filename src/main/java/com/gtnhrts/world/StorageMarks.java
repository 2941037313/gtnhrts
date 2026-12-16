package com.gtnhrts.world;

import com.gtnhrts.world.PassiveBlacklistStore.Region;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 一种颜色的仓储标记。仅由 StorageAccessConfig 在持锁时读写。 */
final class StorageMarks {
    final Set<BlockPos3> blocks = new LinkedHashSet<>();
    final List<Region> regions = new ArrayList<>();

    boolean contains(BlockPos3 pos) {
        if (pos == null) return false;
        if (blocks.contains(pos)) return true;
        for (Region region : regions) {
            if (region.contains(pos)) return true;
        }
        return false;
    }

    boolean isEmpty() {
        return blocks.isEmpty() && regions.isEmpty();
    }

    void clear() {
        blocks.clear();
        regions.clear();
    }

    boolean erase(BlockPos3 pos) {
        boolean removed = blocks.remove(pos);
        // 旧配置允许单点与多个框同时覆盖一格，必须把每一层都清除。
        if (regions.isEmpty()) return removed;
        return cut(new Region("单格", pos.x, pos.y, pos.z, pos.x, pos.y, pos.z)) || removed;
    }

    void erase(Region mask) {
        blocks.removeIf(mask::contains);
        cut(mask);
    }

    /** 只在有交集时重建区域列表。开销取决于区域数，不遍历框内方块。 */
    private boolean cut(Region mask) {
        List<Region> result = null;
        for (int i = 0; i < regions.size(); i++) {
            Region r = regions.get(i);
            if (r.maxX < mask.minX || r.minX > mask.maxX
                    || r.maxY < mask.minY || r.minY > mask.maxY
                    || r.maxZ < mask.minZ || r.minZ > mask.maxZ) {
                if (result != null) result.add(r);
                continue;
            }
            if (result == null) result = new ArrayList<>(regions.subList(0, i));
            appendRemainder(result, r, mask);
        }
        if (result == null) return false;
        regions.clear();
        regions.addAll(result);
        return true;
    }

    // 两端都包含在框内。依次切去交集左右、上下、前后的部分，每次只处理前一步留下的中间段。
    private static void appendRemainder(List<Region> out, Region r, Region mask) {
        int x0 = Math.max(r.minX, mask.minX), x1 = Math.min(r.maxX, mask.maxX);
        int y0 = Math.max(r.minY, mask.minY), y1 = Math.min(r.maxY, mask.maxY);
        int z0 = Math.max(r.minZ, mask.minZ), z1 = Math.min(r.maxZ, mask.maxZ);

        if (r.minX < x0) out.add(new Region(r.label, r.minX, r.minY, r.minZ, x0 - 1, r.maxY, r.maxZ));
        if (x1 < r.maxX) out.add(new Region(r.label, x1 + 1, r.minY, r.minZ, r.maxX, r.maxY, r.maxZ));
        if (r.minY < y0) out.add(new Region(r.label, x0, r.minY, r.minZ, x1, y0 - 1, r.maxZ));
        if (y1 < r.maxY) out.add(new Region(r.label, x0, y1 + 1, r.minZ, x1, r.maxY, r.maxZ));
        if (r.minZ < z0) out.add(new Region(r.label, x0, y0, r.minZ, x1, y1, z0 - 1));
        if (z1 < r.maxZ) out.add(new Region(r.label, x0, y0, z1 + 1, x1, y1, r.maxZ));
    }
}
