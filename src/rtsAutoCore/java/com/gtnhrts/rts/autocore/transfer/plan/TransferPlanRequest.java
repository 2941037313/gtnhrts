package com.gtnhrts.rts.autocore.transfer.plan;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.ResourceKind;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.storage.TransferPolicy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Complete immutable input facts for one pure transfer planning call. */
public record TransferPlanRequest(
        String planId,
        StorageRef from,
        StorageRef to,
        StorageSnapshot fromSnapshot,
        StorageSnapshot toSnapshot,
        SlotLayout fromLayout,
        SlotLayout toLayout,
        List<TransferDemand> demands,
        TransferPolicy policy,
        Map<ResourceKey, Integer> maxStackByKey,
        Map<ResourceKey, Long> keepInPlayer,
        boolean fromIsPlayer,
        boolean toIsPlayer,
        long createdAtTick) {

    public TransferPlanRequest {
        if (planId == null || planId.isBlank()) throw new IllegalArgumentException("planId");
        require(from, "from");
        require(to, "to");
        require(fromSnapshot, "fromSnapshot");
        require(toSnapshot, "toSnapshot");
        require(fromLayout, "fromLayout");
        require(toLayout, "toLayout");
        require(demands, "demands");
        require(policy, "policy");
        require(maxStackByKey, "maxStackByKey");
        require(keepInPlayer, "keepInPlayer");
        if (from.id().equals(to.id())) throw new IllegalArgumentException("from.id must differ from to.id");
        if (fromIsPlayer && toIsPlayer) throw new IllegalArgumentException("both ends cannot be player");
        if (createdAtTick < 0L) throw new IllegalArgumentException("createdAtTick");
        if (fromSnapshot.observedAt() > createdAtTick || toSnapshot.observedAt() > createdAtTick
                || fromLayout.observedAt() > createdAtTick || toLayout.observedAt() > createdAtTick) {
            throw new IllegalArgumentException("observations must not be newer than createdAtTick");
        }

        List<TransferDemand> demandCopy = new ArrayList<>(demands.size());
        Set<ResourceKey> seen = new LinkedHashSet<>();
        for (TransferDemand demand : demands) {
            if (demand == null) throw new IllegalArgumentException("demand");
            if (!seen.add(demand.key())) throw new IllegalArgumentException("duplicate demand key");
            demandCopy.add(demand);
        }
        demands = List.copyOf(demandCopy);

        LinkedHashMap<ResourceKey, Integer> stackCopy = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : maxStackByKey.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                throw new IllegalArgumentException("maxStackByKey");
            }
            stackCopy.put(entry.getKey(), entry.getValue());
        }
        maxStackByKey = Collections.unmodifiableMap(stackCopy);
        for (TransferDemand demand : demands) {
            if (demand.key().kind() == ResourceKind.ITEM && !stackCopy.containsKey(demand.key())) {
                throw new IllegalArgumentException("missing maxStackByKey for item demand");
            }
        }

        LinkedHashMap<ResourceKey, Long> keepCopy = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Long> entry : keepInPlayer.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() < 0L) {
                throw new IllegalArgumentException("keepInPlayer");
            }
            keepCopy.put(entry.getKey(), entry.getValue());
        }
        keepInPlayer = Collections.unmodifiableMap(keepCopy);
    }

    private static void require(Object value, String name) {
        if (value == null) throw new IllegalArgumentException(name);
    }
}
