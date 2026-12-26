package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** One immutable executable stage slice; stages preserve plan step order and never split a step. */
public record BuildStage(int index, String stageId, StageKind kind, List<Integer> stepIndexes,
        Set<Integer> dependsOn, int cellCount, int blockedCells, Map<ItemKey, Integer> materialCost) {
    public BuildStage {
        if (index < 0) throw new IllegalArgumentException("index must be >= 0");
        if (stageId == null || stageId.isBlank()) throw new IllegalArgumentException("stageId must not be blank");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(stepIndexes, "stepIndexes");
        List<Integer> steps = new ArrayList<>(stepIndexes);
        Set<Integer> seenSteps = new LinkedHashSet<>();
        for (Integer step : steps) {
            if (step == null || step < 0 || !seenSteps.add(step))
                throw new IllegalArgumentException("stepIndexes must be unique non-negative integers");
        }
        steps.sort(Integer::compareTo);
        stepIndexes = List.copyOf(steps);
        Objects.requireNonNull(dependsOn, "dependsOn");
        TreeSet<Integer> deps = new TreeSet<>();
        for (Integer dep : dependsOn) {
            if (dep == null || dep < 0 || dep >= index)
                throw new IllegalArgumentException("dependsOn must reference strictly earlier stages");
            deps.add(dep);
        }
        dependsOn = Collections.unmodifiableSet(deps);
        if (cellCount < 0 || blockedCells < 0 || blockedCells > cellCount)
            throw new IllegalArgumentException("invalid stage cell counts");
        Objects.requireNonNull(materialCost, "materialCost");
        List<ItemKey> keys = new ArrayList<>(materialCost.keySet());
        keys.sort(Comparator.comparing(ItemKey::canonical));
        LinkedHashMap<ItemKey, Integer> ordered = new LinkedHashMap<>();
        for (ItemKey key : keys) {
            Integer amount = Objects.requireNonNull(materialCost.get(key), "material amount");
            if (key == null || amount < 0) throw new IllegalArgumentException("material amounts must be >= 0");
            if (amount > 0) ordered.put(key, amount);
        }
        materialCost = Collections.unmodifiableMap(ordered);
    }
}
