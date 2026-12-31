package com.gtnhrts.world;

import java.util.LinkedHashMap;
import java.util.Map;

/** 在客户端线程合并同一订单连续点名的坐标。控制器轮流取样，仓口和仓储也能轮到。 */
final class WorkshopQueue {
    private final Map<BlockPos3, Long> machines = new LinkedHashMap<>();
    private final Map<BlockPos3, Long> stores = new LinkedHashMap<>();
    private BlockPos3 focus;
    private boolean preferStore;
    private long nextMachine;

    void offer(BlockPos3 pos, boolean machine, long now) {
        var group = machine ? machines : stores;
        if (group.size() < 128 || group.containsKey(pos)) group.put(pos, now + 2000);
    }

    void focus(BlockPos3 pos, long now) {
        offer(pos, false, now);
        focus = pos;
    }

    boolean empty() { return machines.isEmpty() && stores.isEmpty(); }

    BlockPos3 poll(long now) {
        machines.values().removeIf(until -> until < now);
        stores.values().removeIf(until -> until < now);
        if (focus != null) {
            var next = focus;
            focus = null;
            if (stores.remove(next) != null) {
                preferStore = false;
                return next;
            }
        }
        boolean machine = !machines.isEmpty() && now >= nextMachine && (!preferStore || stores.isEmpty());
        var group = machine ? machines : stores;
        if (group.isEmpty()) return null;
        if (machine) nextMachine = now + (machines.size() == 1 ? 500 : 250);
        preferStore = machine;
        var pos = group.keySet().iterator().next();
        group.remove(pos);
        return pos;
    }

    void clear() {
        focus = null;
        machines.clear();
        stores.clear();
        preferStore = false;
        nextMachine = 0;
    }
}
