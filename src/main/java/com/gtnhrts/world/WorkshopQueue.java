package com.gtnhrts.world;

import java.util.LinkedHashMap;
import java.util.Map;

/** 在客户端线程合并同一订单连续点名的坐标。控制器轮流取样，仓口和仓储也能轮到。 */
final class WorkshopQueue {
    private final Map<BlockPos3, Long> machines = new LinkedHashMap<>();
    private final Map<BlockPos3, Long> stores = new LinkedHashMap<>();
    private final Map<BlockPos3, Long> due = new LinkedHashMap<>();
    private final Map<BlockPos3, Long> retryAfter = new LinkedHashMap<>();
    private long nextDue;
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

    // Before leaving, request the relevant controller or outlet ahead of unrelated background reads.
    void beforePickup(BlockPos3 pos, boolean machine, long now) {
        offer(pos, machine, now);
        if (due.size() < 64) due.putIfAbsent(pos, now + 1250);
    }

    void timeout(BlockPos3 pos, long now) {
        retryAfter.put(pos, now + 5000);
    }

    BlockPos3 poll(long now) {
        machines.values().removeIf(until -> until < now);
        stores.values().removeIf(until -> until < now);
        retryAfter.values().removeIf(until -> until <= now);
        due.values().removeIf(until -> until < now);
        if (!retryAfter.isEmpty()) {
            machines.keySet().removeAll(retryAfter.keySet());
            stores.keySet().removeAll(retryAfter.keySet());
            due.keySet().removeAll(retryAfter.keySet());
        }
        if (focus != null) {
            var next = focus;
            focus = null;
            if (stores.remove(next) != null) {
                due.remove(next);
                preferStore = false;
                return next;
            }
        }
        if (!due.isEmpty() && now >= nextDue) {
            var it = due.keySet().iterator();
            var pos = it.next();
            it.remove();
            boolean machine = machines.remove(pos) != null;
            if (machine || stores.remove(pos) != null) {
                nextDue = now + 500;
                preferStore = machine;
                return pos;
            }
        }
        boolean machine = !machines.isEmpty() && now >= nextMachine && (!preferStore || stores.isEmpty());
        var group = machine ? machines : stores;
        if (group.isEmpty()) return null;
        if (machine) nextMachine = now + (machines.size() == 1 ? 500 : 250);
        preferStore = machine;
        var pos = group.keySet().iterator().next();
        group.remove(pos);
        due.remove(pos);
        return pos;
    }

    void clear() {
        focus = null;
        machines.clear();
        stores.clear();
        due.clear();
        retryAfter.clear();
        nextDue = 0;
        preferStore = false;
        nextMachine = 0;
    }
}
