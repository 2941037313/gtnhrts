package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

/**
 * One hive slot observation. An empty slot has {@code itemKey == null} and {@code amount == null}.
 * A present item may carry a null amount when the observed count is unknown; unknown is not zero.
 */
public record BeeHiveSlot(Role role, int index, ItemKey itemKey, Long amount) {

    public enum Role {
        PRINCESS,
        QUEEN,
        DRONE,
        FRAME,
        PRODUCT,
        OUTPUT
    }

    public BeeHiveSlot {
        Objects.requireNonNull(role, "role");
        if (index < 0 || index > 4096) {
            throw new IllegalArgumentException("slot index must be in [0, 4096]");
        }
        if (itemKey == null && amount != null) {
            throw new IllegalArgumentException("an empty slot must have a null amount");
        }
        if (amount != null && amount < 0) {
            throw new IllegalArgumentException("amount must be >= 0");
        }
    }

    public static BeeHiveSlot empty(Role role, int index) {
        return new BeeHiveSlot(role, index, null, null);
    }

    public static BeeHiveSlot item(Role role, int index, ItemKey itemKey, long amount) {
        Objects.requireNonNull(itemKey, "itemKey");
        return new BeeHiveSlot(role, index, itemKey, amount);
    }

    public boolean occupied() {
        return itemKey != null;
    }

    public boolean isBeeRole() {
        return role == Role.PRINCESS || role == Role.QUEEN || role == Role.DRONE;
    }

    public boolean isProductRole() {
        return role == Role.PRODUCT || role == Role.OUTPUT;
    }
}
