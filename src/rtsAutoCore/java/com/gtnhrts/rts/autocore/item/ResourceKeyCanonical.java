package com.gtnhrts.rts.autocore.item;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Objects;

/** Independent P030 reference implementation of the frozen C02 canonical key encoding. */
public final class ResourceKeyCanonical {

    public static String canonical(ItemKey key) {
        Objects.requireNonNull(key, "key");
        return "i:" + key.itemId().length() + ":" + key.itemId() + ":" + key.meta() + ":"
                + key.normalizedNbt().length() + ":" + key.normalizedNbt();
    }

    public static String canonical(FluidKey key) {
        Objects.requireNonNull(key, "key");
        return "f:" + key.fluidName().length() + ":" + key.fluidName() + ":"
                + key.normalizedNbt().length() + ":" + key.normalizedNbt();
    }

    public static String canonical(ResourceKey key) {
        Objects.requireNonNull(key, "key");
        if (key instanceof ItemKey item) {
            return canonical(item);
        }
        if (key instanceof FluidKey fluid) {
            return canonical(fluid);
        }
        throw new IllegalArgumentException("unsupported ResourceKey implementation");
    }
}
