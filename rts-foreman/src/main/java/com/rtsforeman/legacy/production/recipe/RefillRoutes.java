package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 记住最近按缺口补料后验证通过的配方选择。配方索引重建时一起清空。
 * 这里只给出重算提示，不保留可执行计划、机器引用或任何虚拟库存。
 */
public final class RefillRoutes {
    private static final int LIMIT = 16;
    private final Map<ItemKey, Hint> hints = new LinkedHashMap<>(LIMIT, 0.75f, true);

    static final class Hint {
        final int count;
        final Map<String, String> originalPins;
        final Map<String, String> choices;
        final PlanDiagnostics.Replay replay;
        final Map<ItemKey, Integer> required;
        final List<List<?>> machines = new ArrayList<>();

        Hint(int count, Map<String, String> pins, Map<String, String> choices, Map<ItemKey, Integer> required,
             List<WorldStation> stations, PlanDiagnostics.Replay replay) {
            this.replay = replay;
            this.count = count;
            this.originalPins = new LinkedHashMap<>(pins);
            this.choices = Collections.unmodifiableMap(new LinkedHashMap<>(choices));
            this.required = new LinkedHashMap<>(required);
            for (WorldStation station : stations) machines.add(station.planningProperties());
        }
    }

    synchronized void remember(ItemKey item, int count, Map<String, String> pins,
                               Map<String, String> choices, Map<ItemKey, Integer> required,
                               List<WorldStation> stations, PlanDiagnostics.Replay replay) {
        hints.put(item, new Hint(count, pins, choices, required, stations, replay));
        if (hints.size() > LIMIT) hints.remove(hints.keySet().iterator().next());
    }

    synchronized Hint lookup(ItemKey item, int count, Map<String, String> pins,
                             Map<ItemKey, Integer> stock, List<WorldStation> stations) {
        Hint hint = hints.get(item);
        if (hint == null || count != hint.count || !hint.originalPins.equals(
                pins == null ? Collections.emptyMap() : pins)) return null;
        // 新建高炉、换仓或升温后应重新选路线，即使原先的低级机器仍然能开工。
        if (stations == null || stations.size() != hint.machines.size()) return null;
        for (int i = 0; i < stations.size(); i++) {
            if (!hint.machines.get(i).equals(stations.get(i).planningProperties())) return null;
        }
        for (Map.Entry<ItemKey, Integer> input : hint.required.entrySet()) {
            if (stock.getOrDefault(input.getKey(), 0) < input.getValue()) return null;
        }
        return hint;
    }
}
