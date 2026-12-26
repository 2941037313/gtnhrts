package com.gtnhrts.rts.autocore.storage.flow;

import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable one-flow request; items are whole ResourceAmounts (count or mB). */
public record FlowRequest(String flowId, FlowKind kind, List<ResourceAmount> items, List<Long> keepAmounts,
        List<StorageId> sources, StorageId target, List<StashRecord> stashes, List<ReservationId> reservationIds,
        FlowConstraints constraints) {
    public FlowRequest {
        Objects.requireNonNull(flowId, "flowId");
        if (flowId.isBlank() || flowId.length() > 128) {
            throw new IllegalArgumentException("flowId must be 1..128 chars");
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(items, "items");
        if (items.isEmpty() || items.size() > 32) {
            throw new IllegalArgumentException("items must contain 1..32 entries");
        }
        List<ResourceAmount> itemCopy = new ArrayList<>();
        for (ResourceAmount item : items) {
            Objects.requireNonNull(item, "item");
            if (item.amount() <= 0) {
                throw new IllegalArgumentException("item amount must be > 0");
            }
            itemCopy.add(item);
        }
        items = List.copyOf(itemCopy);
        Objects.requireNonNull(keepAmounts, "keepAmounts");
        List<Long> keepCopy = new ArrayList<>();
        for (Long keep : keepAmounts) {
            if (keep == null || keep < 0) {
                throw new IllegalArgumentException("keep amounts must be >= 0");
            }
            keepCopy.add(keep);
        }
        if (kind == FlowKind.SURPLUS && keepCopy.size() != items.size()) {
            throw new IllegalArgumentException("SURPLUS requires one keep amount per item");
        }
        if (kind != FlowKind.SURPLUS && !keepCopy.isEmpty()) {
            throw new IllegalArgumentException("keep amounts apply only to SURPLUS");
        }
        keepAmounts = List.copyOf(keepCopy);
        Objects.requireNonNull(sources, "sources");
        if (sources.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("sources must not contain null");
        }
        sources = List.copyOf(sources);
        Objects.requireNonNull(stashes, "stashes");
        if (stashes.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("stashes must not contain null");
        }
        if (!stashes.isEmpty() && kind != FlowKind.RETURN && kind != FlowKind.SURPLUS) {
            throw new IllegalArgumentException("stashes apply only to RETURN/SURPLUS");
        }
        stashes = List.copyOf(stashes);
        Objects.requireNonNull(reservationIds, "reservationIds");
        if (reservationIds.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("reservationIds must not contain null");
        }
        reservationIds = List.copyOf(reservationIds);
        Objects.requireNonNull(constraints, "constraints");
    }
}
