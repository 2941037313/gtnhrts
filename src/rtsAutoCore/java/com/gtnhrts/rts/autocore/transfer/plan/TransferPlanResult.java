package com.gtnhrts.rts.autocore.transfer.plan;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.TransferPlan;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable planner result. A null plan is a refusal, not a partial executable plan. */
public record TransferPlanResult(
        TransferPlan plan,
        boolean complete,
        List<TransferPlanIssue> issues,
        Map<ResourceKey, Long> plannedByKey,
        Map<ResourceKey, Long> shortfallByKey,
        long createdAtTick) {
    public TransferPlanResult {
        if (issues == null) throw new IllegalArgumentException("issues");
        List<TransferPlanIssue> issueCopy = new ArrayList<>(issues.size());
        for (TransferPlanIssue issue : issues) {
            if (issue == null) throw new IllegalArgumentException("issue");
            issueCopy.add(issue);
        }
        issues = List.copyOf(issueCopy);
        plannedByKey = amounts(plannedByKey, "plannedByKey");
        shortfallByKey = amounts(shortfallByKey, "shortfallByKey");
        if (createdAtTick < 0L) throw new IllegalArgumentException("createdAtTick");
    }

    private static Map<ResourceKey, Long> amounts(Map<ResourceKey, Long> source, String name) {
        if (source == null) throw new IllegalArgumentException(name);
        LinkedHashMap<ResourceKey, Long> copy = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Long> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() < 0L) {
                throw new IllegalArgumentException(name);
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }
}
