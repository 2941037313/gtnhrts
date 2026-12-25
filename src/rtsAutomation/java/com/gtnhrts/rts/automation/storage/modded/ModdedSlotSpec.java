package com.gtnhrts.rts.automation.storage.modded;

import com.gtnhrts.rts.api.resource.ResourceKind;
import java.util.Objects;

/** Read-only slot/tank specification required by P035 §4; never executable by P032/P042/P043. */
public record ModdedSlotSpec(int index, ResourceKind kind, int capacity, boolean canInsert, boolean canExtract) {
    public ModdedSlotSpec {
        Objects.requireNonNull(kind, "kind");
        if (index < 0 || index > 1023 || capacity < 0 || canInsert || canExtract) throw new IllegalArgumentException("read-only slot specification");
    }
}
