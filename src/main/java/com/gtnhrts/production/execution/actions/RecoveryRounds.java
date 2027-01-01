package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** 首轮先收所有可用目标。忙碌的机器靠观测唤醒；缺罐的目标在其余回收完成后再核一次。 */
final class RecoveryRounds {
    private final Map<BlockPos3, Long> running = new LinkedHashMap<>();
    private final Map<BlockPos3, Long> checkedOutputs = new LinkedHashMap<>();

    void checkedOutput(BlockPos3 port, long now) { checkedOutputs.put(port, now); }

    // 同一份回包只唤醒一次。保留原队列的其它仓口，不唤醒还在加工的输入端。
    boolean newOutput(BlockPos3 port, long observed) {
        Long last = checkedOutputs.get(port);
        if (last == null || observed <= last || retry.contains(port) || unresolved.containsKey(port)) return false;
        checkedOutputs.remove(port);
        return true;
    }
    private final Set<BlockPos3> retry = new java.util.LinkedHashSet<>();
    private final Set<BlockPos3> retried = new HashSet<>();
    private final Map<BlockPos3, String> unresolved = new LinkedHashMap<>();

    void busy(BlockPos3 pos, long tick) {
        running.put(pos, tick + 20);
    }

    void missing(BlockPos3 pos, String reason, boolean otherTargets) {
        if ((otherTargets || !running.isEmpty()) && !retried.contains(pos)) retry.add(pos);
        else unresolved.put(pos, reason);
    }

    BlockPos3 next(long tick, Predicate<BlockPos3> working) {
        var iterator = running.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (tick < entry.getValue()) continue;
            var pos = entry.getKey();
            if (working.test(pos)) {
                entry.setValue(tick + 10);
                continue;
            }
            iterator.remove();
            return pos;
        }
        if (running.isEmpty() && !retry.isEmpty()) {
            var pos = retry.iterator().next();
            retry.remove(pos);
            retried.add(pos);
            return pos;
        }
        return null;
    }

    boolean waiting() { return !running.isEmpty(); }
    boolean empty() { return running.isEmpty() && retry.isEmpty() && unresolved.isEmpty(); }
    String reason() { return String.join(" · ", unresolved.values()); }
}
