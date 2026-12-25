package com.gtnhrts.rts.autocore.transfer.plan;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.ArrayList;
import java.util.List;

/** Full slot layout for one storage snapshot; duplicates are diagnosed by the planner (015). */
public record SlotLayout(
        StorageId storageId,
        long observedAt,
        long revision,
        Confidence confidence,
        List<SlotRule> slots) {
    public SlotLayout {
        if (storageId == null) throw new IllegalArgumentException("storageId");
        if (observedAt < 0L) throw new IllegalArgumentException("observedAt");
        if (revision < 0L) throw new IllegalArgumentException("revision");
        if (confidence == null) throw new IllegalArgumentException("confidence");
        if (slots == null) throw new IllegalArgumentException("slots");
        List<SlotRule> copy = new ArrayList<>(slots.size());
        for (SlotRule slot : slots) {
            if (slot == null) throw new IllegalArgumentException("slot");
            copy.add(slot);
        }
        slots = List.copyOf(copy);
    }
}
