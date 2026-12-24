package com.gtnhrts.rts.api.resource;

import java.util.Objects;

/**
 * Exact item identity: itemId + meta + normalizedNbt. The NBT string must already be normalized
 * by P030; display names and raw NBT toString output are never identities.
 */
public record ItemKey(String itemId, int meta, String normalizedNbt) implements ResourceKey {

    public ItemKey {
        Objects.requireNonNull(itemId, "itemId");
        if (itemId.isEmpty()) {
            throw new IllegalArgumentException("itemId must not be empty");
        }
        if (meta < 0 || meta > 32767) {
            throw new IllegalArgumentException("meta must be in [0, 32767]");
        }
        Objects.requireNonNull(normalizedNbt, "normalizedNbt");
    }

    public static ItemKey of(String itemId, int meta, String normalizedNbt) {
        return new ItemKey(itemId, meta, normalizedNbt);
    }

    @Override
    public ResourceKind kind() {
        return ResourceKind.ITEM;
    }

    @Override
    public Unit unit() {
        return Unit.COUNT;
    }

    @Override
    public String canonical() {
        return "i:" + itemId.length() + ":" + itemId + ":" + meta + ":"
                + normalizedNbt.length() + ":" + normalizedNbt;
    }
}
