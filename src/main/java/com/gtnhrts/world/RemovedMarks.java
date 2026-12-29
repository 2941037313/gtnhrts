package com.gtnhrts.world;

import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.StorageAccessConfig.RemovedArea;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Explicit blocks survive painting, pausing and deleting a region. Owned by StorageAccessConfig. */
final class RemovedMarks {
    final boolean storage;
    final Set<BlockPos3> blocks = new LinkedHashSet<>();
    final List<RemovedArea> areas = new ArrayList<>();

    RemovedMarks(boolean storage) { this.storage = storage; }

    void clear() {
        blocks.clear();
        areas.clear();
    }

    boolean covers(BlockPos3 pos) {
        if (pos == null) return false;
        if (blocks.contains(pos)) return true;
        for (var area : areas) if (area.region().contains(pos)) return true;
        return false;
    }

    boolean blocksMachine(BlockPos3 pos) {
        if (blocks.contains(pos)) return true;
        for (var area : areas) if (area.enabled() && area.region().contains(pos)) return true;
        return false;
    }

    boolean denies(BlockPos3 pos, BlockPos3 partner, boolean fetch) {
        for (var area : areas) {
            if (!area.enabled() || (fetch ? area.allowFetch() : area.allowDeposit())) continue;
            if (area.region().contains(pos) || partner != null && area.region().contains(partner)) return true;
        }
        return false;
    }

    void paint(Region box) {
        for (var area : areas) {
            var r = area.region();
            if (r.minX == box.minX && r.maxX == box.maxX && r.minY == box.minY && r.maxY == box.maxY
                    && r.minZ == box.minZ && r.maxZ == box.maxZ && area.enabled()
                    && area.allowFetch() == !storage && area.allowDeposit() == !storage) return;
        }
        areas.add(new RemovedArea(box, storage, true, !storage, !storage));
    }

    void erase(BlockPos3 pos) {
        blocks.remove(pos);
        if (!areas.isEmpty()) cut(new Region("单格", pos.x, pos.y, pos.z, pos.x, pos.y, pos.z));
    }

    void erase(Region mask) {
        blocks.removeIf(mask::contains);
        cut(mask);
    }

    private void cut(Region mask) {
        var result = new ArrayList<RemovedArea>();
        for (var area : areas) {
            var r = area.region();
            if (r.maxX < mask.minX || r.minX > mask.maxX || r.maxY < mask.minY || r.minY > mask.maxY
                    || r.maxZ < mask.minZ || r.minZ > mask.maxZ) {
                result.add(area);
                continue;
            }
            var pieces = new ArrayList<Region>();
            StorageMarks.appendRemainder(pieces, r, mask);
            for (var piece : pieces) result.add(area.withRegion(piece));
        }
        areas.clear();
        areas.addAll(result);
    }
}
