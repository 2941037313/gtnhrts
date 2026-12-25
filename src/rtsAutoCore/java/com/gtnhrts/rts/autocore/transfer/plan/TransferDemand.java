package com.gtnhrts.rts.autocore.transfer.plan;

import com.gtnhrts.rts.api.resource.ResourceKey;

/** One exact resource demand; unit is inherited from the key (COUNT item, MB fluid). */
public record TransferDemand(ResourceKey key, long amount) {
    public TransferDemand {
        if (key == null) throw new IllegalArgumentException("key");
        if (amount <= 0L) throw new IllegalArgumentException("amount must be > 0");
    }
}
