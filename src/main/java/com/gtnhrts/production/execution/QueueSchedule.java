package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 只有前台订单可以驱动角色。后台订单保留已投料的机器、取料账和自己的重试次数。 */
final class QueueSchedule {
    record Worker(ProductionJob job, JobRecoveryManager.RecoverySnapshot order, int materials, int chance,
                  int windows, Set<InputStall.Source> reviewed, TaskReport report) {
        Worker(ProductionJob job, JobRecoveryManager.RecoverySnapshot order) {
            this(job, order, 0, 0, 0, Set.of(), null);
        }
    }

    private record Held(String reason, Map<ItemKey, Integer> stock, List<ActiveMachineRun> machines) {}
    private final Map<String, Worker> parked = new LinkedHashMap<>();
    private final Map<String, Held> blocked = new LinkedHashMap<>();
    private final Map<String, Long> probeAfter = new LinkedHashMap<>();
    private long tick;

    void park(Worker worker) { parked.put(worker.order.entryId, worker); }
    Worker take(String id) { return parked.remove(id); }
    Worker get(String id) { return parked.get(id); }
    boolean hasWorkers() { return !parked.isEmpty(); }
    boolean scheduled(String id) { return parked.containsKey(id) || blocked.containsKey(id); }
    boolean blocked(String id) { return blocked.containsKey(id); }
    String reason(String id) { return blocked(id) ? java.util.Objects.toString(blocked.get(id).reason, "") : ""; }
    List<Worker> workers() { return List.copyOf(parked.values()); }

    void hold(String id, String reason, Map<ItemKey, Integer> stock, List<ActiveMachineRun> machines) {
        remove(id);
        blocked.put(id, new Held(reason, Map.copyOf(stock), List.copyOf(machines)));
    }

    void remove(String id) {
        parked.remove(id);
        blocked.remove(id);
        probeAfter.remove(id);
    }

    void reset() {
        parked.clear();
        blocked.clear();
        probeAfter.clear();
    }

    /** 上一单已遍历整棵树仍无动作，先给下一单一次机会。任何实质进度后立即重查更早的单。 */
    void observed(String id, boolean idle, boolean waitingForProtection) {
        if (idle) probeAfter.putIfAbsent(id, tick + Math.max(parked.size() + 1, waitingForProtection ? 20 : 6));
        else probeAfter.clear();
    }

    void advance(Minecraft mc) {
        tick++;
        for (var worker : parked.values()) worker.job.observeMachines(mc);
    }

    String next(List<String> ids, String current) {
        for (String id : ids) {
            if (blocked(id) || !id.equals(current) && !parked.containsKey(id)) continue;
            if (probeAfter.getOrDefault(id, 0L) > tick) continue;
            probeAfter.remove(id);
            return id;
        }
        if (current != null) return current;
        for (var id : ids) if (parked.containsKey(id)) return id;
        return null;
    }

    record Context(Map<ItemKey, Integer> earlier, Map<ItemKey, Integer> others,
                   List<ActiveMachineRun> machines, Set<ItemKey> incoming, int running) {}

    /** 所有控制器及仓室互斥。前单原料有优先权，后单原料只用于防止清包时把在途材料存走。 */
    Context context(List<String> ids, String selected) {
        var earlier = new LinkedHashMap<ItemKey, Integer>();
        var others = new LinkedHashMap<ItemKey, Integer>();
        var machines = new ArrayList<ActiveMachineRun>();
        var incoming = new java.util.HashSet<ItemKey>();
        int running = 0;
        boolean prior = true;
        for (String id : ids) {
            if (id.equals(selected)) {
                prior = false;
                continue;
            }
            Map<ItemKey, Integer> reserve;
            var worker = parked.get(id);
            if (worker != null) {
                reserve = worker.job.outstanding();
                machines.addAll(worker.job.recoveryRuns());
                running += worker.job.getRunningMachineCount();
                if (prior) worker.job.pendingOutputs(incoming);
            } else {
                var hold = blocked.get(id);
                if (hold == null) continue;
                reserve = hold.stock;
                machines.addAll(hold.machines);
            }
            if (prior) reserve.forEach((key, n) -> earlier.merge(key, n, StageSupplies::add));
            reserve.forEach((key, n) -> others.merge(key, n, StageSupplies::add));
        }
        return new Context(earlier, others, machines, incoming, running);
    }

    void reserveEarlier(Map<ItemKey, Integer> stock, List<String> ids, String selected) {
        if (parked.isEmpty() && blocked.isEmpty()) return;
        ProductionQueue.deductBaseResources(stock, context(ids, selected).earlier);
    }
}
