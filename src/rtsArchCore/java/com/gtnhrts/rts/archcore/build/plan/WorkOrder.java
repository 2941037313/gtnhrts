package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.StructureSpec;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Immutable deterministic work order; never a task/progress/claim ledger or executable authority. */
public record WorkOrder(String orderId, TaskId taskId, String blueprintId, String sourceHash, String planId,
        String planHash, String orderHash, int dimension, GridPos anchorCell, long worldRevision, long observedAtTick,
        List<BuildStage> stages, List<Integer> deferredSteps, Map<ItemKey, Integer> required,
        Map<ItemKey, Integer> available, Map<ItemKey, Integer> missing, boolean materialKnown, List<MaterialGap> gaps,
        List<ProductionNeed> productionNeeds, List<WorkOrderIssue> issues, List<StructureSpec> structures,
        boolean stale) {
    public WorkOrder {
        requireText(orderId, "orderId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(blueprintId, "blueprintId");
        Objects.requireNonNull(sourceHash, "sourceHash");
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(planHash, "planHash");
        requireText(orderHash, "orderHash");
        Objects.requireNonNull(anchorCell, "anchorCell");
        if (worldRevision < 0L || observedAtTick < 0L) throw new IllegalArgumentException("negative revision/tick");
        Objects.requireNonNull(stages, "stages");
        List<BuildStage> stageCopy = new ArrayList<>(stages);
        for (int i = 0; i < stageCopy.size(); i++) {
            BuildStage stage = Objects.requireNonNull(stageCopy.get(i), "stage");
            if (stage.index() != i) throw new IllegalArgumentException("stage indexes must be contiguous from zero");
        }
        stages = List.copyOf(stageCopy);
        Objects.requireNonNull(deferredSteps, "deferredSteps");
        TreeSet<Integer> deferred = new TreeSet<>();
        for (Integer index : deferredSteps) {
            if (index == null || index < 0) throw new IllegalArgumentException("invalid deferred step index");
            deferred.add(index);
        }
        deferredSteps = List.copyOf(deferred);
        required = itemMap(required, "required");
        available = itemMap(available, "available");
        missing = itemMap(missing, "missing");
        Objects.requireNonNull(gaps, "gaps");
        for (MaterialGap gap : gaps) Objects.requireNonNull(gap, "gap");
        gaps = List.copyOf(gaps);
        Objects.requireNonNull(productionNeeds, "productionNeeds");
        for (ProductionNeed need : productionNeeds) Objects.requireNonNull(need, "productionNeed");
        productionNeeds = List.copyOf(productionNeeds);
        Objects.requireNonNull(issues, "issues");
        for (WorkOrderIssue issue : issues) Objects.requireNonNull(issue, "issue");
        issues = List.copyOf(issues);
        structures = List.copyOf(Objects.requireNonNull(structures, "structures"));
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }

    private static Map<ItemKey, Integer> itemMap(Map<ItemKey, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        List<ItemKey> keys = new ArrayList<>(source.keySet());
        keys.sort(Comparator.comparing(ItemKey::canonical));
        LinkedHashMap<ItemKey, Integer> copy = new LinkedHashMap<>();
        for (ItemKey key : keys) {
            Objects.requireNonNull(key, name + " key");
            Integer amount = Objects.requireNonNull(source.get(key), name + " amount");
            if (amount < 0) throw new IllegalArgumentException(name + " amounts must be >= 0");
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }
}
