package com.gtnhrts.features.mining.automation;

import com.gtnhrts.world.BlockPos3;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/** 勘探完成后一次排好整条采矿路线。每层逐行往返，从上层末端接到下层。 */
final class VeinLayerCursor {
    private final List<BlockPos3> route;
    final MiningArea bounds;
    private int layerStart;
    private int nextLayer;
    private final Deque<BlockPos3> pending = new ArrayDeque<>();
    private final Deque<BlockPos3> deferred = new ArrayDeque<>();
    private final Set<BlockPos3> skipped = new java.util.HashSet<>();
    void skip() {
        skipped.add(current());
        advance(false);
    }
    private boolean retrying;
    private boolean changed;
    private BlockPos3 blocked;

    VeinLayerCursor(Set<BlockPos3> targets, BlockPos3 feet) {
        route = new ArrayList<>(targets);
        route.sort(Comparator.comparingInt((BlockPos3 p) -> p.y).reversed()
                .thenComparingInt(p -> p.z).thenComparingInt(p -> p.x));
        int west = Integer.MAX_VALUE, east = Integer.MIN_VALUE;
        int north = Integer.MAX_VALUE, south = Integer.MIN_VALUE;
        int start = 0;
        while (start < route.size()) {
            int end = start;
            boolean reverseRow = false;
            while (end < route.size() && route.get(end).y == route.get(start).y) {
                int row = end;
                BlockPos3 first = route.get(row);
                while (end < route.size() && route.get(end).y == first.y && route.get(end).z == first.z) end++;
                west = Math.min(west, first.x);
                east = Math.max(east, route.get(end - 1).x + 1);
                north = Math.min(north, first.z);
                south = Math.max(south, first.z + 1);
                if (reverseRow) Collections.reverse(route.subList(row, end));
                reverseRow = !reverseRow;
            }
            if (feet.distSq(route.get(end - 1)) < feet.distSq(route.get(start))) {
                Collections.reverse(route.subList(start, end));
            }
            feet = route.get(end - 1);
            start = end;
        }
        bounds = new MiningArea(west, east, north, south, route.get(route.size()-1).y, route.get(0).y);
        openNextLayer();
    }

    BlockPos3 current() { return pending.peekFirst(); }
    BlockPos3 blocked() { return blocked; }

    private void openNextLayer() {
        if (nextLayer == route.size()) return;
        layerStart = nextLayer;
        int y = route.get(nextLayer).y;
        while (nextLayer < route.size() && route.get(nextLayer).y == y) pending.addLast(route.get(nextLayer++));
        retrying = false;
    }

    void defer() {
        deferred.addLast(current());
        advance(false);
    }

    void advance(boolean mined) {
        pending.removeFirst();
        changed |= mined;
        if (!pending.isEmpty()) return;
        if (changed) {
            // 沙砾可能回填已挖过的位置，换层前复查同层所有计划格。
            for (int i = nextLayer - 1; i >= layerStart; i--)
                if (!skipped.contains(route.get(i))) pending.addLast(route.get(i));
            deferred.clear();
            retrying = true;
            if (pending.isEmpty()) openNextLayer();
        } else if (deferred.isEmpty()) {
            openNextLayer();
        } else if (retrying) {
            blocked = deferred.getFirst();
        } else {
            // 从本层另一端补挖；已经挖通的石头可能给剩余目标打开了新的一面。
            while (!deferred.isEmpty()) pending.addLast(deferred.removeLast());
            retrying = true;
        }
        changed = false;
    }
}
